// Trusted context only; native provider/model/credential conversion remains upstream code.
package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/higress-group/wasm-go/pkg/wrapper"
	"github.com/tidwall/gjson"
	"hash/fnv"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

type deployment struct {
	ID     string `json:"deployment_id"`
	Weight int    `json:"weight"`
}
type config struct {
	Interface         string       `json:"interface_id"`
	LogicalModel      string       `json:"logical_model"`
	Deployments       []deployment `json:"deployments"`
	DynamicFallback   bool         `json:"dynamic_fallback,omitempty"`
	PrimaryDeployment string       `json:"primary_deployment_id,omitempty"`
}

const scopeHeader = "x-platform-ai-affinity-key"
const targetHeader = "x-platform-ai-deployment"

var sequence uint64

func main() {}
func init() {
	wrapper.SetCtx("platform-ai-session-context", wrapper.ParseConfig(parseConfig), wrapper.ProcessRequestHeaders(requestHeaders), wrapper.ProcessResponseHeaders(responseHeaders))
}
func parseConfig(raw gjson.Result, out *config) error {
	var c config
	if json.Unmarshal([]byte(raw.Raw), &c) != nil || c.Interface == "" || len(c.Interface) > 64 || c.LogicalModel == "" || len(c.LogicalModel) > 128 {
		return errors.New("invalid AI session context")
	}
	if len(c.Deployments) < 1 || len(c.Deployments) > 16 {
		return errors.New("invalid deployments")
	}
	total := 0
	seen := map[string]bool{}
	for _, d := range c.Deployments {
		if d.ID == "" || len(d.ID) > 32 || seen[d.ID] || d.Weight < 1 || d.Weight > 100 {
			return errors.New("invalid deployment")
		}
		seen[d.ID] = true
		total += d.Weight
	}
	if total != 100 {
		return errors.New("invalid weights")
	}
	if c.PrimaryDeployment != "" && (!seen[c.PrimaryDeployment] || c.DynamicFallback) {
		return errors.New("invalid primary deployment")
	}
	*out = c
	return nil
}
func scope(c config, consumer, session, nonce string) (string, error) {
	if consumer == "" || len(consumer) > 128 || len(session) > 128 {
		return "", errors.New("invalid session context")
	}
	for _, r := range session {
		if r < 32 || r == 127 {
			return "", errors.New("invalid session identifier")
		}
	}
	if session == "" {
		if nonce == "" {
			return "", errors.New("missing per-call nonce")
		}
		session = "call:" + nonce
	} else {
		session = "session:" + session
	}
	// Length-prefixed canonical fields prevent delimiter collisions and avoid exposing identifiers.
	raw := fmt.Sprintf("platform-ai-session-v1:%d:%s:%d:%s:%d:%s:%d:%s", len(consumer), consumer, len(c.Interface), c.Interface, len(c.LogicalModel), c.LogicalModel, len(session), session)
	sum := sha256.Sum256([]byte(raw))
	return hex.EncodeToString(sum[:]), nil
}
func choose(c config, key string) string {
	if c.PrimaryDeployment != "" {
		return c.PrimaryDeployment
	}
	h := fnv.New32a()
	_, _ = h.Write([]byte(key))
	slot := int(h.Sum32() % 100)
	for _, d := range c.Deployments {
		if slot < d.Weight {
			return d.ID
		}
		slot -= d.Weight
	}
	return ""
}
func requestHeaders(ctx wrapper.HttpContext, c config) types.Action {
	_ = proxywasm.RemoveHttpRequestHeader(scopeHeader)
	_ = proxywasm.RemoveHttpRequestHeader(targetHeader)
	if c.DynamicFallback {
		_ = proxywasm.RemoveHttpRequestHeader("x-platform-ai-selected-cluster")
	}
	consumer, _ := proxywasm.GetHttpRequestHeader("x-mse-consumer")
	session, _ := proxywasm.GetHttpRequestHeader("x-platform-session-id")
	nonce := ""
	if session == "" {
		b := make([]byte, 16)
		if _, e := rand.Read(b); e == nil {
			nonce = hex.EncodeToString(b)
		} else {
			nonce = fmt.Sprintf("%d-%d", time.Now().UnixNano(), atomic.AddUint64(&sequence, 1))
		}
	}
	key, err := scope(c, consumer, session, nonce)
	if err != nil {
		_ = proxywasm.SendHttpResponseWithDetail(400, "platform.ai-session.invalid", [][2]string{{"content-type", "application/json"}, {"cache-control", "no-store"}}, []byte(`{"code":"INVALID_AI_SESSION"}`), -1)
		return types.ActionPause
	}
	if err = proxywasm.ReplaceHttpRequestHeader(scopeHeader, key); err != nil {
		_ = proxywasm.SendHttpResponse(503, nil, []byte(`{"code":"AI_SESSION_CONTEXT_UNAVAILABLE"}`), -1)
		return types.ActionPause
	}
	if c.DynamicFallback && session == "" {
		return types.ActionContinue
	}
	selected := chooseHealthy(c, key, time.Now().UnixNano(), readFailure)
	ctx.SetContext(targetHeader, selected)
	if err = proxywasm.ReplaceHttpRequestHeader(targetHeader, selected); err != nil {
		_ = proxywasm.SendHttpResponse(503, nil, []byte(`{"code":"AI_SELECTION_UNAVAILABLE"}`), -1)
		return types.ActionPause
	}
	// No body callbacks: stream bytes remain untouched.
	return types.ActionContinue
}

