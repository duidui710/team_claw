package main

import("crypto/hmac";"crypto/sha256";"encoding/base64";"encoding/hex";"encoding/json";"strings";"testing";"time")
func signedTrial(t trialContext,key string)(string,string){b,_:=json.Marshal(t);raw:=base64.RawURLEncoding.EncodeToString(b);secret,_:=hex.DecodeString(key);mac:=hmac.New(sha256.New,secret);mac.Write([]byte("trial-context-v1\n"+raw));return raw,hex.EncodeToString(mac.Sum(nil))}
func trialFixture()(trialContext,configuration,string,time.Time){now:=time.UnixMilli(1700000000000);key:=strings.Repeat("a",64);path:="/_platform_trial/interface_test";v:=trialContext{Version:1,Call:"call-"+strings.Repeat("1",32),User:"user_test",Capability:"cap_test",Interface:"interface_test",Revision:"revision_test",Started:now.Format(time.RFC3339Nano),Session:"session",Path:path,Method:"POST",Expires:now.Add(30*time.Second).UnixMilli()};c:=configuration{Routes:map[string]string{path:v.Interface},Capabilities:map[string]string{path:v.Capability},Revisions:map[string]string{path:v.Revision},TrialContextKeys:map[string]string{path:key}};return v,c,key,now}
func TestTrialContextPreservesTrustedCallAndUser(t *testing.T){v,c,key,now:=trialFixture();raw,sig:=signedTrial(v,key);got,ok:=verifyTrial(raw,sig,key,v.Path,v.Method,c,now);if !ok||got.Call!=v.Call||got.User!=v.User||got.Started!=v.Started||!c.valid(){t.Fatal("trusted context rejected")}}
func TestTrialContextRejectsSignatureMethodPathAndClockForgery(t *testing.T){v,c,key,now:=trialFixture();raw,sig:=signedTrial(v,key);for _,x:=range []struct{raw,sig,key,path,method string;now time.Time}{{raw,sig,strings.Repeat("b",64),v.Path,v.Method,now},{raw,strings.Repeat("0",64),key,v.Path,v.Method,now},{raw,sig,key,v.Path+"?x=1",v.Method,now},{raw,sig,key,v.Path,"GET",now},{raw,sig,key,v.Path,v.Method,now.Add(30*time.Second)},{raw,sig,key,v.Path,v.Method,now.Add(-31*time.Second)}}{if _,ok:=verifyTrial(x.raw,x.sig,x.key,x.path,x.method,c,x.now);ok{t.Fatal("forgery accepted")}}}
func TestTrialContextRejectsDifferentConfiguredScopeAndMalformedFields(t *testing.T){v,c,key,now:=trialFixture();for _,mutate:=range []func(*trialContext){func(v *trialContext){v.User=""},func(v *trialContext){v.Call="call_fake"},func(v *trialContext){v.Revision="other"},func(v *trialContext){v.Version=2},func(v *trialContext){v.Started="bad"},func(v *trialContext){v.Started=now.Add(time.Nanosecond).Format(time.RFC3339Nano)},func(v *trialContext){v.Expires=now.Add(61*time.Second).UnixMilli()}}{copy:=v;mutate(&copy);raw,sig:=signedTrial(copy,key);if _,ok:=verifyTrial(raw,sig,key,copy.Path,copy.Method,c,now);ok{t.Fatal("invalid scope accepted")}}}
func TestTrialConfigRejectsOrphanAndBadSecrets(t *testing.T){_,c,key,_:=trialFixture();c.TrialContextKeys["/formal"]=key;if c.valid(){t.Fatal("unmanaged scope accepted")};delete(c.TrialContextKeys,"/formal");for path:=range c.TrialContextKeys{c.TrialContextKeys[path]="short"};if c.valid(){t.Fatal("bad key accepted")}}

func TestTrialContextBindsRealtimeTarget(t *testing.T) {
 v, config, key, now := trialFixture()
 path := v.Path
 v.Method, v.Path = "GET", path+"?model=fixture%2Fmodel"
 raw, signature := signedTrial(v, key)
 if _, ok := verifyTrial(raw, signature, key, v.Path, "GET", config, now); !ok {
  t.Fatal("signed realtime target did not resolve its route")
 }
 for _, target := range []string{path, path+"?model=another", v.Path+"&model=another"} {
  if _, ok := verifyTrial(raw, signature, key, target, "GET", config, now); ok {
   t.Fatal("changed realtime target passed verification")
  }
 }
}
