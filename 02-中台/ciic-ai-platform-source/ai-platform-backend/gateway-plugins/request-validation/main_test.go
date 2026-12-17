package main
import("testing";"github.com/tidwall/gjson")
const schema=`{"body_schema":{"type":"object","required":["file","fileType"],"properties":{"file":{"type":"string","minLength":4},"fileType":{"type":"integer","enum":[0,1]}},"additionalProperties":false},"max_request_bytes":1048576}`
func TestLibraryValidatesEveryDeclaredBodyRuleAndMalformedInput(t *testing.T){
 var c config;if parseConfig(gjson.Parse(schema),&c)!=nil||c.Body==nil{t.Fatal("schema did not compile")}
 for _,raw:=range []string{`{"fileType":0}`,`{"file":12,"fileType":0}`,`{"file":"YWJj","fileType":2}`,`{"file":"A","fileType":0}`,`{"file":"YWJj","fileType":0,"extra":true}`,`not-json`,`[]`,`null`,`{"file":"YWJj","fileType":0} {}`} {if validBody(c,[]byte(raw)){t.Fatal("invalid request accepted")}}
 if !validBody(c,[]byte(`{"file":"YWJj","fileType":0}`)){t.Fatal("valid body rejected")}
}
func TestConfigurationBoundsInvalidSchemaAndDisabledDefault(t *testing.T){
 for _,raw:=range []string{`{"body_schema":{"type":"not-a-type"}}`,`{"body_schema":{"$ref":"https://example.invalid/schema"}}`,`{"body_schema":{"type":"object"},"max_request_bytes":1023}`,`{"body_schema":{"type":"object"},"max_request_bytes":16777217}`,`{"body_schema":{"type":"object"},"max_request_bytes":1024.5}`} {var c config;if parseConfig(gjson.Parse(raw),&c)==nil{t.Fatal("invalid config accepted")}}
 var c config;if parseConfig(gjson.Parse(`{}`),&c)!=nil||c.Body!=nil||c.Header!=nil||c.MaxBytes!=0{t.Fatal("default activated")}
}
