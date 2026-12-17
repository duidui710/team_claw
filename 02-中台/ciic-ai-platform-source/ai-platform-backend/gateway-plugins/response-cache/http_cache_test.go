package main

import "testing"

func TestHttpSafeReadAndRequestIsolation(t *testing.T) {
	h := [][2]string{{":method", "GET"}, {":path", "/query?a=1"}, {"accept-encoding", "identity"}}
	if !safeRead("GET", true, h) {
		t.Fatal("safe read rejected")
	}
	for _, v := range []struct{ k, v string }{{"cookie", "user=a"}, {"range", "bytes=0-2"}, {"if-none-match", "a"}, {"accept-encoding", "gzip"}, {"content-length", "1"}, {"cache-control", "no-cache"}} {
		if safeRead("GET", true, append(h, [2]string{v.k, v.v})) {
			t.Fatal("unsafe request cached", v.k)
		}
	}
	if safeRead("POST", true, h) || safeRead("GET", false, h) {
		t.Fatal("unsafe method/body")
	}
	key := cacheKey("app", "revision", h, nil)
	for _, other := range []string{cacheKey("other", "revision", h, nil), cacheKey("app", "next", h, nil), cacheKey("app", "revision", [][2]string{{":method", "GET"}, {":path", "/query?a=2"}}, nil)} {
		if key == other {
			t.Fatal("request scope collision")
		}
	}
}
func TestHttpOriginalHeadersAndOriginPolicy(t *testing.T) {
	h := [][2]string{{"content-type", "application/json"}, {"content-length", "100"}, {"x-business-version", "a"}, {"etag", "v1"}, {"x-platform-call-id", "old"}, {"cache-control", "max-age=3"}}
	out, ttl, ok := storedHeaders(h, 60)
	if !ok || ttl != 3 || len(out) != 3 {
		t.Fatal("business header/origin TTL loss")
	}
	for _, v := range []struct{ k, v string }{{"set-cookie", "a=b"}, {"vary", "*"}, {"cache-control", "no-store"}, {"cache-control", "private"}, {"cache-control", "max-age=0"}, {"content-encoding", "gzip"}, {"x-danger", "line\r\nother"}} {
		if _, _, ok := storedHeaders(append(h, [2]string{v.k, v.v}), 60); ok {
			t.Fatal("unsafe response cached", v.k)
		}
	}
	s := stream{r: route{Protocol: "HTTP"}}
	if !s.cacheable([]byte(`[1,2]`)) || s.cacheable([]byte(`{"error":"failed"}`)) || s.cacheable(make([]byte, responseLimit+1)) {
		t.Fatal("HTTP JSON safety")
	}
	if (&stream{}).cacheable([]byte(`[1,2]`)) {
		t.Fatal("model behavior changed")
	}
}

func TestHttpConnectionHeadersAreNotStoredOrReplayed(t *testing.T) {
	for _, directive := range []string{"close", "keep-alive", "Keep-Alive, close"} {
		out, ttl, ok := storedHeaders([][2]string{{"connection", directive}, {"keep-alive", "timeout=5"},
			{"x-business-version", "a"}}, 60)
		if !ok || ttl != 60 || len(out) != 1 || out[0] != [2]string{"x-business-version", "a"} {
			t.Fatalf("ordinary connection directive %q changed cacheability or escaped into the entry: %v", directive, out)
		}
	}
	for _, unsafe := range []string{"", "upgrade", "keep-alive, x-private-hop", "close,"} {
		if _, _, ok := storedHeaders([][2]string{{"connection", unsafe}}, 60); ok {
			t.Fatalf("unrecognized connection option %q was accepted", unsafe)
		}
	}
}
