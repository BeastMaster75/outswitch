<h1 align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/brand/svg/banner-dark.svg">
    <img alt="outswitch" src="assets/brand/svg/banner-light.svg" width="100%">
  </picture>
</h1>

An open-source, tamper-resistant Android Device Owner distraction blocker controlled from a cross-platform desktop client (Linux & Windows `.exe`).

## Core Philosophy

1. **The phone is the sole source of truth; the desktop is an untrusted remote.** All policy diffing, friction checks, monotonic cooldowns, and Device Owner enforcement live on Android.
2. **Hard on impulses, intentional on desktop.** Tightening rules applies immediately. Weakening any rule requires a 100-word typing challenge on your PC (a deliberate speed bump) followed by a phone-enforced monotonic cooldown (the real guarantee).
3. **No cloud MDM, no dashboard backdoors.** Uses public, non-configurable family DNS-over-TLS endpoints and direct signed HTTP over LAN/Tailscale.

## Repository Structure

```text
outswitch/
├── README.md
├── AGENTS.md                    # Rules for AI agents (CLAUDE.md points here)
├── CONTRIBUTING.md              # How to contribute: branches, pull requests, checks
├── SECURITY.md                  # Private vulnerability reporting
├── mise.toml                    # Pinned toolchain (Go, Java, uv, gitleaks)
├── .specify/                    # Spec Kit: constitution, templates, pipeline hooks
├── specs/                       # One spec per milestone (001-vertical-slice, ...)
├── scripts/                     # gates.sh (local CI), check-rules.sh (invariants), hooks
├── assets/brand/                # Logo, app icons & banners for every platform (see docs/brand.md)
├── docs/
│   ├── brand.md                 # Logo usage, colours, typography, per-platform icon map
│   ├── architecture.md          # System architecture & locked-in engineering decisions
│   ├── protocol.md              # Wire format, Ed25519 auth, REST API, unlock & break-glass
│   ├── provisioning.md          # ADB Device Owner setup & Xiaomi/MIUI checklist
│   ├── rules.md                 # Engineering workflow: spec pipeline, invariants, testing, agents
│   └── HANDOFF_v0.1.md          # Scoped v0.1 vertical-slice agent handoff brief
├── schemas/
│   ├── outswitch.example.toml   # Reference declarative config
│   └── test-vectors.json        # Shared Ed25519 + SHA-256 test vectors (v0.1)
├── tools/brand/                 # Generator for everything in assets/brand/
├── tools/testvectors/           # Regenerates derived fields of schemas/test-vectors.json
├── android/                     # Kotlin Android Device Owner app
└── desktop/                     # Go core + CLI (Linux & Windows .exe); Wails GUI later
```

## Development

Every roadmap milestone is planned before it is built: spec, clarify, plan, independent plan review, tasks,
analysis and maintainer approval (see [docs/rules.md](docs/rules.md)). Run `mise install`, then
`scripts/install-hooks.sh` once, and `scripts/gates.sh` before opening a pull request.
See [CONTRIBUTING.md](CONTRIBUTING.md).

## Roadmap

- **v0.1 (Vertical Slice):** `testOnly="true"` Android Device Owner app, pure `PolicyReconciler` (Private DNS, hidden apps, hardcoded restriction floor, Chrome Managed Configurations), Ed25519-authenticated (Tink) Ktor HTTP server, 15-minute periodic reconcile backstop, friction-bounds validation, and cross-platform Go CLI (`init`, `pair`, `status`, `apply`) compiling to Linux & `outswitch.exe`.
- **v0.2 (Friction & Schedules):** Phone-side monotonic policy diffing (`TIGHTEN` vs `LOOSEN`, per-key friction direction, minute-of-week schedule comparison), 100-word typing challenge TUI, reboot-cancelling cooldown, `AlarmManager` schedules, and 72-hour break-glass recovery.
- **v0.3 (Surface Defense):** `AccessibilityService` for Instagram Reels & YouTube Shorts with heartbeat liveness watchdog, plus quarantine of all installed browsers/VPNs (pre-installed OEM browsers included) outside the allowlists.
- **v1.0 (Release):** Flip `testOnly="false"`, enable `DISALLOW_DEBUGGING_FEATURES`, verify break-glass recovery, add the signed `/v1/app/update` self-update path, and optionally wrap `desktop/core` in a Wails + React GUI.
