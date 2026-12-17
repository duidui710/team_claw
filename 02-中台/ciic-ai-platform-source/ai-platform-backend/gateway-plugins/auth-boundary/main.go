package main

import (
	"encoding/json"
	"errors"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/higress-group/wasm-go/pkg/wrapper"
	"strings"
)

type config struct {
	Stage string `json:"stage"`
}

func main() {}
func init() {
	wrapper.SetCtx("platform-auth-boundary", wrapper.ParseRawConfig(parse), wrapper.ProcessRequestHeaders(request))
}
func parse(raw []byte, out *config) error {
	var fields map[string]json.RawMessage
	if len(raw) > 4096 || json.Unmarshal(raw, &fields) != nil {
		return errors.New("invalid auth boundary")
	}
	for _, k := range []string{"_rules_", "_match_route_", "_match_domain_", "_match_service_", "_match_route_prefix_"} {
		delete(fields, k)
	}
	if len(fields) != 1 || json.Unmarshal(fields["stage"], &out.Stage) != nil || (out.Stage != "clean" && out.Stage != "check") {
		return errors.New("invalid auth boundary")
	}
	return nil
}
func deny() types.Action {
	_ = proxywasm.SendHttpResponseWithDetail(403, "platform.auth-boundary.denied", [][2]string{{"content-type", "application/json"}, {"cache-control", "no-store"}}, []byte(`{"code":"AUTH_BOUNDARY_DENIED"}`), -1)
	return types.ActionPause
}
func request(_ wrapper.HttpContext, c config) types.Action {
	if c.Stage == "clean" {
		err := proxywasm.RemoveHttpRequestHeader("x-mse-consumer")
		if err != nil && !errors.Is(err, types.ErrorStatusNotFound) {
			return deny()
		}
		return types.ActionContinue
	}
	consumer, err := proxywasm.GetHttpRequestHeader("x-mse-consumer")
	if err != nil || strings.TrimSpace(consumer) == "" {
		return deny()
	}
	return types.ActionContinue
}
