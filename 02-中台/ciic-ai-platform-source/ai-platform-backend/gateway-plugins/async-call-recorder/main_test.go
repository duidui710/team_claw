package main

import (
	"testing"
	"time"
)

func TestQueueOwnsBoundedCopy(t *testing.T) {
	p := &plugin{}
	data := []byte("sample")
	if !p.offer(envelope{Type: "RAW_PART"}, data) {
		t.Fatal("rejected")
	}
	data[0] = 'X'
	if string(p.queue[0].data) != "sample" {
		t.Fatal("buffer reused")
	}
	p.used = maxBytes - 512
	if p.offer(envelope{}, []byte{1}) {
		t.Fatal("byte cap exceeded")
	}
	if p.gaps != 1 {
		t.Fatal("missing gap")
	}
}
func TestMetadataCannotGrowUnlimitedQueue(t *testing.T) {
	p := &plugin{}
	for i := 0; i < maxPackets; i++ {
		if !p.offer(envelope{Type: "START"}, nil) {
			t.Fatal("early cap")
		}
	}
	if p.offer(envelope{}, nil) {
		t.Fatal("packet cap exceeded")
	}
	if p.used != maxPackets*512 {
		t.Fatal("unexpected budget")
	}
}

func TestEmptyTerminalBodyIsNotMissingCapture(t *testing.T) {
	s := &stream{meta: envelope{Call: "sample"}}
	s.OnHttpRequestBody(0, true)
	s.OnHttpResponseBody(0, true)
	if s.failed || !s.responseComplete {
		t.Fatal("empty terminal callback must finalize without a body read or gap")
	}
}
func TestTimingUsesGatewayClockAndLeavesMissingBodyUnset(t *testing.T) {
	start := time.Unix(123, 0)
	s := &stream{requestStart: start}
	s.recordTimings(start.Add(400 * time.Millisecond))
	if s.meta.DurationMs == nil || *s.meta.DurationMs != 400 || s.meta.FirstBodyMs != nil {
		t.Fatal("bodyless response must keep duration and omit first body")
	}
	withBody := &stream{requestStart: start, responseBodyStart: start.Add(80 * time.Millisecond)}
	withBody.recordTimings(start.Add(400 * time.Millisecond))
	if withBody.meta.FirstBodyMs == nil || *withBody.meta.FirstBodyMs != 80 {
		t.Fatal("first body uses the same gateway clock")
	}
	socket := &stream{requestStart: start, webSocket: true}
	socket.recordTimings(start.Add(time.Second))
	if socket.meta.DurationMs != nil {
		t.Fatal("WebSocket lifetime must not become HTTP latency")
	}
}
func TestDeclaredRoutesAreExactAndScoped(t *testing.T) {
	c := configuration{Routes: map[string]string{"/model": "model", "/mcp": "tools"}, MCPRoutes: map[string]bool{"/mcp": true}}
	if !c.valid() {
		t.Fatal("valid rejected")
	}
	id, mcp := c.route("/mcp?cursor=abc")
	if id != "tools" || !mcp {
		t.Fatal("query mapping failed")
	}
	for _, path := range []string{"/mcp/extra", "/other", "/MCP", "/platform-capture-review"} {
		if id, _ := c.route(path); id != "" {
			t.Fatal("undeclared route captured")
		}
	}
}
func TestInvalidOrUnboundedDeclarationsRejected(t *testing.T) {
	for _, path := range []string{"relative", "/a*", "/a?x=1", "/a%2Fb", "/../a"} {
		if (configuration{Routes: map[string]string{path: "test"}}).valid() {
			t.Fatal("ambiguous path accepted")
		}
	}
	if (configuration{MCPRoutes: map[string]bool{"/mcp": true}}).valid() {
		t.Fatal("orphan protocol rule accepted")
	}
	c := configuration{Routes: map[string]string{}}
	for i := 0; i < 65; i++ {
		c.Routes["/"+string(rune('a'+i))] = "test"
	}
	if c.valid() {
		t.Fatal("unbounded routes accepted")
	}
}

func TestFormalTransportRequiresExplicitSafeTarget(t *testing.T) {
	c := configuration{CollectorCluster: "outbound|18872||collector.platform.svc.cluster.local", CollectorAuthority: "collector.platform.svc.cluster.local:18872"}
	cluster, authority, ok := c.transport()
	if !ok || cluster != c.CollectorCluster || authority != c.CollectorAuthority {
		t.Fatal("configured target lost")
	}
	for _, bad := range []configuration{{}, {CollectorCluster: c.CollectorCluster}, {CollectorAuthority: c.CollectorAuthority}, {CollectorCluster: "outbound|0||collector", CollectorAuthority: "collector"}, {CollectorCluster: "outbound|18872||../collector", CollectorAuthority: "collector"}, {CollectorCluster: c.CollectorCluster, CollectorAuthority: "https://collector"}, {CollectorCluster: c.CollectorCluster, CollectorAuthority: "collector:bad"}, {CollectorCluster: "inbound|18872||collector", CollectorAuthority: "collector"}} {
		if _, _, ok := bad.transport(); ok {
			t.Fatal("unsafe target accepted")
		}
	}
}
func TestFormalModeCannotUseSyntheticSkipOrDefaultRoute(t *testing.T) {
	c := configuration{Interface: "capture-review-http", Routes: map[string]string{"/declared": "http"}}
	if c.skipCapture("off") {
		t.Fatal("formal log bypass")
	}
	c.Routes = nil
	if id, _ := c.route("/platform-capture-review"); id != "" {
		t.Fatal("implicit test route captured")
	}
	c.Synthetic = true
	if !c.skipCapture("off") {
		t.Fatal("explicit review compatibility lost")
	}
	if _, _, ok := c.transport(); !ok {
		t.Fatal("explicit review default missing")
	}
}

func TestCacheFactsRequireDeclaredExactInternalDetail(t *testing.T) {
	c := configuration{Routes: map[string]string{"/model": "model"}, ResponseCacheDetails: map[string]string{"/model": "via_wasm::platform.cache::platform.response-cache.hit"}}
	if !c.valid() {
		t.Fatal("valid internal marker rejected")
	}
	for _, bad := range []string{"HIT", "ai-cache.hit", "via_wasm::cache::arbitrary"} {
		c.ResponseCacheDetails["/model"] = bad
		if c.valid() {
			t.Fatal("untrusted marker accepted")
		}
	}
	c.ResponseCacheDetails = map[string]string{"/undeclared": "via_wasm::platform.cache::platform.response-cache.hit"}
	if c.valid() {
		t.Fatal("undeclared cache marker accepted")
	}
}
