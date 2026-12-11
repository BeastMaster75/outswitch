package core

import "testing"

func TestCanonicalJSONVectors(t *testing.T) {
	for _, vec := range loadVectors(t).CanonicalJSON {
		t.Run(vec.Name, func(t *testing.T) {
			got, err := canonicalizeJSON(vec.Input)
			if err != nil {
				t.Fatalf("canonicalizeJSON: %v", err)
			}
			if string(got) != vec.CanonicalJSON {
				t.Errorf("canonical JSON mismatch\n got: %s\nwant: %s", got, vec.CanonicalJSON)
			}
			if hash := policyHash(got); hash != vec.PolicyHash {
				t.Errorf("policy_hash mismatch\n got: %s\nwant: %s", hash, vec.PolicyHash)
			}
		})
	}
}

func TestCanonicalJSONRejectsFloats(t *testing.T) {
	for _, in := range []string{
		`{"a": 1.5}`,
		`{"a": 1.0}`,
		`{"a": -0.5}`,
		`{"a": 1e3}`,
		`{"a": {"b": [1, 2.5]}}`,
	} {
		if _, err := canonicalizeJSON([]byte(in)); err == nil {
			t.Errorf("canonicalizeJSON(%s) accepted a float", in)
		}
	}
}
