# Security Policy

outswitch enforces Device Owner policy on a phone and authenticates its desktop with Ed25519. A flaw in
authentication, replay protection, pairing, policy validation or the unlock cooldown can let someone bypass
the blocker or lock a user out of their phone.

## Reporting

Report vulnerabilities privately through GitHub's
[private vulnerability reporting](https://github.com/BeastMaster75/outswitch/security/advisories/new).
Do not open a public issue, pull request or discussion.

This covers code that is already on `main` or released. A security bug that an open pull request introduces may
be raised in that pull request's review, so it is fixed before it ships.

Include the affected version or commit, the steps to reproduce, and the impact. You will get an answer within
7 days. A fix is coordinated with you before anything is disclosed.

## Scope

In scope: the Android app, the desktop core and CLI, the wire protocol and the provisioning instructions.
Out of scope: the user deliberately bypassing their own blocker with physical access and a recovery-mode wipe.
That is the documented last-resort exit.
