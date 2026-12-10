# outswitch Principles

outswitch is an open-source Android Device Owner distraction blocker. A user hands it control of their
phone because they want to be stopped. Their impulses act against them, so the threat model includes the
owner, at their weakest moment. These principles keep the product strict without ever bricking the phone.

## Core Principles

### I. The Phone Is the Sole Authority (NON-NEGOTIABLE)
- Every enforcement decision, validation, diff classification, cooldown and timer MUST live on the Android
  app. The desktop is an untrusted remote. It edits, signs and displays; it never decides.
- The phone MUST re-validate everything it receives, even input that the desktop already validated. A check
  that only exists on the desktop does not exist.
- The phone MUST compute `policy_hash` itself from the canonical JSON. It never trusts a hash it was sent.

Rationale: the user owns the desktop and the private key. Anything the desktop enforces, they can script away.

### II. Tighten Instantly, Loosen Only Through Time
- A change that is at least as strict in every dimension applies at once. Anything else is `LOOSEN_REQUIRED`
  and MUST pass the phone-enforced cooldown (v0.2+).
- Every new policy field MUST define its strictness direction in `docs/protocol.md` §5.1 in the same change.
  A field without a defined direction is `LOOSEN_REQUIRED` on any change.
- Timers that guard loosening MUST use monotonic clocks (`elapsedRealtime`/`uptimeMillis` + `BOOT_COUNT`),
  never wall-clock time. Rebooting cancels a pending cooldown.
- The typing challenge is a speed bump, not a guarantee. No requirement may rely on it for security.

### III. Never Brick the Phone
- Every enforcement state MUST have a documented exit: `testOnly` unprovisioning before v1.0, and
  break-glass recovery from v0.2.
- An instant tighten MUST NOT be able to make unlocking or recovery impossible. Every friction value has
  phone-enforced bounds (`protocol.md` §5.2).
- `DISALLOW_DEBUGGING_FEATURES` MUST NOT ship until break-glass recovery has been verified on a real device.

### IV. One Mutation Path
- `PolicyReconciler.reconcile()` is the only code allowed to call `DevicePolicyManager` mutators. The single
  exception is break-glass `clearDeviceOwnerApp()`.
- `reconcile()` MUST be idempotent and computed from state (policy, time, liveness, installed packages),
  never from the event that triggered it. A periodic backstop MUST re-run it so no state depends on one
  event firing.
- The restriction floor is hardcoded and only grows. Policy can add restrictions, never remove floor ones.

### V. One Contract, Proven on Both Sides
- The wire contract (signing message, headers, canonical JSON, policy schema, error codes) is defined once in
  `docs/protocol.md` and pinned by `schemas/test-vectors.json`. Go and Kotlin MUST both pass every vector.
- A contract change MUST update the protocol doc, the vectors and both implementations in the same change.
- Breaking a contract that a released version already reads needs a new `schema_version` or a new route.

### VI. Security Boundaries Are Test-First
- Authentication, replay protection, timestamp skew, pairing refusal and every `422` validation rule MUST have
  a test that fails before the code exists. Every fixed security bug MUST leave a regression test behind.
- There is no unauthenticated route, ever. Pairing happens only over ADB or on the device itself.
- Private keys never enter the repository, logs or error messages. Key files are written with `0600`.
- Ed25519 on Android uses Tink, never `java.security` (missing below API 33).
- Security findings are reported privately (`SECURITY.md`), never in public issues.

### VII. Portable, UI-Free Core
- `desktop/core` MUST NOT read stdin, call `os.Exit` or write to stdout/stderr. Every operation goes through
  `core.Service` and returns typed values and `error`, so a GUI can wrap it unchanged.
- The desktop MUST build with `CGO_ENABLED=0` for `linux/amd64` and `windows/amd64` on every change.

### VIII. No Cloud, No Telemetry
- outswitch MUST NOT contact any server of its own. Traffic stays on LAN/Tailscale, apart from the
  allowlisted family DNS-over-TLS hosts that the user chose.
- No analytics, crash reporting or remote configuration. A new third-party network dependency needs an
  amendment.

## Engineering Standards

- **Stack**: Kotlin (`minSdk 30`, `targetSdk 36`), Ktor CIO, Tink, WorkManager on Android. Go 1.25+ with the
  standard library first on the desktop. A new dependency MUST be justified in the PR, maintained, and
  license-compatible with the project license.
- **Requirements quality**: every requirement is a number or a pass/fail check. Every acceptance criterion
  names the command (test, `adb shell dumpsys ...`, CLI call) that proves it.
- **Device truth**: behaviour that depends on `DevicePolicyManager` is not done until it has been seen on a real
  device and recorded in the PR. Unit tests with fakes prove logic, not enforcement.
- **One place**: every rule, constant and validation lives in one place and is reused. A second copy of
  non-trivial logic is rejected in review.
- **Simplicity**: build the smallest thing that solves the problem. Added complexity is justified in the PR.

## Development Workflow

- All changes reach `main` through a pull request that passes `scripts/gates.sh`.
- Large changes (enforcement, the wire protocol or the policy schema) start with a design proposal in the
  GitHub issue, approved by the maintainer before code.
- Pull requests update `docs/architecture.md`, `docs/protocol.md` and `docs/provisioning.md` in the same PR
  when behaviour changes.
- Bug fixes start with a failing test; enforcement changes report on-device checks in the PR.

## Governance

These principles change only through a pull request approved by the maintainer.
