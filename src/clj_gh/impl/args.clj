(ns clj-gh.impl.args
  "Pure functions from options to gh argument vectors."
  (:require [clojure.string :as str])
  (:import [java.net URLEncoder]))

(defn- text [v]
  (if (keyword? v) (subs (str v) 1) (str v)))

(defn query-string
  "Encode a map of query parameters, in key order."
  [params]
  (let [encode #(URLEncoder/encode ^String (text %) "UTF-8")]
    (str/join "&" (for [[k v] (sort-by (comp text key) params)]
                    (str (encode k) "=" (encode v))))))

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

(defn paginated?
  "Whether a GraphQL document has the parts that gh needs to request the next
  page. Without them gh stops after the first page and reports no error."
  [document]
  (every? #(str/includes? document %) ["$endCursor" "pageInfo" "hasNextPage"]))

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
  (-> ["api" (str "--method=" (str/upper-case (name method)))]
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

;; Mutations. Long text goes to standard input.

(defn- list-flags [flag values]
  (map #(str flag "=" (list-value %)) values))

(defn issue-create [{:keys [title labels assignees milestone] :as opts}]
  (-> ["issue" "create"]
      (into (repo-flag opts))
      (conj (str "--title=" title) "--body-file=-")
      (into (list-flags "--label" labels))
      (into (list-flags "--assignee" assignees))
      (cond-> milestone (conj (str "--milestone=" milestone)))))

(def ^:private issue-changes
  [:title :body :add-labels :remove-labels :add-assignees :remove-assignees :milestone])

(defn issue-edit-problem [opts]
  (when-not (some #(contains? opts %) issue-changes)
    [[] (str "needs at least one of " (str/join " " issue-changes))]))

(defn issue-edit [{:keys [number title body add-labels remove-labels add-assignees
                          remove-assignees milestone]
                   :as opts}]
  (-> ["issue" "edit" (str number)]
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
