# Journal

Newest interval first. The remaining work list is at the top.

## Remaining work

Plan for 0.1.0. There are no new features in it.

1. Choose a license, and add it with a changelog.
2. Choose how to publish. Proposal: git tags, and Clojars later.
3. Review of the names, option keys and forms of results of the whole API.
4. Try every operation with `!` on GitHub itself, in a repository made for that
   purpose. This needs the approval of the owner.
5. Find the oldest version of gh that works. Only 2.107 is tested here.
6. Install the tag in an empty project on both runtimes, then publish the release.

## For the owner

- Mutations were never run against GitHub itself. Before a release, try them in a
  repository made for that purpose.
- The remote is `joshrotenberg/clj-gh` on GitHub, since 2026-12-17.
- CI passes on Linux and macOS.
- There is no license file.

## Interval 30: download the assets of a release (2026-12-18)

- Library: clj-gh
- Objective: `release-download!`, which banco needs to upgrade itself.
- Acceptance: assets by tag and glob patterns, or the source archive, go into an
  existing directory relative to `:cwd`. The result lists the files that were
  added. A file that exists is never replaced. Without a tag, patterns or an
  archive are required, as gh requires.
- Implemented: `release-download!`. Its effect is `:write`, because it writes
  files on the local disk, although it changes nothing on GitHub. A failure after
  some files were written lists them in `:downloaded`. `:patterns` with
  `:archive` is `:invalid-options`, as gh refuses the pair.
- Verification: 110 tests with 3078 assertions on Babashka. clj-kondo and cljfmt are clean.
- Open problems: the result comes from comparing the directory before and after,
  so a file that another program adds at the same time is listed too.
- Commit: pull request.
- Next: the rest of the coverage plan, after banco's next needs.

## Interval 29: what banco needs from GitHub (2026-12-18)

- Library: clj-gh
- Objective: the operations that banco, the first consumer, asked for: the
  files and closing issues of a pull request, reviews with comments on lines,
  logs of workflow runs, running them again or cancelling them, and auto-merge.
- Acceptance: `pr-view` returns `:files` and `:closing-issues`. `pr-review!`
  sends `:comments` with the review, and refuses a `:start-line` that is not
  before `:line`. `run-log` returns gh's text. `run-rerun!` takes a run or a job,
  all of it or only what failed. `run-cancel!`. `pr-auto-merge!` turns auto-merge
  on with a method and an expected head, or off.
- Implemented: the fields, `ReviewComment`, `run-log`, `run-rerun!`,
  `run-cancel!` and `pr-auto-merge!`, which reads the id of the pull request and
  sends a GraphQL mutation. All new writes are `:write`.
- Verification: 109 tests with 3019 assertions on Babashka. clj-kondo and cljfmt
  are clean. The new mutations are tested with the fake gh only.
- Open problems: gh reads at most 100 files and closing issues in `pr-view`.
- Commit: pull request.
- Next: release download, then the rest of the coverage plan.

## Interval 28: follow-ups from the review of the P0 changes (2026-12-17)

- Library: clj-gh
- Objective: the three follow-ups of the independent review of pull request 11.
- Acceptance: a header value of 4 to 7 characters is removed from arguments,
  stderr and error data where it is a whole word. `exec` removes token and header
  values of 8 characters or more from `:out` of every command, and keeps shorter
  ones, which can be data such as `X-Format: json`. A nested object before
  `pageInfo` does not hide it.
- Implemented: `redact/redact-known`, shorter header secrets, and a test for
  `parse/page-infos`. The parser needed no change: gh's own `findEndCursor` also
  forgets the context when an object closes, and the next `"pageInfo": {` sets it
  again.
- Verification: 105 tests with 2792 assertions on Babashka. clj-kondo and cljfmt
  are clean.
- Open problems: a short header value glued to other letters or digits, as after
  `%20`, is not removed.
- Commit: pull request.
- Next: step 2 of the coverage plan, the rest of the issue, pull request, release
  and label commands.

