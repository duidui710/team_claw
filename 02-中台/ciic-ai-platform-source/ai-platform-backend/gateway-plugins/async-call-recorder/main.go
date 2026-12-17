// Explicit deployment transport; synthetic compatibility is opt-in only.
package main

import (
	"crypto/rand"

	"encoding/binary"
	"encoding/hex"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"os"
	"strconv"
	"strings"
	"time"
)

const maxBytes = 4 * 1024 * 1024
const maxPackets = 1024
const maxFlight = 8
const maxBatchAttempts = 32
const batchRetryWindow = 90 * time.Second
const controlPackets = 64
const controlBytes = 256 * 1024
const maxContentChunks = 1024

type configuration struct {
	PairedProcessAck              bool                   `json:"paired_process_ack"`
	DelegateProcessAck            bool                   `json:"delegate_process_ack"`
	ProcessAck                    bool                   `json:"process_ack"`
	DurableAck                    bool                   `json:"durable_ack"`
	LocalMcpReplyDetails          map[string][]string    `json:"local_mcp_reply_details"`
	NoUpstreamInterfaces          map[string]bool        `json:"no_upstream_interfaces"`
	AcceptSignedScope             bool                   `json:"accept_signed_scope"`
	RequestBodyLimits             map[string]int         `json:"request_body_limits"`
	ResponseBodyLimits            map[string]int         `json:"response_body_limits"`
	FourViews                     bool                   `json:"four_views"`
	CaptureRole                   string                 `json:"capture_role"`
	McpSessionLink                bool                   `json:"mcp_session_link"`
	RequestContext                bool                   `json:"request_context"`
	TrialContextKeys              map[string]string      `json:"trial_context_keys"`
	Interface                     string                 `json:"interface_id"`
	Routes                        map[string]string      `json:"routes"`
	MCPRoutes                     map[string]bool        `json:"mcp_routes"`
	Capabilities                  map[string]string      `json:"capabilities"`
	Revisions                     map[string]string      `json:"revisions"`
	Consumers                     map[string]string      `json:"consumers"`
	NativeRoutes                  map[string]nativeRoute `json:"native_routes"`
	ResponseCacheDetails          map[string]string      `json:"response_cache_details"`
	ResponseCacheInterfaceDetails map[string]string      `json:"response_cache_interface_details"`
	Synthetic                     bool                   `json:"synthetic_probe"`
	CollectorCluster              string                 `json:"collector_cluster"`
	CollectorAuthority            string                 `json:"collector_authority"`
}

// Native routes may share a path or use prefixes. Their identity is the route
// selected by the gateway, not a guessed match against the request URL.
type nativeRoute struct {
	Interface  string `json:"interface_id"`
	Capability string `json:"capability_id"`
	Revision   string `json:"revision_id"`
	Protocol   string `json:"protocol"`
}

// Body limits and local-response declarations bind to an interface, not a URL.
// Scoped rules validate their native route keys separately in parseNativeConfiguration.
func (c configuration) hasInterface(id string) bool {
	if id == "" {
		return false
	}
	for _, iface := range c.Routes {
		if iface == id {
			return true
		}
	}
	for _, route := range c.NativeRoutes {
		if route.Interface == id {
			return true
		}
	}
	return false
}

