(ns clj-gh.live-test
  "Opt-in checks against GitHub with the user's gh login. Read only."
  (:require [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.schema :as schema]
            [clojure.test :refer [are deftest is testing]]
            [malli.core :as m]))

(deftest auth-status
  (let [status (gh/auth-status {:timeout-ms 30000})]
    ;; Do not print the value on failure. It names the user's accounts.
    (is (true? (m/validate schema/AuthStatus status)))
    (is (true? (boolean (some #(= :success (:state %)) (:accounts status)))))))

(deftest api
  (let [response (gh/api {:path "repos/cli/cli/license" :timeout-ms 30000})]
    (is (m/validate schema/Response response))
    (is (= "LICENSE" (get-in response [:body "name"]))))
  (let [pages (gh/api-pages {:path "repos/cli/cli/labels" :query {:per_page 50}
                             :timeout-ms 60000})]
    (is (< 1 (count pages)))
    (is (every? vector? pages))))

(deftest graphql
  (is (= {"repository" {"name" "cli"}}
         (gh/graphql {:query "query($n: String!) {repository(owner: \"cli\", name: $n) {name}}"
                      :variables {:n "cli"} :timeout-ms 30000})))
  (let [pages (gh/graphql-pages
               {:query "query($endCursor: String) {
                         repository(owner: \"cli\", name: \"cli\") {
                           labels(first: 50, after: $endCursor) {
                             nodes {name} pageInfo {hasNextPage endCursor}}}}"
                :timeout-ms 60000})]
    (is (< 1 (count pages)))
    (is (m/validate schema/GraphqlPages pages))))

(deftest issues
  (let [opts {:repo "cli/cli" :timeout-ms 60000}
        issues (gh/issue-list (assoc opts :state :all :labels ["help wanted" "bug"] :limit 2))
        number (:number (first issues))]
    (is (= 2 (count issues)))
    (is (m/validate schema/Issues issues))
    (is (m/validate schema/Issue
                    (gh/issue-view (assoc opts :number number
                                          :fields (vec (rest schema/IssueField))))))
    (testing "comments on more than one page"
      (let [comments (gh/issue-comments (assoc opts :number 326))]
        (is (< 100 (count comments)))
        (is (m/validate schema/Comments comments))))))

(deftest pull-requests
  (let [opts {:repo "cli/cli" :timeout-ms 60000}
        number (:number (first (gh/pr-list (assoc opts :state :merged :limit 1))))
        pr-opts (assoc opts :number number)
        pr (gh/pr-view (assoc pr-opts :fields (vec (rest schema/PrField))))
        files (gh/pr-files pr-opts)]
    (is (m/validate schema/Pr pr))
    (is (= :merged (:state pr)))
    (is (m/validate schema/PrFiles files))
    (is (= (:changed-files pr) (count files)))
    (is (= (:additions pr) (reduce + (map :additions files))))
    (is (= (:reviews pr) (gh/pr-reviews pr-opts)))
    (is (m/validate schema/Checks (gh/pr-checks pr-opts)))
    (is (= [] (gh/pr-checks (assoc opts :number 1))))
    (is (re-find #"^diff --git " (gh/pr-diff (assoc opts :number 1))))))

(deftest repositories-runs-and-releases
  (let [opts {:repo "cli/cli" :timeout-ms 60000}
        repo (gh/repo-view (assoc opts :fields (vec (rest schema/RepoField))))
        run (first (gh/run-list (assoc opts :status :success :limit 1)))
        release (gh/release-view opts)]
    (is (m/validate schema/Repository repo))
    (is (= "trunk" (:default-branch repo)))
    (is (= 2 (count (valid schema/Repositories
                           (gh/repo-list {:owner "cli" :limit 2 :timeout-ms 60000})))))
    (is (= :success (:conclusion (valid schema/Run run))))
    (is (seq (:jobs (valid schema/Run
                           (gh/run-view (assoc opts :run-id (:database-id run)))))))
    (is (seq (:assets (valid schema/Release release))))
    (is (some #(= (:tag-name release) (:tag-name %))
              (valid schema/Releases (gh/release-list (assoc opts :limit 5)))))))

(deftest labels-milestones-and-search
  (is (< 30 (count (valid schema/Labels
                          (gh/label-list {:repo "cli/cli" :timeout-ms 60000})))))
  (is (seq (valid schema/Milestones
                  (gh/milestone-list {:repo "microsoft/vscode" :timeout-ms 60000}))))
  (let [found (valid schema/FoundIssues
                     (gh/search-issues {:query "repo:cli/cli is:issue label:\"help wanted\""
                                        :limit 3 :timeout-ms 60000}))]
    (is (= 3 (count (:items found))))
    (is (every? (fn [item] (some #(= "help wanted" (:name %)) (:labels item)))
                (:items found))))
  (is (= ["babashka/babashka"]
         (map :name-with-owner
              (:items (valid schema/FoundRepos
                             (gh/search-repos {:query "repo:babashka/babashka"
                                               :timeout-ms 60000})))))))

(deftest mutation-flags
  ;; The token is invalid and the proxy refuses connections, so nothing reaches
  ;; GitHub. A flag that gh does not know would be another kind of error.
  (let [opts {:repo "a/b" :timeout-ms 30000
              :env {"GH_TOKEN" "invalid-token" "NO_PROXY" ""
                    "HTTPS_PROXY" "http://127.0.0.1:1" "HTTP_PROXY" "http://127.0.0.1:1"}}]
    (are [f more] (= :unavailable (:kind (failure #(f (merge opts more)))))
      gh/issue-create! {:title "x" :labels ["x"] :assignees ["x"] :milestone "x"}
      gh/issue-edit! {:number 1 :title "x" :body "x" :milestone nil
                      :add-labels ["x"] :remove-labels ["y"]
                      :add-assignees ["x"] :remove-assignees ["y"]}
      gh/issue-edit! {:number 1 :milestone "x"}
      gh/issue-close! {:number 1 :reason :not-planned}
      gh/issue-close! {:number 1 :reason :duplicate}
      gh/issue-reopen! {:number 1}
      gh/issue-comment! {:number 1 :body "x"}
      gh/comment-edit! {:comment-id 1 :body "x"}
      ;; The directory is not a git repository.
      gh/pr-create! {:cwd "/" :head "me:x" :base "main" :title "x" :draft? true
                     :maintainer-edit? false :labels ["x"] :assignees ["x"]
                     :reviewers ["org/team"] :milestone "x"}
      gh/pr-edit! {:number 1 :title "x" :body "" :base "x" :milestone nil
                   :add-reviewers ["x"] :remove-reviewers ["y"]}
      gh/pr-ready! {:number 1 :undo? true}
      gh/pr-close! {:number 1}
      gh/pr-reopen! {:number 1}
      gh/pr-review! {:number 1 :event :approve}
      gh/pr-merge! {:number 1 :method :squash}
      gh/label-edit! {:name "a/b c" :color "ffffff"}
      gh/milestone-edit! {:number 1 :state :closed}
      gh/release-create! {:tag "v1" :name "x" :generate-notes? true :draft? true
                          :prerelease? true :latest? false}
      gh/release-create! {:tag "v1" :target "main"}
      gh/release-edit! {:tag "v1" :name "" :body "" :draft? false :prerelease? false
                        :latest? true}
      gh/workflow-run! {:workflow "ci.yml" :ref "main" :inputs {"a" "b"}})))

(deftest missing-repository
  (let [data (try (gh/api {:path "repos/cli/no-such-repository-clj-gh"
                           :timeout-ms 30000})
                  nil
                  (catch Exception e (gh/error-data e)))]
    (is (= {:kind :not-found :http-status 404}
           (select-keys data [:kind :http-status])))))