## Interval 27: effect metadata (2026-12-17)

- Library: clj-gh
- Objective: a caller can tell reads from writes without trusting names.
  Finding P0-2 of the review of 2026-12-17.
- Acceptance: every public var has `:clj-gh/effect`. Only names with `!` are
  `:write`. `exec` is `:unknown` and never `:read`.
- Implemented: the metadata, a test over all public vars, and notes in the README
  and `docs/DESIGN.md` on broad operations and options that reach the machine.
- Verification: 100 tests with 2770 assertions on Babashka. clj-kondo and cljfmt are clean.
- Open problems: clj-git should get the same metadata, because the conventions
  match. Its own thread owns that change.
- Commit: pull request.
- Next: the plan for wider gh coverage.

## Interval 26: credentials in headers and arguments (2026-12-17)

- Library: clj-gh
- Objective: a credential that a caller passes in a request header does not come
  back in error data or `exec` results. Finding P0-3 of the review of 2026-12-17.
- Acceptance: canaries in a custom header, an authorization header, the
  environment, an error message and a response body are absent from error data.
  `exec` returns them in neither `:args` nor `:err`. `gh config get oauth_token`
  does not run.
- Implemented: `redact/header-secrets`, `redact/redact-args`, the refusal of
  `config get` of a token, and redaction of `exec` arguments and stderr.
- Verification: 99 tests with 2672 assertions on Babashka. clj-kondo and cljfmt are clean.
- Open problems: a gh alias that prints a token is still not detected. A
  credential in an argument other than a header is only removed when it has the
  format of a GitHub token.
- Commit: pull request.
- Next: P0-2, effect metadata.

## Interval 25: checks of a known commit (2026-12-17)

- Library: clj-gh
- Objective: `pr-checks` tells failed checks from a failure of gh, and can prove
  which commit the checks belong to. Finding P0-4 of the review of 2026-12-17.
- Acceptance: a failure status is a result only when stderr is empty and the
  checks have a state that gh reports with that status (1 for failed or cancelled,
  8 for pending). `[]`, JSON with an error on stderr, or a mismatch is an error.
  With `:head-oid`, a head that differs before or after is `:conflict`.
- Implemented: `checks-result?`, `:head-oid` for `pr-checks`.
- Verification: 97 tests with 2651 assertions on Babashka. With the real gh 2.89,
  `releases` in the real tests fails about one run in three. It did so before
  this change too.
- Open problems: newer gh exits with 0 with `--json` whatever the checks are, so
  the failure statuses only matter for older versions.
- Commit: pull request.
- Next: P0-3, credentials in arguments and errors.

## Interval 24: complete GraphQL pagination (2026-12-17)

- Library: clj-gh
- Objective: `graphql-pages` never returns an incomplete list as complete.
  Finding P0-1 of the review of 2026-12-17.
- Acceptance: a query that gh cannot page through, because of a missing cursor
  argument, a `String!` cursor, a field only in a comment or string, or another
  `pageInfo` before the one of the connection, is `:invalid-options`. A last page
  with `hasNextPage` true or without `pageInfo` is `:incomplete`. A page with
  errors is an error. Both keep the pages that were read.
- Implemented: a stricter `args/paginated?`, `parse/page-infos`, which reads the
  response tokens in the order gh does, the error kind `:incomplete` and `:pages`
  in the error data.
- Verification: 95 tests with 2616 assertions on Babashka, and 10 tests with 276
  assertions with the real gh 2.89. The cloud session cannot reach Clojars, so
  the JVM tests and cljfmt through `bb ci` ran only in CI. clj-kondo and the
  cljfmt binary are clean.
- Open problems: none known.
- Commit: pull request.
- Next: P0-4, failed checks against errors in `pr-checks`.

## Interval 23: known limits and the plan for 0.1.0 (2026-12-17)

