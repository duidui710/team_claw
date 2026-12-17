package main

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

func TestFourViewHandoffIsSignedScopedAndBounded(t *testing.T) {
	now := time.Now().UTC()
	token := strings.Repeat("a", 64)
	c := configuration{FourViews: true, CaptureRole: "upstream", Routes: map[string]string{"/test": "iface"}, Capabilities: map[string]string{"/test": "cap"}, Revisions: map[string]string{"/test": "rev"}}
	meta := envelope{Call: "call_" + strings.Repeat("a", 32), Started: now.Format(time.RFC3339Nano), Interface: "iface", Capability: "cap", Revision: "rev", CaptureViews: fourViewsVersion, UpstreamCaptureExpected: true}
	link, err := signCaptureLink(meta, token)
	if err != nil {
		t.Fatal(err)
	}
	got, ok := verifyCaptureLink(link, token, c, now)
	if !ok || got.Call != meta.Call {
		t.Fatal("valid association lost")
	}
	for _, bad := range []string{"forged", link + "a", strings.Repeat("a", 8193)} {
		if _, ok := verifyCaptureLink(bad, token, c, now); ok {
			t.Fatal("untrusted context accepted")
		}
	}
	if _, ok := verifyCaptureLink(link, strings.Repeat("b", 64), c, now); ok {
		t.Fatal("wrong key accepted")
	}
	c.Revisions["/test"] = "other"
	if _, ok := verifyCaptureLink(link, token, c, now); ok {
		t.Fatal("other revision accepted")
	}
}
func TestFourViewHandoffRejectsExpiredAndIncorrectMode(t *testing.T) {
	now := time.Now().UTC()
	token := strings.Repeat("a", 64)
	c := configuration{Routes: map[string]string{"/test": "iface"}}
	m := envelope{Call: "call_" + strings.Repeat("a", 32), Started: now.Add(-time.Hour).Format(time.RFC3339Nano), Interface: "iface", CaptureViews: fourViewsVersion, UpstreamCaptureExpected: true}
	link, _ := signCaptureLink(m, token)
	if _, ok := verifyCaptureLink(link, token, c, now); ok {
		t.Fatal("old context accepted")
	}
	m.Started = now.Format(time.RFC3339Nano)
	m.Type = "RAW_PART"
	link, _ = signCaptureLink(m, token)
	if _, ok := verifyCaptureLink(link, token, c, now); ok {
		t.Fatal("non-start handoff accepted")
	}
}
func TestLegacyEnvelopeOmitsNewFields(t *testing.T) {
	raw, _ := json.Marshal(envelope{Call: "test"})
	var m map[string]any
	json.Unmarshal(raw, &m)
	for _, key := range []string{"captureViews", "upstreamCaptureExpected", "requestUpstreamChunks", "responseUpstreamBytes"} {
		if _, ok := m[key]; ok {
			t.Fatal("legacy wire changed")
		}
	}
	raw, _ = json.Marshal(envelope{CaptureViews: fourViewsVersion})
	json.Unmarshal(raw, &m)
	if _, ok := m["responseUpstreamChunks"]; !ok {
		t.Fatal("empty upstream manifest missing")
	}
}
func TestCaptureRoleRequiresExplicitFourViews(t *testing.T) {
	if (configuration{CaptureRole: "upstream"}).valid() || (configuration{FourViews: true, CaptureRole: "other"}).valid() {
		t.Fatal("invalid role accepted")
	}
	if !(configuration{FourViews: true, CaptureRole: "upstream"}).valid() {
		t.Fatal("valid role rejected")
	}
}

func TestSharedObserverTrustsSignedScopeWhileRejectingForgedContext(t *testing.T) {
	now := time.Now().UTC()
	token := strings.Repeat("a", 64)
	c := configuration{FourViews: true, CaptureRole: "upstream", AcceptSignedScope: true}
	m := envelope{Call: "call-" + strings.Repeat("a", 32), Source: "TRIAL", User: "user_test", Started: now.Format(time.RFC3339Nano), Interface: "new-interface", Capability: "new-cap", Revision: "trial-revision", CaptureViews: fourViewsVersion, UpstreamCaptureExpected: true}
	link, _ := signCaptureLink(m, token)
	if _, ok := verifyCaptureLink(link, token, c, now); !ok {
		t.Fatal("signed new revision/trial context rejected")
	}
	if _, ok := verifyCaptureLink(link, strings.Repeat("b", 64), c, now); ok {
		t.Fatal("forged association accepted")
	}
	if (configuration{FourViews: true, AcceptSignedScope: true}).valid() {
		t.Fatal("client cannot trust caller scope")
	}
}
func TestTransformationBodyLimitsAreExplicitAndBounded(t *testing.T) {
	c := configuration{FourViews: true, Routes: map[string]string{"/test": "iface"}, RequestBodyLimits: map[string]int{"iface": 1048576}}
	if !c.valid() {
		t.Fatal("safe declared body limit rejected")
	}
	for _, limit := range []int{1, 16777217} {
		c.RequestBodyLimits["iface"] = limit
		if c.valid() {
			t.Fatal("unsafe limit accepted")
		}
	}
	c.RequestBodyLimits = map[string]int{"other": 1048576}
	if c.valid() {
		t.Fatal("undeclared interface limit accepted")
	}
}

func TestTrialObserverCannotStealFormalOrAnotherInterfaceHandoff(t *testing.T) {
 now := time.Now().UTC(); token := strings.Repeat("a",64)
 c := configuration{FourViews:true,CaptureRole:"upstream",AcceptSignedScope:true,TrialContextKeys:map[string]string{"/trial":token},Routes:map[string]string{"/trial":"iface"},Capabilities:map[string]string{"/trial":"cap"},Revisions:map[string]string{"/trial":"rev"}}
 m := envelope{Call:"call_"+strings.Repeat("a",32),Started:now.Format(time.RFC3339Nano),Interface:"iface",Capability:"cap",Revision:"rev",CaptureViews:fourViewsVersion,UpstreamCaptureExpected:true}
 link,_ := signCaptureLink(m,token);if _,ok:=verifyCaptureLink(link,token,c,now);ok {t.Fatal("trial observer accepted formal traffic")}
 m.Call="call-"+strings.Repeat("a",32);m.Source="TRIAL";m.User="user";link,_=signCaptureLink(m,token);if _,ok:=verifyCaptureLink(link,token,c,now);!ok {t.Fatal("own trial scope rejected")}
 m.Interface="other";link,_=signCaptureLink(m,token);if _,ok:=verifyCaptureLink(link,token,c,now);ok {t.Fatal("trial observer accepted another interface")}
}
