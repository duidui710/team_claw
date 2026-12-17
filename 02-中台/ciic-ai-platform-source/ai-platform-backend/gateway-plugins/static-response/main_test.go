package main

import (
	"github.com/tidwall/gjson"
	"testing"
)

func TestBoundedStaticPolicies(t *testing.T) {
	for _, raw := range []string{`{"status":200,"body":"{\"mock\":true}"}`, `{"status":503,"body":"{}","max_request_bytes":16777216}`} {
		var c config
		if parseConfig(gjson.Parse(raw), &c) != nil || !c.Enabled {
			t.Fatal("valid policy")
		}
	}
	for _, raw := range []string{`{"status":199,"body":"{}"}`, `{"status":204,"body":"{}"}`, `{"status":200,"body":"not-json"}`, `{"status":200,"body":"{}","max_request_bytes":1}`} {
		var c config
		if parseConfig(gjson.Parse(raw), &c) == nil {
			t.Fatal("invalid policy")
		}
	}
}
