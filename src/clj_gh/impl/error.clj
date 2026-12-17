(ns clj-gh.impl.error
  "Builds structured errors and classifies gh failures."
  (:require [clj-gh.impl.check :as check]
            [clj-gh.impl.redact :as redact]
            [clojure.string :as str]))

(defn error
  "An exception with the data described by `clj-gh.schema/ErrorData`.

  Known token values in `:secrets` are removed from the text and the key is
  dropped."
  ([op kind message data] (error op kind message data nil))
  ([op kind message {:keys [secrets] :as data} cause]
   (let [clean #(redact/redact secrets %)
         message (clean message)
         data (dissoc data :secrets)]
     (ex-info message
              (merge (cond-> data
                       (:args data) (update :args #(redact/redact-args secrets %))
                       (:out data) (update :out clean)
                       (:err data) (update :err clean))
                     {:type :clj-gh/error :kind kind :op op :message message})
              cause))))

(defn http-status
  "The HTTP status that gh reported on stderr, or nil. gh has two forms of this
  text, because some of its commands use another GraphQL client."
  [err]
  (some-> (re-find #"\b(?:HTTP|non-200 OK status code:) (\d{3})\b" err) second parse-long))

(defn- short-status
  "The second form has the whole response as a quoted string. Keep its message."
  [line]
  (str/replace line #"non-200 OK status code: (\d{3}).*"
               (fn [[text status]]
                 (let [[_ message] (re-find #"\\\"message\\\": ?\\\"([^\"\\]+)" text)]
                   (cond-> (str "HTTP " status) message (str ": " message))))))

(def ^:private editor-setting
  "gh refuses to create an issue or a pull request without a terminal when the user
  has this setting. No flag or variable turns it off."
  #"prefer_editor_prompt configuration are not supported")

(def ^:private patterns
  ;; Matched in order against stderr, before the HTTP status. GraphQL reports
  ;; errors with status 200, so text is the only signal.
  [[#"(?i)rate limit" :rate-limited]
   [#"(?m)'.*' not found$|Could not resolve to an? |(?m)^release not found$|^the owner handle .* was not recognized" :not-found]
   [#"(?m)^a pull request for branch .* already exists:|can't be (?:closed|reopened) because it was already merged|is closed\. Only draft pull requests" :conflict]
   [#"No commits between |Head ref must be a branch" :invalid-request]
   [#"HTTP 422\b[\s\S]*already exists" :conflict]
   [#"doesn't exist in the repo .*--verify-tag|could not find any workflows named " :not-found]
   [#"not a git repository|no git remotes found|none of the git remotes configured" :no-repository]
   [#"error connecting to|dial (?:tcp|unix)|i/o timeout|TLS handshake timeout|connection reset by peer" :unavailable]
   ;; The connection ended after gh sent the request.
   [#"(?m)(?:^|: )(?:unexpected )?EOF$|broken pipe|http2: client connection lost|http2: server sent GOAWAY" :unavailable]
   [#"(?m)^unexpected end of JSON input$|^invalid character .* looking for beginning of value$" :parse-failed]
   [editor-setting :unsupported-setting]])

(defn- status-kind [status]
  (cond
    (nil? status) nil
    (= 401 status) :unauthenticated
    (= 403 status) :forbidden
    (#{404 410} status) :not-found
    ;; GitHub answers 405 when a pull request cannot be merged in its state.
    (#{405 409} status) :conflict
    (= 429 status) :rate-limited
    (#{400 422} status) :invalid-request
    (<= 500 status 599) :unavailable))

(def ^:private graphql-types
  {"NOT_FOUND" :not-found
   "FORBIDDEN" :forbidden
   "INSUFFICIENT_SCOPES" :forbidden
   "RATE_LIMITED" :rate-limited
   "SERVICE_UNAVAILABLE" :unavailable
   "INTERNAL" :unavailable})

(defn- graphql-kind
  "The error kind for a GraphQL response. GitHub sends these with status 200.
  Errors in the query itself have no type."
  [{:keys [status body]}]
  (when-let [error (and (= 200 status) (map? body) (first (get body "errors")))]
    (let [{:strs [type message]} error]
      (cond
        (contains? graphql-types type) (graphql-types type)
        (re-find #"(?i)^something went wrong" (str message)) :unavailable
        :else :invalid-request))))

(defn- exists-kind
  "GitHub reports a name that is taken with status 422."
  [{:keys [status body]}]
  (when (and (= 422 status) (map? body)
             (some #(and (map? %) (= "already_exists" (get % "code")))
                   (let [errors (get body "errors")] (when (sequential? errors) errors))))
    :conflict))

(defn classify
  "The error kind for a failed gh command. Exit status 4 means that gh has no
  credentials."
  [{:keys [exit err response]}]
  (or (when (= 4 exit) :unauthenticated)
      (graphql-kind response)
      (exists-kind response)
      (some (fn [[re kind]] (when (re-find re err) kind)) patterns)
      (status-kind (http-status err))
      :command-failed))

(defn summary
  "The line of gh output that best describes a failure."
  [{:keys [err exit]}]
  (let [line (first (remove #(or (str/blank? %) (str/starts-with? % "hint:"))
                            (str/split-lines err)))]
    (cond
      (nil? line) (str "gh exited with status " exit)
      (re-find editor-setting err)
      (str "gh cannot do this without a terminal while prefer_editor_prompt is "
           "enabled. Nothing was sent. Change it with "
           "`gh config set prefer_editor_prompt disabled`")
      :else (short-status (str/replace line #"^(?:gh|GraphQL): " "")))))

(defn command-error
  "The exception for a gh command that exited with a failure status.

  `parse-response` gets the output after redaction. Its result, if any, is
  `:response` and replaces `:out`."
  ([op result] (command-error op result (constantly nil)))
  ([op {:keys [out err secrets] :as result} parse-response]
   (let [response (parse-response (redact/redact secrets out))
         status (or (http-status err) (:status response))]
     (error op (classify (assoc result :response response)) (summary result)
            (cond-> result
              status (assoc :http-status status)
              response (-> (dissoc :out) (assoc :response response)))))))

(defn check-options!
  "Throw `:invalid-options` unless `opts` matches `schema`."
  [op schema opts]
  (when-let [found (seq (check/problems schema [] opts))]
    (throw (error op :invalid-options
                  (str "Invalid options: " (check/describe found))
                  {:problems (vec found)}))))

(defn reject!
  "Throw `:invalid-options` for the option at `path`."
  [op path message]
  (throw (error op :invalid-options
                (str "Invalid options: " (pr-str path) " " message)
                {:problems [{:path path :problem :invalid :message message}]})))
