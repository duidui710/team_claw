// Policies for newly authored ranges. The same gateway attributes select all three conditions.
package main

import (
	"encoding/json"
	"fmt"
	"net"
	"net/netip"
	"sort"
	"strconv"
	"strings"

	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/higress-group/wasm-go/pkg/wrapper"
	"github.com/tidwall/match"
)

type config struct {
	Kind  string `json:"kind"`
	Rules []rule `json:"rules"`
}
type rule struct {
	Targets  scope    `json:"conditions"`
	Enabled  bool     `json:"enabled"`
	Settings settings `json:"settings"`
	allowIP  []netip.Prefix
	denyIP   []netip.Prefix
}
type scope struct {
	Domains  []string `json:"domain"`
	Routes   []string `json:"ingress"`
	Services []string `json:"service"`
}
type settings struct {
	URLs           []string `json:"block_urls"`
	Headers        []string `json:"block_headers"`
	Bodies         []string `json:"block_bodies"`
	CaseSensitive  *bool    `json:"case_sensitive"`
	BlockedCode    int      `json:"blocked_code"`
	IPSource       string   `json:"ip_source_type"`
	IPHeader       string   `json:"ip_header_name"`
	Allow          []string `json:"allow"`
	Deny           []string `json:"deny"`
	Status         int      `json:"status"`
	Message        string   `json:"message"`
	Origins        []string `json:"allow_origins"`
	OriginPatterns []string `json:"allow_origin_patterns"`
	Methods        []string `json:"allow_methods"`
	AllowedHeaders []string `json:"allow_headers"`
	ExposedHeaders []string `json:"expose_headers"`
	Credentials    bool     `json:"allow_credentials"`
	MaxAge         *int     `json:"max_age"`
}

const bodyLimit = 1 << 20

var corsHeaders = []string{"access-control-allow-origin", "access-control-allow-credentials",
	"access-control-allow-methods", "access-control-allow-headers", "access-control-expose-headers", "access-control-max-age"}

func main() {}
func init() {
	wrapper.SetCtx("platform-scoped-governance", wrapper.ParseRawConfig(parse), wrapper.ProcessRequestHeaders(onHeaders),
		wrapper.ProcessRequestBody(onBody), wrapper.ProcessResponseHeaders(onResponse))
}

func parse(raw []byte, out *config) error {
	if len(raw) > 262144 || json.Unmarshal(raw, out) != nil || len(out.Rules) > 64 {
		return fmt.Errorf("invalid policy document")
	}
	if out.Kind != "request-block" && out.Kind != "ip-restriction" && out.Kind != "cors" {
		return fmt.Errorf("invalid policy kind")
	}
	for i := range out.Rules {
		r := &out.Rules[i]
		if len(r.Targets.Domains)+len(r.Targets.Routes)+len(r.Targets.Services) == 0 {
			return fmt.Errorf("missing rule scope")
		}
		if r.Settings.BlockedCode == 0 {
			r.Settings.BlockedCode = 403
		}
		if r.Settings.Status == 0 {
			r.Settings.Status = 403
		}
		if r.Settings.BlockedCode < 100 || r.Settings.BlockedCode > 599 || r.Settings.Status < 100 || r.Settings.Status > 599 {
			return fmt.Errorf("status out of range")
		}
		var err error
		if r.allowIP, err = networks(r.Settings.Allow); err != nil {
			return err
		}
		if r.denyIP, err = networks(r.Settings.Deny); err != nil {
			return err
		}
		if out.Kind == "ip-restriction" && r.Enabled && ((len(r.allowIP) == 0) == (len(r.denyIP) == 0)) {
			return fmt.Errorf("choose exactly one IP list")
		}
	}
	sort.SliceStable(out.Rules, func(i, j int) bool {
		return out.Rules[i].Targets.dimensions() > out.Rules[j].Targets.dimensions()
	})
	return nil
}

