(ns clj-gh.real-gh-test
  "Mutations with the real gh and a local server in place of GitHub. They check
  the requests that gh sends, and what happens when a later request fails."
  (:require [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.schema :as schema]
            [clj-gh.server :as server]
            [clojure.test :refer [are deftest is testing]]))

(def ^:private issue-url "https://github.com/me/app/issues/12")
(def ^:private pr-url "https://github.com/me/app/pull/13")

(defn- nodes
  "A page of results. gh refuses fields that are not in the query."
  [& xs]
  {:nodes xs :pageInfo {:hasNextPage false}})

(def ^:private repository
  {:id "R1" :name "app" :owner {:login "me"} :hasIssuesEnabled true
   :viewerPermission "ADMIN" :defaultBranchRef {:name "main"}})

(def ^:private answers
  "Data for each GraphQL operation that gh uses, by name."
  {"UserCurrent" {:viewer {:login "me"}}
   "IssueRepositoryInfo" {:repository repository}
   "RepositoryInfo" {:repository repository}
   "RepositoryLabelList" {:repository {:labels (nodes {:id "L1" :name "bug"}
                                                      {:id "L2" :name "a,b"})}}
   "RepositoryMilestoneList" {:repository {:milestones (nodes {:id "M1" :title "v1"})}}
   "IssueByNumber" {:repository
                    {:hasIssuesEnabled true
                     :issue {:__typename "Issue" :id "I12" :number 12 :title "old"
                             :state "OPEN" :url issue-url
                             :assignedActors {:nodes [{:__typename "User" :id "U1" :login "bob"}]
                                              :totalCount 1}}}}
   "PullRequestByNumber" {:repository
                          {:pullRequest
                           {:id "P13" :number 13 :title "old" :state "OPEN" :isDraft true
                            :url pr-url :baseRefName "main" :headRefName "f"
                            :reviewRequests (nodes {:requestedReviewer
                                                    {:__typename "User" :login "bob"}})}}}
   "PullRequestForBranch" {:repository {:pullRequests (nodes)
                                        :defaultBranchRef {:name "main"}}}
   "PullRequestProjectItems" {:repository {:pullRequest {:projectItems (nodes)}}}
   "IssueCreate" {:createIssue {:issue {:id "I12" :url issue-url}}}
   "IssueUpdate" {:updateIssue {:__typename "UpdateIssuePayload"}}
   "IssueClose" {:closeIssue {:issue {:id "I12"}}}
   "ReplaceActorsForAssignable" {:replaceActorsForAssignable {:__typename "x"}}
   "LabelAdd" {:addLabelsToLabelable {:__typename "x"}}
   "LabelRemove" {:removeLabelsFromLabelable {:__typename "x"}}
   "CommentCreate" {:addComment {:commentEdge {:node {:url (str issue-url "#issuecomment-5")}}}}
   "PullRequestCreate" {:createPullRequest {:pullRequest {:id "P13" :url pr-url}}}
   "PullRequestCreateMetadata" {:updatePullRequest {:clientMutationId ""}}
   "PullRequestUpdate" {:updatePullRequest {:__typename "x"}}
   "PullRequestReadyForReview" {:markPullRequestReadyForReview {:pullRequest {:id "P13"}}}
   "PullRequestClose" {:closePullRequest {:pullRequest {:id "P13"}}}
   "RequestReviewsByLogin" {:requestReviewsByLogin {:clientMutationId ""}}})

