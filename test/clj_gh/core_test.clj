(ns clj-gh.core-test
  (:require [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as schema]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [malli.core :as m]))

(defn- failure
  "The error data from calling `f`, checked against the error contract."
  [f]
  (let [data (try (f) nil (catch Exception e (gh/error-data e)))]
    (is (some? data) "expected a library error")
    (is (m/validate schema/ErrorData data) (pr-str (m/explain schema/ErrorData data)))
    (is (= data (edn/read-string (pr-str data))) "error data is EDN")
    data))

(defn- valid [schema value]
  (is (m/validate schema value) (pr-str (m/explain schema value)))
  (is (= value (edn/read-string (pr-str value))))
  value)

(deftest exec
  (testing "passes arguments and input unchanged"
    (with-gh [dir [{:out "ok ☃\n" :err "note"}]]
      (let [args ["issue" "list" "--search=a b; $(x) '\"☃\nline" ""]]
        (is (= {:args args :exit 0 :out "ok ☃\n" :err "note"}
               (valid schema/ExecResult
                      (gh/exec {:program (fake/program dir) :args args :in "in ☃"}))))
        (is (= [{:args args :in "in ☃"}]
               (map #(dissoc % :env) (fake/calls dir)))))))
  (testing "failures throw unless :check? is false"
    (with-gh [dir (repeat 2 {:out "{}" :err "gh: Not Found (HTTP 404)" :exit 1})]
      (let [opts {:program (fake/program dir) :args ["api" "x"]}]
        (is (= {:kind :not-found :http-status 404 :op :exec :exit 1 :args ["api" "x"]}
               (select-keys (failure #(gh/exec opts))
                            [:kind :http-status :op :exit :args])))
        (is (= 1 (:exit (gh/exec (assoc opts :check? false)))))))))

(deftest process-errors
  (is (= :invalid-options (:kind (failure #(gh/exec {})))))
  (is (= :invalid-cwd (:kind (failure #(gh/exec {:args [] :cwd "/no/such/dir"})))))
  (is (= :program-not-found
         (:kind (failure #(gh/exec {:args [] :program "no-such-gh"})))))
  (is (= :timeout
         (:kind (failure #(gh/exec {:args ["5"] :program "sleep" :timeout-ms 200})))))
  (is (nil? (gh/error-data (ex-info "x" {:type :other})))))

(deftest credentials-are-not-exposed
  (let [token "t0ken-from-env"
        env {"GH_TOKEN" token}
        leaky {:out (str "out " token " ghp_abc123") :err (str "err " token) :exit 1}]
    (testing "in errors"
      (with-gh [dir [leaky]]
        (let [e (try (gh/exec {:program (fake/program dir) :env env
                               :args ["api" "-H" (str "Authorization: token " token)]})
                     (catch Exception e e))]
          (is (some? (gh/error-data e)))
          (is (not (re-find #"t0ken|ghp_abc"
                            (str (ex-message e) (pr-str (ex-data e)))))))))
    (testing "in unexpected output"
      (with-gh [dir [(assoc leaky :exit 0)]]
        (let [data (failure #(gh/auth-status {:program (fake/program dir) :env env}))]
          (is (= :parse-failed (:kind data)))
          (is (not (re-find #"t0ken|ghp_abc" (pr-str data)))))))
    (testing "in the output of auth commands"
      (with-gh [dir [(assoc leaky :exit 0)]]
        (is (= {:out "out REDACTED REDACTED" :err "err REDACTED"}
               (select-keys (gh/exec {:program (fake/program dir) :env env
                                      :args ["auth" "status" "--show-token"]})
                            [:out :err])))))
    (testing "by commands that print a credential, which do not run"
      (with-gh [dir []]
        (is (= :invalid-options
               (:kind (failure #(gh/exec {:program (fake/program dir)
                                          :args ["auth" "token"]})))))
        (is (empty? (fake/calls dir)))))))

(def ^:private accounts-json
  (str/join
   ["{\"hosts\":{\"github.com\":[{\"state\":\"success\",\"active\":true,\"host\":\"github.com\","
    "\"login\":\"octocat\",\"tokenSource\":\"keyring\",\"token\":\"gho_leaked\","
    "\"scopes\":\"gist, read:org, repo\",\"gitProtocol\":\"https\"}],"
    "\"ghe.example\":[{\"state\":\"error\",\"error\":\"non-200 OK status code: 401\","
    "\"active\":true,\"host\":\"ghe.example\",\"login\":\"\",\"tokenSource\":\"GH_TOKEN\","
    "\"gitProtocol\":\"ssh\"}]}}"]))

(deftest auth-status
  (with-gh [dir [{:out accounts-json} {:out "{\"hosts\":{}}" :err "You are not logged in"}]]
    (let [opts {:program (fake/program dir)}]
      (is (= {:accounts
              [{:host "ghe.example" :login nil :active? true :state :error
                :error "non-200 OK status code: 401" :scopes nil
                :git-protocol :ssh :token-source "GH_TOKEN"}
               {:host "github.com" :login "octocat" :active? true :state :success
                :error nil :scopes ["gist" "read:org" "repo"]
                :git-protocol :https :token-source "keyring"}]}
             (valid schema/AuthStatus (gh/auth-status opts))))
      (is (= {:accounts []}
             (valid schema/AuthStatus (gh/auth-status (assoc opts :host "ghe.example")))))
      (is (= [["auth" "status" "--json=hosts"]
              ["auth" "status" "--json=hosts" "--hostname=ghe.example"]]
             (map :args (fake/calls dir))))))
  (is (= :invalid-options (:kind (failure #(gh/auth-status {:host "--show-token"}))))))
