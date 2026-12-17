(ns clj-gh.schema
  "Contracts for the public API, written as Malli schemas in plain data.

  This namespace does not depend on Malli. Every var holds EDN, so a consumer
  can read the schemas, serialize them, or pass them to Malli. The library
  checks option maps against the same data with a small built-in checker.")

;; Common options

(def Arg
  "Text for a process argument. It cannot contain a NUL character."
  [:re "^[^\\x00]*$"])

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
  [:re "^[A-Za-z0-9][A-Za-z0-9.:-]*\\z"])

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
  [:re "^(?!-|[A-Za-z][A-Za-z0-9+.-]*://)[^\\s?#\\x00]+\\z"])

(def Query
  [:map-of [:or :string :keyword] [:or :string :keyword :int :boolean]])

(def Headers
  [:map-of
   [:re "^[A-Za-z0-9-]+\\z"]
   [:re "^[^\\x00\\r\\n]*\\z"]])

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
  [:or :keyword [:re "^[_A-Za-z][_0-9A-Za-z]*\\z"]])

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
  [:re "^([A-Za-z0-9][A-Za-z0-9.:-]*/)?[A-Za-z0-9_][A-Za-z0-9_.-]*/[A-Za-z0-9_.-]+\\z"])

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
  [:map
   [:id :string]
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

;; Pull requests

(def PrField
  [:enum :additions :assignees :author :base-ref-name :base-ref-oid :body
   :changed-files :closed-at :comments :created-at :cross-repository? :deletions
   :draft? :head-ref-name :head-ref-oid :head-repository :id :labels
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
   [:comments {:optional true} [:vector Comment]]
   [:created-at {:optional true} Time]
   [:cross-repository? {:optional true} :boolean]
   [:deletions {:optional true} :int]
   [:draft? {:optional true} :boolean]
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

(def PrChecksOptions
  (options
   [:repo {:optional true} Repo]
   [:number ItemNumber]
   [:required? {:optional true} :boolean]))

(def Check
  [:map
   [:name :string]
   [:workflow [:maybe :string]]
   [:event [:maybe :string]]
   [:bucket [:enum :pass :fail :pending :skipping :cancel]]
   [:state :keyword]
   [:description [:maybe :string]]
   [:url [:maybe :string]]
   [:started-at [:maybe Time]]
   [:completed-at [:maybe Time]]])

(def Checks [:vector Check])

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
   [:http-status {:optional true} :int]
   [:response {:optional true} Response]
   [:cwd {:optional true} :string]
   [:args {:optional true} [:vector :string]]
   [:exit {:optional true} :int]
   [:out {:optional true} :string]
   [:err {:optional true} :string]
   [:timeout-ms {:optional true} :int]])
