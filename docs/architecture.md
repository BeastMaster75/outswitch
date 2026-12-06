# outswitch — System Architecture & Engineering Decisions

One rule governs the entire design: **the phone is the sole source of truth, and the desktop is an untrusted remote.**

## 1. Tech Stack

| Component | Stack | Responsibility |
| :--- | :--- | :--- |
| **Android App** (`android/`) | Kotlin (`minSdk 30`, `targetSdk 36`), 1-screen Jetpack Compose UI, Ktor CIO embedded HTTP, Ed25519 (`java.security`/Tink), `WorkManager` | Device Owner enforcement, pure state reconciler, Accessibility interceptor + liveness watchdog, friction/cooldown state machine, break-glass. |
| **Desktop Core & CLI** (`desktop/`) | Go (`1.25+`), stdlib `crypto/ed25519`, `pelletier/go-toml/v2`, Bubble Tea TUI | Edits/validates `outswitch.toml`, signs HTTP requests, renders typing-challenge TUI. Zero enforcement logic. Cross-compiles cleanly to `linux/amd64` and `windows/amd64` (`outswitch.exe`). |
| **Desktop GUI (Future)** (`desktop/gui/`) | Wails + React | Wraps `desktop/core` directly without rewriting config, crypto, or sync logic. |

### Wails-Ready Go Core Rule
`desktop/core` must never read `os.Stdin`, call `os.Exit`, or print to stdout/stderr. All operations flow through `core.Service` returning typed Go structs and `error`. Config and key paths resolve via `os.UserConfigDir()` (`~/.config/outswitch` on Linux, `%APPDATA%\outswitch` on Windows).

---

## 2. Locked-In Engineering Decisions

| Surface | Decision | Rationale |
| :--- | :--- | :--- |
| **DNS Filtering** | Public, dashboard-less Family DoT (`family.adguard-dns.com` or `family-filter-dns.cleanbrowsing.org`) | Zero PC web-dashboard backdoor (unlike NextDNS/Control D), enforces SafeSearch across embedded WebViews, and keeps the VPN slot free. Cloudflare Family is excluded because it lacks SafeSearch CNAMEs and does not auto-upgrade to DoH on Android 13. |
| **VPN & Transport** | Omit `DISALLOW_CONFIG_VPN`; sync over Tailscale/LAN HTTP | Android's strict Private DNS (`PRIVATE_DNS_MODE_PROVIDER_HOSTNAME`) fails closed rather than leaking to VPN DNS, so keeping Tailscale functional does not weaken filtering. |
| **Chrome Policies** | Valid Chromium `URLBlocklist` syntax passed as JSON `String` (`putString`) | `putStringArray` fails silently on Android Chrome. Use prefix-matched paths (`youtube.com/shorts`, `instagram.com/reels`) and query-token filters (`*?tbm=isch`, `*?udm=2`). Omit desktop-only `BrowserGuestModeEnabled`. |
| **Google App & WebViews** | Suspend `com.google.android.googlequicksearchbox` during image-block schedules; rely on Family DoT SafeSearch for WebViews | Chrome Managed Configurations do not apply to the Google Search app or System WebView. |
| **Play Store & Auto-Quarantine** | Keep Play Store open; auto-hide newly installed browsers/VPNs | Declare `QUERY_ALL_PACKAGES`, register `ACTION_PACKAGE_ADDED` dynamically inside the running `AccessibilityService`, and poll `PackageManager.getChangedPackages(lastSeq)` inside `reconcile()`. Any newly installed app declaring browser (`ACTION_VIEW` `http`/`https`) or `BIND_VPN_SERVICE` intents is hidden unless listed in `allowed_browsers` or `allowed_vpns`. |
| **Reels & Shorts Enforcement** | `AccessibilityService` + liveness watchdog auto-suspend penalty | `setPermittedAccessibilityServices` cannot stop a user from toggling Accessibility off, and OEM battery killers (MIUI/HyperOS) can kill the process without flipping the setting. Check in-process `isServiceConnected` cross-checked with `AccessibilityManager.getEnabledAccessibilityServiceList()`, triggered on `onUnbind()` and OS-managed `JobScheduler.addTriggerContentUri(ENABLED_ACCESSIBILITY_SERVICES)`. If not genuinely alive, suspend YouTube and Instagram until restored. |
| **Lockout Recovery** | 72-hour phone-side break-glass with 2-hour claim window + Bitwarden key backup | Prevents permanent factory-reset bricking if the Linux/Windows machine or Ed25519 key is lost while remaining too slow for impulses and impossible to pre-arm indefinitely. |

---

## 3. Pure State Reconciler

No event handler ever calls `setPackagesSuspended` or `setApplicationHidden` imperatively. Every trigger—policy push, `AlarmManager.setExactAndAllowWhileIdle` schedule boundary, `BOOT_COMPLETED`, `TIMEZONE_CHANGED`, Accessibility state change, or package install—invokes one pure function:

```text
reconcile(activePolicy, now, isAccessibilityAlive, installedPackages)
  -> compute desired (hiddenPackages, suspendedPackages, userRestrictions, chromeBundle, privateDnsHost)
  -> diff against current DPM state & apply
```

### Android Device Owner Enforcement Stack
- **Self-defense:** `setUninstallBlocked` and `setUserControlDisabledPackages` on `com.outswitch` and `com.android.chrome`. `setAutoTimeEnabled(true)`, `setAutoTimeZoneEnabled(true)`, and `DISALLOW_CONFIG_DATE_TIME`.
- **OS lockdown:** `DISALLOW_SAFE_BOOT`, `DISALLOW_FACTORY_RESET`, `DISALLOW_CONFIG_PRIVATE_DNS`, `DISALLOW_ADD_USER`, `DISALLOW_ADD_MANAGED_PROFILE`, `DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY`. Blocking Settings factory reset keeps the slow break-glass the only realistic exit; a recovery-mode wipe remains as the unblockable last resort. (`DISALLOW_DEBUGGING_FEATURES` enabled only in non-`testOnly` release builds after break-glass is verified.)
- **DNS switch rule:** Switching between `family.adguard-dns.com` and `family-filter-dns.cleanbrowsing.org` is allowed without a `LOOSEN` unlock; any other host is rejected/classified as `LOOSEN`.
