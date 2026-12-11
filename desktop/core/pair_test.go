package core

import (
	"bytes"
	"errors"
	"os"
	"testing"
)

func TestEnsureKeypairCreatesThenReuses(t *testing.T) {
	svc := newTestService(t)
	first, err := svc.EnsureKeypair()
	if err != nil {
		t.Fatalf("first EnsureKeypair: %v", err)
	}
	path, err := svc.keyPath()
	if err != nil {
		t.Fatal(err)
	}
	afterFirst, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}

	second, err := svc.EnsureKeypair()
	if err != nil {
		t.Fatalf("second EnsureKeypair: %v", err)
	}
	if second != first {
		t.Errorf("second EnsureKeypair returned %s, want the existing key %s", second, first)
	}
	afterSecond, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(afterFirst, afterSecond) {
		t.Error("EnsureKeypair overwrote the existing key")
	}
}

func TestEnsureKeypairReturnsExistingKey(t *testing.T) {
	svc := newTestService(t)
	if _, err := svc.GenerateKeypair(); err != nil {
		t.Fatalf("GenerateKeypair: %v", err)
	}
	pub, err := svc.PublicKeyB64()
	if err != nil {
		t.Fatal(err)
	}
	got, err := svc.EnsureKeypair()
	if err != nil {
		t.Fatalf("EnsureKeypair: %v", err)
	}
	if got != pub {
		t.Errorf("EnsureKeypair returned %s, want the existing public key %s", got, pub)
	}
}

func TestSendPairBroadcastRunsAdbWithExactArgv(t *testing.T) {
	var gotName string
	var gotArgs []string
	const fakeOutput = "Broadcasting: Intent { cmp=com.outswitch/.dpm.PairReceiver (has extras) }\nBroadcast completed: result=-1, data=\"accepted\"\n"
	svc := New(Options{
		KeyDir: t.TempDir(),
		RunCommand: func(name string, args ...string) ([]byte, error) {
			gotName, gotArgs = name, args
			return []byte(fakeOutput), nil
		},
	})
	const pub = "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo="
	out, err := svc.SendPairBroadcast(pub)
	if err != nil {
		t.Fatalf("SendPairBroadcast: %v", err)
	}
	if string(out) != fakeOutput {
		t.Errorf("adb output %q, want %q", out, fakeOutput)
	}
	wantArgs := []string{
		"shell", "am", "broadcast",
		"-n", "com.outswitch/.dpm.PairReceiver",
		"--es", "pubkey", pub,
	}
	if gotName != "adb" {
		t.Errorf("command name %q, want adb", gotName)
	}
	if len(gotArgs) != len(wantArgs) {
		t.Fatalf("argv %v, want %v", gotArgs, wantArgs)
	}
	for i := range wantArgs {
		if gotArgs[i] != wantArgs[i] {
			t.Errorf("argv[%d] = %q, want %q", i, gotArgs[i], wantArgs[i])
		}
	}
}

func TestSendPairBroadcastReturnsRunnerErrorAndOutput(t *testing.T) {
	errFakeAdb := errors.New("exit status 1")
	svc := New(Options{
		KeyDir: t.TempDir(),
		RunCommand: func(name string, args ...string) ([]byte, error) {
			// adb prints the broadcast result even when it exits non-zero; both come back.
			return []byte("Broadcast completed: result=-1"), errFakeAdb
		},
	})
	out, err := svc.SendPairBroadcast("pub")
	if !errors.Is(err, errFakeAdb) {
		t.Errorf("SendPairBroadcast error = %v, want the runner error", err)
	}
	if string(out) != "Broadcast completed: result=-1" {
		t.Errorf("adb output %q, want the broadcast result the runner printed", out)
	}
}

func TestSendPairBroadcastFailsUnlessPhoneAccepted(t *testing.T) {
	for _, output := range []string{
		"Broadcast completed: result=1, data=\"refused: a key is already paired\"\n",
		"Broadcast completed: result=0\n", // app not installed: no receiver answered
	} {
		svc := New(Options{
			KeyDir: t.TempDir(),
			RunCommand: func(name string, args ...string) ([]byte, error) {
				return []byte(output), nil
			},
		})
		out, err := svc.SendPairBroadcast("pub")
		if !errors.Is(err, ErrPairNotAccepted) {
			t.Errorf("output %q: error = %v, want ErrPairNotAccepted", output, err)
		}
		if string(out) != output {
			t.Errorf("adb output %q, want %q", out, output)
		}
	}
}
