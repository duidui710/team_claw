// Opt-in exact response cache after native Key authorization. No platform/database calls.
package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/tidwall/resp"
	"sort"
	"strconv"
	"strings"
)

const requestLimit = 32768
const responseLimit = 262144
const writeLimit = 4 * 1024 * 1024
const hitDetail = "platform.response-cache.hit"

type route struct {
	Revision string `json:"revision"`
	TTL      int    `json:"ttl"`
	Protocol string `json:"protocol,omitempty"`
}
type config struct {
	Routes        map[string]route  `json:"routes"`
	Consumers     map[string]string `json:"consumers"`
	RedisService  string            `json:"redis_service"`
	RedisPort     int64             `json:"redis_port"`
	RedisPassword string            `json:"redis_password"`
	Timeout       int64             `json:"timeout_ms"`
}

func (c config) valid() bool {
	if len(c.Routes) > 64 || len(c.Consumers) > 1000 || c.Timeout < 1 || c.Timeout > 100 || !dnsName(c.RedisService) || c.RedisPort < 1 || c.RedisPort > 65535 {
		return false
	}
	for p, r := range c.Routes {
		if !strings.HasPrefix(p, "/") || len(p) > 256 || strings.ContainsAny(p, "?*#%\\") || strings.Contains(p, "..") || r.Revision == "" || len(r.Revision) > 64 || r.TTL < 1 || r.TTL > 86400 || (r.Protocol != "" && r.Protocol != "MODEL" && r.Protocol != "HTTP") {
			return false
		}
	}
	for consumer, app := range c.Consumers {
		if consumer == "" || len(consumer) > 128 || app == "" || len(app) > 64 {
			return false
		}
	}
	return true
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
func jsonMedia(value string) bool {
	media, _, _ := strings.Cut(value, ";")
	return strings.TrimSpace(strings.ToLower(media)) == "application/json"
}
func cacheKey(app, revision string, headers [][2]string, body []byte) string {
	selected := make([][2]string, 0, len(headers))
	for _, h := range headers {
		k := strings.ToLower(h[0])
		if k == "x-platform-internal-capture-link" || k == "authorization" || k == "x-request-id" || k == "req-start-time" || k == "traceparent" || k == "tracestate" || k == "x-b3-traceid" || k == "x-b3-spanid" || k == "x-b3-parentspanid" || k == "x-b3-sampled" || k == "x-b3-flags" || k == "x-envoy-attempt-count" || k == "x-mse-consumer" || k == "content-length" || k == "transfer-encoding" || k == "connection" || k == "x-higress-skip-ai-cache" || k == "x-higress-skip-response-cache" {
			continue
		}
		selected = append(selected, [2]string{k, h[1]})
	}
	sort.SliceStable(selected, func(i, j int) bool { return selected[i][0] < selected[j][0] })
	prefix, _ := json.Marshal([]interface{}{1, app, revision, selected})
	sum := sha256.New()
	sum.Write(prefix)
	sum.Write([]byte{0})
	sum.Write(body)
	return "platform-response-cache:v1:" + hex.EncodeToString(sum.Sum(nil))
}
func eligibleRequestLength(value string) bool {
	// Higress may remove Content-Length while inspecting a model request.
	// OnHttpRequestBody still bounds how much of the body we buffer and read.
	if value == "" {
		return true
	}
	n, err := strconv.Atoi(value)
	return err == nil && n > 0 && n <= requestLimit
}
func eligible(body []byte) bool {
	var v map[string]interface{}
	if len(body) > requestLimit || json.Unmarshal(body, &v) != nil || v == nil {
		return false
	}
	stream, exists := v["stream"]
	return !exists || stream == false
}
func cacheable(body []byte) bool {
	var v map[string]interface{}
	if len(body) == 0 || len(body) > responseLimit || json.Unmarshal(body, &v) != nil || v == nil || v["error"] != nil {
		return false
	}
	choices, ok := v["choices"].([]interface{})
	return ok && len(choices) > 0
}

// Direct host calls avoid the wrapper debug logger that includes Redis payloads.
type redisClient struct {
	cluster, password string
	timeout           uint32
	ready             bool
}

func (r *redisClient) init() error {
	err := proxywasm.RedisInit(r.cluster+"?buffer_flush_timeout=0&max_buffer_size_before_flush=0", "", r.password, r.timeout)
	r.ready = err == nil
	return err
}
func (r *redisClient) Ready() bool {
	if !r.ready {
		_ = r.init()
	}
	return r.ready
}
func (r *redisClient) call(args []string, callback func(resp.Value)) error {
	if !r.Ready() {
		return errors.New("cache unavailable")
	}
	var buf bytes.Buffer
	values := make([]resp.Value, len(args))
	for i, arg := range args {
		values[i] = resp.StringValue(arg)
	}
	if resp.NewWriter(&buf).WriteArray(values) != nil {
		return errors.New("cache command rejected")
	}
	_, err := proxywasm.DispatchRedisCall(r.cluster, buf.Bytes(), func(status, size int) {
		if status != 0 || size > 2*responseLimit {
			callback(resp.ErrorValue(errors.New("cache unavailable")))
			return
		}
		raw, err := proxywasm.GetRedisCallResponse(0, size)
		if err != nil {
			callback(resp.ErrorValue(errors.New("cache unavailable")))
			return
		}
		value, _, err := resp.NewReader(bytes.NewReader(raw)).ReadValue()
		if err != nil {
			callback(resp.ErrorValue(errors.New("cache invalid")))
			return
		}
		if value.Error() != nil && strings.Contains(value.Error().Error(), "NOAUTH") {
			r.ready = false
		}
		callback(value)
	})
	return err
}
func (r *redisClient) Get(key string, callback func(resp.Value)) error {
	return r.call([]string{"GET", key}, callback)
}
func (r *redisClient) SetEx(key, value string, ttl int, callback func(resp.Value)) error {
	return r.call([]string{"SETEX", key, strconv.Itoa(ttl), value}, callback)
}

type entry struct {
	Version int         `json:"version"`
	Body    []byte      `json:"body"`
	Media   string      `json:"media"`
	Headers [][2]string `json:"headers,omitempty"`
}
type write struct {
	key, value string
	ttl        int
}
type vm struct{ types.DefaultVMContext }
type plugin struct {
	types.DefaultPluginContext
	cfg          config
	redis        *redisClient
	queue        []write
	used, flight int
}
type stream struct {
	types.DefaultHttpContext
	p                         *plugin
	r                         route
	app, key, media           string
	ready, hit, skipped, held bool
	response                  []byte
	responseHeaders           [][2]string
}

func main()                                             {}
func init()                                             { proxywasm.SetVMContext(&vm{}) }
func (*vm) NewPluginContext(uint32) types.PluginContext { return &plugin{} }
func (p *plugin) OnPluginStart(int) types.OnPluginStartStatus {
	raw, err := proxywasm.GetPluginConfiguration()
	if err != nil {
		return types.OnPluginStartStatusFailed
	}
	p.cfg, err = parseConfiguration(raw)
	if err != nil {
		return types.OnPluginStartStatusFailed
	}
	// Higress creates an empty disabled base context before route-specific contexts.
	if len(p.cfg.Routes) == 0 && len(p.cfg.Consumers) == 0 && p.cfg.RedisService == "" && p.cfg.RedisPort == 0 && p.cfg.Timeout == 0 && p.cfg.RedisPassword == "" {
		return types.OnPluginStartStatusOK
	}
	if !p.cfg.valid() {
		return types.OnPluginStartStatusFailed
	}
	p.redis = &redisClient{cluster: "outbound|" + strconv.FormatInt(p.cfg.RedisPort, 10) + "||" + p.cfg.RedisService + ".dns", password: p.cfg.RedisPassword, timeout: uint32(p.cfg.Timeout)}
	_ = p.redis.init()
	if proxywasm.SetTickPeriodMilliSeconds(10) != nil {
		return types.OnPluginStartStatusFailed
	}
	return types.OnPluginStartStatusOK
}
func (p *plugin) NewHttpContext(uint32) types.HttpContext { return &stream{p: p} }
func (p *plugin) offer(w write) bool {
	n := len(w.key) + len(w.value)
	if len(p.queue) >= 64 || p.used+n > writeLimit {
		return false
	}
	p.queue = append(p.queue, w)
	p.used += n
	return true
}
func (p *plugin) OnTick() {
	for n := 0; n < 4 && len(p.queue) > 0 && p.flight < 8; n++ {
		w := p.queue[0]
		p.queue[0] = write{}
		p.queue = p.queue[1:]
		p.flight++
		size := len(w.key) + len(w.value)
		err := p.redis.SetEx(w.key, w.value, w.ttl, func(resp.Value) { p.flight--; p.used -= size })
		if err != nil {
			p.flight--
			p.used -= size
		}
	}
}
func (s *stream) OnHttpRequestHeaders(_ int, end bool) types.Action {
	path, _ := proxywasm.GetHttpRequestHeader(":path")
	path, _, _ = strings.Cut(path, "?")
	r, ok := s.p.cfg.Routes[path]
	if !ok {
		return types.ActionContinue
	}
	method, _ := proxywasm.GetHttpRequestHeader(":method")
	media, _ := proxywasm.GetHttpRequestHeader("content-type")
	consumer, _ := proxywasm.GetHttpRequestHeader("x-mse-consumer")
	skip, _ := proxywasm.GetHttpRequestHeader("x-higress-skip-ai-cache")
	s.app = s.p.cfg.Consumers[consumer]
	s.r = r
	if r.Protocol == "HTTP" {
		headers, err := proxywasm.GetHttpRequestHeaders()
		genericSkip, _ := proxywasm.GetHttpRequestHeader("x-higress-skip-response-cache")
		if err != nil || s.app == "" || skip == "on" || genericSkip == "on" || !safeRead(method, end, headers) {
			return types.ActionContinue
		}
		s.ready = true
		s.held = true
		return s.lookup(nil, headers, true)
	}
	length, _ := proxywasm.GetHttpRequestHeader("content-length")
	s.ready = !end && eligibleRequestLength(length) && method == "POST" && jsonMedia(media) && s.app != "" && skip != "on"
	if s.ready {
		s.held = true
		return types.ActionPause
	}
	return types.ActionContinue
}
func (s *stream) bypass() types.Action {
	s.skipped = true
	if s.held {
		s.held = false
		_ = proxywasm.ResumeHttpRequest()
	}
	return types.ActionContinue
}
func (s *stream) OnHttpRequestBody(size int, end bool) types.Action {
	if !s.ready || s.skipped {
		return types.ActionContinue
	}
	if size > requestLimit {
		return s.bypass()
	}
	if !end {
		return types.ActionPause
	}
	body, err := proxywasm.GetHttpRequestBody(0, size)
	if err != nil || !eligible(body) || !s.p.redis.Ready() {
		return s.bypass()
	}
	headers, err := proxywasm.GetHttpRequestHeaders()
	if err != nil {
		return s.bypass()
	}
	return s.lookup(body, headers, false)
}
func (s *stream) OnHttpResponseHeaders(int, bool) types.Action {
	_ = proxywasm.RemoveHttpResponseHeader("x-platform-response-cache")
	if s.hit {
		_ = proxywasm.ReplaceHttpResponseHeader("x-platform-response-cache", "HIT")
		return types.ActionContinue
	}
	status, _ := proxywasm.GetHttpResponseHeader(":status")
	s.media, _ = proxywasm.GetHttpResponseHeader("content-type")
	control, _ := proxywasm.GetHttpResponseHeader("cache-control")
	cookie, _ := proxywasm.GetHttpResponseHeader("set-cookie")
	if status != "200" || !jsonMedia(s.media) || strings.Contains(strings.ToLower(control), "no-store") || cookie != "" {
		s.skipped = true
	}
	if s.r.Protocol == "HTTP" && !s.skipped {
		headers, err := proxywasm.GetHttpResponseHeaders()
		var ok bool
		if err != nil {
			s.skipped = true
		} else {
			s.responseHeaders, s.r.TTL, ok = storedHeaders(headers, s.r.TTL)
			s.skipped = !ok
		}
	}
	return types.ActionContinue
}
func (s *stream) OnHttpResponseBody(size int, end bool) types.Action {
	if s.hit || s.skipped || s.key == "" {
		return types.ActionContinue
	}
	if len(s.response)+size > responseLimit {
		s.response = nil
		return s.bypass()
	}
	if size > 0 {
		data, err := proxywasm.GetHttpResponseBody(0, size)
		if err != nil {
			s.response = nil
			s.skipped = true
			return types.ActionContinue
		}
		s.response = append(s.response, data...)
	}
	if end && s.cacheable(s.response) {
		raw, _ := json.Marshal(entry{Version: 1, Body: s.response, Media: s.media})
		if s.r.Protocol == "HTTP" {
			raw, _ = json.Marshal(entry{Version: 2, Body: s.response, Media: s.media, Headers: s.responseHeaders})
		}
		s.p.offer(write{s.key, string(raw), s.r.TTL})
		s.response = nil
	}
	return types.ActionContinue
}
