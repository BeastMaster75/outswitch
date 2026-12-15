#!/usr/bin/env bash
# Local gate: the same checks CI runs (.github/workflows/ci.yml), for the areas this branch changed.
#   scripts/gates.sh            changed areas vs. the merge base with origin/main
#   scripts/gates.sh --all      every area
#   scripts/gates.sh --strict   a SKIP (missing toolchain) counts as a failure (CI uses --all --strict)
set -uo pipefail
cd "$(git rev-parse --show-toplevel)" || exit 2
root="$PWD"

all=0 strict=0
for arg in "$@"; do
  case "$arg" in
    --all) all=1 ;;
    --strict) strict=1 ;;
    *) echo "usage: scripts/gates.sh [--all] [--strict]" >&2; exit 2 ;;
  esac
done

base="$(git merge-base HEAD origin/main 2>/dev/null || git merge-base HEAD main 2>/dev/null || echo HEAD)"
changed="$( { git diff --name-only "$base"; git diff --name-only --cached; git ls-files -o --exclude-standard; } | sort -u)"
touched() { [[ $all -eq 1 ]] || printf '%s\n' "$changed" | grep -Eq "$1"; }

declare -a names results notes
record() { names+=("$1"); results+=("$2"); notes+=("$3"); }
logdir="$(mktemp -d)"
trap 'rm -rf "$logdir"' EXIT

# run <name> <command...>: runs in the foreground, keeps the log, prints it on failure.
# Each check runs in a subshell so a check that changes directory cannot hide the next area.
run() {
  local name="$1"; shift
  if ( "$@" ) >"$logdir/$name.log" 2>&1; then
    record "$name" PASS ""
  else
    record "$name" FAIL "see output above"
    printf '\n===== %s FAILED =====\n' "$name" >&2
    tail -n 60 "$logdir/$name.log" >&2
  fi
}
skip() { record "$1" SKIP "$2"; }
na() { record "$1" n/a "$2"; }

# 1. Invariants (always)
run rules scripts/check-rules.sh

# 2. Shared test vectors are exactly what the generator produces
vectors_check() {
  local saved; saved="$(mktemp)"
  cp schemas/test-vectors.json "$saved"
  uv run --quiet --with cryptography python tools/testvectors/regen.py >/dev/null || { cp "$saved" schemas/test-vectors.json; return 1; }
  if ! cmp -s "$saved" schemas/test-vectors.json; then
    diff <(python3 -m json.tool "$saved") <(python3 -m json.tool schemas/test-vectors.json) | head -40
    cp "$saved" schemas/test-vectors.json
    echo "schemas/test-vectors.json is stale: run uv run --with cryptography tools/testvectors/regen.py and commit the result."
    return 1
  fi
}
if touched '^(schemas/|tools/testvectors/)'; then
  if command -v uv >/dev/null; then run vectors vectors_check; else skip vectors "uv not installed"; fi
else na vectors "unchanged"; fi

# 3. Repository tooling
tooling_check() {
  local f
  for f in scripts/*.sh .githooks/*; do bash -n "$f" || return 1; done
  if command -v shellcheck >/dev/null; then shellcheck -S warning scripts/*.sh .githooks/* || return 1; fi
  node --test scripts/*.test.mjs
}
if touched '^(scripts/|\.githooks/)'; then run tooling tooling_check; else na tooling "unchanged"; fi

# 4. Desktop (Go)
desktop_check() {
  cd "$root/desktop" || return 1
  local unformatted; unformatted="$(gofmt -l .)"
  [[ -z "$unformatted" ]] || { echo "gofmt needed: $unformatted"; return 1; }
  go vet ./... && go test ./... || return 1
  local out; out="$(mktemp -d)"
  GOOS=linux GOARCH=amd64 CGO_ENABLED=0 go build -o "$out/outswitch" ./cmd/outswitch &&
    GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -o "$out/outswitch.exe" ./cmd/outswitch
  local rc=$?; rm -rf "$out"; return $rc
}
if [[ ! -f desktop/go.mod ]]; then na desktop "desktop/ not created yet"
elif ! touched '^(desktop/|schemas/)'; then na desktop "unchanged"
elif ! command -v go >/dev/null; then skip desktop "go not installed (mise install)"
else run desktop desktop_check; fi

# 5. Android (Kotlin)
android_check() { cd "$root/android" && ./gradlew --no-daemon -q testDebugUnitTest lintDebug; }
if [[ ! -x android/gradlew ]]; then na android "android/ not created yet"
elif ! touched '^(android/|schemas/)'; then na android "unchanged"
elif [[ -z "${ANDROID_HOME:-}${ANDROID_SDK_ROOT:-}" ]]; then skip android "ANDROID_HOME not set"
else run android android_check; fi

# 6. Secret scan
if command -v gitleaks >/dev/null; then run gitleaks gitleaks detect --source . --no-banner --redact
else skip gitleaks "gitleaks not installed"; fi

# Summary
printf '\n| Gate | Result | Note |\n|---|---|---|\n'
failed=0
for i in "${!names[@]}"; do
  printf '| %s | %s | %s |\n' "${names[$i]}" "${results[$i]}" "${notes[$i]}"
  [[ "${results[$i]}" == FAIL ]] && failed=1
  [[ "${results[$i]}" == SKIP && $strict -eq 1 ]] && failed=1
done
[[ $failed -eq 0 ]] && echo "gates: OK" || echo "gates: FAILED"
exit $failed
