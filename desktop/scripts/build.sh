#!/usr/bin/env bash
# Cross-compile the CLI for both desktop targets (docs/HANDOFF_v0.1.md) into desktop/dist/.
set -euo pipefail
cd "$(dirname "$0")/.."

mkdir -p dist
GOOS=linux   GOARCH=amd64 CGO_ENABLED=0 go build -o dist/outswitch     ./cmd/outswitch
GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -o dist/outswitch.exe ./cmd/outswitch
