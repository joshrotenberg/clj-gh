(ns clj-gh.impl.args
  "Pure functions from options to gh argument vectors."
  (:require [clojure.string :as str])
  (:import [java.net URLEncoder]
           [java.util Locale]))

(defn- upper-case
  "`str/upper-case` uses the language of the user. In Turkish, i does not become I."
  [s]
  (.toUpperCase ^String s Locale/ROOT))

(defn- text [v]
  (if (keyword? v) (subs (str v) 1) (str v)))

(defn- encode [v]
  (URLEncoder/encode ^String (text v) "UTF-8"))

(defn query-string
  "Encode a map of query parameters, in key order."
  [params]
  (str/join "&" (for [[k v] (sort-by (comp text key) params)]
                  (str (encode k) "=" (encode v)))))

(def ^:private graphql-text
  ;; Block strings, strings and comments. Matching goes from left to right, so a
  ;; quote inside a comment does not start a string.
  #"\"{3}[\s\S]*?(?<!\\)\"{3}|\"(?:[^\"\\\r\n]|\\.)*+\"|#[^\r\n]*")

(defn mutation?
  "Whether a GraphQL document defines a mutation."
  [document]
  (let [tokens (re-seq #"[{}]|[_A-Za-z][_0-9A-Za-z]*"
                       (str/replace document graphql-text " "))]
    (loop [depth 0
           [token & more] tokens]
      (case token
        nil false
        "{" (recur (inc depth) more)
        "}" (recur (dec depth) more)
        "mutation" (or (not (pos? depth)) (recur depth more))
        (recur depth more)))))

(defn- child?
  "Whether `index` is directly inside the selection set that opens at `open`."
  [^String code open index]
  (= 1 (reduce (fn [d c]
                 (let [d (case c \{ (inc d) \} (dec d) d)]
                   (if (zero? d) (reduced 0) d)))
               1 (subs code (inc open) index))))

(defn paginated?
  "Whether a GraphQL document has the parts that gh needs to request the next
  page: a nullable `$endCursor: String` variable and a field with the argument
  `after: $endCursor` that selects `pageInfo {hasNextPage endCursor}`. gh
  follows the first `pageInfo` of the response, so the document must not select
  another one before it. Comments and strings do not count. Without these parts
  gh can stop early and report no error."
  [document]
  (let [code (str/replace document graphql-text " ")
        after (re-matcher #"\bafter\s*:\s*\$endCursor\b" code)
        ;; The selection set after the arguments, which can hold input objects.
        open (when (.find after)
               (some->> (str/index-of code ")" (.end after)) (str/index-of code "{")))
        ;; The first pageInfo in the document, not an alias and not aliased.
        page-info (re-matcher #"(?<!:\s{0,99})\bpageInfo\s*\{([^{}]*)\}" code)
        found? (.find page-info)
        any (re-matcher #"\bpageInfo\b" code)]
    (boolean
     (and (re-find #"\$endCursor\s*:\s*String\b(?!\s*!)" code)
          open found?
          (.find any)
          (= (.start any) (.start page-info))
          ;; It is a field of the connection that takes the cursor.
          (< open (.start page-info))
          (child? code open (.start page-info))
          (re-find #"\bhasNextPage\b" (.group page-info 1))
          (re-find #"\bendCursor\b" (.group page-info 1))))))

(defn graphql-pages
  "Arguments for a paginated GraphQL query. Strings use --raw-field, because
  --field reads files and replaces placeholders."
  [{:keys [query variables headers host]}]
  (-> ["api" "graphql" "--paginate" "--slurp"]
      (into (for [[k v] (sort headers)] (str "--header=" k ": " v)))
      (cond-> host (conj (str "--hostname=" host)))
      (conj (str "--raw-field=query=" query))
      (into (for [[k v] (sort-by (comp text key) variables)]
              (if (or (string? v) (keyword? v))
                (str "--raw-field=" (text k) "=" (text v))
                (str "--field=" (text k) "=" (if (nil? v) "null" v)))))))

(defn api
  "Arguments for `gh api`. The method is always explicit, because gh changes
  its default when a request has a body."
  [{:keys [path method query headers host] :or {method :get} :as opts}]
  (-> ["api" (str "--method=" (upper-case (name method)))]
      (into (for [[k v] (sort headers)] (str "--header=" k ": " v)))
      (cond->
       host (conj (str "--hostname=" host))
       (contains? opts :body) (conj "--input=-"))
      (conj (cond-> path
              (seq query) (str "?" (query-string query))))))

(defn- list-value
  "Quote a value for a flag that gh splits at commas."
  [s]
  (str "\"" (str/replace s "\"" "\"\"") "\""))

(defn- repo-flag [{:keys [repo]}]
  (when repo [(str "--repo=" repo)]))

(defn- list-filters
  "The options that issue and pull request lists share."
  [{:keys [state labels assignee author search limit] :as opts}]
  (-> (vec (repo-flag opts))
      (cond-> state (conj (str "--state=" (name state))))
      (into (map #(str "--label=" (list-value %))) labels)
      (cond->
       assignee (conj (str "--assignee=" assignee))
       author (conj (str "--author=" author))
       search (conj (str "--search=" search))
       limit (conj (str "--limit=" limit)))))

(defn issue-list [{:keys [mention milestone] :as opts}]
  (-> ["issue" "list"]
      (into (list-filters opts))
      (cond->
       mention (conj (str "--mention=" mention))
       milestone (conj (str "--milestone=" milestone)))))

(defn issue-view [{:keys [number] :as opts}]
  (-> ["issue" "view" (str number)] (into (repo-flag opts))))

(defn pr-list [{:keys [base head draft?] :as opts}]
  (-> ["pr" "list"]
      (into (list-filters opts))
      (cond->
       base (conj (str "--base=" base))
       head (conj (str "--head=" head))
       (some? draft?) (conj (str "--draft=" draft?)))))

(defn pr-view [{:keys [number] :as opts}]
  (-> ["pr" "view" (str number)] (into (repo-flag opts))))

(defn pr-diff [{:keys [number] :as opts}]
  (-> ["pr" "diff" (str number) "--color=never"] (into (repo-flag opts))))

(defn pr-checks [{:keys [number required?] :as opts}]
  (-> ["pr" "checks" (str number)]
      (into (repo-flag opts))
      (cond-> required? (conj "--required"))))

(defn repo-api
  "Options for `api` with a path below the repository. Without `:repo`, gh fills
  in the repository of the working directory."
  [{:keys [repo]} path]
  (let [parts (some-> repo (str/split #"/"))
        [owner name] (or (take-last 2 parts) ["{owner}" "{repo}"])]
    (cond-> {:path (str "repos/" owner "/" name "/" path)}
      (= 3 (count parts)) (assoc :host (first parts)))))

(defn- native-enum
  ":in-progress to \"in_progress\"."
  [k]
  (str/replace (name k) "-" "_"))

(defn repo-view [{:keys [repo]}]
  (cond-> ["repo" "view"] repo (conj repo)))

(defn repo-list [{:keys [owner visibility archived? fork? language topics limit]}]
  (-> ["repo" "list"]
      (cond->
       owner (conj owner)
       visibility (conj (str "--visibility=" (name visibility)))
       (some? archived?) (conj (if archived? "--archived" "--no-archived"))
       (some? fork?) (conj (if fork? "--fork" "--source"))
       language (conj (str "--language=" language))
       limit (conj (str "--limit=" limit)))
      (into (map #(str "--topic=" (list-value %))) topics)))

(defn run-list [{:keys [workflow branch commit event status user limit] :as opts}]
  (-> ["run" "list"]
      (into (repo-flag opts))
      (cond->
       workflow (conj (str "--workflow=" workflow))
       branch (conj (str "--branch=" branch))
       commit (conj (str "--commit=" commit))
       event (conj (str "--event=" (native-enum event)))
       status (conj (str "--status=" (native-enum status)))
       user (conj (str "--user=" user))
       limit (conj (str "--limit=" limit)))))

(defn run-view [{:keys [run-id attempt] :as opts}]
  (-> ["run" "view" (str run-id)]
      (into (repo-flag opts))
      (cond-> attempt (conj (str "--attempt=" attempt)))))

(defn run-log [{:keys [run-id job-id failed? attempt] :as opts}]
  (-> ["run" "view" (str run-id)]
      (into (repo-flag opts))
      (cond->
       job-id (conj (str "--job=" job-id))
       attempt (conj (str "--attempt=" attempt)))
      (conj (if failed? "--log-failed" "--log"))))

(defn run-rerun-problem [{:keys [run-id job-id failed?]}]
  (cond
    (= (boolean run-id) (boolean job-id)) [[:run-id] "or :job-id is required, not both"]
    (and job-id failed?) [[:failed?] "does not apply to :job-id"]))

(defn run-rerun
  "Options for `api!`."
  [{:keys [run-id job-id failed? debug?] :as opts}]
  (assoc (repo-api opts (cond
                          job-id (str "actions/jobs/" job-id "/rerun")
                          failed? (str "actions/runs/" run-id "/rerun-failed-jobs")
                          :else (str "actions/runs/" run-id "/rerun")))
         :method :post
         :body (cond-> {} debug? (assoc :enable_debug_logging true))))

(defn run-cancel
  "Options for `api!`."
  [{:keys [run-id] :as opts}]
  (assoc (repo-api opts (str "actions/runs/" run-id "/cancel")) :method :post))

(defn pr-auto-merge-problem [{:keys [method disable? head-oid]}]
  (cond
    (and disable? (or method head-oid))
    [[(if method :method :head-oid)] "does not apply to :disable?"]
    (and (not disable?) (not method)) [[:method] "is required"]))

(def auto-merge-mutation
  "mutation($id: ID!, $method: PullRequestMergeMethod!, $head: GitObjectID) {
  enablePullRequestAutoMerge(input: {pullRequestId: $id, mergeMethod: $method, expectedHeadOid: $head}) {
    pullRequest { autoMergeRequest { mergeMethod } } } }")

(def disable-auto-merge-mutation
  "mutation($id: ID!) {
  disablePullRequestAutoMerge(input: {pullRequestId: $id}) {
    pullRequest { autoMergeRequest { mergeMethod } } } }")

(defn release-list [{:keys [drafts? prereleases? limit] :as opts}]
  (-> ["release" "list"]
      (into (repo-flag opts))
      (cond->
       (false? drafts?) (conj "--exclude-drafts")
       (false? prereleases?) (conj "--exclude-pre-releases")
       limit (conj (str "--limit=" limit)))))

(defn release-view [{:keys [tag] :as opts}]
  (-> (cond-> ["release" "view"] tag (conj tag))
      (into (repo-flag opts))))

(defn release-download-problem [{:keys [tag patterns archive]}]
  (cond
    (and patterns archive) [[:archive] "does not apply with :patterns"]
    (not (or tag patterns archive)) [[:tag] "or :patterns or :archive is required"]))

(defn release-download
  "`dir` is the absolute directory."
  [{:keys [tag patterns archive] :as opts} dir]
  (-> (cond-> ["release" "download"] tag (conj tag))
      (into (repo-flag opts))
      (conj (str "--dir=" dir))
      (into (for [p patterns] (str "--pattern=" p)))
      (cond-> archive (conj (str "--archive=" (name archive))))))

;; Mutations. Long text goes to standard input.

(defn- list-flags [flag values]
  (map #(str flag "=" (list-value %)) values))

(defn issue-create
  "Without `:assignees`. See `clj-gh.core/issue-create!`."
  [{:keys [title labels milestone] :as opts}]
  (-> ["issue" "create"]
      (into (repo-flag opts))
      (conj (str "--title=" title) "--body-file=-")
      (into (list-flags "--label" labels))
      (cond-> milestone (conj (str "--milestone=" milestone)))))

(def ^:private issue-changes
  [:title :body :add-labels :remove-labels :add-assignees :remove-assignees :milestone])

(defn change-problem
  "A problem when `opts` has none of the options `changes`."
  [changes opts]
  (when-not (some #(contains? opts %) changes)
    [[] (str "needs at least one of " (str/join " " changes))]))

(defn issue-edit-problem [opts]
  (change-problem issue-changes opts))

(defn- edit [command {:keys [number title body add-labels remove-labels add-assignees
                             remove-assignees milestone]
                      :as opts}]
  (-> [command "edit" (str number)]
      (into (repo-flag opts))
      (cond->
       title (conj (str "--title=" title))
       body (conj "--body-file=-")
       milestone (conj (str "--milestone=" milestone))
       (and (contains? opts :milestone) (nil? milestone)) (conj "--remove-milestone"))
      (into (list-flags "--add-label" add-labels))
      (into (list-flags "--remove-label" remove-labels))
      (into (list-flags "--add-assignee" add-assignees))
      (into (list-flags "--remove-assignee" remove-assignees))))

(defn issue-edit [opts]
  (edit "issue" opts))

(defn issue-close [{:keys [number reason] :as opts}]
  (-> ["issue" "close" (str number)]
      (into (repo-flag opts))
      (cond-> reason (conj (str "--reason=" (str/replace (name reason) "-" " "))))))

(defn issue-reopen [{:keys [number] :as opts}]
  (-> ["issue" "reopen" (str number)] (into (repo-flag opts))))

(defn issue-comment [{:keys [number] :as opts}]
  (-> ["issue" "comment" (str number)]
      (into (repo-flag opts))
      (conj "--body-file=-")))

(defn pr-create
  "gh does not push, because `--head` is always given."
  [{:keys [head base title draft? maintainer-edit? labels assignees reviewers milestone]
    :or {maintainer-edit? true}
    :as opts}]
  (-> ["pr" "create"]
      (into (repo-flag opts))
      (conj (str "--head=" head) (str "--base=" base) (str "--title=" title)
            "--body-file=-")
      (cond->
       draft? (conj "--draft")
       (not maintainer-edit?) (conj "--no-maintainer-edit"))
      (into (list-flags "--label" labels))
      (into (list-flags "--assignee" assignees))
      (into (list-flags "--reviewer" reviewers))
      (cond-> milestone (conj (str "--milestone=" milestone)))))

(defn pr-edit-problem [opts]
  (change-problem (conj issue-changes :base :add-reviewers :remove-reviewers) opts))

(defn pr-edit [{:keys [base add-reviewers remove-reviewers] :as opts}]
  (-> (edit "pr" opts)
      (cond-> base (conj (str "--base=" base)))
      (into (list-flags "--add-reviewer" add-reviewers))
      (into (list-flags "--remove-reviewer" remove-reviewers))))

(defn pr-state [command {:keys [number] :as opts}]
  (-> ["pr" command (str number)] (into (repo-flag opts))))

(defn pr-ready [{:keys [undo?] :as opts}]
  (cond-> (pr-state "ready" opts) undo? (conj "--undo")))

(defn pr-review-problem [{:keys [event body comments]}]
  (or (when (and (not= :approve event) (nil? body))
        [[:body] (str "is required for " event)])
      (first (keep-indexed
              (fn [i {:keys [line side start-line start-side]}]
                (cond
                  ;; Lines of the two sides count in different files.
                  (and start-line (>= start-line line)
                       (= (or start-side side :right) (or side :right)))
                  [[:comments i :start-line] "must be before :line"]
                  (and start-side (not start-line))
                  [[:comments i :start-side] "needs :start-line"]))
              comments))))

(defn- review-comment [{:keys [path body line side start-line start-side]}]
  (cond-> {:path path :body body :line line
           :side (upper-case (name (or side :right)))}
    start-line (assoc :start_line start-line
                      :start_side (upper-case (name (or start-side side :right))))))

(defn pr-review
  "Options for `api!`."
  [{:keys [number event body comments commit-oid] :as opts}]
  (assoc (repo-api opts (str "pulls/" number "/reviews"))
         :method :post
         :body (cond-> {:event (upper-case (native-enum event))}
                 body (assoc :body body)
                 comments (assoc :comments (mapv review-comment comments))
                 commit-oid (assoc :commit_id commit-oid))))

(defn pr-merge-problem [{:keys [method] :as opts}]
  (when (= :rebase method)
    (when-let [option (some #(when (contains? opts %) %) [:title :message])]
      [[option] "does not apply to :rebase"])))

(defn pr-merge
  "Options for `api!`."
  [{:keys [number method head-oid title message] :as opts}]
  (assoc (repo-api opts (str "pulls/" number "/merge"))
         :method :put
         :body (cond-> {:merge_method (name method)}
                 head-oid (assoc :sha head-oid)
                 title (assoc :commit_title title)
                 message (assoc :commit_message message))))

(defn- path-segment [s]
  (str/replace (encode s) "+" "%20"))

(defn- present
  "The entries of `opts` in `names`, with GitHub's names as the keys."
  [names opts]
  (into {} (for [[k json-name] names :when (contains? opts k)]
             [json-name (get opts k)])))

(defn label-create
  "Options for `api!`."
  [opts]
  (assoc (repo-api opts "labels")
         :method :post
         :body (present {:name "name" :color "color" :description "description"} opts)))

(defn label-edit
  "Options for `api!`."
  [{:keys [name] :as opts}]
  (assoc (repo-api opts (str "labels/" (path-segment name)))
         :method :patch
         :body (present {:new-name "new_name" :color "color" :description "description"}
                        opts)))

(def ^:private milestone-names
  {:title "title" :description "description" :due-on "due_on" :state "state"})

(defn milestone-create
  "Options for `api!`."
  [opts]
  (assoc (repo-api opts "milestones") :method :post :body (present milestone-names opts)))

(defn milestone-edit
  "Options for `api!`."
  [{:keys [number] :as opts}]
  (assoc (repo-api opts (str "milestones/" number))
         :method :patch
         :body (present milestone-names opts)))

(defn- boolean-flags [names opts]
  (for [[k flag] names :when (contains? opts k)]
    (str flag "=" (get opts k))))

(def ^:private release-flags
  [[:draft? "--draft"] [:prerelease? "--prerelease"] [:latest? "--latest"]])

(defn release-create [{:keys [tag target name generate-notes?] :as opts}]
  (-> ["release" "create" tag]
      (into (repo-flag opts))
      (conj (if target (str "--target=" target) "--verify-tag") "--notes-file=-")
      (cond->
       name (conj (str "--title=" name))
       generate-notes? (conj "--generate-notes"))
      (into (boolean-flags release-flags opts))))

(defn release-edit [{:keys [tag name body] :as opts}]
  (-> ["release" "edit" tag]
      (into (repo-flag opts))
      (cond->
       name (conj (str "--title=" name))
       body (conj "--notes-file=-"))
      (into (boolean-flags release-flags opts))))

(defn workflow-run [{:keys [workflow ref] :as opts}]
  (-> ["workflow" "run" workflow]
      (into (repo-flag opts))
      (conj (str "--ref=" ref) "--json")))
