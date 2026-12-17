package main

import (
	"strings"
	"testing"
)

func TestMcpResponseSessionBounds(t *testing.T) {
	if !validMcpSession("session-1") {
		t.Fatal("valid rejected")
	}
	for _, s := range []string{"", "contains space", "bad\r\n", strings.Repeat("a", 129), "中文"} {
		if validMcpSession(s) {
			t.Fatal("invalid accepted")
		}
	}
}
