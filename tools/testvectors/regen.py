#!/usr/bin/env python3
"""Regenerate the derived fields of schemas/test-vectors.json.

Rebuilds the `example_config` case from schemas/outswitch.example.toml, then recomputes
every canonical_json / policy_hash and every valid signing case (body hash, signed message,
Ed25519 signature with key_a). Invalid signing cases and timestamp cases are left as is.

Needs Python 3.11+ (tomllib) and `pip install cryptography`.
"""
import base64, copy, hashlib, json, os, tomllib
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..")
TV = os.path.join(ROOT, "schemas", "test-vectors.json")
TOML = os.path.join(ROOT, "schemas", "outswitch.example.toml")


def canonical(obj):
    return json.dumps(obj, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def sha256_hex(b):
    return hashlib.sha256(b).hexdigest()


def diff_case(name, proposed, classification, weakened_fields=None):
    return {
        "name": name,
        "proposed": proposed,
        "response": {
            "classification": classification,
            "weakened_fields": sorted(set(weakened_fields or [])),
        },
    }


def build_policy_diff(example):
    identical = copy.deepcopy(example)

    dns_switch = copy.deepcopy(example)
    dns_switch["baseline"]["private_dns_host"] = "family-filter-dns.cleanbrowsing.org"

    tighten = copy.deepcopy(example)
    tighten["baseline"]["hidden_packages"].append("com.opera.browser")
    tighten["baseline"]["user_restrictions"].append("no_usb_file_transfer")
    tighten["baseline"]["chrome"]["url_blocklist"].append("facebook.com")
    tighten["friction"]["typing_words"] = 150
    tighten["friction"]["claim_window_minutes"] = 10

    promote = copy.deepcopy(example)
    promote["schedules"][0]["suspend_packages"].remove("com.instagram.android")
    promote["baseline"]["hidden_packages"].append("com.instagram.android")
    promote["schedules"][0]["extra_url_blocklist"].remove("*?tbm=isch")
    promote["baseline"]["chrome"]["url_blocklist"].append("*?tbm=isch")

    schedule_shift = copy.deepcopy(example)
    schedule_shift["schedules"][0]["start"] = "10:00"
    schedule_shift["schedules"][0]["end"] = "18:00"

    mixed = copy.deepcopy(example)
    mixed["baseline"]["hidden_packages"].append("com.opera.browser")
    mixed["friction"]["typing_words"] = 150
    mixed["friction"]["break_glass_claim_minutes"] = 60
    mixed["baseline"]["allowed_browsers"].append("com.sec.android.app.sbrowser")
    mixed["baseline"]["hidden_packages"].remove("com.zhiliaoapp.musically")
    mixed["baseline"]["chrome"]["force_youtube_restrict"] = 1
    mixed["friction"]["claim_window_minutes"] = 30
    mixed["schedules"][0]["start"] = "10:00"
    mixed["schedules"][0]["end"] = "18:00"

    return [
        diff_case("identical_noop", identical, "NOOP"),
        diff_case("neutral_dns_switch_tighten", dns_switch, "TIGHTEN_ONLY"),
        diff_case("tighten_baseline_and_friction", tighten, "TIGHTEN_ONLY"),
        diff_case("tighten_promote_schedule_to_baseline", promote, "TIGHTEN_ONLY"),
        diff_case("loosen_schedule_window_shift", schedule_shift, "LOOSEN_REQUIRED", ["schedules"]),
        diff_case(
            "mixed_loosen_required",
            mixed,
            "LOOSEN_REQUIRED",
            [
                "baseline.allowed_browsers",
                "baseline.chrome.force_youtube_restrict",
                "baseline.hidden_packages",
                "friction.claim_window_minutes",
                "schedules",
            ],
        ),
    ]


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

    tv["policy_diff"] = build_policy_diff(example)

    with open(TV, "w", encoding="utf-8") as f:
        f.write(json.dumps(tv, indent=2, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
