// Independent HTTP-only static reply. Authentication precedes the body callback.
package main

import (
	"encoding/json"
	"fmt"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/higress-group/wasm-go/pkg/wrapper"
	"github.com/tidwall/gjson"
	"strconv"
)

type config struct {
	Enabled bool
	Status  uint32
	Body    []byte
	Max     uint32
}

func parseConfig(raw gjson.Result, c *config) error {
	if !raw.Get("status").Exists() {
		return nil
	}
	status := raw.Get("status")
	body := raw.Get("body")
	max := raw.Get("max_request_bytes")
	if status.Type != gjson.Number || status.Float() != float64(status.Int()) || status.Int() < 200 || status.Int() > 599 || status.Int() == 204 || status.Int() == 304 {
		return fmt.Errorf("invalid static status")
	}
	if body.Type != gjson.String || len(body.String()) > 65536 || !json.Valid([]byte(body.String())) {
		return fmt.Errorf("bounded JSON body required")
	}
	limit := int64(1048576)
	if max.Exists() {
		if max.Type != gjson.Number || max.Float() != float64(max.Int()) {
			return fmt.Errorf("invalid request limit")
		}
		limit = max.Int()
	}
	if limit < 1024 || limit > 16777216 {
		return fmt.Errorf("invalid request limit")
	}
	*c = config{true, uint32(status.Int()), []byte(body.String()), uint32(limit)}
	return nil
}
func main() {}
func init() {
	wrapper.SetCtx("platform-static-response", wrapper.ParseConfig(parseConfig), wrapper.ProcessRequestHeaders(headers), wrapper.ProcessRequestBody(body))
}
func reply(c config) types.Action {
	err := proxywasm.SendHttpResponseWithDetail(c.Status, "platform.static-response", [][2]string{{"content-type", "application/json"}, {"cache-control", "no-store"}}, c.Body, -1)
	if err != nil {
		return types.ActionContinue
	}
	return types.ActionPause
}
func headers(ctx wrapper.HttpContext, c config) types.Action {
	if !c.Enabled {
		ctx.DontReadRequestBody()
		return types.ActionContinue
	}
	// Hold routing until the client body has been observed by the outer capture filter.
	if !ctx.HasRequestBody() {
		return reply(c)
	}
	length, _ := proxywasm.GetHttpRequestHeader("content-length")
	if n, err := strconv.ParseUint(length, 10, 32); err == nil && n > uint64(c.Max) {
		_ = proxywasm.SendHttpResponse(413, [][2]string{{"content-type", "application/json"}}, []byte(`{"error":{"code":"PAYLOAD_TOO_LARGE"}}`), -1)
		return types.ActionPause
	}
	ctx.SetRequestBodyBufferLimit(c.Max)
	return types.HeaderStopIteration
}
func body(ctx wrapper.HttpContext, c config, raw []byte) types.Action {
	if !c.Enabled {
		return types.ActionContinue
	}
	return reply(c)
}
