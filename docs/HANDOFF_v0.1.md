# Agent Handoff Brief — `outswitch` v0.1 Vertical Slice

## Project Goal (v0.1)
Build the minimal end-to-end vertical slice of **outswitch**: an open-source Android Device Owner distraction blocker controlled by a cross-platform Go desktop CLI (`outswitch` for Linux and `outswitch.exe` for Windows). The Android device is the sole enforcement authority; the desktop is an untrusted remote.

## Strict v0.1 Scope Boundary

### IN SCOPE
- Android `testOnly="true"` Device Owner app (`minSdk = 30`, `compileSdk = 36`, `targetSdk = 36`).
- Pure `PolicyReconciler` enforcing:
  - Self-defense (`com.outswitch` & `com.android.chrome` uninstall + force-stop lock)
  - Private DNS (`family.adguard-dns.com` or `family-filter-dns.cleanbrowsing.org`)
  - `hidden_packages`
  - `user_restrictions`
  - `com.android.chrome` Managed Configurations
- Reconcile triggers: policy push, `BOOT_COMPLETED`, and a 15-minute `WorkManager` periodic backstop (re-hides `hidden_packages` apps reinstalled from Play).
- Friction-bounds validation on `/v1/policy/apply` (`protocol.md` §5.2), even though friction itself is not enforced yet.
- On-demand Ktor CIO HTTP server on port `8443` (toggled from a single Jetpack Compose screen; auto-stops after 10 minutes idle).
- Ed25519 request authentication with 60s timestamp skew check and 2-minute nonce replay cache.
- Go (`1.25+`) desktop module with UI-free `desktop/core` package and thin `desktop/cmd/outswitch` CLI (`init`, `pair`, `status`, `apply`), cross-compiling cleanly to `linux/amd64` and `windows/amd64` (`.exe`).
- Shared `schemas/test-vectors.json` passing unit tests in both Go and Kotlin.

### OUT OF SCOPE (DO NOT BUILD IN v0.1)
- Typing friction TUI, monotonic cooldowns, `/v1/unlock/*` routes, `/v1/policy/diff`
- Break-glass recovery
- `AlarmManager` schedules
- `AccessibilityService` Reels/Shorts blocking or liveness watchdog
- Auto-quarantine for newly installed browsers/VPNs
- `DISALLOW_DEBUGGING_FEATURES`
- Wails GUI

## Hard Architectural Invariants

1. **Wails-Ready Go Core:** `desktop/core` must **never** import `os.Stdin`, call `os.Exit`, or print to stdout/stderr. Every operation goes through `core.Service` returning typed Go structs and `error`. Resolve config and key paths via `os.UserConfigDir()` (`~/.config/outswitch` on Linux, `%APPDATA%\outswitch` on Windows).
2. **No Unauthenticated HTTP Pairing:** Do not expose `/v1/pair`. `outswitch pair` generates the Ed25519 keypair (`0600` perms) and hands off the Base64 public key via ADB (`adb shell am broadcast -n com.outswitch/.dpm.PairReceiver --es pubkey <b64>`, rejected if already paired) or manual paste/QR in the Android UI.
3. **Pure Reconciler:** `PolicyReconciler.reconcile(policy)` is the only code allowed to call `DevicePolicyManager` mutators.
4. **Chrome `URLBlocklist` Type Gotcha:** On Android Chrome, `URLBlocklist` and `URLAllowlist` in `setApplicationRestrictions` **must** be passed via `bundle.putString(key, jsonArrayString)` — never `putStringArray`. Use valid Chromium filter syntax (`youtube.com/shorts`, `instagram.com/reels`, `*?tbm=isch`, `*?udm=2`; never `*google.*` or trailing `/*`). Omit `BrowserGuestModeEnabled`.
5. **Private DNS & VPN Boundary:** Lock `setGlobalPrivateDnsModeSpecifiedHost` strictly to the 2-entry allowlist (`family.adguard-dns.com`, `family-filter-dns.cleanbrowsing.org`) plus `DISALLOW_CONFIG_PRIVATE_DNS`. Do **not** set `DISALLOW_CONFIG_VPN`.
6. **Ed25519 on Android via Tink:** Do not use `java.security` Ed25519; it is unavailable below API 33 and `minSdk` is 30. Tink also takes the raw 32-byte public key directly.
7. **Signing Contract:**
   - Headers: `X-Outswitch-Timestamp`, `X-Outswitch-Nonce`, `X-Outswitch-Signature` (standard Base64 Ed25519).
   - Signed message (UTF-8): `METHOD + "\n" + PATH + "\n" + TIMESTAMP + "\n" + NONCE + "\n" + LOWERCASE_HEX(SHA256(RAW_REQUEST_BODY))`.

## Cross-Platform Build Commands (`desktop/scripts/build.sh`)

```bash
GOOS=linux   GOARCH=amd64 CGO_ENABLED=0 go build -o dist/outswitch     ./cmd/outswitch
GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -o dist/outswitch.exe ./cmd/outswitch
```

## v0.1 Acceptance Criteria
1. APK installs and activates via `adb shell dpm set-device-owner com.outswitch/.dpm.AdminReceiver`.
2. `outswitch pair` pairs the phone; unsigned, replayed, or stale (>60s) requests return `401 Unauthorized`.
3. `outswitch apply` from Linux (and `outswitch.exe apply` from Windows) succeeds over Tailscale/LAN:
   - Private DNS is locked to `family.adguard-dns.com`.
   - Listed `hidden_packages` disappear from launcher.
   - `chrome://policy` shows `ForceGoogleSafeSearch`, `ForceYouTubeRestrict = 2`, `IncognitoModeAvailability = 1`, `DnsOverHttpsMode = "off"`, and parsed `URLBlocklist`.
   - Force Stop and Uninstall are disabled for `com.outswitch`.
   - A `hidden_packages` app that is uninstalled and reinstalled from Play is hidden again within 15 minutes.
   - A policy with an out-of-bounds `[friction]` value is rejected with `422`.
4. `adb shell dpm remove-active-admin com.outswitch/.dpm.AdminReceiver` cleanly unprovisions without factory resetting.
