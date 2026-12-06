# Rules for Working on outswitch

These rules bind every contributor and AI agent and describe how specs are run. Human contributors
start with [CONTRIBUTING.md](../CONTRIBUTING.md). The always-rules are in [AGENTS.md](../AGENTS.md), the
principles in the [constitution](../.specify/memory/constitution.md). This file adds the detail.

## Branches and Pull Requests

The project follows the usual GitHub open-source flow.

- `main` is protected and always buildable. Every change reaches it through a pull request that passes
  `scripts/gates.sh --all`, and only the maintainer merges.
- Branches are short-lived and cut from `main`:
  - spec work: `NNN-short-name`, matching its `specs/` folder (`001-vertical-slice`);
  - everything else: `<type>/<short-name>`, where type is `feat`, `fix`, `docs`, `test`, `refactor` or
    `chore` (`fix/nonce-cache-expiry`).
- Outside contributors work from a fork, with the same branch names.
- Pull requests are squash-merged. GitHub deletes the head branch on merge.
- Commit messages are imperative and describe the change ("Reject stale timestamps"). A Conventional
  Commits prefix is optional. No AI attribution. Each commit or spec names the constitution principles it
  touches when it touches any.
- Rebase on `main` instead of merging `main` into a branch. Never force-push someone else's branch.

## Issues

All work is tracked in GitHub issues on this repository. There is no other tracker.

- One issue per roadmap spec (label `spec`, milestone `v0.1`, `v0.2`, `v0.3` or `v1.0`). Its checklist follows
  the Spec Pipeline steps; whoever runs the spec ticks a step when its exit condition is met. The task breakdown
  lives only in the spec's `tasks.md`, never copied into issues.
- One issue per bug, proposal or routine change (`bug`, `enhancement`, `documentation` or `chore`, plus
  `area: android`, `area: desktop`, `area: protocol` or `area: tooling`). A typo-sized fix may skip the issue.
- A pull request names its issue with `Closes #n`. Security findings never go in an issue
  ([SECURITY.md](../SECURITY.md)).

## Spec Pipeline

Planning is the expensive part, and it is done before any code. Every step below is mandatory for spec
work. Skipping one requires the maintainer to say so in writing (on the spec's issue or PR), and the skip is recorded in
`spec.md`.

| Step | Command | Exit condition |
| :--- | :--- | :--- |
| 1. Specify | `/speckit-specify` | `spec.md` has user stories, FRs and success criteria, each a number or pass/fail check. |
| 2. Clarify | `/speckit-clarify` (repeat) | No `[NEEDS CLARIFICATION]` left. Every answer is recorded in the spec's Clarifications section. |
| 3. Plan | `/speckit-plan` | Constitution Check rows all PASS or justified. Device Acceptance and Docs To Update are filled in. |
| 4. Plan review | `/speckit-plan-review` (runs after plan) | Someone other than the author reviewed the plan: another person, or a model from a different family than a model author. Every finding in `plan-review.md` is resolved, and `scripts/plan-review-check.sh` passes. |
| 5. Tasks | `/speckit-tasks` | Each FR maps to at least one task. Tests come before the code they cover. The device acceptance phase is last. |
| 6. Analyze | `/speckit-analyze` | No CRITICAL findings. Every HIGH finding is fixed or accepted by the maintainer in writing in `spec.md`. |
| 7. Approve | Maintainer | The maintainer approves the spec, plan and tasks on the spec's issue or PR. `Approved: YYYY-MM-DD` is recorded at the top of `tasks.md`. |
| 8. Build | `/speckit-implement`, or by hand | Tasks are built test-first in `tasks.md` order and checked off only with evidence (commands and results) in `verification.md`. |
| 9. Accept | Maintainer | Device acceptance is recorded, the docs are updated, and the PR is merged. |

- Hooks in `.specify/extensions.yml` chain step 3 to step 4, and step 4 blocks step 5.
- How the work is split or which tools build it is up to whoever runs the spec. Nothing here requires a
  particular agent, model or orchestration tool.
- Requirements name exact values: bounds, timeouts, error codes, constants. "Fast", "secure", "robust" and
  similar words are not acceptance criteria.
- A spec cites the section of `architecture.md` or `protocol.md` that it implements, and does not restate it.
  When the spec decides something new, the decision goes into those docs in the same PR.
- Planning artifacts (`spec.md` up to `tasks.md`) can merge to `main` in a docs-only PR before
  implementation starts, so every planned milestone is visible. Implementation happens on the spec branch.
- When something learned during the build contradicts the plan, stop. Update the spec or plan, then re-run
  the review and analyze steps it affects before continuing. The plan stays true, and code is never silently
  allowed to drift from it.

### Roadmap Specs

| Spec | Milestone | Issue | Status |
| :--- | :--- | :--- | :--- |
| `001-vertical-slice` | v0.1 | #2 | to specify (input: `docs/HANDOFF_v0.1.md`, which the spec replaces) |
| `002-friction-schedules` | v0.2 | #3 | to specify |
| `003-surface-defense` | v0.3 | #4 | to specify |
| `004-release` | v1.0 | #5 | to specify |

All four are specified and clarified up front, so cross-version contracts (reconciler signature, wire
protocol, state machines) are locked early. Each one gets its plan, plan review and tasks only when the
previous milestone is merged, because the build always teaches something. `tasks.md` phases are per
component (shared contract and vectors, Android, desktop) so the two codebases can be built in parallel.

## Specs and Worktrees

- A spec lives on its own branch `NNN-name`, cut from `main`. Spec docs may exist only on that branch; read
  them elsewhere with `git show <NNN-name>:specs/<NNN-name>/<file>`.
- Splitting a spec across branches or worktrees is optional. Any sub-branch is cut from the spec branch,
  never from `main`, and merged back into it.
- Remove a worktree when its work is integrated, and its branch when that branch is merged.

## Invariants

These come from the constitution and the locked decisions in `docs/architecture.md`. Agents break them
easily, so `scripts/check-rules.sh` checks each one mechanically on every commit. When a new invariant gets
a check, it is added here too.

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
- Finish the whole change, but add nothing the spec or request did not ask for: no options, wrappers,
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

## Agent Skills

- `.agents/skills/tdd`: a failing test first for every bug fix.
- `.agents/skills/correct`: after a fix or a repeated correction, turn the mistake into a check in
  `scripts/check-rules.sh` (or a type or test) so it cannot recur.
- `.agents/skills/speckit-plan-review`: step 4 of the pipeline.
- Docs, specs and README text: `/stop-slop` while drafting, `/humanizer` when revising.
