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

(defn- page
  "A page of `viewer.repositories` as GitHub sends it."
  [n has-next cursor]
  {"data" {"viewer" {"repositories" {"nodes" [{"name" (str "r" n)}]
                                     "pageInfo" {"hasNextPage" has-next
                                                 "endCursor" cursor}}}}})

(defn- data [p] (get p "data"))

(deftest graphql-pages
  (let [pages [(page 1 true "c1") (page 2 false "c2")]]
    (with-gh [dir [{:out (json/generate-string pages)}
                   {:out "[{\"data\":null}]"}
                   {:out "[]"}]]
      (let [opts {:program (fake/program dir) :query paged :variables {:x 1}}]
        (is (= (mapv data pages) (valid schema/GraphqlPages (gh/graphql-pages opts))))
        (is (= ["api" "graphql" "--paginate" "--slurp" (str "--raw-field=query=" paged)
                "--field=x=1"]
               (:args (first (fake/calls dir)))))
        (testing "unexpected output"
          (is (= :parse-failed (:kind (failure #(gh/graphql-pages opts)))))
          (is (= :parse-failed (:kind (failure #(gh/graphql-pages opts))))))))))

(deftest graphql-pages-must-reach-the-last-page
  ;; gh stops without an error when it finds no cursor for the next page.
  (are [pages] (let [out (json/generate-string pages)]
                 (with-gh [dir [{:out out}]]
                   (let [data (failure #(gh/graphql-pages {:program (fake/program dir)
                                                           :query paged}))]
                     (and (is (= :incomplete (:kind data)))
                          (is (= pages (:pages data)))
                          (is (not (contains? data :out)))))))
    [(page 1 true nil)]
    [(page 1 true "c1") (page 2 true nil)]
    [(page 1 true "")]
    [{"data" {"viewer" {"repositories" {"nodes" []}}}}]
    [{"data" {"viewer" {"repositories" {"pageInfo" {"endCursor" "c1"}}}}}]
    [{"data" {"viewer" nil}}]))

(deftest graphql-pages-with-errors
  (let [error {"type" "NOT_FOUND" "path" ["viewer"] "message" "Could not resolve"}
        pages [(page 1 true "c1") (assoc (page 2 false nil) "errors" [error])]]
    (testing "a page with errors and exit status 0"
      (with-gh [dir [{:out (json/generate-string pages)}]]
        (let [data (failure #(gh/graphql-pages {:program (fake/program dir) :query paged}))]
          (is (= {:kind :not-found :message "Could not resolve"}
                 (select-keys data [:kind :message])))
          (is (= pages (:pages data))))))
    (testing "gh fails on the second page"
      (with-gh [dir [{:out (str "[" (json/generate-string (page 1 true "c1")) ",")
                      :err "gh: HTTP 502\n" :exit 1}]]
        (is (= :unavailable
               (:kind (failure #(gh/graphql-pages {:program (fake/program dir)
                                                   :query paged})))))))))

(deftest graphql-pages-errors-have-no-credentials
  (let [canary "c4nary-token-value"
        pages [(assoc-in (page 1 true nil) ["data" "viewer" "repositories" "nodes" 0 "name"]
                         (str canary " ghp_echoed1 Authorization: x"))]]
    (with-gh [dir [{:out (json/generate-string pages)}
                   {:out (json/generate-string (assoc-in pages [0 "errors"]
                                                         [{"message" (str "bad " canary)}]))}]]
      (doseq [_ (range 2)]
        (let [data (failure #(gh/graphql-pages {:program (fake/program dir) :query paged
                                                :env {"GH_TOKEN" canary}}))]
          (is (vector? (:pages data)))
          (is (not (re-find #"c4nary|ghp_echoed" (pr-str data)))))))))

(deftest graphql-pages-with-long-strings
  (let [body (apply str (repeat 200000 "a\\\""))
        pages [(assoc-in (page 1 false "c") ["data" "viewer" "repositories" "nodes" 0 "name"] body)]]
    (with-gh [dir [{:out (json/generate-string pages)}]]
      (is (= body (get-in (gh/graphql-pages {:program (fake/program dir) :query paged})
                          [0 "viewer" "repositories" "nodes" 0 "name"]))))))
