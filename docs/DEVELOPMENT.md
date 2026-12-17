# Development

Needs `bb`, the Clojure CLI and `clj-kondo` on the path.

```bash
bb ci
```

This runs every check. The parts are `bb fmt-check`, `bb lint`, `bb test`
(Babashka), `bb real-gh-test` and `bb jvm-test`. `bb fmt` formats the sources.

## Layout

| Path | Content |
|---|---|
| `src/clj_gh/core.clj` | Public API |
| `src/clj_gh/schema.clj` | Contracts as data |
| `src/clj_gh/impl/process.clj` | Process execution |
| `src/clj_gh/impl/error.clj` | Error construction and classification |
| `src/clj_gh/impl/check.clj` | Option checking |
| `src/clj_gh/impl/args.clj` | Pure argument construction |
| `src/clj_gh/impl/parse.clj` | Pure parsers |
| `src/clj_gh/impl/resource.clj` | Field names and values of resources |
| `src/clj_gh/impl/redact.clj` | Credential removal |
| `examples` | Programs that use the library, run by `examples_test.clj` |
| `test/clj_gh/fake.clj` | Stand-in for the gh executable |
| `test/clj_gh/contract.clj` | Assertions for results and errors |
| `real/clj_gh/server.clj` | Local server in place of GitHub, for the real gh |
| `real/clj_gh/real_gh_test.clj` | Mutations with the real gh |
| `integration/clj_gh` | Tests of the example that also uses clj-git |
| `live/clj_gh/live_test.clj` | Opt-in checks against GitHub |

## Tests

Tests use a fake gh, a shell script that returns prepared responses and records
its arguments, input and environment. They need no network and no login. Copy
response text from a real gh and name the version.

`bb real-gh-test` runs mutations with the installed gh. A temporary configuration
with `http_unix_socket` sends all its requests to a local server, with a dummy
token. These tests also need no network and no login. They show which requests gh
makes, and what happens when one of them fails. A new version of gh can need
another answer in the server. The error is then `No answer for` and a name.

`bb live-test` reads from GitHub with your own login. It is not part of
`bb ci`. Live tests must not create, change or delete anything.

`bb integration-test` runs the example that also uses clj-git, with temporary
repositories and the fake gh, on both runtimes. It needs a checkout of clj-git
next to this one, so it is not part of `bb ci`. Neither library depends on the
other.

JVM Clojure imports `java.lang` into every namespace and Babashka does not
report the conflict, so run both suites.

## Workflow

Work on a branch with conventional commit messages. `bb ci` must pass before a
merge to `main`. Record the change in [JOURNAL.md](../JOURNAL.md).
