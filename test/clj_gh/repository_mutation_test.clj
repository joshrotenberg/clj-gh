(ns clj-gh.repository-mutation-test
  "Mutations of labels, milestones, releases and workflow runs against the fake gh.
  The output texts of gh are from the source of 2.107.0, and the REST responses
  are written by hand. No test here changes anything on GitHub."
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as schema]
            [clojure.test :refer [are deftest is testing]]))

(defn- response [status body]
  (cond-> {:out (str "HTTP/2.0 " status " X\nContent-Type: application/json; charset=utf-8\r\n\r\n"
                     (json/generate-string body))}
    (<= 400 status) (assoc :exit 1
                           :err (str "gh: " (get body "message") " (HTTP " status ")\n"))))

(def exists
  (response 422 {"message" "Validation Failed"
                 "errors" [{"resource" "Label" "code" "already_exists" "field" "name"}]}))

(defn- sent [{:keys [args in]}]
  [(first args) (second args) (last args) (json/parse-string in)])

(deftest labels
  (let [label {"id" 1 "name" "a/b c?" "color" "ff0000" "description" "" "default" false}]
    (with-gh [dir [(response 201 label) exists
                   (response 200 label) (response 404 {"message" "Not Found"})
                   (response 422 {"message" "Validation Failed"
                                  "errors" [{"resource" "Label" "code" "invalid" "field" "color"}]})
                   (response 200 [])]]
      (let [opts {:program (fake/program dir) :repo "a/b" :name "a/b c?"}
            expected {:name "a/b c?" :color "ff0000" :description nil}]
        (is (= expected (valid schema/Label (gh/label-create! (assoc opts :color "ff0000")))))
        (is (= :conflict (:kind (failure #(gh/label-create! opts)))))
        (is (= expected (valid schema/Label
                               (gh/label-edit! (assoc opts :new-name "n" :description "")))))
        (are [kind] (= kind (:kind (failure #(gh/label-edit! (assoc opts :color "000000")))))
          :not-found
          :invalid-request
          :parse-failed)
        (let [[create _ edit] (fake/calls dir)]
          (is (= ["api" "--method=POST"] (take 2 (sent create))))
          (is (some #{"repos/a/b/labels"} (:args create)))
          (is (= {"name" "a/b c?" "color" "ff0000"} (last (sent create))))
          (is (= ["api" "--method=PATCH"] (take 2 (sent edit))))
          (is (some #{"repos/a/b/labels/a%2Fb%20c%3F"} (:args edit)))
          (is (= {"new_name" "n" "description" ""} (last (sent edit)))))))))

(deftest milestones
  (let [milestone {"number" 3 "title" "v1" "description" nil "state" "open"
                   "open_issues" 0 "closed_issues" 0 "due_on" "2026-12-31T08:00:00Z"
                   "created_at" "2026-12-17T00:00:00Z" "updated_at" "2026-12-17T00:00:00Z"
                   "closed_at" nil "html_url" "https://github.com/a/b/milestone/3"}]
    (with-gh [dir [(response 201 milestone) exists
                   (response 200 (assoc milestone "state" "closed" "due_on" nil
                                        "closed_at" "2026-12-18T00:00:00Z"))]]
      (let [opts {:program (fake/program dir) :repo "a/b"}
            create {:title "v1" :due-on "2026-12-31T12:00:00Z"}]
        (is (= {:number 3 :title "v1" :state :open :due-on "2026-12-31T08:00:00Z"}
               (select-keys (valid schema/MilestoneDetail (gh/milestone-create! (merge opts create)))
                            [:number :title :state :due-on])))
        (is (= :conflict (:kind (failure #(gh/milestone-create! (merge opts create))))))
        (is (= :closed (:state (valid schema/MilestoneDetail
                                      (gh/milestone-edit! (assoc opts :number 3 :state :closed
                                                                 :due-on nil))))))
        (let [[create _ edit] (fake/calls dir)]
          (is (some #{"repos/a/b/milestones"} (:args create)))
          (is (= {"title" "v1" "due_on" "2026-12-31T12:00:00Z"} (last (sent create))))
          (is (some #{"repos/a/b/milestones/3"} (:args edit)))
          (is (= {"state" "closed" "due_on" nil} (last (sent edit)))))))))

(deftest releases
  (let [url "https://github.com/a/b/releases/tag/v1"]
    (with-gh [dir [{:out (str url "\n")} {:out (str url "\n")}
                   {:err "tag v1 doesn't exist in the repo a/b, aborting due to --verify-tag flag\n" :exit 1}
                   {:err "HTTP 422: Validation Failed (https://api.github.com/repos/a/b/releases)\nRelease.tag_name already exists\n" :exit 1}
                   {:out "done\n"}
                   {:out (str url "\n")} {:out (str url "\n")}
                   {:err "release not found\n" :exit 1}]]
      (let [opts {:program (fake/program dir) :repo "a/b" :tag "v1"}]
        (is (= {:tag-name "v1" :url url}
               (valid schema/ReleaseRef
                      (gh/release-create! (assoc opts :name "--draft" :body "N ☃\n" :target "main"
                                                 :generate-notes? true :draft? true
                                                 :prerelease? false :latest? false)))))
        (gh/release-create! opts)
        (are [kind] (= kind (:kind (failure #(gh/release-create! opts))))
          :not-found
          :conflict
          :parse-failed)
        (is (= url (:url (valid schema/ReleaseRef (gh/release-edit! (assoc opts :draft? false))))))
        (gh/release-edit! (assoc opts :name "" :body ""))
        (is (= :not-found (:kind (failure #(gh/release-edit! (assoc opts :body "x"))))))
        (let [calls (fake/calls dir)]
          (is (= [["release" "create" "v1" "--repo=a/b" "--target=main" "--notes-file=-"
                   "--title=--draft" "--generate-notes" "--draft=true" "--prerelease=false"
                   "--latest=false"]
                  ["release" "create" "v1" "--repo=a/b" "--verify-tag" "--notes-file=-"]
                  ["release" "edit" "v1" "--repo=a/b" "--draft=false"]
                  ["release" "edit" "v1" "--repo=a/b" "--title=" "--notes-file=-"]]
                 (map :args (map #(nth calls %) [0 1 5 6]))))
          (is (= ["N ☃\n" ""] (map :in (take 2 calls)))))))))

(deftest workflow-run
  (with-gh [dir [{:out "https://github.com/a/b/actions/runs/99\n"}
                 {}
                 {:err "could not find any workflows named nope\n" :exit 1}
                 {:err "could not create workflow dispatch event: HTTP 422: Workflow does not have 'workflow_dispatch' trigger (https://api.github.com/x)\n" :exit 1}
                 {:out "something\n"}]]
    (let [opts {:program (fake/program dir) :repo "a/b" :workflow "ci.yml" :ref "main"}]
      (is (= {:run-id 99 :url "https://github.com/a/b/actions/runs/99"}
             (valid schema/RunRef
                    (gh/workflow-run! (assoc opts :inputs {"name" "@x" "n" "1"})))))
      (is (nil? (gh/workflow-run! opts)))
      (testing "errors are not retried"
        (are [kind] (= kind (:kind (failure #(gh/workflow-run! opts))))
          :not-found
          :invalid-request
          :parse-failed)
        (is (= 5 (count (fake/calls dir)))))
      (let [[full minimal] (fake/calls dir)]
        (is (= ["workflow" "run" "ci.yml" "--repo=a/b" "--ref=main" "--json"] (:args full)))
        (is (= [{"name" "@x" "n" "1"} {}]
               (map (comp json/parse-string :in) [full minimal])))))))

(deftest runs
  (let [empty-response {:out "HTTP/2.0 201 Created\r\n\r\n"}
        accepted {:out "HTTP/2.0 202 Accepted\nContent-Type: application/json\r\n\r\n{}"}]
    (with-gh [dir [empty-response empty-response empty-response accepted
                   (response 409 {"message" "Cannot cancel a workflow run that is completed."})
                   (response 403 {"message" "This workflow run cannot be rerun"})]]
      (let [opts {:program (fake/program dir) :repo "a/b"}]
        (is (= {:accepted? true}
               (valid schema/Accepted (gh/run-rerun! (assoc opts :run-id 7 :failed? true)))))
        (is (= {:accepted? true} (gh/run-rerun! (assoc opts :run-id 7 :debug? true))))
        (is (= {:accepted? true} (gh/run-rerun! (assoc opts :job-id 3))))
        (is (= {:accepted? true} (valid schema/Accepted (gh/run-cancel! (assoc opts :run-id 7)))))
        (is (= :conflict (:kind (failure #(gh/run-cancel! (assoc opts :run-id 7))))))
        (is (= :forbidden (:kind (failure #(gh/run-rerun! (assoc opts :run-id 7))))))
        (is (= [["repos/a/b/actions/runs/7/rerun-failed-jobs" {}]
                ["repos/a/b/actions/runs/7/rerun" {"enable_debug_logging" true}]
                ["repos/a/b/actions/jobs/3/rerun" {}]]
               (for [{:keys [args in]} (take 3 (fake/calls dir))]
                 [(first (filter #(re-find #"^repos/" %) args))
                  (json/parse-string in)])))
        (is (= ["api" "--method=POST" "repos/a/b/actions/runs/7/cancel" "--include"]
               (:args (nth (fake/calls dir) 3))))))))

(deftest invalid-options
  (with-gh [dir []]
    (are [f opts] (= :invalid-options
                     (:kind (failure #(f (assoc opts :program (fake/program dir))))))
      gh/run-rerun! {:repo "a/b"}
      gh/run-rerun! {:repo "a/b" :run-id 1 :job-id 2}
      gh/run-rerun! {:repo "a/b" :job-id 2 :failed? true}
      gh/run-rerun! {:run-id 1}
      gh/run-cancel! {:run-id 1}
      gh/label-create! {:name "x"}
      gh/label-create! {:repo "a/b" :name "x" :color "#ffffff"}
      gh/label-edit! {:repo "a/b" :name "x"}
      gh/label-edit! {:repo "a/b" :name "" :color "ffffff"}
      gh/label-edit! {:repo "a/b" :name ".." :description "x"}
      gh/milestone-create! {:repo "a/b" :title "x" :due-on "2026-12-31"}
      gh/milestone-create! {:repo "a/b" :title "x" :due-on nil}
      gh/milestone-edit! {:repo "a/b" :number 1}
      gh/milestone-edit! {:repo "a/b" :number 1 :state :all}
      gh/release-create! {:repo "a/b"}
      gh/release-create! {:tag "v1"}
      gh/release-create! {:repo "a/b" :tag "--draft"}
      gh/release-edit! {:repo "a/b" :tag "v1"}
      gh/workflow-run! {:repo "a/b" :workflow "ci.yml"}
      gh/workflow-run! {:repo "a/b" :workflow "ci.yml" :ref "main" :inputs {"n" 1}}
      gh/workflow-run! {:repo "a/b" :workflow "-x" :ref "main"})
    (is (empty? (fake/calls dir)))))