(defn- operation [{{:strs [query]} :body}]
  (some->> query (re-find #"(query|mutation)\s+(\w+)") rest vec))

(defn- respond [changed {:keys [target] :as request}]
  (let [[_ operation] (operation request)
        answer (get (merge answers changed) operation)]
    (cond
      (not= "/graphql" target) (get changed target {:status 404 :body {:message "Not Found"}})
      (= :close answer) :close
      (= :unknown answer)
      {:body {:data {} :errors [{:type "NOT_FOUND"
                                 :message "Could not resolve to a User with the login of 'x'."}]}}
      answer {:body {:data answer}}
      :else {:body {:errors [{:message (str "No answer for " operation)}]}})))

(defn- run
  "Call `f` with the options for a local server. Returns `:value` or `:error`, and
  the changes that gh requested as `:sent`. `changed` replaces some answers."
  [changed f opts]
  (let [{:keys [env requests stop!]} (server/start! #(respond changed %))]
    (try
      (let [call #(f (merge {:repo "me/app" :env env :timeout-ms 20000} opts))
            result (try {:value (call)} (catch Exception e {:error (failure #(throw e))}))]
        (assoc result :sent
               (vec (for [{:keys [method target body] :as request} @requests
                          :let [[kind operation] (operation request)]
                          :when (or (= "mutation" kind) (and (nil? kind) (not= :get method)))]
                      (if operation
                        [operation (get-in body ["variables" "input"])]
                        [method target body])))))
      (finally (stop!)))))

(defn- input
  "The input of one operation. gh can send several at the same time, so their
  order is not fixed."
  [sent operation]
  (let [found (filter #(= operation (first %)) sent)]
    (is (= 1 (count found)) operation)
    (second (first found))))

(deftest create-an-issue
  (let [{:keys [value sent]}
        (run {} gh/issue-create! {:title "-t ☃" :body "a\n`b`" :labels ["bug" "a,b"]
                                  :assignees ["@me" "ada"] :milestone "v1"})]
    (is (= {:number 12 :url issue-url} (valid schema/IssueRef value)))
    (is (= {"repositoryId" "R1" "title" "-t ☃" "body" "a\n`b`" "labelIds" ["L1" "L2"]
            "milestoneId" "M1"}
           (dissoc (input sent "IssueCreate") "projectIds")))
    (is (= {"assignableId" "I12" "actorLogins" ["bob" "me" "ada"]}
           (input sent "ReplaceActorsForAssignable"))))
  (testing "a label that does not exist stops it before the change"
    (let [{:keys [error sent]} (run {} gh/issue-create! {:title "t" :labels ["nope"]})]
      (is (= [:not-found nil []] [(:kind error) (:created error) sent]))))
  (testing "an error after the issue exists has the issue"
    (are [answer kind] (= [kind {:number 12 :url issue-url}]
                          ((juxt :kind :created)
                           (:error (run {"ReplaceActorsForAssignable" answer}
                                        gh/issue-create! {:title "t" :assignees ["x"]}))))
      :unknown :not-found
      :close :unavailable))
  (testing "a lost connection, when the issue can exist"
    (is (= [:unavailable nil]
           ((juxt :kind :created) (:error (run {"IssueCreate" :close} gh/issue-create!
                                               {:title "t"})))))))

(deftest change-an-issue
  (are [f opts expected] (= expected (let [{:keys [value sent]} (run {} f (assoc opts :number 12))]
                                       [value sent]))
    gh/issue-close! {:reason :not-planned}
    [{:changed? true} [["IssueClose" {"issueId" "I12" "stateReason" "NOT_PLANNED"}]]]
    gh/issue-reopen! {}
    [{:changed? false} []]
    gh/issue-comment! {:body "-x\n☃"}
    [{:database-id 5 :url (str issue-url "#issuecomment-5")}
     [["CommentCreate" {"subjectId" "I12" "body" "-x\n☃"}]]])
  (testing "people are added to those who are there"
    (is (= {"assignableId" "I12" "actorLogins" ["bob" "ada"]}
           (input (:sent (run {} gh/issue-edit! {:number 12 :add-assignees ["ada"]}))
                  "ReplaceActorsForAssignable")))))

(deftest create-a-pull-request
  (let [opts {:title "t" :head "you:f" :base "main"}
        {:keys [value sent]} (run {} gh/pr-create! (assoc opts :draft? true :labels ["bug"]
                                                          :reviewers ["ada" "org/team"]))]
    (is (= {:number 13 :url pr-url} (valid schema/PrRef value)))
    (is (= {"repositoryId" "R1" "title" "t" "body" "" "headRefName" "you:f"
            "baseRefName" "main" "draft" true "maintainerCanModify" true}
           (input sent "PullRequestCreate")))
    (is (= [["ada"] ["org/team"]]
           ((juxt #(get % "userLogins") #(get % "teamSlugs")) (input sent "RequestReviewsByLogin"))))
    (testing "an error after it exists has the pull request"
      (is (= [:not-found {:number 13 :url pr-url}]
             ((juxt :kind :created) (:error (run {"RequestReviewsByLogin" :unknown}
                                                 gh/pr-create! (assoc opts :reviewers ["x"])))))))))

(deftest change-a-pull-request
  (are [f opts expected] (= expected (let [{:keys [value sent]} (run {} f (assoc opts :number 13))]
                                       [value sent]))
    gh/pr-ready! {}
    [{:changed? true} [["PullRequestReadyForReview" {"pullRequestId" "P13"}]]]
    gh/pr-close! {}
    [{:changed? true} [["PullRequestClose" {"pullRequestId" "P13"}]]]
    gh/pr-edit! {:title "x" :base "dev"}
    [{:number 13 :url pr-url}
     [["PullRequestUpdate" {"pullRequestId" "P13" "title" "x" "baseRefName" "dev"}]]])
  (testing "reviewers are added to those who are there"
    (is (= ["ada" "bob"]
           (sort (get (input (:sent (run {} gh/pr-edit! {:number 13 :add-reviewers ["ada"]}))
                             "RequestReviewsByLogin")
                      "userLogins")))))
  (testing "a merge names the commit"
    (let [oid (apply str (repeat 40 "a"))
          target "/repos/me/app/pulls/13/merge"]
      (is (= {:value {:oid oid} :sent [[:put target {"merge_method" "squash" "sha" oid}]]}
             (run {target {:body {:sha oid :merged true :message "ok"}}}
                  gh/pr-merge! {:number 13 :method :squash :head-oid oid})))
      (is (= :conflict
             (:kind (:error (run {target {:status 409 :body {:message "Head branch was modified."}}}
                                 gh/pr-merge! {:number 13 :method :squash :head-oid oid}))))))))
