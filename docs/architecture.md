# outswitch — System Architecture & Engineering Decisions

One rule governs the entire design: **the phone is the sole source of truth, and the desktop is an untrusted remote.**

## 1. Tech Stack

| Component | Stack | Responsibility |
| :--- | :--- | :--- |
| **Android App** (`android/`) | Kotlin (`minSdk 30`, `targetSdk 36`), 1-screen Jetpack Compose UI, Ktor CIO embedded HTTP, Ed25519 via **Tink** (not `java.security`, which lacks Ed25519 below API 33), `WorkManager` | Device Owner enforcement, pure state reconciler, Accessibility interceptor + liveness watchdog, friction/cooldown state machine, break-glass. |
| **Desktop Core & CLI** (`desktop/`) | Go (`1.25+`), stdlib `crypto/ed25519`, `pelletier/go-toml/v2`, Bubble Tea TUI | Edits/validates `outswitch.toml`, signs HTTP requests (`status`, `diff`, `apply`), renders typing-challenge TUI. Zero enforcement or diff classification logic. Cross-compiles cleanly to `linux/amd64` and `windows/amd64` (`outswitch.exe`). |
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
| **Play Store & Browser/VPN Quarantine** | Keep Play Store open; hide **every installed** browser/VPN (pre-installed OEM apps included) not listed in `allowed_browsers`/`allowed_vpns` | See §4. Applying the rule only to *newly installed* apps would leave OEM browsers (Mi Browser `com.mi.globalbrowser`, Samsung Internet) usable, and they ignore Chrome policies. |
| **Reels & Shorts Enforcement** | `AccessibilityService` + heartbeat-based liveness watchdog with auto-suspend penalty | `setPermittedAccessibilityServices` cannot stop a user from toggling Accessibility off, and OEM battery killers (MIUI/HyperOS) can kill the process **without** flipping the setting or calling `onUnbind()`. Event triggers alone cannot detect that, so liveness is a heartbeat (see §3). If not genuinely alive, suspend YouTube and Instagram until restored. |
| **Typing Friction** | Typing challenge stays on the desktop TUI; the **monotonic cooldown is the real guarantee** | The user holds the private key, so the challenge is scriptable by design. It is a deliberate speed bump against impulses, not a security boundary. Anything that must hold against a determined user lives in the cooldown, the reboot-cancel rule, and the friction bounds (`protocol.md` §5). |
| **Lockout Recovery** | 72-hour phone-side break-glass with 2-hour claim window + Bitwarden key backup | Prevents permanent factory-reset bricking if the Linux/Windows machine or Ed25519 key is lost while remaining too slow for impulses and impossible to pre-arm indefinitely. |
| **App Self-Update (v1.0)** | Signed `/v1/app/update` endpoint; phone installs via `PackageInstaller` session (silent install as Device Owner) | In release builds ADB is disabled, unknown sources are blocked, and the app is not on Play, so without this there is no update path short of break-glass or a wipe. Android enforces same-signing-certificate; the phone also rejects version-code downgrades. Any update is classified `LOOSEN` because new code can disable enforcement. |

---

## 3. Pure State Reconciler

No event handler ever calls `setPackagesSuspended` or `setApplicationHidden` imperatively. Every trigger invokes one pure function, and `reconcile()` is the only code allowed to call `DevicePolicyManager` mutators. The single exception is break-glass `clearDeviceOwnerApp()` (`protocol.md` §6), which ends enforcement rather than applying a policy. (Self-update uses `PackageInstaller`, not `DevicePolicyManager`.)

```text
reconcile(activePolicy, now, isAccessibilityAlive, installedPackages, paired)
  -> self-defense always; if paired, compute desired (hiddenPackages, suspendedPackages, userRestrictions = RESTRICTION_FLOOR ∪ policy.user_restrictions, chromeBundle, privateDnsHost)
  -> diff against current DPM state & apply
```

