package core

import (
	"bytes"
	"encoding/json"
	"fmt"

	"github.com/pelletier/go-toml/v2"
)

// Policy mirrors the outswitch.toml schema (schemas/outswitch.example.toml). The toml tags
// define what a user may write, the json tags define the wire mapping the phone re-canonicalizes
// and re-hashes. No value validation happens here: the phone is the sole authority (principles.md I).
type Policy struct {
	Meta      Meta       `toml:"meta" json:"meta"`
	Friction  Friction   `toml:"friction" json:"friction"`
	Baseline  Baseline   `toml:"baseline" json:"baseline"`
	Schedules []Schedule `toml:"schedules" json:"schedules"`
}

type Meta struct {
	SchemaVersion int64 `toml:"schema_version" json:"schema_version"`
}

type Friction struct {
	TypingWords            int64 `toml:"typing_words" json:"typing_words"`
	MinTypingSeconds       int64 `toml:"min_typing_seconds" json:"min_typing_seconds"`
	CooldownMinutes        int64 `toml:"cooldown_minutes" json:"cooldown_minutes"`
	ClaimWindowMinutes     int64 `toml:"claim_window_minutes" json:"claim_window_minutes"`
	BreakGlassHours        int64 `toml:"break_glass_hours" json:"break_glass_hours"`
	BreakGlassClaimMinutes int64 `toml:"break_glass_claim_minutes" json:"break_glass_claim_minutes"`
}

type Baseline struct {
	PrivateDNSHost       string   `toml:"private_dns_host" json:"private_dns_host"`
	AllowedBrowsers      []string `toml:"allowed_browsers" json:"allowed_browsers"`
	AllowedVpns          []string `toml:"allowed_vpns" json:"allowed_vpns"`
	HiddenPackages       []string `toml:"hidden_packages" json:"hidden_packages"`
	UserRestrictions     []string `toml:"user_restrictions" json:"user_restrictions"`
	AccessibilityModules []string `toml:"accessibility_modules" json:"accessibility_modules"`
	Chrome               Chrome   `toml:"chrome" json:"chrome"`
}

type Chrome struct {
	ForceGoogleSafeSearch     bool     `toml:"force_google_safe_search" json:"force_google_safe_search"`
	ForceYoutubeRestrict      int64    `toml:"force_youtube_restrict" json:"force_youtube_restrict"`
	IncognitoModeAvailability int64    `toml:"incognito_mode_availability" json:"incognito_mode_availability"`
	DNSOverHTTPSMode          string   `toml:"dns_over_https_mode" json:"dns_over_https_mode"`
	URLBlocklist              []string `toml:"url_blocklist" json:"url_blocklist"`
	URLAllowlist              []string `toml:"url_allowlist" json:"url_allowlist"`
}

type Schedule struct {
	Name              string   `toml:"name" json:"name"`
	Days              []string `toml:"days" json:"days"`
	Start             string   `toml:"start" json:"start"`
	End               string   `toml:"end" json:"end"`
	SuspendPackages   []string `toml:"suspend_packages" json:"suspend_packages"`
	ExtraURLBlocklist []string `toml:"extra_url_blocklist" json:"extra_url_blocklist"`
	ExtraRestrictions []string `toml:"extra_restrictions" json:"extra_restrictions"`
}

// PolicyDocument is a parsed outswitch.toml ready to send: CanonicalJSON is the exact
// /v1/policy/apply request body; PolicyHash is informational only.
type PolicyDocument struct {
	CanonicalJSON []byte
	PolicyHash    string
}

// ParsePolicyTOML parses TOML bytes into the canonical policy JSON and its hash. It rejects
// syntax errors, unknown keys and floats; every value rule runs on the phone (principles.md I).
func (s *Service) ParsePolicyTOML(data []byte) (PolicyDocument, error) {
	var p Policy
	dec := toml.NewDecoder(bytes.NewReader(data))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&p); err != nil {
		return PolicyDocument{}, fmt.Errorf("parse outswitch.toml: %w", err)
	}
	p.init()
	// Round-trip through encoding/json so the struct tags alone define the wire mapping
	// and the canonical rules live in one place (canonicalizeJSON).
	raw, err := json.Marshal(p)
	if err != nil {
		return PolicyDocument{}, fmt.Errorf("encode policy: %w", err)
	}
	canonical, err := canonicalizeJSON(raw)
	if err != nil {
		return PolicyDocument{}, err
	}
	return PolicyDocument{CanonicalJSON: canonical, PolicyHash: policyHash(canonical)}, nil
}

// init replaces lists a policy omitted with empty ones, so the canonical JSON always
// carries arrays, never null.
func (p *Policy) init() {
	if p.Schedules == nil {
		p.Schedules = []Schedule{}
	}
	p.Baseline.init()
	p.Baseline.Chrome.init()
	for i := range p.Schedules {
		s := &p.Schedules[i]
		for _, list := range []*[]string{
			&s.Days, &s.SuspendPackages, &s.ExtraURLBlocklist, &s.ExtraRestrictions,
		} {
			if *list == nil {
				*list = []string{}
			}
		}
	}
}

func (b *Baseline) init() {
	for _, list := range []*[]string{
		&b.AllowedBrowsers, &b.AllowedVpns, &b.HiddenPackages,
		&b.UserRestrictions, &b.AccessibilityModules,
	} {
		if *list == nil {
			*list = []string{}
		}
	}
}

func (c *Chrome) init() {
	for _, list := range []*[]string{&c.URLBlocklist, &c.URLAllowlist} {
		if *list == nil {
			*list = []string{}
		}
	}
}
