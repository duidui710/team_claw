package main

import (
	"encoding/json"
	"testing"
)

func TestNativeRouteIdentityDoesNotConfuseSharedOrPrefixPaths(t *testing.T) {
	c := configuration{
		NativeRoutes: map[string]nativeRoute{
			"ai-route-a.internal": {Interface: "nativeiface_a", Capability: "nativecap_a", Revision: "native_revision_a", Protocol: "MODEL"},
			"ai-route-b.internal": {Interface: "nativeiface_b", Capability: "nativecap_b", Revision: "native_revision_b", Protocol: "MODEL"},
			"mcp-prefix":          {Interface: "nativeiface_m", Capability: "nativecap_m", Revision: "native_revision_m", Protocol: "MCP_STREAMABLE_HTTP"},
		},
	}
	if !c.valid() {
		t.Fatal("valid native bindings rejected")
	}
	for _, tc := range []struct {
		path, route, iface, cap, rev string
		mcp                          bool
	}{
		{"/v1/chat/completions", "ai-route-a.internal", "nativeiface_a", "nativecap_a", "native_revision_a", false},
		{"/v1/chat/completions", "ai-route-b.internal", "nativeiface_b", "nativecap_b", "native_revision_b", false},
		{"/mcp/subpath?cursor=abc", "mcp-prefix", "nativeiface_m", "nativecap_m", "native_revision_m", true},
		{"/v1/chat/completions?stream=1", "platform-managed", "", "", "", false},
		{"/unknown", "unrelated", "", "", "", false},
	} {
		iface, mcp, cap, rev := c.routeIdentity(tc.path, tc.route)
		if iface != tc.iface || mcp != tc.mcp || cap != tc.cap || rev != tc.rev {
			t.Fatalf("incorrect identity for route %q: %q %v %q %q", tc.route, iface, mcp, cap, rev)
		}
	}
	legacy := configuration{Routes: map[string]string{"/v1/chat/completions": "interface_managed"}, Capabilities: map[string]string{"/v1/chat/completions": "cap_managed"}, Revisions: map[string]string{"/v1/chat/completions": "revision_managed"}}
	iface, _, cap, rev := legacy.routeIdentity("/v1/chat/completions?stream=1", "platform-managed")
	if iface != "interface_managed" || cap != "cap_managed" || rev != "revision_managed" {
		t.Fatal("legacy path identity changed")
	}
}

func TestNativeRoutesMustBeBoundExactlyToExplicitNativeScope(t *testing.T) {
	binding := nativeRoute{Interface: "nativeiface_a", Capability: "nativecap_a", Revision: "native_revision_a", Protocol: "HTTP"}
	cfg := map[string]interface{}{"native_routes": map[string]nativeRoute{"route-a": binding}, "_match_route_": []string{"route-a"}}
	encode := func(v interface{}) []byte { value, _ := json.Marshal(v); return value }
	if _, _, err := parseNativeConfiguration(encode(cfg)); err == nil {
		t.Fatal("unscoped native recorder accepted")
	}
	if _, routes, err := parseNativeConfiguration(encode(map[string]interface{}{"_rules_": []interface{}{cfg}})); err != nil || len(routes) != 1 {
		t.Fatal("explicit native route scope rejected")
	}
	cfg["_match_route_"] = []string{"route-other"}
	if _, _, err := parseNativeConfiguration(encode(map[string]interface{}{"_rules_": []interface{}{cfg}})); err == nil {
		t.Fatal("mismatched native route scope accepted")
	}
	cfg["_match_route_"] = []string{"route-a"}
	cfg["routes"] = map[string]string{"/overlap": "interface_old"}
	if _, _, err := parseNativeConfiguration(encode(map[string]interface{}{"_rules_": []interface{}{cfg}})); err == nil {
		t.Fatal("mixed native and legacy path mapping accepted")
	}
	delete(cfg, "routes")
	cfg["capture_role"] = "upstream"
	if _, _, err := parseNativeConfiguration(encode(map[string]interface{}{"_rules_": []interface{}{cfg}})); err == nil {
		t.Fatal("upstream native observer must require signed four-view handoff")
	}
	cfg["four_views"] = true
	cfg["accept_signed_scope"] = true
	if _, _, err := parseNativeConfiguration(encode(map[string]interface{}{"_rules_": []interface{}{cfg}})); err != nil {
		t.Fatal("properly scoped upstream native observer rejected")
	}
}

func TestNativeRouteBindingsRequireCompleteSafeIdentity(t *testing.T) {
	valid := nativeRoute{Interface: "nativeiface_a", Capability: "nativecap_a", Revision: "native_revision_a", Protocol: "HTTP"}
	for _, tc := range []struct {
		name    string
		binding nativeRoute
	}{
		{"", valid}, {"route\nforged", valid}, {"route", nativeRoute{Interface: "nativeiface_a", Capability: "nativecap_a", Protocol: "HTTP"}}, {"route", nativeRoute{Interface: "nativeiface_a", Capability: "nativecap_a", Revision: "native_revision_a", Protocol: "OTHER"}},
	} {
		if (configuration{NativeRoutes: map[string]nativeRoute{tc.name: tc.binding}}).valid() {
			t.Fatalf("unsafe binding accepted: %q", tc.name)
		}
	}
}