func (c configuration) valid() bool {
	if c.DelegateProcessAck && (c.DurableAck || c.CaptureRole != "upstream" || !c.AcceptSignedScope || !c.FourViews) {
		return false
	}
	if c.PairedProcessAck && !c.ProcessAck || c.ProcessAck && !c.DurableAck {
		return false
	}
	if c.DurableAck && (c.Synthetic || !c.FourViews || len(c.NativeRoutes) == 0) {
		return false
	}
	if len(c.NativeRoutes) > 64 {
		return false
	}
	for name, binding := range c.NativeRoutes {
		if len(name) == 0 || len(name) > 256 || !nativeRouteName(name) || !trialID(binding.Interface) || !trialID(binding.Capability) || !trialID(binding.Revision) || (binding.Protocol != "HTTP" && binding.Protocol != "MODEL" && binding.Protocol != "MCP_STREAMABLE_HTTP") {
			return false
		}
	}
	if len(c.NativeRoutes) > 0 && (len(c.Routes) > 0 || len(c.TrialContextKeys) > 0 || c.Synthetic || c.Interface != "" || (c.CaptureRole == "upstream" && (!c.FourViews || !c.AcceptSignedScope))) {
		return false
	}
	if len(c.LocalMcpReplyDetails) > 64 || len(c.LocalMcpReplyDetails) > 0 && !c.FourViews {
		return false
	}
	for id, details := range c.LocalMcpReplyDetails {
		known := false
		for path, iface := range c.Routes {
			if iface == id && c.MCPRoutes[path] {
				known = true
			}
		}
		if !known || len(details) == 0 || len(details) > 2 {
			return false
		}
		seen := map[string]bool{}
		for _, detail := range details {
			if len(detail) > 256 || !strings.HasPrefix(detail, "via_wasm::") || (!strings.HasSuffix(detail, ":initialize") && !strings.HasSuffix(detail, ":tools/list")) || seen[detail] {
				return false
			}
			for _, ch := range detail {
				if ch < 33 || ch > 126 {
					return false
				}
			}
			seen[detail] = true
		}
	}

	if len(c.NoUpstreamInterfaces) > 64 || len(c.NoUpstreamInterfaces) > 0 && !c.FourViews {
		return false
	}
	for id, enabled := range c.NoUpstreamInterfaces {
		if !c.hasInterface(id) || !enabled {
			return false
		}
	}
	for _, limits := range []map[string]int{c.RequestBodyLimits, c.ResponseBodyLimits} {
		if len(limits) > 64 || len(limits) > 0 && !c.FourViews {
			return false
		}
		for id, limit := range limits {
			if !c.hasInterface(id) || limit < 1024 || limit > 16777216 {
				return false
			}
		}
	}
	if c.AcceptSignedScope && c.CaptureRole != "upstream" {
		return false
	}
	if c.CaptureRole != "" && c.CaptureRole != "upstream" {
		return false
	}
	if c.CaptureRole == "upstream" && !c.FourViews {
		return false
	}
	if len(c.TrialContextKeys) > 64 {
		return false
	}
	for path, key := range c.TrialContextKeys {
		b, err := hex.DecodeString(key)
		if err != nil || len(b) != 32 || c.Routes[path] == "" || !strings.HasPrefix(path, "/_platform_trial/") || c.Capabilities[path] == "" || c.Revisions[path] == "" {
			return false
		}
	}
	if len(c.Routes) > 64 {
		return false
	}
	for path, id := range c.Routes {
		if !strings.HasPrefix(path, "/") || len(path) > 256 || strings.ContainsAny(path, "?*#%\\") || strings.Contains(path, "..") || id == "" || len(id) > 64 {
			return false
		}
	}
	for _, mapping := range []map[string]string{c.Capabilities, c.Revisions} {
		if len(mapping) > 64 {
			return false
		}
		for path, id := range mapping {
			if c.Routes[path] == "" || id == "" || len(id) > 64 {
				return false
			}
		}
	}
	if len(c.ResponseCacheDetails) > 64 || len(c.ResponseCacheInterfaceDetails) > 64 ||
		(len(c.ResponseCacheInterfaceDetails) > 0 && len(c.NativeRoutes) == 0) {
		return false
	}
	for path, detail := range c.ResponseCacheDetails {
		if c.Routes[path] == "" || !validCacheDetail(detail) {
			return false
		}
	}
	for id, detail := range c.ResponseCacheInterfaceDetails {
		if !c.hasInterface(id) || !validCacheDetail(detail) {
			return false
		}
	}
	for path, enabled := range c.MCPRoutes {
		if enabled && c.Routes[path] == "" {
			return false
		}
	}
	return true
}
func validCacheDetail(detail string) bool {
	return len(detail) <= 256 && strings.HasPrefix(detail, "via_wasm::") && strings.HasSuffix(detail, "::platform.response-cache.hit")
}

func (c configuration) cacheDetail(path, interfaceID string) string {
	if len(c.NativeRoutes) > 0 {
		return c.ResponseCacheInterfaceDetails[interfaceID]
	}
	path, _, _ = strings.Cut(path, "?")
	return c.ResponseCacheDetails[path]
}

func dnsName(value string) bool {
	if len(value) == 0 || len(value) > 253 {
		return false
	}
	for _, label := range strings.Split(value, ".") {
		if len(label) == 0 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return false
		}
		for _, b := range label {
			if !((b >= 'a' && b <= 'z') || (b >= '0' && b <= '9') || b == '-') {
				return false
			}
		}
	}
	return true
}
func (c configuration) transport() (string, string, bool) {
	cluster, authority := c.CollectorCluster, c.CollectorAuthority
	if c.Synthetic && cluster == "" && authority == "" {
		return "outbound|18872||platform-capture-agent.internal.dns", "host.docker.internal", true
	}
	parts := strings.Split(cluster, "|")
	if len(parts) != 4 || parts[0] != "outbound" || parts[2] != "" || !dnsName(parts[3]) {
		return "", "", false
	}
	port, err := strconv.Atoi(parts[1])
	if err != nil || port < 1 || port > 65535 || strconv.Itoa(port) != parts[1] {
		return "", "", false
	}
	host := authority
	if strings.Contains(host, ":") {
		fields := strings.Split(host, ":")
		if len(fields) != 2 {
			return "", "", false
		}
		host = fields[0]
		port, err = strconv.Atoi(fields[1])
		if err != nil || port < 1 || port > 65535 || strconv.Itoa(port) != fields[1] {
			return "", "", false
		}
	}
	if !dnsName(host) {
		return "", "", false
	}
	return cluster, authority, true
}
func (c configuration) skipCapture(value string) bool { return c.Synthetic && value == "off" }
func (c configuration) route(path string) (string, bool) {
	path, _, _ = strings.Cut(path, "?")
	if len(c.Routes) > 0 {
		id := c.Routes[path]
		return id, c.MCPRoutes[path]
	}
	if c.Synthetic && path == "/platform-capture-review" && c.Interface != "disabled" {
		return c.Interface, false
	}
	return "", false
}

func (c configuration) routeIdentity(path, routeName string) (string, bool, string, string) {
	if len(c.NativeRoutes) > 0 {
		if binding, ok := c.NativeRoutes[routeName]; ok {
			return binding.Interface, binding.Protocol == "MCP_STREAMABLE_HTTP", binding.Capability, binding.Revision
		}
		return "", false, "", ""
	}
	id, mcp := c.route(path)
	path, _, _ = strings.Cut(path, "?")
	return id, mcp, c.Capabilities[path], c.Revisions[path]
}

func nativeRouteName(name string) bool {
	for _, ch := range name {
		if !(ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9' || ch == '-' || ch == '_' || ch == '.') {
			return false
		}
	}
	return true
}

