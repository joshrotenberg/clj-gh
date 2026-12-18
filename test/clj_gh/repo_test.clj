(ns clj-gh.repo-test
  "Repositories, workflow runs and releases. Response shapes are from gh 2.107.0,
  with other values."
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.impl.resource :as resource]
            [clj-gh.schema :as schema]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(defn- map-keys [schema]
  (set (keep #(when (vector? %) (first %)) schema)))

(deftest field-names-match-the-contracts
  (is (= (set (rest schema/RepoField)) (set (keys resource/repo-fields))
         (map-keys schema/Repository)))
  (is (= (conj (set (rest schema/RunField)) :jobs) (set (keys resource/run-fields))
         (map-keys schema/Run)))
  (is (= (set (keys resource/release-list-fields)) (map-keys schema/ReleaseSummary)))
  (is (= (set (keys resource/release-view-fields)) (map-keys schema/Release))))

(def ^:private repository
  {"createdAt" "2019-10-03T15:24:53Z" "defaultBranchRef" {"name" "main"}
   "description" "Text ☃" "diskUsage" 10 "forkCount" 1 "homepageUrl" ""
   "id" "R_1" "isArchived" false "isEmpty" false "isFork" true "isPrivate" false
   "isTemplate" false "licenseInfo" {"key" "mit" "name" "MIT License" "nickname" ""}
   "name" "b" "nameWithOwner" "a/b" "owner" {"id" "U_1" "login" "a"}
   "parent" {"id" "R_0" "name" "up" "owner" {"id" "U_0" "login" "orig"}}
   "primaryLanguage" {"name" "Clojure"} "pushedAt" "2026-12-16T23:43:53Z"
   "repositoryTopics" [{"name" "cli"} {"name" "git"}]
   "sshUrl" "git@github.com:a/b.git" "stargazerCount" 2
   "updatedAt" "2026-12-17T08:31:14Z" "url" "https://github.com/a/b"
   "viewerPermission" "ADMIN" "visibility" "PUBLIC"})

(deftest repo-view
  (with-gh [dir [{:out (json/generate-string repository)}
                 {:out (json/generate-string
                        (merge repository
                               {"defaultBranchRef" {"name" ""} "description" ""
                                "isEmpty" true "isFork" false "licenseInfo" nil
                                "parent" nil "primaryLanguage" nil
                                "repositoryTopics" nil "viewerPermission" ""}))}]]
    (let [opts {:program (fake/program dir)}
          every-field (vec (rest schema/RepoField))]
      (is (= {:archived? false :created-at "2019-10-03T15:24:53Z" :default-branch "main"
              :description "Text ☃" :disk-usage 10 :empty? false :fork-count 1
              :fork? true :homepage-url nil :id "R_1"
              :license {:key "mit" :name "MIT License"} :name "b"
              :name-with-owner "a/b" :owner {:login "a"} :parent "orig/up"
              :primary-language "Clojure" :private? false
              :pushed-at "2026-12-16T23:43:53Z" :ssh-url "git@github.com:a/b.git"
              :stargazer-count 2 :template? false :topics ["cli" "git"]
              :updated-at "2026-12-17T08:31:14Z" :url "https://github.com/a/b"
              :viewer-permission :admin :visibility :public}
             (valid schema/Repository
                    (gh/repo-view (assoc opts :repo "a/b" :fields every-field)))))
      (testing "a repository with little in it"
        (is (= {:default-branch nil :description nil :empty? true :license nil
                :parent nil :primary-language nil :topics [] :viewer-permission nil}
               (select-keys (valid schema/Repository (gh/repo-view opts))
                            [:default-branch :description :empty? :license :parent
                             :primary-language :topics :viewer-permission]))))
      (is (= [["repo" "view" "a/b"] ["repo" "view"]]
             (map (comp pop :args) (fake/calls dir)))))))

(deftest repo-list
  (with-gh [dir [{:out (json/generate-string [repository])}
                 {:out "[]"}
                 {:out "[]"}
                 {:err "the owner handle \"x\" was not recognized as either a GitHub user or an organization\n"
                  :exit 1}]]
    (let [opts {:program (fake/program dir)}]
      (is (= ["a/b"] (map :name-with-owner (valid schema/Repositories (gh/repo-list opts)))))
      (is (= [] (gh/repo-list (assoc opts :owner "a" :visibility :private :archived? true
                                     :fork? true :language "C++" :topics ["x" "y"]
                                     :limit 5 :fields [:name]))))
      (is (= [] (gh/repo-list (assoc opts :archived? false :fork? false :fields [:name]))))
      (is (= :not-found (:kind (failure #(gh/repo-list (assoc opts :owner "x"))))))
      (is (= [["repo" "list" "a" "--visibility=private" "--archived" "--fork"
               "--language=C++" "--limit=5" "--topic=\"x\"" "--topic=\"y\"" "--json=name"]
              ["repo" "list" "--no-archived" "--source" "--json=name"]]
             (->> (fake/calls dir) (map :args) (drop 1) (take 2)))))))

(def ^:private run
  {"attempt" 1 "conclusion" "startup_failure" "createdAt" "2026-12-17T08:42:19Z"
   "databaseId" 50012741672 "displayTitle" "A title" "event" "pull_request_target"
   "headBranch" "main" "headSha" "abc" "name" "CI" "number" 3
   "startedAt" "2026-12-17T08:42:19Z" "status" "completed"
   "updatedAt" "2026-12-17T08:42:29Z"
   "url" "https://github.com/a/b/actions/runs/50012741672"
   "workflowDatabaseId" 9 "workflowName" "CI"})

(deftest run-list
  (with-gh [dir [{:out (json/generate-string
                        [run (assoc run "status" "in_progress" "conclusion" "")])}
                 {:out "[]"}
                 {:out "[]"}
                 {:err "HTTP 404: workflow nope.yml not found on the default branch (https://api.github.com/repos/a/b/actions/workflows/nope.yml)\n"
                  :exit 1}]]
    (let [opts {:program (fake/program dir) :repo "a/b"}
          [complete running] (valid schema/Runs (gh/run-list opts))]
      (is (= {:database-id 50012741672 :event :pull-request-target :status :completed
              :conclusion :startup-failure}
             (select-keys complete [:database-id :event :status :conclusion])))
      (is (not (contains? complete :jobs)))
      (is (= {:status :in-progress :conclusion nil}
             (select-keys running [:status :conclusion])))
      (is (= [] (gh/run-list (assoc opts :workflow "ci.yml" :branch "b" :commit "abc"
                                    :event :workflow-dispatch :status :timed-out
                                    :user "octocat" :limit 1 :fields [:status]))))
      (is (= [] (gh/run-list (assoc opts :workflow 9 :fields [:status]))))
      (is (= :not-found (:kind (failure #(gh/run-list (assoc opts :workflow "nope.yml"))))))
      (is (= [["run" "list" "--repo=a/b" "--workflow=ci.yml" "--branch=b" "--commit=abc"
               "--event=workflow_dispatch" "--status=timed_out" "--user=octocat"
               "--limit=1" "--json=status"]
              ["run" "list" "--repo=a/b" "--workflow=9" "--json=status"]]
             (->> (fake/calls dir) (map :args) (drop 1) (take 2)))))))

(deftest run-view
  (let [step {"name" "Set up job" "number" 1 "status" "completed" "conclusion" "success"
              "startedAt" "2026-12-16T23:42:21Z" "completedAt" "2026-12-16T23:42:22Z"}
        job {"name" "build" "databaseId" 7 "status" "in_progress" "conclusion" ""
             "startedAt" "2026-12-16T23:42:20Z" "completedAt" "0001-01-01T00:00:00Z"
             "url" "https://github.com/a/b/actions/runs/1/job/7" "steps" [step]}]
    (with-gh [dir [{:out (json/generate-string
                          (assoc run "jobs" [job (assoc job "steps" nil)]))}
                   {:err "failed to get run: HTTP 404: Not Found (https://api.github.com/repos/a/b/actions/runs/1?exclude_pull_requests=true)\n"
                    :exit 1}]]
      (let [opts {:program (fake/program dir) :repo "a/b" :run-id 50012741672}
            result (valid schema/Run (gh/run-view (assoc opts :attempt 2)))]
        (is (= [{:name "build" :database-id 7 :status :in-progress :conclusion nil
                 :started-at "2026-12-16T23:42:20Z" :completed-at nil
                 :url "https://github.com/a/b/actions/runs/1/job/7"
                 :steps [{:name "Set up job" :number 1 :status :completed
                          :conclusion :success :started-at "2026-12-16T23:42:21Z"
                          :completed-at "2026-12-16T23:42:22Z"}]}
                []]
               (update (:jobs result) 1 :steps)))
        (is (= ["run" "view" "50012741672" "--repo=a/b" "--attempt=2"]
               (pop (:args (first (fake/calls dir))))))
        (is (= {:kind :not-found :http-status 404}
               (select-keys (failure #(gh/run-view opts)) [:kind :http-status])))))))

(deftest run-log
  (let [log "build\tRun tests\t2026-12-16T23:42:21.1Z FAIL in (x)\n"]
    (with-gh [dir [{:out log} {:out log}
                   {:err "run 7 is still in progress; logs will be available when it is complete\n"
                    :exit 1}]]
      (let [opts {:program (fake/program dir) :repo "a/b" :run-id 7}]
        (is (= log (gh/run-log (assoc opts :failed? true :job-id 3 :attempt 2))))
        (is (= log (gh/run-log opts)))
        (is (= :command-failed (:kind (failure #(gh/run-log opts)))))
        (is (= [["run" "view" "7" "--repo=a/b" "--job=3" "--attempt=2" "--log-failed"]
                ["run" "view" "7" "--repo=a/b" "--log"]]
               (map :args (take 2 (fake/calls dir)))))))))

(deftest release-list
  (with-gh [dir [{:out (json/generate-string
                        [{"createdAt" "2026-12-16T20:34:57Z" "isDraft" true "isLatest" false
                          "isPrerelease" false "name" "" "publishedAt" nil "tagName" "v2"}])}
                 {:out "[]"}]]
    (let [opts {:program (fake/program dir) :repo "a/b"}]
      (is (= [{:tag-name "v2" :name nil :draft? true :latest? false :prerelease? false
               :created-at "2026-12-16T20:34:57Z" :published-at nil}]
             (valid schema/Releases (gh/release-list opts))))
      (is (= [] (gh/release-list (assoc opts :drafts? false :prereleases? false :limit 2))))
      (is (= [["release" "list" "--repo=a/b"]
              ["release" "list" "--repo=a/b" "--exclude-drafts" "--exclude-pre-releases"
               "--limit=2"]]
             (map (comp pop :args) (fake/calls dir)))))))

(defn- downloader
  "A gh that writes `names` into the directory of `--dir=` and records its
  arguments in `args`, one per line."
  [names]
  (let [bin (fake/install! [])
        script (str "#!/bin/sh\nd=$(dirname \"$0\")\n: > \"$d/args\"\n"
                    "for a in \"$@\"; do printf '%s\\n' \"$a\" >> \"$d/args\"; case \"$a\" in --dir=*) out=${a#--dir=};; esac; done\n"
                    (apply str (for [n names] (str "echo x > \"$out/" n "\"\n"))))]
    (spit (io/file bin "gh") script)
    bin))

(deftest release-download
  (let [bin (downloader ["app.tar.gz" "app.zip"])
        work (fake/install! [])]
    (try
      (io/make-parents (io/file work "out" "old.txt"))
      (spit (io/file work "out" "old.txt") "keep")
      (let [result (valid schema/Downloaded
                          (gh/release-download! {:program (fake/program bin) :cwd work
                                                 :repo "a/b" :tag "v1" :dir "out"
                                                 :patterns ["*.tar.gz" "*.zip"]}))
            out (.getCanonicalPath (io/file work "out"))]
        (is (= [{:name "app.tar.gz" :path (str out "/app.tar.gz")}
                {:name "app.zip" :path (str out "/app.zip")}]
               result))
        (is (= ["release" "download" "v1" "--repo=a/b" (str "--dir=" out)
                "--pattern=*.tar.gz" "--pattern=*.zip"]
               (str/split-lines (slurp (io/file bin "args"))))))
      (testing "invalid options do not run gh"
        (are [opts] (= :invalid-options
                       (:kind (failure #(gh/release-download!
                                         (merge {:program (fake/program bin) :cwd work} opts)))))
          {:dir "out"}
          {:dir "missing" :tag "v1"}
          {:dir "out" :tag "v1" :archive :rar}
          {:dir "out" :tag "-x"}
          {:dir "out" :tag "v1" :patterns ["*"] :archive :zip}))
      (finally (fake/delete! bin) (fake/delete! work))))
  (testing "files written before gh failed are in the error"
    (let [bin (downloader ["a.tar.gz"])
          work (fake/install! [])]
      (try
        (spit (io/file bin "gh")
              (str (slurp (io/file bin "gh"))
                   "echo 'b.zip already exists (use `--clobber` to overwrite file or `--skip-existing` to skip file)' >&2\nexit 1\n"))
        (let [data (failure #(gh/release-download! {:program (fake/program bin) :dir work
                                                    :tag "v1"}))]
          (is (= :command-failed (:kind data)))
          (is (= [{:name "a.tar.gz" :path (str (.getCanonicalPath (io/file work)) "/a.tar.gz")}]
                 (:downloaded data))))
        (finally (fake/delete! bin) (fake/delete! work))))))

(deftest release-view
  (with-gh [dir [{:out (json/generate-string
                        {"assets" [{"apiUrl" "x" "contentType" "text/plain"
                                    "createdAt" "2026-12-16T21:45:28Z" "downloadCount" 2
                                    "id" "RA_1" "label" "" "name" "a.txt" "size" 5
                                    "state" "uploaded" "updatedAt" "2026-12-16T21:45:29Z"
                                    "url" "https://github.com/a/b/releases/download/v1/a.txt"}]
                         "author" {"id" "U_1" "login" "octocat"} "body" ""
                         "createdAt" "2026-12-16T20:34:57Z" "isDraft" false
                         "isPrerelease" true "name" "One"
                         "publishedAt" "2026-12-16T21:45:37Z" "tagName" "v1"
                         "targetCommitish" "main"
                         "url" "https://github.com/a/b/releases/tag/v1"})}
                 {:err "release not found\n" :exit 1}]]
    (let [opts {:program (fake/program dir) :repo "a/b"}]
      (is (= {:tag-name "v1" :name "One" :body nil :draft? false :prerelease? true
              :author {:login "octocat"} :target-commitish "main"
              :created-at "2026-12-16T20:34:57Z" :published-at "2026-12-16T21:45:37Z"
              :url "https://github.com/a/b/releases/tag/v1"
              :assets [{:name "a.txt" :label nil :content-type "text/plain" :size 5
                        :state :uploaded :download-count 2
                        :url "https://github.com/a/b/releases/download/v1/a.txt"
                        :created-at "2026-12-16T21:45:28Z"
                        :updated-at "2026-12-16T21:45:29Z"}]}
             (valid schema/Release (gh/release-view (assoc opts :tag "v1")))))
      (is (= :not-found (:kind (failure #(gh/release-view opts)))))
      (is (= [["release" "view" "v1" "--repo=a/b"] ["release" "view" "--repo=a/b"]]
             (map (comp pop :args) (fake/calls dir)))))))

(deftest invalid-options
  (with-gh [dir []]
    (are [f opts] (= :invalid-options
                     (:kind (failure #(f (assoc opts :program (fake/program dir))))))
      gh/repo-view {:repo "b"}
      gh/repo-view {:fields [:nope]}
      gh/repo-list {:owner "--web"}
      gh/repo-list {:visibility :secret}
      gh/repo-list {:topics []}
      gh/run-list {:status :broken}
      gh/run-list {:event "push"}
      gh/run-list {:fields [:jobs]}
      gh/run-view {}
      gh/run-view {:run-id "1"}
      gh/release-list {:limit -1}
      gh/release-view {:tag "--web"}
      gh/release-view {:tag ""})
    (is (empty? (fake/calls dir)))))
