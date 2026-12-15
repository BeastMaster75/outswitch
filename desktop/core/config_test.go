package core

import (
	"bytes"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

// TestEmbeddedExampleMatchesSchemaFile pins desktop/core/example.toml to
// schemas/outswitch.example.toml byte for byte: //go:embed cannot reach above the module.
func TestEmbeddedExampleMatchesSchemaFile(t *testing.T) {
	data, err := os.ReadFile(exampleConfigPath)
	if err != nil {
		t.Fatalf("read %s: %v", exampleConfigPath, err)
	}
	if !bytes.Equal(data, exampleTOML) {
		t.Errorf("desktop/core/example.toml differs from %s; copy the file again", exampleConfigPath)
	}
}

func TestConfigPath(t *testing.T) {
	dir := t.TempDir()
	svc := New(Options{ConfigDir: dir})
	path, err := svc.ConfigPath()
	if err != nil {
		t.Fatalf("ConfigPath: %v", err)
	}
	if want := filepath.Join(dir, configFileName); path != want {
		t.Errorf("ConfigPath = %q, want %q", path, want)
	}
}

func TestInitConfigWritesStarterAndRefusesOverwrite(t *testing.T) {
	svc := New(Options{ConfigDir: t.TempDir()})
	path, err := svc.ConfigPath()
	if err != nil {
		t.Fatalf("ConfigPath: %v", err)
	}
	if err := svc.InitConfig(path); err != nil {
		t.Fatalf("InitConfig: %v", err)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(data, exampleTOML) {
		t.Error("written config is not the starter example.toml byte for byte")
	}
	if err := svc.InitConfig(path); !errors.Is(err, ErrConfigExists) {
		t.Errorf("second InitConfig returned %v, want ErrConfigExists", err)
	}
	after, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(data, after) {
		t.Error("the existing config was modified")
	}
}

func TestInitConfigRefusesAFileThatAppearedMeanwhile(t *testing.T) {
	svc := New(Options{})
	path := filepath.Join(t.TempDir(), configFileName)
	if err := os.WriteFile(path, []byte("user edit"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := svc.InitConfig(path); !errors.Is(err, ErrConfigExists) {
		t.Errorf("InitConfig over an existing file returned %v, want ErrConfigExists", err)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if string(data) != "user edit" {
		t.Error("the existing file was overwritten")
	}
}

func TestParsePolicyFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), configFileName)
	if err := os.WriteFile(path, exampleTOML, 0o600); err != nil {
		t.Fatal(err)
	}
	doc, err := New(Options{}).ParsePolicyFile(path)
	if err != nil {
		t.Fatalf("ParsePolicyFile: %v", err)
	}
	want := exampleConfigVector(t)
	if string(doc.CanonicalJSON) != want.CanonicalJSON {
		t.Errorf("canonical JSON\n got: %s\nwant: %s", doc.CanonicalJSON, want.CanonicalJSON)
	}
	if doc.PolicyHash != want.PolicyHash {
		t.Errorf("policy_hash\n got: %s\nwant: %s", doc.PolicyHash, want.PolicyHash)
	}
}

func TestParsePolicyFileMissing(t *testing.T) {
	path := filepath.Join(t.TempDir(), "absent.toml")
	if _, err := New(Options{}).ParsePolicyFile(path); err == nil {
		t.Error("ParsePolicyFile accepted a missing file")
	}
}
