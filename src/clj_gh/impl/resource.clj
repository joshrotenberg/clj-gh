(ns clj-gh.impl.resource
  "Normalizes the JSON of gh's `--json` flag. A table per resource maps each
  public field to gh's name for it and a function for its value.

  Conversions do not check types. They return a value of an unexpected type as it
  is, and the contract check in `clj-gh.core` reports it."
  (:require [clj-gh.impl.parse :as parse :refer [enum text]]
            [clojure.string :as str]))

(defn- flag
  "A boolean that can be null or missing."
  [v]
  (if (nil? v) false v))

(defn- object
  "A function that applies `f` to a JSON object."
  [f]
  #(if (map? %) (f %) %))

(defn- part
  "A function for the text at `k` in a JSON object that can be null."
  [k]
  (object #(text (get % k))))

(defn- each
  "A function that applies `f` to the items of an array. gh prints null for some
  empty arrays."
  [f]
  #(cond (nil? %) [] (vector? %) (mapv f %) :else %))

(def ^:private user
  (object
   (fn [{:strs [login name is_bot] :as m}]
     (when (text login)
       (cond-> {:login login}
         (contains? m "name") (assoc :name (text name))
         (contains? m "is_bot") (assoc :bot? is_bot))))))

(defn- label [{:strs [name description color]}]
  {:name name :description (text description) :color color})

(defn- milestone [m]
  (when m
    (let [{:strs [number title description dueOn]} m]
      {:number number :title title :description (text description) :due-on dueOn})))

(defn- comment* [{:strs [id url author authorAssociation body createdAt]}]
  {:id id
   :database-id (:database-id (parse/comment-url url))
   :url url
   :author (user author)
   :author-association (enum authorAssociation)
   :body body
   :created-at createdAt})

(def issue-fields
  {:assignees ["assignees" (each user)]
   :author ["author" user]
   :body ["body" identity]
   :closed-at ["closedAt" identity]
   :comments ["comments" (each comment*)]
   :created-at ["createdAt" identity]
   :id ["id" identity]
   :labels ["labels" (each label)]
   :milestone ["milestone" milestone]
   :number ["number" identity]
   :pinned? ["isPinned" identity]
   :state ["state" enum]
   :state-reason ["stateReason" enum]
   :title ["title" identity]
   :updated-at ["updatedAt" identity]
   :url ["url" identity]})

(defn- time*
  "gh prints year 1 for a time that is not set."
  [s]
  (when-not (and (string? s) (or (str/blank? s) (str/starts-with? s "0001-01-01"))) s))

(defn- review-request [{:strs [__typename login name slug]}]
  (if (= "Team" __typename)
    {:type :team :name name :slug slug}
    {:type :user :login login}))

(defn- review [{:strs [id author authorAssociation state body submittedAt commit]}]
  {:id id
   :author (user author)
   :author-association (enum authorAssociation)
   :state (enum state)
   :body body
   :submitted-at (time* submittedAt)
   :commit-oid ((part "oid") commit)})

(def ^:private closing-issue
  (object (fn [{:strs [number url repository]}]
            (let [{:strs [name owner]} (when (map? repository) repository)
                  login (when (map? owner) (get owner "login"))]
              {:number number
               :url url
               :repo (when (and name login) (str login "/" name))}))))

(def ^:private changed-file
  (object (fn [{:strs [path changeType additions deletions]}]
            {:path path :status (enum changeType) :additions additions :deletions deletions})))

(def pr-fields
  {:additions ["additions" identity]
   :assignees ["assignees" (each user)]
   :author ["author" user]
   :base-ref-name ["baseRefName" identity]
   :base-ref-oid ["baseRefOid" identity]
   :body ["body" identity]
   :changed-files ["changedFiles" identity]
   :closed-at ["closedAt" time*]
   :closing-issues ["closingIssuesReferences" (each closing-issue)]
   :comments ["comments" (each comment*)]
   :created-at ["createdAt" identity]
   :cross-repository? ["isCrossRepository" identity]
   :deletions ["deletions" identity]
   :draft? ["isDraft" identity]
   :files ["files" (each changed-file)]
   :head-ref-name ["headRefName" identity]
   :head-ref-oid ["headRefOid" identity]
   ;; Null when the fork is deleted.
   :head-repository ["headRepository" (part "nameWithOwner")]
   :id ["id" identity]
   :labels ["labels" (each label)]
   :maintainer-can-modify? ["maintainerCanModify" identity]
   :merge-commit ["mergeCommit" (part "oid")]
   :merge-state-status ["mergeStateStatus" enum]
   :mergeable ["mergeable" enum]
   :merged-at ["mergedAt" time*]
   :merged-by ["mergedBy" user]
   :milestone ["milestone" milestone]
   :number ["number" identity]
   :review-decision ["reviewDecision" enum]
   :review-requests ["reviewRequests" (each review-request)]
   :reviews ["reviews" (each review)]
   :state ["state" enum]
   :title ["title" identity]
   :updated-at ["updatedAt" identity]
   :url ["url" identity]})

(def check-fields
  {:bucket ["bucket" enum]
   :completed-at ["completedAt" time*]
   :description ["description" text]
   :event ["event" enum]
   :name ["name" identity]
   :started-at ["startedAt" time*]
   :state ["state" enum]
   :url ["link" text]
   :workflow ["workflow" text]})

(def ^:private license
  (object (fn [{:strs [key name]}]
            (when-not (and (string? key) (str/blank? key))
              {:key key :name name}))))

(def ^:private parent
  (object (fn [{:strs [owner name] :as m}]
            (let [login (get owner "login")]
              (cond
                (and (string? name) (str/blank? name)) nil
                (and (string? name) (string? login)) (str login "/" name)
                :else m)))))

(def repo-fields
  {:archived? ["isArchived" identity]
   :created-at ["createdAt" identity]
   ;; The name is empty before the first commit.
   :default-branch ["defaultBranchRef" (part "name")]
   :description ["description" text]
   :disk-usage ["diskUsage" identity]
   :empty? ["isEmpty" identity]
   :fork-count ["forkCount" identity]
   :fork? ["isFork" identity]
   :homepage-url ["homepageUrl" text]
   :id ["id" identity]
   :license ["licenseInfo" license]
   :name ["name" identity]
   :name-with-owner ["nameWithOwner" identity]
   :owner ["owner" user]
   :parent ["parent" parent]
   :primary-language ["primaryLanguage" (part "name")]
   :private? ["isPrivate" identity]
   :pushed-at ["pushedAt" time*]
   :ssh-url ["sshUrl" identity]
   :stargazer-count ["stargazerCount" identity]
   :template? ["isTemplate" identity]
   ;; Null when there are none.
   :topics ["repositoryTopics" (each (part "name"))]
   :updated-at ["updatedAt" identity]
   :url ["url" identity]
   :viewer-permission ["viewerPermission" enum]
   :visibility ["visibility" enum]})

(defn- step [{:strs [number name status conclusion startedAt completedAt]}]
  {:number number
   :name name
   :status (enum status)
   :conclusion (enum conclusion)
   :started-at (time* startedAt)
   :completed-at (time* completedAt)})

(defn- job [{:strs [databaseId url steps] :as m}]
  (-> (step m)
      (dissoc :number)
      (assoc :database-id databaseId :url url :steps ((each step) steps))))

(def run-fields
  {:attempt ["attempt" identity]
   :conclusion ["conclusion" enum]
   :created-at ["createdAt" identity]
   :database-id ["databaseId" identity]
   :display-title ["displayTitle" identity]
   :event ["event" enum]
   :head-branch ["headBranch" text]
   :head-sha ["headSha" identity]
   :jobs ["jobs" (each job)]
   :name ["name" text]
   :number ["number" identity]
   :started-at ["startedAt" time*]
   :status ["status" enum]
   :updated-at ["updatedAt" identity]
   :url ["url" identity]
   :workflow-database-id ["workflowDatabaseId" identity]
   :workflow-name ["workflowName" text]})

(defn- asset [{:strs [name label contentType size state downloadCount url
                      createdAt updatedAt]}]
  {:name name
   :label (text label)
   :content-type contentType
   :size size
   :state (enum state)
   :download-count downloadCount
   :url url
   :created-at createdAt
   :updated-at updatedAt})

(def release-list-fields
  {:created-at ["createdAt" identity]
   :draft? ["isDraft" identity]
   :latest? ["isLatest" identity]
   :name ["name" text]
   :prerelease? ["isPrerelease" identity]
   :published-at ["publishedAt" time*]
   :tag-name ["tagName" identity]})

(def release-view-fields
  (-> release-list-fields
      (dissoc :latest?)
      (assoc :assets ["assets" (each asset)]
             :author ["author" user]
             :body ["body" text]
             :target-commitish ["targetCommitish" identity]
             :url ["url" identity])))

(defn pr-file
  "Convert a file from the REST API. The status names match those of clj-git."
  [{:strs [filename status previous_filename additions deletions]}]
  (cond-> {:path filename
           :status (if (= "removed" status) :deleted (enum status))
           :additions additions
           :deletions deletions}
    previous_filename (assoc :orig-path previous_filename)))

;; The REST API has other names and values than `--json`.

(defn rest-label [m] (label m))

(def ^:private rest-user
  (object (fn [{:strs [login type]}]
            (when (text login)
              {:login login :bot? (= "Bot" type)}))))

(defn rest-milestone
  [{:strs [number title description state open_issues closed_issues due_on
           created_at updated_at closed_at html_url]}]
  {:number number
   :title title
   :description (text description)
   :state (enum state)
   :open-issues open_issues
   :closed-issues closed_issues
   :due-on due_on
   :created-at created_at
   :updated-at updated_at
   :closed-at closed_at
   :url html_url})

(defn found-issue
  "Convert an item of an issue search, which also finds pull requests."
  [{:strs [repository_url number title pull_request draft state state_reason user
           assignees labels milestone comments created_at updated_at closed_at
           html_url]}]
  (cond-> {:repo (second (re-find #"/repos/([^/]+/[^/]+)\z" (str repository_url)))
           :number number
           :title title
           :pull-request? (some? pull_request)
           :state (if (get pull_request "merged_at") :merged (enum state))
           :state-reason (enum state_reason)
           :author (rest-user user)
           :assignees ((each rest-user) assignees)
           :labels ((each label) labels)
           :milestone (some-> milestone rest-milestone
                              (select-keys [:number :title :description :due-on]))
           :comment-count comments
           :created-at created_at
           :updated-at updated_at
           :closed-at closed_at
           :url html_url}
    pull_request (assoc :draft? (flag draft))))

(defn found-repo [{:strs [full_name name owner description visibility archived fork
                          is_template language topics default_branch homepage
                          stargazers_count forks_count created_at updated_at pushed_at
                          html_url] :as m}]
  {:name-with-owner full_name
   :name name
   :owner (rest-user owner)
   :description (text description)
   :visibility (enum visibility)
   :archived? archived
   :fork? fork
   :template? (flag is_template)
   :primary-language (text language)
   :topics (if (nil? topics) [] topics)
   :license (license (get m "license"))
   :default-branch (text default_branch)
   :homepage-url (text homepage)
   :stargazer-count stargazers_count
   :fork-count forks_count
   :created-at created_at
   :updated-at updated_at
   :pushed-at pushed_at
   :url html_url})

(defn convert-all
  "Apply `convert` to a vector of JSON objects. Nil for anything else."
  [convert items]
  (when (and (vector? items) (every? map? items))
    (mapv convert items)))

(defn json-flag
  "The `--json` flag that requests `fields`."
  [table fields]
  (str "--json=" (str/join "," (map #(first (table %)) (distinct fields)))))

(defn- normalize
  "Convert one JSON object to a map with exactly `fields`, or nil when gh left one
  out."
  [table fields object]
  (when (and (map? object)
             (every? #(contains? object (first (table %))) fields))
    (into {}
          (map (fn [field]
                 (let [[json-name convert] (table field)]
                   [field (convert (get object json-name))])))
          fields)))

(defn parse-one [table fields out]
  (normalize table fields (:value (parse/json out))))

(defn parse-many [table fields out]
  (let [objects (:value (parse/json out))]
    (when (vector? objects)
      (let [items (mapv #(normalize table fields %) objects)]
        (when (every? some? items) items)))))

(defn one
  "Convert a single resource from the REST API, or nil when it has no `id-key`."
  [convert id-key body]
  (when (and (map? body) (get body id-key))
    (convert body)))

(defn review-ref [{:strs [id node_id state html_url commit_id]}]
  (when (and id node_id state html_url)
    {:id node_id
     :database-id id
     :state (enum state)
     :url html_url
     :commit-oid commit_id}))

(defn merged [{:strs [merged sha]}]
  (when (and (true? merged) sha)
    {:oid sha}))
