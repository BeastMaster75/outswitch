#!/usr/bin/env bash
# Mechanical checks for the invariants in docs/rules.md "Invariants". Each failure names the rule, why it
# exists and the fix. Never silence a rule; if a plan legitimately renames a file, update the rule here and
# in docs/rules.md in the same change.
set -uo pipefail
cd "$(git rev-parse --show-toplevel)" || exit 2

status=0
files="$(git ls-files -co --exclude-standard)"

# fail <rule> <why and fix> <matches>
fail() {
  status=1
  printf '\n[check-rules] %s\n  %s\n%s\n' "$1" "$2" "$(printf '%s\n' "$3" | sed 's/^/    /')" >&2
}

# scan <file-filter-regex> <exclude-regex|-> <pattern>  -> prints file:line:text
scan() {
  local include="$1" exclude="$2" pattern="$3" list
  list="$(printf '%s\n' "$files" | grep -E "$include" || true)"
  [[ "$exclude" != "-" ]] && list="$(printf '%s\n' "$list" | grep -Ev "$exclude" || true)"
  [[ -z "$list" ]] && return 0
  printf '%s\n' "$list" | tr '\n' '\0' | xargs -0 grep -nE -- "$pattern" 2>/dev/null || true
}

android_main='^android/.*/src/main/.*\.kt$'
android_kt='^android/.*\.kt$'

# dpm-mutators: constitution IV. Only the reconciler (and its DPM gateway) may mutate device policy.
hits="$(scan "$android_main" '/(PolicyReconciler|DevicePolicyGateway)[A-Za-z]*\.kt$' \
  '\.(setApplicationHidden|setPackagesSuspended|addUserRestriction|clearUserRestriction|setApplicationRestrictions|setGlobalPrivateDns[A-Za-z]*|setUninstallBlocked|setUserControlDisabledPackages|setAutoTimeEnabled|setAutoTimeZoneEnabled|setPermittedAccessibilityServices|setLockTaskPackages|setPermissionGrantState)\(')"
[[ -n "$hits" ]] && fail dpm-mutators \
  "Only PolicyReconciler (via DevicePolicyGateway) may call DevicePolicyManager mutators (constitution IV). Compute the desired state and let reconcile() apply it." "$hits"

# clearDeviceOwnerApp is the single exception, and only in break-glass code.
hits="$(scan "$android_main" '/BreakGlass[A-Za-z]*\.kt$' 'clearDeviceOwnerApp\(')"
[[ -n "$hits" ]] && fail break-glass-only \
  "clearDeviceOwnerApp() is allowed only in BreakGlass*.kt (architecture.md §3)." "$hits"

# restriction-literals: UserManager values are not uniformly no_*; string literals drift silently.
hits="$(scan "$android_main" - '"(no_[a-z_]+|disallow_[a-z_]+)"')"
[[ -n "$hits" ]] && fail restriction-literals \
  "Use UserManager.DISALLOW_* constants, never restriction string literals (DISALLOW_CONFIG_PRIVATE_DNS is \"disallow_config_private_dns\")." "$hits"

# tink-only: java.security Ed25519 is missing below API 33 and minSdk is 30.
hits="$(scan "$android_kt" - 'getInstance\("(Ed25519|EdDSA)"|java\.security\.spec\.EdEC|java\.security\.interfaces\.EdEC')"
[[ -n "$hits" ]] && fail tink-only \
  "Ed25519 on Android must use Tink (Ed25519Verify with the raw 32-byte key), not java.security (constitution VI)." "$hits"

# chrome-bundle: putStringArray silently fails for Chrome's list policies.
hits="$(scan "$android_main" - 'putStringArray\(')"
[[ -n "$hits" ]] && fail chrome-bundle \
  "Chrome URLBlocklist/URLAllowlist must be bundle.putString(key, jsonArrayString); putStringArray fails silently on Android Chrome." "$hits"

# no-vpn-restriction: the VPN slot stays free for Tailscale (architecture.md §2).
hits="$(scan "$android_kt" - 'addUserRestriction\([^)]*(DISALLOW_CONFIG_VPN|no_config_vpn)')"
[[ -n "$hits" ]] && fail no-vpn-restriction \
  "DISALLOW_CONFIG_VPN is never set; Tailscale must keep working (architecture.md §2)." "$hits"

# core-io: constitution VII. desktop/core returns values and errors; the CLI does all I/O.
hits="$(scan '^desktop/core/.*\.go$' '_test\.go$' 'os\.(Stdin|Stdout|Stderr|Exit)\b|fmt\.Print|log\.(Print|Fatal|Panic)')"
[[ -n "$hits" ]] && fail core-io \
  "desktop/core must not read stdin, print, log or exit (constitution VII). Return a typed value or error from core.Service; let desktop/cmd print." "$hits"

# secrets: constitution VI. The PEM label is built from parts so this file does not match itself.
pem="-----BEGIN [A-Z ]*PRIVATE"" KEY-----"
hits="$(scan '.' - "$pem")"
keystores="$(printf '%s\n' "$files" | grep -Ei '\.(jks|keystore|p12|pfx)$' || true)"
[[ -n "$hits$keystores" ]] && fail secrets \
  "Private keys and keystores never enter the repository. Test keys come only from schemas/test-vectors.json." "$hits$keystores"

if [[ $status -eq 0 ]]; then echo "check-rules: OK"; fi
exit $status
