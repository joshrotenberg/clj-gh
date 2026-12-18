(ns clj-gh.schema
  "Contracts for the public API, written as Malli schemas in plain data.

  This namespace does not depend on Malli. Every var holds EDN, so a consumer
  can read the schemas, serialize them, or pass them to Malli. The library
  checks option maps against the same data with a small built-in checker.")

;; Common options

(def Arg
  "Text for a process argument. It cannot contain a NUL character."
  [:re {:error/message "must be text without NUL characters"}
   "^[^\\x00]*$"])

(def Cwd
  "A directory. gh runs here."
  [:string {:min 1}])

(def Env
  "Variables added to the inherited environment."
  [:map-of Arg Arg])

(def Program
  "Name or path of the gh executable."
  [:string {:min 1}])

(def TimeoutMs
  "Milliseconds before the process is stopped."
  [:int {:min 1}])

(def common-entries
  "Map entries that every operation accepts."
  [[:cwd {:optional true} Cwd]
   [:env {:optional true} Env]
   [:program {:optional true} Program]
   [:timeout-ms {:optional true} TimeoutMs]])

(defn options
  "An options schema: the common entries and then `entries`. Closed, so a
  misspelled key is an error."
  [& entries]
  (-> [:map {:closed true}]
      (into common-entries)
      (into entries)))

(def Host
  "A GitHub host name, such as \"github.com\"."
  [:re {:error/message "must be a host name, such as github.com"}
   "^[A-Za-z0-9][A-Za-z0-9.:-]*\\z"])

;; exec

(def ExecOptions
  (options
   [:args [:vector Arg]]
   [:in {:optional true} :string]
   [:check? {:optional true} :boolean]))

(def ExecResult
  [:map
   [:args [:vector :string]]
   [:exit :int]
   [:out :string]
   [:err :string]])

;; REST API

(def ApiPath
  "A REST path such as \"repos/cli/cli/issues\". Query parameters have their
  own option. A full URL is not allowed."
  [:re {:error/message "must be a path such as repos/cli/cli/issues, without a host or query"}
   "^(?!-|[A-Za-z][A-Za-z0-9+.-]*://)[^\\s?#\\x00]+\\z"])

(def Query
  [:map-of [:or :string :keyword] [:or :string :keyword :int :boolean]])

(def Headers
  [:map-of
   [:re {:error/message "must be the name of a header"}
    "^[A-Za-z0-9-]+\\z"]
   [:re {:error/message "must be one line of text"}
    "^[^\\x00\\r\\n]*\\z"]])

(def api-entries
  [[:path ApiPath]
   [:query {:optional true} Query]
   [:headers {:optional true} Headers]
   [:host {:optional true} Host]])

(def ApiOptions (apply options api-entries))

(def ApiMutationOptions
  (apply options
         [:method [:enum :post :put :patch :delete]]
         [:body {:optional true} :any]
         api-entries))

(def Response
  "`:body` has string keys, as GitHub sent them."
  [:map
   [:status :int]
   [:headers [:map-of :string :string]]
   [:body :any]])

(def Pages
  [:vector :any])

;; GraphQL

(def VariableName
  [:or :keyword [:re {:error/message "must be the name of a GraphQL variable"}
                 "^[_A-Za-z][_0-9A-Za-z]*\\z"]])

(def graphql-entries
  [[:query [:string {:min 1}]]
   [:headers {:optional true} Headers]
   [:host {:optional true} Host]])

(def GraphqlOptions
  (apply options
         [:variables {:optional true} [:map-of VariableName :any]]
         [:operation-name {:optional true} [:string {:min 1}]]
         graphql-entries))

(def GraphqlPagesOptions
  "gh can only combine pagination with scalar variables."
  (apply options
         [:variables {:optional true}
          [:map-of VariableName [:maybe [:or Arg :keyword :int :boolean]]]]
         graphql-entries))

(def GraphqlData
  "The `data` of a GraphQL response, with string keys."
  [:map-of :string :any])

(def GraphqlPages
  [:vector GraphqlData])

;; Authentication

(def AuthStatusOptions
  (options
   [:host {:optional true} Host]))

(def Account
  [:map
   [:host :string]
   [:login [:maybe :string]]
   [:active? :boolean]
   [:state :keyword]
   [:error [:maybe :string]]
   [:scopes [:maybe [:vector :string]]]
   [:git-protocol [:maybe :keyword]]
   [:token-source [:maybe :string]]])

(def AuthStatus
  [:map
   [:accounts [:vector Account]]])

;; Values shared by several resources

(def Repo
  "\"owner/name\" or \"host/owner/name\"."
  [:re {:error/message "must be owner/name or host/owner/name"}
   "^([A-Za-z0-9][A-Za-z0-9.:-]*/)?[A-Za-z0-9_][A-Za-z0-9_.-]*/[A-Za-z0-9_.-]+\\z"])

(def ItemNumber
  "The number of an issue, pull request or milestone."
  [:int {:min 1}])

(def Limit [:int {:min 1}])

(def Time
  "An ISO 8601 time in UTC."
  :string)

(def User
  "`:name` and `:bot?` are present where gh reports them."
  [:map
   [:login :string]
   [:name {:optional true} [:maybe :string]]
   [:bot? {:optional true} :boolean]])

(def Label
  [:map
   [:name :string]
   [:description [:maybe :string]]
   [:color :string]])

(def Milestone
  [:map
   [:number ItemNumber]
   [:title :string]
   [:description [:maybe :string]]
   [:due-on [:maybe Time]]])

(def Comment
  "`:database-id` is the id for `comment-edit!`."
  [:map
   [:id :string]
   [:database-id [:maybe :int]]
   [:url :string]
   [:author [:maybe User]]
   [:author-association [:maybe :keyword]]
   [:body :string]
   [:created-at Time]])

;; Issues

(def IssueField
  [:enum :assignees :author :body :closed-at :comments :created-at :id :labels
   :milestone :number :pinned? :state :state-reason :title :updated-at :url])

(def IssueListOptions
  (options
   [:repo {:optional true} Repo]
   [:state {:optional true} [:enum :open :closed :all]]
   [:labels {:optional true} [:vector {:min 1} [:and Arg [:string {:min 1}]]]]
   [:assignee {:optional true} Arg]
   [:author {:optional true} Arg]
   [:mention {:optional true} Arg]
   [:milestone {:optional true} [:or ItemNumber Arg]]
   [:search {:optional true} Arg]
   [:limit {:optional true} Limit]
   [:fields {:optional true} [:vector {:min 1} IssueField]]))

(def IssueViewOptions
  (options
   [:repo {:optional true} Repo]
   [:number ItemNumber]
   [:fields {:optional true} [:vector {:min 1} IssueField]]))

(def Issue
  "Holds the requested fields."
  [:map {:closed true}
   [:assignees {:optional true} [:vector User]]
   [:author {:optional true} [:maybe User]]
   [:body {:optional true} :string]
   [:closed-at {:optional true} [:maybe Time]]
   [:comments {:optional true} [:vector Comment]]
   [:created-at {:optional true} Time]
   [:id {:optional true} :string]
   [:labels {:optional true} [:vector Label]]
   [:milestone {:optional true} [:maybe Milestone]]
   [:number {:optional true} ItemNumber]
   [:pinned? {:optional true} :boolean]
   [:state {:optional true} [:enum :open :closed :merged]]
   [:state-reason {:optional true} [:maybe :keyword]]
   [:title {:optional true} :string]
   [:updated-at {:optional true} Time]
   [:url {:optional true} :string]])

(def Issues [:vector Issue])

(def IssueCommentsOptions
  (options
   [:repo {:optional true} Repo]
   [:number ItemNumber]))

(def Comments [:vector Comment])

;; Issue mutations. `:repo` is required: in a clone of a fork, gh can choose the
;; repository that it was forked from.

(def Text
  "Text with at least one character that is not white space."
  [:re {:error/message "must be text that is not blank"}
   "^[^\\x00]*[^\\x00\\s][^\\x00]*\\z"])

(def Names [:vector {:min 1} Text])

(def IssueCreateOptions
  (options
   [:repo Repo]
   [:title Text]
   [:body {:optional true} Arg]
   [:labels {:optional true} Names]
   [:assignees {:optional true} Names]
   [:milestone {:optional true} Text]))

(def IssueEditOptions
  "At least one change is required. `:milestone` nil removes the milestone."
  (options
   [:repo Repo]
   [:number ItemNumber]
   [:title {:optional true} Text]
   [:body {:optional true} Arg]
   [:add-labels {:optional true} Names]
   [:remove-labels {:optional true} Names]
   [:add-assignees {:optional true} Names]
   [:remove-assignees {:optional true} Names]
   [:milestone {:optional true} [:maybe Text]]))

(def IssueRef
  [:map
   [:number ItemNumber]
   [:url :string]])

(def IssueCloseOptions
  (options
   [:repo Repo]
   [:number ItemNumber]
   [:reason {:optional true} [:enum :completed :not-planned :duplicate]]))

(def IssueReopenOptions
  (options
   [:repo Repo]
   [:number ItemNumber]))

(def Changed [:map [:changed? :boolean]])

(def IssueCommentOptions
  (options
   [:repo Repo]
   [:number ItemNumber]
   [:body Text]))

(def CommentEditOptions
  (options
   [:repo Repo]
   [:comment-id [:int {:min 1}]]
   [:body Text]))

(def CommentRef
  [:map
   [:database-id :int]
   [:url :string]])

;; Pull requests

(def PrField
  [:enum :additions :assignees :author :base-ref-name :base-ref-oid :body
   :changed-files :closed-at :closing-issues :comments :created-at
   :cross-repository? :deletions :draft? :files :head-ref-name :head-ref-oid :head-repository :id :labels
   :maintainer-can-modify? :merge-commit :merge-state-status :mergeable
   :merged-at :merged-by :milestone :number :review-decision :review-requests
   :reviews :state :title :updated-at :url])

(def PrListOptions
  (options
   [:repo {:optional true} Repo]
   [:state {:optional true} [:enum :open :closed :merged :all]]
   [:labels {:optional true} [:vector {:min 1} [:and Arg [:string {:min 1}]]]]
   [:assignee {:optional true} Arg]
   [:author {:optional true} Arg]
   [:base {:optional true} Arg]
   [:head {:optional true} Arg]
   [:draft? {:optional true} :boolean]
   [:search {:optional true} Arg]
   [:limit {:optional true} Limit]
   [:fields {:optional true} [:vector {:min 1} PrField]]))

(def PrViewOptions
  (options
   [:repo {:optional true} Repo]
   [:number ItemNumber]
   [:fields {:optional true} [:vector {:min 1} PrField]]))

(def PrOptions
  (options
   [:repo {:optional true} Repo]
   [:number ItemNumber]))

(def ReviewRequest
  [:or
   [:map [:type [:= :user]] [:login :string]]
   [:map [:type [:= :team]] [:name :string] [:slug :string]]])

(def Review
  "`:submitted-at` is nil for a review that is not submitted."
  [:map
   [:id :string]
   [:author [:maybe User]]
   [:author-association [:maybe :keyword]]
   [:state :keyword]
   [:body :string]
   [:submitted-at [:maybe Time]]
   [:commit-oid [:maybe :string]]])

(def Reviews [:vector Review])

(def ClosingIssue
  "An issue that a pull request closes when it is merged. `:repo` is nil when
  gh does not name the repository."
  [:map
   [:number ItemNumber]
   [:url :string]
   [:repo [:maybe :string]]])

(def ChangedFile
  "A file of a pull request as `pr-view` reads it."
  [:map
   [:path :string]
   [:status [:enum :added :deleted :modified :renamed :copied :changed]]
   [:additions :int]
   [:deletions :int]])

(def Pr
  "Holds the requested fields."
  [:map {:closed true}
   [:additions {:optional true} :int]
   [:assignees {:optional true} [:vector User]]
   [:author {:optional true} [:maybe User]]
   [:base-ref-name {:optional true} :string]
   [:base-ref-oid {:optional true} :string]
   [:body {:optional true} :string]
   [:changed-files {:optional true} :int]
   [:closed-at {:optional true} [:maybe Time]]
   [:closing-issues {:optional true} [:vector ClosingIssue]]
   [:comments {:optional true} [:vector Comment]]
   [:created-at {:optional true} Time]
   [:cross-repository? {:optional true} :boolean]
   [:deletions {:optional true} :int]
   [:draft? {:optional true} :boolean]
   [:files {:optional true} [:vector ChangedFile]]
   [:head-ref-name {:optional true} :string]
   [:head-ref-oid {:optional true} :string]
   [:head-repository {:optional true} [:maybe :string]]
   [:id {:optional true} :string]
   [:labels {:optional true} [:vector Label]]
   [:maintainer-can-modify? {:optional true} :boolean]
   [:merge-commit {:optional true} [:maybe :string]]
   [:merge-state-status {:optional true} :keyword]
   [:mergeable {:optional true} [:enum :mergeable :conflicting :unknown]]
   [:merged-at {:optional true} [:maybe Time]]
   [:merged-by {:optional true} [:maybe User]]
   [:milestone {:optional true} [:maybe Milestone]]
   [:number {:optional true} ItemNumber]
   [:review-decision {:optional true} [:maybe :keyword]]
   [:review-requests {:optional true} [:vector ReviewRequest]]
   [:reviews {:optional true} Reviews]
   [:state {:optional true} [:enum :open :closed :merged]]
   [:title {:optional true} :string]
   [:updated-at {:optional true} Time]
   [:url {:optional true} :string]])

(def Prs [:vector Pr])

(def PrFile
  "`:orig-path` is present for renamed and copied files."
  [:map
   [:path :string]
   [:status [:enum :added :deleted :modified :renamed :copied :changed :unchanged]]
   [:orig-path {:optional true} :string]
   [:additions :int]
   [:deletions :int]])

(def PrFiles [:vector PrFile])

(def CommitOid
  "A full commit id."
  [:re {:error/message "must be a full commit id in lower case"}
   "^[0-9a-f]{40}(?:[0-9a-f]{24})?\\z"])

(def PrChecksOptions
  (options
   [:repo {:optional true} Repo]
   [:number ItemNumber]
   [:required? {:optional true} :boolean]
   [:head-oid {:optional true} CommitOid]))

(def Check
  [:map
   [:name :string]
   [:workflow [:maybe :string]]
   [:event [:maybe :keyword]]
   [:bucket [:enum :pass :fail :pending :skipping :cancel]]
   [:state :keyword]
   [:description [:maybe :string]]
   [:url [:maybe :string]]
   [:started-at [:maybe Time]]
   [:completed-at [:maybe Time]]])

(def Checks [:vector Check])

;; Repositories

(def RepoField
  [:enum :archived? :created-at :default-branch :description :disk-usage :empty?
   :fork-count :fork? :homepage-url :id :license :name :name-with-owner :owner
   :parent :primary-language :private? :pushed-at :ssh-url :stargazer-count
   :template? :topics :updated-at :url :viewer-permission :visibility])

(def RepoListOptions
  (options
   [:owner {:optional true} [:re {:error/message "must be the login of a user or organization"}
                             "^[A-Za-z0-9_][A-Za-z0-9_-]*\\z"]]
   [:visibility {:optional true} [:enum :public :private :internal]]
   [:archived? {:optional true} :boolean]
   [:fork? {:optional true} :boolean]
   [:language {:optional true} Arg]
   [:topics {:optional true} [:vector {:min 1} [:and Arg [:string {:min 1}]]]]
   [:limit {:optional true} Limit]
   [:fields {:optional true} [:vector {:min 1} RepoField]]))

(def RepoViewOptions
  (options
   [:repo {:optional true} Repo]
   [:fields {:optional true} [:vector {:min 1} RepoField]]))

(def Repository
  "Holds the requested fields. `:disk-usage` is in kilobytes."
  [:map {:closed true}
   [:archived? {:optional true} :boolean]
   [:created-at {:optional true} Time]
   [:default-branch {:optional true} [:maybe :string]]
   [:description {:optional true} [:maybe :string]]
   [:disk-usage {:optional true} [:maybe :int]]
   [:empty? {:optional true} :boolean]
   [:fork-count {:optional true} :int]
   [:fork? {:optional true} :boolean]
   [:homepage-url {:optional true} [:maybe :string]]
   [:id {:optional true} :string]
   [:license {:optional true} [:maybe [:map [:key :string] [:name :string]]]]
   [:name {:optional true} :string]
   [:name-with-owner {:optional true} :string]
   [:owner {:optional true} User]
   [:parent {:optional true} [:maybe :string]]
   [:primary-language {:optional true} [:maybe :string]]
   [:private? {:optional true} :boolean]
   [:pushed-at {:optional true} [:maybe Time]]
   [:ssh-url {:optional true} :string]
   [:stargazer-count {:optional true} :int]
   [:template? {:optional true} :boolean]
   [:topics {:optional true} [:vector :string]]
   [:updated-at {:optional true} Time]
   [:url {:optional true} :string]
   [:viewer-permission {:optional true} [:maybe :keyword]]
   [:visibility {:optional true} [:enum :public :private :internal]]])

(def Repositories [:vector Repository])

;; Workflow runs

(def RunField
  [:enum :attempt :conclusion :created-at :database-id :display-title :event
   :head-branch :head-sha :name :number :started-at :status :updated-at :url
   :workflow-database-id :workflow-name])

(def RunListOptions
  (options
   [:repo {:optional true} Repo]
   [:workflow {:optional true} [:or [:int {:min 1}] Arg]]
   [:branch {:optional true} Arg]
   [:commit {:optional true} Arg]
   [:event {:optional true} :keyword]
   [:status {:optional true}
    [:enum :queued :completed :in-progress :requested :waiting :pending
     :action-required :cancelled :failure :neutral :skipped :stale
     :startup-failure :success :timed-out]]
   [:user {:optional true} Arg]
   [:limit {:optional true} Limit]
   [:fields {:optional true} [:vector {:min 1} RunField]]))

(def RunViewOptions
  (options
   [:repo {:optional true} Repo]
   [:run-id [:int {:min 1}]]
   [:attempt {:optional true} [:int {:min 1}]]))

(def Step
  [:map
   [:number :int]
   [:name :string]
   [:status :keyword]
   [:conclusion [:maybe :keyword]]
   [:started-at [:maybe Time]]
   [:completed-at [:maybe Time]]])

(def Job
  [:map
   [:database-id :int]
   [:name :string]
   [:status :keyword]
   [:conclusion [:maybe :keyword]]
   [:started-at [:maybe Time]]
   [:completed-at [:maybe Time]]
   [:url :string]
   [:steps [:vector Step]]])

(def Run
  "Holds the requested fields. `:jobs` is present in the result of `run-view`."
  [:map {:closed true}
   [:attempt {:optional true} :int]
   [:conclusion {:optional true} [:maybe :keyword]]
   [:created-at {:optional true} Time]
   [:database-id {:optional true} :int]
   [:display-title {:optional true} :string]
   [:event {:optional true} :keyword]
   [:head-branch {:optional true} [:maybe :string]]
   [:head-sha {:optional true} :string]
   [:jobs {:optional true} [:vector Job]]
   [:name {:optional true} [:maybe :string]]
   [:number {:optional true} :int]
   [:started-at {:optional true} [:maybe Time]]
   [:status {:optional true} :keyword]
   [:updated-at {:optional true} Time]
   [:url {:optional true} :string]
   [:workflow-database-id {:optional true} :int]
   [:workflow-name {:optional true} [:maybe :string]]])

(def Runs [:vector Run])

;; Releases

(def ReleaseListOptions
  (options
   [:repo {:optional true} Repo]
   [:drafts? {:optional true} :boolean]
   [:prereleases? {:optional true} :boolean]
   [:limit {:optional true} Limit]))

(def Selector
  "A name that gh takes as an argument without a flag."
  [:re {:error/message "must be text that is not empty and does not start with a dash"}
   "^[^\\x00-][^\\x00]*\\z"])

(def ReleaseViewOptions
  (options
   [:repo {:optional true} Repo]
   [:tag {:optional true} Selector]))

(def ReleaseDownloadOptions
  "Without `:tag`, `:patterns` or `:archive` is required."
  (options
   [:repo {:optional true} Repo]
   [:tag {:optional true} Selector]
   [:dir [:and Arg [:string {:min 1}]]]
   [:patterns {:optional true} [:vector {:min 1} [:and Arg [:string {:min 1}]]]]
   [:archive {:optional true} [:enum :zip :tar.gz]]))

(def Downloaded
  "The files that a download added, by name, with their paths."
  [:vector [:map [:name :string] [:path :string]]])

(def ReleaseSummary
  [:map {:closed true}
   [:tag-name :string]
   [:name [:maybe :string]]
   [:draft? :boolean]
   [:prerelease? :boolean]
   [:latest? :boolean]
   [:created-at Time]
   [:published-at [:maybe Time]]])

(def Releases [:vector ReleaseSummary])

(def Asset
  "`:size` is in bytes."
  [:map
   [:name :string]
   [:label [:maybe :string]]
   [:content-type :string]
   [:size :int]
   [:state :keyword]
   [:download-count :int]
   [:url :string]
   [:created-at Time]
   [:updated-at Time]])

(def Release
  [:map {:closed true}
   [:tag-name :string]
   [:name [:maybe :string]]
   [:body [:maybe :string]]
   [:draft? :boolean]
   [:prerelease? :boolean]
   [:author [:maybe User]]
   [:target-commitish :string]
   [:created-at Time]
   [:published-at [:maybe Time]]
   [:url :string]
   [:assets [:vector Asset]]])

;; Labels and milestones

(def LabelListOptions
  (options [:repo {:optional true} Repo]))

(def Labels [:vector Label])

(def MilestoneListOptions
  (options
   [:repo {:optional true} Repo]
   [:state {:optional true} [:enum :open :closed :all]]))

(def MilestoneDetail
  [:map
   [:number ItemNumber]
   [:title :string]
   [:description [:maybe :string]]
   [:state [:enum :open :closed]]
   [:open-issues :int]
   [:closed-issues :int]
   [:due-on [:maybe Time]]
   [:created-at Time]
   [:updated-at Time]
   [:closed-at [:maybe Time]]
   [:url :string]])

(def Milestones [:vector MilestoneDetail])

;; Search

(def SearchLimit
  "GitHub returns at most 1000 results for a search."
  [:int {:min 1 :max 1000}])

(def SearchQuery
  "A GitHub search query."
  [:re {:error/message "must be text that is not blank"}
   "^[^\\x00]*[^\\x00\\s][^\\x00]*\\z"])

(def SearchIssuesOptions
  (options
   [:query SearchQuery]
   [:sort {:optional true} [:enum :comments :created :interactions :reactions :updated]]
   [:order {:optional true} [:enum :asc :desc]]
   [:limit {:optional true} SearchLimit]
   [:host {:optional true} Host]))

(def FoundIssue
  "`:draft?` is present for pull requests."
  [:map
   [:repo :string]
   [:number ItemNumber]
   [:title :string]
   [:pull-request? :boolean]
   [:draft? {:optional true} :boolean]
   [:state [:enum :open :closed :merged]]
   [:state-reason [:maybe :keyword]]
   [:author [:maybe User]]
   [:assignees [:vector User]]
   [:labels [:vector Label]]
   [:milestone [:maybe Milestone]]
   [:comment-count :int]
   [:created-at Time]
   [:updated-at Time]
   [:closed-at [:maybe Time]]
   [:url :string]])

(def FoundIssues
  [:map
   [:total-count :int]
   [:incomplete? :boolean]
   [:items [:vector FoundIssue]]])

(def SearchReposOptions
  (options
   [:query SearchQuery]
   [:sort {:optional true} [:enum :forks :help-wanted-issues :stars :updated]]
   [:order {:optional true} [:enum :asc :desc]]
   [:limit {:optional true} SearchLimit]
   [:host {:optional true} Host]))

(def FoundRepos
  "Each item has the fields of `Repository` that a search returns."
  [:map
   [:total-count :int]
   [:incomplete? :boolean]
   [:items Repositories]])

;; Errors

(def ErrorKind
  [:enum
   :invalid-options
   :invalid-cwd
   :program-not-found
   :timeout
   :parse-failed
   :unauthenticated
   :forbidden
   :rate-limited
   :not-found
   :no-repository
   :invalid-request
   :conflict
   :unavailable
   :unsupported-setting
   :incomplete
   :command-failed])

(def ErrorData
  "The `ex-data` of every exception the library throws. Process keys are
  present when gh ran."
  [:map
   [:type [:= :clj-gh/error]]
   [:kind ErrorKind]
   [:op :keyword]
   [:message :string]
   [:problems {:optional true} [:vector :map]]
   ;; An issue or pull request that exists, because a later step failed.
   [:created {:optional true} IssueRef]
   ;; Files that `release-download!` wrote before it failed.
   [:downloaded {:optional true} Downloaded]
   [:http-status {:optional true} :int]
   [:response {:optional true} Response]
   ;; The responses that `graphql-pages` read before the error.
   [:pages {:optional true} [:vector :any]]
   [:cwd {:optional true} :string]
   [:args {:optional true} [:vector :string]]
   [:exit {:optional true} :int]
   [:out {:optional true} :string]
   [:err {:optional true} :string]
   [:timeout-ms {:optional true} :int]])

;; Pull request mutations

(def Branch
  "A branch, or `owner:branch` for a branch in a fork."
  [:re {:error/message "must be a branch or owner:branch"}
   "^[^-\\x00\\s][^\\x00\\s]*\\z"])

(def PrCreateOptions
  (options
   [:repo Repo]
   [:head Branch]
   [:base Branch]
   [:title Text]
   [:body {:optional true} Arg]
   [:draft? {:optional true} :boolean]
   [:maintainer-edit? {:optional true} :boolean]
   [:labels {:optional true} Names]
   [:assignees {:optional true} Names]
   [:reviewers {:optional true} Names]
   [:milestone {:optional true} Text]))

(def PrEditOptions
  "At least one change is required. `:milestone` nil removes the milestone."
  (into IssueEditOptions
        [[:base {:optional true} Branch]
         [:add-reviewers {:optional true} Names]
         [:remove-reviewers {:optional true} Names]]))

(def PrRef IssueRef)

(def PrStateOptions
  (options
   [:repo Repo]
   [:number ItemNumber]))

(def PrReadyOptions
  (options
   [:repo Repo]
   [:number ItemNumber]
   [:undo? {:optional true} :boolean]))

(def ReviewComment
  "A comment on lines of a file in a review. `:line` is the last line of the
  comment and `:start-line` the first, when it spans several. `:side` is
  `:right` for the new version (default) and `:left` for the old one."
  [:map {:closed true}
   [:path [:string {:min 1}]]
   [:body Text]
   [:line [:int {:min 1}]]
   [:side {:optional true} [:enum :left :right]]
   [:start-line {:optional true} [:int {:min 1}]]
   [:start-side {:optional true} [:enum :left :right]]])

(def PrReviewOptions
  "`:body` is required, except for `:approve`."
  (options
   [:repo Repo]
   [:number ItemNumber]
   [:event [:enum :approve :request-changes :comment]]
   [:body {:optional true} Text]
   [:comments {:optional true} [:vector {:min 1} ReviewComment]]
   [:commit-oid {:optional true} CommitOid]))

(def ReviewRef
  [:map
   [:id :string]
   [:database-id :int]
   [:state :keyword]
   [:url :string]
   [:commit-oid [:maybe :string]]])

(def PrMergeOptions
  "`:title` and `:message` do not apply to `:rebase`."
  (options
   [:repo Repo]
   [:number ItemNumber]
   [:method [:enum :merge :squash :rebase]]
   [:head-oid {:optional true} CommitOid]
   [:title {:optional true} Text]
   [:message {:optional true} Arg]))

(def Merged [:map [:oid :string]])

(def PrAutoMergeOptions
  "`:method` is required, except with `:disable?`."
  (options
   [:repo Repo]
   [:number ItemNumber]
   [:method {:optional true} [:enum :merge :squash :rebase]]
   [:head-oid {:optional true} CommitOid]
   [:disable? {:optional true} :boolean]))

(def AutoMerge
  "The auto-merge state of a pull request. `:method` is nil when it is off."
  [:map
   [:enabled? :boolean]
   [:method [:maybe [:enum :merge :squash :rebase]]]])

;; Mutations of labels, milestones, releases and workflows

(def Color
  "Six hexadecimal digits without `#`."
  [:re {:error/message "must be six hexadecimal digits without #"}
   "^[0-9a-fA-F]{6}\\z"])

(def LabelCreateOptions
  (options
   [:repo Repo]
   [:name Text]
   [:color {:optional true} Color]
   [:description {:optional true} Arg]))

(def LabelEditOptions
  "At least one change is required. `:name` is part of the request path, where `.`
  and `..` can name another resource."
  (options
   [:repo Repo]
   [:name [:and Text [:re {:error/message "must not be . or .."}
                      "^(?!\\.{1,2}\\z)"]]]
   [:new-name {:optional true} Text]
   [:color {:optional true} Color]
   [:description {:optional true} Arg]))

(def TimeInput
  "An ISO 8601 time in UTC, such as \"2026-12-31T12:00:00Z\"."
  [:re {:error/message "must be a time in UTC, such as 2026-12-31T12:00:00Z"}
   "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z\\z"])

(def MilestoneCreateOptions
  (options
   [:repo Repo]
   [:title Text]
   [:description {:optional true} Arg]
   [:due-on {:optional true} TimeInput]))

(def MilestoneEditOptions
  "At least one change is required. `:due-on` nil removes the date."
  (options
   [:repo Repo]
   [:number ItemNumber]
   [:title {:optional true} Text]
   [:description {:optional true} Arg]
   [:due-on {:optional true} [:maybe TimeInput]]
   [:state {:optional true} [:enum :open :closed]]))

(def ReleaseCreateOptions
  (options
   [:repo Repo]
   [:tag Selector]
   [:target {:optional true} Branch]
   [:name {:optional true} Text]
   [:body {:optional true} Arg]
   [:generate-notes? {:optional true} :boolean]
   [:draft? {:optional true} :boolean]
   [:prerelease? {:optional true} :boolean]
   [:latest? {:optional true} :boolean]))

(def ReleaseEditOptions
  "At least one change is required."
  (options
   [:repo Repo]
   [:tag Selector]
   [:name {:optional true} Arg]
   [:body {:optional true} Arg]
   [:draft? {:optional true} :boolean]
   [:prerelease? {:optional true} :boolean]
   [:latest? {:optional true} :boolean]))

(def ReleaseRef
  [:map
   [:tag-name :string]
   [:url :string]])

(def WorkflowRunOptions
  (options
   [:repo Repo]
   [:workflow Selector]
   [:ref Branch]
   [:inputs {:optional true} [:map-of :string :string]]))

(def RunRef
  [:map
   [:run-id :int]
   [:url :string]])

(def RunLogOptions
  (options
   [:repo {:optional true} Repo]
   [:run-id [:int {:min 1}]]
   [:job-id {:optional true} [:int {:min 1}]]
   [:failed? {:optional true} :boolean]
   [:attempt {:optional true} [:int {:min 1}]]))

(def RunChangeOptions
  (options
   [:repo Repo]
   [:run-id [:int {:min 1}]]))

(def RunRerunOptions
  (options
   [:repo Repo]
   [:run-id {:optional true} [:int {:min 1}]]
   [:job-id {:optional true} [:int {:min 1}]]
   [:failed? {:optional true} :boolean]
   [:debug? {:optional true} :boolean]))

(def Accepted
  "GitHub accepted the request. The work happens later."
  [:map [:accepted? [:= true]]])
