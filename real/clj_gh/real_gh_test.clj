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
   "SearchType_enumValues" {:SearchType {:enumValues [{:name "ISSUE"} {:name "ISSUE_ADVANCED"}]}}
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

(defn- respond [changed {:keys [method target] :as request}]
  (let [[_ operation] (operation request)
        answer (get (merge answers changed) operation)]
    (cond
      (not= "/graphql" target) (get changed [method target] {:status 404 :body {:message "Not Found"}})
      ;; The whole response, and not only its data.
      (:response answer) (:response answer)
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
             (run {[:put target] {:body {:sha oid :merged true :message "ok"}}}
                  gh/pr-merge! {:number 13 :method :squash :head-oid oid})))
      (is (= :conflict
             (:kind (:error (run {[:put target] {:status 409 :body {:message "Head branch was modified."}}}
                                 gh/pr-merge! {:number 13 :method :squash :head-oid oid}))))))))

(deftest releases
  (let [url "https://github.com/me/app/releases/tag/v1"
        path "/repos/me/app/releases"
        release {:id 7 :tag_name "v1" :html_url url :assets []}
        ok {:value {:tag-name "v1" :url url}}
        create {[:post path] {:status 201 :body release}}
        edit {[:get (str path "/tags/v1")] {:body release}
              [:patch (str path "/7")] {:body release}}
        new-tag {"tag_name" "v1" "target_commitish" "main"}]
    (are [changed f opts sent] (= (assoc ok :sent [sent]) (run changed f (assoc opts :tag "v1")))
      create gh/release-create! {:target "main" :name "-One" :body "n\n☃"}
      [:post path (assoc new-tag "name" "-One" "body" "n\n☃" "draft" false "prerelease" false)]
      create gh/release-create! {:target "main" :generate-notes? true :draft? true
                                 :prerelease? true :latest? false}
      [:post path (assoc new-tag "generate_release_notes" true "draft" true "prerelease" true
                         "make_latest" "false")]
      edit gh/release-edit! {:name "Two" :draft? false}
      [:patch (str path "/7") {"tag_name" "v1" "name" "Two" "draft" false}]
      edit gh/release-edit! {:body ""}
      [:patch (str path "/7") {"tag_name" "v1" "body" ""}])
    (testing "without :target the tag must exist"
      (let [{:keys [error sent]} (run {"RepositoryFindRef" {:repository {:ref nil}}}
                                      gh/release-create! {:tag "v1"})]
        (is (= [:not-found []] [(:kind error) sent]))))
    (testing "errors"
      (are [kind changed f opts] (= kind (:kind (:error (run changed f (assoc opts :tag "v1")))))
        :conflict {[:post path] {:status 422
                                 :body {:message "Validation Failed"
                                        :errors [{:resource "Release" :field "tag_name"
                                                  :code "already_exists"}]}}}
        gh/release-create! {:target "main"}
        :unavailable {[:post path] :close} gh/release-create! {:target "main"}
        :not-found {"RepositoryReleaseByTag" {:repository {:release nil}}}
        gh/release-edit! {:name "x"}))))

(deftest workflow-run
  (let [path "/repos/me/app/actions/workflows/"
        target (str path "5/dispatches")
        run-it (fn [response opts]
                 (run {[:get (str path "ci.yml")]
                       {:body {:id 5 :name "CI" :path ".github/workflows/ci.yml" :state "active"}}
                       [:post target] response}
                      gh/workflow-run! (merge {:workflow "ci.yml" :ref "main"} opts)))]
    (testing "the inputs are text, also when gh could read them as something else"
      (is (= {:value {:run-id 99 :url "https://github.com/me/app/actions/runs/99"}
              :sent [[:post target {"ref" "main" "return_run_details" true
                                    "inputs" {"a" "-x ☃" "b" "@file" "c" "true"}}]]}
             (run-it {:body {:workflow_run_id 99
                             :html_url "https://github.com/me/app/actions/runs/99"}}
                     {:inputs {"a" "-x ☃" "b" "@file" "c" "true"}}))))
    (is (nil? (:value (run-it {:status 204} {}))) "GitHub does not name the run")
    (is (= :invalid-request
           (:kind (:error (run-it {:status 422 :body {:message "Workflow does not have 'workflow_dispatch' trigger"}}
                                  {})))))
    (is (= :unavailable (:kind (:error (run-it :close {})))))))

