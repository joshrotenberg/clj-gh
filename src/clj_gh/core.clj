(ns clj-gh.core
  "GitHub as data, through the gh command. Each operation takes one options map
  and returns plain Clojure data, or throws an `ex-info` whose data matches
  `clj-gh.schema/ErrorData`.

  Authentication is gh's own. The library never reads or returns a token.

  Every operation accepts these options:

  - `:cwd` directory to run in (default: the directory of this process)
  - `:env` map of environment variables to add
  - `:program` gh executable (default: \"gh\")
  - `:timeout-ms` stop gh after this long (default: no limit)

  Each public var has `:clj-gh/effect` metadata: `:read` reads from GitHub,
  `:write` changes something there, `:unknown` can do either, and `:none` runs
  nothing. `exec` is `:unknown`, because it runs any gh command."
  (:require [cheshire.core :as json]
            [clj-gh.impl.args :as args]
            [clj-gh.impl.check :as check]
            [clj-gh.impl.error :as error]
            [clj-gh.impl.parse :as parse]
            [clj-gh.impl.process :as process]
            [clj-gh.impl.redact :as redact]
            [clj-gh.impl.resource :as resource]
            [clj-gh.schema :as schema]
            [clojure.string :as str]
            [clojure.walk :as walk]))

(defn- common [opts]
  (select-keys opts [:cwd :env :program :timeout-ms]))

(defn- gh [op opts & args]
  (process/run-ok op (assoc (common opts) :args (vec args))))

(defn- parsed
  "Return `value`, which a parser made from the output of gh, when it matches
  `schema`. Nil means that the parser did not recognize the output."
  [op result schema value]
  (let [problems (when (some? value)
                   ;; A long list can have the same problem in every item.
                   (vec (take 5 (check/problems schema [] value))))]
    (if (and (some? value) (empty? problems))
      value
      (throw (error/error op :parse-failed
                          (cond-> "Unexpected output from gh"
                            (seq problems) (str ": " (check/describe problems)))
                          (cond-> result
                            (seq problems) (assoc :problems problems)))))))

(defn error-data
  "The structured data of an exception thrown by this library, or nil for any
  other exception."
  {:clj-gh/effect :none
   :malli/schema [:=> [:cat :any] [:maybe schema/ErrorData]]}
  [e]
  (let [data (ex-data e)]
    (when (= :clj-gh/error (:type data)) data)))

(defn exec
  "Run any gh command. This is the low-level escape hatch.

  - `:args` vector of arguments, passed without a shell (required)
  - `:in` text for standard input
  - `:check?` throw when the exit status is not zero (default true)

  Returns `{:args :exit :out :err}`. Credentials are removed from `:args`, from
  `:err` and from the output of `gh auth` commands. In other output only the
  known values of 8 characters or more are removed: tokens from the environment
  and request headers.
  Commands that print a credential, such as `gh auth token`, are refused with
  `:invalid-options`."
  {:clj-gh/effect :unknown
   :malli/schema [:=> [:cat schema/ExecOptions] schema/ExecResult]}
  [{:keys [args] :as opts}]
  (error/check-options! :exec schema/ExecOptions opts)
  (when (redact/prints-credentials? args)
    (throw (error/error :exec :invalid-options
                        "Commands that print credentials are not supported"
                        {:args args})))
  (let [run (if (:check? opts true) process/run-ok process/run)
        {:keys [secrets] :as result}
        (run :exec (assoc (common opts) :args args :in (:in opts)))]
    (-> (dissoc result :secrets)
        (update :args #(redact/redact-args secrets %))
        (update :err #(redact/redact secrets %))
        (update :out (if (redact/auth-command? args)
                       #(redact/redact secrets %)
                       #(redact/redact-output secrets %))))))

(defn- encode-body [op path body]
  (try
    (json/generate-string body)
    (catch Exception _
      ;; The cause is dropped, because its message can contain the value.
      (throw (error/error op :invalid-options
                          (str "Invalid options: " (pr-str path) " must be JSON data")
                          {:problems [{:path path :problem :invalid
                                       :expected :json}]})))))

(defn- request
  "Run `gh api` with `args` and return the response."
  [op opts args body]
  (let [result (process/run-ok
                op (cond-> (assoc (common opts)
                                  :args (conj args "--include")
                                  :parse-response parse/response)
                     body (assoc :in body)))]
    (parsed op result schema/Response (parse/response (:out result)))))

(defn- api* [op opts]
  (request op opts (args/api opts)
           (when (contains? opts :body)
             (encode-body op [:body] (:body opts)))))

(defn- api-pages* [op opts]
  (let [result (apply gh op opts (into (args/api opts) ["--paginate" "--slurp"]))
        pages (:value (parse/json (:out result)))]
    (parsed op result schema/Pages pages)))

(defn api
  "Read from the GitHub REST API with a GET request.

  - `:path` such as \"repos/cli/cli/issues\" (required). gh replaces `{owner}`,
    `{repo}` and `{branch}` from the repository in `:cwd`.
  - `:query` map of query parameters
  - `:headers` map of request headers
  - `:host` GitHub host (default: gh's)

  Returns `{:status :headers :body}`. `:body` is GitHub's JSON with string keys.
  It is a string when the response is not JSON, and nil when it is empty.
  Header names are lower case. An HTTP error throws, with the same map in
  `:response` of the error data."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/ApiOptions] schema/Response]}
  [opts]
  (error/check-options! :api schema/ApiOptions opts)
  (api* :api opts))

(defn api!
  "Change something through the GitHub REST API. Like `api`, and also:

  - `:method` `:post`, `:put`, `:patch` or `:delete` (required)
  - `:body` data to send as JSON

  The request is sent once. After `:timeout` or `:unavailable` the change may
  have happened, so inspect the resource before trying again."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/ApiMutationOptions] schema/Response]}
  [opts]
  (error/check-options! :api! schema/ApiMutationOptions opts)
  (api* :api! opts))

(defn api-pages
  "Read every page of a REST resource. Takes the options of `api`.

  Returns a vector with the body of each page. There is no limit on the number
  of pages. `:query {:per_page 100}` reduces the number of requests."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/ApiOptions] schema/Pages]}
  [opts]
  (error/check-options! :api-pages schema/ApiOptions opts)
  (api-pages* :api-pages opts))

(defn- graphql* [op {:keys [query variables operation-name] :as opts}]
  (let [body (encode-body op [:variables]
                          (cond-> {:query query :variables (or variables {})}
                            operation-name (assoc :operationName operation-name)))
        response (request op opts
                          (args/api (-> (select-keys opts [:headers :host])
                                        (assoc :path "graphql" :method :post :body nil)))
                          body)
        data (get (:body response) "data")]
    (parsed op {:args ["api" "graphql"]} schema/GraphqlData data)))

(defn- reject-query! [op message]
  (throw (error/error op :invalid-options (str "Invalid options: [:query] " message)
                      {:problems [{:path [:query] :problem :invalid
                                   :message message}]})))

(defn graphql
  "Read from the GitHub GraphQL API.

  - `:query` GraphQL document (required). A document that defines a mutation is
    an `:invalid-options` error. See `graphql!`.
  - `:variables` map of JSON data
  - `:operation-name` which operation to run, when the document has several
  - `:headers`, `:host` as in `api`

  Returns the `data` of the response with string keys. Any error in the response
  throws. GitHub can send data and errors together. The partial data is then in
  `[:response :body \"data\"]` of the error data."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/GraphqlOptions] schema/GraphqlData]}
  [{:keys [query] :as opts}]
  (error/check-options! :graphql schema/GraphqlOptions opts)
  (when (args/mutation? query)
    (reject-query! :graphql "must not define a mutation"))
  (graphql* :graphql opts))

(defn graphql!
  "Change something through the GitHub GraphQL API. Takes the options of
  `graphql` and allows mutations.

  The request is sent once. After an error the change may have happened, because
  GitHub runs the mutations of a document one after the other."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/GraphqlOptions] schema/GraphqlData]}
  [opts]
  (error/check-options! :graphql! schema/GraphqlOptions opts)
  (graphql* :graphql! opts))

(defn- page-error
  "The error for a page of `graphql-pages` that has errors. gh exits with a
  failure status then, so this is a second line of defense."
  [op result clean]
  (when-let [page (first (filter #(seq (get % "errors")) clean))]
    (let [first-error (first (get page "errors"))
          message (or (when (map? first-error) (get first-error "message"))
                      "GraphQL error")]
      (error/error op (error/classify {:exit 0 :err ""
                                       :response {:status 200 :body page}})
                   (str message)
                   (-> result (dissoc :out) (assoc :pages clean))))))

(defn- incomplete-error
  "The error when gh stopped before the last page. gh stops without an error
  when the first `pageInfo` of a page has no `hasNextPage`, or `hasNextPage` is
  true without an `endCursor`."
  [op result pages infos]
  (let [{:keys [has-next-page] :as info} (peek infos)]
    (when-not (false? has-next-page)
      (error/error op :incomplete
                   (if (contains? info :has-next-page)
                     "gh stopped before the last page: hasNextPage is true without an endCursor"
                     "gh stopped before the last page: the response has no pageInfo with hasNextPage")
                   (-> result (dissoc :out) (assoc :pages pages))))))

(defn graphql-pages
  "Read every page of a GraphQL connection.

  Takes the options of `graphql` except `:operation-name`. The query must declare
  an `$endCursor: String` variable, use it as `after`, and select
  `pageInfo {hasNextPage endCursor}`. gh follows the first `pageInfo` in the
  response, so select it before any other. Variables must be strings, integers,
  booleans or nil.

  Returns a vector with the `data` of each page. There is no limit on the number
  of pages. A page with errors throws. When gh stops before `hasNextPage` is
  false, for example because `endCursor` is null, the error has kind
  `:incomplete`. In both cases `:pages` of the error data holds the responses
  that were read."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/GraphqlPagesOptions] schema/GraphqlPages]}
  [{:keys [query] :as opts}]
  (error/check-options! :graphql-pages schema/GraphqlPagesOptions opts)
  (when (args/mutation? query)
    (reject-query! :graphql-pages "must not define a mutation"))
  (when-not (args/paginated? query)
    (reject-query! :graphql-pages "must declare $endCursor: String, use it as after, and select pageInfo {hasNextPage endCursor}"))
  (let [result (apply gh :graphql-pages opts (args/graphql-pages opts))
        pages (:value (parse/json (:out result)))
        pages (when (and (vector? pages) (seq pages) (every? map? pages)) pages)
        ;; Error data gets the responses without credentials.
        clean (delay (walk/postwalk #(cond->> % (string? %) (redact/redact (:secrets result)))
                                    pages))]
    (when pages
      (some-> (page-error :graphql-pages result @clean) throw))
    (let [data (parsed :graphql-pages result schema/GraphqlPages
                       (when (and pages (every? #(map? (get % "data")) pages))
                         (mapv #(get % "data") pages)))]
      (some-> (incomplete-error :graphql-pages result @clean
                                (parse/page-infos (:out result)))
              throw)
      data)))

(defn auth-status
  "List the accounts that gh knows and test each one.

  - `:host` only this host

  Returns `{:accounts [...]}`, empty when nobody is logged in. Each account has
  `:host`, `:login`, `:active?`, `:state`, `:error`, `:scopes`, `:git-protocol`
  and `:token-source`. `:state` is `:success` when the account works. A failed
  login or an unreachable host is reported in `:state` and `:error`, not thrown.
  `:token-source` names where gh found the token, never the token."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/AuthStatusOptions] schema/AuthStatus]}
  [{:keys [host] :as opts}]
  (error/check-options! :auth-status schema/AuthStatusOptions opts)
  (let [result (apply gh :auth-status opts
                      (cond-> ["auth" "status" "--json=hosts"]
                        host (conj (str "--hostname=" host))))]
    (update (parsed :auth-status result schema/AuthStatus
                    (parse/auth-status (:out result)))
            :accounts
            (partial mapv (fn [account]
                            (update account :error
                                    #(some->> % (redact/redact (:secrets result)))))))))

(defn- fetch
  "Run a gh command with `--json` and normalize its output with `parse`, which is
  `resource/parse-one` or `resource/parse-many`, to data that matches `schema`."
  [op opts args schema parse table fields]
  (let [result (apply gh op opts (conj args (resource/json-flag table fields)))]
    (parsed op result schema (parse table fields (:out result)))))

(def ^:private issue-list-fields
  [:number :title :state :state-reason :author :labels :assignees :milestone
   :created-at :updated-at :closed-at :url])

(defn issue-list
  "List the issues of a repository, newest first.

  - `:repo` `\"owner/name\"` or `\"host/owner/name\"` (default: the repository in
    `:cwd`)
  - `:state` `:open`, `:closed` or `:all` (default: gh's, which is open)
  - `:labels` vector of names. An issue must have all of them.
  - `:assignee`, `:author`, `:mention` logins. `\"@me\"` is the current user.
  - `:milestone` number or title
  - `:search` GitHub search query. With words in it, the best match is first. Add
    `sort:created-desc` for the newest first.
  - `:limit` maximum number of issues (default: gh's, which is 30). When the
    result has this many issues, there can be more. With `:search` or a filter,
    GitHub returns at most 1000.
  - `:fields` vector of fields to return

  Returns a vector of maps with the requested fields. The default is every field
  except `:body`, `:comments`, `:id` and `:pinned?`."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/IssueListOptions] schema/Issues]}
  [{:keys [fields] :or {fields issue-list-fields} :as opts}]
  (error/check-options! :issue-list schema/IssueListOptions opts)
  (fetch :issue-list opts (args/issue-list opts) schema/Issues
         resource/parse-many resource/issue-fields fields))

(defn issue-view
  "Read one issue.

  - `:number` (required)
  - `:repo` as in `issue-list`
  - `:fields` vector of fields to return (default: those of `issue-list` and
    `:body`)

  Throws `:not-found` when there is no such issue. GitHub numbers issues and pull
  requests together, and gh also answers for the number of a pull request. Its
  `:url` contains `/pull/`."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/IssueViewOptions] schema/Issue]}
  [{:keys [fields] :or {fields (conj issue-list-fields :body)} :as opts}]
  (error/check-options! :issue-view schema/IssueViewOptions opts)
  (fetch :issue-view opts (args/issue-view opts) schema/Issue
         resource/parse-one resource/issue-fields fields))

(defn issue-comments
  "Read all comments of an issue or pull request, oldest first.

  - `:number` (required)
  - `:repo` as in `issue-list`

  Returns a vector of maps with `:id`, `:database-id`, `:url`, `:author`,
  `:author-association`, `:body` and `:created-at`. `:author` is nil when the account is gone."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/IssueCommentsOptions] schema/Comments]}
  [opts]
  (error/check-options! :issue-comments schema/IssueCommentsOptions opts)
  (:comments (fetch :issue-comments opts (args/issue-view opts) schema/Issue
                    resource/parse-one resource/issue-fields [:comments])))

(defn- rest-list
  "All items of a list in the REST API, from a path below the repository."
  [op opts path query schema convert]
  (let [pages (api-pages* op (merge (common opts)
                                    (args/repo-api opts path)
                                    {:query (assoc query :per_page 100)}))]
    (parsed op {} schema
            (when (every? vector? pages)
              (resource/convert-all convert (into [] cat pages))))))

(def ^:private pr-list-fields
  [:number :title :state :draft? :author :labels :assignees :milestone
   :head-ref-name :base-ref-name :review-decision
   :created-at :updated-at :closed-at :merged-at :url])

(def ^:private pr-view-fields
  (into pr-list-fields
        [:body :head-ref-oid :base-ref-oid :head-repository :cross-repository?
         :mergeable :merge-state-status :merge-commit :merged-by
         :additions :deletions :changed-files]))

(defn pr-list
  "List the pull requests of a repository, newest first, as in `issue-list`.

  - `:state` `:open`, `:closed`, `:merged` or `:all` (default: gh's, which is
    open). `:closed` includes merged ones.
  - `:base`, `:head` branch names. `:head` also finds branches of forks with the
    same name. `:cross-repository?` of the result is true for them.
  - `:draft?` only drafts, or with false only others
  - `:repo`, `:labels`, `:assignee`, `:author`, `:search`, `:limit` as in
    `issue-list`
  - `:fields` vector of fields to return

  Returns a vector of maps with the requested fields. See
  `clj-gh.schema/PrField` for all of them."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/PrListOptions] schema/Prs]}
  [{:keys [fields] :or {fields pr-list-fields} :as opts}]
  (error/check-options! :pr-list schema/PrListOptions opts)
  (fetch :pr-list opts (args/pr-list opts) schema/Prs
         resource/parse-many resource/pr-fields fields))

(defn pr-view
  "Read one pull request.

  - `:number` (required)
  - `:repo` as in `issue-list`
  - `:fields` vector of fields to return (default: those of `pr-list`, `:body`,
    the commits, the merge state and the size)

  `:files` and `:closing-issues` hold at most 100 items, because gh reads one
  page of them. `pr-files` reads every file.

  GitHub computes `:mergeable` in the background. It is `:unknown` until then.
  Throws `:not-found` when there is no such pull request."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/PrViewOptions] schema/Pr]}
  [{:keys [fields] :or {fields pr-view-fields} :as opts}]
  (error/check-options! :pr-view schema/PrViewOptions opts)
  (fetch :pr-view opts (args/pr-view opts) schema/Pr
         resource/parse-one resource/pr-fields fields))

(defn pr-reviews
  "Read all reviews of a pull request, oldest first.

  - `:number` (required)
  - `:repo` as in `issue-list`

  Returns a vector of maps with `:id`, `:author`, `:author-association`,
  `:state` (such as `:approved` or `:changes-requested`), `:body`,
  `:submitted-at` and `:commit-oid`. The comments of the conversation are in
  `issue-comments`."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/PrOptions] schema/Reviews]}
  [opts]
  (error/check-options! :pr-reviews schema/PrOptions opts)
  (:reviews (fetch :pr-reviews opts (args/pr-view opts) schema/Pr
                   resource/parse-one resource/pr-fields [:reviews])))

(defn pr-files
  "List the files that a pull request changes.

  - `:number` (required)
  - `:repo` as in `issue-list`

  Returns a vector of maps with `:path`, `:status`, `:additions` and
  `:deletions`, and `:orig-path` for renamed and copied files. GitHub returns at
  most 3000 files. Compare with `:changed-files` of `pr-view`."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/PrOptions] schema/PrFiles]}
  [{:keys [number] :as opts}]
  (error/check-options! :pr-files schema/PrOptions opts)
  (rest-list :pr-files opts (str "pulls/" number "/files") {} schema/PrFiles
             resource/pr-file))

(defn pr-diff
  "The changes of a pull request as diff text.

  - `:number` (required)
  - `:repo` as in `issue-list`

  GitHub refuses very large diffs with HTTP status 406."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/PrOptions] :string]}
  [opts]
  (error/check-options! :pr-diff schema/PrOptions opts)
  (:out (apply gh :pr-diff opts (args/pr-diff opts))))

(def ^:private failure-exits
  "Some versions of gh exit with these when they print checks that failed or
  are pending. Current gh exits with 0 when it prints JSON."
  {1 #{:fail :cancel}
   8 #{:pending}})

(defn- checks-result?
  "Whether a failure status only reports the state of the checks: stderr is
  empty, and the checks have a state that gh reports with that status."
  [{:keys [exit out err]}]
  (let [buckets (get failure-exits exit)
        checks (:value (parse/json out))]
    (boolean (and buckets (str/blank? err) (vector? checks) (seq checks)
                  (some #(and (map? %) (buckets (parse/enum (get % "bucket"))))
                        checks)))))

(defn- head-oid
  "The id of the commit at the head of a pull request."
  [op opts]
  (:head-ref-oid (fetch op opts (args/pr-view opts) schema/Pr
                        resource/parse-one resource/pr-fields [:head-ref-oid])))

(defn- check-head!
  "Throw `:conflict` unless the head of the pull request is `expected`."
  [op opts expected moment]
  (let [actual (head-oid op opts)]
    (when (not= expected actual)
      (throw (error/error op :conflict
                          (str "The head of the pull request " moment " is " actual
                               ", not " expected)
                          {})))))

(defn pr-checks
  "List the checks of the latest commit of a pull request.

  - `:number` (required)
  - `:repo` as in `issue-list`
  - `:required?` only the checks that are required to merge
  - `:head-oid` full id of the commit that the checks must belong to. The head is
    read before and after the checks, and another head throws `:conflict`.
    Give it when the checks decide a merge or a review of that commit.

  Returns a vector of maps with `:name`, `:workflow`, `:event`, `:bucket`,
  `:state`, `:description`, `:url`, `:started-at` and `:completed-at`. `:bucket`
  is `:pass`, `:fail`, `:pending`, `:skipping` or `:cancel`. Failed checks are
  data, not an error.

  The vector is empty when there are no checks, or with `:required?` when no
  check is required. An empty vector does not mean that the checks passed."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/PrChecksOptions] schema/Checks]}
  [opts]
  (error/check-options! :pr-checks schema/PrChecksOptions opts)
  (when-let [expected (:head-oid opts)]
    (check-head! :pr-checks opts expected "before reading the checks"))
  (let [fields (keys resource/check-fields)
        args (conj (args/pr-checks opts)
                   (resource/json-flag resource/check-fields fields))
        {:keys [exit out err] :as result}
        (process/run :pr-checks (assoc (common opts) :args args))
        checks (cond
                 (or (zero? exit) (checks-result? result))
                 (parsed :pr-checks result schema/Checks
                         (resource/parse-many resource/check-fields fields out))

                 (re-find #"^no (?:required )?checks reported" err) []
                 :else (throw (error/command-error :pr-checks result)))]
    (when-let [expected (:head-oid opts)]
      (check-head! :pr-checks opts expected "after reading the checks"))
    checks))

(def ^:private repo-list-fields
  [:name-with-owner :description :visibility :archived? :fork? :primary-language
   :topics :stargazer-count :pushed-at :url])

(def ^:private repo-view-fields
  (into repo-list-fields
        [:name :owner :parent :default-branch :empty? :template? :homepage-url
         :license :ssh-url :fork-count :disk-usage :viewer-permission
         :created-at :updated-at]))

(defn repo-view
  "Read a repository.

  - `:repo` `\"owner/name\"` or `\"host/owner/name\"` (default: the repository in
    `:cwd`)
  - `:fields` vector of fields to return. See `clj-gh.schema/RepoField`.

  `:default-branch`, `:parent` and `:primary-language` are names. `:disk-usage`
  is in kilobytes."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/RepoViewOptions] schema/Repository]}
  [{:keys [fields] :or {fields repo-view-fields} :as opts}]
  (error/check-options! :repo-view schema/RepoViewOptions opts)
  (fetch :repo-view opts (args/repo-view opts) schema/Repository
         resource/parse-one resource/repo-fields fields))

(defn repo-list
  "List the repositories of a user or organization, last pushed first. With
  `:archived?`, `:language`, `:topics` or internal visibility, GitHub's search
  decides the order, which is only roughly the last change first.

  - `:owner` login (default: the current user)
  - `:visibility` `:public`, `:private` or `:internal`
  - `:archived?` only archived ones, or with false only others
  - `:fork?` only forks, or with false only others
  - `:language` primary language
  - `:topics` vector of topics. A repository must have all of them.
  - `:limit` maximum number (default: gh's, which is 30). When the result has
    this many, there can be more.
  - `:fields` as in `repo-view`"
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/RepoListOptions] schema/Repositories]}
  [{:keys [fields] :or {fields repo-list-fields} :as opts}]
  (error/check-options! :repo-list schema/RepoListOptions opts)
  (fetch :repo-list opts (args/repo-list opts) schema/Repositories
         resource/parse-many resource/repo-fields fields))

(def ^:private run-list-fields
  (vec (rest schema/RunField)))

(defn run-list
  "List workflow runs, newest first.

  - `:repo` as in `repo-view`
  - `:workflow` name, file name or id
  - `:branch`, `:commit` (full SHA), `:user` (login)
  - `:event` such as `:push` or `:pull-request`
  - `:status` a status such as `:in-progress`, or a conclusion such as `:failure`
  - `:limit` maximum number (default: gh's, which is 20). When the result has
    this many, there can be more.
  - `:fields` vector of fields to return (default: all)

  `:database-id` is the id for `run-view`. `:conclusion` is nil until the run is
  complete."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/RunListOptions] schema/Runs]}
  [{:keys [fields] :or {fields run-list-fields} :as opts}]
  (error/check-options! :run-list schema/RunListOptions opts)
  (fetch :run-list opts (args/run-list opts) schema/Runs
         resource/parse-many resource/run-fields fields))

(defn run-view
  "Read a workflow run with its jobs and their steps.

  - `:run-id` (required)
  - `:attempt` number (default: the latest)
  - `:repo` as in `repo-view`

  Returns every field of `run-list`, and `:jobs`."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/RunViewOptions] schema/Run]}
  [opts]
  (error/check-options! :run-view schema/RunViewOptions opts)
  (fetch :run-view opts (args/run-view opts) schema/Run
         resource/parse-one resource/run-fields (conj run-list-fields :jobs)))

(defn run-log
  "Read the log of a workflow run as text.

  - `:run-id` (required)
  - `:job-id` only this job
  - `:failed?` only the steps that failed (default: false)
  - `:attempt` number (default: the latest)
  - `:repo` as in `repo-view`

  Each line is the job, the step and a time stamp with the text, separated by
  tabs, as gh prints it. Throws when the run has not finished, because GitHub
  keeps no log before that."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/RunLogOptions] :string]}
  [opts]
  (error/check-options! :run-log schema/RunLogOptions opts)
  (:out (apply gh :run-log opts (args/run-log opts))))

(defn release-list
  "List releases, newest first.

  - `:repo` as in `repo-view`
  - `:drafts?`, `:prereleases?` with false, leave them out
  - `:limit` maximum number (default: gh's, which is 30). When the result has
    this many, there can be more.

  Each has `:tag-name`, `:name`, `:draft?`, `:prerelease?`, `:latest?`,
  `:created-at` and `:published-at`. GitHub shows drafts only to people who can
  write to the repository."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/ReleaseListOptions] schema/Releases]}
  [opts]
  (error/check-options! :release-list schema/ReleaseListOptions opts)
  (fetch :release-list opts (args/release-list opts) schema/Releases
         resource/parse-many resource/release-list-fields
         (keys resource/release-list-fields)))

(defn release-view
  "Read a release with its notes and assets.

  - `:tag` (default: the latest release)
  - `:repo` as in `repo-view`

  Throws `:not-found` when there is no such release."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/ReleaseViewOptions] schema/Release]}
  [opts]
  (error/check-options! :release-view schema/ReleaseViewOptions opts)
  (fetch :release-view opts (args/release-view opts) schema/Release
         resource/parse-one resource/release-view-fields
         (keys resource/release-view-fields)))

(defn- file-names [^java.io.File dir]
  (set (keep #(when (.isFile ^java.io.File %) (.getName ^java.io.File %))
             (.listFiles dir))))

(defn release-download!
  "Download the assets of a release into a directory.

  - `:dir` directory to write the files to (required). It must exist. A relative
    path is relative to `:cwd`.
  - `:tag` (default: the latest release)
  - `:patterns` vector of glob patterns, such as \"*.tar.gz\" (default: every
    asset). Required without `:tag`, unless `:archive` is given.
  - `:archive` `:zip` or `:tar.gz` for the source code instead of the assets
  - `:repo` as in `repo-view`

  Returns the files that were added to `:dir`, each with `:name` and `:path`. It
  changes nothing on GitHub, but it writes to the local disk, so `:dir` decides
  where files from the release go. A file that is already in `:dir` is not
  replaced: gh stops with an error. When gh fails after it wrote some files, the
  error data has them in `:downloaded`. Throws `:not-found` when there is no
  such release, and `:command-failed` when no asset matches."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/ReleaseDownloadOptions] schema/Downloaded]}
  [{:keys [cwd] :as opts}]
  (error/check-options! :release-download! schema/ReleaseDownloadOptions opts)
  (when-let [[path message] (args/release-download-problem opts)]
    (error/reject! :release-download! path message))
  (let [given (java.io.File. ^String (:dir opts))
        dir (if (.isAbsolute given) given (java.io.File. ^String (or cwd ".") ^String (:dir opts)))]
    (when-not (.isDirectory dir)
      (error/reject! :release-download! [:dir] "must be a directory that exists"))
    (let [dir (.getCanonicalFile dir)
          before (file-names dir)
          added #(vec (for [n (sort (remove before (file-names dir)))]
                        {:name n :path (str (java.io.File. dir ^String n))}))]
      (try
        (apply gh :release-download! opts (args/release-download opts (str dir)))
        (catch clojure.lang.ExceptionInfo e
          (let [files (added)]
            (throw (if (and (seq files) (error-data e))
                     (ex-info (ex-message e) (assoc (ex-data e) :downloaded files) (ex-cause e))
                     e)))))
      (added))))

(defn label-list
  "List all labels of a repository.

  - `:repo` as in `repo-view`

  Each has `:name`, `:description` and `:color`."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/LabelListOptions] schema/Labels]}
  [opts]
  (error/check-options! :label-list schema/LabelListOptions opts)
  (rest-list :label-list opts "labels" {} schema/Labels resource/rest-label))

(defn milestone-list
  "List all milestones of a repository, the next one due first.

  - `:repo` as in `repo-view`
  - `:state` `:open`, `:closed` or `:all` (default: GitHub's, which is open)

  Each has `:number`, `:title`, `:description`, `:state`, `:open-issues`,
  `:closed-issues`, `:due-on`, `:created-at`, `:updated-at`, `:closed-at` and
  `:url`. The issue counts include pull requests."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/MilestoneListOptions] schema/Milestones]}
  [{:keys [state] :as opts}]
  (error/check-options! :milestone-list schema/MilestoneListOptions opts)
  (rest-list :milestone-list opts "milestones" (if state {:state state} {})
             schema/Milestones resource/rest-milestone))

(defn- search-page
  "One page of search results as {:total-count :incomplete? :items}."
  [op request schema convert]
  (let [body (:body (api* op request))
        {:strs [total_count incomplete_results items]} (when (map? body) body)
        items (resource/convert-all convert items)]
    (parsed op {} schema (when items
                           {:total-count total_count
                            :incomplete? incomplete_results
                            :items items}))))

(defn- search
  "Request pages until there are `:limit` items or no more."
  [op path schema convert {:keys [query sort order limit host] :or {limit 30} :as opts}]
  (let [size (min limit 100)
        request (cond-> (assoc (common opts) :path path
                               :query (cond-> {:q query :per_page size}
                                        sort (assoc :sort sort)
                                        order (assoc :order order)))
                  host (assoc :host host))]
    (loop [page 1, items [], incomplete? false]
      (let [found (search-page op (assoc-in request [:query :page] page) schema convert)
            items (into items (:items found))
            incomplete? (or incomplete? (:incomplete? found))]
        (if (and (= size (count (:items found)))
                 (< (count items) (min limit (:total-count found))))
          (recur (inc page) items incomplete?)
          {:total-count (:total-count found)
           :incomplete? incomplete?
           :items (vec (take limit items))})))))

(defn search-issues
  "Search issues and pull requests.

  - `:query` a GitHub search query, such as
    `\"repo:cli/cli is:issue label:\\\"help wanted\\\" hang\"` (required)
  - `:sort` `:comments`, `:created`, `:interactions`, `:reactions` or `:updated`
    (default: best match)
  - `:order` `:desc` (default) or `:asc`
  - `:limit` maximum number, up to 1000 (default: 30)
  - `:host` GitHub host (default: gh's)

  Returns `:items`, `:total-count` (all matches, also those beyond `:limit`) and
  `:incomplete?`, which is true when GitHub ran out of time and could miss
  matches. The items have no body. See `issue-view` and `pr-view`.

  GitHub has a low rate limit for searches. Each 100 items are one request."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/SearchIssuesOptions] schema/FoundIssues]}
  [opts]
  (error/check-options! :search-issues schema/SearchIssuesOptions opts)
  (search :search-issues "search/issues" schema/FoundIssues resource/found-issue opts))

(defn search-repos
  "Search repositories.

  - `:query` a GitHub search query, such as `\"topic:babashka stars:>10\"`
    (required)
  - `:sort` `:forks`, `:help-wanted-issues`, `:stars` or `:updated` (default:
    best match)
  - `:order`, `:limit`, `:host` as in `search-issues`

  Returns a map as in `search-issues`. The items have the same keys as in
  `repo-view`."
  {:clj-gh/effect :read
   :malli/schema [:=> [:cat schema/SearchReposOptions] schema/FoundRepos]}
  [opts]
  (error/check-options! :search-repos schema/SearchReposOptions opts)
  (search :search-repos "search/repositories" schema/FoundRepos resource/found-repo opts))

;; Mutations. Nothing is retried.

(defn- gh-in
  "Run a gh command with `in` on standard input, unless it is nil."
  [op opts args in]
  (process/run-ok op (cond-> (assoc (common opts) :args args)
                       in (assoc :in in))))

(defn- check-rule!
  "Throw for a rule between options that a schema does not express."
  [op problem]
  (when-let [[path message] problem]
    (error/reject! op path message)))

(defn- with-created
  "Call `f` after `created` exists. An error from `f` gets it as `:created`."
  [created f]
  (try (f)
       (catch clojure.lang.ExceptionInfo e
         (throw (if-let [data (error-data e)]
                  (ex-info (ex-message e) (assoc data :created created) (ex-cause e))
                  e)))))

(defn issue-create!
  "Create an issue.

  - `:repo` `\"owner/name\"` or `\"host/owner/name\"` (required)
  - `:title` (required)
  - `:body` Markdown (default: empty). Templates of the repository do not apply.
  - `:labels`, `:assignees` vectors of names. `\"@me\"` is the current user.
  - `:milestone` title of an open milestone

  Returns `:number` and `:url`. Throws `:not-found` when a label, a person or the
  milestone does not exist, and `:unsupported-setting` when the user enabled
  `prefer_editor_prompt` in gh.

  People are assigned after the issue exists. When that fails, the error data has
  the issue as `:created`. Use `issue-edit!` then, because another attempt makes a
  second issue. After `:timeout` or `:unavailable` without `:created` the issue
  can exist. Look for it before another attempt."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/IssueCreateOptions] schema/IssueRef]}
  [{:keys [body assignees] :or {body ""} :as opts}]
  (error/check-options! :issue-create! schema/IssueCreateOptions opts)
  (let [result (gh-in :issue-create! opts (args/issue-create opts) body)
        issue (parsed :issue-create! result schema/IssueRef (parse/item-url (:out result)))]
    ;; With `--assignee`, gh also assigns in a second request, but an error from it
    ;; does not say that the issue exists.
    (when (seq assignees)
      (with-created issue
        #(gh-in :issue-create! opts
                (args/issue-edit (assoc (select-keys opts [:repo]) :number (:number issue)
                                        :add-assignees assignees))
                nil)))
    issue))

(defn issue-edit!
  "Change an issue. Only the given options change.

  - `:repo`, `:number` (required)
  - `:title`, `:body` new text. An empty body is allowed.
  - `:add-labels`, `:remove-labels`, `:add-assignees`, `:remove-assignees`
    vectors of names. `\"@me\"` is the current user.
  - `:milestone` title of an open milestone, or nil to remove it

  At least one change is required. Returns `:number` and `:url`. gh uses several
  requests, so after an error some of the changes can be made. The number of a
  pull request changes the pull request."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/IssueEditOptions] schema/IssueRef]}
  [{:keys [body] :as opts}]
  (error/check-options! :issue-edit! schema/IssueEditOptions opts)
  (check-rule! :issue-edit! (args/issue-edit-problem opts))
  (let [result (gh-in :issue-edit! opts (args/issue-edit opts) body)]
    (parsed :issue-edit! result schema/IssueRef (parse/item-url (:out result)))))

(defn- change-state! [op opts args]
  (let [result (gh-in op opts args nil)]
    (parsed op result schema/Changed (parse/state-change (:err result)))))

(defn issue-close!
  "Close an issue.

  - `:repo`, `:number` (required)
  - `:reason` `:completed`, `:not-planned` or `:duplicate` (default: GitHub's)

  Returns `{:changed? true}`, or false when it was closed before. Then the reason
  does not change either. The number of a pull request closes the pull request."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/IssueCloseOptions] schema/Changed]}
  [opts]
  (error/check-options! :issue-close! schema/IssueCloseOptions opts)
  (change-state! :issue-close! opts (args/issue-close opts)))

(defn issue-reopen!
  "Reopen an issue.

  - `:repo`, `:number` (required)

  Returns `{:changed? true}`, or false when it was open before."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/IssueReopenOptions] schema/Changed]}
  [opts]
  (error/check-options! :issue-reopen! schema/IssueReopenOptions opts)
  (change-state! :issue-reopen! opts (args/issue-reopen opts)))

(defn issue-comment!
  "Post a comment on an issue or pull request.

  - `:repo`, `:number` (required)
  - `:body` Markdown (required)

  Returns `:database-id` and `:url`. After `:timeout` or `:unavailable` the
  comment can exist. Look for it before another attempt."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/IssueCommentOptions] schema/CommentRef]}
  [{:keys [body] :as opts}]
  (error/check-options! :issue-comment! schema/IssueCommentOptions opts)
  (let [result (gh-in :issue-comment! opts (args/issue-comment opts) body)]
    (parsed :issue-comment! result schema/CommentRef (parse/comment-url (:out result)))))

(defn comment-edit!
  "Replace the text of a comment on an issue or pull request.

  - `:repo` (required)
  - `:comment-id` the `:database-id` of the comment (required)
  - `:body` Markdown (required)

  Returns `:database-id` and `:url`."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/CommentEditOptions] schema/CommentRef]}
  [{:keys [comment-id body] :as opts}]
  (error/check-options! :comment-edit! schema/CommentEditOptions opts)
  (let [response (api* :comment-edit!
                       (merge (common opts)
                              (args/repo-api opts (str "issues/comments/" comment-id))
                              {:method :patch :body {:body body}}))]
    (parsed :comment-edit! {} schema/CommentRef
            (parse/comment-url (get-in response [:body "html_url"])))))

(defn pr-create!
  "Create a pull request for a branch that is on GitHub. Nothing is pushed.

  - `:repo` the repository that receives the pull request (required)
  - `:head` the branch with the changes, or `\"owner:branch\"` in a fork (required)
  - `:base` the branch to change (required)
  - `:title` (required)
  - `:body` Markdown (default: empty). Templates of the repository do not apply.
  - `:draft?` (default: false)
  - `:maintainer-edit?` let maintainers push to a branch in a fork (default: true)
  - `:labels`, `:assignees`, `:reviewers` vectors of names. A team is
    `\"org/team\"`.
  - `:milestone` title of an open milestone

  Returns `:number` and `:url`. Throws `:conflict` when the branches have an open
  pull request, and `:unsupported-setting` as `issue-create!` does.

  gh sets labels, people and the milestone after it creates the pull request. When
  that fails, the error data has the pull request as `:created`. Use `pr-edit!` then. After `:timeout` or `:unavailable` without
  `:created` the pull request can exist."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/PrCreateOptions] schema/PrRef]}
  [{:keys [body] :or {body ""} :as opts}]
  (error/check-options! :pr-create! schema/PrCreateOptions opts)
  (let [result (try (gh-in :pr-create! opts (args/pr-create opts) body)
                    (catch clojure.lang.ExceptionInfo e
                      ;; gh prints the URL as soon as the pull request exists.
                      (if-let [created (some-> (:out (error-data e)) parse/item-url)]
                        (with-created created #(throw e))
                        (throw e))))]
    (parsed :pr-create! result schema/PrRef (parse/item-url (:out result)))))

(defn pr-edit!
  "Change a pull request. Takes the options of `issue-edit!`, and also:

  - `:base` the branch to change
  - `:add-reviewers`, `:remove-reviewers` vectors of names. A team is
    `\"org/team\"`. Adding a person who reviewed before requests a new review.

  Returns `:number` and `:url`. After an error some of the changes can be made."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/PrEditOptions] schema/PrRef]}
  [{:keys [body] :as opts}]
  (error/check-options! :pr-edit! schema/PrEditOptions opts)
  (check-rule! :pr-edit! (args/pr-edit-problem opts))
  (let [result (gh-in :pr-edit! opts (args/pr-edit opts) body)]
    (parsed :pr-edit! result schema/PrRef (parse/item-url (:out result)))))

(defn pr-ready!
  "Mark a draft as ready for review.

  - `:repo`, `:number` (required)
  - `:undo?` make it a draft again (default: false)

  Returns `{:changed? true}`, or false when it was in that state. Throws
  `:conflict` when the pull request is closed."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/PrReadyOptions] schema/Changed]}
  [opts]
  (error/check-options! :pr-ready! schema/PrReadyOptions opts)
  (change-state! :pr-ready! opts (args/pr-ready opts)))

(defn pr-close!
  "Close a pull request without merging it. The branch stays.

  - `:repo`, `:number` (required)

  Returns `{:changed? true}`, or false when it was closed before. Throws
  `:conflict` when it is merged."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/PrStateOptions] schema/Changed]}
  [opts]
  (error/check-options! :pr-close! schema/PrStateOptions opts)
  (change-state! :pr-close! opts (args/pr-state "close" opts)))

(defn pr-reopen!
  "Reopen a pull request.

  - `:repo`, `:number` (required)

  Returns `{:changed? true}`, or false when it was open before. Throws
  `:conflict` when it is merged."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/PrStateOptions] schema/Changed]}
  [opts]
  (error/check-options! :pr-reopen! schema/PrStateOptions opts)
  (change-state! :pr-reopen! opts (args/pr-state "reopen" opts)))

(defn pr-review!
  "Submit a review of a pull request.

  - `:repo`, `:number` (required)
  - `:event` `:approve`, `:request-changes` or `:comment` (required)
  - `:body` Markdown (required, except for `:approve`)
  - `:comments` vector of comments on lines, each with `:path`, `:line` and
    `:body`, and optionally `:side`, `:start-line` and `:start-side`. See
    `clj-gh.schema/ReviewComment`. The lines must be part of the diff.
  - `:commit-oid` full id of the commit that was reviewed (default: the newest).
    Give it, because someone can push after you read the changes. Lines of
    `:comments` refer to this commit.

  Returns `:id`, `:database-id`, `:state`, `:url` and `:commit-oid`. Throws
  `:invalid-request` when GitHub refuses the review, for example an approval of
  your own pull request or a line outside the diff. The review and its comments
  are created together or not at all."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/PrReviewOptions] schema/ReviewRef]}
  [opts]
  (error/check-options! :pr-review! schema/PrReviewOptions opts)
  (check-rule! :pr-review! (args/pr-review-problem opts))
  (let [response (api* :pr-review! (merge (common opts) (args/pr-review opts)))]
    (parsed :pr-review! {} schema/ReviewRef (resource/review-ref (:body response)))))

(defn pr-merge!
  "Merge a pull request now.

  - `:repo`, `:number` (required)
  - `:method` `:merge`, `:squash` or `:rebase` (required)
  - `:head-oid` full id of the commit that the branch must have. Give it, because
    someone can push after you read the changes.
  - `:title`, `:message` text of the new commit (default: GitHub's). They do not
    apply to `:rebase`.

  Returns `:oid`, the new commit on the base branch. The branch of the pull
  request stays, unless the repository deletes merged branches.

  Throws `:conflict` when GitHub cannot merge it, for example because of merge
  conflicts, missing requirements, or another head than `:head-oid`. Does not
  use a merge queue, auto-merge or administrator rights. After `:timeout` or
  `:unavailable` it can be merged."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/PrMergeOptions] schema/Merged]}
  [opts]
  (error/check-options! :pr-merge! schema/PrMergeOptions opts)
  (check-rule! :pr-merge! (args/pr-merge-problem opts))
  (let [response (api* :pr-merge! (merge (common opts) (args/pr-merge opts)))]
    (parsed :pr-merge! {} schema/Merged (resource/merged (:body response)))))

(defn pr-auto-merge!
  "Turn on auto-merge: GitHub merges the pull request when its requirements are
  met, such as reviews and checks.

  - `:repo`, `:number` (required)
  - `:method` `:merge`, `:squash` or `:rebase` (required, except with `:disable?`)
  - `:head-oid` full id of the commit that the branch must have. GitHub refuses
    auto-merge for another head, and a later push turns it off.
  - `:disable?` turn auto-merge off

  Returns `:enabled?` and `:method`. Throws `:invalid-request` when the repository
  does not allow auto-merge, or when the pull request can be merged now. Then
  use `pr-merge!`."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/PrAutoMergeOptions] schema/AutoMerge]}
  [{:keys [method head-oid disable?] :as opts}]
  (error/check-options! :pr-auto-merge! schema/PrAutoMergeOptions opts)
  (check-rule! :pr-auto-merge! (args/pr-auto-merge-problem opts))
  (let [{:keys [id]} (fetch :pr-auto-merge! opts (args/pr-view opts) schema/Pr
                            resource/parse-one resource/pr-fields [:id])
        query (if disable? args/disable-auto-merge-mutation args/auto-merge-mutation)
        data (graphql* :pr-auto-merge!
                       (cond-> (assoc (common opts)
                                      :query query
                                      :variables (cond-> {:id id}
                                                   method (assoc :method ({:merge "MERGE"
                                                                           :squash "SQUASH"
                                                                           :rebase "REBASE"} method))
                                                   head-oid (assoc :head head-oid)))
                         (:host (args/repo-api opts "")) (assoc :host (:host (args/repo-api opts "")))))
        pull-request (get-in data [(if disable? "disablePullRequestAutoMerge"
                                       "enablePullRequestAutoMerge")
                                   "pullRequest"])
        request (when (map? pull-request) (get pull-request "autoMergeRequest"))]
    ;; Turning it on must leave a request, and turning it off must remove it.
    ;; Anything else is not the answer that the caller relies on.
    (parsed :pr-auto-merge! {} schema/AutoMerge
            (when (and (map? pull-request)
                       (if disable? (nil? request) (map? request)))
              {:enabled? (some? request)
               :method (some-> request (get "mergeMethod") parse/enum)}))))

(defn- rest-change!
  "Send a REST request and convert the resource in the response."
  [op opts request schema convert id-key]
  (let [response (api* op (merge (common opts) request))]
    (parsed op {} schema (resource/one convert id-key (:body response)))))

(defn label-create!
  "Create a label in a repository.

  - `:repo`, `:name` (required)
  - `:color` six hexadecimal digits without `#` (default: GitHub's)
  - `:description`

  Returns the label as in `label-list`. Throws `:conflict` when it exists."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/LabelCreateOptions] schema/Label]}
  [opts]
  (error/check-options! :label-create! schema/LabelCreateOptions opts)
  (rest-change! :label-create! opts (args/label-create opts)
                schema/Label resource/rest-label "name"))

(defn label-edit!
  "Change a label of a repository.

  - `:repo`, `:name` (required)
  - `:new-name`, `:color`, `:description`. At least one is required.

  Issues and pull requests keep a label that gets a new name. Returns the label as
  in `label-list`. Throws `:conflict` when `:new-name` exists."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/LabelEditOptions] schema/Label]}
  [opts]
  (error/check-options! :label-edit! schema/LabelEditOptions opts)
  (check-rule! :label-edit! (args/change-problem [:new-name :color :description] opts))
  (rest-change! :label-edit! opts (args/label-edit opts)
                schema/Label resource/rest-label "name"))

(defn milestone-create!
  "Create a milestone.

  - `:repo`, `:title` (required)
  - `:description`
  - `:due-on` such as `\"2026-12-31T12:00:00Z\"`. GitHub can change the time of day.

  Returns the milestone as in `milestone-list`. Throws `:conflict` when the title
  exists."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/MilestoneCreateOptions] schema/MilestoneDetail]}
  [opts]
  (error/check-options! :milestone-create! schema/MilestoneCreateOptions opts)
  (rest-change! :milestone-create! opts (args/milestone-create opts)
                schema/MilestoneDetail resource/rest-milestone "number"))

(defn milestone-edit!
  "Change, close or reopen a milestone.

  - `:repo`, `:number` (required)
  - `:title`, `:description`, `:state` `:open` or `:closed`, and `:due-on`, which
    is a time, or nil to remove it. At least one is required.

  Returns the milestone as in `milestone-list`."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/MilestoneEditOptions] schema/MilestoneDetail]}
  [opts]
  (error/check-options! :milestone-edit! schema/MilestoneEditOptions opts)
  (check-rule! :milestone-edit!
               (args/change-problem [:title :description :due-on :state] opts))
  (rest-change! :milestone-edit! opts (args/milestone-edit opts)
                schema/MilestoneDetail resource/rest-milestone "number"))

(defn- release-change! [op {:keys [tag] :as opts} args in]
  (let [result (gh-in op opts args in)]
    (parsed op result schema/ReleaseRef
            (when-let [url (parse/url-line (:out result))]
              {:tag-name tag :url url}))))

(defn release-create!
  "Create a release, and publish it unless `:draft?` is true.

  - `:repo`, `:tag` (required)
  - `:target` branch or full commit id for a new tag. Without it the tag must be
    on GitHub, or else this throws `:not-found`. GitHub ignores it for a tag that
    exists.
  - `:name` title of the release
  - `:body` Markdown (default: empty)
  - `:generate-notes?` let GitHub add notes from the merged pull requests, and a
    title when there is no `:name`
  - `:draft?`, `:prerelease?` (default: false)
  - `:latest?` (default: GitHub decides from date and version)

  Returns `:tag-name` and `:url`. Throws `:conflict` when the tag has a release.
  After `:timeout` or `:unavailable` the release can exist. Files cannot be
  attached."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/ReleaseCreateOptions] schema/ReleaseRef]}
  [{:keys [body] :or {body ""} :as opts}]
  (error/check-options! :release-create! schema/ReleaseCreateOptions opts)
  (release-change! :release-create! opts (args/release-create opts) body))

(defn release-edit!
  "Change a release. Only the given options change.

  - `:repo`, `:tag` (required)
  - `:name`, `:body`, `:draft?`, `:prerelease?`, `:latest?`. At least one is
    required. `:draft? false` publishes a draft, and GitHub then creates a missing
    tag.

  Returns `:tag-name` and `:url`."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/ReleaseEditOptions] schema/ReleaseRef]}
  [{:keys [body] :as opts}]
  (error/check-options! :release-edit! schema/ReleaseEditOptions opts)
  (check-rule! :release-edit!
               (args/change-problem [:name :body :draft? :prerelease? :latest?] opts))
  (release-change! :release-edit! opts (args/release-edit opts) body))

(defn run-rerun!
  "Run a workflow run again, or one of its jobs.

  - `:repo` (required)
  - `:run-id` or `:job-id` (one of them is required)
  - `:failed?` only the jobs that failed, and those that depend on them
  - `:debug?` with debug logging

  Returns `{:accepted? true}`. The new attempt starts later, with the same run
  id. Throws `:forbidden` or `:conflict` when the run cannot run again, for
  example because it has not finished."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/RunRerunOptions] schema/Accepted]}
  [opts]
  (error/check-options! :run-rerun! schema/RunRerunOptions opts)
  (check-rule! :run-rerun! (args/run-rerun-problem opts))
  (api* :run-rerun! (merge (common opts) (args/run-rerun opts)))
  {:accepted? true})

(defn run-cancel!
  "Cancel a workflow run.

  - `:repo`, `:run-id` (required)

  Returns `{:accepted? true}`. The run stops later. Throws `:conflict` when it
  has finished."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/RunChangeOptions] schema/Accepted]}
  [opts]
  (error/check-options! :run-cancel! schema/RunChangeOptions opts)
  (api* :run-cancel! (merge (common opts) (args/run-cancel opts)))
  {:accepted? true})

(defn workflow-run!
  "Start a workflow that has a `workflow_dispatch` trigger.

  - `:repo` (required)
  - `:workflow` file name, name or id, as a string (required)
  - `:ref` branch or tag that has the version of the workflow to run (required)
  - `:inputs` map of input names to values, all strings

  Returns `:run-id` and `:url`, or nil when GitHub does not name the run. Use
  `run-view` with the id to follow it. After `:timeout` or `:unavailable` the run
  can exist."
  {:clj-gh/effect :write
   :malli/schema [:=> [:cat schema/WorkflowRunOptions] [:maybe schema/RunRef]]}
  [{:keys [inputs] :or {inputs {}} :as opts}]
  (error/check-options! :workflow-run! schema/WorkflowRunOptions opts)
  (let [result (gh-in :workflow-run! opts (args/workflow-run opts)
                      (encode-body :workflow-run! [:inputs] inputs))]
    (when-not (= "" (:out result))
      (parsed :workflow-run! result schema/RunRef (parse/run-url (:out result))))))
