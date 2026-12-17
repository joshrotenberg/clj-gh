(ns clj-gh.impl.process-test
  (:require [clj-gh.impl.process :as process]
            [clojure.test :refer [deftest is testing]]))

(deftest environment
  (let [inherited {"PATH" "/bin" "GH_REPO" "a/b" "GIT_DIR" "/other/.git"
                   "GH_DEBUG" "api" "GH_FORCE_TTY" "1" "GH_TOKEN" "t"}
        selected #(select-keys % ["PATH" "GH_REPO" "GIT_DIR" "GH_DEBUG"
                                  "GH_FORCE_TTY" "GH_TOKEN"])]
    (testing "gh's authentication variables pass through"
      (is (= {"PATH" "/bin" "GH_REPO" "a/b" "GIT_DIR" "/other/.git" "GH_TOKEN" "t"}
             (selected (process/environment inherited {})))))
    (testing "an explicit directory decides the repository"
      (is (= {"PATH" "/bin" "GH_TOKEN" "t"}
             (selected (process/environment inherited {:cwd "/x"})))))
    (testing ":env wins"
      (is (= "c/d" (get (process/environment inherited {:cwd "/x" :env {"GH_REPO" "c/d"}})
                        "GH_REPO"))))
    (testing "gh does not prompt"
      (is (= "1" (get (process/environment {} {}) "GH_PROMPT_DISABLED"))))))
