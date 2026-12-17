(ns clj-gh.core-test
  (:require [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as schema]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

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
  (is (= :invalid-options (:kind (failure #(gh/exec {:args ["a\u0000"]})))))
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
    (testing "in custom headers, error messages and responses"
      (let [canary "c4nary-value-123"
            body (str "{\"message\":\"Bad header " canary " ghp_echoed1\"}")]
        (with-gh [dir [{:out (str "HTTP/2.0 400 Bad Request\r\nContent-Type: application/json"
                                  "\r\n\r\n" body)
                        :err (str "gh: Bad header " canary " (HTTP 400)\n") :exit 1}
                       {:out (str "echo " canary " k3y9 ghp_kept1 " token " keyless")
                        :err (str "> X-Api-Key: " canary "\n") :exit 0}]]
          (let [opts {:program (fake/program dir) :env env}
                data (failure #(gh/api (assoc opts :path "x"
                                              :headers {"X-Api-Key" canary})))]
            (is (= :invalid-request (:kind data)))
            (is (some #{"--header=X-Api-Key: REDACTED"} (:args data)))
            (is (not (re-find #"c4nary|ghp_echoed|t0ken" (pr-str data)))))
          (testing "exec keeps output, except known values, and redacts arguments and diagnostics"
            (let [result (gh/exec {:program (fake/program dir) :env env
                                   :args ["api" "x" "-H" (str "X-Api-Key: " canary)
                                          "-H" "X-Short: k3y9"]})]
              (is (not (re-find #"c4nary" (pr-str result))))
              ;; Short values stay in output, where they can be harmless data.
              (is (= "echo REDACTED k3y9 ghp_kept1 REDACTED keyless" (:out result)))
              (is (= ["api" "x" "-H" "X-Api-Key: REDACTED" "-H" "X-Short: REDACTED"]
                     (:args result))))))))
    (testing "by commands that print a credential, which do not run"
      (with-gh [dir []]
        (is (= :invalid-options
               (:kind (failure #(gh/exec {:program (fake/program dir)
                                          :args ["auth" "token"]})))))
        (is (= :invalid-options
               (:kind (failure #(gh/exec {:program (fake/program dir)
                                          :args ["config" "get" "oauth_token"]})))))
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

(deftest exec-output-keeps-short-header-values
  (with-gh [dir [{:out "{\"format\":\"json\",\"debug\":true}" :err "json true"}]]
    (let [result (gh/exec {:program (fake/program dir)
                           :args ["api" "x" "-H" "X-Format: json" "-H" "X-Debug: true"]})]
      (is (= "{\"format\":\"json\",\"debug\":true}" (:out result)))
      (is (= "REDACTED REDACTED" (:err result)))
      (is (= ["api" "x" "-H" "X-Format: REDACTED" "-H" "X-Debug: REDACTED"] (:args result))))))
