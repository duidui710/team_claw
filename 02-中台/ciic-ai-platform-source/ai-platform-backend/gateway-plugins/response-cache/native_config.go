package main
import("encoding/json";"errors")
// One owned plugin instance has one route policy. Direct configurations remain supported.
func parseConfiguration(raw []byte)(config,error){
 var root map[string]json.RawMessage
 if err:=json.Unmarshal(raw,&root);err!=nil{return config{},err}
 data,scoped:=root["_rules_"];if !scoped{var c config;err:=json.Unmarshal(raw,&c);return c,err}
 var rules []json.RawMessage
 if json.Unmarshal(data,&rules)!=nil||len(rules)!=1{return config{},errors.New("ambiguous cache scope")}
 var rule map[string]json.RawMessage;var routes []string;var c config
 if json.Unmarshal(rules[0],&rule)!=nil||json.Unmarshal(rule["_match_route_"],&routes)!=nil||len(routes)<1||len(routes)>17||json.Unmarshal(rules[0],&c)!=nil||!c.valid(){return config{},errors.New("invalid cache rule")}
 seen:=map[string]bool{};for _,name:=range routes{if name==""||len(name)>256||seen[name]{return config{},errors.New("invalid cache match")};seen[name]=true}
 return c,nil
}
