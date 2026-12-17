(ns pr-blockers
  "What each open pull request of a repository waits for.

  From a shell, in the directory of clj-gh:

      bb examples/pr_blockers.clj cli/cli 5

  From a REPL:

      (pr-blockers/blockers {:repo \"cli/cli\" :limit 5})

  This only reads. It makes one request for the list and one or more for the
  checks of each pull request."
  (:require [clj-gh.core :as gh]
            [clojure.pprint :refer [pprint]]))

(defn blocked-by
  "The reasons, as a vector, why a pull request cannot be merged. Takes a map of
  `pr-list` and the checks of `pr-checks`. Empty when nothing is known to block
  it."
  [{:keys [draft? mergeable review-decision]} checks]
  (let [buckets (set (map :bucket checks))]
    (cond-> []
      draft? (conj :draft)
      (= :conflicting mergeable) (conj :conflict)
      ;; GitHub computes this in the background.
      (= :unknown mergeable) (conj :mergeable-unknown)
      (= :changes-requested review-decision) (conj :changes-requested)
      (= :review-required review-decision) (conj :review-required)
      (some buckets [:fail :cancel]) (conj :failed-checks)
      (buckets :pending) (conj :pending-checks))))

(defn blockers
  "Takes `:repo`, `:limit` (default: 10) and the other options of `pr-list`.
  Returns a vector of maps with `:number`, `:title`, `:url`, `:blocked-by` and
  `:failed-checks`, the names of the checks that failed or were cancelled."
  [opts]
  (let [common (select-keys opts [:repo :cwd :env :program :timeout-ms])]
    (vec
     (for [pr (gh/pr-list (merge {:limit 10} opts
                                 {:fields [:number :title :url :draft? :mergeable
                                           :review-decision]}))
           :let [checks (gh/pr-checks (assoc common :number (:number pr)))]]
       (assoc (select-keys pr [:number :title :url])
              :blocked-by (blocked-by pr checks)
              :failed-checks (->> checks
                                  (filter (comp #{:fail :cancel} :bucket))
                                  (mapv :name)))))))

(when (= *file* (System/getProperty "babashka.file"))
  (let [[repo limit] *command-line-args*]
    (pprint (blockers (cond-> {}
                        repo (assoc :repo repo)
                        limit (assoc :limit (parse-long limit)))))))
