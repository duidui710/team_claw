// request-target-block is an independent Higress extension for exact request-target matching.
// Install only with a native matchRule on the intended routes; it does not replace request-block.
package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"strings"

	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/higress-group/wasm-go/pkg/wrapper"
)

type config struct {
	Targets       []string `json:"block_exact_urls"`
	CaseSensitive bool     `json:"case_sensitive"`
	Status        uint32   `json:"blocked_code"`
	Message       string   `json:"blocked_message"`
	matches       map[string]struct{}
}

func main() {}

func init() {
	wrapper.SetCtx("platform-request-target-block", wrapper.ParseRawConfig(parse), wrapper.ProcessRequestHeaders(onHeaders))
}

func parse(raw []byte, out *config) error {
	if len(raw) == 0 || len(raw) > 131072 {
		return fmt.Errorf("invalid exact target rule size")
	}
	// The Higress matcher passes the selected rule, including its scope selector.
	// Only exact ingress scope is supported by this extension; other selectors and
	// unexpected business fields are rejected instead of silently broadening scope.
	decoded := struct {
		config
		MatchRoute []string `json:"_match_route_"`
	}{config: config{Status: 403}}
	decoder := json.NewDecoder(bytes.NewReader(raw))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&decoded); err != nil || decoder.Decode(new(any)) != io.EOF {
		return fmt.Errorf("invalid exact target rule")
	}
	next := decoded.config
	if len(next.Targets) < 1 || len(next.Targets) > 64 || next.Status <= 100 || next.Status > 599 || len(next.Message) > 4096 {
		return fmt.Errorf("invalid exact target rule bounds")
	}
	next.matches = make(map[string]struct{}, len(next.Targets))
	for _, target := range next.Targets {
		if !strings.HasPrefix(target, "/") || len(target) > 256 || strings.ContainsRune(target, '#') ||
			strings.ContainsFunc(target, func(r rune) bool { return r <= ' ' || r == 127 }) {
			return fmt.Errorf("expected a bounded relative request target")
		}
		key := next.key(target)
		if _, exists := next.matches[key]; exists {
			return fmt.Errorf("duplicate exact request target")
		}
		next.matches[key] = struct{}{}
	}
	*out = next
	return nil
}

func (c config) key(target string) string {
	if !c.CaseSensitive {
		return strings.ToLower(target)
	}
	return target
}

func (c config) blocks(target string) bool {
	_, found := c.matches[c.key(target)]
	return found
}

func onHeaders(ctx wrapper.HttpContext, cfg config) types.Action {
	ctx.DontReadRequestBody()
	// Envoy sends the request target as received by this filter, including its query. Do not
	// strip the query, URL-decode, or use substring matching here.
	target, err := proxywasm.GetHttpRequestHeader(":path")
	if err == nil && cfg.blocks(target) {
		_ = proxywasm.SendHttpResponseWithDetail(cfg.Status, "platform.request_target_block.exact", nil, []byte(cfg.Message), -1)
	}
	return types.ActionContinue
}