func TestNativeMcpRouteAllowsSessionAssociationWithinItsScope(t *testing.T) {
	binding := nativeRoute{Interface: "nativeiface_m", Capability: "nativecap_m", Revision: "native_revision_m", Protocol: "MCP_STREAMABLE_HTTP"}
	rule := map[string]interface{}{"native_routes": map[string]nativeRoute{"mcp-server-example.internal": binding}, "_match_route_": []string{"mcp-server-example.internal"}, "mcp_session_link": true}
	raw, _ := json.Marshal(map[string]interface{}{"_rules_": []interface{}{rule}})
	config, _, err := parseNativeConfiguration(raw)
	if err != nil || !config.McpSessionLink {
		t.Fatal("native MCP session association rejected")
	}
	_, mcp, _, _ := config.routeIdentity("/mcp", "mcp-server-example.internal")
	if !mcp {
		t.Fatal("native MCP route did not retain its protocol")
	}
}

func TestNativeScopedBodyLimitsAndLocalResponseRequireOwnedInterface(t *testing.T) {
	const route = "platform-operation-route"
	const iface = "operation_interface"
	binding := nativeRoute{Interface: iface, Capability: "operation_capability", Revision: "operation_revision", Protocol: "HTTP"}
	rule := map[string]interface{}{
		"_match_route_": []string{route}, "native_routes": map[string]nativeRoute{route: binding},
		"four_views": true, "request_body_limits": map[string]int{iface: 16384},
		"response_body_limits": map[string]int{iface: 1024}, "no_upstream_interfaces": map[string]bool{iface: true},
	}
	parse := func() error {
		raw, err := json.Marshal(map[string]interface{}{"_rules_": []interface{}{rule}})
		if err != nil {
			t.Fatal(err)
		}
		_, _, err = parseNativeConfiguration(raw)
		return err
	}
	if err := parse(); err != nil {
		t.Fatalf("market operation's scoped settings should validate: %v", err)
	}
	for _, tc := range []struct {
		key   string
		value interface{}
	}{
		{"request_body_limits", map[string]int{"unbound_interface": 16384}},
		{"response_body_limits", map[string]int{"unbound_interface": 16384}},
		{"response_body_limits", map[string]int{iface: 1023}},
		{"no_upstream_interfaces", map[string]bool{"unbound_interface": true}},
		{"no_upstream_interfaces", map[string]bool{iface: false}},
		{"four_views", false},
	} {
		t.Run(tc.key, func(t *testing.T) {
			old := rule[tc.key]
			rule[tc.key] = tc.value
			defer func() { rule[tc.key] = old }()
			if err := parse(); err == nil {
				t.Fatal("out-of-scope or invalid native settings accepted")
			}
		})
	}
}

func TestOperationCacheDetailsRejectUnboundInterfacesAndLegacyPathKeys(t *testing.T) {
	const marker = "via_wasm::higress-boundary.platform-cache-a::platform.response-cache.hit"
	binding := nativeRoute{Interface: "iface_a", Capability: "cap_a", Revision: "revision_a", Protocol: "HTTP"}
	for _, tc := range []struct {
		name  string
		field string
		key   string
		value string
		valid bool
	}{
		{"bound", "response_cache_interface_details", "iface_a", marker, true},
		{"unbound", "response_cache_interface_details", "iface_b", marker, false},
		{"path not interface", "response_cache_interface_details", "/shared", marker, false},
		{"invalid detail", "response_cache_interface_details", "iface_a", "HIT", false},
		{"legacy path field", "response_cache_details", "/shared", marker, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			rule := map[string]any{"_match_route_": []string{"route-a"}, "native_routes": map[string]nativeRoute{"route-a": binding},
				tc.field: map[string]string{tc.key: tc.value}}
			raw, err := json.Marshal(map[string]any{"_rules_": []any{rule}})
			if err != nil {
				t.Fatal(err)
			}
			if _, _, err = parseNativeConfiguration(raw); (err == nil) != tc.valid {
				t.Fatalf("configure error = %v, want valid=%v", err, tc.valid)
			}
		})
	}
}

func TestCacheDetailIsSelectedByGatewayOperationIdentity(t *testing.T) {
	const marker = "via_wasm::higress-boundary.platform-cache-a::platform.response-cache.hit"
	c := configuration{
		NativeRoutes: map[string]nativeRoute{
			"route-a": {Interface: "iface_a", Capability: "cap_a", Revision: "rev_a", Protocol: "HTTP"},
			"route-b": {Interface: "iface_b", Capability: "cap_a", Revision: "rev_a", Protocol: "HTTP"},
		},
		ResponseCacheInterfaceDetails: map[string]string{"iface_a": marker},
	}
	if !c.valid() {
		t.Fatal("valid native interface cache marker rejected")
	}
	for route, expected := range map[string]string{"route-a": marker, "route-b": "", "external": ""} {
		const path = "/same?query=value"
		id, _, _, _ := c.routeIdentity(path, route)
		if got := c.cacheDetail(path, id); got != expected {
			t.Errorf("route %s cache marker = %q; want %q", route, got, expected)
		}
	}
	legacy := configuration{Routes: map[string]string{"/old": "iface_old"}, ResponseCacheDetails: map[string]string{"/old": marker}}
	if !legacy.valid() || legacy.cacheDetail("/old?query=value", "iface_old") != marker {
		t.Fatal("legacy exact path cache attribution changed")
	}
	legacy.ResponseCacheInterfaceDetails = c.ResponseCacheInterfaceDetails
	if legacy.valid() {
		t.Fatal("interface cache markers must only be used in explicitly scoped native rules")
	}
}
