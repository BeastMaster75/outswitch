# outswitch: rules for every agent

These rules apply to every AI agent working in this repository, whatever the tool or model, every time.
This file holds the always-rules. `docs/rules.md` holds the detail and `.specify/memory/constitution.md` the
principles. Human contributors follow [CONTRIBUTING.md](CONTRIBUTING.md).
Each rule lives in one place; other files link to it instead of copying it.

## Never

- Never push to `main`, merge a pull request, force-push a shared branch, create a tag or publish a release.
  Only the maintainer does these. Git hooks refuse commits on `main`.
- Never commit secrets: no Ed25519 private key, keystore, signing config or `.env`. Test keys come only from
  `schemas/test-vectors.json`.
- Never put a security finding in a public issue, PR or commit message. Report it to the maintainer
  privately ([SECURITY.md](SECURITY.md)).
- Never weaken an invariant from the constitution or `docs/rules.md` "Invariants" to make something work. If
  one blocks you, stop and report it.
- Never add AI attribution or co-author lines to commits. A commit message describes the change only.

## Plan first

- A roadmap milestone or any change to enforcement, the wire contract or the policy schema is spec work.
  Spec work follows the full pipeline in `docs/rules.md`, "Spec Pipeline". No code is written for a spec
  before its tasks pass `/speckit-analyze` and the maintainer approves them.
- Routine work goes on a short branch off `main` with no spec: bug fixes inside existing behaviour, docs,
  tests, tooling, refactors that change no behaviour. If the scope is unclear, ask the maintainer (in the
  issue) before creating any workflow artifact.
- `docs/architecture.md`, `docs/protocol.md` and `docs/provisioning.md` describe the system as it is now. A
  change that alters behaviour updates them in the same pull request.

## Every change

- **Checks, not memory.** Before calling work done, run `scripts/gates.sh` and follow
  `.agents/worker-finish.md`. Install the hooks once with `scripts/install-hooks.sh`. When a check fails,
  fix what it names and never silence it.
- A bug fix starts with a failing test (`.agents/skills/tdd`). Afterwards, `.agents/skills/correct` makes
  that class of mistake impossible to repeat.
- Enforcement on Android is proven on a real device, not only with fakes. Report what was checked on a
  device, what was not, and what was skipped.

## Maintainer overlay

- The maintainer keeps personal workflow rules (orchestration, model choice) outside the repository. If
  `~/.agents/outswitch/AGENTS.md` exists, read it and follow it too. Nobody else needs it.
