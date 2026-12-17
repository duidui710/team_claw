// Independent response-body adapter; never logs originals or changes status.
package main

import (
	"encoding/json"
	"fmt"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/higress-group/wasm-go/pkg/wrapper"
	"github.com/tidwall/gjson"
	"strconv"
	"strings"
)

type config struct {
	Statuses map[int]bool
	Body     []byte
	Max      uint32
}

func parseConfig(raw gjson.Result, out *config) error {
	statuses := raw.Get("statuses")
	if !statuses.Exists() {
		return nil
	}
	if !statuses.IsArray() || len(statuses.Array()) == 0 || len(statuses.Array()) > 32 {
		return fmt.Errorf("invalid status set")
	}
	cfg := config{Statuses: map[int]bool{}, Max: 1048576}
	for _, s := range statuses.Array() {
		if s.Type != gjson.Number || s.Float() != float64(s.Int()) || s.Int() < 400 || s.Int() > 599 {
			return fmt.Errorf("only failure statuses")
		}
		cfg.Statuses[int(s.Int())] = true
	}
	if n := raw.Get("max_response_bytes"); n.Exists() {
		if n.Type != gjson.Number || n.Float() != float64(n.Int()) || n.Int() < 1024 || n.Int() > 16777216 {
			return fmt.Errorf("invalid response limit")
		}
		cfg.Max = uint32(n.Int())
	}
	if body := raw.Get("body"); body.Exists() {
		if body.Type != gjson.String || len(body.String()) > 65536 || !json.Valid([]byte(body.String())) {
			return fmt.Errorf("bounded JSON response required")
		}
		cfg.Body = []byte(body.String())
	}
	*out = cfg
	return nil
}
func main() {}
func init() {
	wrapper.SetCtx("platform-response-format", wrapper.ParseConfig(parseConfig), wrapper.ProcessRequestHeaders(requestHeaders), wrapper.ProcessResponseHeaders(responseHeaders), wrapper.ProcessResponseBody(responseBody))
}
func requestHeaders(ctx wrapper.HttpContext, c config) types.Action {
	ctx.DontReadRequestBody()
	return types.ActionContinue
}
func eligible(c config, status int, length string, media, method string) bool {
	if !c.Statuses[status] || method == "HEAD" || strings.EqualFold(strings.TrimSpace(strings.SplitN(media, ";", 2)[0]), "text/event-stream") {
		return false
	}
	n, err := strconv.ParseUint(length, 10, 32)
	return err == nil && n > 0 && n <= uint64(c.Max)
}
func responseHeaders(ctx wrapper.HttpContext, c config) types.Action {
	status, _ := proxywasm.GetHttpResponseHeader(":status")
	code, _ := strconv.Atoi(status)
	length, _ := proxywasm.GetHttpResponseHeader("content-length")
	media, _ := proxywasm.GetHttpResponseHeader("content-type")
	method, _ := proxywasm.GetHttpRequestHeader(":method")
	encoding, _ := proxywasm.GetHttpResponseHeader("content-encoding")
	if encoding != "" || !eligible(c, code, length, media, method) {
		ctx.DontReadResponseBody()
		return types.ActionContinue
	}
	ctx.SetContext("format.status", code)
	ctx.SetResponseBodyBufferLimit(c.Max)
	return types.HeaderStopIteration
}
func formatted(c config, status int) []byte {
	if len(c.Body) > 0 {
		return c.Body
	}
	code := map[int]string{400: "BAD_REQUEST", 401: "AUTHENTICATION_REQUIRED", 403: "ACCESS_DENIED", 404: "NOT_FOUND", 405: "METHOD_NOT_ALLOWED", 413: "PAYLOAD_TOO_LARGE", 422: "INVALID_REQUEST", 429: "RATE_LIMITED", 500: "INTERNAL_ERROR", 502: "BAD_GATEWAY", 503: "SERVICE_UNAVAILABLE", 504: "UPSTREAM_TIMEOUT"}[status]
	if code == "" {
		code = "REQUEST_FAILED"
	}
	raw, _ := json.Marshal(map[string]any{"error": map[string]any{"code": code, "message": "Request failed", "status": status}})
	return raw
}
func responseBody(ctx wrapper.HttpContext, c config, original []byte) types.Action {
	status, ok := ctx.GetContext("format.status").(int)
	if !ok || len(original) > int(c.Max) {
		return types.ActionContinue
	}
	body := formatted(c, status)
	if proxywasm.ReplaceHttpResponseBody(body) != nil {
		return types.ActionContinue
	}
	for _, name := range []string{"etag", "content-md5", "digest"} {
		_ = proxywasm.RemoveHttpResponseHeader(name)
	}
	_ = proxywasm.ReplaceHttpResponseHeader("content-type", "application/json")
	_ = proxywasm.ReplaceHttpResponseHeader("content-length", strconv.Itoa(len(body)))
	return types.ActionContinue
}
