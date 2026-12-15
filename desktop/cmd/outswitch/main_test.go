package main

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func runCLI(t *testing.T, args ...string) (int, string, string) {
	t.Helper()
	var stdout, stderr bytes.Buffer
	code := run(args, &stdout, &stderr)
	return code, stdout.String(), stderr.String()
}

func TestUsageErrors(t *testing.T) {
	for _, c := range []struct {
		name string
		args []string
	}{
		{"no-args", nil},
		{"unknown-command", []string{"frobnicate"}},
		{"unknown-flag", []string{"status", "--port", "9"}},
		{"unexpected-arg", []string{"status", "--host", "h", "extra"}},
		{"missing-host", []string{"status"}},
		{"missing-host-apply", []string{"apply"}},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Setenv("OUTSWITCH_HOST", "")
			code, _, _ := runCLI(t, c.args...)
			if code != 2 {
				t.Errorf("run(%v) = %d, want 2", c.args, code)
			}
		})
	}
}

func TestHelpExitsZero(t *testing.T) {
	for _, args := range [][]string{{"help"}, {"-h"}, {"--help"}, {"init", "-h"}} {
		code, _, _ := runCLI(t, args...)
		if code != 0 {
			t.Errorf("run(%v) = %d, want 0", args, code)
		}
	}
}

// TestHostPrecedence pins the one rule: --host wins, then OUTSWITCH_HOST (issue #10).
func TestHostPrecedence(t *testing.T) {
	t.Setenv("OUTSWITCH_HOST", "env.example")
	if got, err := resolveHost("flag.example"); err != nil || got != "flag.example" {
		t.Errorf("resolveHost(flag) = %q, %v; want flag.example, nil", got, err)
	}
	if got, err := resolveHost(""); err != nil || got != "env.example" {
		t.Errorf("resolveHost(empty flag) = %q, %v; want env.example, nil", got, err)
	}
	t.Setenv("OUTSWITCH_HOST", "")
	if _, err := resolveHost(""); err == nil {
		t.Error("resolveHost with neither flag nor env succeeded, want a usage error")
	}
}

func TestStatusUsesHostFromEnv(t *testing.T) {
	// Port 8443 on loopback with nothing listening: the request fails fast and the
	// command reports a runtime error (exit 1), not a usage error.
	t.Setenv("OUTSWITCH_HOST", "127.0.0.1")
	code, _, stderr := runCLI(t, "status")
	if code != 1 {
		t.Errorf("status with an unreachable host = %d, want 1 (stderr: %s)", code, stderr)
	}
}

func TestInitWritesStarterAndRefusesOverwrite(t *testing.T) {
	path := filepath.Join(t.TempDir(), "outswitch.toml")
	code, stdout, stderr := runCLI(t, "init", "--config", path)
	if code != 0 {
		t.Fatalf("init = %d, want 0 (stderr: %s)", code, stderr)
	}
	if !strings.Contains(stdout, "wrote "+path) {
		t.Errorf("init output %q does not name the written file", stdout)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Contains(data, []byte("schema_version = 1")) {
		t.Error("init did not write the starter config")
	}
	code, _, _ = runCLI(t, "init", "--config", path)
	if code != 1 {
		t.Errorf("second init = %d, want 1", code)
	}
}

func TestApplyBadConfigIsARuntimeError(t *testing.T) {
	path := filepath.Join(t.TempDir(), "broken.toml")
	if err := os.WriteFile(path, []byte("[meta\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	code, _, stderr := runCLI(t, "apply", "--host", "phone", "--config", path)
	if code != 1 {
		t.Errorf("apply with broken TOML = %d, want 1", code)
	}
	if !strings.Contains(stderr, "parse outswitch.toml") {
		t.Errorf("apply error %q does not mention the TOML parse failure", stderr)
	}
}

func TestApplyMissingConfigIsARuntimeError(t *testing.T) {
	code, _, stderr := runCLI(t, "apply", "--host", "phone", "--config",
		filepath.Join(t.TempDir(), "absent.toml"))
	if code != 1 {
		t.Errorf("apply with a missing config = %d, want 1", code)
	}
	if !strings.Contains(stderr, "read") {
		t.Errorf("apply error %q does not mention the read failure", stderr)
	}
}
