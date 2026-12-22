// Command outswitch drives the phone from the desktop: it only parses arguments, prints
// and maps errors to exit codes; every operation lives in desktop/core (principles.md VII).
package main

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"strings"

	"github.com/BeastMaster75/outswitch/desktop/core"
)

const usageText = `usage: outswitch <command> [args]

commands:
  init   [--config PATH]       write a starter outswitch.toml
  pair   [--print]             create the Ed25519 keypair (if missing) and pair over ADB;
                               --print prints the Base64 public key for manual paste
  status --host HOST           print the phone's status (GET /v1/status)
  diff   --host HOST [--config PATH]
                               classify the policy change on the phone (POST /v1/policy/diff)
  apply  --host HOST [--config PATH]
                               send the policy to the phone (POST /v1/policy/apply)

--host may also come from the OUTSWITCH_HOST environment variable; the flag wins.
Exit codes: 0 ok, 1 runtime or remote error, 2 usage error.
`

var errUsage = errors.New("usage error")

func main() {
	os.Exit(run(os.Args[1:], os.Stdout, os.Stderr))
}

func run(args []string, stdout, stderr io.Writer) int {
	if len(args) == 0 {
		fmt.Fprint(stderr, usageText)
		return 2
	}
	svc := core.New(core.Options{})
	var err error
	switch args[0] {
	case "init":
		err = cmdInit(svc, args[1:], stdout, stderr)
	case "pair":
		err = cmdPair(svc, args[1:], stdout, stderr)
	case "status":
		err = cmdStatus(svc, args[1:], stdout, stderr)
	case "diff":
		err = cmdDiff(svc, args[1:], stdout, stderr)
	case "apply":
		err = cmdApply(svc, args[1:], stdout, stderr)
	case "help", "-h", "--help":
		fmt.Fprint(stdout, usageText)
		return 0
	default:
		fmt.Fprintf(stderr, "unknown command %q\n%s", args[0], usageText)
		return 2
	}
	switch {
	case err == nil:
		return 0
	case errors.Is(err, errUsage):
		return 2
	case errors.Is(err, flag.ErrHelp):
		return 0 // the flag package already printed the command's defaults
	default:
		fmt.Fprintln(stderr, "outswitch:", err)
		return 1
	}
}

// parseFlags wires a flag set's errors to the exit-code policy above.
func parseFlags(fs *flag.FlagSet, args []string, stderr io.Writer) error {
	fs.SetOutput(stderr)
	if err := fs.Parse(args); err != nil {
		if errors.Is(err, flag.ErrHelp) {
			return err
		}
		return errUsage
	}
	if fs.NArg() > 0 {
		return fmt.Errorf("%w: unexpected argument %q", errUsage, fs.Arg(0))
	}
	return nil
}

// resolveHost applies the one precedence rule: --host wins, then OUTSWITCH_HOST.
func resolveHost(hostFlag string) (string, error) {
	if hostFlag != "" {
		return hostFlag, nil
	}
	if env := os.Getenv("OUTSWITCH_HOST"); env != "" {
		return env, nil
	}
	return "", fmt.Errorf("%w: pass --host or set OUTSWITCH_HOST", errUsage)
}

func configPath(svc *core.Service, flagValue string) (string, error) {
	if flagValue != "" {
		return flagValue, nil
	}
	return svc.ConfigPath()
}

func cmdInit(svc *core.Service, args []string, stdout, stderr io.Writer) error {
	fs := flag.NewFlagSet("init", flag.ContinueOnError)
	config := fs.String("config", "", "path of the outswitch.toml to write (default: the user config dir)")
	if err := parseFlags(fs, args, stderr); err != nil {
		return err
	}
	path, err := configPath(svc, *config)
	if err != nil {
		return err
	}
	if err := svc.InitConfig(path); err != nil {
		return err
	}
	fmt.Fprintf(stdout, "wrote %s\n", path)
	return nil
}

