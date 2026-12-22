package core

import (
	"crypto/ed25519"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"testing"
)

// serviceWithKeyA builds a Service whose stored key is key_a from schemas/test-vectors.json,
// so the test server verifies the request headers the same way the phone will.
func serviceWithKeyA(t *testing.T, port int) *Service {
	t.Helper()
	dir := t.TempDir()
	priv := keyFromSeed(t, loadVectors(t).Ed25519.KeyA.SeedHex)
	if err := os.WriteFile(filepath.Join(dir, keyFileName), priv, 0o600); err != nil {
		t.Fatal(err)
	}
	return New(Options{KeyDir: dir, Port: port})
}

// newSignedServer answers with the (status, body) the case needs after proving the three
// X-Outswitch-* headers are a valid key_a signature over METHOD\nPATH\nTS\nNONCE\nBODY_SHA.
func newSignedServer(t *testing.T, status int, body string) *httptest.Server {
	t.Helper()
	pub := keyFromSeed(t, loadVectors(t).Ed25519.KeyA.SeedHex).Public().(ed25519.PublicKey)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		reqBody, err := io.ReadAll(r.Body)
		if err != nil {
			t.Errorf("read request body: %v", err)
		}
		ts := r.Header.Get("X-Outswitch-Timestamp")
		nonce := r.Header.Get("X-Outswitch-Nonce")
		sigB64 := r.Header.Get("X-Outswitch-Signature")
		if ts == "" || nonce == "" || sigB64 == "" {
			t.Errorf("%s %s: missing auth header (timestamp=%q nonce=%q signature=%q)",
				r.Method, r.URL.Path, ts, nonce, sigB64)
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		sig, err := base64.StdEncoding.DecodeString(sigB64)
		if err != nil {
			t.Errorf("signature is not standard Base64: %v", err)
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		msg := signedMessage(r.Method, r.URL.Path, ts, nonce, reqBody)
		if !ed25519.Verify(pub, []byte(msg), sig) {
			t.Errorf("signature does not verify over %q", msg)
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		w.WriteHeader(status)
		fmt.Fprint(w, body)
	}))
	t.Cleanup(srv.Close)
	return srv
}

func serverPort(t *testing.T, srv *httptest.Server) int {
	t.Helper()
	u, err := url.Parse(srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	port, err := strconv.Atoi(u.Port())
	if err != nil {
		t.Fatal(err)
	}
	return port
}

func TestStatusVerifiesHeadersAndParsesFields(t *testing.T) {
	const body = `{"schema_version":1,"device_owner":true,"policy_hash":"abc123",` +
		`"private_dns":"family.adguard-dns.com","hidden_count":4}`
	srv := newSignedServer(t, http.StatusOK, body)
	result, err := serviceWithKeyA(t, serverPort(t, srv)).Status("127.0.0.1")
	if err != nil {
		t.Fatalf("Status: %v", err)
	}
	want := StatusResult{
		SchemaVersion: 1,
		DeviceOwner:   true,
		PolicyHash:    "abc123",
		PrivateDNS:    "family.adguard-dns.com",
		HiddenCount:   4,
	}
	if result != want {
		t.Errorf("Status result\n got: %+v\nwant: %+v", result, want)
	}
}

func TestStatusIgnoresLaterVersionFields(t *testing.T) {
	const body = `{"schema_version":1,"device_owner":true,"policy_hash":"abc123",` +
		`"private_dns":"family.adguard-dns.com","hidden_count":4,"accessibility_alive":true}`
	srv := newSignedServer(t, http.StatusOK, body)
	if _, err := serviceWithKeyA(t, serverPort(t, srv)).Status("127.0.0.1"); err != nil {
		t.Fatalf("Status with v0.2 fields: %v", err)
	}
}

func TestApplySendsExactCanonicalBody(t *testing.T) {
	vec := exampleConfigVector(t)
	var gotPath, gotMethod, gotBody string
	pub := keyFromSeed(t, loadVectors(t).Ed25519.KeyA.SeedHex).Public().(ed25519.PublicKey)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		reqBody, err := io.ReadAll(r.Body)
		if err != nil {
			t.Errorf("read request body: %v", err)
		}
		gotPath, gotMethod, gotBody = r.URL.Path, r.Method, string(reqBody)
		ts := r.Header.Get("X-Outswitch-Timestamp")
		nonce := r.Header.Get("X-Outswitch-Nonce")
		sig, err := base64.StdEncoding.DecodeString(r.Header.Get("X-Outswitch-Signature"))
		if err != nil {
			t.Errorf("signature is not standard Base64: %v", err)
		} else if msg := signedMessage(r.Method, r.URL.Path, ts, nonce, reqBody); !ed25519.Verify(pub, []byte(msg), sig) {
			t.Errorf("signature does not verify over %q", msg)
		}
		fmt.Fprintf(w, `{"policy_hash":%q}`, vec.PolicyHash)
	}))
	defer srv.Close()

	svc := serviceWithKeyA(t, serverPort(t, srv))
	doc, err := svc.ParsePolicyTOML(exampleTOML)
	if err != nil {
		t.Fatalf("ParsePolicyTOML: %v", err)
	}
	result, err := svc.Apply("127.0.0.1", doc)
	if err != nil {
		t.Fatalf("Apply: %v", err)
	}
	if gotPath != "/v1/policy/apply" || gotMethod != http.MethodPost {
		t.Errorf("request was %s %s, want POST /v1/policy/apply", gotMethod, gotPath)
	}
	if gotBody != vec.CanonicalJSON {
		t.Errorf("body is not the exact canonical JSON\n got: %s\nwant: %s", gotBody, vec.CanonicalJSON)
	}
	if gotBody != string(doc.CanonicalJSON) {
		t.Error("body differs from the locally computed canonical JSON")
	}
	if result.PolicyHash != vec.PolicyHash {
		t.Errorf("phone policy_hash = %q, want %q", result.PolicyHash, vec.PolicyHash)
	}
	if !result.Matches {
		t.Error("Matches = false, want true for the vector hash")
	}
}

