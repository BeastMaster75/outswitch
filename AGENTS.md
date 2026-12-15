# outswitch: rules for every agent

These rules apply to every AI agent working in this repository. More detail is in [CONTRIBUTING.md](CONTRIBUTING.md) and [docs/rules.md](docs/rules.md).

## Never

- Never push to `main`, merge a pull request, force-push a shared branch, create a tag or publish a release. Git hooks refuse commits on `main`.
- Never commit secrets: no Ed25519 private key, keystore, signing config or `.env`. Test keys come only from `schemas/test-vectors.json`.
- Never put a vulnerability in code that is already on `main` or released in a public issue, PR or commit message.
  Report it privately ([SECURITY.md](SECURITY.md)). A security bug that an open pull request introduces may be raised
  in that pull request's review, so it is fixed before it ships.
- Never weaken an invariant from [docs/principles.md](docs/principles.md) or [docs/rules.md](docs/rules.md) to make something work. If one blocks you, stop and report it.
- Never add AI attribution or co-author lines to commits. A commit message describes the change only.

## How to work

- Read [CONTRIBUTING.md](CONTRIBUTING.md) and [docs/principles.md](docs/principles.md) before making changes.
- Write a failing test before fixing a bug.
- Run `scripts/gates.sh` and fix what it names; never silence a check.
- Update `docs/architecture.md`, `docs/protocol.md` and `docs/provisioning.md` in the same change when behaviour changes.
- Report which on-device checks were run and which were not; enforcement on Android is proven on a real device, not only with fakes.
