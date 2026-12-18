# Design

clj-gh follows the conventions of clj-git, described in that project's
`docs/DESIGN.md`: one options map, closed option schemas, EDN results,
exceptions with structured data, `!` for effects and `?` for booleans. `nil`
means no value, a missing key means not requested, and an empty collection
means no items. This page covers what is specific to GitHub. Change shared
conventions in both projects.

## Processes

- gh runs with prompts, color, spinners and update notices off, and with empty
  standard input unless an operation sends something. It cannot wait for a
  person.
- Inherited `GH_DEBUG`, `DEBUG`, `GH_FORCE_TTY` and `CLICOLOR_FORCE` are
  removed, because they add logs or formatting to the output.
- With an explicit `:cwd`, inherited `GH_REPO` and `GIT_DIR` style variables
  are removed, because they would take priority over it.
- Authentication variables such as `GH_TOKEN` and `GH_HOST` pass through.
- Option values use the `--flag=value` form, so a value that starts with `-`
  cannot become a flag.

## Errors

- Exit status 4 means that gh has no credentials. Other failures are
  classified by the text on stderr and then by the HTTP status in it. GraphQL
  reports failures with status 200, so the text is needed.
- `:http-status` is present when gh reported one.
- `:rate-limited` and `:unavailable` are transient conditions. For an operation
  that changes something, they do not say whether the change happened.
- A connection that ends early is `:unavailable`. An answer that gh cannot read
  is `:parse-failed`.
- With `prefer_editor_prompt` enabled, gh creates no issue or pull request without
  a terminal. No flag or variable changes that, and the library does not change
  the user's settings. The error is `:unsupported-setting`.

## Credentials

- Known token values from the environment, values of request headers,
  strings in GitHub's token formats, authorization headers and URL credentials
  are removed from all error data.
- Every request header can hold a credential, except `Accept`, `Content-Type`
  and `X-GitHub-Api-Version`. Their values are replaced in arguments that the
  library returns, whatever their length. Values of 4 characters or more are
  also removed from error data and stderr of the same call. Values shorter
  than 8 characters only where they are a whole word, so one glued to other
  letters or digits, as after `%20`, stays.
- The same applies to the output of `gh auth` commands, and to the arguments
  and stderr of `exec`. Commands that exist to print a credential are refused:
  `gh auth token`, `gh auth git-credential` and `gh config get` of a token.
- In the output of other commands only the known values of 8 characters or
  more are removed: tokens from the environment and request headers of the
  call. Shorter values can be harmless data, such as `X-Format: json`. Patterns are not
  applied there, because silent edits to issue text or file content would be
  wrong data.
- Credentials belong in gh's own login or in `GH_TOKEN`, not in arguments.
- `auth-status` copies known keys only.

## JSON

Cheshire parses JSON because Babashka includes it.

Native GitHub data keeps string keys. Some objects use file names or other free
text as keys, and keywords made from those do not survive a round trip through
EDN. Normalized results use keywords, so the type of the keys tells the two
apart.

## Normalized resources

Operations such as `issue-list` use gh's `--json` flag and convert the result.

- Field names are gh's names in kebab case. Boolean fields drop `is` and end in
  `?`, so `isPinned` is `:pinned?`.
- Where gh has an object and only its name matters, the value is the name, as in
  `:default-branch`, `:parent` and `:primary-language`.
- Fixed values such as `NOT_PLANNED` become keywords such as `:not-planned`.
  Names that people choose, such as labels, stay strings.
- gh prints an empty string for some missing values. The result has nil.
- `:fields` decides the keys of the result. A field that was not requested is
  absent, and one that GitHub has no value for is nil.
- A result never has fewer fields than requested. Missing JSON is a
  `:parse-failed` error.
- `pr-files` uses the REST API, because `gh pr view --json files` has no original
  path for renamed files. Its status names are those of clj-git.
- `gh pr checks` fails when there are no checks. `pr-checks` returns an empty
  vector.
- `label-list` and `milestone-list` read every page of the REST API, so they have
  no limit.
- Searches use the REST API. `gh search` adds quotes to a query with spaces,
  which changes its meaning, and does not report the total count.
- Defaults that limit a result, such as 30 items, are gh's own.
- A table in `impl/resource.clj` defines the fields of each resource. A test
  compares it with the schema.

## Mutations

