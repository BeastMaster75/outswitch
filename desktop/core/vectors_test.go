package core

import (
	"encoding/json"
	"os"
	"testing"
)

// Both sides of the contract load the same file from the repository root; neither keeps a
// private copy (docs/rules.md "Testing").
const vectorsPath = "../../schemas/test-vectors.json"

type keyVector struct {
	SeedHex      string `json:"seed_hex"`
	PublicKeyB64 string `json:"public_key_b64"`
	PublicKeyHex string `json:"public_key_hex"`
}

type canonicalVector struct {
	Name          string          `json:"name"`
	Input         json.RawMessage `json:"input"`
	CanonicalJSON string          `json:"canonical_json"`
	PolicyHash    string          `json:"policy_hash"`
}

type signingValidVector struct {
	Name          string `json:"name"`
	Method        string `json:"method"`
	Path          string `json:"path"`
	Timestamp     string `json:"timestamp"`
	Nonce         string `json:"nonce"`
	BodyUTF8      string `json:"body_utf8"`
	BodySHA256    string `json:"body_sha256"`
	SignedMessage string `json:"signed_message"`
	SignatureB64  string `json:"signature_b64"`
}

type signingInvalidVector struct {
	Name          string `json:"name"`
	Reason        string `json:"reason"`
	PublicKeyB64  string `json:"public_key_b64"`
	SignedMessage string `json:"signed_message"`
	SignatureB64  string `json:"signature_b64"`
	ExpectedValid bool   `json:"expected_valid"`
}

type policyDiffVector struct {
	Name     string          `json:"name"`
	Proposed json.RawMessage `json:"proposed"`
	Response DiffResult      `json:"response"`
}

type vectors struct {
	CanonicalJSON []canonicalVector `json:"canonical_json"`
	Ed25519       struct {
		KeyA keyVector `json:"key_a"`
		KeyB keyVector `json:"key_b"`
		// RFC 8032 section 7.1 TEST 1: the empty-message signature under key_a.
		RFC8032Test1SignatureHex string `json:"rfc8032_test1_empty_message_signature_hex"`
	} `json:"ed25519"`
	Signing struct {
		Signer  string                 `json:"signer"`
		Valid   []signingValidVector   `json:"valid"`
		Invalid []signingInvalidVector `json:"invalid"`
	} `json:"signing"`
	PolicyDiff []policyDiffVector `json:"policy_diff"`
}

func loadVectors(t *testing.T) *vectors {
	t.Helper()
	data, err := os.ReadFile(vectorsPath)
	if err != nil {
		t.Fatalf("read %s: %v", vectorsPath, err)
	}
	var v vectors
	if err := json.Unmarshal(data, &v); err != nil {
		t.Fatalf("parse %s: %v", vectorsPath, err)
	}
	return &v
}

// exampleConfigVector is the canonical_json case that schemas/outswitch.example.toml must
// reproduce byte for byte.
func exampleConfigVector(t *testing.T) canonicalVector {
	t.Helper()
	for _, c := range loadVectors(t).CanonicalJSON {
		if c.Name == "example_config" {
			return c
		}
	}
	t.Fatal("example_config vector missing from " + vectorsPath)
	return canonicalVector{}
}
