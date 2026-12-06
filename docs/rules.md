# Rules for Working on outswitch

Fares is the maintainer. These rules bind every AI agent and describe how specs are run. Human contributors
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
  the Spec Pipeline steps; the coordinator ticks a step when its exit condition is met. The task breakdown
  lives only in the spec's `tasks.md`, never copied into issues.
- One issue per bug, proposal or routine change (`bug`, `enhancement`, `documentation` or `chore`, plus
  `area: android`, `area: desktop`, `area: protocol` or `area: tooling`). A typo-sized fix may skip the issue.
- A pull request names its issue with `Closes #n`. Security findings never go in an issue
  ([SECURITY.md](../SECURITY.md)).

## Spec Pipeline

Planning is the expensive part, and it is done before any code. Every step below is mandatory for spec
work. Skipping one requires Fares to say so in the current conversation, and the skip is recorded in
`spec.md`.

| Step | Command | Exit condition |
| :--- | :--- | :--- |
| 1. Specify | `/speckit-specify` | `spec.md` has user stories, FRs and success criteria, each a number or pass/fail check. |
| 2. Clarify | `/speckit-clarify` (repeat) | No `[NEEDS CLARIFICATION]` left. Every answer is recorded in the spec's Clarifications section. |
| 3. Plan | `/speckit-plan` | Constitution Check rows all PASS or justified. Device Acceptance and Docs To Update are filled in. |
| 4. Plan review | `/speckit-plan-review` (runs after plan) | A different model family reviewed the plan. Every finding in `plan-review.md` is resolved, and `scripts/plan-review-check.sh` passes. |
| 5. Tasks | `/speckit-tasks` | Each FR maps to at least one task. Tests come before the code they cover. The device acceptance phase is last. |
| 6. Analyze | `/speckit-analyze` | No CRITICAL findings. Every HIGH finding is fixed or accepted by Fares in writing in `spec.md`. |
| 7. Approve | Fares | Fares approves the spec, plan and tasks in conversation. The coordinator records `Approved: YYYY-MM-DD` at the top of `tasks.md`. |
| 8. Build | `/speckit-orca` | Orca batches are built by workers and verified by the coordinator, with evidence in `verification.md`. |
| 9. Accept | Fares + coordinator | Device acceptance is recorded, the docs are updated, and the PR is merged. |

- Hooks in `.specify/extensions.yml` chain steps 3→4 and 5→8, and step 4 blocks step 5.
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

## Specs and Worktrees in Orca

- The spec branch has its own top-level Orca worktree:
  `orca worktree create --name <NNN-name> --branch <NNN-name> --base-branch main --no-parent`.
- Each batch worktree is a child of the spec worktree:
  `orca worktree create --name <batch> --branch <NNN-name>-<batch> --base-branch <NNN-name> --parent-worktree branch:<NNN-name>`
  (or `orca-lane <lane> --worktree new-child` run from inside the spec worktree). Never create spec task
  worktrees unparented or off `main`.
- Spec docs may exist only on the spec branch. Read them with `git show <NNN-name>:specs/<NNN-name>/<file>`.
- Routine work stays in the main checkout, on its own branch. Add a worktree only for concurrent work.
- Remove a worktree when its batch is integrated, and its branch when that branch is merged.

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
- A finished change is reported with what was skipped or not checked, and any risk Fares must know about.

## Testing

- `schemas/test-vectors.json` is the contract. Go and Kotlin load the same file, and neither keeps a private
  copy. To change it, edit the inputs, run `uv run --with cryptography tools/testvectors/regen.py` and commit
  the result.
- Android logic (`PolicyReconciler` diffing, validation, classification, schedule evaluation) is pure Kotlin,
  tested in JVM unit tests with a fake DPM. Enforcement is proven only on a device.
- Device checks run on a provisioned `testOnly` phone (`docs/provisioning.md`). Workers have no device.
  They list the device checks that their batch needs, and the maintainer or the coordinator runs them.
- Toolchain: `mise install` installs the tools pinned in `mise.toml`. The Android SDK
  (`ANDROID_HOME`, set per machine in a gitignored `mise.local.toml`) and `adb` come from Android Studio
  or the command-line tools. Gates skip a component
  whose toolchain is missing and say so; a skipped gate is never reported as passed.

