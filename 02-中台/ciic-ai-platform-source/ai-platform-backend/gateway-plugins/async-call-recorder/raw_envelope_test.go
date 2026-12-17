package main

import (
	"encoding/json"
	"reflect"
	"testing"
)

func TestRawPacketWireCompatibility(t *testing.T) {
	ms := int64(0)
	base := envelope{Type: "RAW_PART", Call: "call_sample", Interface: "i", Started: "2026-12-14T00:00:00Z", CaptureViews: fourViewsVersion,
		Source: "TRIAL", User: "u", App: "a", Capability: "c", Revision: "r", RouteRevision: "router",
		Session: "测试<&>\"\\\t\u2028\xff", Location: "RESPONSE_CLIENT", Media: "text/event-stream",
		Size: 65536, Sequence: 1023, HTTP: 200, RequestChunks: 1, ResponseChunks: 2, RequestBytes: 3, ResponseBytes: 4,
		RequestUpstreamChunks: 5, ResponseUpstreamChunks: 6, RequestUpstreamBytes: 7, ResponseUpstreamBytes: 8,
		ResponseChunkMs: &ms, Gap: true, DurableCapture: true, UpstreamCaptureExpected: true, RequestContextExpected: true}
	fallback := base
	fallback.UpstreamCluster = "sample"
	for _, m := range []envelope{{Type: "RAW_PART"}, {Type: "START"}, base, fallback} {
		want, err := json.Marshal(m)
		if err != nil {
			t.Fatal(err)
		}
		got, err := appendPacketMetadata([]byte("prefix"), m)
		if err != nil || string(got[:6]) != "prefix" {
			t.Fatalf("append contract: %q %v", got, err)
		}
		var wantFields, gotFields map[string]any
		if err := json.Unmarshal(want, &wantFields); err != nil {
			t.Fatal(err)
		}
		if err := json.Unmarshal(got[6:], &gotFields); err != nil || !reflect.DeepEqual(wantFields, gotFields) {
			t.Fatalf("wire differs: got=%s want=%s error=%v", got[6:], want, err)
		}
	}
}