### Triggers
- **On-demand Sync server (`SyncService`):** Tapping **Sync** in the single-screen Compose UI starts `SyncService` (`foregroundServiceType="dataSync"`), which binds Ktor CIO on `0.0.0.0:8443` and auto-stops after 10 minutes of idle time (or via the notification Stop action / UI toggle). The UI observes live service state so an idle stop flips the toggle off. `PolicyCoordinator` serializes `/v1/policy/apply`, `reconcile()`, `/v1/status` reads, and reading the active stored policy snapshot for `/v1/policy/diff` under one lock: `/v1/policy/apply` persists canonical JSON atomically (`0600`) before `reconcile()` runs, while `/v1/policy/diff` runs the same body-cap, auth, and `PolicyValidator` checks and classifies against that active snapshot outside the lock without persisting or reconciling (the desktop `outswitch diff` CLI only signs and prints the phone's classification). App launch and Sync start both run `reconcile()` on the stored policy, which finishes an apply that process death cut short. Without a readable stored policy, `reconcile()` still applies self-defense and the floor and leaves everything else as it is; the next valid apply takes over. Server start, stop and service destruction are serialized, so the port never stays open after the service ends. `AndroidInstalledPackagesProvider` lists every installed package, hidden ones included (`QUERY_ALL_PACKAGES`, needed for §4), and `PolicyCoordinator` adds explicit current and persisted previously-hidden `hidden_packages` targets checked via `DevicePolicyManager` so non-launchable targets are hidden, unhidden when removed, and counted in `/v1/status`.
- **Event triggers (fast path):** policy push, `AlarmManager.setExactAndAllowWhileIdle` schedule boundary, `BOOT_COMPLETED` (`BootReceiver`), `TIMEZONE_CHANGED`, Accessibility `onServiceConnected()` (lifts the liveness penalty immediately) and `onUnbind()`, `JobScheduler.addTriggerContentUri(ENABLED_ACCESSIBILITY_SERVICES)`, and `ACTION_PACKAGE_ADDED` (registered dynamically inside the running `AccessibilityService`). `BootReceiver` does not use `LOCKED_BOOT_COMPLETED`: the paired key, the stored policy and WorkManager's database live in credential-encrypted storage, which cannot be read before the first unlock after boot. It reconciles on a background thread, because setting Private DNS connects to the DNS host.
- **Periodic backstop:** a unique `PeriodicWorkRequest` (`ReconcileWorker`, no constraints) every 15 minutes runs `reconcile()`. `ReconcileScheduler` makes sure it is scheduled on process start, on boot and after pairing, and keeps an existing schedule. A failed run, including one where Android could not set Private DNS (e.g. no network yet; the other settings are still applied), is retried up to three times, then waits for the next interval, so backoff never stretches the schedule. This is the only trigger that does not depend on a live process or a state change, so it is what catches: a silently killed Accessibility process, packages installed while the dynamic receiver was dead (via `PackageManager.getChangedPackages(lastSeq)`), a `hidden_packages` app reinstalled from Play (hiding has no effect on an app that isn't installed, so it must be re-applied after reinstall), and schedule boundaries delayed by Doze or a missing exact-alarm grant. The job may run anywhere in its 15-minute window, so exposure can reach two intervals on an awake phone, and longer when Android defers the job (Doze, Battery Saver, app standby limits). There is no fixed upper bound.

### Accessibility Liveness
- The service writes `heartbeat_uptime_ms = SystemClock.uptimeMillis()` (plus `BOOT_COUNT`) atomically to `accessibility_heartbeat` in `filesDir` (`"<uptimeMs> <bootCount>"`) on connect and every 60s while connected (a `Handler`/coroutine timer).
- `isAccessibilityAlive` = service listed in `AccessibilityManager.getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK)` **and** heartbeat present from the current `BOOT_COUNT` **and** `0 <= SystemClock.uptimeMillis() - heartbeat_uptime_ms <= 3 min` (`180_000 ms`). A heartbeat from another boot or from the future (`heartbeat_uptime_ms > SystemClock.uptimeMillis()`) is not alive.
- **Penalty:** while `isAccessibilityAlive` is `false` (and paired with a policy), `reconcile()` suspends the installed packages for the policy's enabled `accessibility_modules` (`instagram_reels` → `com.instagram.android`, `youtube_shorts` → `com.google.android.youtube`) via `DevicePolicyManager.setPackagesSuspended` (never touching `com.outswitch`). They are unsuspended by the first `reconcile()` that sees the service alive again or the module removed from `accessibility_modules`. An empty `accessibility_modules` list means no penalty. An APK that does not declare `OutswitchAccessibilityService` applies no penalty either, because nothing could ever lift it; `/v1/status` still reports `accessibility_alive: false`.
- **Why `uptimeMillis()`, not `elapsedRealtime()`:** `Handler` and coroutine timers run on `uptimeMillis()`, which stops while the CPU is in deep sleep. Measured against `elapsedRealtime()`, every heartbeat would look stale after a few minutes of screen-off sleep, so the next backstop run would wrongly suspend YouTube and Instagram. Measured in uptime, sleep pauses both sides equally, and a killed process is still detected after 3 minutes of awake time, which is exactly when the phone is in use.
- Event triggers make detection fast when they fire; the periodic backstop catches what they miss, at the next run Android allows.

#### Blocking
`OutswitchAccessibilityService` reads `baseline.accessibility_modules` from the persisted policy (`PolicyStore`, cached by policy and key file `lastModified()`, empty when unpaired or absent; if the policy becomes unreadable, the last known modules stay blocked). On `TYPE_WINDOW_STATE_CHANGED` and `TYPE_WINDOW_CONTENT_CHANGED` events for a module's guarded package, it checks the active window once for any signal view ID (`SurfaceBlockRules`) and dispatches `GLOBAL_ACTION_BACK` with a 1 s uptime debounce (`MIN_BLOCK_INTERVAL_MS`). It writes a heartbeat (`uptimeMillis` + `BOOT_COUNT`) on `onServiceConnected()` and every 60 s via a main-looper `Handler`, clears it in `onUnbind()`/`onDestroy()`, and runs `reconcileCurrent()` on a single background thread after connect, after unbind, and on dynamically registered `ACTION_PACKAGE_ADDED` broadcasts.

| Module | Package | Signal View IDs (proposed, pending on-device confirmation) |
| :--- | :--- | :--- |
| `youtube_shorts` | `com.google.android.youtube` | `com.google.android.youtube:id/reel_recycler`, `com.google.android.youtube:id/reel_player_page_container`, `com.google.android.youtube:id/reel_watch_player` |
| `instagram_reels` | `com.instagram.android` | `com.instagram.android:id/clips_viewer_view_pager`, `com.instagram.android:id/clips_viewer_container` |

### Android Device Owner Enforcement Stack
- **Self-defense:** `setUninstallBlocked` and `setUserControlDisabledPackages` on `com.outswitch` and `com.android.chrome`. `setAutoTimeEnabled(true)` and `setAutoTimeZoneEnabled(true)`, locked by `DISALLOW_CONFIG_DATE_TIME` from the floor below (the 60s request-timestamp check depends on a correct clock).
- **Restriction floor (hardcoded, not configurable):** `RESTRICTION_FLOOR` = `DISALLOW_SAFE_BOOT`, `DISALLOW_FACTORY_RESET`, `DISALLOW_CONFIG_DATE_TIME`, `DISALLOW_CONFIG_PRIVATE_DNS`, `DISALLOW_ADD_USER`, `DISALLOW_ADD_MANAGED_PROFILE`, `DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY`, plus `DISALLOW_DEBUGGING_FEATURES` in non-`testOnly` release builds only (shipping it is gated on break-glass recovery having been verified during v1.0 testing; see README roadmap). Once applied, no policy, even an unlocked one, can remove it. Blocking Settings factory reset keeps the slow break-glass the only realistic exit; a recovery-mode wipe remains as the unblockable last resort.
  - **When it starts:** until a key is paired, `reconcile()` applies only self-defense. The floor (minus `DISALLOW_DEBUGGING_FEATURES`) is applied from the first reconcile after pairing. `DISALLOW_DEBUGGING_FEATURES` (release builds) is added only after the first successful `/v1/policy/apply`, so ADB pairing during provisioning still works and the desktop path is proven before ADB goes away. The phone persists both milestones; neither can be undone except by break-glass or a wipe.
  - Reference the `UserManager.DISALLOW_*` constants in Kotlin, never string literals: the values are not uniformly `no_*` (e.g. `DISALLOW_CONFIG_PRIVATE_DNS` is `"disallow_config_private_dns"`).
  - `user_restrictions` in `outswitch.toml` and each schedule's `extra_restrictions` list only **extra** restrictions on top of the floor. Each entry must be a known `UserManager` restriction value; unknown values, floor values (redundant, and would imply they are removable) and `no_config_vpn` (see §2) are rejected with `422`, in both lists.
- **DNS switch rule:** Switching between `family.adguard-dns.com` and `family-filter-dns.cleanbrowsing.org` is neutral (classified `TIGHTEN_ONLY` without a `LOOSEN` unlock); any other host is rejected with `422` and can never be applied, not even with an unlock.

---

## 4. Browser & VPN Detection (v0.3)

Runs inside `reconcile()` over **all** installed packages for the user, system apps included, not only new installs.

- **Browser:** a package is a browser if it resolves `ACTION_VIEW` + `CATEGORY_BROWSABLE` for a web address no app can claim, e.g. `https://<random-uuid>.invalid/` (`PackageManager.queryIntentActivities` with `MATCH_ALL`), **or** it declares `CATEGORY_APP_BROWSER`. Do **not** use "has any `http`/`https` `ACTION_VIEW` filter": that matches every app with deep links (Reddit, Spotify, YouTube, banking apps) and would hide them.
- **VPN:** a package is a VPN if it declares a service protected by `android.permission.BIND_VPN_SERVICE` (`queryIntentServices(Intent(VpnService.SERVICE_INTERFACE))`).
- Detection queries run with `MATCH_ALL or MATCH_UNINSTALLED_PACKAGES`: a hidden browser/VPN no longer resolves intents, so without the uninstalled flag the next `reconcile()` would stop seeing it and unhide it.
- Matches not in `allowed_browsers` / `allowed_vpns` are added to the desired `hiddenPackages` set. Requires `QUERY_ALL_PACKAGES`. A package detected as both a browser and a VPN is hidden unless it is in **both** allowlists. `com.outswitch` is never hidden, even when detected as a browser/VPN or listed in `hidden_packages`.
- **Precedence:** the allowlists only exempt a package from this quarantine. A package listed in `hidden_packages` (or in an active schedule's `suspend_packages`) is hidden (or suspended) even if it is also in `allowed_browsers` / `allowed_vpns`; the stricter rule wins.
