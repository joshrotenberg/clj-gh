# clj-gh

GitHub as data, for Babashka and JVM Clojure. clj-gh runs the `gh` command and
returns plain Clojure maps, vectors and strings.

Status: in development. The API can change. No version is published.

## Requirements

- GitHub CLI. Tested with 2.107.
- Babashka, or JVM Clojure 1.12 with Java 21 (the versions CI covers)

The dependencies are `babashka.process` and Cheshire. Babashka includes both.

On the JVM, call `(shutdown-agents)` at the end of a program. Without it, the JVM
exits about 60 seconds after the last call, because `babashka.process` reads the
output on Clojure's agent threads. Babashka exits at once.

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

### Issues

```clojure
(gh/issue-list {:repo "cli/cli" :labels ["bug"] :limit 1
                :fields [:number :title :state :author]})
;; => [{:number 9789
;;      :title "`gh auth login --with-token` hangs"
;;      :state :open
;;      :author {:login "octocat" :name "Octo Cat" :bot? false}}]

(gh/issue-view {:repo "cli/cli" :number 9789})

(gh/issue-comments {:repo "cli/cli" :number 326})
;; => [{:id "IC_..." :database-id 585 :url "..." :author {:login "octocat"}
;;      :author-association :none :body "..." :created-at "2020-02-12T..."} ...]
```

Without `:repo`, gh uses the repository in `:cwd`. `:fields` selects what to
return. For GitHub's own data, use `api` or `graphql`.

Changes end in `!` and always need `:repo`:

```clojure
(gh/issue-create! {:repo "me/app" :title "Crash on start" :body "Steps..."
                   :labels ["bug"] :assignees ["@me"]})
;; => {:number 12 :url "https://github.com/me/app/issues/12"}

(gh/issue-edit! {:repo "me/app" :number 12 :add-labels ["confirmed"] :milestone "v1"})
(gh/issue-comment! {:repo "me/app" :number 12 :body "Fixed in v1."})
;; => {:database-id 345 :url "https://github.com/me/app/issues/12#issuecomment-345"}

(gh/comment-edit! {:repo "me/app" :comment-id 345 :body "Fixed in v1.0.1."})
(gh/issue-close! {:repo "me/app" :number 12 :reason :completed})
;; => {:changed? true}
(gh/issue-reopen! {:repo "me/app" :number 12})
```

### Pull requests

```clojure
(gh/pr-list {:repo "cli/cli" :state :merged :base "trunk" :limit 10})
(gh/pr-view {:repo "cli/cli" :number 1 :fields [:title :state :mergeable]})
(gh/pr-reviews {:repo "cli/cli" :number 1})

(gh/pr-files {:repo "cli/cli" :number 1})
;; => [{:path "command/pr.go" :status :modified :additions 82 :deletions 0} ...]

(gh/pr-diff {:repo "cli/cli" :number 1})
;; => "diff --git a/command/pr.go b/command/pr.go\n..."

(gh/pr-checks {:repo "cli/cli" :number 15365})
;; => [{:name "build" :workflow "CI" :bucket :pass :state :success ...} ...]
```

Failed checks are part of the result, not an error. An empty vector means that
there are no checks, not that they passed. With `:head-oid`, `pr-checks` reads the
head before and after the checks and throws `:conflict` when it is another commit:

```clojure
(gh/pr-checks {:repo "me/app" :number 13 :required? true
               :head-oid "9fceb02d0ae598e95dc970b74767f19372d61af8"})
```

`issue-comments` also reads the conversation of a pull request, and
`issue-comment!` adds to it. `pr-view` can also return `:files` and
`:closing-issues`, the issues that the pull request closes.

```clojure
(gh/pr-create! {:repo "me/app" :head "fix-crash" :base "main" :title "Fix the crash"
                :body "Closes #12." :draft? true :reviewers ["octocat"]})
;; => {:number 13 :url "https://github.com/me/app/pull/13"}

(gh/pr-edit! {:repo "me/app" :number 13 :add-labels ["bug"]})
(gh/pr-ready! {:repo "me/app" :number 13})
;; => {:changed? true}

(gh/pr-review! {:repo "me/app" :number 13 :event :approve
                :commit-oid "9fceb02d0ae598e95dc970b74767f19372d61af8"})
;; => {:database-id 80 :state :approved :commit-oid "9fceb02..." ...}

(gh/pr-review! {:repo "me/app" :number 13 :event :comment :body "Two notes."
                :commit-oid "9fceb02d0ae598e95dc970b74767f19372d61af8"
                :comments [{:path "src/app.clj" :line 12 :body "Off by one?"}
                           {:path "src/db.clj" :start-line 3 :line 8 :body "Unused."}]})

(gh/pr-merge! {:repo "me/app" :number 13 :method :squash
               :head-oid "9fceb02d0ae598e95dc970b74767f19372d61af8"})
;; => {:oid "..."}

(gh/pr-auto-merge! {:repo "me/app" :number 13 :method :squash
                    :head-oid "9fceb02d0ae598e95dc970b74767f19372d61af8"})
;; => {:enabled? true :method :squash}

(gh/pr-close! {:repo "me/app" :number 13})   ; without merging
(gh/pr-reopen! {:repo "me/app" :number 13})
```