func TestApplyReportsHashMismatch(t *testing.T) {
	srv := newSignedServer(t, http.StatusOK, `{"policy_hash":"deadbeef"}`)
	svc := serviceWithKeyA(t, serverPort(t, srv))
	doc, err := svc.ParsePolicyTOML(exampleTOML)
	if err != nil {
		t.Fatalf("ParsePolicyTOML: %v", err)
	}
	result, err := svc.Apply("127.0.0.1", doc)
	if err != nil {
		t.Fatalf("Apply: %v", err)
	}
	if result.PolicyHash != "deadbeef" {
		t.Errorf("phone policy_hash = %q, want deadbeef", result.PolicyHash)
	}
	if result.Matches {
		t.Error("Matches = true, want false for a different hash")
	}
}

func TestApply422ReturnsValidationError(t *testing.T) {
	for name, body := range map[string]string{
		"error-and-field": `{"error":"out_of_bounds","field":"friction.typing_words"}`,
		"error-only":      `{"error":"unknown_restriction","field":""}`,
	} {
		t.Run(name, func(t *testing.T) {
			srv := newSignedServer(t, http.StatusUnprocessableEntity, body)
			svc := serviceWithKeyA(t, serverPort(t, srv))
			doc, err := svc.ParsePolicyTOML(exampleTOML)
			if err != nil {
				t.Fatalf("ParsePolicyTOML: %v", err)
			}
			_, err = svc.Apply("127.0.0.1", doc)
			var ve *ValidationError
			if !errors.As(err, &ve) {
				t.Fatalf("Apply returned %v, want *ValidationError", err)
			}
			if name == "error-and-field" && (ve.Code != "out_of_bounds" || ve.Field != "friction.typing_words") {
				t.Errorf("ValidationError = %+v, want error=out_of_bounds field=friction.typing_words", *ve)
			}
		})
	}
}

func TestHTTPErrorStatusesReturnServerError(t *testing.T) {
	for _, c := range []struct {
		status int
		body   string
	}{
		{http.StatusUnauthorized, "Unauthorized"},
		{http.StatusRequestEntityTooLarge, "policy too large"},
		{http.StatusInternalServerError, "boom"},
		{http.StatusFound, ""}, // redirects are not followed
	} {
		srv := newSignedServer(t, c.status, c.body)
		t.Run(http.StatusText(c.status), func(t *testing.T) {
			svc := serviceWithKeyA(t, serverPort(t, srv))
			_, err := svc.Status("127.0.0.1")
			var se *ServerError
			if !errors.As(err, &se) {
				t.Fatalf("Status returned %v, want *ServerError", err)
			}
			if se.StatusCode != c.status {
				t.Errorf("StatusCode = %d, want %d", se.StatusCode, c.status)
			}
			if se.Body != c.body {
				t.Errorf("Body = %q, want %q", se.Body, c.body)
			}
		})
	}
}

// TestRequestsNeedAKey proves signing happens after the key load, so an unpaired desktop
// never sends anything.
func TestRequestsNeedAKey(t *testing.T) {
	srv := newSignedServer(t, http.StatusOK, `{}`)
	svc := New(Options{KeyDir: t.TempDir(), Port: serverPort(t, srv)})
	if _, err := svc.Status("127.0.0.1"); !errors.Is(err, ErrNoKey) {
		t.Errorf("Status without a key returned %v, want ErrNoKey", err)
	}
	doc, err := svc.ParsePolicyTOML(exampleTOML)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := svc.Apply("127.0.0.1", doc); !errors.Is(err, ErrNoKey) {
		t.Errorf("Apply without a key returned %v, want ErrNoKey", err)
	}
	if _, err := svc.Diff("127.0.0.1", doc); !errors.Is(err, ErrNoKey) {
		t.Errorf("Diff without a key returned %v, want ErrNoKey", err)
	}
}

