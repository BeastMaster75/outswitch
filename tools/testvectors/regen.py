#!/usr/bin/env python3
"""Regenerate the derived fields of schemas/test-vectors.json.

Rebuilds the `example_config` case from schemas/outswitch.example.toml, then recomputes
every canonical_json / policy_hash and every valid signing case (body hash, signed message,
Ed25519 signature with key_a). Invalid signing cases and timestamp cases are left as is.

Needs Python 3.11+ (tomllib) and `pip install cryptography`.
"""
import base64, hashlib, json, os, tomllib
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..")
TV = os.path.join(ROOT, "schemas", "test-vectors.json")
TOML = os.path.join(ROOT, "schemas", "outswitch.example.toml")


def canonical(obj):
    return json.dumps(obj, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def sha256_hex(b):
    return hashlib.sha256(b).hexdigest()


def main():
    tv = json.load(open(TV, encoding="utf-8"))
    with open(TOML, "rb") as f:
        example = tomllib.load(f)

    canon = {}
    for case in tv["canonical_json"]:
        if case["name"] == "example_config":
            case["input"] = example
        cj = canonical(case["input"])
        case["canonical_json"] = cj
        case["policy_hash"] = sha256_hex(cj.encode())
        canon[case["name"]] = cj

    key = Ed25519PrivateKey.from_private_bytes(bytes.fromhex(tv["ed25519"]["key_a"]["seed_hex"]))
    for case in tv["signing"]["valid"]:
        if case["path"] == "/v1/policy/apply":
            case["body_utf8"] = canon["example_config"]
        body_hash = sha256_hex(case["body_utf8"].encode())
        msg = "\n".join([case["method"], case["path"], case["timestamp"], case["nonce"], body_hash])
        case["body_sha256"] = body_hash
        case["signed_message"] = msg
        case["signature_b64"] = base64.b64encode(key.sign(msg.encode())).decode()

    with open(TV, "w", encoding="utf-8") as f:
        f.write(json.dumps(tv, indent=2, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