`pr-create!` does not push: the branch has to be on GitHub. `pr-merge!` merges now
or throws `:conflict`. `pr-auto-merge!` lets GitHub merge once the requirements
are met, and `:disable? true` turns that off. With `:head-oid` it refuses a commit that you did not see. Both
ids are full ids, such as `:head-ref-oid` of `pr-view`.

### Repositories, workflow runs and releases

```clojure
(gh/repo-view {:repo "cli/cli" :fields [:default-branch :license :topics]})
;; => {:default-branch "trunk"
;;     :license {:key "mit" :name "MIT License"}
;;     :topics ["github-api-v4" "cli" "git" "golang"]}

(gh/repo-list {:owner "cli" :archived? false :limit 50})

(gh/run-list {:repo "cli/cli" :workflow "lint.yml" :status :failure :limit 5})
(gh/run-view {:repo "cli/cli" :run-id 49898620894})   ; with :jobs and steps
(gh/run-log {:repo "cli/cli" :run-id 49898620894 :failed? true})   ; text

(gh/release-list {:repo "cli/cli" :prereleases? false})
(gh/release-view {:repo "cli/cli" :tag "v2.108.0"})  ; with :body and :assets
```

Without `:tag`, `release-view` reads the latest release. `release-download!` writes
assets into an existing directory and returns the files it added. It changes the
local disk, not GitHub, so it is `:write`:

```clojure
(gh/release-download! {:repo "cli/cli" :tag "v2.108.0" :dir "/tmp/gh"
                      :patterns ["*_linux_amd64.tar.gz"]})
;; => [{:name "gh_2.108.0_linux_amd64.tar.gz" :path "/tmp/gh/gh_2.108.0_linux_amd64.tar.gz"}]
```

It never replaces a file that is already there.

```clojure
(gh/release-create! {:repo "me/app" :tag "v1.0" :target "main" :name "1.0"
                     :generate-notes? true :draft? true})
;; => {:tag-name "v1.0" :url "https://github.com/me/app/releases/tag/..."}
(gh/release-edit! {:repo "me/app" :tag "v1.0" :draft? false})   ; publish it

(gh/workflow-run! {:repo "me/app" :workflow "deploy.yml" :ref "main"
                   :inputs {"environment" "staging"}})
;; => {:run-id 99 :url "https://github.com/me/app/actions/runs/99"}

(gh/run-rerun! {:repo "me/app" :run-id 99 :failed? true})   ; or :job-id
;; => {:accepted? true}
(gh/run-cancel! {:repo "me/app" :run-id 99})
```

Without `:target`, `release-create!` needs a tag that is on GitHub.

### Labels, milestones and search

```clojure
(gh/label-list {:repo "cli/cli"})
(gh/milestone-list {:repo "microsoft/vscode" :state :all})

(gh/search-issues {:query "repo:cli/cli is:issue label:\"help wanted\" hang"})
;; => {:total-count 2 :incomplete? false
;;     :items [{:repo "cli/cli" :number 9789 :pull-request? false :state :open ...} ...]}

(gh/search-repos {:query "topic:babashka" :sort :stars :limit 10})
```

```clojure
(gh/label-create! {:repo "me/app" :name "bug" :color "d73a4a"})
(gh/label-edit! {:repo "me/app" :name "bug" :new-name "defect"})

(gh/milestone-create! {:repo "me/app" :title "v1" :due-on "2026-12-31T12:00:00Z"})
;; => {:number 3 :title "v1" :state :open ...}
(gh/milestone-edit! {:repo "me/app" :number 3 :state :closed})
```

`search-issues` also finds pull requests. For code and commits, use `api` with
`search/code` and `search/commits`.

### Common options

Every operation takes one map. These options are common to all of them:

| Option | Meaning | Default |
|---|---|---|
| `:cwd` | Directory to run in | The directory of this process |
| `:env` | Environment variables to add | None |
| `:program` | gh executable | `"gh"` |
| `:timeout-ms` | Stop gh after this long | No limit. gh itself can wait for minutes when a server does not answer |

### REST API

```clojure
(gh/api {:path "repos/cli/cli/issues" :query {:state :open :per_page 10}})
;; => {:status 200
;;     :headers {"content-type" "application/json; charset=utf-8" ...}
;;     :body [{"number" 42 "title" "..." ...} ...]}
```

`:body` is GitHub's own JSON with string keys. `api` only reads. `api!` changes
something and requires a `:method`:

```clojure
(gh/api! {:method :patch
          :path "repos/me/app/milestones/3"
          :body {:state "closed"}})
```

`api-pages` reads every page and returns a vector of bodies. Use `mapcat` to
join them:

```clojure
(->> (gh/api-pages {:path "repos/cli/cli/labels" :query {:per_page 100}})
     (mapcat identity)
     (map #(get % "name")))
```

### GraphQL API

```clojure
(gh/graphql {:query "query($n: Int!) {
                       repository(owner: \"cli\", name: \"cli\") {
                         pullRequest(number: $n) {title}}}"
             :variables {:n 1}})
;; => {"repository" {"pullRequest" {"title" "interactive pr list"}}}
```