- Library: both
- Objective: a user can read the limits without the journal.
- Acceptance: the README has the limits that change what a user does, and the work
  that remains is a list in order.
- Implemented: "Known limits" in the README, and the list above.
- Verification: `bb ci` passes locally, 91 tests with 2541 assertions, and 10 tests
  with 276 assertions with the real gh. CI passed for the interval before this one
  on Ubuntu and macOS.
- Open problems: the version of gh on the runners is not printed in the log of CI.
- Commit: pull request.
- Next: the decisions in the list above.

## Interval 22: end of a JVM program (2026-12-17)

- Library: both
- Objective: a JVM program that uses the library can exit at once.
- Acceptance: the delay is measured, and the README says how to avoid it.
- Implemented: a paragraph in the README.
- Found: after one call, a JVM program took 60 seconds to exit, because the
  threads that read the output of the process are agent threads. With
  `(shutdown-agents)` at the end it took less than one second.
- Verification: measured with `clojure -M` before and after. Also, 200 parallel
  calls of `status`, `log` and `branches` of clj-git gave equal results on both
  runtimes, and the libraries compile without reflection warnings. `bb ci` passes.
- Decisions: the library does not stop the threads, because the program can use
  them for other work. `clojure.java.shell` has the same behavior and advice.
- Commit: pull request, from this interval on.
- Next: the plan for 0.1.0.

## Interval 21: language of the user (2026-12-17)

- Library: both
- Objective: results do not depend on the environment of the user.
- Acceptance: `bb ci` passes in a new clone with an empty home directory and only
  the variables of a CI runner. The suites pass with a Turkish locale. A test in
  each library fails without the change.
- Implemented: case conversions use `Locale/ROOT`.
- Found: `str/lower-case` uses the language of the user. In Turkish, the lower
  case of `I` is not `i`, so `CONFLICTING` was not `:conflicting`, and `PUBLIC`
  was not `:public`. Reads that return such a value failed with `:parse-failed`, on
  both runtimes. In clj-git only `config` with a `:key` in upper case was affected.
- Verification: `bb ci` passes on both runtimes. 91 tests with 2541 assertions,
  and 10 tests with 276 assertions with the real gh. All of them also pass with a
  Turkish locale. Before the change that run had 8 failures and 4 errors. The run
  in the clean environment passed before this change.
- Open problems: the clean environment was on macOS, so it does not replace a run
  on Linux.
- Commit: merged to local `main`. Not pushed.
- Next: a last review of both repositories.

## Interval 20: docstrings against requests (2026-12-17)

- Library: clj-gh
- Objective: the docstrings say what gh really does, for claims that a test with
  the real gh can check.
- Acceptance: tests for "the request is sent once" and for the order of lists.
  Docstrings that are wrong are corrected.
- Implemented: two tests, changes in the docstrings, and the correction of the
  first item below.
- Found:
  - gh has a second text for HTTP errors, `non-200 OK status code: 502`, which the
    library did not know. A login that expired, a rate limit and a server error
    were `:command-failed` without `:http-status` for `issue-comment!`, and for
    closing, editing and marking as ready. They have the right kind now, and the
    message does not contain the whole response.
  - gh sends a change once, also after a lost connection, HTTP 403, 429, 502 and
    503.
  - `issue-list` and `pr-list` were documented as newest first. With words in
    `:search` the best match is first, so `:limit` can leave out new ones. The
    docstring now gives `sort:created-desc`, which restores the order.
  - `repo-list` has another order with `:archived?`, `:language`, `:topics` and
    internal visibility.
  - A milestone must be open for `issue-create!`, `pr-create!` and the edits.
  - gh keeps some answers in a cache on disk. The tests with the local server had
    written three entries to the cache of the user, under the dummy token, so they
    did not affect the user's own calls. They are deleted, and the tests now use a
    temporary directory for the cache.
- Verification: `bb ci` passes. 90 tests with 2538 assertions on both runtimes,
  and 10 tests with 276 assertions with gh 2.107.0. The order was also compared
  with real lists of cli/cli, read only.
