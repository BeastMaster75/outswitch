# Feature Specification: v0.1 Vertical Slice

**Feature Branch**: `docs/vertical-slice-spec`

**Created**: 2026-12-06

**Status**: Draft

**Issue**: #2 (milestone v0.1)

**Input**: Roadmap milestone v0.1 from `docs/HANDOFF_v0.1.md` (this spec replaces it): the smallest end-to-end
outswitch. One phone is provisioned as Device Owner, paired with one desktop key, and enforces a baseline
policy pushed from a Linux or Windows command-line tool.

This spec cites `docs/architecture.md` (ARCH) and `docs/protocol.md` (PROTO) by section and does not restate
them. Where a section covers later versions too, only the parts named here are in scope.

## Scope

**In v0.1:** provisioning and unprovisioning a `testOnly` build; pairing; signed requests (`/v1/status`,
`/v1/policy/apply`); baseline enforcement (self-defense, restriction floor, extra `user_restrictions`,
Private DNS, `hidden_packages`, Chrome managed configuration); reconcile on policy push, on boot and every 15
minutes; every value check in PROTO §5.2, including for fields that v0.1 stores but does not enforce; the
desktop CLI (`init`, `pair`, `status`, `apply`) for `linux/amd64` and `windows/amd64`.

**Not in v0.1** (later specs): diff classification, typing challenge, cooldown and `/v1/unlock/*`,
`/v1/policy/diff` (002); break-glass (002); schedules and `AlarmManager` (002); Accessibility blocking and
liveness (003); browser and VPN quarantine (003); `DISALLOW_DEBUGGING_FEATURES`, release builds,
`/v1/app/update`, GUI (004).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Provision and pair a phone (Priority: P1)

The owner installs the `testOnly` app on a spare phone, makes it Device Owner over ADB and pairs it with a key
generated on their desktop. From then on the phone protects itself and applies the restriction floor, even
before any policy is pushed.

**Why this priority**: Nothing else works without a Device Owner app and a paired key. The floor and
self-defense are the first real protection the product gives.

**Independent Test**: Provision a phone with `docs/provisioning.md` steps 1-3, run `outswitch pair`, then
inspect `adb shell dumpsys device_policy`.

**Acceptance Scenarios**:

1. **Given** a phone prepared per `docs/provisioning.md` steps 1-2b, **When** the APK is installed with `-t`
   and `adb shell dpm set-device-owner com.outswitch/.dpm.AdminReceiver` runs, **Then** the command succeeds
   and the app reports itself as Device Owner.
2. **Given** a provisioned, unpaired phone, **When** the owner runs `outswitch pair`, **Then** the desktop has
   an Ed25519 key in its config directory (file mode `0600` on Linux) and the phone stores the public key.
3. **Given** a paired phone, **When** `dumpsys device_policy` is read, **Then** every floor restriction from
   ARCH §3 except `DISALLOW_DEBUGGING_FEATURES` is set, auto time and auto time zone are on, and uninstall and
   Force Stop are blocked for `com.outswitch` and `com.android.chrome`.
4. **Given** a paired phone, **When** a second pairing is attempted over ADB or in the app, **Then** it is
   refused and the stored key is unchanged.
5. **Given** a provisioned `testOnly` phone, **When** `adb shell dpm remove-active-admin
   com.outswitch/.dpm.AdminReceiver` runs, **Then** Device Owner is removed without a factory reset.

---

### User Story 2 - Push a baseline policy from the desktop (Priority: P1)

The owner edits `outswitch.toml`, taps **Sync** on the phone and runs `outswitch apply` from Linux or Windows.
The phone validates the policy, stores it and enforces it at once.

**Why this priority**: This is the product's core loop. Without it the phone only has the floor.

**Independent Test**: Apply `schemas/outswitch.example.toml` from Linux, then from Windows, and check each
enforced surface on the phone.

**Acceptance Scenarios**:

1. **Given** a paired phone with Sync on, **When** `outswitch apply` sends the example policy, **Then** the
   phone answers success, Private DNS is locked to `family.adguard-dns.com`, and every installed package in
   `hidden_packages` disappears from the launcher.
