(ns clj-gh.live-test
  "Opt-in checks against GitHub with the user's gh login. Read only."
  (:require [clj-gh.core :as gh]
            [clj-gh.schema :as schema]
            [clojure.test :refer [deftest is]]
            [malli.core :as m]))

(deftest auth-status
  (let [status (gh/auth-status {:timeout-ms 30000})]
    ;; Do not print the value on failure. It names the user's accounts.
    (is (true? (m/validate schema/AuthStatus status)))
    (is (true? (boolean (some #(= :success (:state %)) (:accounts status)))))))

(deftest missing-repository
  (let [data (try (gh/exec {:args ["api" "repos/cli/no-such-repository-clj-gh"]
                            :timeout-ms 30000})
                  nil
                  (catch Exception e (gh/error-data e)))]
    (is (= {:kind :not-found :http-status 404}
           (select-keys data [:kind :http-status])))))