type envelope struct {
	DurableCapture          bool    `json:"durableCapture,omitempty"`
	LocalReplyNoUpstream    bool    `json:"localReplyNoUpstream,omitempty"`
	CaptureViews            string  `json:"captureViews,omitempty"`
	UpstreamCaptureExpected bool    `json:"upstreamCaptureExpected,omitempty"`
	RequestUpstreamChunks   int     `json:"requestUpstreamChunks"`
	ResponseUpstreamChunks  int     `json:"responseUpstreamChunks"`
	RequestUpstreamBytes    int     `json:"requestUpstreamBytes"`
	ResponseUpstreamBytes   int     `json:"responseUpstreamBytes"`
	McpResponseSession      string  `json:"mcpResponseSessionId,omitempty"`
	RequestContextExpected  bool    `json:"requestContextExpected,omitempty"`
	UpstreamCluster         string  `json:"upstreamCluster,omitempty"`
	ResponseCodeDetails     string  `json:"responseCodeDetails,omitempty"`
	UpstreamAttempts        *uint64 `json:"upstreamAttempts,omitempty"`
	DurationMs              *int64  `json:"durationMs,omitempty"`
	FirstBodyMs             *int64  `json:"firstBodyMs,omitempty"`
	ResponseChunkMs         *int64  `json:"responseChunkMs,omitempty"`
	Source                  string  `json:"source,omitempty"`
	User                    string  `json:"userId,omitempty"`
	Size                    int     `json:"size"`
	Call                    string  `json:"callId"`
	Type                    string  `json:"type"`
	App                     string  `json:"applicationId,omitempty"`
	Interface               string  `json:"interfaceId"`
	Capability              string  `json:"capabilityId,omitempty"`
	Revision                string  `json:"revisionId,omitempty"`
	RouteRevision           string  `json:"routeRevisionId,omitempty"`
	Started                 string  `json:"startedAt"`
	Session                 string  `json:"sessionId,omitempty"`
	Location                string  `json:"location,omitempty"`
	Media                   string  `json:"mediaType,omitempty"`
	Sequence                int     `json:"sequence"`
	Status                  string  `json:"status,omitempty"`
	HTTP                    int     `json:"httpStatus,omitempty"`
	RequestChunks           int     `json:"requestChunks"`
	ResponseChunks          int     `json:"responseChunks"`
	RequestBytes            int     `json:"requestBytes"`
	ResponseBytes           int     `json:"responseBytes"`
	Gap                     bool    `json:"gap"`
	ResponseCacheStatus     string  `json:"responseCacheStatus,omitempty"`
}
type packet struct {
	profile packetProfile
	meta    envelope
	encoded []byte // Trusted peer's original wire metadata, already checked for this call and direction.
	data    []byte
	ack     func(bool)
}

func (p packet) cost() int { return len(p.data) + len(p.encoded) + 512 }

type captureBatch struct {
	profile      batchProfile
	acks         []func(bool)
	wire         []byte
	cost         int
	packets      int
	attempts     int
	retryAt      time.Time
	firstAttempt time.Time
}
type vm struct{ types.DefaultVMContext }
type plugin struct {
	profile                  captureProfile
	rootID                   uint32
	prefixSSE                bool
	prefixBytes, prefixParts int
	blocked                  map[*stream]struct{}
	types.DefaultPluginContext
	cfg                                   configuration
	scopedRoutes                          []string
	queue                                 []packet
	control                               []packet
	retries                               []*captureBatch
	used, pending, flight, gaps           int
	token, benchStage                     string
	lastGap                               time.Time
	gapDetails                            captureGapDetails
	queueGaps, deliveryGaps, rejectedGaps int
}
type stream struct {
	peer                      *peerStage
	prefix                    responsePrefix
	contextID                 uint32
	requestGate, responseGate captureGate
	requestAttested           bool
	sending                   *captureGate
	aborted, done, terminal   bool
	types.DefaultHttpContext
	p                                                    *plugin
	meta                                                 envelope
	mcpResponseSession                                   string
	reqMedia, resMedia                                   string
	requestSeq, responseSeq, requestBytes, responseBytes int
	responseComplete                                     bool
	requestComplete                                      bool
	failed                                               bool
	requestDropped, responseDropped                      bool
	mcp                                                  bool
	cacheDetail                                          string
	cacheHit, cacheUnconfirmed                           bool
	wsRequest, wsResponse                                webSocketFrames
	webSocket                                            bool
	timedResponse                                        bool
	requestStart, responseBodyStart                      time.Time
}

