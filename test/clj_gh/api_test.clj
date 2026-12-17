(ns clj-gh.api-test
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as schema]
            [clojure.test :refer [are deftest is testing]]))

(defn- http
  "Output in the form of `gh api --include`, as gh 2.107.0 prints it."
  [status-line body]
  (str "HTTP/2.0 " status-line "\n"
       "Content-Type: application/json; charset=utf-8\r\n"
       "X-Ratelimit-Remaining: 4961\r\n\r\n" body))

(deftest api
  (with-gh [dir [{:out (http "200 OK" "[{\"full_name\":\"a/b\",\"odd key\":null}]")}]]
    (is (= {:status 200
            :headers {"content-type" "application/json; charset=utf-8"
                      "x-ratelimit-remaining" "4961"}
            :body [{"full_name" "a/b" "odd key" nil}]}
           (valid schema/Response
                  (gh/api {:program (fake/program dir) :path "user/repos"
                           :query {:per_page 1}}))))
    (is (= [{:args ["api" "--method=GET" "user/repos?per_page=1" "--include"] :in ""}]
           (map #(dissoc % :env) (fake/calls dir))))))

(deftest api-mutations
  (with-gh [dir [{:out (http "201 Created" "{\"number\":7}")}
                 {:out "HTTP/2.0 204 No Content\nServer: github.com\r\n\r\n"}]]
    (let [opts {:program (fake/program dir)}]
      (is (= {"number" 7}
             (:body (valid schema/Response
                           (gh/api! (assoc opts :method :post :path "repos/a/b/issues"
                                           :body {:title "☃ \"x\"" :labels ["l"]}))))))
      (is (= {:status 204 :body nil}
             (select-keys (gh/api! (assoc opts :method :delete :path "x"))
                          [:status :body])))
      (let [[post delete] (fake/calls dir)]
        (is (= ["api" "--method=POST" "--input=-" "repos/a/b/issues" "--include"]
               (:args post)))
        (is (= {"title" "☃ \"x\"" "labels" ["l"]} (json/parse-string (:in post))))
        (is (= {:args ["api" "--method=DELETE" "x" "--include"] :in ""}
               (dissoc delete :env)))))))

(deftest api-failures
  (testing "the response is part of the error and is redacted"
    (with-gh [dir [{:out (http "422 Unprocessable Entity"
                               "{\"message\":\"Validation Failed\",\"value\":\"ghp_abc123\"}")
                    :err "gh: Validation Failed (HTTP 422)\n" :exit 1}]]
      (let [data (failure #(gh/api {:program (fake/program dir) :path "x"}))]
        (is (= {:kind :invalid-request :op :api :http-status 422}
               (select-keys data [:kind :op :http-status])))
        (is (= {"message" "Validation Failed" "value" "REDACTED"}
               (get-in data [:response :body])))
        (is (not (contains? data :out))))))
  (testing "no response"
    (with-gh [dir [{:err "error connecting to api.github.com\n" :exit 1}]]
      (let [data (failure #(gh/api {:program (fake/program dir) :path "x"}))]
        (is (= :unavailable (:kind data)))
        (is (not (contains? data :response))))))
  (testing "a failed mutation is not repeated"
    (with-gh [dir (repeat 2 {:err "gh: Server Error (HTTP 502)" :exit 1})]
      (is (= :unavailable
             (:kind (failure #(gh/api! {:program (fake/program dir) :path "x"
                                        :method :post})))))
      (is (= 1 (count (fake/calls dir)))))))

(deftest invalid-options
  (with-gh [dir []]
    (testing "are rejected before gh runs"
      (are [f opts] (= :invalid-options
                       (:kind (failure #(f (assoc opts :program (fake/program dir))))))
        gh/api {}
        gh/api {:path "--hostname=evil"}
        gh/api {:path "https://example.com/x"}
        gh/api {:path "a?b=c"}
        gh/api {:path "a b"}
        gh/api {:path "a\n"}
        gh/api {:path "a" :method :post}
        gh/api {:path "a" :headers {"X" "a\r\nY: b"}}
        gh/api {:path "a" :headers {"X" "a\n"}}
        gh/api {:path "a" :host "h\n"}
        gh/api! {:path "a"}
        gh/api! {:path "a" :method :get}))
    (testing "a body that is not JSON data is not in the error"
      (let [data (failure #(gh/api! {:path "a" :method :post :program (fake/program dir)
                                     :body {:secret (Object.)}}))]
        (is (= [{:path [:body] :problem :invalid :expected :json}] (:problems data)))))
    (is (empty? (fake/calls dir)))))

(deftest api-pages
  (with-gh [dir [{:out "[[{\"id\":1}],[{\"id\":2}]]"}
                 {:out "[{\"message\":\"Not Found\"}gh: Not Found (HTTP 404)\n]"
                  :err "gh: Not Found (HTTP 404)\n" :exit 1}
                 {:out "{}"}]]
    (let [opts {:program (fake/program dir) :path "x" :query {:per_page 1}}]
      (is (= [[{"id" 1}] [{"id" 2}]] (valid schema/Pages (gh/api-pages opts))))
      (is (= ["api" "--method=GET" "x?per_page=1" "--paginate" "--slurp"]
             (:args (first (fake/calls dir)))))
      (is (= :not-found (:kind (failure #(gh/api-pages opts)))))
      (is (= :parse-failed (:kind (failure #(gh/api-pages opts))))))))
