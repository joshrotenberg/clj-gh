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

## Credentials

- Known token values from the environment, strings in GitHub's token formats,
  authorization headers and URL credentials are removed from all error data.
- The same applies to the output of `gh auth` commands. Commands that exist to
  print a credential are refused.
- The output of other commands is not changed, because silent edits to issue
  text or file content would be wrong data.
- `auth-status` copies known keys only.

## JSON

Cheshire parses JSON because Babashka includes it.

Native GitHub data keeps string keys. Some objects use file names or other free
text as keys, and keywords made from those do not survive a round trip through
EDN. Normalized results use keywords, so the type of the keys tells the two
apart.

## REST

- `api` can only send GET. `api!` sends the other methods, and the method is
  required. gh itself changes GET to POST when a request has fields.
- Query parameters and the request body are separate options. The body goes
  through standard input.
- A body is parsed only when its content type is `application/json`. Raw file
  content has another type and stays a string.
- Requests are sent once. Nothing is retried.
