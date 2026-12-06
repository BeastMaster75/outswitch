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

The desktop CLI parses `outswitch.toml` and serializes it to canonical JSON (lexicographically sorted keys, no insignificant whitespace, UTF-8) before computing `policy_hash = LOWERCASE_HEX(SHA256(canonical_json))`. Both Go and Kotlin must pass shared test vectors in `schemas/test-vectors.json`.

## 4. REST API Surface

| Endpoint | Method | Version | Purpose |
| :--- | :--- | :---: | :--- |
| `/v1/status` | `GET` | v0.1 | Returns `schema_version`, `device_owner`, `policy_hash`, `private_dns`, `hidden_count`, `break_glass_active`, and pending unlock state. |
| `/v1/policy/apply` | `POST` | v0.1 | Validates schema + DNS allowlist, persists canonical JSON atomically, runs `PolicyReconciler.reconcile()`. In v0.2+, requires `unlock_token` if diff is `LOOSEN_REQUIRED`. |
| `/v1/policy/diff` | `POST` | v0.2 | Dry-run diff classifying proposed config as `NOOP`, `TIGHTEN_ONLY`, or `LOOSEN_REQUIRED` with weakened fields listed. |
| `/v1/unlock/request` | `POST` | v0.2 | Issues a typing challenge bound to `target_policy_hash`. |
| `/v1/unlock/verify` | `POST` | v0.2 | Verifies exact typed text + elapsed time; starts monotonic cooldown. |
| `/v1/unlock/claim` | `POST` | v0.2 | Claims single-use `unlock_token` bound to `target_policy_hash` during the claim window. |

## 5. Monotonic Diffing & Unlock Handshake (v0.2)

- **`TIGHTEN` (instant apply):** Adding items to `hidden_packages`, `suspend_packages`, `user_restrictions`, `accessibility_modules`, or `url_blocklist`; removing from `allowed_browsers`, `allowed_vpns`, or `url_allowlist`; increasing `[friction]` values; extending schedule windows; tightening Chrome flags.
- **`LOOSEN` (requires unlock):** Removing any block/restriction/module; adding to allowlists; lowering any `[friction]` value; shortening/deleting a schedule; setting `private_dns_host` outside the 2-entry family allowlist.

### Unlock Flow
1. **Challenge:** Phone generates `challenge_id` + `typing_words` (default 100 random dictionary words with mixed punctuation) and records `issued_mono_ms = SystemClock.elapsedRealtime()`.
2. **Verification:** Must match byte-for-byte with `min_typing_seconds <= elapsed <= 600s`. Any failure invalidates `challenge_id`.
3. **Cooldown:** Phone persists `ready_mono_ms = elapsedRealtime() + cooldown_minutes * 60_000`, `claim_deadline_mono_ms = ready_mono_ms + claim_window_minutes * 60_000`, and `start_boot_count = Settings.Global.BOOT_COUNT`. **Rebooting cancels the cooldown.**
4. **Claim:** Within `claim_window_minutes`, desktop calls `/v1/unlock/claim` to obtain a single-use `unlock_token` bound to `target_policy_hash` and submits `/v1/policy/apply`.

## 6. Emergency Break-Glass (v0.2)

- Triggered directly on-device if the desktop machine or Ed25519 key is permanently lost.
- Accumulates `break_glass_hours` (default 72h) of real uptime by checkpointing `elapsedRealtime()` deltas every 15 minutes via `WorkManager` (survives dead battery, ignores wall-clock tampering, shows a persistent notification, and reports `break_glass_active: true` in `/v1/status`).
- Opens a strict `break_glass_claim_minutes` (default 120m) window to pair a new Ed25519 key or execute `clearDeviceOwnerApp()`, then auto-cancels and resets to `0`.
