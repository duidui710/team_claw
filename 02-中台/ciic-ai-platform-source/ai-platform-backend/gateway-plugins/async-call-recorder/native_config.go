package main
import("encoding/json";"errors")
// Scoped trial and native observers each use one explicit Higress route rule.
// Legacy global instances keep their existing configuration format.
func parseNativeConfiguration(raw []byte)(configuration,[]string,error){
 var root map[string]json.RawMessage
 if err:=json.Unmarshal(raw,&root);err!=nil{return configuration{},nil,err}
 data,scoped:=root["_rules_"];if !scoped {var c configuration;err:=json.Unmarshal(raw,&c);if len(c.NativeRoutes)>0{return configuration{},nil,errors.New("native routes require explicit route scope")};return c,nil,err}
 var rules []json.RawMessage
 if json.Unmarshal(data,&rules)!=nil||len(rules)!=1 {return configuration{},nil,errors.New("unsupported recorder scope")}
 var rule map[string]json.RawMessage;var routes []string;var cfg configuration
 if json.Unmarshal(rules[0],&rule)!=nil||json.Unmarshal(rule["_match_route_"],&routes)!=nil||len(routes)==0||len(routes)>8||json.Unmarshal(rules[0],&cfg)!=nil||!cfg.valid(){return configuration{},nil,errors.New("invalid recorder rule")}
 for _,name:=range routes {if name==""||len(name)>256{return configuration{},nil,errors.New("invalid trial route")}}
 if len(cfg.NativeRoutes)>0 {if len(cfg.NativeRoutes)!=len(routes){return configuration{},nil,errors.New("native route bindings do not match scope")};seen:=map[string]bool{};for _,name:=range routes{if _,ok:=cfg.NativeRoutes[name];!ok||seen[name]{return configuration{},nil,errors.New("native route bindings do not match scope")};seen[name]=true}} else if len(cfg.TrialContextKeys)==0{return configuration{},nil,errors.New("unsupported recorder rule")}
 return cfg,routes,nil
}
