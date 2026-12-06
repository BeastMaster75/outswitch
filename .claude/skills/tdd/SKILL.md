---
name: tdd
description: "Fix a bug test-first: write a focused test that fails for the bug's reason, then fix it. Use for every bug fix in outswitch with a cheap test path (Go unit tests, Kotlin JVM unit tests, the shared test vectors), and whenever a failing or regression test is asked for."
disable-model-invocation: false
---

# TDD Bug Fix

Make the broken behaviour executable before changing production code. A focused regression test fails
before the fix and passes after it.

## Workflow

1. **Understand the bug.** Intended behaviour, actual behaviour, affected path, smallest reproduction.
2. **Pick the narrowest check.**
   - Wire contract (signing, canonical JSON, hashing, timestamps): add a case to `schemas/test-vectors.json`
     (inputs only, then `uv run --with cryptography tools/testvectors/regen.py`). Both the Go and the Kotlin
     tests then cover it.
   - Desktop: a Go test next to the code (`go test ./...` in `desktop/`).
   - Android logic (reconciler diffing, validation, classification, schedules, timers): a JVM unit test with
     a fake DPM and an injected clock (`./gradlew testDebugUnitTest`).
   - Enforcement that only a real `DevicePolicyManager` shows: no unit test can prove it. Write the exact
     `adb` reproduction and expected output in your report as the device check.
3. **Write the test first.** Test the intended behaviour, not implementation details.
4. **Run it before fixing.** Confirm it fails for the expected reason. If it passes, or fails for another
   reason, fix the test.
5. **Fix** with the smallest production change that keeps nearby contracts.
6. **Rerun** the test and `scripts/gates.sh`.

## Guardrails

- Never weaken an assertion or change a test to fit broken code.
- Inject clocks (`now`, `elapsedRealtime`, `BOOT_COUNT`). Tests never sleep or read the real clock.
- Keep tests deterministic and focused. Avoid unrelated fixture churn.

## Report

The failing-before output, the passing-after run, or why a failing-first test was impractical and which
executable check replaced it.

Adapted from pstack (MIT, Copyright (c) 2026 Lauren Tan); see .agents/skills/PSTACK-NOTICE.md.
