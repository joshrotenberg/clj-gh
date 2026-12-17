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

(defn- encode-body [op body]
  (try
    (json/generate-string body)
    (catch Exception _
      ;; The cause is dropped, because its message can contain the value.
      (throw (error/error op :invalid-options
                          "Invalid options: [:body] must be JSON data"
                          {:problems [{:path [:body] :problem :invalid
                                       :expected :json}]})))))

(defn- api* [op opts]
  (let [args (into (args/api opts) ["--include"])
        result (process/run-ok
                op (cond-> (assoc (common opts)
                                  :args args
                                  :parse-response parse/response)
                     (contains? opts :body)
                     (assoc :in (encode-body op (:body opts)))))]
    (parsed op result (parse/response (:out result)))))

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
