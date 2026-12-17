(ns clj-gh.branch-to-pr-test
  "clj-git and clj-gh together: real git on temporary repositories, and the fake
  gh. Nothing reaches GitHub."
  (:require [babashka.process :as p]
            [branch-to-pr]
            [cheshire.core :as json]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as gh-schema]
            [clj-git.core :as git]
            [clj-git.schema :as git-schema]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]
            [malli.core :as m]))

(def ^:private env
  {"GIT_CONFIG_GLOBAL" "/dev/null" "GIT_CONFIG_NOSYSTEM" "1"
   "GIT_AUTHOR_NAME" "Ada" "GIT_AUTHOR_EMAIL" "ada@example.com"
   "GIT_COMMITTER_NAME" "Ada" "GIT_COMMITTER_EMAIL" "ada@example.com"})

(defn- sh [dir & args]
  (str/trim (:out (apply p/shell {:dir dir :out :string :err :string :extra-env env}
                         "git" args))))

(defn- commit! [cwd path message]
  (spit (io/file cwd path) message)
  (git/stage! {:cwd cwd :env env :paths [path]})
  (git/commit! {:cwd cwd :env env :message message}))

(defn- build!
  "A bare remote and a clone of it with one commit, inside `dir`."
  [dir]
  (let [remote (str (io/file dir "remote.git"))
        work (str (io/file dir "work ☃"))]
    (sh dir "init" "-q" "--bare" "-b" "main" remote)
    (git/init! {:path work :env env :initial-branch "main"})
    (commit! work "a" "one")
    (sh work "remote" "add" "origin" remote)
    (git/push! {:cwd work :env env :remote "origin" :refspecs ["main"]})
    {:remote remote :work work}))

(def ^:private created {:out "https://github.com/me/app/pull/7\n"})

(defn- kind [f]
  (try (f) nil
       (catch Exception e
         (or (:kind (git/error-data e)) (:kind (gh/error-data e)) (:problem (ex-data e))))))

(deftest describe
  (are [messages expected] (= expected
                              (branch-to-pr/describe
                               (map #(hash-map :message % :subject (first (str/split-lines %)))
                                    messages)))
    ["fix: x"] {:title "fix: x" :body ""}
    ["fix: x\n\nWhy ☃\n\nCloses #1"] {:title "fix: x" :body "Why ☃\n\nCloses #1"}
    ["newest" "oldest\n\nText"] {:title "oldest" :body "- oldest\n- newest"}))

(deftest from-a-branch-to-a-pull-request
  (with-gh [dir [{:out "[]"} created
                 ;; A fork has a pull request from a branch with the same name.
                 {:out (json/generate-string
                        [{"number" 8 "url" "https://github.com/me/app/pull/8"
                          "isCrossRepository" true}
                         {"number" 7 "url" "https://github.com/me/app/pull/7"
                          "isCrossRepository" false}])}]]
    (let [{:keys [remote work]} (build! dir)
          opts {:cwd work :env env :repo "me/app" :gh {:program (fake/program dir)}}]
      (git/create-branch! {:cwd work :env env :name "feat/x"})
      (git/switch! {:cwd work :env env :branch "feat/x"})
      (git/create-tag! {:cwd work :env env :name "feat/x"})
      (commit! work "b" "feat: b")
      (let [{:keys [oid]} (commit! work "c" "feat: c `$(x)`")
            _ (spit (io/file work "draft") "x")
            plan (branch-to-pr/plan opts)]
        (testing "the plan is data, and valid input for both libraries"
          (is (= plan (edn/read-string (pr-str plan))))
          (is (m/validate git-schema/PushOptions (:push plan)))
          (is (m/validate gh-schema/PrCreateOptions (:pull-request plan)))
          (is (= ["draft"] (:uncommitted plan)))
          (is (= (update plan :push dissoc :env)
                 (assoc-in (edn/read-string
                            (:out (p/shell {:out :string :extra-env env}
                                           "bb" "-cp" "src:../clj-git/src"
                                           "examples/branch_to_pr.clj" work "me/app")))
                           [:pull-request :program] (fake/program dir)))
              "from a shell")
          (is (empty? (fake/calls dir)))
          (is (= "main" (sh remote "for-each-ref" "--format=%(refname:short)"))))
        (testing "the branch is pushed and the pull request created"
          (is (= {:number 7 :url "https://github.com/me/app/pull/7" :created? true}
                 (branch-to-pr/propose! plan)))
          (is (= oid (sh remote "rev-parse" "refs/heads/feat/x")))
          (is (= "origin/feat/x" (:upstream (:branch (git/status {:cwd work :env env})))))
          (let [{:keys [args in]} (second (fake/calls dir))]
            (is (= ["pr" "create"] (take 2 args)))
            (is (every? (set args) ["--repo=me/app" "--head=feat/x" "--base=main"
                                    "--title=feat: b" "--draft"]))
            (is (= "- feat: b\n- feat: c `$(x)`" in))))
        (testing "a second call finds the pull request"
          (is (= {:number 7 :url "https://github.com/me/app/pull/7" :created? false}
                 (branch-to-pr/propose! plan)))
          (is (= [["pr" "list"] ["pr" "create"] ["pr" "list"]]
                 (map (comp vec #(take 2 %) :args) (fake/calls dir)))))))))

(deftest failures
  (with-gh [dir [{:out "[]"}
                 {:err "pull request create failed: GraphQL: was submitted too quickly (createPullRequest)\n"
                  :exit 1}
                 {:out "[]"} created]]
    (let [{:keys [remote work]} (build! dir)
          opts {:cwd work :env env :repo "me/app" :gh {:program (fake/program dir)}}
          plan #(branch-to-pr/plan opts)]
      (is (= :on-base (kind plan)))
      (git/switch! {:cwd work :env env :detach "HEAD"})
      (is (= :detached (kind plan)))
      (git/create-branch! {:cwd work :env env :name "x"})
      (git/switch! {:cwd work :env env :branch "x"})
      (is (= :no-commits (kind plan)))
      (is (= :unknown-revision (kind #(branch-to-pr/plan (assoc opts :base "nope")))))
      (commit! work "b" "b")
      (testing "after GitHub fails, another call completes the work"
        (is (= :command-failed (kind #(branch-to-pr/propose! (plan)))))
        (is (= 7 (:number (branch-to-pr/propose! (plan))))))
      (testing "without a push there is no request to GitHub"
        (let [calls (count (fake/calls dir))
              tip (sh remote "rev-parse" "x")]
          (git/commit! {:cwd work :env env :amend? true :message "other"})
          (is (= :not-fast-forward (kind #(branch-to-pr/propose! (plan)))))
          (is (= calls (count (fake/calls dir))))
          (is (= tip (sh remote "rev-parse" "x"))))))))