(deftest empty-text
  (are [f operation more] (= "" (get (input (:sent (run {} f (merge {:body ""} more))) operation)
                                     "body"))
    gh/issue-edit! "IssueUpdate" {:number 12}
    gh/pr-edit! "PullRequestUpdate" {:number 13}))

(deftest names-in-a-path
  (doseq [[name encoded] {"help wanted" "help%20wanted" "a/b" "a%2Fb" "50%?" "50%25%3F"
                          "a+b" "a%2Bb" "☃#1" "%E2%98%83%231"}
          :let [target (str "/repos/me/app/labels/" encoded)]]
    (is (= [[:patch target {"color" "ffffff"}]]
           (:sent (run {[:patch target] {:body {:id 1 :name name :color "ffffff"
                                                :description nil :default false}}}
                       gh/label-edit! {:name name :color "ffffff"})))
        name)))

(deftest a-change-is-sent-once
  (doseq [[response kind] {:close :unavailable
                           {:status 502 :body {}} :unavailable
                           {:status 503 :body {}} :unavailable
                           {:status 429 :body {:message "slow down"}} :rate-limited
                           {:status 403 :body {:message "You have exceeded a secondary rate limit"}}
                           :rate-limited}
          [f opts changed] [[gh/issue-create! {:title "t"} {"IssueCreate" {:response response}}]
                            [gh/issue-comment! {:number 12 :body "b"} {"CommentCreate" {:response response}}]
                            [gh/issue-close! {:number 12} {"IssueClose" {:response response}}]
                            [gh/issue-edit! {:number 12 :title "x"} {"IssueUpdate" {:response response}}]
                            [gh/pr-ready! {:number 13} {"PullRequestReadyForReview" {:response response}}]
                            [gh/pr-edit! {:number 13 :title "x"} {"PullRequestUpdate" {:response response}}]
                            [gh/pr-close! {:number 13} {"PullRequestClose" {:response response}}]
                            [gh/pr-review! {:number 13 :event :approve}
                             {[:post "/repos/me/app/pulls/13/reviews"] response}]]]
    (let [{:keys [error sent]} (run changed f opts)]
      (is (= [kind 1] [(:kind error) (count sent)]) (pr-str response opts)))))

(deftest order-of-lists
  ;; The docstrings describe the order. It depends on the query that gh chooses.
  (let [query (fn [f opts]
                (let [{:keys [env requests stop!]} (server/start! #(respond {} %))]
                  (try (failure #(f (merge {:env env :timeout-ms 20000} opts)))
                       (let [{:strs [query variables]} (:body (last @requests))]
                         (or (get variables "query") (get variables "q")
                             (second (re-find #"orderBy: ?\{ ?field: (\w+, direction: \w+)" query))))
                       (finally (stop!)))))]
    (are [f opts expected] (= expected (query f (if (= f gh/repo-list) opts (assoc opts :repo "me/app"))))
      gh/issue-list {} "CREATED_AT, direction: DESC"
      gh/issue-list {:search "hang sort:created-desc"}
      "( hang sort:created-desc ) repo:me/app state:open type:issue"
      gh/pr-list {:state :closed} "CREATED_AT, direction: DESC"
      gh/pr-list {:draft? true} "draft:true repo:me/app state:open type:pr"
      gh/repo-list {:owner "me" :fork? false :visibility :public} "PUSHED_AT, direction: DESC"
      gh/repo-list {:owner "me" :visibility :internal}
      "sort:updated-desc fork:true is:internal user:me"
      gh/repo-list {:owner "me" :archived? false :language "Go" :topics ["x"]}
      "sort:updated-desc archived:false fork:true language:Go topic:x user:me")))
