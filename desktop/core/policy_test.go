package core

import (
	"os"
	"testing"
)

const exampleConfigPath = "../../schemas/outswitch.example.toml"

func TestExampleConfigMatchesVector(t *testing.T) {
	data, err := os.ReadFile(exampleConfigPath)
	if err != nil {
		t.Fatalf("read %s: %v", exampleConfigPath, err)
	}
	doc, err := New(Options{}).ParsePolicyTOML(data)
	if err != nil {
		t.Fatalf("ParsePolicyTOML: %v", err)
	}
	want := exampleConfigVector(t)
	if string(doc.CanonicalJSON) != want.CanonicalJSON {
		t.Errorf("example config canonical JSON mismatch\n got: %s\nwant: %s", doc.CanonicalJSON, want.CanonicalJSON)
	}
	if doc.PolicyHash != want.PolicyHash {
		t.Errorf("example config policy_hash mismatch\n got: %s\nwant: %s", doc.PolicyHash, want.PolicyHash)
	}
}

func TestParsePolicyTOMLRejectsUnknownKeys(t *testing.T) {
	for name, toml := range map[string]string{
		"top-level":        "unknown_top = 1\n",
		"nested-table":     "[meta]\nschema_version = 1\nextra = 2\n",
		"chrome":           "[baseline.chrome]\ndns_over_https_mode = \"off\"\nwrong = true\n",
		"schedule":         "[[schedules]]\nname = \"x\"\nwrong = 1\n",
		"unknown-schedule": "[[schedule]]\nname = \"x\"\n",
	} {
		t.Run(name, func(t *testing.T) {
			if _, err := New(Options{}).ParsePolicyTOML([]byte(toml)); err == nil {
				t.Error("ParsePolicyTOML accepted an unknown key")
			}
		})
	}
}

func TestParsePolicyTOMLRejectsFloats(t *testing.T) {
	for name, toml := range map[string]string{
		"fractional":    "[friction]\ntyping_words = 1.5\n",
		"whole-float":   "[meta]\nschema_version = 2.0\n",
		"boolean-float": "[baseline.chrome]\nforce_google_safe_search = 1.0\n",
	} {
		t.Run(name, func(t *testing.T) {
			if _, err := New(Options{}).ParsePolicyTOML([]byte(toml)); err == nil {
				t.Error("ParsePolicyTOML accepted a float")
			}
		})
	}
}

func TestParsePolicyTOMLRejectsBadSyntax(t *testing.T) {
	if _, err := New(Options{}).ParsePolicyTOML([]byte("[meta\n")); err == nil {
		t.Error("ParsePolicyTOML accepted broken syntax")
	}
}
