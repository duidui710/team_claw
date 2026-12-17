package main

import "testing"

func TestAllSelectedDimensionsMustMatch(t *testing.T) {
	c := config{Rules: []rule{{Enabled: true, Targets: scope{
		Domains: []string{"internal.example", "second.example"},
		Routes:  []string{"ocr", "model"}, Services: []string{"upstream.dns"},
	}}}}
	for _, item := range []struct {
		host, route, service string
		want                 bool
	}{
		{"INTERNAL.EXAMPLE:443", "ocr", "outbound|80||upstream.dns", true},
		{"second.example", "model", "outbound|80||upstream.dns", true},
		{"external.example", "ocr", "outbound|80||upstream.dns", false},
		{"internal.example", "workflow", "outbound|80||upstream.dns", false},
		{"internal.example", "ocr", "outbound|80||other.dns", false},
	} {
		hit := c.match(hostPart(item.host), item.route, clusterHost(item.service))
		if (hit != nil) != item.want {
			t.Fatalf("unexpected match for %q, %q, %q", item.host, item.route, item.service)
		}
	}
}

func TestIPListsAndExplicitCorsCache(t *testing.T) {
	cfg := config{}
	doc := []byte(`{"kind":"ip-restriction","rules":[{"enabled":true,"conditions":{"domain":["internal.example"]},"settings":{"allow":["2001:db8::/32","192.0.2.0/24"]}}]}`)
	if err := parse(doc, &cfg); err != nil {
		t.Fatal(err)
	}
	r := cfg.Rules[0]
	for _, ip := range []string{"[2001:db8::1]:4321", "192.0.2.25:1234"} {
		if !r.permitsIP(ip) {
			t.Fatalf("address not admitted: %s", ip)
		}
	}
	if r.permitsIP("2001:db9::1") || r.permitsIP("") {
		t.Fatal("unlisted or missing address admitted")
	}
	cfg = config{}
	doc = []byte(`{"kind":"cors","rules":[{"enabled":true,"conditions":{"ingress":["ocr"]},"settings":{"allow_origin_patterns":["https://*.example.test"],"max_age":0}}]}`)
	if err := parse(doc, &cfg); err != nil {
		t.Fatal(err)
	}
	s := cfg.Rules[0].Settings
	if s.MaxAge == nil || *s.MaxAge != 0 {
		t.Fatal("explicit zero lost")
	}
	if corsOrigin(s, "https://app.example.test") != "https://app.example.test" || corsOrigin(s, "https://other.test") != "" {
		t.Fatal("unexpected origin match")
	}
}

func TestMoreSpecificScopeWinsAndInactiveRulesAreSkipped(t *testing.T) {
	var c config
	doc := []byte(`{"kind":"request-block","rules":[
		{"enabled":true,"conditions":{"ingress":["reports"]},"settings":{"blocked_code":451}},
		{"enabled":false,"conditions":{"ingress":["reports"],"domain":["a.test"],"service":["example.dns"]},"settings":{"blocked_code":452}},
		{"enabled":true,"conditions":{"ingress":["reports"],"domain":["a.test"]},"settings":{"blocked_code":453}}
	]}`)
	if err := parse(doc, &c); err != nil {
		t.Fatal(err)
	}
	if row := c.match("a.test", "reports", "example.dns"); row == nil || row.Settings.BlockedCode != 453 {
		t.Fatal("expected the most specific enabled rule")
	}
	if row := c.match("b.test", "reports", "example.dns"); row == nil || row.Settings.BlockedCode != 451 {
		t.Fatal("expected the route-only rule on a different domain")
	}
}