- Open problems: the limit of 1000 results of a search is from the documentation
  of GitHub, and was not tested.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: a last review of both repositories.

## Interval 19: releases and workflow runs with the real gh (2026-12-17)

- Library: clj-gh
- Objective: the same check as in interval 18 for the other mutations that are gh
  commands, and for text that gh could change on the way.
- Acceptance: tests compare the requests for `release-create!`, `release-edit!` and
  `workflow-run!`, with their options and errors. An empty body clears the text.
  Names with a slash, a space, `%`, `+`, `#` and `☃` stay correct in a path.
- Implemented: four tests. The local server has a thread for each connection now,
  because gh opens connections that it does not use. With one thread,
  `gh release edit` waited for an answer without end.
- Found: no error in the library. gh waited more than three minutes for a server
  that did not answer, so the README now says this at `:timeout-ms`.
- Verification: `bb ci` passes. 90 tests with 2533 assertions on both runtimes,
  and 8 tests with 88 assertions with gh 2.107.0. These passed 40 times in a row.
- Open problems: as in interval 18, the answers are hand-written.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: review of the clj-gh docstrings against the requests that gh sends.

## Interval 18: mutations with the real gh (2026-12-17)

- Library: clj-gh
- Objective: check the requests that the real gh sends for mutations, without
  GitHub.
- Acceptance: tests for issues and pull requests use the installed gh and a local
  server. They need no network and no login, and compare what is sent. They also
  make a later request fail. They are part of `bb ci`.
- Implemented: `server.clj`, an HTTP server on a Unix socket, `real_gh_test.clj`
  and `bb real-gh-test`.
- Found: `gh issue create` assigns people in a second request. When that failed,
  for example for an unknown person, the error was `:not-found` and nothing said
  that the issue existed. Another attempt would make a second issue.
  `issue-create!` now assigns with a second command, and the error data has the
  issue as `:created`. `pr-create!` has the same key. Before, the URL was only in
  `:out`.
- Verification: `bb ci` passes. 90 tests with 2533 assertions on both runtimes,
  and 4 tests with 49 assertions with gh 2.107.0. The two tests for `:created`
  failed before the change. One test failed in some runs, because gh sends the
  changes of one edit at the same time and the test expected an order. After the
  correction 40 runs in a row passed.
- Open problems: the answers of the server are hand-written, so they show what gh
  sends and not what GitHub accepts. `:timeout-ms` applies to each command, so
  `issue-create!` with people can take twice as long. A change of several fields
  with `issue-edit!` or `pr-edit!` is still partly applied after an error, and any of
  the fields can be the one that changed.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: the same tests for releases and workflow runs.

## Interval 17: settings of gh and lost connections (2026-12-17)

- Library: clj-gh
- Objective: errors are correct with any gh settings, and when a connection ends
  early.
- Acceptance: each failure below has a kind that tells the caller what to do. The
  error texts in the tests come from gh 2.107.0, except the two HTTP/2 texts and
  the broken pipe.
- Implemented: more patterns in `error.clj`, and the kind `:unsupported-setting`.
- Found with the real gh, a temporary configuration, a dummy token and a Unix
  socket in place of GitHub:
  - When the connection ended after the request, the kind was `:command-failed`.
    The documentation says to look for the change after `:unavailable`, so a
    caller could create something twice. It is `:unavailable` now.
  - An answer that gh cannot read was `:command-failed`. It is `:parse-failed`.
  - With `prefer_editor_prompt` enabled, `issue-create!` and `pr-create!` always
    fail. The message named a flag that the caller did not use. It now says which
    setting to change, and that nothing was sent.
  - Telemetry logs on stderr do not change the kind or the message.
- Verification: `bb ci` passes on both runtimes. 90 tests with 2532 assertions.
  The library with the real gh gives the new kinds. No request left the machine.
- Open problems: the check with the real gh is not an automated test yet.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: automated tests with the real gh and a local server.

