package main

import (
	"encoding/json"
	"strings"
	"testing"
)

func sample() config {
	return config{Version: 1, Consumers: map[string]string{"old-key-consumer": "a", "new-key-consumer": "a", "foreign": "b"}, Routes: map[string]map[string][]window{"/model": {"a": {{From: 1000, Until: 2000}, {From: 3000, Until: 4000}}, "b": {{}}}, "/ocr": {"a": {{From: 1500, Until: 1700}}}, "/empty": {}}}
}
func TestTimeBoundariesAndUnion(t *testing.T) {
	c := sample()
	for _, test := range []struct {
		now  int64
		want bool
	}{{999, false}, {1000, true}, {1999, true}, {2000, false}, {2999, false}, {3000, true}, {3999, true}, {4000, false}, {0, false}, {-1, false}, {maxEpochMillis + 1, false}} {
		if got := c.allowed("/model?x=1", "old-key-consumer", test.now); got != test.want {
			t.Fatalf("time %d: %v", test.now, got)
		}
	}
}
func TestIdentityAndRouteIsolation(t *testing.T) {
	c := sample()
	for _, test := range []struct {
		path, consumer string
		now            int64
		want           bool
	}{{"/model", "new-key-consumer", 1000, true}, {"/model", "foreign", 5000, true}, {"/ocr", "foreign", 1600, false}, {"/ocr", "old-key-consumer", 1700, false}, {"/empty", "old-key-consumer", 1600, false}, {"/model", "forged", 1600, false}, {"/model", "", 1600, false}, {"/unmanaged", "", 0, false}} {
		if got := c.allowed(test.path, test.consumer, test.now); got != test.want {
			t.Fatalf("%+v: %v", test, got)
		}
	}
}
func TestPersistedConfigurationKeepsDeadline(t *testing.T) {
	b, _ := json.Marshal(sample())
	c, ok := parse(b)
	if !ok || !c.allowed("/model", "new-key-consumer", 1999) || c.allowed("/model", "new-key-consumer", 2000) {
		t.Fatal("restart reset absolute expiry")
	}
}
func TestInvalidConfigFailsClosed(t *testing.T) {
	for _, raw := range []string{`{}`, `null`, `{"version":2,"routes":{"/x":{}}}`, `{"version":1,"routes":{"/x":{}},"typo":1}`, `{"version":1,"routes":{"/x":{}}} {}`, `{"version":1,"routes":{"/x":{"a":[{"from_ms":2,"until_ms":2}]}}}`, `{"version":1,"routes":{"/x":{"a":[{"until_ms":-1}]}}}`, `{"version":1,"routes":{"/x%2f":{}}}`, strings.Repeat(" ", 1024*1024+1)} {
		if _, ok := parse([]byte(raw)); ok {
			t.Fatal("invalid configuration accepted")
		}
	}
	c := sample()
	c.Routes["/model"]["a"] = make([]window, 17)
	b, _ := json.Marshal(c)
	if _, ok := parse(b); ok {
		t.Fatal("unbounded window scan")
	}
}

func TestNativeRouteEnvelopePreservesStrictPolicy(t *testing.T) {
	var c config
	if parseNative([]byte(`{"_match_route_":["managed"],"version":1,"consumers":{"c":"a"},"routes":{"/x":{"a":[{}]}}}`), &c) != nil || !c.allowed("/x", "c", 1000) {
		t.Fatal("native rule envelope rejected valid scoped policy")
	}
	if parseNative([]byte(`{"_match_route_":["managed"],"version":1,"routes":{"/x":{}},"typo":true}`), &c) == nil {
		t.Fatal("framework envelope hid unknown business field")
	}
}

func TestExistingNativeRouteRestrictsOnlyConfiguredConsumers(t *testing.T) {
	raw := []byte(`{"version":1,"consumers":{"app-timed":"a"},"native_routes":{"route-a.internal":{"a":[{"from_ms":100,"until_ms":300}]},"route-b.internal":{"a":[]}}}`)
	cfg, ok := parse(raw)
	if !ok {
		t.Fatal("valid native rule rejected")
	}
	for _, tc := range []struct {
		route, consumer string
		now             int64
		want            bool
	}{
		{"route-a.internal", "app-timed", 99, false},
		{"route-a.internal", "app-timed", 100, true},
		{"route-a.internal", "app-timed", 299, true},
		{"route-a.internal", "app-timed", 300, false},
		{"route-b.internal", "app-timed", 200, false},
		{"route-a.internal", "existing-legacy-key", 200, true},
		{"route-a.internal", "", 200, false},
		{"other-route", "existing-legacy-key", 200, false},
	} {
		if got := cfg.nativeAllowed(tc.route, tc.consumer, tc.now); got != tc.want {
			t.Fatalf("route=%s consumer=%s now=%d got=%v want=%v", tc.route, tc.consumer, tc.now, got, tc.want)
		}
	}
}
