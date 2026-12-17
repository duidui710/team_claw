package main

import "testing"

func TestStandaloneRawTargets(t *testing.T) {
	var cfg config
	if err := parse([]byte(`{"block_exact_urls":["/Private","/api?token=demo","/f%2Fbar"],"blocked_code":451,"blocked_message":"fixture"}`), &cfg); err != nil {
		t.Fatal(err)
	}
	if cfg.Status != 451 || cfg.Message != "fixture" {
		t.Fatal("custom rejection response is not preserved")
	}
	for target, blocked := range map[string]bool{
		"/Private": true, "/private": true, "/Private-extra": false, "/Private?x=1": false,
		"/api?token=demo": true, "/api": false, "/api?token=demo&x=1": false,
		"/f%2Fbar": true, "/f/bar": false, "": false,
	} {
		if cfg.blocks(target) != blocked {
			t.Errorf("unexpected decision for %q", target)
		}
	}
}

func TestCaseSensitiveAndDefaultStatus(t *testing.T) {
	var cfg config
	if err := parse([]byte(`{"block_exact_urls":["/Private","/private"],"case_sensitive":true}`), &cfg); err != nil {
		t.Fatal(err)
	}
	if cfg.Status != 403 || !cfg.blocks("/Private") || !cfg.blocks("/private") || cfg.blocks("/PRIVATE") {
		t.Fatal("case-sensitive rule or default status changed")
	}
}

func TestRejectMalformedWithoutReplacingConfig(t *testing.T) {
	var cfg config
	if err := parse([]byte(`{"block_exact_urls":["/previous"]}`), &cfg); err != nil {
		t.Fatal(err)
	}
	for _, raw := range []string{
		`{}`, `null`, `{"block_exact_urls":["relative"]}`, `{"block_exact_urls":["/path#fragment"]}`,
		`{"block_exact_urls":["/path\r\n"]}`, `{"block_exact_urls":["/PATH","/path"]}`,
		`{"block_exact_urls":["/path"],"block_urls":["x"]}`,
		`{"block_exact_urls":["/path"],"blocked_code":600}`, `{"block_exact_urls":["/path"]} {}`,
	} {
		if err := parse([]byte(raw), &cfg); err == nil || !cfg.blocks("/previous") {
			t.Errorf("malformed rule replaced prior rule: %s", raw)
		}
	}
}

func TestHigressRouteSelectorIsTheOnlySupportedScope(t *testing.T) {
	var cfg config
	if err := parse([]byte(`{"_match_route_":["fixture-route"],"block_exact_urls":["/fixture"]}`), &cfg); err != nil || !cfg.blocks("/fixture") {
		t.Fatalf("Higress route selector did not load: %v", err)
	}
	for _, raw := range []string{
		`{"_match_route_":"fixture-route","block_exact_urls":["/path"]}`,
		`{"_match_domain_":["fixture.invalid"],"block_exact_urls":["/path"]}`,
		`{"_match_route_prefix_":["fixture"],"block_exact_urls":["/path"]}`,
		`{"_match_service_":["fixture"],"block_exact_urls":["/path"]}`,
	} {
		if err := parse([]byte(raw), &cfg); err == nil || !cfg.blocks("/fixture") {
			t.Errorf("unexpected scope replaced the valid rule: %s", raw)
		}
	}
}