func TestDiffSendsExactCanonicalBodyAndConsumesVectors(t *testing.T) {
	v := loadVectors(t)
	if len(v.PolicyDiff) == 0 {
		t.Fatal("policy_diff vectors missing from schemas/test-vectors.json")
	}

	pub := keyFromSeed(t, v.Ed25519.KeyA.SeedHex).Public().(ed25519.PublicKey)
	for _, vec := range v.PolicyDiff {
		t.Run(vec.Name, func(t *testing.T) {
			canon, err := canonicalizeJSON(vec.Proposed)
			if err != nil {
				t.Fatalf("canonicalize proposed policy: %v", err)
			}
			respJSON, err := json.Marshal(vec.Response)
			if err != nil {
				t.Fatalf("marshal vector response: %v", err)
			}

			var gotPath, gotMethod, gotBody string
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				reqBody, err := io.ReadAll(r.Body)
				if err != nil {
					t.Errorf("read request body: %v", err)
				}
				gotPath, gotMethod, gotBody = r.URL.Path, r.Method, string(reqBody)
				ts := r.Header.Get("X-Outswitch-Timestamp")
				nonce := r.Header.Get("X-Outswitch-Nonce")
				sig, err := base64.StdEncoding.DecodeString(r.Header.Get("X-Outswitch-Signature"))
				if err != nil {
					t.Errorf("signature is not standard Base64: %v", err)
				} else if msg := signedMessage(r.Method, r.URL.Path, ts, nonce, reqBody); !ed25519.Verify(pub, []byte(msg), sig) {
					t.Errorf("signature does not verify over %q", msg)
				}
				w.WriteHeader(http.StatusOK)
				_, _ = w.Write(respJSON)
			}))
			defer srv.Close()

			svc := serviceWithKeyA(t, serverPort(t, srv))
			doc := PolicyDocument{CanonicalJSON: canon, PolicyHash: policyHash(canon)}
			got, err := svc.Diff("127.0.0.1", doc)
			if err != nil {
				t.Fatalf("Diff: %v", err)
			}
			if gotMethod != http.MethodPost || gotPath != "/v1/policy/diff" {
				t.Errorf("request was %s %s, want POST /v1/policy/diff", gotMethod, gotPath)
			}
			if gotBody != string(canon) {
				t.Errorf("body differs from canonical JSON\n got: %s\nwant: %s", gotBody, canon)
			}
			if got.Classification != vec.Response.Classification {
				t.Errorf("Classification = %q, want %q", got.Classification, vec.Response.Classification)
			}
			if !slices.Equal(got.WeakenedFields, vec.Response.WeakenedFields) {
				t.Errorf("WeakenedFields = %v, want %v", got.WeakenedFields, vec.Response.WeakenedFields)
			}
		})
	}
}

func TestDiff422ReturnsValidationError(t *testing.T) {
	srv := newSignedServer(t, http.StatusUnprocessableEntity, `{"error":"out_of_range","field":"friction.typing_words"}`)
	svc := serviceWithKeyA(t, serverPort(t, srv))
	doc, err := svc.ParsePolicyTOML(exampleTOML)
	if err != nil {
		t.Fatalf("ParsePolicyTOML: %v", err)
	}
	_, err = svc.Diff("127.0.0.1", doc)
	var ve *ValidationError
	if !errors.As(err, &ve) {
		t.Fatalf("Diff returned %v, want *ValidationError", err)
	}
	if ve.Code != "out_of_range" || ve.Field != "friction.typing_words" {
		t.Errorf("ValidationError = %+v, want error=out_of_range field=friction.typing_words", *ve)
	}
}

func TestDiffRejectsUnknownClassification(t *testing.T) {
	for name, body := range map[string]string{
		"missing": `{}`,
		"unknown": `{"classification":"tighten_only","weakened_fields":[]}`,
	} {
		t.Run(name, func(t *testing.T) {
			svc := serviceWithKeyA(t, serverPort(t, newSignedServer(t, http.StatusOK, body)))
			doc, err := svc.ParsePolicyTOML(exampleTOML)
			if err != nil {
				t.Fatalf("ParsePolicyTOML: %v", err)
			}
			if got, err := svc.Diff("127.0.0.1", doc); err == nil {
				t.Errorf("Diff = %+v, want an error", got)
			}
		})
	}
}
