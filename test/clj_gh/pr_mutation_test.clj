(ns clj-gh.pr-mutation-test
  "Pull request mutations against the fake gh. The output texts of gh are from the
  source of 2.107.0, and the REST responses are written by hand. No test
  here changes anything on GitHub."
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as schema]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(def oid (str/join (repeat 40 "a")))

(defn- response [status body]
  (cond-> {:out (str "HTTP/2.0 " status " X\nContent-Type: application/json; charset=utf-8\r\n\r\n"
                     (json/generate-string body))}
    (<= 400 status) (assoc :exit 1
                           :err (str "gh: " (get body "message") " (HTTP " status ")\n"))))

(deftest pr-create
  (with-gh [dir [{:out "https://github.com/a/b/pull/13\n"}
                 {:out "https://github.com/a/b/pull/14\n"}
                 {:err "a pull request for branch \"x\" into branch \"main\" already exists:\nhttps://github.com/a/b/pull/13\n"
                  :exit 1}
                 {:err "pull request create failed: GraphQL: No commits between main and x (createPullRequest)\n"
                  :exit 1}
                 {:out "https://github.com/a/b/pull/15\n"
                  :err "pull request update failed: GraphQL: Something (updatePullRequest)\n" :exit 1}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :head "me:x" :base "main" :title "--web"}]
      (is (= {:number 13 :url "https://github.com/a/b/pull/13"}
             (valid schema/PrRef
                    (gh/pr-create! (assoc opts :body "B\n☃" :draft? true :maintainer-edit? false
                                          :labels ["a,b"] :assignees ["@me"]
                                          :reviewers ["o" "org/team"] :milestone "v1")))))
      (gh/pr-create! opts)
      (is (= :conflict (:kind (failure #(gh/pr-create! opts)))))
      (is (= :invalid-request (:kind (failure #(gh/pr-create! opts)))))
      (testing "the error has the pull request when it exists"
        (is (= {:number 15 :url "https://github.com/a/b/pull/15"}
               (:created (failure #(gh/pr-create! opts))))))
      (let [calls (fake/calls dir)]
        (is (= 5 (count calls)))
        (is (= [["pr" "create" "--repo=a/b" "--head=me:x" "--base=main" "--title=--web"
                 "--body-file=-" "--draft" "--no-maintainer-edit" "--label=\"a,b\""
                 "--assignee=\"@me\"" "--reviewer=\"o\"" "--reviewer=\"org/team\""
                 "--milestone=v1"]
                ["pr" "create" "--repo=a/b" "--head=me:x" "--base=main" "--title=--web"
                 "--body-file=-"]]
               (map :args (take 2 calls))))
        (is (= ["B\n☃" ""] (map :in (take 2 calls))))))))

(deftest pr-edit
  (with-gh [dir [{:out "https://github.com/a/b/pull/13\n"}
                 {:out "https://github.com/a/b/pull/13\n"}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :number 13}]
      (is (= {:number 13 :url "https://github.com/a/b/pull/13"}
             (valid schema/PrRef
                    (gh/pr-edit! (assoc opts :body "" :base "dev" :milestone nil
                                        :add-labels ["x"] :add-reviewers ["p"]
                                        :remove-reviewers ["q"])))))
      (gh/pr-edit! (assoc opts :base "dev"))
      (is (= [["pr" "edit" "13" "--repo=a/b" "--body-file=-" "--remove-milestone"
               "--add-label=\"x\"" "--base=dev" "--add-reviewer=\"p\"" "--remove-reviewer=\"q\""]
              ["pr" "edit" "13" "--repo=a/b" "--base=dev"]]
             (map :args (fake/calls dir)))))))

(deftest pr-state
  (with-gh [dir [{:err "✓ Pull request a/b#13 is marked as \"ready for review\"\n"}
                 {:err "! Pull request a/b#13 is already \"ready for review\"\n"}
                 {:err "✓ Pull request a/b#13 is converted to \"draft\"\n"}
                 {:err "! Pull request a/b#13 is already \"in draft\"\n"}
                 {:err "✓ Closed pull request a/b#13 (It is already open)\n"}
                 {:err "! Pull request a/b#13 (A title) is already closed\n"}
                 {:err "✓ Reopened pull request a/b#13 (A title)\n"}
                 {:err "! Pull request a/b#13 (A title) is already open\n"}
                 {:err "X Pull request a/b#13 is closed. Only draft pull requests can be marked as \"ready for review\"\n" :exit 1}
                 {:err "X Pull request a/b#13 (A title) can't be closed because it was already merged\n" :exit 1}
                 {:err "X Pull request a/b#13 (A title) can't be reopened because it was already merged\n" :exit 1}
                 {}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :number 13}]
      (are [expected f more] (= {:changed? expected}
                                (valid schema/Changed (f (merge opts more))))
        true gh/pr-ready! {}
        false gh/pr-ready! {}
        true gh/pr-ready! {:undo? true}
        false gh/pr-ready! {:undo? true}
        true gh/pr-close! {}
        false gh/pr-close! {}
        true gh/pr-reopen! {}
        false gh/pr-reopen! {})
      (are [f] (= :conflict (:kind (failure #(f opts))))
        gh/pr-ready!
        gh/pr-close!
        gh/pr-reopen!)
      (is (= :parse-failed (:kind (failure #(gh/pr-close! opts)))))
      (is (= [["pr" "ready" "13" "--repo=a/b"]
              ["pr" "ready" "13" "--repo=a/b" "--undo"]
              ["pr" "close" "13" "--repo=a/b"]
              ["pr" "reopen" "13" "--repo=a/b"]]
             (map :args (take-nth 2 (take 8 (fake/calls dir)))))))))

(deftest pr-review
  (with-gh [dir [(response 200 {"id" 80 "node_id" "PRR_1" "state" "CHANGES_REQUESTED"
                                "body" "B" "commit_id" oid
                                "html_url" "https://github.com/a/b/pull/13#pullrequestreview-80"})
                 (response 422 {"message" "Unprocessable Entity"
                                "errors" ["Can not approve your own pull request"]})]]
    (let [opts {:program (fake/program dir) :repo "h.example/a/b" :number 13}]
      (is (= {:id "PRR_1" :database-id 80 :state :changes-requested :commit-oid oid
              :url "https://github.com/a/b/pull/13#pullrequestreview-80"}
             (valid schema/ReviewRef
                    (gh/pr-review! (assoc opts :event :request-changes :body "B ☃"
                                          :commit-oid oid)))))
      (let [error (failure #(gh/pr-review! (assoc opts :event :approve)))]
        (is (= :invalid-request (:kind error)))
        (is (= ["Can not approve your own pull request"]
               (get-in error [:response :body "errors"]))))
      (let [[full minimal] (fake/calls dir)]
        (is (every? (set (:args full))
                    ["--method=POST" "--hostname=h.example" "repos/a/b/pulls/13/reviews"]))
        (is (= {"event" "REQUEST_CHANGES" "body" "B ☃" "commit_id" oid}
               (json/parse-string (:in full))))
        (is (= {"event" "APPROVE"} (json/parse-string (:in minimal))))))))

(deftest pr-review-with-comments
  (with-gh [dir [(response 200 {"id" 81 "node_id" "PRR_2" "state" "COMMENTED"
                                "body" "See" "commit_id" oid
                                "html_url" "https://github.com/a/b/pull/13#pullrequestreview-81"})
                 (response 422 {"message" "Unprocessable Entity"
                                "errors" ["Line could not be resolved"]})]]
    (let [opts {:program (fake/program dir) :repo "a/b" :number 13 :event :comment
                :body "See" :commit-oid oid
                :comments [{:path "src/a.clj" :line 4 :body "Off by one"}
                           {:path "src/b.clj" :start-line 2 :line 5 :side :left
                            :body "Remove"}
                           {:path "src/c.clj" :start-line 40 :start-side :left :line 12
                            :body "Both sides"}]}]
      (is (= :commented (:state (valid schema/ReviewRef (gh/pr-review! opts)))))
      (is (= {"event" "COMMENT" "body" "See" "commit_id" oid
              "comments" [{"path" "src/a.clj" "line" 4 "side" "RIGHT" "body" "Off by one"}
                          {"path" "src/b.clj" "line" 5 "side" "LEFT" "start_line" 2
                           "start_side" "LEFT" "body" "Remove"}
                          {"path" "src/c.clj" "line" 12 "side" "RIGHT" "start_line" 40
                           "start_side" "LEFT" "body" "Both sides"}]}
             (json/parse-string (:in (first (fake/calls dir))))))
      (is (= :invalid-request (:kind (failure #(gh/pr-review! opts))))))))

(deftest pr-auto-merge
  (let [view {:out (json/generate-string {"id" "PR_kw1"})}
        graphql (fn [data]
                  {:out (str "HTTP/2.0 200 OK\nContent-Type: application/json\r\n\r\n"
                             (json/generate-string data))})]
    (with-gh [dir [view (graphql {"data" {"enablePullRequestAutoMerge"
                                          {"pullRequest" {"autoMergeRequest"
                                                          {"mergeMethod" "SQUASH"}}}}})
                   view (graphql {"data" {"disablePullRequestAutoMerge"
                                          {"pullRequest" {"autoMergeRequest" nil}}}})
                   view (graphql {"data" {"enablePullRequestAutoMerge"
                                          {"pullRequest" {"autoMergeRequest" nil}}}})
                   view (graphql {"data" {"disablePullRequestAutoMerge"
                                          {"pullRequest" {"autoMergeRequest"
                                                          {"mergeMethod" "SQUASH"}}}}})
                   view (assoc (graphql {"data" {"enablePullRequestAutoMerge" nil}
                                         "errors" [{"message" "Pull request is in clean status"}]})
                               :exit 1 :err "gh: Pull request is in clean status\n")]]
      (let [opts {:program (fake/program dir) :repo "h.example/a/b" :number 13}]
        (is (= {:enabled? true :method :squash}
               (valid schema/AutoMerge
                      (gh/pr-auto-merge! (assoc opts :method :squash :head-oid oid)))))
        (is (= {:enabled? false :method nil}
               (valid schema/AutoMerge (gh/pr-auto-merge! (assoc opts :disable? true)))))
        (testing "an answer that does not show the change"
          (is (= :parse-failed
                 (:kind (failure #(gh/pr-auto-merge! (assoc opts :method :squash))))))
          (is (= :parse-failed
                 (:kind (failure #(gh/pr-auto-merge! (assoc opts :disable? true)))))))
        (is (= :invalid-request
               (:kind (failure #(gh/pr-auto-merge! (assoc opts :method :merge))))))
        (let [[view enable] (fake/calls dir)
              body (json/parse-string (:in enable))]
          (is (= ["pr" "view" "13" "--repo=h.example/a/b" "--json=id"] (:args view)))
          (is (some #{"--hostname=h.example"} (:args enable)))
          (is (= {"id" "PR_kw1" "method" "SQUASH" "head" oid} (get body "variables")))
          (is (re-find #"enablePullRequestAutoMerge" (get body "query"))))))))

(deftest pr-merge
  (with-gh [dir [(response 200 {"sha" oid "merged" true
                                "message" "Pull Request successfully merged"})
                 (response 405 {"message" "Pull Request is not mergeable"})
                 (response 409 {"message" "Head branch was modified. Review and try the merge again."})
                 (response 200 {"sha" nil "merged" false "message" "?"})
                 {:err "Put \"https://api.github.com/\": dial tcp: i/o timeout\n" :exit 1}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :number 13 :method :squash}
          kind #(:kind (failure (fn [] (gh/pr-merge! opts))))]
      (is (= {:oid oid}
             (valid schema/Merged
                    (gh/pr-merge! (assoc opts :head-oid oid :title "T" :message "")))))
      (is (= [:conflict :conflict :parse-failed :unavailable]
             [(kind) (kind) (kind) (kind)]))
      (let [[full minimal :as calls] (fake/calls dir)]
        (is (= 5 (count calls)) "nothing is retried")
        (is (every? (set (:args full)) ["--method=PUT" "repos/a/b/pulls/13/merge"]))
        (is (= {"merge_method" "squash" "sha" oid "commit_title" "T" "commit_message" ""}
               (json/parse-string (:in full))))
        (is (= {"merge_method" "squash"} (json/parse-string (:in minimal))))))))

(deftest invalid-options
  (with-gh [dir []]
    (are [f opts] (= :invalid-options
                     (:kind (failure #(f (assoc opts :program (fake/program dir))))))
      gh/pr-create! {:repo "a/b" :base "main" :title "x"}
      gh/pr-create! {:repo "a/b" :head "x" :title "x"}
      gh/pr-create! {:head "x" :base "main" :title "x"}
      gh/pr-create! {:repo "a/b" :head "-x" :base "main" :title "x"}
      gh/pr-create! {:repo "a/b" :head "x" :base "main" :title ""}
      gh/pr-edit! {:repo "a/b" :number 1}
      gh/pr-edit! {:repo "a/b" :number 1 :add-reviewers []}
      gh/pr-ready! {:number 1}
      gh/pr-close! {:repo "a/b" :number 1 :delete-branch? true}
      gh/pr-reopen! {:repo "a/b"}
      gh/pr-review! {:repo "a/b" :number 1}
      gh/pr-review! {:repo "a/b" :number 1 :event :comment}
      gh/pr-review! {:repo "a/b" :number 1 :event :request-changes :body " "}
      gh/pr-review! {:repo "a/b" :number 1 :event :approve :commit-oid "abc"}
      gh/pr-merge! {:repo "a/b" :number 1}
      gh/pr-merge! {:number 1 :method :merge}
      gh/pr-merge! {:repo "a/b" :number 1 :method :rebase :title "x"}
      gh/pr-merge! {:repo "a/b" :number 1 :method :merge :head-oid "main"}
      gh/pr-review! {:repo "a/b" :number 1 :event :comment :body "b"
                     :comments [{:path "a" :line 2 :start-line 2 :body "c"}]}
      gh/pr-review! {:repo "a/b" :number 1 :event :comment :body "b"
                     :comments [{:path "a" :line 2 :side :left :start-line 3
                                 :start-side :left :body "c"}]}
      gh/pr-review! {:repo "a/b" :number 1 :event :comment :body "b"
                     :comments [{:path "a" :line 2 :start-side :left :body "c"}]}
      gh/pr-review! {:repo "a/b" :number 1 :event :comment :body "b"
                     :comments [{:path "a" :line 0 :body "c"}]}
      gh/pr-review! {:repo "a/b" :number 1 :event :comment :body "b" :comments []}
      gh/pr-auto-merge! {:repo "a/b" :number 1}
      gh/pr-auto-merge! {:repo "a/b" :number 1 :disable? true :method :squash}
      gh/pr-auto-merge! {:number 1 :method :squash})
    (is (empty? (fake/calls dir)))))
