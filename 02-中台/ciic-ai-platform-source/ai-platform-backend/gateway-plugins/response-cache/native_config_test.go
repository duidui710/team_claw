package main
import("encoding/json";"testing")
func TestRoutePolicyAndLegacyGlobalCompatibility(t *testing.T){
 rule:=map[string]interface{}{"routes":map[string]interface{}{"/model":map[string]interface{}{"revision":"revision-one","ttl":60}},"consumers":map[string]string{"native-consumer":"app-one"},"redis_service":"redis.example","redis_port":6379,"timeout_ms":50,"_match_route_":[]string{"native-route"}}
 raw,_:=json.Marshal(rule);legacy,err:=parseConfiguration(raw);if err!=nil||!legacy.valid(){t.Fatal("legacy config rejected")};raw,_=json.Marshal(map[string]interface{}{"_rules_":[]interface{}{rule}});scoped,err:=parseConfiguration(raw);if err!=nil||scoped.Routes["/model"]!=legacy.Routes["/model"]||scoped.Consumers["native-consumer"]!="app-one"{t.Fatal("native route config not preserved")}
 raw,_=json.Marshal(map[string]interface{}{"_rules_":[]interface{}{rule,rule}});if _,err=parseConfiguration(raw);err==nil{t.Fatal("ambiguous scopes accepted")}
 for _,routes:=range [][]string{{},{""},{"native-route","native-route"}}{rule["_match_route_"]=routes;raw,_=json.Marshal(map[string]interface{}{"_rules_":[]interface{}{rule}});if _,err=parseConfiguration(raw);err==nil{t.Fatal("invalid match accepted")}}
}
