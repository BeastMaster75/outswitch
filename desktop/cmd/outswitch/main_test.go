package main

import (
	"bytes"
	"crypto/ed25519"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/BeastMaster75/outswitch/desktop/core"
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
		{"missing-host-diff", []string{"diff"}},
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

func TestDiffUsesHostFromEnv(t *testing.T) {
	cfg := filepath.Join(t.TempDir(), "outswitch.toml")
	if code, _, stderr := runCLI(t, "init", "--config", cfg); code != 0 {
		t.Fatalf("init = %d (stderr: %s)", code, stderr)
	}
	t.Setenv("OUTSWITCH_HOST", "127.0.0.1")
	code, _, stderr := runCLI(t, "diff", "--config", cfg)
	if code != 1 {
		t.Errorf("diff with an unreachable host = %d, want 1 (stderr: %s)", code, stderr)
	}
}

func TestDiffBadAndMissingConfigAreRuntimeErrors(t *testing.T) {
	badPath := filepath.Join(t.TempDir(), "broken.toml")
	if err := os.WriteFile(badPath, []byte("[meta\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	code, _, stderr := runCLI(t, "diff", "--host", "phone", "--config", badPath)
	if code != 1 {
		t.Errorf("diff with broken TOML = %d, want 1", code)
	}
	if !strings.Contains(stderr, "parse outswitch.toml") {
		t.Errorf("diff error %q does not mention the TOML parse failure", stderr)
	}

	code, _, stderr = runCLI(t, "diff", "--host", "phone", "--config",
		filepath.Join(t.TempDir(), "absent.toml"))
	if code != 1 {
		t.Errorf("diff with a missing config = %d, want 1", code)
	}
	if !strings.Contains(stderr, "read") {
		t.Errorf("diff error %q does not mention the read failure", stderr)
	}
}

func TestCmdDiffPrintsClassificationAndWeakenedFields(t *testing.T) {
	rawVec, err := os.ReadFile(filepath.Join("..", "..", "..", "schemas", "test-vectors.json"))
	if err != nil {
		t.Fatal(err)
	}
	var tv struct {
		Ed25519 struct {
			KeyA struct {
				SeedHex string `json:"seed_hex"`
			} `json:"key_a"`
		} `json:"ed25519"`
	}
	if err := json.Unmarshal(rawVec, &tv); err != nil {
		t.Fatal(err)
	}
	seed, err := hex.DecodeString(tv.Ed25519.KeyA.SeedHex)
	if err != nil {
		t.Fatal(err)
	}
	keyDir := t.TempDir()
	if err := os.WriteFile(filepath.Join(keyDir, "ed25519.key"), ed25519.NewKeyFromSeed(seed), 0o600); err != nil {
		t.Fatal(err)
	}
	cfgPath := filepath.Join(t.TempDir(), "outswitch.toml")
	if err := core.New(core.Options{}).InitConfig(cfgPath); err != nil {
		t.Fatal(err)
	}

	for _, c := range []struct {
		name    string
		body    string
		wantOut []string
	}{
		{
			name:    "noop",
			body:    `{"classification":"NOOP","weakened_fields":[]}`,
			wantOut: []string{"classification: NOOP", "weakened_fields: none"},
		},
		{
			name:    "unreadable stored policy",
			body:    `{"classification":"LOOSEN_REQUIRED","weakened_fields":[]}`,
			wantOut: []string{"classification: LOOSEN_REQUIRED", "weakened_fields: unknown (the phone cannot read its stored policy)"},
		},
		{
			name:    "loosen",
			body:    `{"classification":"LOOSEN_REQUIRED","weakened_fields":["baseline.hidden_packages","schedules"]}`,
			wantOut: []string{"classification: LOOSEN_REQUIRED", "baseline.hidden_packages", "schedules"},
		},
	} {
		t.Run(c.name, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.Method != http.MethodPost || r.URL.Path != "/v1/policy/diff" {
					t.Errorf("unexpected request %s %s", r.Method, r.URL.Path)
				}
				w.WriteHeader(http.StatusOK)
				fmt.Fprint(w, c.body)
			}))
			defer srv.Close()

			u, err := url.Parse(srv.URL)
			if err != nil {
				t.Fatal(err)
			}
			port, err := strconv.Atoi(u.Port())
			if err != nil {
				t.Fatal(err)
			}
			svc := core.New(core.Options{KeyDir: keyDir, Port: port})
			var stdout, stderr bytes.Buffer
			if err := cmdDiff(svc, []string{"--host", "127.0.0.1", "--config", cfgPath}, &stdout, &stderr); err != nil {
				t.Fatalf("cmdDiff: %v (stderr: %s)", err, stderr.String())
			}
			out := stdout.String()
			for _, want := range c.wantOut {
				if !strings.Contains(out, want) {
					t.Errorf("stdout %q missing %q", out, want)
				}
			}
		})
	}
}
