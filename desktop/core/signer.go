package core

import (
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"strconv"
)

// RequestHeaders carries the three headers every request needs (protocol.md §2).
type RequestHeaders struct {
	Timestamp string // X-Outswitch-Timestamp: Unix epoch seconds
	Nonce     string // X-Outswitch-Nonce: random UUIDv4
	Signature string // X-Outswitch-Signature: standard Base64 Ed25519 signature
}

// SignRequest produces the auth headers for one HTTP request. The signature covers
// METHOD\nPATH\nTIMESTAMP\nNONCE\nLOWERCASE_HEX(SHA256(body)).
func (s *Service) SignRequest(priv ed25519.PrivateKey, method, path string, body []byte) (RequestHeaders, error) {
	timestamp := strconv.FormatInt(s.now().Unix(), 10)
	nonce, err := s.newNonce()
	if err != nil {
		return RequestHeaders{}, fmt.Errorf("generate nonce: %w", err)
	}
	sig := ed25519.Sign(priv, []byte(signedMessage(method, path, timestamp, nonce, body)))
	return RequestHeaders{
		Timestamp: timestamp,
		Nonce:     nonce,
		Signature: base64.StdEncoding.EncodeToString(sig),
	}, nil
}

func signedMessage(method, path, timestamp, nonce string, body []byte) string {
	sum := sha256.Sum256(body)
	return method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + hex.EncodeToString(sum[:])
}

// newUUIDv4 is the few-line crypto/rand UUIDv4 the nonce header needs; a dependency would
// cost more than these lines (docs/rules.md "Prefer... the standard library").
func newUUIDv4() (string, error) {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	b[6] = b[6]&0x0f | 0x40 // version 4
	b[8] = b[8]&0x3f | 0x80 // RFC 4122 variant
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16]), nil
}
