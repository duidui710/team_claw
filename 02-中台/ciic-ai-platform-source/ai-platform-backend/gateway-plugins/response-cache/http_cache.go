package main

import (
	"encoding/json"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/tidwall/resp"
	"strconv"
	"strings"
)

func prohibitedControl(control string) bool {
	for _, part := range strings.Split(strings.ToLower(control), ",") {
		name, _, _ := strings.Cut(strings.TrimSpace(part), "=")
		if name == "no-store" || name == "no-cache" || name == "private" {
			return true
		}
	}
	return false
}
func safeRead(method string, end bool, headers [][2]string) bool {
	if method != "GET" || !end {
		return false
	}
	for _, h := range headers {
		k := strings.ToLower(h[0])
		if k == "cookie" || k == "range" || strings.HasPrefix(k, "if-") || k == "transfer-encoding" || (k == "accept-encoding" && h[1] != "identity" && h[1] != "") || (k == "content-length" && h[1] != "0") || (k == "cache-control" && prohibitedControl(h[1])) || (k == "pragma" && strings.EqualFold(h[1], "no-cache")) {
			return false
		}
	}
	return true
}
func (s *stream) cacheable(body []byte) bool {
	if s.r.Protocol != "HTTP" {
		return cacheable(body)
	}
	if len(body) == 0 || len(body) > responseLimit || !json.Valid(body) {
		return false
	}
	var obj map[string]interface{}
	if json.Unmarshal(body, &obj) == nil && obj != nil && obj["error"] != nil {
		return false
	}
	return true
}
func storedHeaders(headers [][2]string, ttl int) ([][2]string, int, bool) {
	out := make([][2]string, 0, len(headers))
	size := 0
	for _, h := range headers {
		name := strings.ToLower(h[0])
		size += len(name) + len(h[1])
		if len(headers) > 128 || size > 16384 || strings.ContainsAny(name+h[1], "\r\n\x00") {
			return nil, 0, false
		}
		if name == "set-cookie" || name == "content-encoding" {
			return nil, 0, false
		}
		if name == "connection" {
			// These ordinary HTTP/1 connection directives describe only the
			// current hop, not whether the representation may be cached.
			// Bypass unrecognized options rather than replaying fields that the
			// origin may have nominated as connection-specific.
			for _, option := range strings.Split(strings.ToLower(h[1]), ",") {
				if option = strings.TrimSpace(option); option != "close" && option != "keep-alive" {
					return nil, 0, false
				}
			}
			continue
		}
		if name == "vary" {
			for _, value := range strings.Split(h[1], ",") {
				if strings.TrimSpace(value) == "*" {
					return nil, 0, false
				}
			}
		}
		if name == "cache-control" {
			if prohibitedControl(h[1]) {
				return nil, 0, false
			}
			for _, part := range strings.Split(strings.ToLower(h[1]), ",") {
				key, value, ok := strings.Cut(strings.TrimSpace(part), "=")
				if key == "max-age" || key == "s-maxage" {
					n, e := strconv.Atoi(strings.Trim(value, "\""))
					if !ok || e != nil || n <= 0 {
						return nil, 0, false
					}
					if n < ttl {
						ttl = n
					}
				}
			}
		}
		if strings.HasPrefix(name, ":") || strings.HasPrefix(name, "x-platform-") || name == "content-type" || name == "content-length" || name == "transfer-encoding" || name == "keep-alive" || name == "te" || name == "trailer" || name == "upgrade" || name == "date" || name == "age" {
			continue
		}
		out = append(out, [2]string{name, h[1]})
	}
	return out, ttl, true
}
func (s *stream) lookup(body []byte, headers [][2]string, headerPhase bool) types.Action {
	if !s.p.redis.Ready() {
		return s.bypass()
	}
	s.key = cacheKey(s.app, s.r.Revision, headers, body)
	if s.r.Protocol == "HTTP" {
		s.key = "platform-http-cache:v2:" + strings.TrimPrefix(s.key, "platform-response-cache:v1:")
	}
	err := s.p.redis.Get(s.key, func(v resp.Value) {
		if v.Error() == nil && !v.IsNull() {
			var e entry
			valid := json.Unmarshal([]byte(v.String()), &e) == nil && s.cacheable(e.Body) && jsonMedia(e.Media)
			if s.r.Protocol == "HTTP" {
				filtered, _, safe := storedHeaders(e.Headers, s.r.TTL)
				e.Headers = filtered
				valid = valid && e.Version == 2 && safe
			} else {
				valid = valid && e.Version == 1
			}
			if valid {
				headers := append([][2]string{}, e.Headers...)
				headers = append(headers, [2]string{"content-type", e.Media}, [2]string{"x-platform-revision", s.r.Revision}, [2]string{"x-platform-response-cache", "HIT"})
				s.hit = true
				if proxywasm.SendHttpResponseWithDetail(200, hitDetail, headers, e.Body, -1) == nil {
					return
				}
				s.hit = false
			}
		}
		s.held = false
		_ = proxywasm.ResumeHttpRequest()
	})
	if err != nil {
		return s.bypass()
	}
	if headerPhase {
		return types.HeaderStopAllIterationAndWatermark
	}
	return types.ActionPause
}
