(ns clj-gh.core
  "GitHub as data, through the gh command. Each operation takes one options map
  and returns plain Clojure data, or throws an `ex-info` whose data matches
  `clj-gh.schema/ErrorData`.

  Authentication is gh's own. The library never reads or returns a token.

  Every operation accepts these options:

  - `:cwd` directory to run in (default: the directory of this process)
  - `:env` map of environment variables to add
  - `:program` gh executable (default: \"gh\")
  - `:timeout-ms` stop gh after this long (default: no limit)"
  (:require [cheshire.core :as json]
            [clj-gh.impl.args :as args]
            [clj-gh.impl.error :as error]
            [clj-gh.impl.parse :as parse]
            [clj-gh.impl.process :as process]
            [clj-gh.impl.redact :as redact]
            [clj-gh.impl.resource :as resource]
            [clj-gh.schema :as schema]))

(defn- common [opts]
  (select-keys opts [:cwd :env :program :timeout-ms]))

(defn- gh [op opts & args]
  (process/run-ok op (assoc (common opts) :args (vec args))))

(defn- parsed [op result value]
  (if (some? value)
    value
    (throw (error/error op :parse-failed "Unexpected output from gh" result))))

(defn error-data
  "The structured data of an exception thrown by this library, or nil for any
  other exception."
  [e]
  (let [data (ex-data e)]
    (when (= :clj-gh/error (:type data)) data)))

(defn exec
  "Run any gh command. This is the low-level escape hatch.

  - `:args` vector of arguments, passed without a shell (required)
  - `:in` text for standard input
  - `:check?` throw when the exit status is not zero (default true)

  Returns `{:args :exit :out :err}`. The output of `gh auth` commands has
  credentials removed, and `gh auth token` is refused with `:invalid-options`."
  {:malli/schema [:=> [:cat schema/ExecOptions] schema/ExecResult]}
  [{:keys [args] :as opts}]
  (error/check-options! :exec schema/ExecOptions opts)
  (when (redact/prints-credentials? args)
    (throw (error/error :exec :invalid-options
                        "Commands that print credentials are not supported"
                        {:args args})))
  (let [run (if (:check? opts true) process/run-ok process/run)
        {:keys [secrets] :as result}
        (run :exec (assoc (common opts) :args args :in (:in opts)))]
    (cond-> (dissoc result :secrets)
      (redact/auth-command? args)
      (-> (update :out #(redact/redact secrets %))
          (update :err #(redact/redact secrets %))))))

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
    (parsed op result (parse/response (:out result)))))

(defn- api* [op opts]
  (request op opts (args/api opts)
           (when (contains? opts :body)
             (encode-body op [:body] (:body opts)))))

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
  {:malli/schema [:=> [:cat schema/ApiOptions] schema/Response]}
  [opts]
  (error/check-options! :api schema/ApiOptions opts)
  (api* :api opts))

(defn api!
  "Change something through the GitHub REST API. Like `api`, and also:

  - `:method` `:post`, `:put`, `:patch` or `:delete` (required)
  - `:body` data to send as JSON

  The request is sent once. After `:timeout` or `:unavailable` the change may
  have happened, so inspect the resource before trying again."
  {:malli/schema [:=> [:cat schema/ApiMutationOptions] schema/Response]}
  [opts]
  (error/check-options! :api! schema/ApiMutationOptions opts)
  (api* :api! opts))

(defn api-pages
  "Read every page of a REST resource. Takes the options of `api`.

  Returns a vector with the body of each page. There is no limit on the number
  of pages. `:query {:per_page 100}` reduces the number of requests."
  {:malli/schema [:=> [:cat schema/ApiOptions] schema/Pages]}
  [opts]
  (error/check-options! :api-pages schema/ApiOptions opts)
  (let [result (apply gh :api-pages opts
                      (into (args/api opts) ["--paginate" "--slurp"]))
        pages (:value (parse/json (:out result)))]
    (parsed :api-pages result (when (vector? pages) pages))))

(defn- graphql* [op {:keys [query variables operation-name] :as opts}]
  (let [body (encode-body op [:variables]
                          (cond-> {:query query :variables (or variables {})}
                            operation-name (assoc :operationName operation-name)))
        response (request op opts
                          (args/api (-> (select-keys opts [:headers :host])
                                        (assoc :path "graphql" :method :post :body nil)))
                          body)
        data (get (:body response) "data")]
    (parsed op {:args ["api" "graphql"]} (when (map? data) data))))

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
  {:malli/schema [:=> [:cat schema/GraphqlOptions] schema/GraphqlData]}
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
  {:malli/schema [:=> [:cat schema/GraphqlOptions] schema/GraphqlData]}
  [opts]
  (error/check-options! :graphql! schema/GraphqlOptions opts)
  (graphql* :graphql! opts))

(defn graphql-pages
  "Read every page of a GraphQL connection.

  Takes the options of `graphql` except `:operation-name`. The query must declare
  an `$endCursor: String` variable, use it as `after`, and select
  `pageInfo {hasNextPage endCursor}`. Variables must be strings, integers,
  booleans or nil.

  Returns a vector with the `data` of each page. There is no limit on the number
  of pages."
  {:malli/schema [:=> [:cat schema/GraphqlPagesOptions] schema/GraphqlPages]}
  [{:keys [query] :as opts}]
  (error/check-options! :graphql-pages schema/GraphqlPagesOptions opts)
  (when (args/mutation? query)
    (reject-query! :graphql-pages "must not define a mutation"))
  (when-not (args/paginated? query)
    (reject-query! :graphql-pages "must use $endCursor and select pageInfo {hasNextPage endCursor}"))
  (let [result (apply gh :graphql-pages opts (args/graphql-pages opts))
        pages (:value (parse/json (:out result)))]
    (parsed :graphql-pages result
            (when (and (vector? pages) (every? #(map? (get % "data")) pages))
              (mapv #(get % "data") pages)))))

(defn auth-status
  "List the accounts that gh knows and test each one.

  - `:host` only this host

  Returns `{:accounts [...]}`, empty when nobody is logged in. Each account has
  `:host`, `:login`, `:active?`, `:state`, `:error`, `:scopes`, `:git-protocol`
  and `:token-source`. `:state` is `:success` when the account works. A failed
  login or an unreachable host is reported in `:state` and `:error`, not thrown.
  `:token-source` names where gh found the token, never the token."
  {:malli/schema [:=> [:cat schema/AuthStatusOptions] schema/AuthStatus]}
  [{:keys [host] :as opts}]
  (error/check-options! :auth-status schema/AuthStatusOptions opts)
  (let [result (apply gh :auth-status opts
                      (cond-> ["auth" "status" "--json=hosts"]
                        host (conj (str "--hostname=" host))))]
    (update (parsed :auth-status result (parse/auth-status (:out result)))
            :accounts
            (partial mapv (fn [account]
                            (update account :error
                                    #(some->> % (redact/redact (:secrets result)))))))))

(defn- fetch
  "Run a gh command with `--json` and normalize its output with `parse`, which is
  `resource/parse-one` or `resource/parse-many`."
  [op opts args parse table fields]
  (let [result (apply gh op opts (conj args (resource/json-flag table fields)))]
    (parsed op result (parse table fields (:out result)))))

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
  - `:search` GitHub search query
  - `:limit` maximum number of issues (default: gh's, which is 30). When the
    result has this many issues, there can be more.
  - `:fields` vector of fields to return

  Returns a vector of maps with the requested fields. The default is every field
  except `:body`, `:comments`, `:id` and `:pinned?`."
  {:malli/schema [:=> [:cat schema/IssueListOptions] schema/Issues]}
  [{:keys [fields] :or {fields issue-list-fields} :as opts}]
  (error/check-options! :issue-list schema/IssueListOptions opts)
  (fetch :issue-list opts (args/issue-list opts)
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
  {:malli/schema [:=> [:cat schema/IssueViewOptions] schema/Issue]}
  [{:keys [fields] :or {fields (conj issue-list-fields :body)} :as opts}]
  (error/check-options! :issue-view schema/IssueViewOptions opts)
  (fetch :issue-view opts (args/issue-view opts)
         resource/parse-one resource/issue-fields fields))

(defn issue-comments
  "Read all comments of an issue or pull request, oldest first.

  - `:number` (required)
  - `:repo` as in `issue-list`

  Returns a vector of maps with `:id`, `:url`, `:author`, `:author-association`,
  `:body` and `:created-at`. `:author` is nil when the account is gone."
  {:malli/schema [:=> [:cat schema/IssueCommentsOptions] schema/Comments]}
  [opts]
  (error/check-options! :issue-comments schema/IssueCommentsOptions opts)
  (:comments (fetch :issue-comments opts (args/issue-view opts)
                    resource/parse-one resource/issue-fields [:comments])))
