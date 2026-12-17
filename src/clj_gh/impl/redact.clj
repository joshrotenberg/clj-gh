(ns clj-gh.impl.redact
  "Removes credentials from text."
  (:require [clojure.string :as str])
  (:import [java.util Locale]
           [java.util.regex Pattern]))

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

(defn- remove-secret
  "Replace `secret` in `s`. A value shorter than 8 characters is only replaced
  where it is not part of a longer word, so that it does not damage other text."
  [s ^String secret]
  (if (<= 8 (count secret))
    (str/replace s secret "REDACTED")
    (str/replace s (re-pattern (str "(?<![A-Za-z0-9_])" (Pattern/quote secret)
                                    "(?![A-Za-z0-9_])"))
                 "REDACTED")))

(defn redact-known
  "Remove known `secrets` from `s`, and nothing else."
  [secrets s]
  (reduce remove-secret s secrets))

(defn redact-output
  "Remove the known `secrets` of 8 characters or more from the output of a
  command. Shorter values can be harmless, such as `X-Format: json`, and removing
  them would damage data."
  [secrets s]
  (redact-known (filter #(<= 8 (count %)) secrets) s))

(defn redact
  "Remove known `secrets`, GitHub tokens, authorization headers and URL
  credentials from `s`."
  [secrets s]
  (-> (redact-known secrets s)
      (str/replace #"\b(?:gh[a-z]_|github_pat_)[A-Za-z0-9_.-]+" "REDACTED")
      (str/replace #"(?i)(authorization:\s*)[^\r\n]+" "$1REDACTED")
      (str/replace #"(?i)\b(https?://)[^/\s\"]+@" "$1REDACTED@")))

(def ^:private plain-headers
  "Request headers whose values are kept. Any other header can hold a credential."
  #{"accept" "content-type" "x-github-api-version"})

(def ^:private header-flag
  ;; `--header=V`, or `-H` alone, attached, with `=`, or after the boolean `-i`.
  #"(?s)(--header=|-i*H=?)(.*)")

(defn- header
  "The `[name value]` of the text of a header, `N: V`, or nil."
  [text]
  (when-let [[_ name value] (re-matches #"(?s)([!#$%&'*+.^_`|~0-9A-Za-z-]+):\s*(.*)" text)]
    [name value]))

(defn- header-values
  "The arguments that hold a header, as `[index prefix]`. The text of the header
  follows `prefix` in that argument. A flag without its value names the next
  argument, with an empty prefix."
  [args]
  (keep-indexed
   (fn [i arg]
     (let [previous (when (pos? i) (nth args (dec i)))
           [_ flag text] (re-matches header-flag arg)]
       (cond
         (and previous (or (= "--header" previous) (re-matches #"-i*H" previous))) [i ""]
         (and flag (seq text)) [i flag])))
   args))

(defn- secret-value
  "The value of a header that can hold a credential, or nil."
  [text]
  (when-let [[name value] (header text)]
    (when-not (or (contains? plain-headers (.toLowerCase ^String name Locale/ROOT))
                  (str/blank? value))
      value)))

(defn header-secrets
  "The values of request headers in `args` that can hold a credential, as
  secrets for `redact`. Values shorter than 4 characters are ignored, because no
  credential is that short and removing them would damage other text."
  [args]
  (->> (header-values args)
       (keep (fn [[i prefix]] (secret-value (subs (nth args i) (count prefix)))))
       (filter #(<= 4 (count %)))
       distinct
       vec))

(defn redact-args
  "`args` with `redact` applied to each, and the values of request headers other
  than `plain-headers` replaced, whatever their length."
  [secrets args]
  (let [headers (into {} (header-values args))]
    (vec (map-indexed
          (fn [i arg]
            (let [prefix (headers i)
                  text (when prefix (subs arg (count prefix)))]
              (if (and text (secret-value text))
                (let [[_ name] (re-matches #"(?s)(.*?:\s*).*" text)]
                  (str prefix name "REDACTED"))
                (redact secrets arg))))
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
