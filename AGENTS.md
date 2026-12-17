# Working on clj-gh

Read [JOURNAL.md](JOURNAL.md) for the current state and the next task, then
[docs/DESIGN.md](docs/DESIGN.md) and [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).

- Work on a branch. Do not commit to `main`.
- `bb ci` must pass before a merge.
- The conventions in `docs/DESIGN.md` also match clj-git. Change both.
- Keep the library general. It has no knowledge of agents, MCP or registries.
- Do not create or publish a remote repository without the owner's approval.
- Never run a command that changes GitHub to test the library.
