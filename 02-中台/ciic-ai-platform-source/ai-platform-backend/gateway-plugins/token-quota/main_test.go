package main
import("errors";"testing";"github.com/tidwall/resp")
func TestUnavailableIsNotExhausted(t *testing.T){for _,v:=range []resp.Value{resp.ErrorValue(errors.New("timeout")),resp.StringValue("broken")}{if decision(v)!="UNAVAILABLE"{t.Fatal("must fail open")}};for _,s:=range []string{"0","-5"}{if decision(resp.StringValue(s))!="EXHAUSTED"{t.Fatal("must deny exhausted")}};if decision(resp.StringValue("15"))!="ALLOW"{t.Fatal("positive")}}
func TestMissingIsUnallocated(t *testing.T){v:=resp.NullValue();if decision(v)!="UNALLOCATED"{t.Fatal("missing budget is not a Redis failure")}}
func TestRoutePolicy(t *testing.T){raw:=[]byte(`{"routes":{"/model":"platform-quota:{iface}:"},"consumers":{"native":"app"},"redis_service":"platform-governance-redis","redis_port":6379,"timeout_ms":50}`);if _,e:=parse(raw);e!=nil{t.Fatal(e)};if _,e:=parse([]byte(`{"_rules_":[]}`));e==nil{t.Fatal("ambiguous")};if _,e:=parse([]byte(`{}`));e!=nil{t.Fatal("disabled base")}}
