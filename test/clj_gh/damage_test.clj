(ns clj-gh.damage-test
  "Operations with damaged output from gh. Each operation runs on a response in
  its normal form with one change in it: cut or replaced text, or a JSON value
  that is missing or has another type. The result must be an error of the library
  or data that matches the contract, and never an exception from a conversion.
  The shapes are those of the other tests. No process starts here."
  (:require [cheshire.core :as json]
            [clj-gh.core :as gh]
            [clj-gh.impl.process :as process]
            [clj-gh.schema :as schema]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [malli.core :as m]))

(def ^:private t1 "2026-12-16T20:34:57Z")

(def ^:private user
  {"id" "U_1" "is_bot" false "login" "octocat" "name" "Octo Cat"})

(def ^:private label
  {"id" "L1" "name" "bug" "description" "" "color" "d73a4a"})

(def ^:private comment*
  {"id" "IC_1" "author" {"login" "octocat"} "authorAssociation" "MEMBER" "body" "Hi"
   "createdAt" t1 "url" "https://github.com/a/b/issues/42#issuecomment-1"})

(def ^:private issue
  {"assignees" [user] "author" user "body" "Text ☃\n" "closedAt" t1
   "comments" [comment*] "createdAt" t1 "id" "I_1" "isPinned" false
   "labels" [label]
   "milestone" {"number" 8 "title" "Backlog" "description" "Later" "dueOn" nil}
   "number" 42 "state" "CLOSED" "stateReason" "NOT_PLANNED" "title" "A title"
   "updatedAt" t1 "url" "https://github.com/a/b/issues/42"})

(def ^:private pull-request
  (merge issue
         {"additions" 3 "baseRefName" "main" "baseRefOid" "aaa" "changedFiles" 1
          "closingIssuesReferences" [{"number" 12 "url" "https://github.com/a/b/issues/12"
                                      "repository" {"name" "b" "owner" {"login" "a"}}}]
          "files" [{"path" "x" "additions" 1 "deletions" 0 "changeType" "ADDED"}]
          "deletions" 0 "headRefName" "topic" "headRefOid" "bbb"
          "headRepository" {"id" "R_1" "name" "b" "nameWithOwner" "a/b"}
          "isCrossRepository" false "isDraft" true "maintainerCanModify" false
          "mergeCommit" {"oid" "ccc"} "mergeStateStatus" "BLOCKED"
          "mergeable" "MERGEABLE" "mergedAt" t1 "mergedBy" user
          "reviewDecision" "REVIEW_REQUIRED"
          "reviewRequests" [{"__typename" "User" "login" "hubot"}
                            {"__typename" "Team" "name" "Core" "slug" "a/core"}]
          "reviews" [{"id" "PRR_1" "author" {"login" "hubot"}
                      "authorAssociation" "MEMBER" "body" "" "submittedAt" t1
                      "state" "APPROVED" "commit" {"oid" "abc"}}]
          "state" "MERGED"}))

(def ^:private check
  {"bucket" "pass" "completedAt" t1 "description" "" "event" "push"
   "link" "https://github.com/a/b/runs/1" "name" "CodeQL" "startedAt" t1
   "state" "SUCCESS" "workflow" "CI"})

(def ^:private repository
  {"createdAt" t1 "defaultBranchRef" {"name" "main"} "description" "Text"
   "diskUsage" 10 "forkCount" 1 "homepageUrl" "" "id" "R_1" "isArchived" false
   "isEmpty" false "isFork" true "isPrivate" false "isTemplate" false
   "licenseInfo" {"key" "mit" "name" "MIT License"} "name" "b"
   "nameWithOwner" "a/b" "owner" {"id" "U_1" "login" "a"}
   "parent" {"id" "R_0" "name" "up" "owner" {"id" "U_0" "login" "orig"}}
   "primaryLanguage" {"name" "Clojure"} "pushedAt" t1
   "repositoryTopics" [{"name" "cli"}] "sshUrl" "git@github.com:a/b.git"
   "stargazerCount" 2 "updatedAt" t1 "url" "https://github.com/a/b"
   "viewerPermission" "ADMIN" "visibility" "PUBLIC"})