func networks(values []string) ([]netip.Prefix, error) {
	ranges := make([]netip.Prefix, 0, len(values))
	for _, item := range values {
		if address, err := netip.ParseAddr(item); err == nil {
			ranges = append(ranges, netip.PrefixFrom(address, address.BitLen()))
			continue
		}
		prefix, err := netip.ParsePrefix(item)
		if err != nil {
			return nil, fmt.Errorf("invalid IP range")
		}
		ranges = append(ranges, prefix)
	}
	return ranges, nil
}

func header(name string) string {
	v, _ := proxywasm.GetHttpRequestHeader(name)
	return v
}
func property(parts ...string) string {
	v, _ := proxywasm.GetProperty(parts)
	return string(v)
}
func hostPart(authority string) string {
	if host, _, err := net.SplitHostPort(authority); err == nil {
		authority = host
	}
	return strings.ToLower(strings.TrimSuffix(authority, "."))
}
func clusterHost(cluster string) string {
	if parts := strings.Split(cluster, "|"); len(parts) == 4 {
		return parts[3]
	}
	return cluster
}
func matches(values []string, actual string) bool {
	return len(values) == 0 || contains(values, actual)
}
func contains(values []string, actual string) bool {
	for _, v := range values {
		if v == actual {
			return true
		}
	}
	return false
}
func (s scope) matches(host, route, service string) bool {
	return matches(s.Domains, host) && matches(s.Routes, route) && matches(s.Services, service)
}
func (s scope) dimensions() int {
	count := 0
	for _, values := range [][]string{s.Domains, s.Routes, s.Services} {
		if len(values) != 0 {
			count++
		}
	}
	return count
}
func (c config) match(host, route, service string) *rule {
	for i := range c.Rules {
		if row := &c.Rules[i]; row.Enabled && row.Targets.matches(host, route, service) {
			return row
		}
	}
	return nil
}

func onHeaders(ctx wrapper.HttpContext, c config) types.Action {
	if len(c.Rules) == 0 {
		ctx.DontReadRequestBody()
		return types.ActionContinue
	}
	r := c.match(hostPart(header(":authority")), property("route_name"), clusterHost(property("cluster_name")))
	if r == nil {
		ctx.DontReadRequestBody()
		return types.ActionContinue
	}
	s := r.Settings
	switch c.Kind {
	case "request-block":
		sensitive := s.CaseSensitive == nil || *s.CaseSensitive
		if containsText(s.URLs, header(":path"), sensitive) {
			return reject(s.BlockedCode, "")
		}
		if len(s.Headers) != 0 {
			requestHeaders, _ := proxywasm.GetHttpRequestHeaders()
			for _, pair := range requestHeaders {
				if containsText(s.Headers, pair[0], sensitive) || containsText(s.Headers, pair[1], sensitive) {
					return reject(s.BlockedCode, "")
				}
			}
		}
		if len(s.Bodies) != 0 && ctx.HasRequestBody() {
			ctx.SetContext("body-rule", r)
			ctx.SetRequestBodyBufferLimit(bodyLimit)
			return types.HeaderStopIteration
		}
	case "ip-restriction":
		address := property("source", "address")
		if s.IPSource == "header" {
			name := s.IPHeader
			if name == "" {
				name = "x-forwarded-for"
			}
			address = strings.SplitN(header(name), ",", 2)[0]
		}
		if !r.permitsIP(address) {
			return reject(s.Status, s.Message)
		}
	case "cors":
		ctx.DontReadRequestBody()
		return corsRequest(ctx, s)
	}
	ctx.DontReadRequestBody()
	return types.ActionContinue
}

