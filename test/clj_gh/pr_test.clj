(ns clj-gh.pr-test
  "Response shapes are from gh 2.107.0, with other values. The team review request
  and the failed checks are written by hand."
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.impl.resource :as resource]
            [clj-gh.schema :as schema]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(def ^:private octocat
  {"id" "U_1" "is_bot" false "login" "octocat" "name" "Octo Cat"})

(def ^:private review
  {"id" "PRR_1" "author" {"login" "hubot"} "authorAssociation" "MEMBER"
   "body" "" "submittedAt" "2026-12-15T20:44:18Z" "includesCreatedEdit" false
   "reactionGroups" [] "state" "CHANGES_REQUESTED" "commit" {"oid" "abc"}})

(def ^:private pull-request
  {"additions" 3 "assignees" [] "author" octocat
   "baseRefName" "main" "baseRefOid" "aaa" "body" "Text"
   "changedFiles" 1 "closedAt" nil "comments" []
   "closingIssuesReferences" [{"id" "I_1" "number" 12 "url" "https://github.com/a/b/issues/12"
                               "repository" {"id" "R_1" "name" "b" "owner" {"id" "U_1" "login" "a"}}}]
   "files" [{"path" "src/x.clj" "additions" 3 "deletions" 0 "changeType" "MODIFIED"}]
   "createdAt" "2026-12-15T20:39:40Z" "deletions" 0
   "headRefName" "topic" "headRefOid" "bbb"
   "headRepository" {"id" "R_1" "name" "b" "nameWithOwner" "a/b"}
   "id" "PR_1" "isCrossRepository" false "isDraft" true "labels" []
   "maintainerCanModify" false "mergeCommit" nil
   "mergeStateStatus" "BLOCKED" "mergeable" "MERGEABLE"
   "mergedAt" nil "mergedBy" nil "milestone" nil "number" 7
   "reviewDecision" ""
   "reviewRequests" [{"__typename" "User" "login" "hubot"}
                     {"__typename" "Team" "name" "Core" "slug" "a/core"}]
   "reviews" [review] "state" "OPEN" "title" "A title"
   "updatedAt" "2026-12-16T16:44:10Z" "url" "https://github.com/a/b/pull/7"})