func main()                                                {}
func init()                                                { proxywasm.SetVMContext(&vm{}) }
func (*vm) NewPluginContext(id uint32) types.PluginContext { return &plugin{rootID: id} }
func (p *plugin) OnPluginStart(int) types.OnPluginStartStatus {
	p.cfg = configuration{}
	raw, err := proxywasm.GetPluginConfiguration()
	if err == nil {
		p.cfg, p.scopedRoutes, err = parseNativeConfiguration(raw)
	}
	if err != nil || !p.cfg.valid() {
		return types.OnPluginStartStatusFailed
	}
	p.token = os.Getenv("PLATFORM_CAPTURE_KEY")
	p.benchStage = captureBenchStage()
	// Opt-in isolation flag; the existing live plugin configurations do not enable it.
	p.prefixSSE = p.cfg.PairedProcessAck && p.cfg.CaptureRole != "upstream" && os.Getenv("PLATFORM_CAPTURE_PREFIX_SSE") == "1"
	if p.benchStage != "" && (p.cfg.DurableAck || (p.benchStage != "callback" && p.benchStage != "read" && p.benchStage != "copy" && p.benchStage != "assemble")) {
		return types.OnPluginStartStatusFailed
	}
	if (p.cfg.Interface != "" || len(p.cfg.Routes) > 0 || len(p.cfg.NativeRoutes) > 0) && (len(p.token) != 64) {
		return types.OnPluginStartStatusFailed
	}
	if p.cfg.Interface != "" || len(p.cfg.Routes) > 0 || len(p.cfg.NativeRoutes) > 0 {
		if _, _, ok := p.cfg.transport(); !ok {
			return types.OnPluginStartStatusFailed
		}
	}
	tick := uint32(10)
	if p.cfg.ProcessAck {
		tick = 2
	}
	if proxywasm.SetTickPeriodMilliSeconds(profileTick(tick)) != nil {
		return types.OnPluginStartStatusFailed
	}
	return types.OnPluginStartStatusOK
}
func (p *plugin) NewHttpContext(id uint32) types.HttpContext { return &stream{p: p, contextID: id} }
func (p *plugin) offer(meta envelope, data []byte) bool {
	return p.enqueue(meta, data, nil, nil, nil)
}
func (p *plugin) enqueue(meta envelope, data, encoded []byte, ack func(bool), gate *captureGate) bool {
	part := packet{meta: meta, data: data, encoded: encoded, ack: ack}
	cost := part.cost()
	queue := &p.queue
	packetLimit, byteLimit := maxPackets-controlPackets, maxBytes-controlBytes
	if meta.Type == "START" || meta.Type == "FINAL" || meta.Type == "UPSTREAM_FINAL" || meta.Type == "IDENTITY" {
		queue = &p.control
		packetLimit, byteLimit = maxPackets, maxBytes
	}
	if cost+p.used > byteLimit || p.pending >= packetLimit {
		p.gaps++
		p.queueGaps++
		p.recordGap(meta, "queue_full", 0)
		return false
	}
	p.used += cost
	p.pending++
	// Both slices can originate in a hostcall buffer. Retain only our own
	// tightly sized copy across callbacks, not the entire peer stage.
	owned := make([]byte, len(encoded)+len(data))
	copy(owned, encoded)
	copy(owned[len(encoded):], data)
	part.encoded, part.data = owned[:len(encoded)], owned[len(encoded):]
	part.profile = profileEnqueue(gate)
	*queue = append(*queue, part)
	return true
}
func (p *plugin) OnTick() {
	p.profileOnTick()
	p.profileFlush()
	if p.benchStage == "copy" {
		clear(p.control)
		clear(p.queue)
		p.control, p.queue = p.control[:0], p.queue[:0]
		p.used, p.pending = 0, 0
		return
	}
	p.expireCaptureBarriers(time.Now())
	if p.gaps > 0 && time.Since(p.lastGap) > time.Second {
		p.flushCaptureGapLogs(proxywasm.LogWarn)
		p.lastGap = time.Now()
	}
	for dispatched := 0; dispatched < 4 && p.flight < maxFlight; dispatched++ {
		assembly := profileNow()
		batch := p.nextBatch(time.Now())
		if batch == nil {
			break
		}
		if p.benchStage == "assemble" {
			p.releaseBatch(batch, true)
			continue
		}
		if batch.attempts == 0 {
			batch.firstAttempt = time.Now()
		}
		batch.attempts++
		p.flight++
		// Dispatch from the root so a closing business stream cannot destroy the retry queue.
		cluster, authority, _ := p.cfg.transport()
		path, receipt, timeout := "/capture-batch", "", uint32(5000)
		if p.cfg.DurableAck {
			path, receipt, timeout = "/capture-batch/durable", "shared-fsync-v1", 1000
			if p.cfg.ProcessAck {
				path, receipt, timeout = "/capture-batch/process", "process-journal-v1", 250
			}
		}
		p.profileDispatch(batch, assembly)
		_, err := proxywasm.DispatchHttpCall(cluster, [][2]string{{":method", "POST"}, {":path", path}, {":authority", authority}, {"content-type", "application/octet-stream"}, {"x-capture-token", p.token}}, batch.wire, nil, timeout, func(int, int, int) {
			received := profileNow()
			headers, _ := proxywasm.GetHttpCallResponseHeaders()
			status := ""
			durable := false
			for _, h := range headers {
				if h[0] == ":status" {
					status = h[1]
				}
				if h[0] == "x-capture-durability" && h[1] == receipt {
					durable = true
				}
			}
			if p.cfg.DurableAck && status == "202" && !durable {
				status = "412"
			}
			if status == "202" {
				p.profileReceipt(batch, received)
			}
			p.finishBatch(batch, status, time.Now())
		})
		if err != nil {
			p.finishBatch(batch, "", time.Now())
		}
	}
}
func (p *plugin) nextBatch(now time.Time) *captureBatch {
	for i, batch := range p.retries {
		if !now.Before(batch.retryAt) {
			copy(p.retries[i:], p.retries[i+1:])
			p.retries[len(p.retries)-1] = nil
			p.retries = p.retries[:len(p.retries)-1]
			return batch
		}
	}
	queue := &p.queue
	if len(p.control) > 0 {
		queue = &p.control
	}
	if len(*queue) == 0 {
		return nil
	}
	batch := &captureBatch{}
	metadata := make([]byte, 1, 4096)
	metadata[0] = '['
	dataBytes := 0
	for _, part := range *queue {
		if batch.packets == 16 || dataBytes+len(part.data) > 128*1024 {
			break
		}
		part.meta.Size = len(part.data)
		start := len(metadata)
		if batch.packets > 0 {
			metadata = append(metadata, ',')
		}
		packetStart := len(metadata)
		encoded := metadata
		var err error
		if len(part.encoded) > 0 {
			encoded = append(encoded, part.encoded...)
		} else {
			encoded, err = appendPacketMetadata(encoded, part.meta)
		}
		if err != nil || len(encoded)-packetStart+2 > 16*1024 {
			metadata = metadata[:start]
			if batch.packets == 0 {
				p.releaseBatch(&captureBatch{cost: part.cost(), packets: 1, acks: []func(bool){part.ack}}, false)
				p.rejectedGaps++
				p.recordGap(part.meta, "local_metadata_rejected", 0)
				(*queue)[0] = packet{}
				*queue = (*queue)[1:]
				return nil
			}
			break
		}
		if len(encoded)+1 > 16*1024 {
			metadata = metadata[:start]
			break
		}
		metadata = encoded
		batch.packets++
		batch.profile.add(part.profile)
		if part.ack != nil {
			batch.acks = append(batch.acks, part.ack)
		}
		batch.cost += part.cost()
		dataBytes += len(part.data)
	}
	metadata = append(metadata, ']')
	batch.wire = make([]byte, 4, 4+len(metadata)+dataBytes)
	binary.BigEndian.PutUint32(batch.wire, uint32(len(metadata)))
	batch.wire = append(batch.wire, metadata...)
	for i := 0; i < batch.packets; i++ {
		batch.wire = append(batch.wire, (*queue)[i].data...)
		(*queue)[i] = packet{}
	}
	*queue = (*queue)[batch.packets:]
	return batch
}
func (p *plugin) finishBatch(batch *captureBatch, status string, now time.Time) {
	p.flight--
	code, _ := strconv.Atoi(status)
	transient := code == 0 || code == 408 || code == 429 || code >= 500 && code < 600
	window := batchRetryWindow
	if p.cfg.DurableAck {
		window = p.captureWait()
	}
	if transient && batch.attempts < maxBatchAttempts && (batch.firstAttempt.IsZero() || now.Sub(batch.firstAttempt) < window) {
		delay := time.Duration(1<<min(batch.attempts-1, 5)) * 100 * time.Millisecond
		if p.cfg.ProcessAck {
			delay = min(delay/10, 50*time.Millisecond)
		}
		batch.retryAt = now.Add(delay)
		p.retries = append(p.retries, batch)
		return
	}
	if transient {
		p.deliveryGaps += batch.packets
		p.recordBatchGap(batch, "retry_exhausted", code)
	} else if status != "202" {
		p.rejectedGaps += batch.packets
		p.recordBatchGap(batch, "intake_rejected", code)
	}
	p.releaseBatch(batch, status == "202")
}
func (p *plugin) releaseBatch(batch *captureBatch, delivered bool) {
	p.used -= batch.cost
	p.pending -= batch.packets
	if !delivered {
		p.gaps += batch.packets
	}
	for _, ack := range batch.acks {
		if ack != nil {
			ack(delivered)
		}
	}
}
func (s *stream) active() bool { return s.meta.Call != "" }
func (s *stream) send(kind string, data []byte, location, media string, seq int) bool {
	m := s.meta
	m.Type = kind
	m.Location = location
	m.Media = media
	m.Sequence = seq
	return s.accept(m, data)
}
func (s *stream) accept(m envelope, data []byte) bool {
	if s.p.benchStage == "callback" || s.p.benchStage == "read" {
		return true
	}
	if s.peer != nil {
		if !s.peer.add(m, data) {
			s.failed = true
			return false
		}
		return true
	}
	return s.queuePacket(m, data, nil)
}

