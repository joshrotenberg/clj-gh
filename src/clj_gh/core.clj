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
  (:require [clj-gh.impl.error :as error]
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
