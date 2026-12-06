# outswitch — Sync Protocol, Auth & Unlock Handshake

## 1. Transport & Server Lifecycle

- Android runs an embedded Ktor CIO HTTP server on port `8443` bound to the local/Tailscale interface.
- To conserve battery, the server does **not** run 24/7. Tapping **Sync** in the Android app starts a foreground service (`SyncService`) that auto-stops after 10 minutes of idle time.

## 2. Pairing & Ed25519 Request Signing

- **No unauthenticated HTTP pairing route.** `outswitch pair` generates an Ed25519 keypair on desktop, saves the private key (`0600` permissions) in `os.UserConfigDir()/outswitch/`, and transfers the Base64 public key via ADB (`adb shell am broadcast -n com.outswitch/.dpm.PairReceiver --es pubkey <b64>`, rejected if a key is already paired) or manual paste/QR in the Android UI.
- To control the same phone from both Linux and Windows, import the same Ed25519 private key (backed up in Bitwarden) on both machines.

### Required Headers (Every Request)
- `X-Outswitch-Timestamp`: Unix epoch seconds (UTC). Phone rejects `|now - timestamp| > 60s`.
- `X-Outswitch-Nonce`: Random UUIDv4. Phone caches seen nonces for 2 minutes to block replays.
- `X-Outswitch-Signature`: Standard Base64 Ed25519 signature over UTF-8 bytes:

```text
METHOD + "\n" + PATH + "\n" + TIMESTAMP + "\n" + NONCE + "\n" + LOWERCASE_HEX(SHA256(RAW_REQUEST_BODY))
```

## 3. Canonical Policy Hashing

The desktop CLI parses `outswitch.toml` and serializes it to canonical JSON (lexicographically sorted keys, no insignificant whitespace, UTF-8) before computing `policy_hash = LOWERCASE_HEX(SHA256(canonical_json))`. Non-ASCII is emitted raw, and `<`, `>`, `&` are **not** escaped (Go's `encoding/json` escapes them by default; use `json.Encoder.SetEscapeHTML(false)`). Integers only, no floats. The full rules and cases live in `schemas/test-vectors.json`, which both Go and Kotlin must pass.

## 4. REST API Surface

| Endpoint | Method | Version | Purpose |
| :--- | :--- | :---: | :--- |
| `/v1/status` | `GET` | v0.1 | Returns `schema_version`, `device_owner`, `policy_hash`, `private_dns`, `hidden_count`, `accessibility_alive`, `break_glass_active`, and pending unlock state. |
| `/v1/policy/apply` | `POST` | v0.1 | Validates schema, DNS allowlist and friction bounds (§5.2), persists canonical JSON atomically, runs `PolicyReconciler.reconcile()`. In v0.2+, requires `unlock_token` if diff is `LOOSEN_REQUIRED`. |
| `/v1/policy/diff` | `POST` | v0.2 | Dry-run diff classifying proposed config as `NOOP`, `TIGHTEN_ONLY`, or `LOOSEN_REQUIRED` with weakened fields listed. |
| `/v1/unlock/request` | `POST` | v0.2 | Issues a typing challenge bound to a `target_kind` (`policy` or `app_update`) and `target_hash` (`policy_hash`, or `LOWERCASE_HEX(SHA256(apk_bytes))`). |
| `/v1/unlock/verify` | `POST` | v0.2 | Verifies exact typed text + elapsed time; starts monotonic cooldown. |
| `/v1/unlock/claim` | `POST` | v0.2 | Claims single-use `unlock_token` bound to `target_kind` + `target_hash` during the claim window. |
| `/v1/app/update` | `POST` | v1.0 | Body is the raw APK (covered by the request signature's body hash). Requires an `unlock_token` for `app_update` matching the APK's SHA-256. Phone rejects a lower `versionCode`, then installs via a `PackageInstaller` session; Android rejects a different signing certificate. |

## 5. Monotonic Diffing & Unlock Handshake (v0.2)

### 5.1 Classification

A change is `TIGHTEN_ONLY` only if the new policy is **at least as strict as the old one in every dimension**. Anything else (including a mix of tightening and loosening) is `LOOSEN_REQUIRED`.

- **Sets:** adding to `hidden_packages`, `user_restrictions`, `accessibility_modules`, `url_blocklist` is tighter; removing from `allowed_browsers`, `allowed_vpns`, `url_allowlist` is tighter. The reverse of each is looser.
- **`[friction]` values** have a per-key direction (a longer claim window is *looser*):

| Key | Tighter when | Bounds (phone-enforced) |
| :--- | :--- | :--- |
| `typing_words` | increased | 20 – 300 |
| `min_typing_seconds` | increased | 10 – 300 (must stay well below the 600s verify limit) |
| `cooldown_minutes` | increased | 5 – 1440 |
| `claim_window_minutes` | **decreased** | 5 – 60 |
| `break_glass_hours` | increased | 24 – 168 |
| `break_glass_claim_minutes` | **decreased** | 30 – 240 |

- **Schedules:** compare the *effective* policy, not the schedule entries. Evaluate both policies at every minute of the week (10,080 slots); the change is tighter only if, at every slot, the new effective blocked set (suspended packages, extra URL blocks, extra restrictions) is a superset of the old one. This correctly treats shifting a window (09–17 → 10–18) as `LOOSEN`, and moving a package from `hidden_packages` into a schedule as `LOOSEN`.
- **DNS:** switching between the two allowlisted family hosts is neutral; any other host is rejected.
- **App updates** are always `LOOSEN_REQUIRED`.

### 5.2 Friction Bounds

Bounds are validated on the phone on every `/v1/policy/apply` (from v0.1, even before friction is enforced). A policy outside the bounds is rejected with `422` regardless of direction. Purpose: an instant "tighten" must never be able to make unlocking or break-glass impossible (e.g. `min_typing_seconds = 601` can never pass; `cooldown_minutes = 100000` will be cancelled by the next reboot; an unbounded `break_glass_hours` removes the recovery path).

### 5.3 Unlock Flow
1. **Challenge:** Phone generates `challenge_id` + `typing_words` (default 100 random dictionary words with mixed punctuation) and records `issued_mono_ms = SystemClock.elapsedRealtime()`.
2. **Verification:** Must match byte-for-byte with `min_typing_seconds <= elapsed <= 600s`. Any failure invalidates `challenge_id`. The challenge is answered on the desktop and is therefore scriptable; it is a speed bump, not the guarantee (see `architecture.md` §2).
3. **Cooldown (the real guarantee):** Phone persists `ready_mono_ms = elapsedRealtime() + cooldown_minutes * 60_000`, `claim_deadline_mono_ms = ready_mono_ms + claim_window_minutes * 60_000`, and `start_boot_count = Settings.Global.BOOT_COUNT`. **Rebooting cancels the cooldown.**
4. **Claim:** Within `claim_window_minutes`, desktop calls `/v1/unlock/claim` to obtain a single-use `unlock_token` bound to the target, then submits `/v1/policy/apply` or `/v1/app/update`.

## 6. Emergency Break-Glass (v0.2)

- Triggered directly on-device if the desktop machine or Ed25519 key is permanently lost.
- Accumulates `break_glass_hours` (default 72h) of real uptime by checkpointing `elapsedRealtime()` deltas every 15 minutes via `WorkManager` (survives dead battery, ignores wall-clock tampering, shows a persistent notification, and reports `break_glass_active: true` in `/v1/status`).
- Opens a strict `break_glass_claim_minutes` (default 120m) window to pair a new Ed25519 key or execute `clearDeviceOwnerApp()`, then auto-cancels and resets to `0`.
