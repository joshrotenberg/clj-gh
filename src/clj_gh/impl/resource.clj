(ns clj-gh.impl.resource
  "Normalizes the JSON of gh's `--json` flag. A table per resource maps each
  public field to gh's name for it and a function for its value."
  (:require [clj-gh.impl.parse :as parse]
            [clojure.string :as str]))

(defn- text
  "A string, or nil for gh's empty string in place of a missing value."
  [s]
  (when-not (str/blank? s) s))

(defn- enum
  "\"NOT_PLANNED\" to :not-planned."
  [s]
  (some-> (text s) str/lower-case (str/replace "_" "-") keyword))

(defn- user [{:strs [login name is_bot] :as m}]
  (when (text login)
    (cond-> {:login login}
      (contains? m "name") (assoc :name (text name))
      (contains? m "is_bot") (assoc :bot? (boolean is_bot)))))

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

(defn- each [f] #(mapv f %))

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
   :pinned? ["isPinned" boolean]
   :state ["state" enum]
   :state-reason ["stateReason" enum]
   :title ["title" identity]
   :updated-at ["updatedAt" identity]
   :url ["url" identity]})

(defn- time*
  "gh prints year 1 for a time that is not set."
  [s]
  (when-not (or (str/blank? s) (str/starts-with? s "0001-01-01")) s))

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
   :commit-oid (text (get commit "oid"))})

(def pr-fields
  {:additions ["additions" identity]
   :assignees ["assignees" (each user)]
   :author ["author" user]
   :base-ref-name ["baseRefName" identity]
   :base-ref-oid ["baseRefOid" identity]
   :body ["body" identity]
   :changed-files ["changedFiles" identity]
   :closed-at ["closedAt" time*]
   :comments ["comments" (each comment*)]
   :created-at ["createdAt" identity]
   :cross-repository? ["isCrossRepository" boolean]
   :deletions ["deletions" identity]
   :draft? ["isDraft" boolean]
   :head-ref-name ["headRefName" identity]
   :head-ref-oid ["headRefOid" identity]
   ;; Null when the fork is deleted.
   :head-repository ["headRepository" #(text (get % "nameWithOwner"))]
   :id ["id" identity]
   :labels ["labels" (each label)]
   :maintainer-can-modify? ["maintainerCanModify" boolean]
   :merge-commit ["mergeCommit" #(text (get % "oid"))]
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

(def repo-fields
  {:archived? ["isArchived" boolean]
   :created-at ["createdAt" identity]
   ;; The name is empty before the first commit.
   :default-branch ["defaultBranchRef" #(text (get % "name"))]
   :description ["description" text]
   :disk-usage ["diskUsage" identity]
   :empty? ["isEmpty" boolean]
   :fork-count ["forkCount" identity]
   :fork? ["isFork" boolean]
   :homepage-url ["homepageUrl" text]
   :id ["id" identity]
   :license ["licenseInfo" (fn [{:strs [key name]}] (when key {:key key :name name}))]
   :name ["name" identity]
   :name-with-owner ["nameWithOwner" identity]
   :owner ["owner" user]
   :parent ["parent" (fn [{:strs [owner name]}]
                       (when name (str (get owner "login") "/" name)))]
   :primary-language ["primaryLanguage" #(text (get % "name"))]
   :private? ["isPrivate" boolean]
   :pushed-at ["pushedAt" time*]
   :ssh-url ["sshUrl" identity]
   :stargazer-count ["stargazerCount" identity]
   :template? ["isTemplate" boolean]
   ;; Null when there are none.
   :topics ["repositoryTopics" (each #(get % "name"))]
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
      (assoc :database-id databaseId :url url :steps (mapv step steps))))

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
   :draft? ["isDraft" boolean]
   :latest? ["isLatest" boolean]
   :name ["name" text]
   :prerelease? ["isPrerelease" boolean]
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

(defn- rest-user [{:strs [login type]}]
  (when (text login)
    {:login login :bot? (= "Bot" type)}))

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
           :assignees (mapv rest-user assignees)
           :labels (mapv label labels)
           :milestone (some-> milestone rest-milestone
                              (select-keys [:number :title :description :due-on]))
           :comment-count comments
           :created-at created_at
           :updated-at updated_at
           :closed-at closed_at
           :url html_url}
    pull_request (assoc :draft? (boolean draft))))

(defn found-repo [{:strs [full_name name owner description visibility archived fork
                          is_template language topics license default_branch homepage
                          stargazers_count forks_count created_at updated_at pushed_at
                          html_url]}]
  {:name-with-owner full_name
   :name name
   :owner (rest-user owner)
   :description (text description)
   :visibility (enum visibility)
   :archived? (boolean archived)
   :fork? (boolean fork)
   :template? (boolean is_template)
   :primary-language (text language)
   :topics (vec topics)
   :license (when license (let [{:strs [key name]} license] {:key key :name name}))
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
