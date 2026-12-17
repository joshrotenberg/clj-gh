(ns clj-gh.impl.redact
  "Removes credentials from text."
  (:require [clojure.string :as str])
  (:import [java.util Locale]))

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

(def ^:private plain-headers
  "Request headers whose values are kept. Any other header can hold a credential."
  #{"accept" "content-type" "x-github-api-version"})

(defn- header
  "The `[name value]` of a header argument, `--header=N: V`, or nil."
  [arg]
  (when-let [[_ name value] (re-matches #"(?s)(?:--header=|-H)?([!#$%&'*+.^_`|~0-9A-Za-z-]+):\s*(.*)" arg)]
    [name value]))

(defn- header-values
  "Indexes of `args` that are header values: `--header=N: V` itself, or the
  argument after `-H` or `--header`."
  [args]
  (keep-indexed
   (fn [i arg]
     (cond
       (str/starts-with? arg "--header=") i
       (and (pos? i) (#{"-H" "--header"} (nth args (dec i)))) i
       (and (str/starts-with? arg "-H") (< 2 (count arg))) i))
   args))

(defn- secret-header? [arg]
  (when-let [[name value] (header arg)]
    (when-not (or (contains? plain-headers (.toLowerCase ^String name Locale/ROOT)) (str/blank? value))
      value)))

(defn header-secrets
  "The values of request headers in `args` that can hold a credential, as
  secrets for `redact`. Short values are ignored, as in `secrets`."
  [args]
  (->> (header-values args)
       (keep #(secret-header? (nth args %)))
       (filter #(<= 8 (count %)))
       distinct
       vec))

(defn redact-args
  "`args` with `redact` applied to each, and the values of request headers other
  than `plain-headers` replaced, whatever their length."
  [secrets args]
  (let [headers (set (header-values args))]
    (vec (map-indexed
          (fn [i arg]
            (let [arg (redact secrets arg)]
              (if (and (headers i) (secret-header? arg))
                (let [[_ prefix] (re-matches #"(?s)(.*?:\s*).*" arg)]
                  (str prefix "REDACTED"))
                arg)))
          args))))

(defn- words [args]
  (remove #(str/starts-with? % "-") args))

(defn auth-command? [args]
  (= "auth" (first (words args))))

(defn prints-credentials?
  "Whether a gh command exists to print a credential: `gh auth token`,
  `gh auth git-credential`, or `gh config get` of a token that gh keeps in its
  configuration file."
  [args]
  (let [[command & more :as words] (words args)]
    (boolean (or (and (auth-command? args)
                      (some #{"token" "git-credential"} words))
                 (and (= "config" command) (= "get" (first more))
                      (some #(re-find #"(?i)token" %) (rest more)))))))
