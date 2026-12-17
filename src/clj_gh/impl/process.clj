(ns clj-gh.impl.process
  "Runs gh. All process execution in the library goes through `run`."
  (:require [babashka.process :as p]
            [clj-gh.impl.error :as error]
            [clj-gh.impl.redact :as redact])
  (:import [java.io File IOException]))

(def ^:private output-variables
  ;; These add request logs or terminal formatting to the output.
  ["GH_DEBUG" "DEBUG" "GH_FORCE_TTY" "CLICOLOR_FORCE"])

(def ^:private repository-variables
  ;; These select a repository and take priority over the working directory.
  ["GH_REPO" "GIT_DIR" "GIT_WORK_TREE" "GIT_COMMON_DIR"])

(defn environment
  "The complete environment for a gh process.

  With an explicit `:cwd`, inherited variables that select another repository
  are removed. Entries in `:env` win over everything."
  [inherited {:keys [cwd env]}]
  (merge (cond-> (apply dissoc inherited output-variables)
           cwd (as-> m (apply dissoc m repository-variables)))
         {"GH_PROMPT_DISABLED" "1"
          "GH_NO_UPDATE_NOTIFIER" "1"
          "GH_NO_EXTENSION_UPDATE_NOTIFIER" "1"
          "GH_SPINNER_DISABLED" "1"
          "NO_COLOR" "1"
          ;; gh runs git for some commands.
          "GIT_TERMINAL_PROMPT" "0"
          "LANGUAGE" "C"}
         env))

(defn- start [op {:keys [cwd program args in]} env secrets]
  (when (and cwd (not (.isDirectory (File. ^String cwd))))
    (throw (error/error op :invalid-cwd (str "Not a directory: " cwd) {:cwd cwd})))
  (try
    (p/process (into [program] args)
               (cond-> {:in (or in "")
                        :in-enc "UTF-8"
                        :out :string
                        :out-enc "UTF-8"
                        :err :string
                        :err-enc "UTF-8"
                        :env env}
                 cwd (assoc :dir cwd)))
    (catch IOException e
      (throw (error/error op :program-not-found
                          (str "Cannot run program: " program)
                          (cond-> {:args args :secrets secrets}
                            cwd (assoc :cwd cwd))
                          e)))))

(defn run
  "Run gh and return `{:args :exit :out :err :secrets}` with any exit status.

  `opts` takes the common options, `:args` and `:in`. Throws when the process
  cannot start or exceeds `:timeout-ms`. `:secrets` holds known token values,
  from the environment and from request headers, for redaction. A caller must remove it."
  [op {:keys [cwd args timeout-ms] :as opts}]
  (let [env (environment (into {} (System/getenv)) opts)
        secrets (into (redact/secrets env) (redact/header-secrets args))
        process (start op (update opts :program #(or % "gh")) env secrets)
        result (if timeout-ms
                 (deref process timeout-ms ::timeout)
                 @process)]
    (if (= ::timeout result)
      (do (p/destroy-tree process)
          (throw (error/error op :timeout
                              (str "gh did not finish within " timeout-ms " ms")
                              (cond-> {:args args :timeout-ms timeout-ms
                                       :secrets secrets}
                                cwd (assoc :cwd cwd)))))
      {:args args
       :exit (:exit result)
       :out (:out result)
       :err (:err result)
       :secrets secrets})))

(defn run-ok
  "Like `run`, but throw a classified error when the exit status is not zero.
  `:parse-response` in `opts` is passed to `error/command-error`."
  [op {:keys [cwd parse-response] :or {parse-response (constantly nil)} :as opts}]
  (let [result (run op opts)]
    (if (zero? (:exit result))
      result
      (throw (error/command-error
              op (cond-> result cwd (assoc :cwd cwd)) parse-response)))))
