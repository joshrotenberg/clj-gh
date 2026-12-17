(ns clj-gh.impl.parse
  "Pure functions from gh output to data. A function returns nil when the
  output does not have the expected form."
  (:require [cheshire.core :as json]
            [clojure.string :as str]))

(defn json
  "Parse one JSON document with string keys. Return `{:value v}`, or nil when
  `s` is not JSON. The wrapper tells a JSON null from a failure."
  [s]
  (when-not (str/blank? s)
    (try
      {:value (json/parse-string s)}
      (catch Exception _ nil))))

(defn- non-blank [s]
  (when-not (str/blank? s) s))

(defn- account [{:strs [host login active state error scopes gitProtocol tokenSource]}]
  {:host host
   :login (non-blank login)
   :active? (boolean active)
   :state (keyword state)
   :error (non-blank error)
   :scopes (when scopes (vec (remove str/blank? (str/split scopes #",\s*"))))
   :git-protocol (some-> (non-blank gitProtocol) keyword)
   :token-source (non-blank tokenSource)})

(defn auth-status
  "Parse `gh auth status --json hosts`. Only known keys are copied, so a token
  cannot pass through."
  [out]
  (let [hosts (get-in (json out) [:value "hosts"])]
    (when (map? hosts)
      {:accounts (vec (for [[_ accounts] (sort-by key hosts)
                            a accounts]
                        (account a)))})))
