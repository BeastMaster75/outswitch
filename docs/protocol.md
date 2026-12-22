# outswitch — Sync Protocol, Auth & Unlock Handshake

## 1. Transport & Server Lifecycle

- Android runs an embedded Ktor CIO HTTP server on port `8443` bound to the local/Tailscale interface.
- To conserve battery, the server does **not** run 24/7. Tapping **Sync** in the Android app starts a foreground service (`SyncService`) that auto-stops after 10 minutes of idle time.

## 2. Pairing & Ed25519 Request Signing

- **No unauthenticated HTTP pairing route.** `outswitch pair` generates an Ed25519 keypair on desktop, saves the private key (`0600` permissions) in `os.UserConfigDir()/outswitch/`, and transfers the Base64 public key via ADB (`adb shell am broadcast -n com.outswitch/.dpm.PairReceiver --es pubkey <b64>`, rejected if a key is already paired) or manual paste/QR in the Android UI.
- **One key at a time:** every pairing route (ADB broadcast and UI paste/QR) refuses while a key is paired. The only exception is the break-glass claim window (§6), where the UI route may replace the key. In v0.1 (no break-glass yet), replacing a key means unprovisioning and clearing app data.
- To control the same phone from both Linux and Windows, import the same Ed25519 private key (backed up in Bitwarden) on both machines.

### Required Headers & Auth Order (Every Request)
Every HTTP request passes the same fixed check order before any route handler runs:

1. **Body size cap (`413`):** Streaming read capped at `64 KiB` (`65536` bytes). Requests exceeding `65536` bytes (by `Content-Length` or streamed bytes) are aborted immediately with `413 Payload Too Large`.
2. **Timestamp skew (`401`):** `X-Outswitch-Timestamp` — Unix epoch seconds (UTC). Phone rejects missing, non-integer, or `|now - timestamp| > 60s`.
3. **Ed25519 signature (`401`):** `X-Outswitch-Signature` — Standard Base64 Ed25519 signature over UTF-8 bytes (`X-Outswitch-Nonce` must also be present and single-line):

```text
METHOD + "\n" + PATH + "\n" + TIMESTAMP + "\n" + NONCE + "\n" + LOWERCASE_HEX(SHA256(RAW_REQUEST_BODY))
```

4. **Atomic nonce replay check (`401`):** `X-Outswitch-Nonce` — Random UUIDv4. Phone atomically checks and inserts the nonce into a `125s` replay cache, evicting older entries on insert. (A request stamped `60s` ahead stays valid for just under `121s`, so the cache must outlast that.) Nonces are inserted **only** after Ed25519 verification passes, so unauthenticated callers cannot fill the cache.

### Unlock Token Header (v0.2+, only where required)
- `X-Outswitch-Unlock-Token`: the single-use `unlock_token` from `/v1/unlock/claim`, sent on a `/v1/policy/apply` whose diff is `LOOSEN_REQUIRED` and on every `/v1/app/update`.
- It is a header, not a body field, because both bodies must hash to the unlock's `target_hash`: the `/v1/policy/apply` body is exactly the canonical policy JSON (§3), and the `/v1/app/update` body is the raw APK.
- It is not part of the signed message. It does not need to be: the request still needs a valid signature, and the token is useless for any body other than the one whose hash it is bound to.

## 3. Canonical Policy Hashing

