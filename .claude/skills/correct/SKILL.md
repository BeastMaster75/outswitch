---
name: correct
description: "Make a repeated mistake impossible in outswitch: prefer code shape, then a check in scripts/check-rules.sh, a type or a test, and prose last. Use after fixing any bug, and whenever the maintainer corrects an agent for a mistake, so the same kind of mistake cannot return."
disable-model-invocation: false
---

# Correct

When agents keep making the same mistake, change the repository so the next agent cannot make it.

Assume every contributor opens only a few files, copies the nearest pattern, and takes the shortest path that
compiles. Design the repo so that a change which looks right locally is right for the whole repo.

## Find the mistake class

Read the fix, recent commits, review comments and `docs/rules.md`. Name the class of mistake, not the one
instance ("a DPM mutator called from a receiver", not "PairReceiver called setApplicationHidden").

## Fix order (highest level that works)

1. **Code shape.** Give each state one owner and each task one supported path. Hide internals so a wrong
   call does not compile (Kotlin `internal`, Go unexported identifiers and `internal/` packages). Replace
   hand-synced lists with one source of truth, and delete dead code that an agent would copy.
2. **Checks and types.** Add a rule to `scripts/check-rules.sh` (or a Kotlin/Go type, `go vet`, Android lint).
   Its message names the rule, why it exists, and the fix: where the code belongs or what to call instead.
   It never suggests silencing the check. Add the rule to `docs/rules.md` "Invariants".
3. **Tests.** Test observable behaviour. Fix or delete tests that still pass when behaviour breaks.
4. **Prose last.** A rule in `docs/rules.md` only for judgment calls that no check can make.

## Prove it

Show that the new check fails on the real mistake (or a seeded bad example), then passes on the fix with
`scripts/gates.sh`. An exemption is allowed only for an external constraint outside the project's control,
documented next to it.

**Report:** the mistake class with its evidence, the level picked, and why a higher level did not work.

Adapted from pstack (MIT, Copyright (c) 2026 Lauren Tan); see .agents/skills/PSTACK-NOTICE.md.
