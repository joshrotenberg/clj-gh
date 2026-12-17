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
