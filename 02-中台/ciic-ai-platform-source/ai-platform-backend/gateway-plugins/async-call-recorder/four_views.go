package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"strings"
	"time"
)

const fourViewsVersion = "FOUR_VIEWS_V1"
const captureLinkHeader = "x-platform-internal-capture-link"

// Signed metadata is overwritten at ingress and removed before upstream dispatch.
// It contains neither body nor application Key.
func signCaptureLink(meta envelope, token string) (string, error) {
	key, err := hex.DecodeString(token)
	if err != nil || len(key) != 32 {
		return "", errors.New("capture key")
	}
	raw, err := json.Marshal(meta)
	if err != nil || len(raw) > 4096 {
		return "", errors.New("capture context")
	}
	mac := hmac.New(sha256.New, key)
	mac.Write(raw)
	return base64.RawURLEncoding.EncodeToString(raw) + "." + hex.EncodeToString(mac.Sum(nil)), nil
}
func verifyCaptureLink(link, token string, c configuration, now time.Time) (envelope, bool) {
	var meta envelope
	if len(link) > 8192 {
		return meta, false
	}
	parts := strings.Split(link, ".")
	if len(parts) != 2 {
		return meta, false
	}
	raw, err := base64.RawURLEncoding.DecodeString(parts[0])
	if err != nil || len(raw) > 4096 {
		return meta, false
	}
	key, err := hex.DecodeString(token)
	if err != nil || len(key) != 32 {
		return meta, false
	}
	sig, err := hex.DecodeString(parts[1])
	if err != nil {
		return meta, false
	}
	mac := hmac.New(sha256.New, key)
	mac.Write(raw)
	if !hmac.Equal(sig, mac.Sum(nil)) {
		return meta, false
	}
	if json.Unmarshal(raw, &meta) != nil || meta.CaptureViews != fourViewsVersion || !meta.UpstreamCaptureExpected || meta.Type != "" {
		return envelope{}, false
	}
	started, err := time.Parse(time.RFC3339Nano, meta.Started)
	if err != nil || now.Sub(started) > 5*time.Minute || started.Sub(now) > time.Minute {
		return envelope{}, false
	}
	if len(meta.Call) != 37 || !(strings.HasPrefix(meta.Call, "call_") || meta.Source == "TRIAL" && strings.HasPrefix(meta.Call, "call-")) {
		return envelope{}, false
	}
	if _, err = hex.DecodeString(meta.Call[5:]); err != nil {
		return envelope{}, false
	}
	if len(c.TrialContextKeys) > 0 && meta.Source != "TRIAL" {
		return envelope{}, false
	}
	if c.AcceptSignedScope && len(c.TrialContextKeys) == 0 {
		return meta, true
	}
	for path, id := range c.Routes {
		if meta.Interface == id && meta.Capability == c.Capabilities[path] && meta.Revision == c.Revisions[path] {
			return meta, true
		}
	}
	return envelope{}, false
}
func (s *stream) upstreamHeaders(end bool, routeName string) types.Action {
	// This observer runs after native path/model conversion; removing its private
	// link must not rematch the already selected route against the rewritten path.
	_ = proxywasm.SetProperty([]string{"clear_route_cache"}, []byte("off"))
	link, _ := proxywasm.GetHttpRequestHeader(captureLinkHeader)
	meta, ok := verifyCaptureLink(link, s.p.token, s.p.cfg, time.Now())
	if !ok {
		if s.p.cfg.DurableAck {
			s.captureAbort()
			return types.ActionPause
		}
		// A scoped trial observer must leave another observer's valid handoff intact.
		if len(s.p.cfg.TrialContextKeys) == 0 {
			_ = proxywasm.RemoveHttpRequestHeader(captureLinkHeader)
		}
		return types.ActionContinue
	}
	if meta.DurableCapture && s.p.cfg.DelegateProcessAck {
		// The separately scoped strict observer consumes the signed link.
		return types.ActionContinue
	}
	if meta.DurableCapture != s.p.cfg.DurableAck || s.p.cfg.DurableAck && !matchesDurableRoute(s.p.cfg.NativeRoutes[routeName], meta) {
		s.captureAbort()
		return types.ActionPause
	}
	if s.p.cfg.DurableAck && !s.p.cfg.PairedProcessAck {
		proof, err := proxywasm.GetProperty([]string{durableClientProof})
		if err != nil || string(proof) != meta.Call {
			s.captureAbort()
			return types.ActionPause
		}
	}
	if err := proxywasm.RemoveHttpRequestHeader(captureLinkHeader); err != nil && s.p.cfg.DurableAck {
		s.captureAbort()
		return types.ActionPause
	}
	s.meta = meta
	s.requestComplete = end
	s.reqMedia, _ = proxywasm.GetHttpRequestHeader("content-type")
	// The trusted handoff carries the original START metadata. Its stable packet identity
	// allows either observer to deliver it when the other one's batch is lost.
	meta.Type = "START"
	return s.gated(true, func() { s.accept(meta, nil); s.resolve() })
}

// Legacy fields remain compatible; marshaling happens in the asynchronous tick.
func (m envelope) MarshalJSON() ([]byte, error) {
	type plain envelope
	raw, err := json.Marshal(plain(m))
	if err != nil || m.CaptureViews != "" {
		return raw, err
	}
	var fields map[string]json.RawMessage
	if err = json.Unmarshal(raw, &fields); err != nil {
		return nil, err
	}
	for _, key := range []string{"requestUpstreamChunks", "responseUpstreamChunks", "requestUpstreamBytes", "responseUpstreamBytes"} {
		delete(fields, key)
	}
	return json.Marshal(fields)
}