// Passive health is bounded by configured deployments and local to this gateway VM id.
// It never sends another upstream request or blocks all-unhealthy/singleton pools.
const cooldown = 30 * time.Second

func healthKey(c config, id string) string {
	raw, _ := json.Marshal(c)
	sum := sha256.Sum256(raw)
	return "platform-ai-health-v1:" + hex.EncodeToString(sum[:]) + ":" + id
}
func readFailure(c config, id string) int64 {
	b, _, e := proxywasm.GetSharedData(healthKey(c, id))
	if e != nil {
		return 0
	}
	n, _ := strconv.ParseInt(string(b), 10, 64)
	return n
}
func chooseHealthy(c config, key string, now int64, read func(config, string) int64) string {
	preferred := choose(c, key)
	if len(c.Deployments) == 1 || read(c, preferred) <= now {
		return preferred
	}
	healthy := []deployment{}
	total := 0
	for _, d := range c.Deployments {
		if d.ID != preferred && read(c, d.ID) <= now {
			healthy = append(healthy, d)
			total += d.Weight
		}
	}
	if total == 0 {
		return preferred
	} // Subsequent real requests probe recovery; never a replay.
	h := fnv.New32a()
	_, _ = h.Write([]byte(key))
	slot := int(h.Sum32() % uint32(total))
	for _, d := range healthy {
		if slot < d.Weight {
			return d.ID
		}
		slot -= d.Weight
	}
	return preferred
}
func upstreamFailure(status int, detail string) bool {
	return status >= 500 && status <= 599 && (detail == "via_upstream" || strings.HasPrefix(detail, "upstream_"))
}
func responseHeaders(ctx wrapper.HttpContext, c config) types.Action {
	statusText, _ := proxywasm.GetHttpResponseHeader(":status")
	status, _ := strconv.Atoi(statusText)
	detail, _ := proxywasm.GetProperty([]string{"response", "code_details"})
	id, _ := ctx.GetContext(targetHeader).(string)
	if id != "" && upstreamFailure(status, string(detail)) {
		key := healthKey(c, id)
		deadline := time.Now().Add(cooldown).UnixNano()
		for n := 0; n < 3; n++ {
			b, cas, e := proxywasm.GetSharedData(key)
			if e != nil && e != types.ErrorStatusNotFound {
				break
			}
			old, _ := strconv.ParseInt(string(b), 10, 64)
			if old >= deadline {
				break
			}
			if proxywasm.SetSharedData(key, []byte(strconv.FormatInt(deadline, 10)), cas) == nil {
				break
			}
		}
	}
	return types.ActionContinue
}
