(ns clj-gh.search-test
  "Labels, milestones and search. Response shapes are from the REST API, with
  other values."
  (:require [cheshire.core :as json]
            [clj-gh.contract :refer [failure valid]]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clj-gh.schema :as schema]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]))

(defn- http [body]
  {:out (str "HTTP/2.0 200 OK\nContent-Type: application/json; charset=utf-8\r\n\r\n"
             (json/generate-string body))})

(defn- paths [dir]
  (map (comp #(some (fn [arg] (when (re-find #"^(repos|search)/" arg) arg)) %) :args)
       (fake/calls dir)))

(deftest label-list
  (with-gh [dir [{:out (json/generate-string
                        [[{"id" 1 "name" "help wanted" "color" "9ce9f4" "description" nil}]
                         [{"id" 2 "name" "bug ☃" "color" "d73a4a" "description" "Broken"}]])}
                 {:out "[[]]"}
                 {:out "[{\"message\":\"odd\"}]"}]]
    (let [opts {:program (fake/program dir) :repo "a/b"}]
      (is (= [{:name "help wanted" :description nil :color "9ce9f4"}
              {:name "bug ☃" :description "Broken" :color "d73a4a"}]
             (valid schema/Labels (gh/label-list opts))))
      (is (= [] (gh/label-list opts)))
      (is (= :parse-failed (:kind (failure #(gh/label-list opts)))))
      (is (= "repos/a/b/labels?per_page=100" (first (paths dir)))))))

(def ^:private milestone
  {"number" 8 "title" "Backlog" "description" "" "state" "open" "open_issues" 3
   "closed_issues" 4 "due_on" nil "created_at" "2015-11-15T10:30:19Z"
   "updated_at" "2026-12-17T07:01:37Z" "closed_at" nil
   "html_url" "https://github.com/a/b/milestone/8"})

(deftest milestone-list
  (with-gh [dir [{:out (json/generate-string [[milestone]])} {:out "[[]]"}]]
    (let [opts {:program (fake/program dir) :repo "a/b"}]
      (is (= [{:number 8 :title "Backlog" :description nil :state :open :open-issues 3
               :closed-issues 4 :due-on nil :created-at "2015-11-15T10:30:19Z"
               :updated-at "2026-12-17T07:01:37Z" :closed-at nil
               :url "https://github.com/a/b/milestone/8"}]
             (valid schema/Milestones (gh/milestone-list opts))))
      (is (= [] (gh/milestone-list (assoc opts :state :all))))
      (is (= ["repos/a/b/milestones?per_page=100"
              "repos/a/b/milestones?per_page=100&state=all"]
             (map #(let [[path query] (str/split % #"\?")]
                     (str path "?" (str/join "&" (sort (str/split query #"&")))))
                  (paths dir)))))))

(defn- issue [n & {:as more}]
  (merge {"repository_url" "https://api.github.com/repos/a/b" "number" n "title" "T"
          "state" "closed" "state_reason" "not_planned"
          "user" {"login" "octocat" "type" "User"} "assignees" []
          "labels" [{"name" "bug" "color" "d73a4a" "description" ""}]
          "milestone" milestone "comments" 2 "created_at" "2026-01-01T00:00:00Z"
          "updated_at" "2026-01-02T00:00:00Z" "closed_at" "2026-01-02T00:00:00Z"
          "html_url" (str "https://github.com/a/b/issues/" n)}
         more))

(defn- found [total items & {:as more}]
  (http (merge {"total_count" total "incomplete_results" false "items" items} more)))

(deftest search-issues
  (with-gh [dir [(found 3 [(issue 1)
                           (issue 2 "pull_request" {"merged_at" "2026-01-02T00:00:00Z"}
                                  "draft" false "state_reason" nil "milestone" nil
                                  "user" {"login" "dependabot[bot]" "type" "Bot"})
                           (issue 3 "pull_request" {"merged_at" nil} "draft" true
                                  "state" "open" "state_reason" nil "closed_at" nil
                                  "user" nil)])]]
    (let [query "repo:a/b label:\"help wanted\" ☃ & x+y"
          result (valid schema/FoundIssues
                        (gh/search-issues {:program (fake/program dir) :query query
                                           :sort :updated :order :asc :host "h.example"}))
          [plain merged draft] (:items result)]
      (is (= {:total-count 3 :incomplete? false} (dissoc result :items)))
      (is (= {:repo "a/b" :number 1 :title "T" :pull-request? false :state :closed
              :state-reason :not-planned :author {:login "octocat" :bot? false}
              :assignees [] :labels [{:name "bug" :description nil :color "d73a4a"}]
              :milestone {:number 8 :title "Backlog" :description nil :due-on nil}
              :comment-count 2 :created-at "2026-01-01T00:00:00Z"
              :updated-at "2026-01-02T00:00:00Z" :closed-at "2026-01-02T00:00:00Z"
              :url "https://github.com/a/b/issues/1"}
             plain))
      (is (= {:pull-request? true :draft? false :state :merged :state-reason nil
              :author {:login "dependabot[bot]" :bot? true}}
             (select-keys merged [:pull-request? :draft? :state :state-reason :author])))
      (is (= {:draft? true :state :open :author nil}
             (select-keys draft [:draft? :state :author])))
      (let [path (first (paths dir))
            params (into {} (map #(let [[k v] (str/split % #"=" 2)]
                                    [k (java.net.URLDecoder/decode ^String v "UTF-8")]))
                         (str/split (second (str/split path #"\?" 2)) #"&"))]
        (is (str/starts-with? path "search/issues?"))
        (is (= {"q" query "per_page" "30" "page" "1" "sort" "updated" "order" "asc"}
               params)))
      (is (some #{"--hostname=h.example"} (:args (first (fake/calls dir))))))))

(deftest search-pages
  (let [items (fn [from to] (mapv issue (range from to)))
        search (fn [dir limit]
                 (valid schema/FoundIssues
                        (gh/search-issues {:program (fake/program dir) :query "x"
                                           :limit limit})))]
    (testing "enough items for the limit"
      (with-gh [dir [(found 900 (items 1 101))
                     (found 900 (items 101 201) "incomplete_results" true)]]
        (let [result (search dir 150)]
          (is (= (range 1 151) (map :number (:items result))))
          (is (= {:total-count 900 :incomplete? true} (dissoc result :items)))
          (is (= 2 (count (fake/calls dir)))))))
    (testing "fewer items than the limit"
      (with-gh [dir [(found 120 (items 1 101)) (found 120 (items 101 121))]]
        (is (= 120 (count (:items (search dir 1000)))))))
    (testing "exactly one page"
      (with-gh [dir [(found 100 (items 1 101))]]
        (is (= 100 (count (:items (search dir 1000)))))))
    (testing "no match"
      (with-gh [dir [(found 0 [])]]
        (is (= {:total-count 0 :incomplete? false :items []} (search dir 5)))))
    (testing "a page fails"
      (with-gh [dir [(found 900 (items 1 101))
                     {:err "gh: API rate limit exceeded (HTTP 403)\n" :exit 1}]]
        (is (= {:kind :rate-limited :op :search-issues}
               (select-keys (failure #(search dir 200)) [:kind :op])))))
    (testing "unexpected output"
      (doseq [body [[] {} {"total_count" 1} {"total_count" 1 "items" [1]}]]
        (with-gh [dir [(http body)]]
          (is (= :parse-failed (:kind (failure #(search dir 5))))))))))

(deftest search-repos
  (with-gh [dir [(found 1 [{"full_name" "a/b" "name" "b"
                            "owner" {"login" "a" "type" "Organization"}
                            "description" nil "visibility" "public" "archived" false
                            "fork" false "is_template" false "language" nil "topics" []
                            "license" {"key" "mit" "name" "MIT License" "spdx_id" "MIT"}
                            "default_branch" "main" "homepage" "" "stargazers_count" 1
                            "forks_count" 2 "created_at" "2019-08-09T12:53:24Z"
                            "updated_at" "2026-12-16T02:26:59Z"
                            "pushed_at" "2026-12-16T22:49:23Z"
                            "html_url" "https://github.com/a/b"}])]]
    (is (= {:total-count 1 :incomplete? false
            :items [{:name-with-owner "a/b" :name "b" :owner {:login "a" :bot? false}
                     :description nil :visibility :public :archived? false :fork? false
                     :template? false :primary-language nil :topics []
                     :license {:key "mit" :name "MIT License"} :default-branch "main"
                     :homepage-url nil :stargazer-count 1 :fork-count 2
                     :created-at "2019-08-09T12:53:24Z"
                     :updated-at "2026-12-16T02:26:59Z"
                     :pushed-at "2026-12-16T22:49:23Z" :url "https://github.com/a/b"}]}
           (valid schema/FoundRepos
                  (gh/search-repos {:program (fake/program dir) :query "b"
                                    :sort :help-wanted-issues}))))
    (is (str/includes? (first (paths dir)) "sort=help-wanted-issues"))))

(deftest invalid-options
  (with-gh [dir []]
    (are [f opts] (= :invalid-options
                     (:kind (failure #(f (assoc opts :program (fake/program dir))))))
      gh/label-list {:limit 5}
      gh/milestone-list {:state :merged}
      gh/search-issues {}
      gh/search-issues {:query " "}
      gh/search-issues {:query "x" :limit 1001}
      gh/search-issues {:query "x" :sort :stars}
      gh/search-repos {:query "x" :order :down}
      gh/search-repos {:query "x" :host "h/../x"})
    (is (empty? (fake/calls dir)))))
