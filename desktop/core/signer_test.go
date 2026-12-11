package core

import (
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"strconv"
	"testing"
	"time"
)

func keyFromSeed(t *testing.T, seedHex string) ed25519.PrivateKey {
	t.Helper()
	seed, err := hex.DecodeString(seedHex)
	if err != nil {
		t.Fatalf("decode seed: %v", err)
	}
	return ed25519.NewKeyFromSeed(seed)
}

// TestEd25519KeyVectors derives both vector public keys from their RFC 8032 seeds and
// reproduces the empty-message TEST 1 signature.
func TestEd25519KeyVectors(t *testing.T) {
	v := loadVectors(t)
	for _, name := range []string{"key_a", "key_b"} {
		var kv keyVector
		switch name {
		case "key_a":
			kv = v.Ed25519.KeyA
		case "key_b":
			kv = v.Ed25519.KeyB
		}
		t.Run(name, func(t *testing.T) {
			priv := keyFromSeed(t, kv.SeedHex)
			pub := priv.Public().(ed25519.PublicKey)
			if got := hex.EncodeToString(pub); got != kv.PublicKeyHex {
				t.Errorf("public key hex\n got: %s\nwant: %s", got, kv.PublicKeyHex)
			}
			if got := base64.StdEncoding.EncodeToString(pub); got != kv.PublicKeyB64 {
				t.Errorf("public key b64\n got: %s\nwant: %s", got, kv.PublicKeyB64)
			}
		})
	}
	sig := ed25519.Sign(keyFromSeed(t, v.Ed25519.KeyA.SeedHex), []byte{})
	if got := hex.EncodeToString(sig); got != v.Ed25519.RFC8032Test1SignatureHex {
		t.Errorf("RFC 8032 TEST 1 signature\n got: %s\nwant: %s", got, v.Ed25519.RFC8032Test1SignatureHex)
	}
}

func TestSignRequestValidVectors(t *testing.T) {
	v := loadVectors(t)
	for _, vec := range v.Signing.Valid {
		t.Run(vec.Name, func(t *testing.T) {
			var seedHex string
			switch v.Signing.Signer {
			case "key_a":
				seedHex = v.Ed25519.KeyA.SeedHex
			case "key_b":
				seedHex = v.Ed25519.KeyB.SeedHex
			default:
				t.Fatalf("unknown signer %q", v.Signing.Signer)
			}
			ts, err := strconv.ParseInt(vec.Timestamp, 10, 64)
			if err != nil {
				t.Fatalf("vector timestamp %q: %v", vec.Timestamp, err)
			}
			svc := New(Options{
				Now:      func() time.Time { return time.Unix(ts, 0).UTC() },
				NewNonce: func() (string, error) { return vec.Nonce, nil },
			})
			body := []byte(vec.BodyUTF8)
			h, err := svc.SignRequest(keyFromSeed(t, seedHex), vec.Method, vec.Path, body)
			if err != nil {
				t.Fatalf("SignRequest: %v", err)
			}
			if h.Timestamp != vec.Timestamp {
				t.Errorf("timestamp\n got: %s\nwant: %s", h.Timestamp, vec.Timestamp)
			}
			if h.Nonce != vec.Nonce {
				t.Errorf("nonce\n got: %s\nwant: %s", h.Nonce, vec.Nonce)
			}
			if h.Signature != vec.SignatureB64 {
				t.Errorf("signature\n got: %s\nwant: %s", h.Signature, vec.SignatureB64)
			}
			if msg := signedMessage(vec.Method, vec.Path, vec.Timestamp, vec.Nonce, body); msg != vec.SignedMessage {
				t.Errorf("signed message\n got: %s\nwant: %s", msg, vec.SignedMessage)
			}
			sum := sha256.Sum256(body)
			if got := hex.EncodeToString(sum[:]); got != vec.BodySHA256 {
				t.Errorf("body hash\n got: %s\nwant: %s", got, vec.BodySHA256)
			}
		})
	}
}

// TestSigningInvalidVectors proves every tampered or mis-keyed vector fails Ed25519
// verification against the stated public key.
func TestSigningInvalidVectors(t *testing.T) {
	for _, vec := range loadVectors(t).Signing.Invalid {
		t.Run(vec.Name, func(t *testing.T) {
			pub, err := base64.StdEncoding.DecodeString(vec.PublicKeyB64)
			if err != nil {
				t.Fatalf("decode public key: %v", err)
			}
			sig, err := base64.StdEncoding.DecodeString(vec.SignatureB64)
			if err != nil {
				t.Fatalf("decode signature: %v", err)
			}
			if got := ed25519.Verify(pub, []byte(vec.SignedMessage), sig); got != vec.ExpectedValid {
				t.Errorf("verification = %v, want %v (%s)", got, vec.ExpectedValid, vec.Reason)
			}
		})
	}
}
