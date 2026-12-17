(ns clj-gh.issue-test
  "Response shapes are from gh 2.107.0, with other values."
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.impl.resource :as resource]
            [clj-gh.schema :as schema]
            [clojure.test :refer [are deftest is testing]]))

(def ^:private issue
  {"assignees" [{"id" "MDQ6" "login" "hubot" "name" "" "databaseId" 1}]
   "author" {"id" "U_1" "is_bot" false "login" "octocat" "name" "Octo Cat"}
   "body" "Text ☃\n"
   "closedAt" "2026-06-02T09:07:00Z"
   "createdAt" "2026-05-08T09:21:35Z"
   "labels" [{"id" "L1" "name" "bug" "description" "" "color" "d73a4a"}]
   "milestone" {"number" 8 "title" "Backlog" "description" "Later" "dueOn" nil}
   "number" 42
   "state" "CLOSED"
   "stateReason" "NOT_PLANNED"
   "title" "A title"
   "updatedAt" "2026-06-02T10:17:32Z"
   "url" "https://github.com/a/b/issues/42"})

(def ^:private open-issue
  (merge issue {"closedAt" nil "milestone" nil "state" "OPEN" "stateReason" ""
                "author" {"is_bot" true "login" "app/dependabot"}
                "labels" [] "assignees" [] "number" 43}))

(deftest field-names-match-the-contract
  (is (= (set (rest schema/IssueField))
         (set (keys resource/issue-fields))
         (set (keep #(when (vector? %) (first %)) schema/Issue)))))

(deftest issue-list
  (with-gh [dir [{:out (json/generate-string [issue open-issue])}
                 {:out "[]\n"}
                 {:out "[{\"number\":1}]"}]]
    (let [opts {:program (fake/program dir) :repo "a/b"}
          [closed open :as issues] (valid schema/Issues (gh/issue-list opts))]
      (is (= 2 (count issues)))
      (is (= {:assignees [{:login "hubot" :name nil}]
              :author {:login "octocat" :name "Octo Cat" :bot? false}
              :closed-at "2026-06-02T09:07:00Z"
              :created-at "2026-05-08T09:21:35Z"
              :labels [{:name "bug" :description nil :color "d73a4a"}]
              :milestone {:number 8 :title "Backlog" :description "Later" :due-on nil}
              :number 42
              :state :closed
              :state-reason :not-planned
              :title "A title"
              :updated-at "2026-06-02T10:17:32Z"
              :url "https://github.com/a/b/issues/42"}
             closed))
      (testing "a missing value is nil, and a field that was not requested is absent"
        (is (= {:author {:login "app/dependabot" :bot? true} :closed-at nil
                :milestone nil :state :open :state-reason nil}
               (select-keys open [:author :closed-at :milestone :state :state-reason
                                  :body :comments]))))
      (testing "no issues"
        (is (= [] (gh/issue-list (assoc opts :state :closed)))))
      (testing "only the requested fields"
        (is (= [{:number 1}] (gh/issue-list (assoc opts :fields [:number :number])))))
      (is (= [["issue" "list" "--repo=a/b"
               (str "--json=number,title,state,stateReason,author,labels,assignees,"
                    "milestone,createdAt,updatedAt,closedAt,url")]
              ["issue" "list" "--repo=a/b" "--state=closed"]
              ["issue" "list" "--repo=a/b" "--json=number"]]
             (update (mapv :args (fake/calls dir)) 1 pop))))))

(deftest issue-view
  (with-gh [dir [{:out (json/generate-string issue)}
                 {:err "GraphQL: Could not resolve to an issue or pull request with the number of 9. (repository.issue)\n"
                  :exit 1}
                 {:out "{\"title\":\"no number\"}"}
                 {:out "[]"}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :number 42}]
      (is (= {:number 42 :body "Text ☃\n"}
             (select-keys (valid schema/Issue (gh/issue-view opts)) [:number :body])))
      (is (= ["issue" "view" "42" "--repo=a/b"]
             (pop (:args (first (fake/calls dir))))))
      (is (= {:kind :not-found
              :message "Could not resolve to an issue or pull request with the number of 9. (repository.issue)"}
             (select-keys (failure #(gh/issue-view (assoc opts :number 9)))
                          [:kind :message])))
      (testing "unexpected output"
        (is (= :parse-failed
               (:kind (failure #(gh/issue-view (assoc opts :fields [:title :number]))))))
        (is (= :parse-failed (:kind (failure #(gh/issue-view opts)))))))))

(deftest issue-comments
  (with-gh [dir [{:out (json/generate-string
                        {"comments"
                         [{"id" "IC_1" "author" {"login" "octocat"}
                           "authorAssociation" "FIRST_TIME_CONTRIBUTOR"
                           "body" "Hi" "createdAt" "2026-05-11T15:47:55Z"
                           "includesCreatedEdit" false "isMinimized" false
                           "minimizedReason" "" "reactionGroups" []
                           "url" "https://github.com/a/b/issues/42#issuecomment-1"
                           "viewerDidAuthor" false}
                          {"id" "IC_2" "author" {"login" ""} "authorAssociation" "NONE"
                           "body" "" "createdAt" "2026-05-12T15:47:55Z"
                           "url" "https://github.com/a/b/issues/42#issuecomment-2"}]})}]]
    (is (= [{:id "IC_1" :database-id 1 :url "https://github.com/a/b/issues/42#issuecomment-1"
             :author {:login "octocat"} :author-association :first-time-contributor
             :body "Hi" :created-at "2026-05-11T15:47:55Z"}
            {:id "IC_2" :database-id 2 :url "https://github.com/a/b/issues/42#issuecomment-2"
             :author nil :author-association :none
             :body "" :created-at "2026-05-12T15:47:55Z"}]
           (valid schema/Comments
                  (gh/issue-comments {:program (fake/program dir) :number 42}))))
    (is (= [["issue" "view" "42" "--json=comments"]] (map :args (fake/calls dir))))))

(deftest invalid-options
  (with-gh [dir []]
    (are [f opts] (= :invalid-options
                     (:kind (failure #(f (assoc opts :program (fake/program dir))))))
      gh/issue-view {}
      gh/issue-view {:number "42"}
      gh/issue-view {:number -1}
      gh/issue-view {:number 1 :repo "b"}
      gh/issue-view {:number 1 :repo "--web/b"}
      gh/issue-view {:number 1 :repo "https://github.com/a/b"}
      gh/issue-view {:number 1 :fields [:nope]}
      gh/issue-view {:number 1 :fields []}
      gh/issue-list {:state "open"}
      gh/issue-list {:limit 0}
      gh/issue-list {:labels "bug"}
      gh/issue-list {:labels [""]}
      gh/issue-comments {:number 1 :fields [:body]})
    (is (empty? (fake/calls dir)))))
