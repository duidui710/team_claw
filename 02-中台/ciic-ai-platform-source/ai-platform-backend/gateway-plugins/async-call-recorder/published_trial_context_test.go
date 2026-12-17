package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"testing"
	"time"
)

func TestPublishedTrialContextUsesSelectedRouteNotSharedPath(t *testing.T) {
	v, _, key, now := trialFixture()
	v.Path = "/v1/chat/completions"
	sign := func(v trialContext, domain string) (string, string) {
		body, _ := json.Marshal(v)
		raw := base64.RawURLEncoding.EncodeToString(body)
		decoded, _ := hex.DecodeString(key)
		mac := hmac.New(sha256.New, decoded)
		mac.Write([]byte(domain + raw))
		return raw, hex.EncodeToString(mac.Sum(nil))
	}
	raw, sig := sign(v, "published-trial-context-v1\n")
	if got, ok := verifyPublishedTrial(raw, sig, key, v.Path, v.Method, v.Interface, v.Capability, v.Revision, now); !ok || *got != v {
		t.Fatal("the same call, user, session and route scope must survive")
	}
	for _, tc := range []struct {
		path, method, iface, cap, rev, signature string
		clock                                    time.Time
	}{
		{v.Path, v.Method, "other_interface", v.Capability, v.Revision, sig, now},
		{v.Path, v.Method, v.Interface, "other_capability", v.Revision, sig, now},
		{v.Path, v.Method, v.Interface, v.Capability, "other_revision", sig, now},
		{v.Path + "?model=other", v.Method, v.Interface, v.Capability, v.Revision, sig, now},
		{v.Path, "GET", v.Interface, v.Capability, v.Revision, sig, now},
		{v.Path, v.Method, v.Interface, v.Capability, v.Revision, sig, time.UnixMilli(v.Expires)},
		{v.Path, v.Method, v.Interface, v.Capability, v.Revision, "invalid", now},
	} {
		if _, ok := verifyPublishedTrial(raw, tc.signature, key, tc.path, tc.method, tc.iface, tc.cap, tc.rev, tc.clock); ok {
			t.Fatalf("accepted attribution for different method, target, scope, time or signature")
		}
	}
	_, legacy := sign(v, "trial-context-v1\n")
	if _, ok := verifyPublishedTrial(raw, legacy, key, v.Path, v.Method, v.Interface, v.Capability, v.Revision, now); ok {
		t.Fatal("legacy signature accepted in published route domain")
	}
}
