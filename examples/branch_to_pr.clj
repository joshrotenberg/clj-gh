(ns branch-to-pr
  "A pull request from the commits of the current branch, with clj-git and clj-gh.

  `plan` only reads. It returns the options for the changes as data, which you can
  read and edit. `propose!` makes the changes: it pushes the branch and creates the
  pull request.

      (def plan (branch-to-pr/plan {:cwd \"/work/app\" :repo \"me/app\"}))
      (branch-to-pr/propose! (assoc-in plan [:pull-request :draft?] false))

  From a shell, in the directory of clj-gh and with clj-git next to it, this prints
  the plan and changes nothing:

      bb -cp src:../clj-git/src examples/branch_to_pr.clj /work/app me/app"
  (:require [clj-gh.core :as gh]
            [clj-git.core :as git]
            [clojure.pprint :refer [pprint]]
            [clojure.string :as str]))

(defn describe
  "The title and body for commits as in `clj-git.core/log`, newest first. One
  commit gives its own message. Several give the subject of the oldest one and a
  list."
  [commits]
  (let [{:keys [subject message]} (last commits)]
    {:title subject
     :body (if (= 1 (count commits))
             (str/trim (subs message (min (count message) (count subject))))
             (str/join "\n" (map #(str "- " (:subject %)) (reverse commits))))}))

(defn- stop! [problem message]
  (throw (ex-info message {:type ::error :problem problem})))

(defn plan
  "Takes:

  - `:repo` the repository on GitHub (required)
  - `:cwd`, `:env` for git
  - `:remote` (default: \"origin\")
  - `:base` the branch to change (default: \"main\")
  - `:gh` more common options for clj-gh, such as `:program`

  Returns `:push` and `:pull-request`, the options for `clj-git.core/push!` and
  `clj-gh.core/pr-create!`, and `:uncommitted`, paths whose changes are not part of
  it. The pull request is a draft. Compares with the base as of the last fetch."
  [{:keys [repo remote base gh] :or {remote "origin" base "main"} :as opts}]
  (let [common (select-keys opts [:cwd :env :timeout-ms])
        {:keys [branch staged unstaged untracked conflicted]} (git/status common)
        commits (git/log (assoc common :rev (str "refs/remotes/" remote "/" base "..HEAD")))]
    (cond
      (:detached? branch) (stop! :detached "HEAD is not on a branch")
      (= base (:name branch)) (stop! :on-base (str "The current branch is " base))
      (empty? commits) (stop! :no-commits (str "No commits after " remote "/" base)))
    {:push (assoc common :remote remote :set-upstream? true
                  ;; The full name, because a tag can have the same short name.
                  :refspecs [(str "refs/heads/" (:name branch))])
     :pull-request (merge gh
                          {:repo repo :head (:name branch) :base base :draft? true}
                          (describe commits))
     :uncommitted (vec (distinct (map :path (concat staged unstaged untracked conflicted))))}))

(defn- open-pull-request
  "The open pull request for the branch and base, or nil. GitHub finds branches by
  name, and those of forks too."
  [pull-request]
  (->> (gh/pr-list (assoc (select-keys pull-request [:program :env :cwd :timeout-ms
                                                     :repo :head :base])
                          :state :open :limit 100
                          :fields [:number :url :cross-repository?]))
       (remove :cross-repository?)
       (map #(select-keys % [:number :url]))
       first))

(defn propose!
  "Push the branch and create the pull request of a plan. Returns `:number`, `:url`
  and `:created?`, which is false when the branch has an open pull request for the
  base. Nothing is forced, and after an error it is safe to call this again."
  [{:keys [push pull-request]}]
  (git/push! push)
  (if-let [existing (open-pull-request pull-request)]
    (assoc existing :created? false)
    (assoc (gh/pr-create! pull-request) :created? true)))

(when (= *file* (System/getProperty "babashka.file"))
  (let [[cwd repo] *command-line-args*]
    (pprint (plan {:cwd cwd :repo repo}))))