The desktop CLI parses `outswitch.toml` and serializes it to canonical JSON (lexicographically sorted keys, no insignificant whitespace, UTF-8) before computing `policy_hash = LOWERCASE_HEX(SHA256(canonical_json))`. Non-ASCII is emitted raw, and `<`, `>`, `&` are **not** escaped (Go's `encoding/json` escapes them by default; use `json.Encoder.SetEscapeHTML(false)`). Integers only, no floats. The full rules and cases live in `schemas/test-vectors.json`, which both Go and Kotlin must pass.

## 4. REST API Surface

All endpoints require the authenticated headers above and enforce the `64 KiB` (`65536`-byte) body cap (`413`) -> timestamp (`401`) -> signature (`401`) -> atomic nonce (`401`) pipeline.

| Endpoint | Method | Version | Purpose |
| :--- | :--- | :---: | :--- |
| `/v1/status` | `GET` | v0.1 | Returns actual live device state. **v0.1:** `schema_version`, `device_owner`, `policy_hash`, `private_dns`, `hidden_count` (counted via DPM across all installed packages, quarantined browsers and VPNs included, plus explicit current and previously hidden policy targets, including non-launchable apps), `accessibility_alive` (`true` iff the Accessibility service is enabled and its latest heartbeat passes the `architecture.md` §3 liveness rule). **v0.2+:** `exact_alarms_allowed` (`AlarmManager.canScheduleExactAlarms()`, see `provisioning.md` step 4), `break_glass_active`, pending unlock state. (Fields of later milestones are omitted until their milestone.) |
| `/v1/policy/apply` | `POST` | v0.1 | Validates schema and every value check in §5.2 (friction bounds, Chrome values, DNS allowlist, restriction entries, schedule times). Failures return `422` with `{"error": "<code>", "field": "<path>"}` without persisting or reconciling. Valid policies are canonicalized, persisted atomically (`0600`) before `PolicyReconciler.reconcile()` runs (serialized with status/reconcile), and return `200` with `{"policy_hash": "<hex>"}` computed by the phone. In v0.2+, requires `X-Outswitch-Unlock-Token` (§2) if diff is `LOOSEN_REQUIRED`. |
| `/v1/policy/diff` | `POST` | v0.2 | Dry-run diff using the same `64 KiB` body cap (`413`), auth pipeline (`401`), and §5.2 schema/value validation (`422`) as `/v1/policy/apply`, with no persistence and no reconciliation (no `X-Outswitch-Unlock-Token` required). Compares the proposed canonical policy against the active stored policy and returns `200` with `{"classification": "<NOOP\|TIGHTEN_ONLY\|LOOSEN_REQUIRED>", "weakened_fields": [...]}` (`weakened_fields` is a sorted, unique list of dotted paths, empty for `NOOP` and `TIGHTEN_ONLY`). Pinned by `policy_diff` in `schemas/test-vectors.json`. |
| `/v1/unlock/request` | `POST` | v0.2 | Issues a typing challenge bound to a `target_kind` (`policy` or `app_update`) and `target_hash` (`policy_hash`, or `LOWERCASE_HEX(SHA256(apk_bytes))`). |
| `/v1/unlock/verify` | `POST` | v0.2 | Verifies exact typed text + elapsed time; starts monotonic cooldown. |
| `/v1/unlock/claim` | `POST` | v0.2 | Claims single-use `unlock_token` bound to `target_kind` + `target_hash` during the claim window. |
| `/v1/app/update` | `POST` | v1.0 | Body is the raw APK (covered by the request signature's body hash). Requires `X-Outswitch-Unlock-Token` (§2) for an `app_update` unlock matching the APK's SHA-256. Phone rejects a lower `versionCode`, then installs via a `PackageInstaller` session; Android rejects a different signing certificate. |

## 5. Monotonic Diffing & Unlock Handshake (v0.2)

### 5.1 Classification

- **`NOOP`:** returned **only** when the proposed canonical JSON is identical to the active canonical JSON (`weakened_fields: []`).
- **`TIGHTEN_ONLY`:** returned when no active policy exists yet (first apply), or when the canonical JSON differs and the new policy is **at least as strict as the old one in every dimension** — including neutral changes such as switching between the two allowlisted Family DoT hosts (`weakened_fields: []`).
- **`LOOSEN_REQUIRED`:** returned whenever any dimension weakens (including a mix of tightening and loosening), or when any field without a defined direction below changes. `weakened_fields` lists the sorted, unique dotted paths of weakened baseline/friction/meta fields (e.g. `baseline.hidden_packages`, `baseline.chrome.force_youtube_restrict`, `friction.claim_window_minutes`), or `"schedules"` for any effective scheduled loss in the 10,080-minute evaluation. Also returned, with `weakened_fields: []`, when a policy is stored but the phone cannot read it, because there is nothing to compare with.

- **Sets:** adding to `hidden_packages`, `user_restrictions`, `accessibility_modules`, `url_blocklist` is tighter; removing from `allowed_browsers`, `allowed_vpns`, `url_allowlist` is tighter. The reverse of each is looser.
- **`[baseline.chrome]` values:**

| Key | Tighter when | Allowed values (phone-enforced) |
| :--- | :--- | :--- |
| `force_google_safe_search` | `false` → `true` | `true`, `false` |
| `force_youtube_restrict` | increased (0 off, 1 moderate, 2 strict) | 0 – 2 |
| `incognito_mode_availability` | changed **to** `1` (disabled); any other change is looser, including `0` ↔ `2` (`2` forces incognito, which hides history) | 0 – 2 |
| `dns_over_https_mode` | n/a, fixed | `"off"` only, so Chrome always uses the system Private DNS |

- **`[friction]` values** have a per-key direction (a longer claim window is *looser*):

| Key | Tighter when | Bounds (phone-enforced) |
| :--- | :--- | :--- |
| `typing_words` | increased | 20 – 300 |
| `min_typing_seconds` | increased | 10 – 300 (must stay well below the 600s verify limit) |
| `cooldown_minutes` | increased | 5 – 1440 |
| `claim_window_minutes` | **decreased** | 5 – 60 |
| `break_glass_hours` | increased | 24 – 168 |
| `break_glass_claim_minutes` | **decreased** | 30 – 240 |

- **Schedules:** compare the *effective* policy, not the schedule entries. Evaluate both policies at every minute of the week (10,080 slots). At each slot the effective policy is baseline plus every active schedule:
  - each package's block level: `none` < `suspended` (`suspend_packages`) < `hidden` (`hidden_packages`);
  - blocked URLs: `url_blocklist` ∪ active `extra_url_blocklist`;
  - restrictions: `user_restrictions` ∪ active `extra_restrictions` (the floor is constant, so it never differs).

  The change is tighter only if, at every slot, no package's level goes down and the URL and restriction sets are supersets of the old ones (with `url_allowlist` a subset, per the set rule above). This treats shifting a window (09–17 → 10–18) and moving a package from `hidden_packages` into a schedule as `LOOSEN`, while moving a package from a schedule into `hidden_packages`, or a URL from `extra_url_blocklist` into `url_blocklist`, is correctly `TIGHTEN_ONLY`.
- **Schedule windows:** `start` is `"HH:MM"` (`00:00`–`23:59`) and `end` is `"HH:MM"` (`00:00`–`24:00`) in the phone's local time zone; a window covers `[start, end)`, so a full day is `00:00`–`24:00`. If `end < start` the window runs past midnight into the next day, and `days` names the day it starts on. `start == end` is rejected with `422`.
- **URL list size:** Chrome applies only the first 1,000 entries of a URL list, so entries past that would count as blocked here without being blocked. `url_allowlist`, and `url_blocklist` plus the `extra_url_blocklist` of every schedule, may each hold at most 1,000 entries, repeats included. More is rejected with `422` (`too_many_entries`). The limit applies to new proposals only: a larger policy already stored on the phone stays active, with Chrome ignoring the extra entries, and the diff counts only the allowed URLs Chrome applied.
- **DNS:** switching between the two allowlisted family hosts is neutral (classified `TIGHTEN_ONLY` with `weakened_fields: []` when canonical JSON differs and nothing else weakens); any other host is rejected.
- **App updates** are always `LOOSEN_REQUIRED`.

### 5.2 Friction Bounds

Bounds are validated on the phone on every `/v1/policy/apply` (from v0.1, even before friction is enforced), together with the other value checks that do not depend on a diff: the `[baseline.chrome]` allowed values (§5.1), the DNS host allowlist, `user_restrictions` and `extra_restrictions` entries (`architecture.md` §3), schedule times and URL list sizes (§5.1). A policy that fails any of them is rejected with `422` regardless of direction. Purpose: an instant "tighten" must never be able to make unlocking or break-glass impossible (e.g. `min_typing_seconds = 601` can never pass; `cooldown_minutes = 100000` will be cancelled by the next reboot; an unbounded `break_glass_hours` removes the recovery path).

### 5.3 Unlock Flow
1. **Challenge:** Phone generates `challenge_id` + `typing_words` (default 100 random dictionary words with mixed punctuation) and records `issued_mono_ms = SystemClock.elapsedRealtime()` and `issued_boot_count = Settings.Global.BOOT_COUNT`.
2. **Verification:** Must match byte-for-byte with `min_typing_seconds <= elapsed <= 600s`, within the same boot (`BOOT_COUNT == issued_boot_count`; `elapsedRealtime()` resets on reboot). Any failure invalidates `challenge_id`. The challenge is answered on the desktop and is therefore scriptable; it is a speed bump, not the guarantee (see `architecture.md` §2).
3. **Cooldown (the real guarantee):** Phone persists `ready_mono_ms = elapsedRealtime() + cooldown_minutes * 60_000`, `claim_deadline_mono_ms = ready_mono_ms + claim_window_minutes * 60_000`, and `start_boot_count = Settings.Global.BOOT_COUNT`. **Rebooting cancels the cooldown.**
4. **Claim:** Within `claim_window_minutes`, desktop calls `/v1/unlock/claim` to obtain a single-use `unlock_token` bound to the target, then submits `/v1/policy/apply` or `/v1/app/update` with it in `X-Outswitch-Unlock-Token` (§2).

## 6. Emergency Break-Glass (v0.2)

- Triggered directly on-device if the desktop machine or Ed25519 key is permanently lost.
- Accumulates `break_glass_hours` (default 72h) of real uptime by checkpointing `elapsedRealtime()` deltas every 15 minutes via `WorkManager` (survives dead battery, ignores wall-clock tampering, shows a persistent notification, and reports `break_glass_active: true` in `/v1/status`).
- Opens a strict `break_glass_claim_minutes` (default 120m) window to pair a new Ed25519 key or execute `clearDeviceOwnerApp()`, then auto-cancels and resets to `0`.
