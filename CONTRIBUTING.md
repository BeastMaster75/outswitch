# Contributing to outswitch

Thanks for helping. outswitch controls a phone's Device Owner policy, so a bug can lock someone out of their
own phone. Read [docs/principles.md](docs/principles.md) and [docs/architecture.md](docs/architecture.md) first;
most review comments come back to those.

Security problems: do **not** open a public issue. Follow [SECURITY.md](SECURITY.md).

## Making a change

1. For anything beyond a small fix, open an issue first (bug or feature form).
2. Fork, then branch from `main`: `<type>/<short-name>` (`feat`, `fix`, `docs`, `test`, `refactor` or `chore`).
3. Bug fixes start with a test that fails without the fix.
4. Keep the change focused. Update `docs/` in the same PR when behaviour changes.
5. Run `scripts/gates.sh`. Fix what it reports; do not disable a check.
6. Open a pull request using the template, with `Closes #n` for its issue. Say which on-device checks you ran and which you could not.

Commit messages are imperative ("Reject stale timestamps"). Every pull request needs the `gates` check
and the maintainer's approval. An automated Claude review comments on it, and CodeRabbit reviews it when asked
with `@coderabbitai review` (automatically once the repository has 10 stars). Pull requests are squash-merged.

## Larger changes

Changes to enforcement, the wire protocol or the policy schema (as well as roadmap milestones) start with a
design proposal in the issue before any code:

- the problem you are solving
- the proposed approach and exact bounds, timeouts or error codes
- impact on `docs/architecture.md`, `docs/protocol.md` or `docs/provisioning.md`
- the on-device checks needed to verify it

Wait for maintainer approval on the issue before opening a PR with code.

## Setup

```bash
mise install                  # Go, Java, uv, gitleaks, shellcheck at the pinned versions (see mise.toml)
scripts/install-hooks.sh      # commit/push hooks
scripts/gates.sh --all        # the same checks CI runs
```

The Android build also needs the Android SDK (platform 36). Point `ANDROID_HOME` at it in a gitignored
`mise.local.toml` (`[env]` `ANDROID_HOME = "{{env.HOME}}/Android/Sdk"`). Testing enforcement needs a spare Android 11+
phone provisioned as in [docs/provisioning.md](docs/provisioning.md). Never use your daily phone for a
`testOnly` build you cannot unprovision.

## Working with AI agents

Agents are welcome and follow [AGENTS.md](AGENTS.md) and [docs/rules.md](docs/rules.md). Their changes go
through the same pull request review as everyone else's. Whatever produced a change, the author is
responsible for reading the full diff and verifying `scripts/gates.sh` before opening the PR.
