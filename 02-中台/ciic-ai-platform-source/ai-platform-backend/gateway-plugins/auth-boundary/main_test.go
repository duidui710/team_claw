package main

import (
	"strings"
	"testing"
)

func TestRouteEnvelopeAndStages(t *testing.T) {
	for _, stage := range []string{"clean", "check"} {
		var c config
		raw := `{"_match_route_":["sample"],"stage":"` + stage + `"}`
		if err := parse([]byte(raw), &c); err != nil || c.Stage != stage {
			t.Fatalf("valid stage %q rejected: %v", stage, err)
		}
	}
}

func TestInvalidPolicyRejected(t *testing.T) {
	for _, raw := range []string{
		`{}`, `null`, `{"stage":"other"}`, `{"stage":"check","unknown":true}`,
		`{"_match_route_":[],"stage":null}`, strings.Repeat(" ", 4097),
	} {
		var c config
		if parse([]byte(raw), &c) == nil {
			t.Fatalf("invalid configuration accepted: %.60q", raw)
		}
	}
}
