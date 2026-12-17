package main

import (
	"encoding/json"
	"github.com/tidwall/gjson"
	"testing"
)

func TestStatusLimitAndOriginalStreamArePreserved(t *testing.T) {
	var c config
	if parseConfig(gjson.Parse(`{"statuses":[401,403,429,503]}`), &c) != nil {
		t.Fatal("valid config")
	}
	for _, test := range []struct {
		status              int
		size, media, method string
		ok                  bool
	}{{503, "128", "application/json", "POST", true}, {200, "128", "application/json", "POST", false}, {503, "", "application/json", "POST", false}, {503, "1100000", "application/json", "POST", false}, {503, "0", "application/json", "POST", false}, {503, "128", "text/event-stream", "POST", false}, {503, "128", "application/json", "HEAD", false}} {
		if eligible(c, test.status, test.size, test.media, test.method) != test.ok {
			t.Fatal(test)
		}
	}
	var out map[string]map[string]any
	json.Unmarshal(formatted(c, 503), &out)
	if out["error"]["status"].(float64) != 503 || out["error"]["code"] != "SERVICE_UNAVAILABLE" {
		t.Fatal("failure status changed")
	}
}
func TestUnsafeTemplateAndSuccessMappingReject(t *testing.T) {
	for _, raw := range []string{`{"statuses":[200]}`, `{"statuses":[503],"body":"not-json"}`, `{"statuses":[]}`, `{"statuses":[503],"max_response_bytes":1}`} {
		var c config
		if parseConfig(gjson.Parse(raw), &c) == nil {
			t.Fatal("unsafe accepted")
		}
	}
	var c config
	if parseConfig(gjson.Parse(`{"statuses":[503],"body":"{\"error\":{\"code\":\"CUSTOM\"}}"}`), &c) != nil || string(formatted(c, 503)) != `{"error":{"code":"CUSTOM"}}` {
		t.Fatal("template lost")
	}
}
