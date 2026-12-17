package main

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestOriginalGetPreservesTargetWithoutNormalization(t *testing.T) {
	target := "/read?a=1&a=2&x=%2f+%E4%B8%AD&empty="
	raw, ok := requestContext("GET", "https", "Example.internal:443", target)
	if !ok {
		t.Fatal("valid target rejected")
	}
	var v originalRequest
	json.Unmarshal(raw, &v)
	if v.Target != target || v.URL != "https://Example.internal:443"+target {
		t.Fatal("request rewritten")
	}
	if strings.Contains(string(raw), "Authorization") {
		t.Fatal("credential header captured")
	}
}
func TestRequestContextBoundsDoNotCaptureOtherMethods(t *testing.T) {
	for _, v := range []struct{ method, scheme, host, target string }{{"POST", "http", "a", "/read"}, {"GET", "ftp", "a", "/read"}, {"GET", "http", "", "/read"}, {"GET", "http", "a", "/" + strings.Repeat("x", 32768)}, {"GET", "http", "a", "/x\r\n"}, {"GET", "http", "a", "/" + string([]byte{255})}} {
		if _, ok := requestContext(v.method, v.scheme, v.host, v.target); ok {
			t.Fatal("unsafe context")
		}
	}
}
