// Route-scoped adapter: maintained JSON Schema library, early header stop,
// bounded body collection and no logging of input, headers or validation values.
package main

import (
 "bytes"
 "encoding/json"
 "fmt"
 "io"
 "github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
 "github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
 "github.com/higress-group/wasm-go/pkg/wrapper"
 "github.com/santhosh-tekuri/jsonschema"
 "github.com/santhosh-tekuri/jsonschema/loader"
 "github.com/tidwall/gjson"
)

type config struct {
 Body,Header *jsonschema.Schema
 MaxBytes uint32
}
func compile(raw gjson.Result,name string)(*jsonschema.Schema,error){
 if !raw.Exists(){return nil,nil}
 if !raw.IsObject()||len(raw.Raw)>32768{return nil,fmt.Errorf("invalid schema")}
 compiler:=jsonschema.NewCompiler();compiler.Draft=jsonschema.Draft7
 if compiler.AddResource(name,bytes.NewReader([]byte(raw.Raw)))!=nil{return nil,fmt.Errorf("invalid schema")}
 schema,err:=compiler.Compile(name);if err!=nil{return nil,fmt.Errorf("invalid schema")};return schema,nil
}
func parseConfig(raw gjson.Result,out *config)error{
 if !raw.Get("body_schema").Exists()&&!raw.Get("header_schema").Exists(){return nil}
 n:=raw.Get("max_request_bytes");limit:=int64(1048576)
 if n.Exists(){if n.Type!=gjson.Number||n.Float()!=float64(n.Int()){return fmt.Errorf("invalid request bound")};limit=n.Int()}
 if limit<1024||limit>16777216{return fmt.Errorf("invalid request bound")}
 body,err:=compile(raw.Get("body_schema"),"body");if err!=nil{return err}
 header,err:=compile(raw.Get("header_schema"),"header");if err!=nil{return err}
 *out=config{Body:body,Header:header,MaxBytes:uint32(limit)};return nil
}
func main(){}
func init(){loader.Load=func(string)(io.ReadCloser,error){return nil,fmt.Errorf("external schema loading disabled")};wrapper.SetCtx("platform-request-validation",wrapper.ParseConfig(parseConfig),wrapper.ProcessRequestHeaders(requestHeaders),wrapper.ProcessRequestBody(requestBody))}
func reject(){_ = proxywasm.SendHttpResponseWithDetail(422,"platform.request-validation.failed",[][2]string{{"content-type","application/json"},{"cache-control","no-store"}},[]byte(`{"error":{"code":"REQUEST_VALIDATION_FAILED"}}`),-1)}
func requestHeaders(ctx wrapper.HttpContext,c config)types.Action{
 headerRejected:=false
 if c.Header!=nil{
  headers,err:=proxywasm.GetHttpRequestHeaders()
  if err!=nil{headerRejected=true}else{
   values:=map[string]string{};for _,h:=range headers{values[h[0]]=h[1]}
   data,err:=json.Marshal(values);headerRejected=err!=nil||c.Header.Validate(bytes.NewReader(data))!=nil
  }
 }
 if c.Body==nil{
  if headerRejected{reject();return types.HeaderStopIteration}
  ctx.DontReadRequestBody();return types.ActionContinue
 }
 if !ctx.HasRequestBody()||ctx.IsBinaryRequestBody(){reject();return types.HeaderStopIteration}
 // This policy already requires bounded body collection. Delay header rejection
 // until that body is received so the existing recorder can retain the original.
 ctx.SetContext("headerRejected",headerRejected)
 ctx.SetRequestBodyBufferLimit(c.MaxBytes)
 return types.HeaderStopIteration
}
func requestBody(ctx wrapper.HttpContext,c config,body []byte)types.Action{
 if c.Body==nil{return types.ActionContinue}
 if ctx.GetContext("headerRejected")==true||!validBody(c,body){reject();return types.ActionPause}
 return types.ActionContinue
}

func validBody(c config,body []byte)bool{return c.Body==nil||(len(body)<=int(c.MaxBytes)&&json.Valid(body)&&c.Body.Validate(bytes.NewReader(body))==nil)}
