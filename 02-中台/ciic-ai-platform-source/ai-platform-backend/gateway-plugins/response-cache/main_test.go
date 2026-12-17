package main

import "testing"

func TestExactKeyIsolation(t *testing.T) {
	h := [][2]string{{":path", "/model"}, {":authority", "gateway"}, {"x-business-scope", "a"}, {"Authorization", "secret-a"}}
	body := []byte(`{"model":"a","messages":[{"role":"system","content":"a"}]}`)
	key := cacheKey("app-a", "revision-a", h, body)
	for _, different := range []string{cacheKey("app-b", "revision-a", h, body), cacheKey("app-a", "revision-b", h, body), cacheKey("app-a", "revision-a", h, []byte(`{"model":"b"}`)), cacheKey("app-a", "revision-a", append(h, [2]string{"x-business-scope", "b"}), body)} {
		if key == different {
			t.Fatal("scope collision")
		}
	}
	h[3][1] = "secret-b"
	h = append(h, [2]string{"x-request-id", "another-request"}, [2]string{"req-start-time", "different-gateway-timestamp"}, [2]string{"x-platform-internal-capture-link", "per-call-private-context"})
	if key != cacheKey("app-a", "revision-a", h, body) {
		t.Fatal("Key rotation or trace defeats app-scoped cache")
	}
	if len(key) > 100 {
		t.Fatal("raw content in key")
	}
}
func TestRequestAndResponseBounds(t *testing.T) {
	for _, b := range [][]byte{[]byte(`{"stream":true}`), []byte(`{"stream":"false"}`), []byte(`null`), make([]byte, requestLimit+1)} {
		if eligible(b) {
			t.Fatal("unsafe request enabled")
		}
	}
	if !eligible([]byte(`{"model":"a"}`)) {
		t.Fatal("valid rejected")
	}
	for _, b := range [][]byte{[]byte(`{"error":"failed"}`), []byte(`{"choices":[]}`), make([]byte, responseLimit+1)} {
		if cacheable(b) {
			t.Fatal("invalid response cached")
		}
	}
	if !cacheable([]byte(`{"choices":[{"message":{"content":"answer"}}]}`)) {
		t.Fatal("valid rejected")
	}
}
func TestBoundedBackgroundWrites(t *testing.T) {
	p := &plugin{}
	if !p.offer(write{"key", "value", 2}) {
		t.Fatal("rejected")
	}
	p.used = writeLimit
	if p.offer(write{"key", "value", 2}) {
		t.Fatal("unbounded background writes")
	}
}

func TestConfigurationAndMediaBounds(t *testing.T) {
	c := config{Routes: map[string]route{"/model": {Revision: "revision", TTL: 1}}, Consumers: map[string]string{"consumer": "application"}, RedisService: "cache.internal", RedisPort: 6379, Timeout: 50}
	if !c.valid() {
		t.Fatal("valid config rejected")
	}
	for _, service := range []string{"https://cache", "cache internal", "-cache.internal"} {
		c.RedisService = service
		if c.valid() {
			t.Fatal("unsafe Redis target")
		}
	}
	if !jsonMedia("application/json; charset=utf-8") || jsonMedia("application/json-invalid") {
		t.Fatal("media ambiguity")
	}
}

func TestModelRequestsMayOmitContentLength(t *testing.T) {
	for _, length := range []string{"0", "32769", "-1", "unknown"} {
		if eligibleRequestLength(length) {
			t.Fatalf("invalid request length allowed: %q", length)
		}
	}
	for _, length := range []string{"", "32768", "12"} {
		if !eligibleRequestLength(length) {
			t.Fatalf("request length rejected: %q", length)
		}
	}
}