func cmdPair(svc *core.Service, args []string, stdout, stderr io.Writer) error {
	fs := flag.NewFlagSet("pair", flag.ContinueOnError)
	printKey := fs.Bool("print", false, "print the Base64 public key for manual paste instead of running adb")
	if err := parseFlags(fs, args, stderr); err != nil {
		return err
	}
	pub, err := svc.EnsureKeypair()
	if err != nil {
		return err
	}
	if *printKey {
		fmt.Fprintln(stdout, pub)
		return nil
	}
	out, err := svc.SendPairBroadcast(pub)
	if len(out) > 0 {
		fmt.Fprintf(stdout, "%s", out)
	}
	return err
}

func cmdStatus(svc *core.Service, args []string, stdout, stderr io.Writer) error {
	fs := flag.NewFlagSet("status", flag.ContinueOnError)
	host := fs.String("host", "", "phone address (or the OUTSWITCH_HOST environment variable)")
	if err := parseFlags(fs, args, stderr); err != nil {
		return err
	}
	addr, err := resolveHost(*host)
	if err != nil {
		return err
	}
	result, err := svc.Status(addr)
	if err != nil {
		return err
	}
	fmt.Fprintf(stdout, "schema_version: %d\n", result.SchemaVersion)
	fmt.Fprintf(stdout, "device_owner: %v\n", result.DeviceOwner)
	fmt.Fprintf(stdout, "policy_hash: %s\n", result.PolicyHash)
	fmt.Fprintf(stdout, "private_dns: %s\n", result.PrivateDNS)
	fmt.Fprintf(stdout, "hidden_count: %d\n", result.HiddenCount)
	return nil
}

func parseHostAndPolicy(svc *core.Service, name string, args []string, stderr io.Writer) (string, core.PolicyDocument, error) {
	fs := flag.NewFlagSet(name, flag.ContinueOnError)
	host := fs.String("host", "", "phone address (or the OUTSWITCH_HOST environment variable)")
	config := fs.String("config", "", "path of the outswitch.toml to send (default: the user config dir)")
	if err := parseFlags(fs, args, stderr); err != nil {
		return "", core.PolicyDocument{}, err
	}
	addr, err := resolveHost(*host)
	if err != nil {
		return "", core.PolicyDocument{}, err
	}
	path, err := configPath(svc, *config)
	if err != nil {
		return "", core.PolicyDocument{}, err
	}
	doc, err := svc.ParsePolicyFile(path)
	if err != nil {
		return "", core.PolicyDocument{}, err
	}
	return addr, doc, nil
}

func cmdDiff(svc *core.Service, args []string, stdout, stderr io.Writer) error {
	addr, doc, err := parseHostAndPolicy(svc, "diff", args, stderr)
	if err != nil {
		return err
	}
	result, err := svc.Diff(addr, doc)
	if err != nil {
		return err
	}
	fmt.Fprintf(stdout, "classification: %s\n", result.Classification)
	switch {
	case len(result.WeakenedFields) > 0:
		fmt.Fprintf(stdout, "weakened_fields: %s\n", strings.Join(result.WeakenedFields, ", "))
	case result.Classification == "LOOSEN_REQUIRED":
		fmt.Fprintln(stdout, "weakened_fields: unknown (the phone cannot read its stored policy)")
	default:
		fmt.Fprintln(stdout, "weakened_fields: none")
	}
	return nil
}

func cmdApply(svc *core.Service, args []string, stdout, stderr io.Writer) error {
	addr, doc, err := parseHostAndPolicy(svc, "apply", args, stderr)
	if err != nil {
		return err
	}
	result, err := svc.Apply(addr, doc)
	if err != nil {
		return err
	}
	fmt.Fprintf(stdout, "policy_hash: %s\n", result.PolicyHash)
	if !result.Matches {
		return fmt.Errorf("phone policy_hash differs from the locally computed %s; the body was changed in transit", doc.PolicyHash)
	}
	fmt.Fprintln(stdout, "matches the locally computed policy_hash")
	return nil
}