- `:repo` is required. In a clone of a fork, gh can choose the repository that it
  was forked from.
- The operations use gh's own commands, so that an unknown label is an error. The
  REST API would create it.
- Reviews and merges use the REST API. `gh pr merge` can put a pull request in a
  merge queue without output that says so, and neither command returns the
  result as data.
- `pr-create!` needs `:head` and `:base`, because gh would otherwise push the
  current branch or take the base from the git configuration.
- `pr-merge!` needs `:method`. It does not delete the branch.
- `release-create!` needs `:target` or a tag that exists. GitHub would otherwise
  create the tag on the default branch.
- `workflow-run!` needs `:ref`. gh would otherwise use the default branch.
- GitHub reports a name that is taken with status 422. The error is `:conflict`.
- There are no operations that delete something. `api!` can do that.
- Text such as a body goes to standard input.
- An operation can need more than one request. When the issue or pull request
  exists and a later step fails, the error data has it as `:created`.
- gh assigns people after it creates an issue, and its error does not say that the
  issue exists. `issue-create!` therefore assigns with a second command.
- Nothing is retried. After `:timeout`, `:unavailable` or `:parse-failed`, the
  change can exist. Look at GitHub before another attempt.
- GitHub numbers issues and pull requests together, and gh accepts both. An issue
  operation with the number of a pull request changes the pull request.

## REST

- `api` can only send GET. `api!` sends the other methods, and the method is
  required. gh itself changes GET to POST when a request has fields.
- Query parameters and the request body are separate options. The body goes
  through standard input.
- A body is parsed only when its content type is `application/json`. Raw file
  content has another type and stays a string.
- Requests are sent once. Nothing is retried.

## GraphQL

- Every GraphQL request is a POST, so the method does not show whether it
  changes something. `graphql` finds mutations in the document and refuses them.
- Partial data is an error. A caller that returned it could take a missing part
  for a null.
- GitHub reports GraphQL errors with status 200. They are classified by their
  `type`. Errors without a type are problems with the query, which makes them
  `:invalid-request`.
- `graphql-pages` refuses a query without the parts that gh needs for the next
  page, because gh would return the first page only and report success. The
  check ignores comments and strings, and requires that the first `pageInfo` of
  the document belongs to the connection with `after: $endCursor`, because gh
  follows the first one in the response.
- gh also stops without an error when `hasNextPage` is true and `endCursor` is
  null. `graphql-pages` reads the response as gh does and throws `:incomplete`
  unless the last page has `hasNextPage` false. An incomplete list must never
  look complete.
- gh cannot combine pagination with a request body, so variables there are
  scalars. Strings use `--raw-field`. `--field` would read a file for a value
  that starts with `@`.

## Contracts

- The result of an operation is checked against its contract before it is
  returned. A mismatch is `:parse-failed`, with the fields in `:problems`.
  Conversions do not check types, and pass on a value that they do not expect.
- A contract lists the values of a field, such as `:state`, only where they are
  few and stable. A new value from GitHub is an error there. Use `:fields` to
  leave the field out, or `api`.
- Each of the `:problems` has the field in `:path`, what is expected in `:message`,
  and the schema in `:expected`. It does not have the value.
- A pattern in a schema has its text in `:error/message`, which Malli also uses. A
  test fails for a pattern without one.
- Schemas are Malli syntax in plain data, without a dependency on Malli. Public
  functions refer to them in `:malli/schema` metadata.
- A test goes through all public functions and compares the docstring with the
  schema. Another test calls each one with random valid options, and checks that
  no value can be read as a flag.
- `:clj-gh/effect` metadata is `:read`, `:write`, `:unknown` or `:none`. Every
  name that ends in `!` is `:write`, and only those. `exec` is `:unknown`,
  because it runs any gh command. A test checks this for every public var.
  `:write` covers the local disk too: `release-download!` changes nothing on
  GitHub, but it writes files where `:dir` says.
- The library is not a sandbox. `api!` and `graphql!` have the authority of the
  account, and `:program`, `:env`, `:cwd`, `:headers` and `:in` reach the machine
  or the request directly. A caller that exposes operations to someone else
  chooses which functions and options to allow.
- The metadata is enough for documentation, validation and a list of operations.
  Descriptions of single options are only in the docstrings. They are not copied
  to the schemas, because there would be two texts to maintain.
