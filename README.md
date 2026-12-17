# clj-gh

GitHub as data, for Babashka and JVM Clojure. clj-gh runs the `gh` command and
returns plain Clojure maps, vectors and strings.

Status: in development. The API can change. No version is published.

## Requirements

- GitHub CLI. Tested with 2.107.
- Babashka, or JVM Clojure 1.12 with Java 21 (the versions CI covers)

The dependencies are `babashka.process` and Cheshire. Babashka includes both.

## Use

Add the library from a local checkout, in `deps.edn` or `bb.edn`:

```clojure
{:deps {clj-gh/clj-gh {:local/root "../clj-gh"}}}
```

```clojure
(require '[clj-gh.core :as gh])

(gh/auth-status {})
;; => {:accounts [{:host "github.com"
;;                 :login "octocat"
;;                 :active? true
;;                 :state :success
;;                 :error nil
;;                 :scopes ["gist" "read:org" "repo"]
;;                 :git-protocol :https
;;                 :token-source "keyring"}]}
```

Every operation takes one map. These options are common to all of them:

| Option | Meaning | Default |
|---|---|---|
| `:cwd` | Directory to run in | The directory of this process |
| `:env` | Environment variables to add | None |
| `:program` | gh executable | `"gh"` |
| `:timeout-ms` | Stop gh after this long | No limit |

### Any gh command

`exec` runs a command that the library does not cover. Arguments are a vector
and no shell is involved.

```clojure
(gh/exec {:args ["api" "repos/cli/cli/license"]})
;; => {:args ["api" "repos/cli/cli/license"] :exit 0 :out "{...}" :err ""}
```

It throws when gh fails. With `:check? false` it returns the failed result.

### Errors

A failed operation throws an `ex-info`. `error-data` returns its data, or nil
for an exception from elsewhere.

```clojure
(try
  (gh/exec {:args ["api" "repos/cli/missing"]})
  (catch Exception e
    (select-keys (gh/error-data e) [:kind :http-status])))
;; => {:kind :not-found :http-status 404}
```

| `:kind` | Cause |
|---|---|
| `:unauthenticated` | No login, or GitHub rejected the credentials |
| `:forbidden` | The account lacks permission |
| `:not-found` | No such resource, or the account cannot see it |
| `:no-repository` | `:cwd` does not identify a GitHub repository |
| `:invalid-request` | GitHub rejected the values |
| `:conflict` | The resource is in a conflicting state |
| `:rate-limited`, `:unavailable` | Transient: a limit, the network or a server error |
| `:command-failed` | Any other gh failure |

The remaining kinds are the same as in clj-git: `:invalid-options`,
`:invalid-cwd`, `:program-not-found`, `:timeout` and `:parse-failed`.

GitHub answers 404 for a private resource that the account cannot see, so
`:not-found` can also be a permission problem.

### Credentials

gh does the authentication. Tokens are removed from errors and from the output
of `gh auth` commands, and `exec` refuses `gh auth token`. The output of other
commands is returned unchanged.

### Contracts

`clj-gh.schema` holds Malli schemas as plain data. Public functions refer to
them in `:malli/schema` metadata. The library does not depend on Malli.

## More

- [docs/DESIGN.md](docs/DESIGN.md): API conventions
- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md): layout and checks
- [JOURNAL.md](JOURNAL.md): development history and remaining work
