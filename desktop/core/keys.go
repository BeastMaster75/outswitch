package core

import (
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

const keyFileName = "ed25519.key"

// ErrKeyExists: pairing is one key at a time; replacing it means unprovisioning in v0.1
// (protocol.md §2), so generation refuses to touch an existing key file.
var ErrKeyExists = errors.New("an outswitch key already exists; replacing it requires unprovisioning (protocol.md §2)")

// ErrNoKey is returned when signing or pairing needs a key that was never generated.
var ErrNoKey = errors.New("no outswitch key found; pair the phone first (protocol.md §2)")

func (s *Service) keyPath() (string, error) {
	dir := s.opts.KeyDir
	if dir == "" {
		base, err := os.UserConfigDir()
		if err != nil {
			return "", err
		}
		dir = filepath.Join(base, "outswitch")
	}
	return filepath.Join(dir, keyFileName), nil
}

// GenerateKeypair creates an Ed25519 keypair, saves the raw 64-byte private key with mode
// 0600 inside a 0700 directory (protocol.md §2) and returns the standard Base64 of the raw
// 32-byte public key that pairing transfers to the phone. It never overwrites an existing key.
func (s *Service) GenerateKeypair() (string, error) {
	path, err := s.keyPath()
	if err != nil {
		return "", err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return "", err
	}
	// O_EXCL makes the create-and-refuse atomic even if a file appears between the
	// existence state the caller saw and now.
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		if os.IsExist(err) {
			return "", ErrKeyExists
		}
		return "", err
	}
	pub, err := writeNewKey(f)
	if err != nil {
		// A partial file would make every later pairing fail with ErrKeyExists.
		os.Remove(path)
		return "", err
	}
	return base64.StdEncoding.EncodeToString(pub), nil
}

func writeNewKey(f *os.File) (ed25519.PublicKey, error) {
	pub, priv, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		f.Close()
		return nil, err
	}
	if _, err := f.Write(priv); err != nil {
		f.Close()
		return nil, err
	}
	return pub, f.Close()
}

// LoadPrivateKey reads back the key written by GenerateKeypair.
func (s *Service) LoadPrivateKey() (ed25519.PrivateKey, error) {
	path, err := s.keyPath()
	if err != nil {
		return nil, err
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return nil, ErrNoKey
		}
		return nil, err
	}
	if len(raw) != ed25519.PrivateKeySize {
		return nil, fmt.Errorf("%s: key is %d bytes, want %d", keyFileName, len(raw), ed25519.PrivateKeySize)
	}
	return ed25519.PrivateKey(raw), nil
}

// PublicKeyB64 returns the standard Base64 of the raw 32-byte public key that pairs with
// the stored private key, for re-printing on the pairing command.
func (s *Service) PublicKeyB64() (string, error) {
	priv, err := s.LoadPrivateKey()
	if err != nil {
		return "", err
	}
	return base64.StdEncoding.EncodeToString(priv.Public().(ed25519.PublicKey)), nil
}
