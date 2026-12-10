package core

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"regexp"
	"sort"
	"strings"
)

// JSON input may only carry plain-integer numbers; "1.5", "1.0" and "1e3" are floats and are
// rejected (protocol.md §3, canonical_json_rules).
var intPattern = regexp.MustCompile(`^-?[0-9]+$`)

// canonicalizeJSON re-encodes raw JSON under the canonical rules pinned by
// schemas/test-vectors.json: keys sorted, no whitespace, array order kept, non-ASCII raw,
// '<', '>', '&' unescaped, integers only.
func canonicalizeJSON(data []byte) ([]byte, error) {
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.UseNumber()
	var v any
	if err := dec.Decode(&v); err != nil {
		return nil, err
	}
	var b strings.Builder
	if err := writeCanonical(&b, v); err != nil {
		return nil, err
	}
	return []byte(b.String()), nil
}

func writeCanonical(b *strings.Builder, v any) error {
	switch val := v.(type) {
	case map[string]any:
		keys := make([]string, 0, len(val))
		for k := range val {
			keys = append(keys, k)
		}
		// Bytewise sort of UTF-8 strings equals code-point order, the required key order.
		sort.Strings(keys)
		b.WriteByte('{')
		for i, k := range keys {
			if i > 0 {
				b.WriteByte(',')
			}
			writeCanonicalString(b, k)
			b.WriteByte(':')
			if err := writeCanonical(b, val[k]); err != nil {
				return err
			}
		}
		b.WriteByte('}')
	case []any:
		b.WriteByte('[')
		for i, item := range val {
			if i > 0 {
				b.WriteByte(',')
			}
			if err := writeCanonical(b, item); err != nil {
				return err
			}
		}
		b.WriteByte(']')
	case string:
		writeCanonicalString(b, val)
	case bool:
		if val {
			b.WriteString("true")
		} else {
			b.WriteString("false")
		}
	case json.Number:
		if !intPattern.MatchString(val.String()) {
			return fmt.Errorf("canonical JSON allows integers only, got %q", val.String())
		}
		b.WriteString(val.String())
	default:
		return fmt.Errorf("value of type %T is not representable in canonical JSON", v)
	}
	return nil
}

// writeCanonicalString escapes only '"', '\\' and control characters (canonical_json_rules).
// encoding/json is not used: it always escapes U+2028 and U+2029, which the phone emits raw,
// so the two sides would hash such a string differently.
func writeCanonicalString(b *strings.Builder, s string) {
	b.WriteByte('"')
	for _, r := range s {
		switch r {
		case '"':
			b.WriteString(`\"`)
		case '\\':
			b.WriteString(`\\`)
		case '\b':
			b.WriteString(`\b`)
		case '\f':
			b.WriteString(`\f`)
		case '\n':
			b.WriteString(`\n`)
		case '\r':
			b.WriteString(`\r`)
		case '\t':
			b.WriteString(`\t`)
		default:
			if r < 0x20 {
				fmt.Fprintf(b, `\u%04x`, r)
			} else {
				b.WriteRune(r)
			}
		}
	}
	b.WriteByte('"')
}

// policyHash is LOWERCASE_HEX(SHA256(canonical JSON)); the phone always recomputes it
// itself (principles.md I), so this value is informational on the desktop side.
func policyHash(canonical []byte) string {
	sum := sha256.Sum256(canonical)
	return hex.EncodeToString(sum[:])
}
