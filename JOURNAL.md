# Journal

Newest interval first. The remaining work list is at the top.

## Remaining work

1. Inspection: GraphQL invocation with pagination, repositories,
   issues and comments, pull requests and reviews, diffs and changed files,
   checks and workflow runs, labels, milestones, releases, search.
2. Mutations: issues, comments, labels, assignments, pull requests, reviews,
   merges, milestones, releases, workflow dispatch.
3. Contract review: generative tests for parsers and output contracts,
   capability metadata, workflow examples.

## For the owner

- No remote is configured. CI has not run on GitHub.
- There is no license file.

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
