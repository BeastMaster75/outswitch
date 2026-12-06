#!/usr/bin/env bash
# Pipeline step 4 gate (docs/rules.md "Spec Pipeline"): /speckit-tasks may run only after a cross-model
# plan review whose findings are all resolved and whose final hash matches the current plan.md.
set -euo pipefail

feature="${1:-}"
if [[ -z "$feature" ]]; then
  feature="$(sed -n 's/.*"feature_directory": *"\([^"]*\)".*/\1/p' .specify/feature.json 2>/dev/null || true)"
fi
[[ -n "$feature" ]] || { echo "plan-review-check: name the feature folder (specs/NNN-name)" >&2; exit 2; }

review="$feature/plan-review.md"
plan="$feature/plan.md"
fail() { echo "plan-review-check: $*" >&2; exit 1; }

[[ -f "$plan" ]] || fail "$plan is missing; run /speckit-plan first."
[[ -f "$review" ]] || fail "$review is missing; run /speckit-plan-review run."

field() { sed -n "s/^$1: *//p" "$review" | head -1; }
author="$(field 'Plan author')"
reviewer="$(field 'Reviewer')"
final="$(field 'Final plan sha256')"

[[ -n "$author" && -n "$reviewer" ]] || fail "Plan author and Reviewer lines are required."
family() { case "${1,,}" in *claude*|*opus*|*sonnet*) echo claude ;; *gemini*|*neon*|*hydrogen*|*plan-backup*) echo gemini ;; *glm*|*kimi*|*bedrock*) echo bedrock ;; *) echo "?" ;; esac; }
[[ "$(family "$author")" != "?" && "$(family "$reviewer")" != "?" ]] || fail "cannot tell the model family of author '$author' or reviewer '$reviewer'."
[[ "$(family "$author")" != "$(family "$reviewer")" ]] || fail "reviewer '$reviewer' is the same model family as the author '$author'; use the other planning family."

if grep -Eiq '^\|.*\|[[:space:]]*open[[:space:]]*\|[[:space:]]*$' "$review"; then
  fail "findings are still open:"$'\n'"$(grep -Ei '^\|.*\|[[:space:]]*open[[:space:]]*\|[[:space:]]*$' "$review")"
fi
grep -Eq '^\|[[:space:]]*[A-Za-z]*[0-9]+[[:space:]]*\|' "$review" || fail "no findings table rows found; a review with zero findings must still say so in a row (ID 0, Status fixed, 'none')."

[[ -n "$final" ]] || fail "add 'Final plan sha256: <hash>' after resolving every finding."
current="$(sha256sum "$plan" | cut -d' ' -f1)"
[[ "$final" == "$current" ]] || fail "plan.md changed after the review was closed (final $final, now $current). Re-review the change or update the hash only if the edit was a recorded fix."

echo "plan-review-check: OK ($author reviewed by $reviewer, plan $current)"
