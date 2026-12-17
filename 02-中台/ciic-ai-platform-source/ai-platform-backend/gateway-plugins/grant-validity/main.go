// Route opt-in only. Run after native key-auth (310), before response cache (10).
// Native key-auth must overwrite x-mse-consumer and reject unauthenticated calls.
package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"strings"
	"time"

	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/higress-group/wasm-go/pkg/wrapper"
)

type window struct {
	From  int64 `json:"from_ms"`  // Inclusive UTC epoch milliseconds; zero is unbounded.
	Until int64 `json:"until_ms"` // Exclusive; zero is permanent.
}
type config struct {
	Version       int                            `json:"version"`
	Consumers     map[string]string              `json:"consumers"` // Native consumer -> stable application.
	Routes        map[string]map[string][]window `json:"routes"`
	NativeRoutes  map[string]map[string][]window `json:"native_routes"`
	ProbeRoute    string                         `json:"probe_route"`
	ProbeConsumer string                         `json:"probe_consumer"`
	ProbeTag      string                         `json:"probe_tag"`
}

const maxEpochMillis int64 = 253402300799999

func parse(raw []byte) (config, bool) {
	var c config
	if len(raw) > 1024*1024 {
		return c, false
	}
	d := json.NewDecoder(bytes.NewReader(raw))
	d.DisallowUnknownFields()
	if d.Decode(&c) != nil || c.Version != 1 || (len(c.Routes) == 0) == (len(c.NativeRoutes) == 0) || len(c.Routes)+len(c.NativeRoutes) > 64 || len(c.Consumers) > 1000 {
		return c, false
	}
	// Reject trailing JSON, not just malformed initial fields.
	var trailing interface{}
	if d.Decode(&trailing) != io.EOF {
		return c, false
	}
	for consumer, app := range c.Consumers {
		if consumer == "" || len(consumer) > 128 || app == "" || len(app) > 64 {
			return c, false
		}
	}
	if c.ProbeRoute != "" || c.ProbeConsumer != "" || c.ProbeTag != "" {
		if _, found := c.NativeRoutes[c.ProbeRoute]; !found || c.Consumers[c.ProbeConsumer] == "" || !safeRouteName(c.ProbeTag) {
			return c, false
		}
	}
	native := len(c.NativeRoutes) != 0
	routes := c.Routes
	if native {
		routes = c.NativeRoutes
	}
	total := 0
	for path, apps := range routes {
		if native && !safeRouteName(path) || !native && (!strings.HasPrefix(path, "/") || len(path) > 256 || strings.ContainsAny(path, "?*#%\\") || strings.Contains(path, "..")) || len(apps) > 1000 {
			return c, false
		}
		for app, periods := range apps {
			if app == "" || len(app) > 64 || len(periods) > 16 {
				return c, false
			}
			total += len(periods)
			if total > 4096 {
				return c, false
			}
			for _, w := range periods {
				if w.From < 0 || w.Until < 0 || w.From > maxEpochMillis || w.Until > maxEpochMillis || (w.Until != 0 && w.Until <= w.From) {
					return c, false
				}
			}
		}
	}
	return c, true
}

func safeRouteName(value string) bool {
	if len(value) == 0 || len(value) > 253 {
		return false
	}
	for _, ch := range value {
		if !(ch >= 'a' && ch <= 'z' || ch >= '0' && ch <= '9' || ch == '-' || ch == '.') {
			return false
		}
	}
	return true
}

// Constant-time map lookup followed by at most 16 local window comparisons.
func (c config) allowed(path, consumer string, now int64) bool {
	path, _, _ = strings.Cut(path, "?")
	apps, managed := c.Routes[path]
	if !managed {
		// Route-scoped filter: unknown or normalized aliases cannot bypass policy.
		return false
	}
	if now <= 0 || now > maxEpochMillis {
		return false
	}
	app, known := c.Consumers[consumer]
	if !known {
		return false
	}
	return inside(apps[app], now)
}

func (c config) nativeAllowed(route, consumer string, now int64) bool {
	apps, exists := c.NativeRoutes[route]
	if !exists || consumer == "" || now <= 0 || now > maxEpochMillis {
		return false
	}
	app := c.Consumers[consumer]
	periods, constrained := apps[app]
	// Native key-auth already admitted this consumer; enforce only declared windows.
	return !constrained || inside(periods, now)
}

func inside(periods []window, now int64) bool {
	for _, w := range periods {
		if now >= w.From && (w.Until == 0 || now < w.Until) {
			return true
		}
	}
	return false
}

func main() {}
func init() {
	wrapper.SetCtx("platform-grant-validity", wrapper.ParseRawConfig(parseNative), wrapper.ProcessRequestHeaders(requestHeaders))
}

// Let the official wrapper match routes; strip only its documented control keys
// before strictly validating the business configuration. No custom matcher.
func parseNative(raw []byte, out *config) error {
	var fields map[string]json.RawMessage
	if len(raw) > 1024*1024 || json.Unmarshal(raw, &fields) != nil {
		return errors.New("invalid grant policy")
	}
	for _, key := range []string{"_rules_", "_match_route_", "_match_domain_", "_match_service_", "_match_route_prefix_"} {
		delete(fields, key)
	}
	policy, err := json.Marshal(fields)
	if err != nil {
		return errors.New("invalid grant policy")
	}
	parsed, ok := parse(policy)
	if !ok {
		return errors.New("invalid grant policy")
	}
	*out = parsed
	return nil
}
func requestHeaders(_ wrapper.HttpContext, c config) types.Action {
	consumer, _ := proxywasm.GetHttpRequestHeader("x-mse-consumer")
	now := time.Now().UnixMilli()
	allowed := false
	if len(c.NativeRoutes) != 0 {
		selected, err := proxywasm.GetProperty([]string{"route_name"})
		if err == nil && string(selected) == c.ProbeRoute && consumer == c.ProbeConsumer && c.ProbeTag != "" {
			_ = proxywasm.SendHttpResponseWithDetail(403, "platform.grant-validity.probe", [][2]string{{"x-platform-grant-probe", c.ProbeTag}, {"cache-control", "no-store"}}, nil, -1)
			return types.ActionPause
		}
		allowed = err == nil && c.nativeAllowed(string(selected), consumer, now)
	} else {
		path, err := proxywasm.GetHttpRequestHeader(":path")
		allowed = err == nil && c.allowed(path, consumer, now)
	}
	if allowed {
		return types.ActionContinue
	}
	_ = proxywasm.SendHttpResponseWithDetail(403, "platform.grant-validity.denied", [][2]string{{"content-type", "application/json"}, {"cache-control", "no-store"}}, []byte(`{"code":"GRANT_NOT_EFFECTIVE","message":"Interface authorization is not currently effective"}`), -1)
	return types.ActionPause
}