func (s *stream) queuePacket(m envelope, data, encoded []byte) bool {
	var ack func(bool)
	if s.sending != nil {
		g := s.sending
		ack = func(ok bool) { s.committed(g, ok) }
	}
	if !s.p.enqueue(m, data, encoded, ack, s.sending) {
		s.failed = true
		return false
	}
	if s.sending != nil {
		s.sending.pending++
	}
	return true
}
func (s *stream) resolve() {
	if s.meta.App != "" || s.meta.Source == "TRIAL" {
		return
	}
	c, _ := proxywasm.GetHttpRequestHeader("x-mse-consumer")
	if app := s.p.cfg.Consumers[c]; app != "" {
		s.meta.App = app
		s.send("IDENTITY", nil, "", "", 0)
	}
}
func (s *stream) OnHttpRequestHeaders(_ int, end bool) types.Action {
	if s.p.cfg.CaptureRole == "upstream" && len(s.p.cfg.NativeRoutes) == 0 {
		return s.upstreamHeaders(end, "")
	}
	var routeName string
	if len(s.p.scopedRoutes) > 0 || len(s.p.cfg.NativeRoutes) > 0 {
		route, err := proxywasm.GetProperty([]string{"route_name"})
		if err == nil {
			routeName = string(route)
		}
	}
	if len(s.p.scopedRoutes) > 0 {
		matched := false
		for _, name := range s.p.scopedRoutes {
			if name == routeName {
				matched = true
				break
			}
		}
		if !matched {
			return types.ActionContinue
		}
	}
	if s.p.cfg.CaptureRole == "upstream" {
		return s.upstreamHeaders(end, routeName)
	}

	path, _ := proxywasm.GetHttpRequestHeader(":path")
	originalTarget := path
	disabled, _ := proxywasm.GetHttpRequestHeader("x-review-capture")
	trialPath, _, _ := strings.Cut(path, "?")
	if s.p.cfg.TrialContextKeys[trialPath] == "" && s.p.cfg.skipCapture(disabled) {
		return types.ActionContinue
	}
	id, mcp, capability, revision := s.p.cfg.routeIdentity(path, routeName)
	if id == "" {
		return types.ActionContinue
	}
	// An unrelated recorder must not erase another route observer's signed handoff.
	_ = proxywasm.RemoveHttpRequestHeader(captureLinkHeader)
	if limit := s.p.cfg.RequestBodyLimits[id]; limit > 0 {
		_ = proxywasm.SetProperty([]string{"set_decoder_buffer_limit"}, []byte(strconv.Itoa(limit)))
	}
	s.requestComplete = end
	s.mcp = mcp
	var trusted *trialContext
	raw, _ := proxywasm.GetHttpRequestHeader("x-platform-trial-context")
	sig, _ := proxywasm.GetHttpRequestHeader("x-platform-trial-signature")
	method, _ := proxywasm.GetHttpRequestHeader(":method")
	if key := s.p.cfg.TrialContextKeys[trialPath]; key != "" {
		var ok bool
		trusted, ok = verifyTrial(raw, sig, key, path, method, s.p.cfg, time.Now())
		if !ok {
			_ = proxywasm.SendHttpResponse(403, [][2]string{{"content-type", "application/json"}}, []byte(`{"code":"INVALID_TRIAL_CONTEXT"}`), -1)
			return types.ActionPause
		}
	} else if raw != "" && sig != "" {
		// The selected route, not the URL alone, owns attribution. In particular
		// two AI routes on /v1/chat/completions must not share a trial identity.
		// An untrusted header never changes ordinary gateway authorization.
		trusted, _ = verifyPublishedTrial(raw, sig, s.p.token, path, method, id, capability, revision, time.Now())
	}
	for _, h := range []string{"x-mse-consumer", "x-platform-app-id", "x-platform-user-id", "x-platform-consumer", "x-platform-trial-context", "x-platform-trial-signature"} {
		_ = proxywasm.RemoveHttpRequestHeader(h)
	}
	random := make([]byte, 16)
	if _, err := rand.Read(random); trusted == nil && err != nil {
		if s.p.cfg.DurableAck {
			s.captureAbort()
			return types.ActionPause
		}
		return types.ActionContinue
	}
	path, _, _ = strings.Cut(path, "?")
	s.cacheDetail = s.p.cfg.cacheDetail(path, id)
	s.requestStart = time.Now()
	s.meta = envelope{DurableCapture: s.p.cfg.DurableAck, Capability: capability, Revision: revision, Call: "call_" + hex.EncodeToString(random), Interface: id, Started: s.requestStart.UTC().Truncate(time.Microsecond).Format(time.RFC3339Nano)}
	if trusted != nil {
		s.meta.Call = trusted.Call
		s.meta.Source = "TRIAL"
		s.meta.User = trusted.User
		s.meta.Started = trusted.Started
		s.meta.Session = trusted.Session
	}
	session, _ := proxywasm.GetHttpRequestHeader("x-platform-session-id")
	if s.mcp && session == "" {
		session, _ = proxywasm.GetHttpRequestHeader("mcp-session-id")
	}
	if trusted == nil && len(session) <= 128 {
		s.meta.Session = session
	}
	s.reqMedia, _ = proxywasm.GetHttpRequestHeader("content-type")
	s.meta.RequestContextExpected = s.p.cfg.RequestContext && method == "GET"
	if s.p.cfg.FourViews {
		s.meta.CaptureViews = fourViewsVersion
		s.meta.UpstreamCaptureExpected = !s.p.cfg.NoUpstreamInterfaces[id]
		link, err := signCaptureLink(s.meta, s.p.token)
		if s.meta.UpstreamCaptureExpected && (err != nil || proxywasm.ReplaceHttpRequestHeader(captureLinkHeader, link) != nil) {
			s.failed = true
		}
	}
	return s.gated(true, func() {
		if s.p.cfg.DurableAck {
			upgrade, _ := proxywasm.GetHttpRequestHeader("upgrade")
			if method == "CONNECT" || upgrade != "" {
				s.failed = true
				return
			}
		}
		s.send("START", nil, "", "", 0)
		if s.meta.RequestContextExpected {
			scheme, _ := proxywasm.GetHttpRequestHeader(":scheme")
			authority, _ := proxywasm.GetHttpRequestHeader(":authority")
			raw, ok := requestContext(method, scheme, authority, originalTarget)
			if ok {
				s.send("REQUEST_CONTEXT", raw, "REQUEST_CLIENT", "application/json", 0)
			} else {
				s.failed = true
			}
		}
	})
}
func (s *stream) body(data []byte, request bool) {
	seq, size, dropped := &s.responseSeq, &s.responseBytes, &s.responseDropped
	location, media := "RESPONSE_CLIENT", s.resMedia
	if request {
		seq, size, dropped = &s.requestSeq, &s.requestBytes, &s.requestDropped
		location, media = "REQUEST_CLIENT", s.reqMedia
	}
	if s.p.cfg.CaptureRole == "upstream" {
		location = strings.TrimSuffix(location, "_CLIENT") + "_UPSTREAM"
	}
	if *dropped {
		return
	}
	if s.webSocket {
		if request {
			s.wsRequest.observe(data, true)
		} else {
			s.wsResponse.observe(data, false)
		}
	}
	limit := 64 * 1024 * 1024
	if s.p.cfg.DurableAck {
		limit = durableObserverBodyLimit
	}
	for len(data) > 0 {
		n := min(len(data), 65536)
		if *seq >= maxContentChunks || s.requestBytes+s.responseBytes+n > limit || !s.send("RAW_PART", data[:n], location, media, *seq) {
			// Keep a genuine contiguous prefix, never count a dropped chunk in the manifest.
			*dropped, s.failed = true, true
			return
		}
		*seq++
		*size += n
		data = data[n:]
	}
}
func (s *stream) OnHttpRequestBody(size int, end bool) types.Action {
	if end {
		s.requestComplete = true
	}
	if !s.active() {
		return types.ActionContinue
	}
	return s.bodyAction(s.gated(true, func() {
		if size > 0 {
			s.resolve()
		}
		if size > 0 || s.requestGate.held > 0 {
			if s.p.benchStage != "callback" {
				data := s.capturedBody(size, true)
				if s.p.benchStage != "read" {
					s.body(data, true)
				}
			}
		}
	}))
}
func (s *stream) resolveCache() {
	if s.meta.HTTP != 200 {
		return
	}
	detail, _ := proxywasm.GetProperty([]string{"response", "code_details"})
	if s.cacheDetail != "" && string(detail) == s.cacheDetail {
		s.cacheHit = true
	} else if strings.HasPrefix(string(detail), "via_wasm::") && (strings.HasSuffix(string(detail), "::platform.response-cache.hit") || strings.HasSuffix(string(detail), "::ai-cache.hit")) {
		s.cacheUnconfirmed = true
	}
}
func (s *stream) OnHttpResponseHeaders(_ int, end bool) types.Action {
	if !s.active() {
		return types.ActionContinue
	}
	action := s.gated(false, func() {
		if s.p.cfg.CaptureRole != "upstream" {
			_ = proxywasm.ReplaceHttpResponseHeader("x-platform-call-id", s.meta.Call)
		}
		s.resolve()
		revision, _ := proxywasm.GetHttpResponseHeader("x-platform-revision")
		if len(revision) <= 64 {
			s.meta.RouteRevision = revision
		}
		code, _ := proxywasm.GetHttpResponseHeader(":status")
		s.meta.HTTP, _ = strconv.Atoi(code)
		if s.meta.HTTP == 101 {
			upgrade, _ := proxywasm.GetHttpResponseHeader("upgrade")
			s.webSocket = strings.EqualFold(upgrade, "websocket")
		}
		if s.mcp && s.p.cfg.McpSessionLink && s.meta.Session == "" && s.meta.HTTP >= 200 && s.meta.HTTP < 300 {
			sid, _ := proxywasm.GetHttpResponseHeader("mcp-session-id")
			if validMcpSession(sid) {
				s.mcpResponseSession = sid
			}
		}
		s.resolveCache()
		s.resMedia, _ = proxywasm.GetHttpResponseHeader("content-type")
		media, _, _ := strings.Cut(s.resMedia, ";")
		media = strings.TrimSpace(media)
		s.timedResponse = s.p.cfg.CaptureRole != "upstream" && !s.mcp && !s.cacheHit && !s.cacheUnconfirmed && strings.EqualFold(media, "text/event-stream")
		if s.p.cfg.CaptureRole == "upstream" && strings.EqualFold(media, "application/json") {
			if limit := s.p.cfg.ResponseBodyLimits[s.meta.Interface]; limit > 0 {
				_ = proxywasm.SetProperty([]string{"set_encoder_buffer_limit"}, []byte(strconv.Itoa(limit)))
			}
		}
		s.responseComplete = end
		if end {
			s.captureTerminal()
		}
	})
	if action == types.ActionContinue && !end && s.p.prefixSSE && s.timedResponse && s.meta.HTTP == 200 {
		// Trailer-bearing responses stay on the previous strict path. An
		// unexpected trailer in prefix mode must never bypass the gate.
		trailer, _ := proxywasm.GetHttpResponseHeader("trailer")
		if trailer == "" {
			// A fixed-length HTTP/1 reader can consume every byte and close
			// the connection without waiting for the gated end-of-stream.
			// Keep stream completion explicit, even if the upstream provided
			// a length. This does not change the archived or forwarded bytes.
			length, _ := proxywasm.GetHttpResponseHeader("content-length")
			s.prefix.enabled = length == "" || proxywasm.RemoveHttpResponseHeader("content-length") == nil
		}
	}
	return action
}
func (s *stream) OnHttpResponseBody(size int, end bool) types.Action {
	if !s.active() {
		return types.ActionContinue
	}
	if s.prefix.enabled {
		if s.aborted {
			return types.DataStopIterationNoBuffer
		}
		return s.captureResponsePrefix(size, end)
	}
	return s.bodyAction(s.gated(false, func() {
		if size > 0 {
			if !s.requestStart.IsZero() && (s.responseBodyStart.IsZero() || s.timedResponse) {
				now := time.Now()
				if s.responseBodyStart.IsZero() {
					s.responseBodyStart = now
				}
				if s.timedResponse {
					ms := now.Sub(s.requestStart).Milliseconds()
					if ms >= 0 && ms <= int64((24*time.Hour)/time.Millisecond) {
						s.meta.ResponseChunkMs = &ms
					}
				}
			}
			if s.p.benchStage != "callback" {
				data := s.capturedBody(size, false)
				if s.p.benchStage != "read" {
					s.body(data, false)
				}
			}
			s.meta.ResponseChunkMs = nil
		}
		if end {
			s.responseComplete = true
			s.captureTerminal()
		}
	}))
}
func (s *stream) recordTimings(end time.Time) {
	if s.requestStart.IsZero() || s.webSocket {
		return
	}
	duration := end.Sub(s.requestStart).Milliseconds()
	if duration < 0 || duration > int64((24*time.Hour)/time.Millisecond) {
		return
	}
	s.meta.DurationMs = &duration
	if !s.responseBodyStart.IsZero() {
		firstBody := s.responseBodyStart.Sub(s.requestStart).Milliseconds()
		if firstBody >= 0 && firstBody <= duration {
			s.meta.FirstBodyMs = &firstBody
		}
	}
}
func (s *stream) OnHttpStreamDone() {
	s.done = true
	s.discardResponsePrefix()
	delete(s.p.blocked, s)
	if !s.active() {
		return
	}
	if s.prefix.enabled && !s.prefix.eos || s.p.cfg.DurableAck && (s.p.cfg.CaptureRole == "upstream" || s.aborted || !s.responseComplete || !s.responseGate.until.IsZero() || !s.requestGate.until.IsZero()) {
		return
	}
	s.publishFinal()
}
func (s *stream) publishFinal() {
	s.resolve()
	gracefulWebSocket := s.webSocket && s.wsRequest.complete() && s.wsResponse.complete() && !s.failed
	if s.webSocket {
		// HTTP end-of-body is not a WebSocket closing handshake.
		s.requestComplete = gracefulWebSocket
		s.responseComplete = gracefulWebSocket
	}
	if s.p.cfg.CaptureRole == "upstream" {
		s.meta.RequestUpstreamChunks = s.requestSeq
		s.meta.ResponseUpstreamChunks = s.responseSeq
		s.meta.RequestUpstreamBytes = s.requestBytes
		s.meta.ResponseUpstreamBytes = s.responseBytes
	} else {
		s.meta.RequestChunks = s.requestSeq
		s.meta.ResponseChunks = s.responseSeq
		s.meta.RequestBytes = s.requestBytes
		s.meta.ResponseBytes = s.responseBytes
	}
	s.meta.Gap = s.failed || !s.requestComplete
	s.meta.Status = "SUCCEEDED"
	if !s.responseComplete {
		s.meta.Status = "INCOMPLETE"
	}
	if s.meta.HTTP >= 400 {
		s.meta.Status = "UPSTREAM_ERROR"
	}
	if s.meta.HTTP == 401 || s.meta.HTTP == 403 {
		s.meta.Status = "DENIED"
	}
	if s.p.cfg.DurableAck && !s.requestComplete {
		s.meta.Status = "INCOMPLETE"
	}
	if s.p.cfg.CaptureRole == "upstream" {
		s.meta.Gap = s.meta.Gap || !s.responseComplete
		s.send("UPSTREAM_FINAL", nil, "", "", 0)
		return
	}
	details, _ := proxywasm.GetProperty([]string{"response", "code_details"})
	s.meta.LocalReplyNoUpstream = s.mcp && s.p.cfg.localMcpReplyConfirmed(s.meta.Interface, string(details))
	if s.p.cfg.NoUpstreamInterfaces[s.meta.Interface] && !staticReplyConfirmed(string(details)) {
		s.meta.Gap = true
	}
	if !gracefulWebSocket && strings.Contains(string(details), "downstream_remote_disconnect") {
		s.meta.Status = "CANCELLED"
		if s.mcp {
			s.meta.Status = "INCOMPLETE"
		}
	}

	cluster, err := proxywasm.GetProperty([]string{"xds", "cluster_name"})
	if err != nil {
		cluster, err = proxywasm.GetProperty([]string{"cluster_name"})
	}
	if err == nil && len(cluster) <= 256 {
		s.meta.UpstreamCluster = string(cluster)
	}
	if len(details) <= 256 {
		s.meta.ResponseCodeDetails = string(details)
	}
	attempts, err := proxywasm.GetProperty([]string{"upstream", "request_attempt_count"})
	if err == nil && len(attempts) == 8 {
		n := binary.LittleEndian.Uint64(attempts)
		if n <= 16 {
			s.meta.UpstreamAttempts = &n
		}
	}
	s.resolveCache()
	if s.cacheHit && s.meta.App != "" && s.meta.HTTP == 200 {
		s.meta.ResponseCacheStatus = "HIT"
	} else if s.cacheUnconfirmed && s.meta.App != "" && s.meta.HTTP == 200 {
		s.meta.ResponseCacheStatus = "UNCONFIRMED"
	}
	if s.meta.Status == "SUCCEEDED" && s.meta.App != "" {
		s.meta.McpResponseSession = s.mcpResponseSession
	}
	s.recordTimings(time.Now())
	if s.p.cfg.CaptureRole == "upstream" {
		s.send("UPSTREAM_FINAL", nil, "", "", 0)
	} else {
		if s.p.cfg.FourViews {
			link, _ := proxywasm.GetHttpRequestHeader(captureLinkHeader)
			if link != "" {
				// A confirmed local cache reply intentionally skips the upstream observer.
				if !s.cacheHit && !s.meta.LocalReplyNoUpstream {
					s.meta.Gap = true
				}
				_ = proxywasm.RemoveHttpRequestHeader(captureLinkHeader)
			}
		}
		s.send("FINAL", nil, "", "", 0)
	}
}

func staticReplyConfirmed(details string) bool {
	return details == "platform.static-response" || strings.HasSuffix(details, "::platform.static-response")
}

func (c configuration) localMcpReplyConfirmed(iface, actual string) bool {
	for _, expected := range c.LocalMcpReplyDetails[iface] {
		if expected == actual {
			return true
		}
	}
	return false
}
