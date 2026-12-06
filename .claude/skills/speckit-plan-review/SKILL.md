---
name: speckit-plan-review
description: "Cross-model review of an outswitch spec's plan before tasks are generated. Mode `run` (the after_plan hook) dispatches a reviewer from a different model family through orca-lane and records its findings in plan-review.md. Mode `check` (the before_tasks hook) refuses to continue until every finding is resolved."
argument-hint: "[run|check] [specs/NNN-name]"
compatibility: "Requires spec-kit project structure with .specify/ directory and Orca (orca-lane)"
user-invocable: true
disable-model-invocation: false
---

## User Input

```text
$ARGUMENTS
```

The first word is the mode (`run` or `check`, default `run`). The feature folder is the next argument, or else
`.specify/feature.json`. Read `docs/rules.md` "Spec Pipeline" and "Agents and Orca" first.

## Mode `run`

1. Read `plan.md` and find who wrote it: its `Plan author:` line (add one under the title if it is missing,
   e.g. `Plan author: claude-opus (interactive)`). Pick the reviewer from the other family:
   - Claude author → lane `plan-backup` (Gemini Neon).
   - Gemini author → lane `review` (Claude Opus).
   If that lane is out of quota (`orca-lane fleet`), wait for its reset or ask Fares. Never fall back to the
   same family; that defeats the gate.
2. Write the brief to the scratchpad and dispatch it read-only from the spec worktree:
   `orca-lane <lane> --worktree current --spec-file <brief>`. The brief:
   ```
   ROLE: You are the plan reviewer for outswitch spec <NNN-name>. Another model wrote the plan.
   Your job is to find what will go wrong if this plan is built as written. Do not edit files.

   Read, in order: .specify/memory/constitution.md, docs/rules.md ("Invariants", "Writing a Change"),
   docs/architecture.md, docs/protocol.md, docs/provisioning.md, specs/<NNN-name>/spec.md, then plan.md,
   research.md, data-model.md, contracts/ and quickstart.md where present.

   Look for: requirements in spec.md that the plan never covers; plan decisions that contradict the spec,
   the constitution or the docs; Constitution Check rows marked PASS without real evidence; contract changes
   missing from protocol.md or test-vectors.json; device behaviour the plan assumes without a device check;
   Android API facts that are wrong for minSdk 30 / targetSdk 36 or for MIUI/HyperOS; failure modes such as
   reboot, process death, clock change, Doze, a killed service or a lost key; anything that can brick a
   phone or lock the user out with no exit; needless complexity or dependencies; ambiguity that would make
   two workers build different things.

   REPORT, one finding per row:
   | ID | Severity (CRITICAL/HIGH/MEDIUM/LOW) | Location (file:section) | Concrete failure case | Suggested fix |
   CRITICAL = would brick, break security or violate a constitution MUST. HIGH = would make the build wrong
   or force rework. Give a concrete case for every finding: this input or sequence leads to this result.
   No finding without one. End with "Strongest part of the plan" and "Open questions for the owner".
   ```
3. End the turn and let Orca wake you. On wake, read the report and create `plan-review.md` in the
   feature folder:
   ```
   # Plan Review: <NNN-name>
   Plan author: <model>
   Reviewer: <lane> (<model>)
   Run: <orca run/task id>
   Reviewed plan sha256: <sha256 of plan.md as reviewed>

   | ID | Severity | Finding | Resolution | Status |
   ```
   Status is one of `fixed` (plan changed; say where), `rejected` (with the reason, citing spec or docs),
   `owner` (Fares decided; quote him with the date) or `open`.
4. Resolve every finding: fix the plan, reject it with a reason, or ask Fares through the interactive question
   tool for anything that is his call. A CRITICAL or HIGH finding can be `rejected` only with a citation
   showing it is wrong.
5. When nothing is `open`, append `Final plan sha256: <sha256 of plan.md now>`, then run
   `scripts/plan-review-check.sh <feature>`.
6. If the plan changed beyond the fixes the review asked for (new scope, a new component, a changed
   contract), run a second review round on the diff with the same reviewer and append it as `## Round 2`.

## Mode `check` (before `/speckit-tasks`)

Run `scripts/plan-review-check.sh <feature>`. If it fails, stop and report what it names; `/speckit-tasks`
must not run. Never edit `plan-review.md` to make the check pass without doing the review work.
