(ns clj-gh.live-test
  "Opt-in checks against GitHub with the user's gh login. Read only."
  (:require [clj-gh.core :as gh]
            [clj-gh.schema :as schema]
            [clojure.test :refer [deftest is]]
            [malli.core :as m]))

(deftest auth-status
  (let [status (gh/auth-status {:timeout-ms 30000})]
    ;; Do not print the value on failure. It names the user's accounts.
    (is (true? (m/validate schema/AuthStatus status)))
    (is (true? (boolean (some #(= :success (:state %)) (:accounts status)))))))

(deftest api
  (let [response (gh/api {:path "repos/cli/cli/license" :timeout-ms 30000})]
    (is (m/validate schema/Response response))
    (is (= "LICENSE" (get-in response [:body "name"]))))
  (let [pages (gh/api-pages {:path "repos/cli/cli/labels" :query {:per_page 50}
                             :timeout-ms 60000})]
    (is (< 1 (count pages)))
    (is (every? vector? pages))))

(deftest graphql
  (is (= {"repository" {"name" "cli"}}
         (gh/graphql {:query "query($n: String!) {repository(owner: \"cli\", name: $n) {name}}"
                      :variables {:n "cli"} :timeout-ms 30000})))
  (let [pages (gh/graphql-pages
               {:query "query($endCursor: String) {
                         repository(owner: \"cli\", name: \"cli\") {
                           labels(first: 50, after: $endCursor) {
                             nodes {name} pageInfo {hasNextPage endCursor}}}}"
                :timeout-ms 60000})]
    (is (< 1 (count pages)))
    (is (m/validate schema/GraphqlPages pages))))

(deftest missing-repository
  (let [data (try (gh/api {:path "repos/cli/no-such-repository-clj-gh"
                           :timeout-ms 30000})
                  nil
                  (catch Exception e (gh/error-data e)))]
    (is (= {:kind :not-found :http-status 404}
           (select-keys data [:kind :http-status])))))
