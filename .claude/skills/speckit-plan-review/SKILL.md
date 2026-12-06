---
name: speckit-plan-review
description: "Independent review of an outswitch spec's plan before tasks are generated. Mode `run` (the after_plan hook) gets the plan reviewed by another person or a model from a different family and records the findings in plan-review.md. Mode `check` (the before_tasks hook) refuses to continue until every finding is resolved."
argument-hint: "[run|check] [specs/NNN-name]"
compatibility: "Requires spec-kit project structure with .specify/ directory"
user-invocable: true
disable-model-invocation: false
---

## User Input

```text
$ARGUMENTS
```

The first word is the mode (`run` or `check`, default `run`). The feature folder is the next argument, or else
`.specify/feature.json`. Read `docs/rules.md` "Spec Pipeline" first.

## Mode `run`

1. Read `plan.md` and find who wrote it: its `Plan author:` line (add one under the title if it is missing).
   Name a model by its model name (`claude-opus`, `gemini-pro`, `gpt-5`) and a person by their GitHub handle
   followed by `(human)` (`octocat (human)`).
2. Pick an independent reviewer: another person, or a model from a different family than a model author.
   Never the author, and never a model from the author's family; that defeats the gate. Hand the reviewer
   this brief, by whatever means you use (a new session with that model, a person on the PR). The reviewer
   only reads:
   ```
   ROLE: You are the plan reviewer for outswitch spec <NNN-name>. Someone else wrote the plan.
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
   two implementers build different things.

   REPORT, one finding per row:
   | ID | Severity (CRITICAL/HIGH/MEDIUM/LOW) | Location (file:section) | Concrete failure case | Suggested fix |
   CRITICAL = would brick, break security or violate a constitution MUST. HIGH = would make the build wrong
   or force rework. Give a concrete case for every finding: this input or sequence leads to this result.
   No finding without one. End with "Strongest part of the plan" and "Open questions for the owner".
   ```
3. When the report is back, create `plan-review.md` in the feature folder:
   ```
   # Plan Review: <NNN-name>
   Plan author: <model>
   Reviewer: <model name, or handle (human)>
   Reviewed plan sha256: <sha256 of plan.md as reviewed>

   | ID | Severity | Finding | Resolution | Status |
   ```
   Status is one of `fixed` (plan changed; say where), `rejected` (with the reason, citing spec or docs),
   `owner` (the maintainer decided; quote the decision with the date) or `open`.
4. Resolve every finding: fix the plan, reject it with a reason, or ask the maintainer about anything that is
   their call. A CRITICAL or HIGH finding can be `rejected` only with a citation
   showing it is wrong.
5. When nothing is `open`, append `Final plan sha256: <sha256 of plan.md now>`, then run
   `scripts/plan-review-check.sh <feature>`.
6. If the plan changed beyond the fixes the review asked for (new scope, a new component, a changed
   contract), run a second review round on the diff with the same reviewer and append it as `## Round 2`.

## Mode `check` (before `/speckit-tasks`)

Run `scripts/plan-review-check.sh <feature>`. If it fails, stop and report what it names; `/speckit-tasks`
must not run. Never edit `plan-review.md` to make the check pass without doing the review work.