## Interval 16: messages for invalid options (2026-12-17)

- Library: both
- Objective: the error for an invalid option says what is expected, in words.
- Acceptance: no message shows a pattern or a schema for an option. Every pattern
  in an options schema has a text, and a test enforces it. Problems have the text
  as data in `:message`. Malli gives the same text for a pattern. Values are still
  not in the error.
- Implemented: `:error/message` on the patterns, and texts for the other types in
  the checker. Example: `[:repo] must be owner/name or host/owner/name`.
- Checks of results from GitHub use the same texts, so `:parse-failed` errors
  changed too.
- Verification: `bb ci` passes on both runtimes. 89 tests with 2522 assertions.
- Open problems: for an option with alternatives the text repeats "must be".
  Rules between options are still only in docstrings and their own errors.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: review of docstrings.

## Interval 15: README examples (2026-12-17)

- Library: both
- Objective: an example in the README that a reader copies is accepted.
- Acceptance: a test reads every call in the README and checks that the function
  exists and that the options match its contract. Every public function is in the
  README, and links to files have a target.
- Implemented: `readme_test.clj`, and the README changes that it asked for.
- Found: the examples of `pr-review!` and `pr-merge!` had shortened commit ids,
  which the library refuses. Seven functions were not in the README.
- Verification: `bb ci` passes on both runtimes. 88 tests with 2295 assertions.
- Open problems: the results after `;; =>` are not checked, and neither are rules
  between options.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: review of docstrings and error messages.

## Interval 14: both libraries together (2026-12-17)

- Library: both
- Objective: check that data from clj-git is input for clj-gh without conversion
  through JSON or text, in a workflow with changes.
- Acceptance: a plan that is EDN and only reads, and a function that carries it
  out. Tests use real git with a local remote and the fake gh, on both runtimes.
  They verify the commit on the remote and the request to GitHub, a second call,
  a failure of GitHub and a refused push. Neither library gets a dependency on
  the other.
- Implemented: `branch_to_pr.clj` and `bb integration-test`.
- Verification: `bb integration-test` passes on both runtimes, 3 tests with 27
  assertions. `bb ci` passes in both repositories. No pull request was created on
  GitHub.
- Found: `gh pr list --head` also finds branches of forks with the same name, so
  the first version could return a pull request of another person. `push!` with a
  short name fails when a tag has the same name. Both are in the docstrings now,
  and the example handles them.
- Open problems: `bb integration-test` needs both checkouts, so CI does not run it.
- Commit: merged to local `main` in both repositories. Not pushed, because there
  is no remote.
- Next: review of the whole API and the documentation.

## Interval 13: workflow example (2026-12-17)

- Library: clj-gh
- Objective: show that operations compose as data, with a program that people can
  use, and find what is missing when they do.
- Acceptance: one program that only reads, runs as a function on both runtimes and
  from a shell, uses only the public API without `exec` or `api`, and is part of
  `bb ci` with the fake gh.
- Implemented: `pr_blockers.clj` and its tests.
- Verification: `bb ci` passes on both runtimes. 85 tests with 2101 assertions.
  The program also ran for four pull requests of cli/cli. For one of them the
  result was compared with the output of gh, and it was the same.
- Open problems: `pr-checks` reads one pull request, so the program needs a
  request for each one. Four took five seconds. A query with `graphql` can read
  them together. Rules of a branch that GitHub does not report through
  `:review-decision` or the checks are not in the result.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: an example with both libraries.

## Interval 12: damaged output (2026-12-17)

- Library: clj-gh
- Objective: never return data that breaks the contract, and never throw an
  unstructured exception, when the output of gh or GitHub is not as expected.
- Acceptance: for every operation except `exec` and `pr-diff`, which return text,
  one random change in a response gives data that matches the contract or a
  structured error.
- Implemented: one check of each result against its contract in `clj-gh.core`.
  `:problems` in the error names up to five fields, without their values.
  Conversions do not turn values of a wrong type into nil, false or text.
