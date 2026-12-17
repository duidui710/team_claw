package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"strings"
	"time"
)

type trialContext struct {
	Version    int    `json:"version"`
	Call       string `json:"callId"`
	User       string `json:"userId"`
	Capability string `json:"capabilityId"`
	Interface  string `json:"interfaceId"`
	Revision   string `json:"revisionId"`
	Started    string `json:"startedAt"`
	Session    string `json:"sessionId"`
	Path       string `json:"path"`
	Method     string `json:"method"`
	Expires    int64  `json:"expiresAtMs"`
}

func trialID(id string) bool {
	if len(id) == 0 || len(id) > 64 {
		return false
	}
	for _, c := range id {
		if !(c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '_') {
			return false
		}
	}
	return true
}

// Separate domains keep formal-route attribution distinct from the legacy
// trial-only route check and from the client-to-upstream capture handoff.
func verifyTrial(raw, sig, key, path, method string, c configuration, now time.Time) (*trialContext, bool) {
	route, _, _ := strings.Cut(path, "?")
	return verifyTrialScope(raw, sig, key, "trial-context-v1\n", path, method, c.Routes[route], c.Capabilities[route], c.Revisions[route], now)
}

func verifyPublishedTrial(raw, sig, key, path, method, iface, capability, revision string, now time.Time) (*trialContext, bool) {
	t, ok := verifyTrialScope(raw, sig, key, "published-trial-context-v1\n", path, method, iface, capability, revision, now)
	if !ok {
		return nil, false
	}
	started, _ := time.Parse(time.RFC3339Nano, t.Started)
	if now.Sub(started) > time.Minute {
		return nil, false
	}
	return t, true
}

func verifyTrialScope(raw, sig, key, domain, path, method, iface, capability, revision string, now time.Time) (*trialContext, bool) {
	if len(raw) == 0 || len(raw) > 4096 || len(sig) != 64 {
		return nil, false
	}
	secret, e := hex.DecodeString(key)
	if e != nil || len(secret) != 32 {
		return nil, false
	}
	signature, e := hex.DecodeString(sig)
	if e != nil || len(signature) != 32 {
		return nil, false
	}
	mac := hmac.New(sha256.New, secret)
	mac.Write([]byte(domain + raw))
	if !hmac.Equal(mac.Sum(nil), signature) {
		return nil, false
	}
	bytes, e := base64.RawURLEncoding.DecodeString(raw)
	if e != nil {
		return nil, false
	}
	var t trialContext
	decoder := json.NewDecoder(strings.NewReader(string(bytes)))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&t) != nil {
		return nil, false
	}
	// Only a complete single JSON object is accepted.
	var trailing interface{}
	if decoder.Decode(&trailing) != io.EOF {
		return nil, false
	}
	if len(t.Call) != 37 || (!strings.HasPrefix(t.Call, "call_") && !strings.HasPrefix(t.Call, "call-")) {
		return nil, false
	}
	if _, e := hex.DecodeString(t.Call[5:]); e != nil {
		return nil, false
	}
	started, e := time.Parse(time.RFC3339Nano, t.Started)
	if e != nil || started.Nanosecond()%1000000 != 0 || started.After(now.Add(time.Second)) || t.Version != 1 || !trialID(t.User) || !trialID(t.Capability) || !trialID(t.Interface) || !trialID(t.Revision) || len(t.Session) > 128 || t.Path != path || t.Method != method || (method != "POST" && method != "GET") || t.Expires <= now.UnixMilli() || t.Expires > now.Add(time.Minute).UnixMilli() || iface != t.Interface || capability != t.Capability || revision != t.Revision {
		return nil, false
	}
	return &t, true
}