(deftest field-names-match-the-contract
  (is (= (set (rest schema/PrField))
         (set (keys resource/pr-fields))
         (set (keep #(when (vector? %) (first %)) schema/Pr))))
  (is (= (set (keys resource/check-fields))
         (set (keep #(when (vector? %) (first %)) schema/Check)))))

(deftest pr-view
  (with-gh [dir [{:out (json/generate-string pull-request)}
                 {:out (json/generate-string
                        (merge pull-request {"state" "MERGED" "mergedBy" octocat
                                             "mergeCommit" {"oid" "ccc"} "headRepository" nil
                                             "reviewDecision" "REVIEW_REQUIRED"}))}
                 {:err "GraphQL: Could not resolve to a PullRequest with the number of 9. (repository.pullRequest)\n"
                  :exit 1}
                 {:out "{}"}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :number 7}
          every-field (vec (rest schema/PrField))]
      (testing "every field"
        (let [result (valid schema/Pr (gh/pr-view (assoc opts :fields every-field)))]
          (is (= (set every-field) (set (keys result))))
          (is (= {:state :open :draft? true :mergeable :mergeable
                  :merge-state-status :blocked :merge-commit nil :merged-by nil
                  :merged-at nil :review-decision nil :head-repository "a/b"
                  :review-requests [{:type :user :login "hubot"}
                                    {:type :team :name "Core" :slug "a/core"}]}
                 (select-keys result [:state :draft? :mergeable :merge-state-status
                                      :merge-commit :merged-by :merged-at
                                      :review-decision :head-repository
                                      :review-requests])))
          (is (= {:closing-issues [{:number 12 :url "https://github.com/a/b/issues/12"
                                    :repo "a/b"}]
                  :files [{:path "src/x.clj" :status :modified :additions 3 :deletions 0}]}
                 (select-keys result [:closing-issues :files])))))
      (testing "merged, from a fork that is gone"
        (is (= {:state :merged :merge-commit "ccc" :head-repository nil
                :review-decision :review-required
                :merged-by {:login "octocat" :name "Octo Cat" :bot? false}}
               (select-keys (valid schema/Pr (gh/pr-view opts))
                            [:state :merge-commit :head-repository
                             :review-decision :merged-by]))))
      (is (= :not-found (:kind (failure #(gh/pr-view (assoc opts :number 9))))))
      (is (= :parse-failed (:kind (failure #(gh/pr-view opts)))))
      (is (= ["pr" "view" "7" "--repo=a/b"] (pop (:args (first (fake/calls dir)))))))))

(deftest pr-list
  (with-gh [dir [{:out (json/generate-string [pull-request])} {:out "[]"}]]
    (let [opts {:program (fake/program dir)}]
      (is (= [7] (map :number (valid schema/Prs (gh/pr-list opts)))))
      (is (= [] (gh/pr-list (assoc opts :repo "a/b" :state :merged :labels ["x,y"]
                                   :base "main" :head "-h" :draft? false
                                   :search "q" :limit 5 :fields [:number]))))
      (is (= ["pr" "list" "--repo=a/b" "--state=merged" "--label=\"x,y\"" "--search=q"
              "--limit=5" "--base=main" "--head=-h" "--draft=false" "--json=number"]
             (:args (second (fake/calls dir))))))))

(deftest pr-reviews
  (with-gh [dir [{:out (json/generate-string
                        {"reviews" [review (assoc review
                                                  "state" "PENDING" "commit" {"oid" ""}
                                                  "submittedAt" nil)]})}]]
    (is (= [{:id "PRR_1" :author {:login "hubot"} :author-association :member
             :state :changes-requested :body ""
             :submitted-at "2026-12-15T20:44:18Z" :commit-oid "abc"}
            {:id "PRR_1" :author {:login "hubot"} :author-association :member
             :state :pending :body "" :submitted-at nil :commit-oid nil}]
           (valid schema/Reviews
                  (gh/pr-reviews {:program (fake/program dir) :number 7}))))))

(deftest pr-files
  (with-gh [dir [{:out (json/generate-string
                        [[{"filename" "a ☃" "status" "modified" "additions" 1 "deletions" 2}
                          {"filename" "new" "previous_filename" "old" "status" "renamed"
                           "additions" 0 "deletions" 0}]
                         [{"filename" "gone" "status" "removed" "additions" 0 "deletions" 5}]])}
                 {:out "[[]]"}
                 {:out "[[]]"}
                 {:out "{\"message\":\"Not Found\",\"status\":\"404\"}"
                  :err "gh: Not Found (HTTP 404)\n" :exit 1}]]
    (let [opts {:program (fake/program dir) :number 7}]
      (is (= [{:path "a ☃" :status :modified :additions 1 :deletions 2}
              {:path "new" :status :renamed :orig-path "old" :additions 0 :deletions 0}
              {:path "gone" :status :deleted :additions 0 :deletions 5}]
             (valid schema/PrFiles (gh/pr-files (assoc opts :repo "a/b")))))
      (is (= [] (gh/pr-files (assoc opts :repo "h.example/a/b"))))
      (is (= [] (gh/pr-files opts)))
      (is (= {:kind :not-found :op :pr-files}
             (select-keys (failure #(gh/pr-files opts)) [:kind :op])))
      (let [[plain host current] (map (comp #(str/join " " %) :args) (fake/calls dir))]
        (is (str/includes? plain "repos/a/b/pulls/7/files"))
        (is (not (str/includes? plain "--hostname")))
        (is (str/includes? host "repos/a/b/pulls/7/files"))
        (is (str/includes? host "--hostname=h.example"))
        (is (str/includes? current "repos/{owner}/{repo}/pulls/7/files"))))))

(deftest pr-diff
  (with-gh [dir [{:out "diff --git a/x b/x\n+☃\n\n"}]]
    (is (= "diff --git a/x b/x\n+☃\n\n"
           (gh/pr-diff {:program (fake/program dir) :repo "a/b" :number 7})))
    (is (= [["pr" "diff" "7" "--color=never" "--repo=a/b"]]
           (map :args (fake/calls dir))))))

(deftest pr-checks
  (let [check {"bucket" "pass" "completedAt" "2026-12-14T21:12:04Z" "description" ""
               "event" "" "link" "https://github.com/a/b/runs/1" "name" "CodeQL"
               "startedAt" "2026-12-14T21:12:03Z" "state" "SUCCESS" "workflow" ""}
        failed (merge check {"bucket" "fail" "state" "TIMED_OUT" "workflow" "CI"
                             "event" "push"})
        pending (merge check {"bucket" "pending" "state" "IN_PROGRESS" "link" ""
                              "completedAt" "0001-01-01T00:00:00Z"})]
    (with-gh [dir [{:out (json/generate-string [check failed pending])}
                   {:out (json/generate-string [failed]) :exit 1}
                   {:err "no checks reported on the 'topic' branch\n" :exit 1}
                   {:err "no required checks reported on the 'topic' branch\n" :exit 1}
                   {:err "GraphQL: Could not resolve to a PullRequest with the number of 7. (repository.pullRequest)\n"
                    :exit 1}
                   {:out "{}"}]]
      (let [opts {:program (fake/program dir) :number 7}
            checks #(valid schema/Checks (gh/pr-checks (merge opts %)))]
        (is (= [{:name "CodeQL" :workflow nil :event nil :bucket :pass :state :success
                 :description nil :url "https://github.com/a/b/runs/1"
                 :started-at "2026-12-14T21:12:03Z"
                 :completed-at "2026-12-14T21:12:04Z"}
                {:bucket :fail :state :timed-out :workflow "CI" :event :push}
                {:bucket :pending :state :in-progress :url nil :completed-at nil}]
               (map #(select-keys %1 %2)
                    (checks {})
                    [(keys resource/check-fields)
                     [:bucket :state :workflow :event]
                     [:bucket :state :url :completed-at]])))
        (testing "a failure status that reports failed checks is a result"
          (is (= [:fail] (map :bucket (checks {})))))
        (testing "no checks"
          (is (= [] (checks {})))
          (is (= [] (checks {:required? true}))))
        (is (= :not-found (:kind (failure #(gh/pr-checks opts)))))
        (is (= :parse-failed (:kind (failure #(gh/pr-checks opts)))))
        (is (= [false false false true]
               (map #(boolean (some #{"--required"} (:args %)))
                    (take 4 (fake/calls dir)))))))))

(deftest pr-checks-failure-status
  ;; Older gh exits with 1 for failed and 8 for pending checks, and still prints
  ;; them. Any other failure is an error, even with JSON on stdout.
  (let [check {"bucket" "fail" "completedAt" "2026-12-14T21:12:04Z" "description" ""
               "event" "" "link" "" "name" "CI" "startedAt" "2026-12-14T21:12:03Z"
               "state" "FAILURE" "workflow" ""}
        pending (assoc check "bucket" "pending" "state" "IN_PROGRESS")
        passed (assoc check "bucket" "pass" "state" "SUCCESS")]
    (with-gh [dir [{:out (json/generate-string [pending]) :exit 8}
                   {:out (json/generate-string [(assoc check "bucket" "cancel")]) :exit 1}
                   {:out "[]" :exit 1}
                   {:out (json/generate-string [passed]) :exit 1}
                   {:out (json/generate-string [pending]) :exit 1}
                   {:out (json/generate-string [check]) :exit 8}
                   {:out (json/generate-string [check]) :exit 2}
                   {:out (json/generate-string [check]) :exit 1
                    :err "gh: HTTP 401: Bad credentials\n"}]]
      (let [opts {:program (fake/program dir) :number 7}]
        (is (= [:pending] (map :bucket (gh/pr-checks opts))))
        (is (= [:cancel] (map :bucket (gh/pr-checks opts))))
        (is (= [:command-failed :command-failed :command-failed :command-failed
                :command-failed :unauthenticated]
               (repeatedly 6 #(:kind (failure (fn [] (gh/pr-checks opts)))))))))))

(deftest pr-checks-of-a-known-head
  (let [oid "9fceb02d0ae598e95dc970b74767f19372d61af8"
        other "0000000000000000000000000000000000000001"
        head #(hash-map :out (json/generate-string {"headRefOid" %}))
        checks {:out (json/generate-string
                      [{"bucket" "pass" "completedAt" "" "description" "" "event" ""
                        "link" "" "name" "CI" "startedAt" "" "state" "SUCCESS"
                        "workflow" ""}])}]
    (with-gh [dir [(head oid) checks (head oid)
                   (head other)
                   (head oid) checks (head other)]]
      (let [opts {:program (fake/program dir) :repo "a/b" :number 7 :head-oid oid}]
        (is (= [:pass] (map :bucket (valid schema/Checks (gh/pr-checks opts)))))
        (is (= [["pr" "view" "7" "--repo=a/b" "--json=headRefOid"]
                ["pr" "checks" "7" "--repo=a/b"]
                ["pr" "view" "7" "--repo=a/b" "--json=headRefOid"]]
               (map #(vec (remove (fn [a] (re-find #"^--json=.*bucket" a)) (:args %)))
                    (take 3 (fake/calls dir)))))
        (testing "the head moved before or while the checks were read"
          (is (= :conflict (:kind (failure #(gh/pr-checks opts)))))
          (is (= :conflict (:kind (failure #(gh/pr-checks opts)))))
          (is (= 7 (count (fake/calls dir)))))))))

(deftest invalid-options
  (with-gh [dir []]
    (are [f opts] (= :invalid-options
                     (:kind (failure #(f (assoc opts :program (fake/program dir))))))
      gh/pr-view {}
      gh/pr-view {:number 1 :fields [:pinned?]}
      gh/pr-list {:state :draft}
      gh/pr-list {:draft? "yes"}
      gh/pr-files {:number 0}
      gh/pr-files {:number 1 :repo "a/b/../c/d"}
      gh/pr-diff {:number "7"}
      gh/pr-checks {:number 1 :required? nil}
      gh/pr-reviews {:number 1 :limit 3})
    (is (empty? (fake/calls dir)))))
