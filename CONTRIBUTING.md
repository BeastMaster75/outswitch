# Contributing to outswitch

Thanks for helping. outswitch controls a phone's Device Owner policy, so a bug can lock someone out of their
own phone. That is why the process below is stricter than usual, and why planning comes before code.

## Before you start

- Read the [constitution](.specify/memory/constitution.md) (8 short principles) and
  [docs/architecture.md](docs/architecture.md). Most review comments come back to those.
- For anything beyond a small fix, open an issue first (bug or feature form) and describe the problem. Roadmap milestones are built
  from specs in [`specs/`](specs/), and a change to enforcement, the wire protocol or the policy schema needs
  a spec. The maintainer will say if yours does.
- Security problems: do **not** open an issue. Follow [SECURITY.md](SECURITY.md).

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

## Making a change

1. Fork, then branch from `main`: `<type>/<short-name>` with type `feat`, `fix`, `docs`, `test`, `refactor`
   or `chore` (spec work uses the spec's `NNN-name`).
2. Bug fixes start with a test that fails without the fix.
3. Keep the change focused. Update `docs/` in the same PR when behaviour changes.
4. Run `scripts/gates.sh`. Fix what it reports; do not disable a check.
5. Open a pull request using the template, with `Closes #n` for its issue. Say which on-device checks you ran and which you could not.

Commit messages are imperative ("Reject stale timestamps"). Pull requests are squash-merged by the maintainer.

## Working with AI agents

Agents follow [AGENTS.md](AGENTS.md) and [docs/rules.md](docs/rules.md). Their changes go through the same
pull request review as everyone else's.
