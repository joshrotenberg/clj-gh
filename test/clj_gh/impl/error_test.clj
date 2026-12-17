(ns clj-gh.impl.error-test
  "Messages are copied from gh 2.107.0."
  (:require [clj-gh.impl.error :as error]
            [clojure.test :refer [are deftest is testing]]))

(deftest classifies-failures
  (are [err kind] (= kind (error/classify {:exit 1 :err err}))
    "GraphQL: Could not resolve to an issue or pull request with the number of 9. (repository.issue)" :not-found
    "GraphQL: Could not resolve to a Repository with the name 'a/b'. (repository)" :not-found
    "gh: Not Found (HTTP 404)" :not-found
    "gh: Validation Failed (HTTP 422)" :invalid-request
    "gh: Bad credentials (HTTP 401)" :unauthenticated
    "HTTP 401: Bad credentials (https://api.github.com/graphql)\nTry authenticating with:  gh auth login -h github.com" :unauthenticated
    "gh: Must have push access to view repository collaborators. (HTTP 403)" :forbidden
    "gh: API rate limit exceeded for user ID 1. (HTTP 403)" :rate-limited
    "gh: You have exceeded a secondary rate limit. (HTTP 403)" :rate-limited
    "error connecting to nope.invalid\ncheck your internet connection or https://githubstatus.com" :unavailable
    "Get \"https://api.github.com/user\": proxyconnect tcp: dial tcp 127.0.0.1:1: connect: connection refused" :unavailable
    "gh: Server Error (HTTP 502)" :unavailable
    ;; The other GraphQL client of gh.
    "non-200 OK status code: 401 Unauthorized body: \"{\\\"message\\\":\\\"Bad credentials\\\"}\"" :unauthenticated
    "API call failed: non-200 OK status code: 429 Too Many Requests body: \"\"" :rate-limited
    "failed to update https://github.com/a/b/issues/1: non-200 OK status code: 502 Bad Gateway body: \"<html>HTTP 404\"" :unavailable
    ;; The connection ended after the request was sent.
    "Post \"https://api.github.com/graphql\": EOF" :unavailable
    "unexpected EOF" :unavailable
    "Post \"https://api.github.com/graphql\": write unix ->/x.sock: write: broken pipe" :unavailable
    "Post \"https://api.github.com/graphql\": http2: client connection lost" :unavailable
    "Post \"https://api.github.com/graphql\": dial unix /x.sock: connect: no such file or directory" :unavailable
    ;; GitHub answered, and gh could not read the answer.
    "unexpected end of JSON input" :parse-failed
    "invalid character '<' looking for beginning of value" :parse-failed
    "the branch EOF is not here" :command-failed
    "gh: Conflict (HTTP 409)" :conflict
    "failed to run git: fatal: not a git repository (or any of the parent directories): .git" :no-repository
    "no git remotes found" :no-repository
    "none of the git remotes configured for this repository point to a known GitHub host." :no-repository
    "Unknown JSON field: \"bogus\"" :command-failed
    "" :command-failed)
  (testing "exit status 4"
    (is (= :unauthenticated
           (error/classify {:exit 4 :err "To get started with GitHub CLI, please run:  gh auth login"})))))

(deftest classifies-graphql-responses
  (are [error kind] (= kind (error/classify
                             {:exit 1 :err "gh: text"
                              :response {:status 200 :body {"errors" [error]}}}))
    {"type" "NOT_FOUND"} :not-found
    {"type" "INSUFFICIENT_SCOPES"} :forbidden
    {"type" "RATE_LIMITED"} :rate-limited
    {"message" "Something went wrong while executing your query."} :unavailable
    {"message" "Field 'nope' doesn't exist on type 'Query'"} :invalid-request)
  (is (= :invalid-request
         (error/classify {:exit 1 :err "gh: Validation Failed (HTTP 422)"
                          :response {:status 422 :body {"errors" [{"code" "invalid"}]}}}))))

(deftest settings-that-stop-gh
  (let [data (ex-data (error/command-error
                       :x {:exit 1 :out "" :args ["pr" "create"]
                           :err "--editor or enabled prefer_editor_prompt configuration are not supported in non-tty mode\n"}))]
    (is (= :unsupported-setting (:kind data)))
    (is (re-find #"`gh config set prefer_editor_prompt disabled`" (:message data)))))

(deftest command-errors
  (is (= {:type :clj-gh/error :kind :not-found :op :x :message "Not Found (HTTP 404)"
          :http-status 404 :exit 1 :err "gh: Not Found (HTTP 404)" :out "" :args ["api"]}
         (ex-data (error/command-error
                   :x {:exit 1 :err "gh: Not Found (HTTP 404)" :out "" :args ["api"]
                       :secrets ["unused-secret"]}))))
  (is (= "real reason"
         (error/summary {:err "hint: try something else\ngh: real reason\n" :exit 1})))
  (testing "the response is not part of the message"
    (are [body message] (= message
                           (error/summary {:exit 1 :err (str "API call failed: non-200 OK status code: 502 Bad Gateway body: "
                                                             (pr-str body) "\n")}))
      "{\"message\":\"Server Error\"}" "API call failed: HTTP 502: Server Error"
      "<html>long text</html>" "API call failed: HTTP 502"))
  (is (= "gh exited with status 3" (error/summary {:err "\n" :exit 3}))))