- Verification: `bb ci` passes on both runtimes. 83 tests with 2091 assertions,
  with 300 cases for each kind of damage. Two more runs on Babashka with 3000
  cases passed. With the old code the test failed for 25 of 45 operations.
  `bb live-test`, which only reads, passed against GitHub with 138 assertions.
- Fixed on the way: the test of random options from interval 11 failed in about
  one run of ten, because the options for `graphql-pages` seldom had a query with
  pages.
- Cost: on Babashka the check took 40 ms for 1000 issues with all fields.
- Open problems: a value that GitHub adds to a field with a fixed list, such as
  `:state`, makes the whole result an error. Damage that still matches the
  contract, such as another number, cannot be detected.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: workflow examples for both libraries.

## Interval 11: metadata and random options (2026-12-17)

- Library: both
- Objective: find out whether function metadata can serve documentation,
  validation and discovery, and keep it correct.
- Acceptance: a test finds every public function through its namespace. It fails
  when an option has no documentation, when a documented option does not exist,
  or when a value from the options can be read as a flag.
- Implemented: `metadata_test.clj` and `generate.clj` in the tests, and a
  contract for `error-data`.
- Verification: `bb ci` passes on both runtimes. 80 tests with 1964 assertions.
  The same test in clj-git failed when a protection was removed on purpose.
- Result: the metadata is enough, and a registry is not needed. The README has an
  example.
- Open problems: strings in the test come from a fixed list. Rules between
  options, such as a body for `:comment` reviews, are in docstrings and not in
  schemas.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: random input for the parsers.

## Interval 10: labels, milestones, releases, workflows (2026-12-17)

- Library: clj-gh
- Objective: the last group of mutations in the brief.
- Acceptance: gh and GitHub do not choose a branch, a tag position or a
  repository without a request. A name that is taken has its own error kind. A
  label name cannot change the request path.
- Implemented: `label-create!`, `label-edit!`, `milestone-create!`,
  `milestone-edit!`, `release-create!`, `release-edit!`, `workflow-run!`.
- Verification: `bb ci` passes on both runtimes. 76 tests with 1164 assertions
  against the fake gh. `bb live-test` passes (9 tests) and checks that the real
  gh accepts the flags, with an invalid token and a proxy that refuses
  connections.
- Open problems: no mutation has run against GitHub. The REST responses in the
  tests are written by hand. Files cannot be attached to a release.
- Decisions: see the Mutations section of `docs/DESIGN.md`. Workflow inputs are
  strings, because gh accepts only strings.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: work trees and pull in clj-git. Then the contract review for both.

## Interval 9: pull request mutations (2026-12-17)

- Library: clj-gh
- Objective: create, edit, close, reopen, review and merge pull requests.
- Acceptance: branches, merge method and kind of review are explicit. Nothing is
  pushed, queued or deleted without a request. A review and a merge can be tied
  to a commit. A failure is reported once and not retried.
- Implemented: `pr-create!`, `pr-edit!`, `pr-ready!`, `pr-close!`, `pr-reopen!`,
  `pr-review!`, `pr-merge!`. HTTP 405 is now `:conflict`.
- Verification: `bb ci` passes on both runtimes. 71 tests with 1007 assertions
  against the fake gh. `bb live-test` passes (9 tests) and checks that the real
  gh accepts the flags, with an invalid token and a proxy that refuses
  connections.
- Open problems: no mutation has run against GitHub. The REST responses in the
  tests are written by hand from memory of GitHub's documentation. There are no
  operations for line comments, auto-merge or merge queues.
- Decisions: see the Mutations section of `docs/DESIGN.md`. `:head-oid` is
  optional, but the docstring recommends it.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: work trees, clone, fetch, pull and push in clj-git. Then labels,
  milestones, releases and workflow dispatch here.

## Interval 8: issue mutations (2026-12-17)

