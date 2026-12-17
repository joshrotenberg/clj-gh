(ns clj-gh.graphql-test
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as schema]
            [clojure.test :refer [are deftest is testing]]))

(defn- http [body]
  (str "HTTP/2.0 200 OK\nContent-Type: application/json; charset=utf-8\r\n\r\n" body))

(def ^:private paged
  "query($endCursor: String) {viewer {repositories(first: 1, after: $endCursor) {nodes {name} pageInfo {hasNextPage endCursor}}}}")

(deftest graphql
  (with-gh [dir (repeat 2 {:out (http "{\"data\":{\"a\":{\"b\":null}}}")})]
    (let [opts {:program (fake/program dir)}]
      (is (= {"a" {"b" nil}}
             (valid schema/GraphqlData
                    (gh/graphql (assoc opts :query "query Q($x: I) { a \"☃\" }"
                                       :variables {:x {:ids [1 2] "s" "@file {owner}"}}
                                       :operation-name "Q")))))
      (gh/graphql! (assoc opts :query "mutation { a }" :host "ghe.example"))
      (let [[query mutation] (fake/calls dir)]
        (is (= ["api" "--method=POST" "--input=-" "graphql" "--include"] (:args query)))
        (is (= {"query" "query Q($x: I) { a \"☃\" }"
                "variables" {"x" {"ids" [1 2] "s" "@file {owner}"}}
                "operationName" "Q"}
               (json/parse-string (:in query))))
        (is (= ["api" "--method=POST" "--hostname=ghe.example" "--input=-" "graphql" "--include"]
               (:args mutation)))
        (is (= {"query" "mutation { a }" "variables" {}}
               (json/parse-string (:in mutation))))))))

(deftest partial-data-is-an-error
  ;; Response from GitHub through gh 2.107.0.
  (let [message "Could not resolve to a Repository with the name 'cli/nope-xyz'."]
    (with-gh [dir [{:out (http (json/generate-string
                                {:data {:a {:name "cli"} :b nil}
                                 :errors [{:type "NOT_FOUND" :path ["b"] :message message}]}))
                    :err (str "gh: " message "\n") :exit 1}]]
      (let [data (failure #(gh/graphql {:program (fake/program dir) :query "{a b}"}))]
        (is (= {:kind :not-found :op :graphql :http-status 200 :message message}
               (select-keys data [:kind :op :http-status :message])))
        (is (= {"a" {"name" "cli"} "b" nil} (get-in data [:response :body "data"])))))))

(deftest invalid-options
  (with-gh [dir []]
    (are [f opts] (= :invalid-options
                     (:kind (failure #(f (assoc opts :program (fake/program dir))))))
      gh/graphql {}
      gh/graphql {:query "mutation { a }"}
      gh/graphql {:query "{a}" :variables {"not a name" 1}}
      gh/graphql {:query "{a}" :variables {:x (Object.)}}
      gh/graphql-pages {:query "{a}"}
      gh/graphql-pages {:query (str "mutation M { b } " paged)}
      gh/graphql-pages {:query paged :variables {:x {:nested 1}}}
      gh/graphql-pages {:query paged :operation-name "A"})
    (is (empty? (fake/calls dir)))))

(deftest graphql-pages
  (with-gh [dir [{:out "[{\"data\":{\"n\":1}},{\"data\":{\"n\":2}}]"}
                 {:out "[{\"data\":null}]"}]]
    (let [opts {:program (fake/program dir) :query paged :variables {:x 1}}]
      (is (= [{"n" 1} {"n" 2}] (valid schema/GraphqlPages (gh/graphql-pages opts))))
      (is (= ["api" "graphql" "--paginate" "--slurp" (str "--raw-field=query=" paged)
              "--field=x=1"]
             (:args (first (fake/calls dir)))))
      (testing "unexpected output"
        (is (= :parse-failed (:kind (failure #(gh/graphql-pages opts)))))))))
