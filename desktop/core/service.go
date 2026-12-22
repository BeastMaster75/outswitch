package core

import (
	"net/http"
	"os/exec"
	"time"
)

// Options customizes Service behaviour. Tests inject temporary directories, a fixed clock,
// a fixed nonce, a test HTTP port and a fake adb; the CLI passes the zero value.
type Options struct {
	// KeyDir overrides the directory holding the Ed25519 private key. Empty means
	// os.UserConfigDir()/outswitch (protocol.md §2).
	KeyDir string
	// ConfigDir overrides the directory holding outswitch.toml. Empty means
	// os.UserConfigDir()/outswitch, like KeyDir.
	ConfigDir string
	// Port overrides the phone's HTTP port (protocol.md §1). Zero means 8443.
	Port int
	// RunCommand runs an external command and returns its combined output. The default
	// execs the command from PATH, which keeps `adb` testable through a fake.
	RunCommand func(name string, args ...string) ([]byte, error)
	// Now is the clock behind X-Outswitch-Timestamp.
	Now func() time.Time
	// NewNonce produces the X-Outswitch-Nonce value.
	NewNonce func() (string, error)
}

// Service is the single entry point of the desktop core. It returns typed values and errors
// and never touches stdin, stdout or stderr, so a GUI can wrap it unchanged (principles.md VII).
type Service struct {
	opts       Options
	httpClient *http.Client
}

func New(opts Options) *Service {
	if opts.RunCommand == nil {
		opts.RunCommand = func(name string, args ...string) ([]byte, error) {
			return exec.Command(name, args...).CombinedOutput()
		}
	}
	if opts.Now == nil {
		opts.Now = time.Now
	}
	if opts.NewNonce == nil {
		opts.NewNonce = newUUIDv4
	}
	// Plain HTTP on the LAN (protocol.md §1); the phone never redirects and the CLI
	// reports the raw answer instead of silently following one.
	return &Service{
		opts: opts,
		httpClient: &http.Client{
			Timeout: 10 * time.Second,
			CheckRedirect: func(req *http.Request, via []*http.Request) error {
				return http.ErrUseLastResponse
			},
		},
	}
}

func (s *Service) now() time.Time            { return s.opts.Now() }
func (s *Service) newNonce() (string, error) { return s.opts.NewNonce() }