- Library: clj-gh
- Objective: create, edit, close and reopen issues, and write comments.
- Acceptance: the repository is explicit. Text cannot become a flag or a list of
  labels. An ambiguous failure is reported and not retried. Closing a closed
  issue is visible in the result. No test changes anything on GitHub.
- Implemented: `issue-create!`, `issue-edit!`, `issue-close!`, `issue-reopen!`,
  `issue-comment!`, `comment-edit!`, and `:database-id` for comments.
- Verification: `bb ci` passes on both runtimes. 65 tests with 834 assertions
  against the fake gh, with output texts from the source of gh 2.107.0.
  `bb live-test` passes (9 tests). It also checks that the real gh accepts the
  flags, with an invalid token and a proxy that refuses connections.
- Open problems: no mutation has run against GitHub, so the results are not
  verified there. `issue-edit!` can be partly applied. The result of closing
  depends on gh's text.
- Decisions: see the Mutations section of `docs/DESIGN.md`. Closing has no option
  for a comment, because gh posts it first and the close can then fail.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: cherry-pick, stash and work trees in clj-git. Then pull request mutations
  here.

## Interval 7: labels, milestones and search (2026-12-17)

- Library: clj-gh
- Objective: complete the inspection operations.
- Acceptance: labels and milestones are complete lists. A query reaches GitHub
  unchanged. Search results say how many matches exist and whether GitHub could
  have missed some. Unexpected JSON is an error.
- Implemented: `label-list`, `milestone-list`, `search-issues`, `search-repos`.
- Verification: `bb ci` passes on both runtimes. 60 tests with 708 assertions.
  `bb live-test` passes (8 tests, read only).
- Open problems: for an HTTP 422, the error message is "Validation Failed". The
  reason is only in `:response`. Items can repeat or be missed when the matches
  change between pages.
- Decisions: no `gh search`, because it changes queries that contain spaces. No
  operations for code and commit search, because `api` covers them.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: branches, tags and merge in clj-git. Then issue mutations here, tested
  only with the fake gh.

## Interval 6: repositories, workflow runs and releases (2026-12-17)

- Library: clj-gh
- Objective: read repositories, workflow runs with jobs, and releases.
- Acceptance: empty repositories, unfinished runs and drafts have nil where
  there is no value. Missing repositories, runs, workflows, releases and owners
  are `:not-found`. No results is an empty vector.
- Implemented: `repo-view`, `repo-list`, `run-list`, `run-view`, `release-list`
  and `release-view`.
- Verification: `bb ci` passes on both runtimes. 54 tests with 610 assertions.
  `bb live-test` passes (7 tests, read only).
- Changed: `:event` in `pr-checks` is a keyword, as in `run-list`.
- Open problems: no operation for run logs; use `exec`. The fixtures for an
  empty repository, a draft release and an unfinished job are written by hand.
- Decisions: releases have no `:fields` option, because the list is small and
  the view is one item.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: init, stage and commit in clj-git. Then labels, milestones and search
  here.

## Fix: URL credentials (2026-12-17)

- A URL password that contains `@` was only partly removed from errors. Found
  while working on clj-git. `bb ci` passes on both runtimes.

## Interval 5: pull requests (2026-12-17)

- Library: clj-gh
- Objective: read pull requests with their reviews, files, diff and checks.
- Acceptance: open, merged and draft pull requests are distinct. Renamed files
  have their original path. All pages of files are read. Failed checks and no
  checks are results, and a missing pull request is an error.
- Implemented: `pr-list`, `pr-view`, `pr-reviews`, `pr-files`, `pr-diff` and
  `pr-checks`.
- Verification: `bb ci` passes on both runtimes. 46 tests with 495 assertions.
  `bb live-test` passes (6 tests, read only). It compares the file count and the
  added lines with the totals of the pull request.
- Open problems: review requests for teams, failed checks and pending checks were
  tested only with fixtures written by hand. Review comments on lines of code
  have no operation yet; use `api-pages`.
