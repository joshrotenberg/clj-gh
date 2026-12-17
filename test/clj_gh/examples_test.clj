(ns clj-gh.examples-test
  "The programs in `examples`, with the fake gh."
  (:require [babashka.process :as p]
            [cheshire.core :as json]
            [clj-gh.core :as gh]
            [clj-gh.fake :as fake :refer [with-gh]]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]
            [pr-blockers]))

(deftest blocked-by
  (are [pr buckets expected] (= expected
                                (pr-blockers/blocked-by
                                 (merge {:draft? false :mergeable :mergeable
                                         :review-decision nil}
                                        pr)
                                 (map #(hash-map :bucket %) buckets)))
    {} [] []
    {} [:pass :skipping] []
    {:review-decision :approved} [:pass] []
    {:draft? true :mergeable :conflicting} [] [:draft :conflict]
    {:mergeable :unknown :review-decision :review-required} [:pending]
    [:mergeable-unknown :review-required :pending-checks]
    {:review-decision :changes-requested} [:cancel :pending]
    [:changes-requested :failed-checks :pending-checks]))

(defn- pull-request [number mergeable]
  {"number" number "title" (str "T" number) "isDraft" false "mergeable" mergeable
   "reviewDecision" "" "url" (str "https://github.com/a/b/pull/" number)})

(defn- check [name bucket]
  {"name" name "bucket" bucket "state" "X" "description" "" "event" "" "link" ""
   "workflow" "" "startedAt" "" "completedAt" ""})

(def ^:private responses
  [{:out (json/generate-string [(pull-request 2 "MERGEABLE") (pull-request 1 "CONFLICTING")])}
   ;; gh can fail because of the state of the checks.
   {:out (json/generate-string [(check "build" "fail") (check "lint ☃" "pass")]) :exit 1}
   {:err "no checks reported on the 'x' branch\n" :exit 1}])

(deftest pr-blockers
  (let [expected [{:number 2 :title "T2" :url "https://github.com/a/b/pull/2"
                   :blocked-by [:failed-checks] :failed-checks ["build"]}
                  {:number 1 :title "T1" :url "https://github.com/a/b/pull/1"
                   :blocked-by [:conflict] :failed-checks []}]]
    (with-gh [dir responses]
      (is (= expected (pr-blockers/blockers {:program (fake/program dir) :repo "a/b"
                                             :base "main" :limit 2})))
      (is (= [["pr" "list" "--repo=a/b"] ["pr" "checks" "2" "--repo=a/b"]
              ["pr" "checks" "1" "--repo=a/b"]]
             (map #(vec (remove (fn [arg] (re-find #"^--(json|base|limit)" arg)) (:args %)))
                  (fake/calls dir)))))
    (testing "from a shell"
      (with-gh [dir responses]
        (is (= expected
               (edn/read-string
                (:out (p/shell {:out :string
                                :extra-env {"PATH" (str/join ":" [dir (System/getenv "PATH")])}}
                               "bb" "examples/pr_blockers.clj" "a/b" "2")))))))
    (testing "errors of the library pass through"
      (with-gh [dir [(first responses) {:err "HTTP 403: API rate limit exceeded\n" :exit 1}]]
        (is (= [:pr-checks :rate-limited]
               (try (pr-blockers/blockers {:program (fake/program dir) :repo "a/b"})
                    (catch Exception e ((juxt :op :kind) (gh/error-data e))))))))))
