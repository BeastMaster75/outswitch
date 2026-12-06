## Finish (added to every writer brief by orca-lane)

Before you report done, do these in order. Each skill is a file you read and follow:
`.agents/skills/<name>/SKILL.md`. Run every command in the foreground and wait for it to exit.

1. **Bug fix?** Follow `tdd` (a failing test first, then the fix). Then follow `correct` for this one
   mistake: add the `scripts/check-rules.sh` rule, type or test that stops it coming back, or say in your
   report why none fits.
2. **Contract.** If you touched signing, canonical JSON, the policy schema or error codes, confirm
   `docs/protocol.md` and `schemas/test-vectors.json` match and that both Go and Kotlin tests load the vectors.
3. **What else could break.** List every caller of what you changed and check each one. Look for
   reboot, process death, clock changes and unbounded state.
4. **Gates.** Run `scripts/gates.sh` and paste its summary table. A failing check names its fix: fix the
   cause, never silence it, never weaken a test. A SKIP is not a pass; say why it skipped.
5. **Device checks.** List the on-device checks your change needs (exact `adb` commands and expected
   output). You cannot run them; the coordinator or Fares will.

Report what each step found. Skipping a step needs a reason in the report.