func containsText(values []string, text string, sensitive bool) bool {
	if !sensitive {
		text = strings.ToLower(text)
	}
	for _, value := range values {
		if !sensitive {
			value = strings.ToLower(value)
		}
		if value != "" && strings.Contains(text, value) {
			return true
		}
	}
	return false
}
func onBody(ctx wrapper.HttpContext, _ config, body []byte) types.Action {
	if r, ok := ctx.GetContext("body-rule").(*rule); ok {
		s := r.Settings
		sensitive := s.CaseSensitive == nil || *s.CaseSensitive
		if containsText(s.Bodies, string(body), sensitive) {
			return reject(s.BlockedCode, "")
		}
	}
	return types.ActionContinue
}
func (r *rule) permitsIP(raw string) bool {
	value := strings.TrimSpace(raw)
	ip, err := netip.ParseAddr(value)
	if err != nil {
		if address, splitErr := netip.ParseAddrPort(value); splitErr == nil {
			ip, err = address.Addr(), nil
		}
	}
	if err != nil {
		return false
	}
	for _, entry := range r.denyIP {
		if entry.Contains(ip) {
			return false
		}
	}
	if len(r.allowIP) == 0 {
		return true
	}
	for _, entry := range r.allowIP {
		if entry.Contains(ip) {
			return true
		}
	}
	return false
}
func reject(status int, message string) types.Action {
	_ = proxywasm.SendHttpResponseWithDetail(uint32(status), "platform.scoped-governance.denied",
		[][2]string{{"content-type", "text/plain; charset=utf-8"}}, []byte(message), -1)
	return types.ActionPause
}

func corsOrigin(s settings, origin string) string {
	if origin == "" {
		return ""
	}
	if contains(s.Origins, origin) {
		return origin
	}
	for _, pattern := range s.OriginPatterns {
		if match.Match(origin, pattern) {
			return origin
		}
	}
	if (len(s.Origins) == 0 && len(s.OriginPatterns) == 0) || contains(s.Origins, "*") {
		if s.Credentials {
			return origin
		}
		return "*"
	}
	return ""
}

func corsRequest(ctx wrapper.HttpContext, s settings) types.Action {
	requestedOrigin := header("origin")
	if requestedOrigin == "" {
		return types.ActionContinue
	}
	ctx.SetContext("cors-selected", true)
	origin := corsOrigin(s, requestedOrigin)
	if origin == "" {
		return types.ActionContinue
	}
	headers := [][2]string{{"access-control-allow-origin", origin}}
	if origin != "*" {
		headers = append(headers, [2]string{"vary", "Origin"})
	}
	if s.Credentials {
		headers = append(headers, [2]string{"access-control-allow-credentials", "true"})
	}
	if requested := header("access-control-request-method"); header(":method") == "OPTIONS" && requested != "" {
		methods := s.Methods
		if len(methods) == 0 {
			methods = []string{"GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS"}
		}
		if !contains(methods, requested) && !contains(methods, "*") {
			return types.ActionContinue
		}
		headers = append(headers, [2]string{"access-control-allow-methods", strings.Join(methods, ", ")})
		allowed := strings.Join(s.AllowedHeaders, ", ")
		if len(s.AllowedHeaders) == 0 {
			allowed = header("access-control-request-headers")
		}
		if allowed != "" {
			headers = append(headers, [2]string{"access-control-allow-headers", allowed})
		}
		age := 86400
		if s.MaxAge != nil {
			age = *s.MaxAge
		}
		headers = append(headers, [2]string{"access-control-max-age", strconv.Itoa(age)})
		ctx.SetContext("cors-selected", false)
		_ = proxywasm.SendHttpResponseWithDetail(200, "platform.scoped-governance.cors", headers, nil, -1)
		return types.ActionPause
	}
	if len(s.ExposedHeaders) != 0 {
		headers = append(headers, [2]string{"access-control-expose-headers", strings.Join(s.ExposedHeaders, ", ")})
	}
	ctx.SetContext("cors-headers", headers)
	return types.ActionContinue
}
func onResponse(ctx wrapper.HttpContext, _ config) types.Action {
	if ctx.GetContext("cors-selected") == true {
		for _, name := range corsHeaders {
			_ = proxywasm.RemoveHttpResponseHeader(name)
		}
	}
	if headers, ok := ctx.GetContext("cors-headers").([][2]string); ok {
		for _, pair := range headers {
			if pair[0] == "vary" {
				_ = proxywasm.AddHttpResponseHeader(pair[0], pair[1])
			} else {
				_ = proxywasm.ReplaceHttpResponseHeader(pair[0], pair[1])
			}
		}
	}
	return types.ActionContinue
}