## Agents and Orca

Hand work to other agents through Orca (`orca-lane`, or the `orca-cli` and `orchestration` skills).

**Lanes and models live in `~/.orca/lanes.json`. `orca-lane fleet` shows them along with their quota.** Do not
copy model names into this repository; they go stale. Use `orca-lane` for every dispatch: it applies effort
rules, worktree checks and quota fallbacks, and appends `.agents/worker-finish.md` to every writer brief.

Who does what (lane names as in `lanes.json`):

- **Planning:** Claude `opus` (`plan-opus`, or the interactive session) and Gemini Neon (`plan-backup`).
  Planners do not take execution.
- **Plan review:** always a different model family from the plan's author. An Opus plan is reviewed by
  `plan-backup`; a Neon plan is reviewed by `review` (Opus).
- **Implementation:** Hydrogen lanes (`features`, `simple` for bounded boilerplate and test reruns). Hydrogen
  runs at high only, never xhigh.
- **Alternate execution and review:** OpenCode Bedrock lanes (`features-bedrock`, `features-kimi`,
  `review-bedrock`). These run in existing worktrees only, with no `--effort` and no `new-child` or
  `new-top-level`. Check their claims: they have reported "done" with errors still left.
- **Cross-model code review:** `review` (Opus), `review-gemini`, `review-bedrock`.
- **High-stakes work** (Ed25519 auth, nonce and replay handling, the reconciler, the cooldown and break-glass
  state machines, anything that can brick a phone): planned and reviewed by Opus or Neon, and executed by
  Hydrogen high. The coordinator reviews it line by line.
- Codex is not used. GLM / Mistral Vibe is paused. Antigravity's Claude models are never used. Never use
  Mistral-family models or any OpenCode provider other than `bedrock-mantle/*`.
- Match capability strictly. When a lane hits its quota limit, check `orca-lane fleet` and use the closest
  capable lane. Never keep retrying an unavailable model.

Dispatching:

- `orca-lane <lane> --spec-file <brief> [--worktree current|new-child|new-top-level|path:<dir>]`. Never pass
  `--effort` to `gemini-4-hydrogen-*` (the effort is in the slug) or to `opencode`.
- A brief states the repo, branch and worktree, the goal, the exact spec and plan sections, the allowed
  paths, the tests to write first, the checks to run, and the report format. A brief that only says
  "implement T012–T018" is not enough.
- Every writer brief **must** include this block (the Orca checkup hook refuses a writer dispatch without it):
  ```
  ## Project rules
  - Never commit, push or merge to `main`; never tag or release.
  - Stay inside the allowed paths. spec.md, plan.md, tasks.md, orca-plan.json and verification.md belong to the coordinator.
  - Hold the invariants in docs/rules.md "Invariants"; `scripts/check-rules.sh` must pass.
  - A contract change (signing, canonical JSON, policy schema, error codes) updates schemas/test-vectors.json and passes in Go and Kotlin.
  - Write tests first for logic and security rules; list device checks you could not run.
  - Do not commit.
  ```
- If startup or dispatch fails, inspect the returned terminal, Run and Task IDs before recovering. Do not
  rerun the launch blindly.
- **One writer per checkout.** Never run two writing agents on the same checkout at once. `orca-checkup`
  shows locks and `orca-checkup --release <dir>` clears finished ones.
- **Verification.** Never trust a worker's self-report. Read the full diff against the brief, re-run
  `scripts/gates.sh` yourself, integrate, and only then tick `tasks.md` and write `verification.md`.

## Agent Skills

- `.agents/skills/tdd`: a failing test first for every bug fix.
- `.agents/skills/correct`: after a fix or a repeated correction, turn the mistake into a check in
  `scripts/check-rules.sh` (or a type or test) so it cannot recur.
- `.agents/skills/speckit-plan-review` and `.agents/skills/speckit-orca`: steps 4 and 8 of the pipeline.
- Docs, specs and README text: `/stop-slop` while drafting, `/humanizer` when revising.
