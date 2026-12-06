#!/usr/bin/env bash
# Pipeline step 4 gate (docs/rules.md "Spec Pipeline"): /speckit-tasks may run only after an independent
# plan review whose findings are all resolved and whose final hash matches the current plan.md.
# Independent: a person other than the author, or a model from a different family than a model author.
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
family() { case "${1,,}" in *"(human)"*) echo human ;; *claude*|*opus*|*sonnet*|*haiku*) echo claude ;; *gemini*|*neon*|*hydrogen*) echo gemini ;; *gpt*|*openai*|*codex*) echo openai ;; *glm*|*kimi*|*bedrock*) echo bedrock ;; *) echo "?" ;; esac; }
name() { local n="${1,,}"; n="${n%(human)}"; echo "${n%"${n##*[![:space:]]}"}"; }
af="$(family "$author")" rf="$(family "$reviewer")"
[[ "$af" != "?" && "$rf" != "?" ]] || fail "cannot tell who wrote or reviewed the plan ('$author', '$reviewer'): name the model (e.g. claude-opus) or mark a person with '(human)'."
if [[ "$af" == human && "$rf" == human ]]; then
  [[ "$(name "$author")" != "$(name "$reviewer")" ]] || fail "'$reviewer' reviewed their own plan; the reviewer must be someone else."
elif [[ "$af" != human && "$rf" != human ]]; then
  [[ "$af" != "$rf" ]] || fail "reviewer '$reviewer' is the same model family as the author '$author'; use a different family or a person."
fi

if grep -Eiq '^\|.*\|[[:space:]]*open[[:space:]]*\|[[:space:]]*$' "$review"; then
  fail "findings are still open:"$'\n'"$(grep -Ei '^\|.*\|[[:space:]]*open[[:space:]]*\|[[:space:]]*$' "$review")"
fi
grep -Eq '^\|[[:space:]]*[A-Za-z]*[0-9]+[[:space:]]*\|' "$review" || fail "no findings table rows found; a review with zero findings must still say so in a row (ID 0, Status fixed, 'none')."

[[ -n "$final" ]] || fail "add 'Final plan sha256: <hash>' after resolving every finding."
current="$(sha256sum "$plan" | cut -d' ' -f1)"
[[ "$final" == "$current" ]] || fail "plan.md changed after the review was closed (final $final, now $current). Re-review the change or update the hash only if the edit was a recorded fix."

echo "plan-review-check: OK ($author reviewed by $reviewer, plan $current)"
