(ns clj-gh.impl.args-test
  (:require [clj-gh.impl.args :as args]
            [clojure.test :refer [are deftest is]]))

(deftest query-string
  (are [params expected] (= expected (args/query-string params))
    {} ""
    {:state :open "per_page" 100 :a true} "a=true&per_page=100&state=open"
    {:q "is:open a&b=c ☃+"} "q=is%3Aopen+a%26b%3Dc+%E2%98%83%2B"))

(deftest api
  (are [opts expected] (= expected (args/api opts))
    {:path "user"} ["api" "--method=GET" "user"]
    {:path "a" :query {}} ["api" "--method=GET" "a"]
    {:path "a" :query {:b "-x"} :headers {"Accept" "t"} :host "h"}
    ["api" "--method=GET" "--header=Accept: t" "--hostname=h" "a?b=-x"]
    {:path "a" :method :patch :body nil} ["api" "--method=PATCH" "--input=-" "a"])
  (is (= ["api" "--method=DELETE" "a"] (args/api {:path "a" :method :delete}))))
