// Independent bounded outbound text masking. No response callbacks or external calls.
package main
import (
 "bytes"
 "encoding/json"
 "fmt"
 "regexp"
 "strings"
 "github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
 "github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
 "github.com/higress-group/wasm-go/pkg/wrapper"
 "github.com/tidwall/gjson"
)
type rule struct{ Pattern string `json:"pattern"`; Replacement string `json:"replacement"`; compiled *regexp.Regexp }
type config struct{ Replacements []rule `json:"replacements"`; DenyWords []string `json:"deny_words"`; MaxBytes uint32 `json:"max_request_bytes"` }
func parseConfig(raw gjson.Result,c *config)error{
 if !raw.Get("replacements").Exists()&&!raw.Get("deny_words").Exists(){return nil}
 if json.Unmarshal([]byte(raw.Raw),c)!=nil{return fmt.Errorf("invalid masking config")}
 if c.MaxBytes<1024||c.MaxBytes>16777216||len(c.Replacements)>16||len(c.DenyWords)>64||len(c.Replacements)+len(c.DenyWords)==0{return fmt.Errorf("invalid masking bounds")}
 for i:=range c.Replacements{
  r:=&c.Replacements[i];if len(r.Pattern)==0||len(r.Pattern)>256||len(r.Replacement)>128||strings.ContainsAny(r.Replacement,"\"\\$\n\r\t"){return fmt.Errorf("invalid masking rule")}
  p,e:=regexp.Compile(r.Pattern);if e!=nil{return fmt.Errorf("invalid masking expression")};r.compiled=p
 }
 for _,word:=range c.DenyWords{if len(word)==0||len(word)>512{return fmt.Errorf("invalid masking word")}}
 return nil
}
func transform(c config,body []byte)([]byte,string){
 if len(body)>int(c.MaxBytes){return nil,"MASKING_BODY_TOO_LARGE"}
 var root map[string]json.RawMessage
 if json.Unmarshal(body,&root)!=nil||root==nil{return nil,"MASKING_TEXT_REQUIRED"}
 var messages []map[string]json.RawMessage
 if json.Unmarshal(root["messages"],&messages)!=nil||len(messages)==0{return nil,"MASKING_TEXT_REQUIRED"}
 changed:=false
 for _,m:=range messages{
  for _,field:=range []string{"content","reasoning_content"}{
   value,exists:=m[field];if !exists{continue}
   var text string
   if json.Unmarshal(value,&text)!=nil||bytes.Equal(bytes.TrimSpace(value),[]byte("null")){return nil,"MASKING_TEXT_REQUIRED"}
   for _,word:=range c.DenyWords{if strings.Contains(text,word){return nil,"CONTENT_REJECTED"}}
   original:=text
   for _,r:=range c.Replacements{text=r.compiled.ReplaceAllStringFunc(text,func(string)string{return r.Replacement})}
   if text!=original{encoded,_:=json.Marshal(text);m[field]=encoded;changed=true}
  }
 }
 if !changed{return body,""}
 data,e:=json.Marshal(messages);if e!=nil{return nil,"MASKING_TEXT_REQUIRED"};root["messages"]=data
 data,e=json.Marshal(root);if e!=nil{return nil,"MASKING_TEXT_REQUIRED"};return data,""
}
func main(){}
func init(){wrapper.SetCtx("platform-request-masking",wrapper.ParseConfig(parseConfig),wrapper.ProcessRequestHeaders(headers),wrapper.ProcessRequestBody(request))}
func reject(code string){body,_:=json.Marshal(map[string]any{"error":map[string]string{"code":code}});_ =proxywasm.SendHttpResponseWithDetail(422,"platform.request-masking.rejected",[][2]string{{"content-type","application/json"},{"cache-control","no-store"}},body,-1)}
func headers(ctx wrapper.HttpContext,c config)types.Action{
 ctx.DontReadResponseBody()
 if c.MaxBytes==0{ctx.DontReadRequestBody();return types.ActionContinue}
 if !ctx.HasRequestBody()||ctx.IsBinaryRequestBody(){reject("MASKING_TEXT_REQUIRED");return types.HeaderStopIteration}
 ctx.SetRequestBodyBufferLimit(c.MaxBytes);return types.HeaderStopIteration
}
func request(ctx wrapper.HttpContext,c config,body []byte)types.Action{
 if c.MaxBytes==0{return types.ActionContinue}
 data,code:=transform(c,body);if code!=""{reject(code);return types.ActionPause}
 if !bytes.Equal(data,body){if proxywasm.ReplaceHttpRequestBody(data)!=nil{reject("MASKING_REWRITE_FAILED");return types.ActionPause};_ =proxywasm.RemoveHttpRequestHeader("content-length")}
 return types.ActionContinue
}
