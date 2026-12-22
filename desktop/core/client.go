package core

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strconv"
)

// maxAnswerBytes caps how much of the phone's answer is read; real answers are a few hundred bytes.
const maxAnswerBytes = 1 << 20

// DefaultPort is the phone's HTTP port (protocol.md §1).
const DefaultPort = 8443

// ServerError is any answer the phone gives outside the success and validation cases. The
// CLI prints the status and body: 401 (auth failed), 413 (body too large), 5xx, redirects.
type ServerError struct {
	StatusCode int
	Body       string
}

func (e *ServerError) Error() string {
	return fmt.Sprintf("phone returned HTTP %d: %s", e.StatusCode, e.Body)
}

// ValidationError is the 422 body {"error": "<code>", "field": "<path>"} (protocol.md §4).
type ValidationError struct {
	Code  string `json:"error"`
	Field string `json:"field"`
}

func (e *ValidationError) Error() string {
	return fmt.Sprintf("phone rejected the policy: error=%s field=%s", e.Code, e.Field)
}

// StatusResult carries the v0.1 /v1/status fields (issue #2). Fields of later versions are
// ignored until their milestone.
type StatusResult struct {
	SchemaVersion int64  `json:"schema_version"`
	DeviceOwner   bool   `json:"device_owner"`
	PolicyHash    string `json:"policy_hash"`
	PrivateDNS    string `json:"private_dns"`
	HiddenCount   int    `json:"hidden_count"`
}

// ApplyResult reports the hash the phone computed itself (principles.md I) and whether it
// matches the locally computed one; a mismatch means the body was mangled on the way.
type ApplyResult struct {
	PolicyHash string
	Matches    bool
}

// DiffResult reports the phone's dry-run classification of a proposed policy against the
// active one (protocol.md §5.1). WeakenedFields lists sorted unique dotted paths.
type DiffResult struct {
	Classification string   `json:"classification"`
	WeakenedFields []string `json:"weakened_fields"`
}

// Status fetches GET /v1/status from the phone at host.
func (s *Service) Status(host string) (StatusResult, error) {
	var result StatusResult
	if err := s.doRequest(http.MethodGet, host, "/v1/status", nil, &result); err != nil {
		return StatusResult{}, err
	}
	return result, nil
}

// Diff sends the canonical policy JSON as the exact POST /v1/policy/diff body.
func (s *Service) Diff(host string, doc PolicyDocument) (DiffResult, error) {
	var result DiffResult
	if err := s.doRequest(http.MethodPost, host, "/v1/policy/diff", doc.CanonicalJSON, &result); err != nil {
		return DiffResult{}, err
	}
	switch result.Classification {
	case "NOOP", "TIGHTEN_ONLY", "LOOSEN_REQUIRED":
		return result, nil
	}
	return DiffResult{}, fmt.Errorf("phone returned an unknown classification %q", result.Classification)
}

// Apply sends the canonical policy JSON as the exact POST /v1/policy/apply body.
func (s *Service) Apply(host string, doc PolicyDocument) (ApplyResult, error) {
	var answer struct {
		PolicyHash string `json:"policy_hash"`
	}
	if err := s.doRequest(http.MethodPost, host, "/v1/policy/apply", doc.CanonicalJSON, &answer); err != nil {
		return ApplyResult{}, err
	}
	return ApplyResult{PolicyHash: answer.PolicyHash, Matches: answer.PolicyHash == doc.PolicyHash}, nil
}

// doRequest signs body (an empty body for GET) and decodes the phone's JSON answer.
func (s *Service) doRequest(method, host, path string, body []byte, out any) error {
	if body == nil {
		body = []byte{}
	}
	priv, err := s.LoadPrivateKey()
	if err != nil {
		return err
	}
	headers, err := s.SignRequest(priv, method, path, body)
	if err != nil {
		return err
	}
	url := "http://" + net.JoinHostPort(host, strconv.Itoa(s.port())) + path
	req, err := http.NewRequest(method, url, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("X-Outswitch-Timestamp", headers.Timestamp)
	req.Header.Set("X-Outswitch-Nonce", headers.Nonce)
	req.Header.Set("X-Outswitch-Signature", headers.Signature)
	if method == http.MethodPost {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := s.httpClient.Do(req)
	if err != nil {
		return fmt.Errorf("call %s: %w", url, err)
	}
	defer resp.Body.Close()
	respBody, err := io.ReadAll(io.LimitReader(resp.Body, maxAnswerBytes))
	if err != nil {
		return fmt.Errorf("read %s answer: %w", url, err)
	}
	if resp.StatusCode == http.StatusOK {
		if err := json.Unmarshal(respBody, out); err != nil {
			return fmt.Errorf("parse %s answer: %w", url, err)
		}
		return nil
	}
	if resp.StatusCode == http.StatusUnprocessableEntity {
		var ve ValidationError
		if err := json.Unmarshal(respBody, &ve); err == nil && ve.Code != "" {
			return &ve
		}
	}
	return &ServerError{StatusCode: resp.StatusCode, Body: string(respBody)}
}

func (s *Service) port() int {
	if p := s.opts.Port; p != 0 {
		return p
	}
	return DefaultPort
}