(def ^:private run
  {"attempt" 1 "conclusion" "failure" "createdAt" t1 "databaseId" 50012741672
   "displayTitle" "A title" "event" "push" "headBranch" "main" "headSha" "abc"
   "name" "CI" "number" 3 "startedAt" t1 "status" "completed" "updatedAt" t1
   "url" "https://github.com/a/b/actions/runs/50012741672"
   "workflowDatabaseId" 9 "workflowName" "CI"
   "jobs" [{"name" "build" "databaseId" 7 "status" "completed" "conclusion" "success"
            "startedAt" t1 "completedAt" t1 "url" "https://github.com/a/b/actions/runs/1/job/7"
            "steps" [{"name" "Set up job" "number" 1 "status" "completed"
                      "conclusion" "success" "startedAt" t1 "completedAt" t1}]}]})

(def ^:private release
  {"assets" [{"contentType" "text/plain" "createdAt" t1 "downloadCount" 2 "label" ""
              "name" "a.txt" "size" 5 "state" "uploaded" "updatedAt" t1
              "url" "https://github.com/a/b/releases/download/v1/a.txt"}]
   "author" user "body" "" "createdAt" t1 "isDraft" false "isLatest" true
   "isPrerelease" true "name" "One" "publishedAt" t1 "tagName" "v1"
   "targetCommitish" "main" "url" "https://github.com/a/b/releases/tag/v1"})

(def ^:private milestone
  {"number" 8 "title" "Backlog" "description" "" "state" "open" "open_issues" 3
   "closed_issues" 4 "due_on" nil "created_at" t1 "updated_at" t1 "closed_at" nil
   "html_url" "https://github.com/a/b/milestone/8"})

(def ^:private found-issue
  {"repository_url" "https://api.github.com/repos/a/b" "number" 1 "title" "T"
   "state" "closed" "state_reason" "not_planned" "pull_request" {"merged_at" t1}
   "draft" false "user" {"login" "octocat" "type" "User"}
   "assignees" [{"login" "octocat" "type" "User"}] "labels" [label]
   "milestone" milestone "comments" 2 "created_at" t1 "updated_at" t1
   "closed_at" t1 "html_url" "https://github.com/a/b/pull/1"})

(def ^:private found-repo
  {"full_name" "a/b" "name" "b" "owner" {"login" "a" "type" "Organization"}
   "description" "D" "visibility" "public" "archived" false "fork" false
   "is_template" false "language" "Clojure" "topics" ["cli"]
   "license" {"key" "mit" "name" "MIT License"} "default_branch" "main"
   "homepage" "" "stargazers_count" 2 "forks_count" 1 "created_at" t1
   "updated_at" t1 "pushed_at" t1 "html_url" "https://github.com/a/b"})

(defn- found [item]
  {"total_count" 1 "incomplete_results" false "items" [item]})

