(ns clj-gh.impl.parse
  "Pure functions from gh output to data. A function returns nil when the
  output does not have the expected form."
  (:require [cheshire.core :as json]
            [clojure.string :as str])
  (:import [java.util Locale]))

(defn- lower-case
  "`str/lower-case` uses the language of the user. In Turkish, I does not become i."
  [s]
  (.toLowerCase ^String s Locale/ROOT))

;; Conversions return a value of an unexpected type as it is. The contract check
;; in `clj-gh.core` then reports it.

(defn text
  "A string, or nil for gh's empty string in place of a missing value."
  [s]
  (when-not (and (string? s) (str/blank? s)) s))

(defn enum
  "\"NOT_PLANNED\" to :not-planned."
  [s]
  (let [s (text s)]
    (if (and (string? s) (re-matches #"[A-Za-z][A-Za-z0-9_-]*" s))
      (-> s lower-case (str/replace "_" "-") keyword)
      s)))

(defn item-url
  "The issue or pull request that gh names with its URL on stdout."
  [out]
  (when-let [[url number] (re-find #"https?://\S+/(?:issues|pull)/(\d+)(?=\s*\z)" out)]
    {:number (parse-long number) :url url}))

(defn url-line
  "The URL that is all of the output."
  [out]
  (second (re-matches #"(https?://\S+)\s*" out)))

(defn run-url
  "The workflow run that gh names with its URL on stdout."
  [out]
  (when-let [[url id] (re-matches #"(?:https?://\S+/actions/runs/(\d+))" (or (url-line out) ""))]
    {:run-id (parse-long id) :url url}))

(defn comment-url
  "The comment that a URL names. GitHub has no other field for its number in the
  output of gh."
  [s]
  (when-let [[url id] (re-find #"https?://\S+#issuecomment-(\d+)(?=\s*\z)" (str s))]
    {:database-id (parse-long id) :url url}))

(defn state-change
  "Whether a gh command that closes, reopens or marks as ready changed the state.
  gh explains this on stderr."
  [err]
  (cond
    (re-find #"(?m)^\S+ (?:(?:Closed|Reopened) (?:issue|pull request) |Pull request \S+#\d+ is (?:converted to|marked as) )" err) {:changed? true}
    (re-find #"(?m)^\S+ (?:Issue|Pull request) .* is already (?:closed|open|\"in draft\"|\"ready for review\")$" err) {:changed? false}))

(defn json
  "Parse one JSON document with string keys. Return `{:value v}`, or nil when
  `s` is not JSON. The wrapper tells a JSON null from a failure."
  [s]
  (when-not (str/blank? s)
    (try
      ;; The strict parser, because the other one reads arrays lazily and would
      ;; throw after this function returned.
      {:value (json/parse-string-strict s)}
      (catch Exception _ nil))))

(def ^:private json-token
  #"\"[^\"\\]*+(?:\\.[^\"\\]*+)*+\"|[\[\]{}]|true|false|null|-?[0-9][0-9.eE+-]*")

(defn page-infos
  "For each page of `gh api graphql --paginate --slurp` output, what gh read to
  decide whether to request another page: `{:has-next-page b :end-cursor s}`.
  gh uses the first `hasNextPage` and `endCursor` inside an object named
  `pageInfo`, in the order of the response text. Parsed maps lose that order,
  so this reads the tokens as gh does. A key that gh did not find is absent.
  Strings are compared as they appear in the text, without unescaping."
  [out]
  (loop [[token & more] (re-seq json-token out)
         stack [] idx 0 last-key nil context nil
         page nil pages []]
    (if (nil? token)
      pages
      (let [in-object? (= \{ (peek stack))
            ;; Depth 1 is the array of pages. A page starts at depth 2.
            page-start? (and (= token "{") (= 1 (count stack)))
            page-end? (and (= token "}") (= 2 (count stack)))]
        (case token
          ("{" "[")
          (recur more (conj stack (first token)) 0 last-key last-key
                 (if page-start? {} page) pages)
          ("}" "]")
          (recur more (pop stack) 0 last-key nil
                 (if page-end? nil page) (if page-end? (conj pages page) pages))
          (let [key? (and in-object? (even? idx))
                value (when (str/starts-with? token "\"")
                        (subs token 1 (dec (count token))))
                found (when (and page (not key?) (= "pageInfo" context)
                                 (not (and (contains? page :has-next-page)
                                           (contains? page :end-cursor))))
                        ;; Like gh, a later value replaces an earlier one
                        ;; until both are found.
                        (cond
                          (and (= "hasNextPage" last-key) (#{"true" "false"} token))
                          [:has-next-page (= "true" token)]
                          (and (= "endCursor" last-key) value)
                          [:end-cursor value]))]
            (recur more stack (inc idx) (if key? value last-key) context
                   (if found (conj page found) page) pages)))))))

(defn- headers [lines]
  (into {}
        (keep #(when-let [[_ k v] (re-matches #"([^:]+):\s*(.*)" %)]
                 [(lower-case k) v]))
        lines))

(defn response
  "Parse `gh api --include` output. A body with a JSON content type is parsed,
  any other body is a string, and an empty body is nil."
  [out]
  (when-let [end (str/index-of out "\r\n\r\n")]
    (let [[status-line & header-lines] (str/split (subs out 0 end) #"\r?\n")
          body (subs out (+ end 4))
          headers (headers header-lines)
          json? (re-find #"^application/json\b" (get headers "content-type" ""))
          parsed (cond
                   (= "" body) {:value nil}
                   json? (json body)
                   :else {:value body})]
      (when-let [[_ status] (re-find #"^HTTP/\S+ (\d{3})" status-line)]
        (when parsed
          {:status (parse-long status)
           :headers headers
           :body (:value parsed)})))))

(defn- account [{:strs [host login active state error scopes gitProtocol tokenSource]}]
  {:host host
   :login (text login)
   :active? active
   :state (enum state)
   :error (text error)
   :scopes (if (string? scopes)
             (vec (remove str/blank? (str/split scopes #",\s*")))
             scopes)
   :git-protocol (enum gitProtocol)
   :token-source (text tokenSource)})

(defn auth-status
  "Parse `gh auth status --json hosts`. Only known keys are copied, so a token
  cannot pass through."
  [out]
  (let [hosts (get-in (json out) [:value "hosts"])]
    (when (and (map? hosts) (every? vector? (vals hosts)))
      {:accounts (vec (for [[_ accounts] (sort-by key hosts)
                            a accounts]
                        (account a)))})))
