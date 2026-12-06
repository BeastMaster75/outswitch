#!/usr/bin/env bash
# Point git at the repository's hooks: no commits or pushes on main, invariant checks on commit,
# no AI attribution in messages, gates before push.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
chmod +x .githooks/* scripts/*.sh
git config core.hooksPath .githooks
echo "hooks installed (core.hooksPath=.githooks)"
