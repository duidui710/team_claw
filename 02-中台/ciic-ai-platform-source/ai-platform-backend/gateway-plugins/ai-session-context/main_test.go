package main

import (
	"fmt"
	"github.com/tidwall/gjson"
	"strings"
	"testing"
)

func TestStableScopeAndSeparateIdentityDimensions(t *testing.T) {
	c := config{Interface: "interface-a", LogicalModel: "logical-a"}
	base, e := scope(c, "consumer-a", "session-a", "")
	if e != nil || len(base) != 64 {
		t.Fatal("scope invalid")
	}
	same, _ := scope(c, "consumer-a", "session-a", "")
	if base != same {
		t.Fatal("unstable")
	}
	for _, x := range []struct {
		c    config
		u, s string
	}{{c, "consumer-b", "session-a"}, {config{Interface: "interface-b", LogicalModel: "logical-a"}, "consumer-a", "session-a"}, {config{Interface: "interface-a", LogicalModel: "logical-b"}, "consumer-a", "session-a"}, {c, "consumer-a", "session-b"}} {
		other, _ := scope(x.c, x.u, x.s, "")
		if base == other {
			t.Fatal("scope collision")
		}
	}
}
func TestMissingSessionVariesPerCallWithoutCollidingWithNamedSession(t *testing.T) {
	c := config{Interface: "interface", LogicalModel: "model"}
	a, _ := scope(c, "consumer", "", "nonce-a")
	b, _ := scope(c, "consumer", "", "nonce-b")
	named, _ := scope(c, "consumer", "call:nonce-a", "")
	if a == b || a == named {
		t.Fatal("missing-session fallback not independent")
	}
}
func TestInvalidOrOversizedSessionAndUnauthenticatedConsumerRejected(t *testing.T) {
	c := config{Interface: "interface", LogicalModel: "model"}
	for _, s := range []string{"bad\nvalue", strings.Repeat("a", 129)} {
		if _, e := scope(c, "consumer", s, ""); e == nil {
			t.Fatal("bad session accepted")
		}
	}
	if _, e := scope(c, "", "session", ""); e == nil {
		t.Fatal("anonymous accepted")
	}
	if _, e := scope(c, "consumer", "", ""); e == nil {
		t.Fatal("missing nonce accepted")
	}
}
func TestConfigurationAndCanonicalDelimiterSafety(t *testing.T) {
	var c config
	if parseConfig(gjson.Parse(`{"interface_id":"interface","logical_model":"model","deployments":[{"deployment_id":"a","weight":50},{"deployment_id":"b","weight":50}]}`), &c) != nil {
		t.Fatal("valid config")
	}
	if parseConfig(gjson.Parse(`{"logical_model":"model"}`), &c) == nil {
		t.Fatal("missing interface")
	}
	a, _ := scope(config{Interface: "ab", LogicalModel: "c"}, "consumer", "session", "")
	b, _ := scope(config{Interface: "a", LogicalModel: "bc"}, "consumer", "session", "")
	if a == b {
		t.Fatal("ambiguous canonical encoding")
	}
}

func TestWeightedChoiceStableAndNonceSpreadsAcrossPool(t *testing.T) {
	c := config{Interface: "interface", LogicalModel: "model", Deployments: []deployment{{"a", 80}, {"b", 20}}}
	key, _ := scope(c, "consumer", "session", "")
	if choose(c, key) != choose(c, key) {
		t.Fatal("unstable")
	}
	counts := map[string]int{}
	for n := 0; n < 10000; n++ {
		key, _ := scope(c, "consumer", "", fmt.Sprint(n))
		counts[choose(c, key)]++
	}
	if counts["a"] < 7700 || counts["a"] > 8300 || counts["a"]+counts["b"] != 10000 {
		t.Fatal("weighted fallback changed")
	}
}
func TestInvalidWeightsAndDuplicateDeploymentRejectConfiguration(t *testing.T) {
	for _, raw := range []string{`{"interface_id":"i","logical_model":"m","deployments":[]}`, `{"interface_id":"i","logical_model":"m","deployments":[{"deployment_id":"a","weight":30}]}`, `{"interface_id":"i","logical_model":"m","deployments":[{"deployment_id":"a","weight":50},{"deployment_id":"a","weight":50}]}`} {
		var c config
		if parseConfig(gjson.Parse(raw), &c) == nil {
			t.Fatal("bad configuration accepted")
		}
	}
}

func TestPassiveHealthAvoidanceSingletonRecoveryAndPoolIsolation(t *testing.T) {
	c := config{Interface: "i", LogicalModel: "m", Deployments: []deployment{{"a", 50}, {"b", 50}}}
	key := "session"
	preferred := choose(c, key)
	other := "a"
	if preferred == other {
		other = "b"
	}
	failures := map[string]int64{preferred: 200}
	read := func(_ config, id string) int64 { return failures[id] }
	if chooseHealthy(c, key, 100, read) != other {
		t.Fatal("unhealthy preferred not avoided")
	}
	if chooseHealthy(c, key, 200, read) != preferred {
		t.Fatal("cooldown never recovers")
	}
	failures[other] = 200
	if chooseHealthy(c, key, 100, read) != preferred {
		t.Fatal("all-unhealthy blocked")
	}
	single := config{Interface: "i", LogicalModel: "m", Deployments: []deployment{{preferred, 100}}}
	if chooseHealthy(single, key, 100, read) != preferred {
		t.Fatal("only upstream blocked")
	}
	changed := c
	changed.LogicalModel = "other"
	if healthKey(c, preferred) == healthKey(changed, preferred) || healthKey(c, preferred) == healthKey(single, preferred) {
		t.Fatal("health leaks across pool revision")
	}
}

func TestPrimaryDeploymentIsPreferredRegardlessOfSession(t *testing.T) {
	c := config{Interface: "i", LogicalModel: "m", Deployments: []deployment{{"main", 1}, {"backup", 99}}, PrimaryDeployment: "main"}
	read := func(_ config, id string) int64 {
		if id == "main" {
			return 100
		}
		return 0
	}
	for _, session := range []string{"", "a", "b"} {
		if chooseHealthy(c, session, 99, read) != "backup" || chooseHealthy(c, session, 100, read) != "main" {
			t.Fatal("primary must be used when healthy and restored after cool-down")
		}
	}
}
func TestOnlyUpstreamFailuresAffectFutureSelection(t *testing.T) {
	for _, x := range []struct {
		status int
		detail string
		bad    bool
	}{{502, "via_upstream", true}, {503, "upstream_reset_before_response_started{connection_failure}", true}, {504, "upstream_response_timeout", true}, {500, "via_upstream", true}, {429, "via_upstream", false}, {401, "via_upstream", false}, {503, "local_rate_limited", false}, {503, "", false}, {200, "via_upstream", false}} {
		if upstreamFailure(x.status, x.detail) != x.bad {
			t.Fatalf("unexpected health result: %v", x)
		}
	}
}