(def ^:private operations
  "Each operation with its options and one of `:json`, `:http` (a response with
  headers), `:out` and `:err`."
  (let [number {:repo "a/b" :number 42}
        item-url {:out "https://github.com/a/b/issues/42\n"}
        paged "query($endCursor: String) {x(after: $endCursor) {pageInfo {hasNextPage endCursor}}}"]
    [[#'gh/api {:path "x"} {:http {"a" [1 nil]}}]
     [#'gh/api! {:path "x" :method :post} {:http {"a" 1}}]
     [#'gh/api-pages {:path "x"} {:json [[1] {"a" 2}]}]
     [#'gh/graphql {:query "{a}"} {:http {"data" {"a" 1}}}]
     [#'gh/graphql! {:query "mutation {a}"} {:http {"data" {"a" 1}}}]
     [#'gh/graphql-pages {:query paged}
      {:json [{"data" {"x" {"pageInfo" {"hasNextPage" false "endCursor" "c"}}}}]}]
     [#'gh/auth-status {}
      {:json {"hosts" {"github.com" [{"state" "success" "active" true "host" "github.com"
                                      "login" "octocat" "tokenSource" "keyring" "error" ""
                                      "scopes" "gist, repo" "gitProtocol" "https"}]}}}]
     [#'gh/issue-list {:fields (vec (rest schema/IssueField))} {:json [issue issue]}]
     [#'gh/issue-view number {:json issue}]
     [#'gh/issue-comments number {:json {"comments" [comment*]}}]
     [#'gh/pr-list {:fields (vec (rest schema/PrField))} {:json [pull-request]}]
     [#'gh/pr-view number {:json pull-request}]
     [#'gh/pr-reviews number {:json pull-request}]
     [#'gh/pr-files number
      {:json [[{"filename" "new" "previous_filename" "old" "status" "renamed"
                "additions" 0 "deletions" 0}]]}]
     [#'gh/pr-checks number {:json [check]}]
     [#'gh/repo-view {:fields (vec (rest schema/RepoField))} {:json repository}]
     [#'gh/repo-list {} {:json [repository]}]
     [#'gh/run-list {} {:json [run]}]
     [#'gh/run-view {:run-id 1} {:json run}]
     [#'gh/release-list {} {:json [release]}]
     [#'gh/release-view {} {:json release}]
     [#'gh/label-list {} {:json [[label]]}]
     [#'gh/milestone-list {} {:json [[milestone]]}]
     [#'gh/search-issues {:query "x"} {:http (found found-issue)}]
     [#'gh/search-repos {:query "x"} {:http (found found-repo)}]
     [#'gh/issue-create! {:repo "a/b" :title "T"} item-url]
     [#'gh/issue-edit! (assoc number :title "T") item-url]
     [#'gh/issue-close! number {:err "✓ Closed issue a/b#42 (T)\n"}]
     [#'gh/issue-reopen! number {:err "! Issue a/b#42 (T) is already open\n"}]
     [#'gh/issue-comment! (assoc number :body "B")
      {:out "https://github.com/a/b/issues/42#issuecomment-7\n"}]
     [#'gh/comment-edit! {:repo "a/b" :comment-id 7 :body "B"}
      {:http {"html_url" "https://github.com/a/b/issues/42#issuecomment-7"}}]
     [#'gh/pr-create! {:repo "a/b" :head "h" :base "b" :title "T"}
      {:out "https://github.com/a/b/pull/42\n"}]
     [#'gh/pr-edit! (assoc number :title "T") {:out "https://github.com/a/b/pull/42\n"}]
     [#'gh/pr-ready! number
      {:err "✓ Pull request a/b#42 is marked as \"ready for review\"\n"}]
     [#'gh/pr-close! number {:err "✓ Closed pull request a/b#42 (T)\n"}]
     [#'gh/pr-reopen! number {:err "✓ Reopened pull request a/b#42 (T)\n"}]
     [#'gh/pr-review! (assoc number :event :approve)
      {:http {"id" 80 "node_id" "PRR_1" "state" "APPROVED" "commit_id" "abc"
              "html_url" "https://github.com/a/b/pull/42#pullrequestreview-80"}}]
     [#'gh/pr-merge! (assoc number :method :squash)
      {:http {"sha" "abc" "merged" true "message" "merged"}}]
     [#'gh/label-create! {:repo "a/b" :name "bug"} {:http label}]
     [#'gh/label-edit! {:repo "a/b" :name "bug" :color "d73a4a"} {:http label}]
     [#'gh/milestone-create! {:repo "a/b" :title "T"} {:http milestone}]
     [#'gh/milestone-edit! {:repo "a/b" :number 8 :title "T"} {:http milestone}]
     [#'gh/release-create! {:repo "a/b" :tag "v1"}
      {:out "https://github.com/a/b/releases/tag/v1\n"}]
     [#'gh/release-edit! {:repo "a/b" :tag "v1" :name "N"}
      {:out "https://github.com/a/b/releases/tag/v1\n"}]
     [#'gh/workflow-run! {:repo "a/b" :workflow "ci.yml" :ref "main"}
      {:out "https://github.com/a/b/actions/runs/5\n"}]
     [#'gh/run-rerun! {:repo "a/b" :run-id 5 :failed? true} {:http {"id" 5}}]
     [#'gh/run-cancel! {:repo "a/b" :run-id 5} {:http {"id" 5}}]]))

(def ^:private not-covered
  "Operations that return text as it is, `pr-auto-merge!`, which reads two
  responses of different forms, and `release-download!`, which reads no output of
  gh. Their tests are in the other namespaces."
  '#{error-data exec pr-diff run-log pr-auto-merge! release-download!})

(defn- output
  "The output streams of a response."
  [{:keys [http out err] :as response}]
  (cond
    (contains? response :json) {:out (json/generate-string (:json response)) :err ""}
    http {:out (str "HTTP/2.0 200 OK\nContent-Type: application/json\r\n\r\n"
                    (json/generate-string http))
          :err ""}
    :else {:out (or out "") :err (or err "")}))

(defn- replay
  "Call `f` with a response in place of a process. Returns its value, or the data
  of its error. Other exceptions are thrown."
  [f opts streams]
  (with-redefs [process/run (fn [_ _] (merge {:args [] :exit 0} streams))]
    (try {:value (f opts)}
         (catch Exception e
           (if-let [data (gh/error-data e)]
             {:error data}
             (throw e))))))

(defn- paths
  "The paths of all values inside a JSON value."
  [v]
  (mapcat (fn [[k child]] (cons [k] (map #(into [k] %) (paths child))))
          (cond (map? v) v
                (vector? v) (map-indexed vector v))))

(defn- damage-value [v [position change]]
  (let [all (vec (paths v))
        path (nth all (mod position (count all)))
        parent (pop path)
        without (fn [m] (if (map? m)
                          (dissoc m (peek path))
                          (into (subvec m 0 (peek path)) (subvec m (inc (peek path))))))]
    (cond
      (not= ::remove change) (assoc-in v path change)
      (empty? parent) (without v)
      :else (update-in v parent without))))

(defn- damage-text [s [kind position length text]]
  (let [start (if (= "" s) 0 (mod position (inc (count s))))
        end (min (count s) (+ start length))]
    (case kind
      :truncate (subs s 0 start)
      :delete (str (subs s 0 start) (subs s end))
      :insert (str (subs s 0 start) text (subs s start)))))

(def ^:private position (gen/choose 0 1000000))

(def ^:private value-damage
  (gen/tuple position
             (gen/elements [::remove nil true 0 -1 1.5 "" "x" "a b" [] ["x"] [nil] [[]]
                            {} {"name" 1} {"login" 1}])))

(def ^:private text-damage
  (gen/tuple (gen/elements [:truncate :delete :insert]) position (gen/choose 0 20)
             (gen/elements ["\n" " " "0" "\"" "," "null" "{" "x" "\r\n\r\n"])))

(defn- acceptable?
  "Whether the outcome is an error or data that matches the contract, as EDN."
  [valid? valid-error? {:keys [value error]}]
  (if error
    (valid-error? error)
    (and (valid? value)
         (= value (edn/read-string (pr-str value))))))

(deftest every-operation-is-covered
  (is (= (set (keys (apply dissoc (ns-publics 'clj-gh.core) not-covered)))
         (set (map (comp :name meta first) operations)))))

(deftest damaged-output
  (doseq [[v opts response] operations
          :let [[_ _ output-schema] (:malli/schema (meta v))
                ok? (partial acceptable? (m/validator output-schema)
                             (m/validator schema/ErrorData))
                kind (some #{:json :http} (keys response))
                stream (if (:err response) :err :out)
                check (fn [generator damage]
                        (let [result (tc/quick-check
                                      300
                                      (prop/for-all [change generator]
                                                    (ok? (replay v opts (damage change)))))]
                          (is (:pass? result)
                              (when-let [{:keys [smallest result]} (:shrunk result)]
                                (pr-str (first smallest) (damage (first smallest))
                                        (if (instance? Throwable result) (str result) result))))))]]
    (testing (:name (meta v))
      (is (some? (:value (replay v opts (output response)))) "the response itself")
      (testing "text"
        (check text-damage #(update (output response) stream damage-text %)))
      (when kind
        (testing "values"
          (check value-damage #(output {kind (damage-value (get response kind) %)})))))))

(deftest a-contract-error-names-the-field
  (let [bad (assoc issue "number" nil "state" "hunter2")
        {:keys [error]} (replay gh/issue-list {:repo "a/b"} (output {:json [issue bad]}))]
    (is (= {:kind :parse-failed :op :issue-list
            :problems [{:path [1 :number] :problem :invalid :expected schema/ItemNumber
                        :message "must be an integer of at least 1"}
                       {:path [1 :state] :problem :invalid
                        :expected [:enum :open :closed :merged]
                        :message "must be one of :open, :closed, :merged"}]}
           (update (select-keys error [:kind :op :problems]) :problems
                   (partial sort-by (comp str :path)))))
    (is (re-find #"\[1 :number\] must be" (:message error)))
    (is (not (re-find #"hunter2" (:message error))))
    (testing "a long list does not repeat a problem for every item"
      (is (= 5 (count (:problems (:error (replay gh/issue-list {:repo "a/b"}
                                                 (output {:json (repeat 50 bad)}))))))))))
