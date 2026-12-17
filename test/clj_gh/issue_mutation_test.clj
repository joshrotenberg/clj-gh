(ns clj-gh.issue-mutation-test
  "Issue mutations against the fake gh. The output texts are from the source of gh
  2.107.0. No test here changes anything on GitHub."
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as schema]
            [clojure.test :refer [are deftest is testing]]))

(deftest issue-create
  (with-gh [dir [{:out "https://github.com/a/b/issues/12\n"}
                 {:out "https://github.com/a/b/issues/12\n"}
                 {:out "https://github.com/a/b/issues/13\n"}
                 {:err "could not add label: 'nope' not found\n" :exit 1}
                 {:err "Post \"https://api.github.com/graphql\": dial tcp: i/o timeout\n" :exit 1}
                 {:out "created\n"}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :title "-t $(x) ☃"}
          body "Line\n\n\"quoted\" ☃ `code`\n"]
      (is (= {:number 12 :url "https://github.com/a/b/issues/12"}
             (valid schema/IssueRef
                    (gh/issue-create! (assoc opts :body body :labels ["help wanted" "a,b"]
                                             :assignees ["@me"] :milestone "v1")))))
      (gh/issue-create! opts)
      (is (= :not-found (:kind (failure #(gh/issue-create! (assoc opts :labels ["nope"]))))))
      (testing "an ambiguous failure is reported and not retried"
        (is (= :unavailable (:kind (failure #(gh/issue-create! opts)))))
        (is (= 5 (count (fake/calls dir)))))
      (is (= :parse-failed (:kind (failure #(gh/issue-create! opts)))))
      (let [[full assign minimal] (fake/calls dir)]
        (is (= {:args ["issue" "create" "--repo=a/b" "--title=-t $(x) ☃" "--body-file=-"
                       "--label=\"help wanted\"" "--label=\"a,b\"" "--milestone=v1"]
                :in body}
               (select-keys full [:args :in])))
        (is (= ["issue" "edit" "12" "--repo=a/b" "--add-assignee=\"@me\""] (:args assign)))
        (is (= {:args ["issue" "create" "--repo=a/b" "--title=-t $(x) ☃" "--body-file=-"]
                :in ""}
               (select-keys minimal [:args :in])))))))

(deftest issue-edit
  (with-gh [dir [{:out "https://github.com/a/b/issues/12\n"}
                 {:out "https://github.com/a/b/pull/12\n"}
                 {:err "failed to update https://github.com/a/b/issues/12: 'nope' not found\nfailed to update 1 issue\n"
                  :exit 1}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :number 12}]
      (is (= {:number 12 :url "https://github.com/a/b/issues/12"}
             (valid schema/IssueRef
                    (gh/issue-edit! (assoc opts :title "T" :body "B" :milestone "v1"
                                           :add-labels ["x"] :remove-labels ["y"]
                                           :add-assignees ["p"] :remove-assignees ["q"])))))
      (testing "an empty body, and no milestone"
        (is (= "https://github.com/a/b/pull/12"
               (:url (gh/issue-edit! (assoc opts :body "" :milestone nil))))))
      (is (= :not-found (:kind (failure #(gh/issue-edit! (assoc opts :add-labels ["nope"]))))))
      (is (= [["issue" "edit" "12" "--repo=a/b" "--title=T" "--body-file=-" "--milestone=v1"
               "--add-label=\"x\"" "--remove-label=\"y\"" "--add-assignee=\"p\""
               "--remove-assignee=\"q\""]
              ["issue" "edit" "12" "--repo=a/b" "--body-file=-" "--remove-milestone"]
              ["issue" "edit" "12" "--repo=a/b" "--add-label=\"nope\""]]
             (map :args (fake/calls dir))))
      (is (= ["B" "" ""] (map :in (fake/calls dir)))))))

(deftest issue-state
  (with-gh [dir [{:err "✓ Closed issue a/b#12 (Issue is already closed)\n"}
                 {:err "! Issue a/b#12 (A title) is already closed\n"}
                 {:err "✓ Reopened issue a/b#12 (A title)\n"}
                 {:err "! Issue a/b#12 (✓ Closed issue) is already open\n"}
                 {:err "GraphQL: Could not resolve to an issue or pull request with the number of 12. (repository.issue)\n"
                  :exit 1}
                 {}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :number 12}]
      (are [expected f more] (= {:changed? expected}
                                (valid schema/Changed (f (merge opts more))))
        true gh/issue-close! {:reason :not-planned}
        false gh/issue-close! {}
        true gh/issue-reopen! {}
        false gh/issue-reopen! {})
      (is (= :not-found (:kind (failure #(gh/issue-close! opts)))))
      (is (= :parse-failed (:kind (failure #(gh/issue-reopen! opts)))))
      (is (= [["issue" "close" "12" "--repo=a/b" "--reason=not planned"]
              ["issue" "close" "12" "--repo=a/b"]
              ["issue" "reopen" "12" "--repo=a/b"]]
             (map :args (take 3 (fake/calls dir))))))))

(deftest comments
  (with-gh [dir [{:out "https://github.com/a/b/issues/12#issuecomment-345\n"}
                 {:out (str "HTTP/2.0 200 OK\nContent-Type: application/json\r\n\r\n"
                            (json/generate-string
                             {"id" 345 "body" "new"
                              "html_url" "https://github.com/a/b/pull/12#issuecomment-345"}))}
                 {:out "HTTP/2.0 404 Not Found\nContent-Type: application/json\r\n\r\n{\"message\":\"Not Found\",\"status\":\"404\"}"
                  :err "gh: Not Found (HTTP 404)\n" :exit 1}]]
    (let [opts {:program (fake/program dir) :repo "h.example/a/b"}
          body "--web\n☃ \"x\""]
      (is (= {:database-id 345 :url "https://github.com/a/b/issues/12#issuecomment-345"}
             (valid schema/CommentRef (gh/issue-comment! (assoc opts :number 12 :body body)))))
      (is (= {:database-id 345 :url "https://github.com/a/b/pull/12#issuecomment-345"}
             (valid schema/CommentRef (gh/comment-edit! (assoc opts :comment-id 345 :body body)))))
      (is (= :not-found (:kind (failure #(gh/comment-edit! (assoc opts :comment-id 1 :body "x"))))))
      (let [[post edit] (fake/calls dir)]
        (is (= ["issue" "comment" "12" "--repo=h.example/a/b" "--body-file=-"] (:args post)))
        (is (= body (:in post)))
        (is (= #{"--method=PATCH" "--hostname=h.example" "repos/a/b/issues/comments/345"}
               (set (filter #(re-find #"^(--method|--hostname|repos/)" %) (:args edit)))))
        (is (= {"body" body} (json/parse-string (:in edit))))))))

(deftest invalid-options
  (with-gh [dir []]
    (are [f opts] (= :invalid-options
                     (:kind (failure #(f (assoc opts :program (fake/program dir))))))
      gh/issue-create! {:title "x"}
      gh/issue-create! {:repo "a/b"}
      gh/issue-create! {:repo "a/b" :title " "}
      gh/issue-create! {:repo "a/b" :title "x" :labels "bug"}
      gh/issue-create! {:repo "a/b" :title "x" :body nil}
      gh/issue-edit! {:number 1 :title "x"}
      gh/issue-edit! {:repo "a/b" :number 1}
      gh/issue-edit! {:repo "a/b" :number 1 :labels ["x"]}
      gh/issue-edit! {:repo "a/b" :number 1 :add-labels []}
      gh/issue-close! {:number 1}
      gh/issue-close! {:repo "a/b" :number 1 :reason :done}
      gh/issue-reopen! {:repo "a/b"}
      gh/issue-comment! {:repo "a/b" :number 1 :body ""}
      gh/comment-edit! {:repo "a/b" :comment-id "IC_1" :body "x"})
    (is (empty? (fake/calls dir)))))