- Decisions: files come from the REST API. Failed checks are data.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: remotes, worktrees and configuration in clj-git. Then repositories,
  workflow runs and releases here.

## Interval 4: issues (2026-12-16)

- Library: clj-gh
- Objective: the first normalized resource, and the naming rules for the others.
- Acceptance: requested fields only. Missing values, empty results and missing
  issues are distinct. Label names with commas and quotes work. All comments are
  returned.
- Implemented: `issue-list`, `issue-view`, `issue-comments`, and the field
  tables in `impl/resource.clj`.
- Verification: `bb ci` passes on both runtimes. 38 tests with 391 assertions.
  `bb live-test` passes (5 tests, read only), with 113 comments read from one
  issue.
- Open problems: `issue-view` also answers for a pull request number, as gh
  does. A list does not say whether it was cut off at the limit. gh writes a bot
  as `app/name` in some places and `name` in others.
- Decisions: see the section on normalized resources in `docs/DESIGN.md`.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: show, branches and tags in clj-git. Then pull requests here.

## Interval 3: GraphQL API (2026-12-16)

- Library: clj-gh
- Objective: a general GraphQL call.
- Acceptance: variables of any JSON type. A read cannot run a mutation. Partial
  data is an error and stays available. Errors are classified by GitHub's error
  type. Pagination cannot stop early without an error.
- Implemented: `graphql`, `graphql!`, `graphql-pages`.
- Verification: `bb ci` passes on both runtimes. 31 tests with 301 assertions.
  `bb live-test` passes (4 tests, read only). `graphql!` was only tested with
  the fake gh.
- Open problems: `graphql-pages` has no page limit. A fragment named `mutation`
  makes `graphql` refuse a document that only reads.
- Decisions: see the GraphQL section of `docs/DESIGN.md`.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: diff, diff statistics and changed files in clj-git. Then issues here,
  with the naming rules for normalized fields.

## Interval 2: REST API (2026-12-16)

- Library: clj-gh
- Objective: a general REST call, as the base for operations that gh has no
  JSON command for.
- Acceptance: status, headers and body as data. Reads cannot send another
  method. Values cannot become flags, headers or query parameters. Errors carry
  GitHub's response without credentials. A failed mutation is sent once.
- Implemented: `api`, `api!`, `api-pages`.
- Fixed: NUL characters in arguments were reported as a missing program. A `$`
  in a host pattern accepted a trailing newline. JSON arrays were parsed lazily,
  so malformed output could throw outside the parser. Hints that gh prints on
  stderr could replace the reason in an error message.
- Verification: `bb ci` passes on both runtimes. 24 tests with 224 assertions.
  `bb live-test` passes (3 tests, read only). `api!` was only tested with the
  fake gh.
- Open problems: `api-pages` has no page limit, because gh has none.
- Decisions: native data has string keys. See `docs/DESIGN.md`.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: current branch, revisions and log in clj-git. Then GraphQL here.

## Interval 1: foundation (2026-12-16)

- Library: clj-gh
- Objective: the same foundation as clj-git, with credential protection.
- Implemented: `exec`, `auth-status`, `error-data`, `clj-gh.schema`, error
  classification, redaction, a fake gh for tests, opt-in live tests, CI
  configuration and documentation.
- Verification: `bb ci` passes. Format and lint are clean. 15 tests with 108
  assertions pass on Babashka 1.13.231 and on JVM Clojure 1.12.5 with Java 21.
  `bb live-test` passes with gh 2.107.0 (2 tests, 3 assertions, read only).
- Open problems: the minimum gh version is unknown. `auth status --json` is a
  recent addition. A gh alias that prints a token is not detected by `exec`.
- Decisions: recorded in `docs/DESIGN.md`. `exec` returns output unchanged
  except for `gh auth` commands.
- Commit: merged to local `main`. Not pushed, because there is no remote.
- Next: `status` in clj-git, then `api` here.