2. **Given** the policy above is applied, **When** `chrome://policy` is opened, **Then** it shows
   `ForceGoogleSafeSearch` true, `ForceYouTubeRestrict` 2, `IncognitoModeAvailability` 1,
   `DnsOverHttpsMode` `"off"`, and `URLBlocklist` parsed as a list containing every `url_blocklist` entry.
3. **Given** the policy above is applied, **When** `dumpsys device_policy` is read, **Then** it shows the
   floor plus `no_config_tethering`.
4. **Given** the same policy, **When** `outswitch.exe apply` runs from Windows with the same private key,
   **Then** the phone accepts it and reports the same `policy_hash`.
5. **Given** an applied policy, **When** `outswitch status` runs, **Then** it shows the phone's
   `policy_hash`, which equals the hash the desktop computes from the same file.

---

### User Story 3 - The phone rejects what it must not accept (Priority: P1)

Requests that are unsigned, replayed or stale, and policies with out-of-range values, are refused by the
phone, whatever the desktop sent.

**Why this priority**: Constitution I and VI. The desktop is untrusted; a check only the desktop makes does
not exist.

**Independent Test**: Send hand-crafted requests (bypassing the CLI's own validation) and invalid policies
directly to the phone.

**Acceptance Scenarios**:

1. **Given** Sync on, **When** a request has a missing or wrong signature, **Then** the phone answers `401`
   and changes nothing.
2. **Given** a request the phone accepted, **When** the identical request is sent again within 2 minutes,
   **Then** the phone answers `401`.
3. **Given** Sync on, **When** a request's timestamp differs from the phone's clock by more than 60 seconds,
   **Then** the phone answers `401`.
4. **Given** Sync on, **When** a signed policy has a `[friction]` value outside its PROTO §5.2 bounds, a
   `[baseline.chrome]` value outside its PROTO §5.1 set, a Private DNS host outside the two-host allowlist, a
   `user_restrictions` or `extra_restrictions` entry that is unknown, part of the floor, or `no_config_vpn`,
   or an invalid schedule time, **Then** the phone answers `422`, names the failing field, and the active
   policy is unchanged.

---

### User Story 4 - Enforcement survives reboots and reinstalls (Priority: P2)

The phone keeps enforcing after a reboot and re-hides a hidden app that the owner reinstalls from the Play
Store, without any desktop action.

**Why this priority**: Constitution IV. State must not depend on one event firing. It matters less than the
core loop because an owner has to act deliberately to hit it.

**Independent Test**: Reboot the phone and check enforcement; uninstall and reinstall a `hidden_packages`
app from Play and time how long it stays visible.

**Acceptance Scenarios**:

1. **Given** an applied policy, **When** the phone reboots, **Then** after boot completes every enforced
   surface matches the policy without the desktop being contacted.
2. **Given** an applied policy, **When** a `hidden_packages` app is uninstalled and reinstalled from Play,
   **Then** the next periodic reconcile hides it again (timing target in SC-004).

### Edge Cases

- **Apply while not paired**: every signed route answers `401`; no policy is stored.
- **Sync off**: the server is not listening; the CLI reports that the phone is unreachable and to tap Sync.
- **Idle server**: the server stops 10 minutes after the last *authenticated* request. Rejected requests do
  not keep it alive.
- **`hidden_packages` entry not installed**: accepted; the first reconcile after it is installed hides it (SC-004).
- **`hidden_packages` contains `com.outswitch`**: rejected with `422` (the app must never hide itself).
- **Two applies at once**: processed one after the other; the last valid one wins, and both answers are
  correct for the state they produced.
- **Policy stored but reconcile fails part-way** (e.g. a DPM call throws): the stored policy stays active,
  the answer is a server error instead of `200`, and the next reconcile (any trigger) retries from state.
- **Phone clock wrong**: auto time is forced on from the moment of pairing; a request is still judged against
  the phone's clock.
- **Policy fields not enforced in v0.1** (`[friction]`, `[[schedules]]`, `allowed_browsers`, `allowed_vpns`,
  `accessibility_modules`): validated and stored, included in `policy_hash`, not enforced. The v0.1 APK ships
  no Accessibility service, so ARCH §3's liveness penalty stays off.
- **Unknown key or `schema_version` other than 1**: rejected with `422`.
- **Key file already present on the desktop**: `outswitch pair` reuses it and never overwrites it.
- **Oversized body**: a request body over 64 KiB is rejected with `413` before its signature is checked.

## Requirements *(mandatory)*

### Functional Requirements

**Provisioning and pairing**

- **FR-001**: The Android app MUST install as a `testOnly` APK, accept Device Owner via
  `dpm set-device-owner com.outswitch/.dpm.AdminReceiver`, and support `dpm remove-active-admin` removal
  without a factory reset (`docs/provisioning.md`). Supported phones run Android 11 (API 30) or later.
- **FR-002**: `outswitch pair` MUST create an Ed25519 keypair in the desktop config directory (ARCH §1,
  "Wails-Ready Go Core Rule") if none exists, write the private key with mode `0600`, and never overwrite an
  existing key.
- **FR-003**: The phone MUST accept a public key only through the ADB broadcast or the in-app entry
  (PROTO §2), MUST reject any value that is not standard Base64 of exactly 32 bytes, and MUST refuse both
  routes while a key is paired. No network route may pair (constitution VI).
- **FR-004**: `outswitch pair` MUST deliver the public key over ADB when exactly one device is attached, and
  otherwise show the key for in-app entry. Over ADB it MUST report whether the phone accepted or refused the key.
  For in-app entry the CLI gets no answer, so the phone's screen MUST show whether it accepted the key.
  In v0.1 the in-app route is paste-only; QR scanning (camera permission, desktop QR renderer) is deferred.

**Transport and authentication**

- **FR-005**: The phone MUST serve HTTP on port `8443` only while Sync is on (PROTO §1). Sync starts from the
  app's single screen and stops after 10 minutes without an authenticated request, or when turned off.
- **FR-006**: Every route MUST require the signature, timestamp and nonce headers in PROTO §2. The phone MUST
  answer `401` for a missing, malformed or invalid signature, a timestamp more than 60 s from its clock, or a
  nonce it still has cached. Nonces MUST be cached for longer than a request can stay valid (125 s, PROTO §2),
  so that a replay is always rejected, and the cache MUST NOT grow beyond the requests the window can hold.
- **FR-007**: The phone MUST reject a request body larger than 64 KiB with `413`.
- **FR-008**: A `422` answer MUST carry `{"error": "<code>", "field": "<path>"}` (PROTO §4), which the CLI
  shows to the owner. `401`, `413` and server errors are identified by status code alone; their body is not
  part of the wire contract.

**Policy**

- **FR-009**: The desktop MUST serialize `outswitch.toml` to canonical JSON (PROTO §3) and send it as the
  `/v1/policy/apply` body. Go and Kotlin MUST both pass every case in `schemas/test-vectors.json`.
- **FR-010**: The phone MUST re-canonicalize the body and compute `policy_hash` itself (constitution I).
- **FR-011**: The phone MUST validate every policy against the schema (`schema_version` 1, no unknown keys)
  and every value check in PROTO §5.2, and answer `422` naming the first failing field. It MUST also reject
  `com.outswitch` in `hidden_packages`.
- **FR-012**: A valid policy MUST be persisted atomically (a crash leaves either the old or the new policy,
  never a mix) and then reconciled. The phone answers `200` with the new `policy_hash` only after
  the reconcile completed; there is no separate completion field.
- **FR-013**: `/v1/status` MUST return the v0.1 fields listed in PROTO §4: `schema_version`, `device_owner`,
  `policy_hash`, `private_dns`, `hidden_count` and `accessibility_alive` (always `false` until the
  Accessibility service ships). Fields of later milestones (`exact_alarms_allowed`, `break_glass_active`,
  pending unlock state) are omitted until their milestone.

**Enforcement**

- **FR-014**: Only the reconciler may change Device Owner state (constitution IV). Its signature is the full
  one in ARCH §3. While the APK ships no Accessibility service, liveness causes no penalty. It MUST be
  idempotent and derive desired state from the stored policy, the pairing state and installed packages only.
- **FR-015**: Before pairing, the reconciler MUST apply only self-defense (ARCH §3). From the first reconcile
  after pairing it MUST also apply the floor minus `DISALLOW_DEBUGGING_FEATURES`, and keep it applied even if
  the stored policy is later replaced.
- **FR-016**: With a policy, the reconciler MUST apply the extra `user_restrictions`, lock Private DNS to the
  policy host, hide every installed package in `hidden_packages`, and set Chrome's managed configuration from
  `[baseline.chrome]` (ARCH §2 "Chrome Policies"; constitution invariants in `docs/rules.md`).
- **FR-017**: The reconciler MUST run on policy apply, on `BOOT_COMPLETED`, and every 15 minutes as a
  periodic background job.
- **FR-018**: The reconciler MUST never set `DISALLOW_CONFIG_VPN` or `DISALLOW_DEBUGGING_FEATURES` in v0.1.

**Desktop CLI**

- **FR-019**: The CLI MUST provide `init`, `pair`, `status` and `apply`, and build with `CGO_ENABLED=0` for
  `linux/amd64` and `windows/amd64` (constitution VII).
- **FR-020**: `outswitch init` MUST create the config directory and a starter `outswitch.toml`, and never
  overwrite an existing one. The phone address is not stored: `status` and `apply` take `--host`, falling
  back to the `OUTSWITCH_HOST` environment variable, and exit with a usage error when neither is set.
- **FR-021**: `outswitch apply` MUST run the same value checks as the phone before sending, as a convenience
  for the owner; the phone's answer is authoritative.
- **FR-022**: All desktop logic MUST live in the UI-free core (constitution VII); the CLI only parses
  arguments and prints results.

### Key Entities

- **Policy**: the parsed `outswitch.toml` (`schemas/outswitch.example.toml`), its canonical JSON and its
  `policy_hash`. The phone keeps one active policy.
- **Paired key**: one Ed25519 public key on the phone; the matching private key on the desktop.
- **Nonce cache**: nonces seen in the last 125 seconds.
- **Enforcement milestones**: "paired" (floor active) is persisted on the phone. "First apply" is persisted
  too, for v1.0's `DISALLOW_DEBUGGING_FEATURES` (ARCH §3), though v0.1 does not act on it.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: On a real phone, every acceptance scenario of User Stories 1-4 passes, with the command and its
  output recorded in `verification.md`.
- **SC-002**: 100% of `schemas/test-vectors.json` cases pass in both the Go and the Kotlin test suites.
- **SC-003**: Each of the following is rejected (`401`) in an automated test and once on the device: no
  signature, a wrong signature, a body changed after signing, a replay within 2 minutes, and a timestamp 61 s
  in the past and 61 s in the future.
- **SC-004**: In the device test, a reinstalled `hidden_packages` app is hidden again within 30 minutes (two
  backstop intervals, because a 15-minute periodic job may run anywhere in its window). Test conditions:
  phone charging, screen on, Battery Saver off, outswitch exempt from battery optimization. This is a test
  target, not a guarantee: Android may defer the job longer in Doze or under battery limits (ARCH §3).
- **SC-005**: Every `422` rule (each friction bound at min-1 and max+1, each Chrome key outside its set, a
  third DNS host, an unknown, floor and `no_config_vpn` entry in both restriction lists, `start == end`,
  `24:00` as a start, `com.outswitch` in `hidden_packages`) has a failing-first test, and none of them changes
  the active policy.
- **SC-006**: `outswitch apply` from Linux and from Windows produce the same `policy_hash` as the phone for
  the example policy.
- **SC-007**: After `remove-active-admin`, the phone has no Device Owner and no restriction set by outswitch,
  without a factory reset.

## Assumptions

- The test phone is spare and wipeable, provisioned per `docs/provisioning.md`. v0.1 is never installed on a
  daily phone.
- Transport is plain HTTP over LAN or Tailscale (PROTO §1). Requests are signed, not encrypted; policy
  contents are visible to anyone on that network, which is accepted for v0.1.
- One desktop key per phone. Using Linux and Windows means copying the same private key (PROTO §2).
- `status` and `apply` are the only phone routes in v0.1; all other PROTO §4 routes answer `404`.
- The 64 KiB body limit, the `com.outswitch` hidden-package rule and the `422` body format are new contract
  decisions recorded in `docs/protocol.md` and `docs/architecture.md`.

## Docs To Update

- `docs/protocol.md`: `422` body format, `413` limit, v0.1 status fields (done in #20).
- `docs/architecture.md` §3: the backstop has no fixed worst case (SC-004; done with this spec); `com.outswitch`
  cannot be hidden.
- Remove `docs/HANDOFF_v0.1.md`; update its references in `README.md` and `docs/rules.md`.
