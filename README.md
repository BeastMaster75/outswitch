# outswitch

An open-source, tamper-resistant Android Device Owner distraction blocker controlled from a cross-platform desktop client (Linux & Windows `.exe`).

## Core Philosophy

1. **The phone is the sole source of truth; the desktop is an untrusted remote.** All policy diffing, friction checks, monotonic cooldowns, and Device Owner enforcement live on Android.
2. **Hard on impulses, intentional on desktop.** Tightening rules applies immediately. Weakening any rule requires passing phone-verified boring friction (100-word exact typing challenge + monotonic cooldown) from your PC.
3. **No cloud MDM, no dashboard backdoors.** Uses public, non-configurable family DNS-over-TLS endpoints and direct signed HTTP over LAN/Tailscale.

## Repository Structure

```text
outswitch/
├── README.md
├── docs/
│   ├── architecture.md          # System architecture & locked-in engineering decisions
│   ├── protocol.md              # Wire format, Ed25519 auth, REST API, unlock & break-glass
│   ├── provisioning.md          # ADB Device Owner setup & Xiaomi/MIUI checklist
│   └── HANDOFF_v0.1.md          # Scoped v0.1 vertical-slice agent handoff brief
├── schemas/
│   ├── outswitch.example.toml   # Reference declarative config
│   └── test-vectors.json        # Shared Ed25519 + SHA-256 test vectors (v0.1)
├── android/                     # Kotlin Android Device Owner app
└── desktop/                     # Go core + CLI (Linux & Windows .exe); Wails GUI later
```

## Roadmap

- **v0.1 (Vertical Slice):** `testOnly="true"` Android Device Owner app, pure `PolicyReconciler` (Private DNS, hidden apps, Chrome Managed Configurations), Ed25519-authenticated Ktor HTTP server, and cross-platform Go CLI (`init`, `pair`, `status`, `apply`) compiling to Linux & `outswitch.exe`.
- **v0.2 (Friction & Schedules):** Phone-side monotonic policy diffing (`TIGHTEN` vs `LOOSEN`), 100-word typing challenge TUI, reboot-cancelling cooldown, `AlarmManager` schedules, and 72-hour break-glass recovery.
- **v0.3 (Surface Defense):** `AccessibilityService` for Instagram Reels & YouTube Shorts with liveness watchdog, plus auto-quarantine for newly installed browsers/VPNs.
- **v1.0 (Release):** Flip `testOnly="false"`, enable `DISALLOW_DEBUGGING_FEATURES`, verify break-glass recovery, and optionally wrap `desktop/core` in a Wails + React GUI.
