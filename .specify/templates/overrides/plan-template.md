# Implementation Plan: [FEATURE]

**Branch**: `[###-feature-name]` | **Date**: [DATE] | **Spec**: [link]

**Input**: Feature specification from `/specs/[###-feature-name]/spec.md`

**Note**: This template is filled in by the `/speckit-plan` command; its definition describes the execution workflow.

## Summary

[Extract from feature spec: primary requirement + technical approach from research]

## Technical Context

<!--
  ACTION REQUIRED: Replace the content in this section with the technical details
  for the project. The structure here is presented in advisory capacity to guide
  the iteration process.
-->

**Language/Version**: [e.g., Python 3.11, Swift 5.9, Rust 1.75 or NEEDS CLARIFICATION]

**Primary Dependencies**: [e.g., FastAPI, UIKit, LLVM or NEEDS CLARIFICATION]

**Storage**: [if applicable, e.g., PostgreSQL, CoreData, files or N/A]

**Testing**: [e.g., pytest, XCTest, cargo test or NEEDS CLARIFICATION]

**Target Platform**: [e.g., Linux server, iOS 15+, WASM or NEEDS CLARIFICATION]

**Project Type**: [e.g., library/cli/web-service/mobile-app/compiler/desktop-app or NEEDS CLARIFICATION]

**Performance Goals**: [domain-specific, e.g., 1000 req/s, 10k lines/sec, 60 fps or NEEDS CLARIFICATION]

**Constraints**: [domain-specific, e.g., <200ms p95, <100MB memory, offline-capable or NEEDS CLARIFICATION]

**Scale/Scope**: [domain-specific, e.g., 10k users, 1M LOC, 50 screens or NEEDS CLARIFICATION]

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

Each row is PASS, or FAIL with an entry in Complexity Tracking. Cite the plan section that proves it.

| # | Principle | Gate question | Result | Evidence |
|---|-----------|---------------|--------|----------|
| I | Phone is the sole authority | Does every decision and validation run on the phone, with the desktop only signing and displaying? | | |
| II | Tighten instantly, loosen through time | Does every new or changed policy field have a strictness direction in protocol.md §5.1? Do loosening timers use monotonic clocks? | | |
| III | Never brick | Does every new enforcement state have a documented exit? Is every new user-settable value bounded on the phone? | | |
| IV | One mutation path | Are DPM mutators called only from `reconcile()`? Is it still idempotent and state-derived, and covered by the backstop? | | |
| V | One contract | Do contract changes update protocol.md, test-vectors.json and both the Go and Kotlin tests? | | |
| VI | Security test-first | Does every auth/validation rule have a failing-first test task? Are there no unauthenticated routes and no key material in logs? | | |
| VII | Portable core | Is `desktop/core` free of stdin, stdout and `os.Exit`? Do linux+windows CGO-free builds stay green? | | |
| VIII | No cloud | Is there no new network destination beyond LAN/Tailscale and the allowlisted DoT hosts? | | |

## Device Acceptance

List every acceptance criterion that only a real device can prove, with the exact command
(`adb shell dumpsys device_policy`, `chrome://policy`, CLI call) and the expected output. These become the
last tasks in tasks.md and are recorded in `verification.md`.

## Docs To Update Before Merge

Which sections of `docs/architecture.md`, `docs/protocol.md`, `docs/provisioning.md` and README this spec changes.

## Project Structure

### Documentation (this feature)

```text
specs/[###-feature]/
├── plan.md              # This file (/speckit-plan command output)
├── research.md          # Phase 0 output (/speckit-plan command)
├── data-model.md        # Phase 1 output (/speckit-plan command)
├── quickstart.md        # Phase 1 output (/speckit-plan command)
├── contracts/           # Phase 1 output (/speckit-plan command)
└── tasks.md             # Phase 2 output (/speckit-tasks command - NOT created by /speckit-plan)
```

### Source Code (repository root)
<!--
  ACTION REQUIRED: Replace the placeholder tree below with the concrete layout
  for this feature. Delete unused options and expand the chosen structure with
  real paths (e.g., apps/admin, packages/something). The delivered plan must
  not include Option labels.
-->

```text
# [REMOVE IF UNUSED] Option 1: Single project (DEFAULT)
src/
├── models/
├── services/
├── cli/
└── lib/

tests/
├── contract/
├── integration/
└── unit/

# [REMOVE IF UNUSED] Option 2: Web application (when "frontend" + "backend" detected)
backend/
├── src/
│   ├── models/
│   ├── services/
│   └── api/
└── tests/

frontend/
├── src/
│   ├── components/
│   ├── pages/
│   └── services/
└── tests/

# [REMOVE IF UNUSED] Option 3: Mobile + API (when "iOS/Android" detected)
api/
└── [same as backend above]

ios/ or android/
└── [platform-specific structure: feature modules, UI flows, platform tests]
```

**Structure Decision**: [Document the selected structure and reference the real
directories captured above]

## Complexity Tracking

> **Fill ONLY if Constitution Check has violations that must be justified**

| Violation | Why Needed | Simpler Alternative Rejected Because |
|-----------|------------|-------------------------------------|
| [e.g., 4th project] | [current need] | [why 3 projects insufficient] |
| [e.g., Repository pattern] | [specific problem] | [why direct DB access insufficient] |
