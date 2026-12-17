(ns clj-gh.impl.parse-test
  (:require [clj-gh.impl.parse :as parse]
            [clojure.test :refer [are deftest is]]))

(deftest json
  (are [in out] (= out (parse/json in))
    "{\"a\":[1,null]}" {:value {"a" [1 nil]}}
    "null" {:value nil}
    "[]" {:value []}
    "" nil
    "{\"a\":" nil
    "no" nil))

(deftest auth-status
  (is (= {:accounts []} (parse/auth-status "{\"hosts\":{}}")))
  (is (nil? (parse/auth-status "{}")))
  (is (nil? (parse/auth-status "not json"))))
