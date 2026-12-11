package core

import (
	"bytes"
	"errors"
)

// ErrPairNotAccepted means adb ran but PairReceiver did not answer "accepted": the phone
// refused the key (one is already paired, or the sender is not the shell) or the app is
// not installed. `am broadcast` exits 0 in both cases, so the result data is the signal.
var ErrPairNotAccepted = errors.New("the phone did not accept the key; see the broadcast result above")

// adbCommand is taken from PATH so both Linux and Windows users need no configuration.
const adbCommand = "adb"

// EnsureKeypair returns the Base64 public key that pairs this desktop, creating the
// keypair when no key exists yet. An existing key is never overwritten (protocol.md §2:
// replacing a key means unprovisioning in v0.1).
func (s *Service) EnsureKeypair() (string, error) {
	pub, err := s.PublicKeyB64()
	switch {
	case err == nil:
		return pub, nil
	case errors.Is(err, ErrNoKey):
		return s.GenerateKeypair()
	default:
		return "", err
	}
}

// SendPairBroadcast hands the Base64 public key to PairReceiver over ADB
// (protocol.md §2). It returns adb's combined output so the caller can report the
// broadcast result even when adb itself fails.
func (s *Service) SendPairBroadcast(pubB64 string) ([]byte, error) {
	out, err := s.opts.RunCommand(adbCommand,
		"shell", "am", "broadcast",
		"-n", "com.outswitch/.dpm.PairReceiver",
		"--es", "pubkey", pubB64,
	)
	if err != nil {
		return out, err
	}
	if !bytes.Contains(out, []byte(`data="accepted"`)) {
		return out, ErrPairNotAccepted
	}
	return out, nil
}
