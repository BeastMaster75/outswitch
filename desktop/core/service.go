package core

import "time"

// Options customizes Service behaviour. Tests inject temporary directories, a fixed clock
// and a fixed nonce; the CLI passes the zero value.
type Options struct {
	// KeyDir overrides the directory holding the Ed25519 private key. Empty means
	// os.UserConfigDir()/outswitch (protocol.md §2).
	KeyDir string
	// Now is the clock behind X-Outswitch-Timestamp.
	Now func() time.Time
	// NewNonce produces the X-Outswitch-Nonce value.
	NewNonce func() (string, error)
}

// Service is the single entry point of the desktop core. It returns typed values and errors
// and never touches stdin, stdout or stderr, so a GUI can wrap it unchanged (principles.md VII).
type Service struct {
	opts Options
}

func New(opts Options) *Service {
	if opts.Now == nil {
		opts.Now = time.Now
	}
	if opts.NewNonce == nil {
		opts.NewNonce = newUUIDv4
	}
	return &Service{opts: opts}
}

func (s *Service) now() time.Time            { return s.opts.Now() }
func (s *Service) newNonce() (string, error) { return s.opts.NewNonce() }
