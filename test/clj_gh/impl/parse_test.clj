(ns clj-gh.impl.parse-test
  (:require [clj-gh.impl.args :as args]
            [clj-gh.impl.parse :as parse]
            [clojure.test :refer [are deftest is testing]])
  (:import [java.util Locale]))

(deftest json
  (are [in out] (= out (parse/json in))
    "{\"a\":[1,null]}" {:value {"a" [1 nil]}}
    "null" {:value nil}
    "[]" {:value []}
    "" nil
    "{\"a\":" nil
    "no" nil))

(deftest json-arrays-are-not-lazy
  (is (vector? (:value (parse/json "[1]"))))
  (is (nil? (parse/json "[1, 2"))))

(deftest response
  (let [parse #(parse/response (str "HTTP/2.0 200 OK\n" %1 "\r\n\r\n" %2))
        json "Content-Type: application/json; charset=utf-8"]
    (is (= {:status 200 :headers {"content-type" "application/json; charset=utf-8"
                                  "link" "<https://x/?a=b>; rel=\"next\""}
            :body {"a" 1}}
           (parse (str json "\r\nLink: <https://x/?a=b>; rel=\"next\"") "{\"a\":1}")))
    (testing "raw content is text, even when it holds JSON"
      (is (= "{\"a\":1}\r\n\r\n"
             (:body (parse "Content-Type: application/vnd.github.raw+json; charset=utf-8"
                           "{\"a\":1}\r\n\r\n")))))
    (is (= {:status 200 :headers {"x" ""} :body nil} (parse "X: " "")))
    (testing "unexpected output"
      (is (nil? (parse json "{\"a\":")))
      (is (nil? (parse/response "")))
      (is (nil? (parse/response "{}")))
      (is (nil? (parse/response "garbage\r\n\r\n{}"))))))

(deftest auth-status
  (is (= {:accounts []} (parse/auth-status "{\"hosts\":{}}")))
  (is (nil? (parse/auth-status "{}")))
  (is (nil? (parse/auth-status "not json"))))

(deftest results-do-not-depend-on-the-language-of-the-user
  ;; In Turkish, the lower case of I is not i, and the upper case of i is not I.
  (let [default (Locale/getDefault)]
    (try
      (Locale/setDefault (Locale/forLanguageTag "tr"))
      (is (= :mergeable-issue (parse/enum "MERGEABLE_ISSUE")))
      (is (= {"if-match" "I"} (:headers (parse/response "HTTP/2.0 200 OK\r\nIF-MATCH: I\r\n\r\n{}"))))
      (is (= "--method=OPTIONS" (second (args/api {:path "x" :method :options}))))
      (finally (Locale/setDefault default)))))

(deftest page-infos
  (are [out expected] (= expected (parse/page-infos out))
    "[]" []
    "[{\"data\":{\"x\":{\"pageInfo\":{\"hasNextPage\":true,\"endCursor\":\"a\"}}}},{\"data\":{\"x\":{\"pageInfo\":{\"endCursor\":null,\"hasNextPage\":false}}}}]"
    [{:has-next-page true :end-cursor "a"} {:has-next-page false}]
    ;; Keys named like the fields outside pageInfo do not count.
    "[{\"data\":{\"hasNextPage\":true,\"endCursor\":\"x\",\"s\":\"pageInfo\"}}]" [{}]
    ;; Strings with brackets and escaped quotes.
    "[{\"data\":{\"t\":\"{[\\\"]}\",\"x\":{\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":\"b\"}}}}]"
    [{:has-next-page false :end-cursor "b"}]
    ;; Nested objects and arrays before and around pageInfo.
    "[{\"data\":{\"x\":{\"nodes\":[{\"a\":{\"b\":[1,{\"c\":null}]}}],\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":\"n\"},\"after\":{\"z\":1}}}}]"
    [{:has-next-page false :end-cursor "n"}]
    ;; Like gh, a later pageInfo fills in what an earlier one lacked.
    "[{\"data\":{\"a\":{\"pageInfo\":{\"hasNextPage\":true,\"endCursor\":null}},\"b\":{\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":\"c\"}}}}]"
    [{:has-next-page false :end-cursor "c"}]))