`graphql` refuses a document that defines a mutation. `graphql!` accepts it.

`graphql-pages` reads every page of a connection and returns a vector. The query
must declare `$endCursor: String`, use it as `after`, and select
`pageInfo {hasNextPage endCursor}` in that connection. gh follows the first
`pageInfo` of the response, so no other `pageInfo` can come before it.

gh stops without an error when a page has `hasNextPage` true and no `endCursor`.
`graphql-pages` checks that the last page has `hasNextPage` false, and throws
`:incomplete` when it does not. A page with errors throws too. In both cases
`:pages` of the error data holds the responses that were read.

### Any gh command

`exec` runs a command that the library does not cover. Arguments are a vector
and no shell is involved.

```clojure
(gh/exec {:args ["extension" "list"]})
;; => {:args ["extension" "list"] :exit 0 :out "..." :err ""}
```

It throws when gh fails. With `:check? false` it returns the failed result.

### Errors

A failed operation throws an `ex-info`. `error-data` returns its data, or nil
for an exception from elsewhere.

```clojure
(try
  (gh/api {:path "repos/cli/missing"})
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
| `:conflict` | The state of the resource does not allow it |
| `:rate-limited`, `:unavailable` | Transient: a limit, the network or a server error |
| `:incomplete` | `graphql-pages` stopped before the last page |
| `:unsupported-setting` | A setting of gh, `prefer_editor_prompt`, stops `issue-create!` and `pr-create!` |
| `:command-failed` | Any other gh failure |

The remaining kinds are the same as in clj-git: `:invalid-options`,
`:invalid-cwd`, `:program-not-found`, `:timeout` and `:parse-failed`.

An error from a REST or GraphQL call also has `:response`, with GitHub's status,
headers and body. A GraphQL response can hold data and errors together. That is
an error too, and the partial data is in the response.

When `issue-create!` or `pr-create!` fails after the issue or pull request exists,
for example because a person does not exist, the error has its `:number` and `:url`
as `:created`. Change that one. Another attempt would make a second issue.

GitHub answers 404 for a private resource that the account cannot see, so
`:not-found` can also be a permission problem.

### Credentials

gh does the authentication. Tokens, and the values of request headers other
than `Accept`, `Content-Type` and `X-GitHub-Api-Version`, are removed from errors,
from the output of `gh auth` commands, and from the arguments and stderr of
`exec`. `exec` refuses `gh auth token` and `gh config get` of a token. The output
of other commands only loses token and header values of 8 characters or more.

### Contracts

`clj-gh.schema` holds Malli schemas as plain data. Public functions refer to
them in `:malli/schema` metadata. The library does not depend on Malli.
`:clj-gh/effect` metadata says what a function does: `:read`, `:write`,
`:unknown` for `exec`, which runs any gh command, or `:none`.
This is enough to list the operations with their options, without a registry:

```clojure
(for [[sym v] (ns-publics 'clj-gh.core)]
  {:name sym
   :effect (:clj-gh/effect (meta v))
   :doc (:doc (meta v))
   :contract (:malli/schema (meta v))})
```

Decide from `:effect`, not from the name. `api!` and `graphql!` can make any
change that the account may make. The common options `:program`, `:env` and
`:cwd` choose what runs on your machine, so a program that takes options from
someone else should not pass these on.

## Known limits

- The operations that change something are tested with the real gh and a local
  server, and not yet with GitHub itself.
- After `:timeout`, `:parse-failed` or `:unavailable`, an operation with `!` can
  have made its change. Read the state before you try again.
- `issue-edit!` and `pr-edit!` send several requests. After an error, any part of
  the changes can be done.
- A list does not say when `:limit` cut it off. When the result has `:limit` items,
  there can be more. `api-pages` and `graphql-pages` have no limit.
- `:timeout-ms` applies to each gh command. `issue-create!` with assignees runs two.
- When GitHub adds a new value to a field such as a state, a read with that field
  throws `:parse-failed`. Leave the field out with `:fields`, or use `api`.
- There are no operations for uploading files of releases, merge queues or
  deletions.
  `api!` and `exec` can do these.
- `:files` and `:closing-issues` of `pr-view` hold at most 100 items.

## Examples

Programs in `examples` that combine several operations. Each one is a function
that returns data, and also runs from a shell in the directory of clj-gh:

- [pr_blockers.clj](examples/pr_blockers.clj) reports what each open pull request
  waits for, such as a review or failed checks. It only reads:
  `bb examples/pr_blockers.clj cli/cli 5`
- [branch_to_pr.clj](examples/branch_to_pr.clj) uses clj-git and clj-gh. It makes
  a plan for a pull request from the commits of a branch, as data to read and
  edit, and a second function carries it out. From a shell it only prints the
  plan: `bb -cp src:../clj-git/src examples/branch_to_pr.clj /work/app me/app`

## More

- [docs/DESIGN.md](docs/DESIGN.md): API conventions
- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md): layout and checks
- [JOURNAL.md](JOURNAL.md): development history and remaining work
