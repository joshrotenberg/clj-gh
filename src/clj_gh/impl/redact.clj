(ns clj-gh.impl.redact
  "Removes credentials from text."
  (:require [clojure.string :as str]))

(def ^:private token-variables
  ["GH_TOKEN" "GITHUB_TOKEN" "GH_ENTERPRISE_TOKEN" "GITHUB_ENTERPRISE_TOKEN"])

(defn secrets
  "Token values in an environment map. Very short values are ignored, because
  removing them would damage unrelated text."
  [env]
  (->> (map env token-variables)
       (filter #(<= 8 (count %)))
       distinct
       vec))

(defn redact
  "Remove known `secrets`, GitHub tokens, authorization headers and URL
  credentials from `s`."
  [secrets s]
  (-> (reduce #(str/replace %1 %2 "REDACTED") s secrets)
      (str/replace #"\b(?:gh[a-z]_|github_pat_)[A-Za-z0-9_.-]+" "REDACTED")
      (str/replace #"(?i)(authorization:\s*)[^\r\n]+" "$1REDACTED")
      (str/replace #"(?i)\b(https?://)[^/\s\"]+@" "$1REDACTED@")))

(defn- words [args]
  (remove #(str/starts-with? % "-") args))

(defn auth-command? [args]
  (= "auth" (first (words args))))

(defn prints-credentials?
  "Whether a gh command exists to print a credential."
  [args]
  (boolean (and (auth-command? args)
                (some #{"token" "git-credential"} (words args)))))
