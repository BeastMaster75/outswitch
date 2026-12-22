package core

import (
	"bytes"
	"crypto/ed25519"
	"encoding/base64"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"testing"
)

func newTestService(t *testing.T) *Service {
	t.Helper()
	// The nested directory is the one the service must create with 0700.
	return New(Options{KeyDir: filepath.Join(t.TempDir(), "outswitch")})
}

func TestGenerateKeypair(t *testing.T) {
	svc := newTestService(t)
	pubB64, err := svc.GenerateKeypair()
	if err != nil {
		t.Fatalf("GenerateKeypair: %v", err)
	}
	pub, err := base64.StdEncoding.DecodeString(pubB64)
	if err != nil {
		t.Fatalf("public key is not standard Base64: %v", err)
	}
	if len(pub) != ed25519.PublicKeySize {
		t.Fatalf("public key is %d bytes, want %d", len(pub), ed25519.PublicKeySize)
	}

	path, err := svc.keyPath()
	if err != nil {
		t.Fatal(err)
	}
	if runtime.GOOS != "windows" {
		info, err := os.Stat(path)
		if err != nil {
			t.Fatal(err)
		}
		if perm := info.Mode().Perm(); perm != 0o600 {
			t.Errorf("key file mode is %o, want 600", perm)
		}
		dirInfo, err := os.Stat(filepath.Dir(path))
		if err != nil {
			t.Fatal(err)
		}
		if perm := dirInfo.Mode().Perm(); perm != 0o700 {
			t.Errorf("key directory mode is %o, want 700", perm)
		}
	}

	priv, err := svc.LoadPrivateKey()
	if err != nil {
		t.Fatalf("LoadPrivateKey: %v", err)
	}
	if got := base64.StdEncoding.EncodeToString(priv.Public().(ed25519.PublicKey)); got != pubB64 {
		t.Errorf("loaded key pairs with %s, want %s", got, pubB64)
	}
	// Sign/verify round-trip proves the stored key is usable, not just well-formed.
	msg := []byte("roundtrip")
	sig := ed25519.Sign(priv, msg)
	if !ed25519.Verify(priv.Public().(ed25519.PublicKey), msg, sig) {
		t.Error("signature from the stored key does not verify")
	}
}

func TestGenerateKeypairRefusesOverwrite(t *testing.T) {
	svc := newTestService(t)
	if _, err := svc.GenerateKeypair(); err != nil {
		t.Fatalf("first GenerateKeypair: %v", err)
	}
	path, err := svc.keyPath()
	if err != nil {
		t.Fatal(err)
	}
	before, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := svc.GenerateKeypair(); !errors.Is(err, ErrKeyExists) {
		t.Errorf("second GenerateKeypair returned %v, want ErrKeyExists", err)
	}
	after, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(before, after) {
		t.Error("the existing key file was modified")
	}
}

func TestLoadPrivateKeyMissing(t *testing.T) {
	svc := newTestService(t)
	if _, err := svc.LoadPrivateKey(); !errors.Is(err, ErrNoKey) {
		t.Errorf("LoadPrivateKey returned %v, want ErrNoKey", err)
	}
	if _, err := svc.PublicKeyB64(); !errors.Is(err, ErrNoKey) {
		t.Errorf("PublicKeyB64 returned %v, want ErrNoKey", err)
	}
}

func TestPublicKeyB64MatchesStoredKey(t *testing.T) {
	svc := newTestService(t)
	pubB64, err := svc.GenerateKeypair()
	if err != nil {
		t.Fatalf("GenerateKeypair: %v", err)
	}
	got, err := svc.PublicKeyB64()
	if err != nil {
		t.Fatalf("PublicKeyB64: %v", err)
	}
	if got != pubB64 {
		t.Errorf("PublicKeyB64 returned %s, want %s", got, pubB64)
	}
}

func TestLoadPrivateKeyRejectsWrongSize(t *testing.T) {
	svc := newTestService(t)
	path, err := svc.keyPath()
	if err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("short"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := svc.LoadPrivateKey(); err == nil {
		t.Error("LoadPrivateKey accepted a key of the wrong size")
	}
}

func TestNewUUIDv4(t *testing.T) {
	seen := make(map[string]bool)
	for i := 0; i < 100; i++ {
		n, err := newUUIDv4()
		if err != nil {
			t.Fatalf("newUUIDv4: %v", err)
		}
		if seen[n] {
			t.Fatalf("duplicate nonce %s", n)
		}
		seen[n] = true
		// 4 marks the version, 8/9/a/b the RFC 4122 variant.
		if len(n) != 36 || n[14] != '4' || !(n[19] == '8' || n[19] == '9' || n[19] == 'a' || n[19] == 'b') {
			t.Errorf("nonce %s is not a UUIDv4", n)
		}
	}
	// The default Options use this source; a sampled SignRequest must carry one.
	svc := New(Options{})
	ts := svc.now().Unix()
	nonce, err := svc.newNonce()
	if err != nil {
		t.Fatal(err)
	}
	if nonce == "" || ts == 0 {
		t.Error("default clock or nonce source is not wired up")
	}
}
