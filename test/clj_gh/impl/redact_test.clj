(ns clj-gh.impl.redact-test
  (:require [clj-gh.impl.redact :as redact]
            [clojure.test :refer [are deftest is]]))

(deftest redacts-credentials
  (are [in out] (= out (redact/redact ["s3cret-value"] in))
    "x ghp_abcDEF123 y" "x REDACTED y"
    "gho_abc github_pat_11AB_cd" "REDACTED REDACTED"
    "a s3cret-value b" "a REDACTED b"
    "> Authorization: Bearer abc\nnext" "> Authorization: REDACTED\nnext"
    "https://u:p@github.com/a/b" "https://REDACTED@github.com/a/b"
    "https://u:p@ss@github.com/a/b" "https://REDACTED@github.com/a/b"
    "{\"url\":\"https://h\",\"email\":\"a@b\"}" "{\"url\":\"https://h\",\"email\":\"a@b\"}"
    "git@github.com:a/b" "git@github.com:a/b"
    "plain highpoint ghost" "plain highpoint ghost"))

(deftest secrets
  (is (= ["long-enough-token"]
         (redact/secrets {"GH_TOKEN" "long-enough-token"
                          "GITHUB_TOKEN" "long-enough-token"
                          "GH_ENTERPRISE_TOKEN" "x"
                          "OTHER" "not-a-token-variable"}))))

(deftest prints-credentials
  (are [args expected] (= expected (redact/prints-credentials? args))
    ["auth" "token"] true
    ["auth" "--hostname" "h" "token"] true
    ["auth" "git-credential" "get"] true
    ["auth" "status"] false
    ["search" "issues" "auth" "token"] false
    [] false))
