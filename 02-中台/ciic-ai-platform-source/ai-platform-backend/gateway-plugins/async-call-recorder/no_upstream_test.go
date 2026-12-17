package main

import "testing"

func TestStaticScopeBoundedKnownAndExplicit(t *testing.T) {
	c := configuration{FourViews: true, Routes: map[string]string{"/static": "i"}, NoUpstreamInterfaces: map[string]bool{"i": true}}
	if !c.valid() {
		t.Fatal("known static scope")
	}
	c.NoUpstreamInterfaces["unknown"] = true
	if c.valid() {
		t.Fatal("unknown scope")
	}
	delete(c.NoUpstreamInterfaces, "unknown")
	c.FourViews = false
	if c.valid() {
		t.Fatal("four views required")
	}
}

func TestStaticDeclarationNeedsActualLocalReply(t *testing.T) {
	for _, detail := range []string{"", "via_upstream", "via_wasm::other::error", "platform.static-response.forged"} {
		if staticReplyConfirmed(detail) {
			t.Fatal("not an actual static reply")
		}
	}
	if !staticReplyConfirmed("via_wasm::platform-static::platform.static-response") {
		t.Fatal("local reply marker")
	}
}

func TestLocalMcpReplyExactScope(t *testing.T) {
	detail := "via_wasm::review.owned-plugin::mcp:owned:initialize"
	c := configuration{FourViews: true, Routes: map[string]string{"/mcp": "i"}, MCPRoutes: map[string]bool{"/mcp": true}, LocalMcpReplyDetails: map[string][]string{"i": {detail}}}
	if !c.valid() || !c.localMcpReplyConfirmed("i", detail) {
		t.Fatal("valid exact local MCP fact")
	}
	for _, actual := range []string{"", detail + "-forged", "via_wasm::other::mcp:owned:initialize", "via_upstream"} {
		if c.localMcpReplyConfirmed("i", actual) {
			t.Fatal("untrusted fact")
		}
	}
	if c.localMcpReplyConfirmed("other", detail) {
		t.Fatal("cross-interface fact")
	}
	c.LocalMcpReplyDetails["i"] = []string{"via_wasm::review.owned-plugin::mcp:owned:tools/call"}
	if c.valid() {
		t.Fatal("tool call cannot declare no upstream")
	}
	c.LocalMcpReplyDetails["i"] = []string{detail}
	c.MCPRoutes["/mcp"] = false
	if c.valid() {
		t.Fatal("HTTP route cannot declare MCP local reply")
	}
}
