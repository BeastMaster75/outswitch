package core

import (
	_ "embed"
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

// example.toml is a byte-for-byte copy of schemas/outswitch.example.toml, pinned by a test,
// because //go:embed cannot reach above desktop/ (the module root).
//
//go:embed example.toml
var exampleTOML []byte

const configFileName = "outswitch.toml"

// ErrConfigExists: init writes a starter file once; it never clobbers an edited config.
var ErrConfigExists = errors.New("outswitch.toml already exists; edit it instead of re-running init")

func (s *Service) configDir() (string, error) {
	if dir := s.opts.ConfigDir; dir != "" {
		return dir, nil
	}
	base, err := os.UserConfigDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(base, "outswitch"), nil
}

// ConfigPath is the default outswitch.toml location (os.UserConfigDir()/outswitch).
func (s *Service) ConfigPath() (string, error) {
	dir, err := s.configDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(dir, configFileName), nil
}

// InitConfig writes the starter policy to path, refusing to overwrite an existing file.
func (s *Service) InitConfig(path string) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	// O_EXCL makes the create-and-refuse atomic even against a file that appears
	// between the caller's existence check and now.
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		if os.IsExist(err) {
			return ErrConfigExists
		}
		return err
	}
	if _, err := f.Write(exampleTOML); err != nil {
		f.Close()
		os.Remove(path) // a partial file would block every later init
		return err
	}
	return f.Close()
}

// ParsePolicyFile reads an outswitch.toml from disk and returns the canonical document
// ready for /v1/policy/apply. Only syntax and types are checked here; every value rule
// runs on the phone (principles.md I).
func (s *Service) ParsePolicyFile(path string) (PolicyDocument, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return PolicyDocument{}, fmt.Errorf("read %s: %w", path, err)
	}
	return s.ParsePolicyTOML(data)
}
