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
    ["config" "get" "oauth_token" "-h" "github.com"] true
    ["config" "get" "-h" "github.com" "oauth_token"] true
    ["config" "get" "git_protocol"] false
    ["config" "set" "editor" "token"] false
    [] false))

(deftest header-secrets
  (is (= ["k3y-from-header" "another-secret"]
         (redact/header-secrets ["api" "--header=X-Api-Key: k3y-from-header"
                                 "-H" "Cookie: another-secret"
                                 "--header=Accept: application/vnd.github.raw+json"
                                 "--header=X-Short: abc"
                                 "x-api-key: not-a-header-argument"]))))

(deftest every-form-of-the-header-flag
  (is (= ["s3cretvalue123"]
         (redact/header-secrets ["api" "-H=X-Api-Key: s3cretvalue123"])
         (redact/header-secrets ["api" "-iH" "X-Api-Key: s3cretvalue123" "user"])
         (redact/header-secrets ["api" "-iHX-Api-Key: s3cretvalue123"])
         (redact/header-secrets ["api" "--header" "X-Api-Key: s3cretvalue123"])))
  (is (= ["api" "-H=X-Api-Key: REDACTED" "-iH" "X-Key: REDACTED" "-XPATCH" "-f" "a: b"]
         (redact/redact-args [] ["api" "-H=X-Api-Key: k" "-iH" "X-Key: v" "-XPATCH"
                                 "-f" "a: b"]))))

(deftest redact-args
  (is (= ["api" "--header=X-Api-Key: REDACTED" "-H" "Authorization: REDACTED"
          "--header" "x-short: REDACTED" "--header=Accept: text/plain"
          "-HCookie: REDACTED" "REDACTED" "path/REDACTED"]
         (redact/redact-args ["s3cret-value"]
                             ["api" "--header=X-Api-Key: k3y" "-H" "Authorization: Bearer abc"
                              "--header" "x-short: 1" "--header=Accept: text/plain"
                              "-HCookie: c" "ghp_abc123" "path/s3cret-value"]))))

(deftest short-header-secrets
  (is (= ["k3y9" "s3cretvalue123"]
         (redact/header-secrets ["api" "-H" "X-Key: k3y9" "-H" "X-Other: s3cretvalue123"
                                 "-H" "X-Flag: on"])))
  (are [in out] (= out (redact/redact ["k3y9"] in))
    "bad key k3y9 here" "bad key REDACTED here"
    "k3y9" "REDACTED"
    "xk3y9 k3y9x k3y9_ keep" "xk3y9 k3y9x k3y9_ keep"))
