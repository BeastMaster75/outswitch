# Rules for Working on outswitch

These rules bind every contributor and AI agent. Human contributors start with
[CONTRIBUTING.md](../CONTRIBUTING.md). The always-rules are in [AGENTS.md](../AGENTS.md), the principles in
[docs/principles.md](principles.md). This file adds the detail.

## Branches and Pull Requests

The project follows the usual GitHub open-source flow.

- `main` is protected and always buildable. Every change reaches it through a pull request that passes
  `scripts/gates.sh --all` (the `gates` CI check) and is approved by the maintainer, the only code owner
  (`.github/CODEOWNERS`). New commits dismiss the approval. Two rulesets enforce this: `protect-main`
  (pull request, `gates`, linear history, no force-push or deletion; no bypass) and `maintainer-approval`
  (code-owner approval; only the maintainer's own PRs bypass it, since GitHub forbids self-approval).
- The `Claude review` workflow comments on every non-draft, non-fork pull request. It is advice for the
  maintainer, not a required check.
- CodeRabbit (configured in `.coderabbit.yaml`) also reviews pull requests once its GitHub App is installed.
  It is advice too, never a required check. While the repository has fewer than 10 stars it reviews only when
  a comment asks `@coderabbitai review`.
- Reviewers, human or automated, may describe a security bug that the pull request under review introduces.
  A vulnerability in code already on `main` or released goes to a private report ([SECURITY.md](../SECURITY.md)).
- Branches are short-lived and cut from `main`: `<type>/<short-name>`, where type is `feat`, `fix`, `docs`,
  `test`, `refactor` or `chore` (`fix/nonce-cache-expiry`).
- Outside contributors work from a fork, with the same branch names.
- Pull requests are squash-merged. GitHub deletes the head branch on merge.
- Commit messages are imperative and describe the change ("Reject stale timestamps"). A Conventional
  Commits prefix is optional. No AI attribution. Each commit or PR names the principles in
  `docs/principles.md` it touches when it touches any.
- Rebase on `main` instead of merging `main` into a branch. Never force-push someone else's branch.

## Issues

All work is tracked in GitHub issues on this repository. There is no other tracker.

- Roadmap milestones are tracked by issues labelled `roadmap` with a milestone (`v0.1`, `v0.2`, `v0.3` or
  `v1.0`).
- Other issues track one bug, proposal or routine change (`bug`, `enhancement`, `documentation` or `chore`,
  plus `area: android`, `area: desktop`, `area: protocol` or `area: tooling`). A typo-sized fix may skip the
  issue.
- Large changes (enforcement, the wire protocol or the policy schema) start with a design proposal in the
  issue (problem, approach, impact on `docs/` and the protocol, and required on-device checks) approved by
  the maintainer before code.
- A pull request names its issue with `Closes #n`. Vulnerabilities in code on `main` or released never go in an issue
  ([SECURITY.md](../SECURITY.md)).

## Invariants

These come from [docs/principles.md](principles.md) and the locked decisions in `docs/architecture.md`.
Agents break them easily, so `scripts/check-rules.sh` checks each one mechanically on every commit. When a
new invariant gets a check, it is added here too.

| Invariant | Enforced by |
| :--- | :--- |
| Only `PolicyReconciler*.kt` calls DPM mutators | check-rules `dpm-mutators` |
| `UserManager.DISALLOW_*` constants, never restriction string literals, in Android main code | check-rules `restriction-literals` |
| No `java.security` Ed25519 in Android code (Tink only) | check-rules `tink-only` |
| Chrome `URLBlocklist`/`URLAllowlist` via `putString(json)`, never `putStringArray` | check-rules `chrome-bundle` |
| `DISALLOW_CONFIG_VPN` is never set | check-rules `no-vpn-restriction` |
| `desktop/core` has no stdin, stdout, stderr, `os.Exit` or `log.Fatal` | check-rules `core-io` |
| No private keys or keystores in the tree | check-rules `secrets` + gitleaks when installed |
| `schemas/test-vectors.json` matches `tools/testvectors/regen.py` | gates `vectors` |
| No AI attribution in commit messages | commit-msg hook |

## Writing a Change

- Before editing, list every place the change must reach: callers, tests, vectors, docs, both the Go and
  Kotlin sides of the contract. When a signature or behaviour changes, search for every caller. Fix a bug
  once, at its root.
- Finish the whole change, but add nothing the issue or request did not ask for: no options, wrappers,
  single-implementation abstractions or "for later" code. Name in one line anything you left out on
  purpose. Deleting code beats adding it.
- Prefer, in order: code already in the repository, the standard library or platform, an installed
  dependency. Never add a dependency for a few lines.
- Of two options of the same size, pick the one that is right on edge cases: empty, zero, last item,
  midnight wrap, `24:00`, reboot, clock change, the upper and lower bound.
- Code that moves keeps its validation and error handling.
- Comments explain only the why that the code cannot show. A known shortcut is marked
  `shortcut: <limit>, <when to upgrade>`.
- New non-trivial logic (a branch, a parser, a validation, crypto, a timer) leaves a test that fails if it
  breaks.
- Never trade away input checks at the trust boundary (the phone's HTTP handlers), security, or anything
  that was asked for.
- A review finding needs a concrete case: this input or sequence leads to this wrong result. Look for
  check-then-act races, state lost on reboot or process death, unbounded caches (the nonce cache), and
  wall-clock use where a monotonic clock is required.
- A finished change is reported with what was skipped or not checked, and any risk the maintainer must know about.

## Testing

- `schemas/test-vectors.json` is the contract. Go and Kotlin load the same file, and neither keeps a private
  copy. To change it, edit the inputs, run `uv run --with cryptography tools/testvectors/regen.py` and commit
  the result.
- Android logic (`PolicyReconciler` diffing, validation, classification, schedule evaluation) is pure Kotlin,
  tested in JVM unit tests with a fake DPM. Enforcement is proven only on a device.
- Device checks run on a provisioned `testOnly` phone (`docs/provisioning.md`). Whoever has no device lists
  the device checks their change needs, with exact commands and expected output, and the maintainer runs them.
- Toolchain: `mise install` installs the tools pinned in `mise.toml`. The Android SDK
  (`ANDROID_HOME`, set per machine in a gitignored `mise.local.toml`) and `adb` come from Android Studio
  or the command-line tools. Gates skip a component
  whose toolchain is missing and say so; a skipped gate is never reported as passed.

## AI Agents

Agents are welcome and follow [AGENTS.md](../AGENTS.md) like any contributor. No tool, model or
orchestration setup is required or recommended. Whatever produced a change, its author is responsible for
it: read the full diff, re-run `scripts/gates.sh` yourself, and never pass on an agent's "done" unchecked.
