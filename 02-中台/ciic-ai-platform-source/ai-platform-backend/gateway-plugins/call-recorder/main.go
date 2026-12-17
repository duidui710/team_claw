package main
import(
 "crypto/rand";"crypto/sha256";"encoding/base64";"encoding/hex";"fmt";"hash";"os";"strconv";"strings";"time"
 "github.com/higress-group/wasm-go/pkg/wrapper"
 logs "github.com/higress-group/wasm-go/pkg/log"
 "github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
 "github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
 "github.com/tidwall/gjson"
)
type config struct{key []byte;consumers map[string]string;interfaceID string;enabled bool}
type bodyCapture struct{owner *capture;id,location,media string;buffer []byte;digest hash.Hash;count int;size int64;json *jsonRedactor;sse *sseRedactor;finished,failed bool}
type capture struct{cfg config;base map[string]any;app string;request,response *bodyCapture;httpStatus int;responseComplete,failed bool;total int64}
func main(){}
func init(){wrapper.SetCtx("platform-call-recorder",wrapper.ParseConfigBy(parseConfig),wrapper.ProcessRequestHeadersBy(requestHeaders),wrapper.ProcessStreamingRequestBodyBy(requestBody),wrapper.ProcessResponseHeadersBy(responseHeaders),wrapper.ProcessStreamingResponseBodyBy(responseBody),wrapper.ProcessStreamDoneBy(streamDone))}
func parseConfig(j gjson.Result,c *config,_ logs.Log)error{
 c.interfaceID=j.Get("interface_id").String();c.consumers=map[string]string{};j.Get("consumers").ForEach(func(k,v gjson.Result)bool{c.consumers[k.String()]=v.String();return true})
 c.key,_=hex.DecodeString(os.Getenv("PLATFORM_CAPTURE_KEY"));c.enabled=len(c.key)==32&&c.interfaceID!="";return nil
}
func emit(s *capture,event map[string]any){frames,err:=encodeFrames(s.cfg.key,event);if err!=nil{s.failed=true;proxywasm.LogWarn("PLATFORM_CAPTURE_GAP|event_encoding_failed");return};for _,f:=range frames{proxywasm.LogWarn(f)}}
func(s *capture)event(kind,suffix string)map[string]any{e:=map[string]any{};for k,v:=range s.base{e[k]=v};e["type"]=kind;e["eventId"]=s.base["callId"].(string)+"-"+suffix;e["schemaVersion"]=3;if s.app!=""{e["applicationId"]=s.app};return e}
func(s *capture)resolve(){if s.app!=""{return};consumer,_:=proxywasm.GetHttpRequestHeader("x-mse-consumer");if app:=s.cfg.consumers[consumer];app!=""{s.app=app;emit(s,s.event("IDENTITY","identity"))}}
func requestHeaders(ctx wrapper.HttpContext,c config,_ logs.Log)types.Action{
 if !c.enabled{return types.ActionContinue};for _,header:=range []string{"x-mse-consumer","x-platform-app-id","x-platform-user-id","x-platform-consumer"}{_ =proxywasm.RemoveHttpRequestHeader(header)}
 id:=make([]byte,16);if _,err:=rand.Read(id);err!=nil{proxywasm.LogWarn("PLATFORM_CAPTURE_GAP|random_unavailable");return types.ActionContinue}
 s:=&capture{cfg:c,base:map[string]any{"callId":"call_"+hex.EncodeToString(id),"startedAt":time.Now().UTC().Truncate(time.Microsecond).Format(time.RFC3339Nano),"source":"FORMAL","interfaceId":c.interfaceID}}
 session,_:=proxywasm.GetHttpRequestHeader("x-platform-session-id");if len(session)>0&&len(session)<=128{s.base["sessionId"]=session};ctx.SetContext("platform.capture",s);emit(s,s.event("START","start"));media,_:=proxywasm.GetHttpRequestHeader("content-type");s.request=newBody(s,"request","REQUEST_CLIENT",media);return types.ActionContinue
}
func state(ctx wrapper.HttpContext)*capture{s,_:=ctx.GetContext("platform.capture").(*capture);return s}
func newBody(owner *capture,id,location,media string)*bodyCapture{
 media=strings.ToLower(strings.TrimSpace(strings.SplitN(media,";",2)[0]));b:=&bodyCapture{owner:owner,id:id,location:location,media:media,digest:sha256.New(),buffer:make([]byte,0,65536)}
 if media=="application/json"||strings.HasSuffix(media,"+json"){b.json=newRedactor(b.write)}else if media=="text/event-stream"{b.sse=&sseRedactor{emit:b.write}};return b
}
func(b *bodyCapture)write(data []byte){
 if b.failed{return};for len(data)>0{available:=65536-len(b.buffer);take:=len(data);if take>available{take=available};if b.owner.total+int64(take)>64*1024*1024||b.count>=1024{b.failed=true;b.owner.failed=true;return};b.buffer=append(b.buffer,data[:take]...);b.digest.Write(data[:take]);b.size+=int64(take);b.owner.total+=int64(take);data=data[take:];if len(b.buffer)==65536{b.flush()}}
}
func(b *bodyCapture)flush(){if len(b.buffer)==0{return};sum:=sha256.Sum256(b.buffer);e:=b.owner.event("BODY_PART",b.id+"-"+strconv.Itoa(b.count));e["part"]=map[string]any{"contentId":b.id,"kind":"BODY","location":b.location,"mediaType":b.media,"sequence":b.count,"dataBase64":base64.StdEncoding.EncodeToString(b.buffer),"sha256":hex.EncodeToString(sum[:]),"privacyApplied":true};emit(b.owner,e);b.count++;b.buffer=b.buffer[:0]}
func(b *bodyCapture)feed(data []byte,last bool){if b==nil||b.failed{return};var err error;if b.json!=nil{err=b.json.feed(data)}else if b.sse!=nil{err=b.sse.feed(data)}else if len(data)>0{err=fmt.Errorf("unsupported media")};if err!=nil{b.failed=true;b.owner.failed=true};if last{b.finish()}}
func(b *bodyCapture)finish(){if b==nil||b.finished{return};b.finished=true;var err error;if b.json!=nil{err=b.json.finish()}else if b.sse!=nil{err=b.sse.finish()};if err!=nil{b.failed=true;b.owner.failed=true};b.flush()}
func requestBody(ctx wrapper.HttpContext,_ config,data []byte,last bool,_ logs.Log)[]byte{if s:=state(ctx);s!=nil{s.resolve();s.request.feed(data,last)};return data}
func responseHeaders(ctx wrapper.HttpContext,_ config,_ logs.Log)types.Action{
 if s:=state(ctx);s!=nil{s.resolve();status,_:=proxywasm.GetHttpResponseHeader(":status");s.httpStatus,_=strconv.Atoi(status);media,_:=proxywasm.GetHttpResponseHeader("content-type");s.response=newBody(s,"response","RESPONSE_CLIENT",media);method,_:=proxywasm.GetHttpRequestHeader(":method");length,_:=proxywasm.GetHttpResponseHeader("content-length");s.responseComplete=method=="HEAD"||s.httpStatus==204||s.httpStatus==304||length=="0"};return types.ActionContinue
}
func responseBody(ctx wrapper.HttpContext,_ config,data []byte,last bool,_ logs.Log)[]byte{if s:=state(ctx);s!=nil{if s.response!=nil{s.response.feed(data,last)};if last{s.responseComplete=true}};return data}
func streamDone(ctx wrapper.HttpContext,_ config,_ logs.Log){
 s:=state(ctx);if s==nil{return};s.resolve();manifests:=[]map[string]any{}
 for _,b:=range []*bodyCapture{s.request,s.response}{if b==nil{continue};if !b.finished&&b.size>0{s.failed=true;b.finish()};if b.count>0{manifests=append(manifests,map[string]any{"contentId":b.id,"kind":"BODY","location":b.location,"mediaType":b.media,"chunkCount":b.count,"byteCount":b.size,"sha256":hex.EncodeToString(b.digest.Sum(nil))})}}
 status:="SUCCEEDED";if s.httpStatus==401||s.httpStatus==403{status="DENIED"}else if !s.responseComplete{status="INCOMPLETE"}else if s.httpStatus>=400{status="UPSTREAM_ERROR"};if s.app==""&&status!="DENIED"{status="INCOMPLETE"};details,_:=proxywasm.GetProperty([]string{"response","code_details"});if s.app!=""&&strings.Contains(string(details),"downstream_remote_disconnect"){status="CANCELLED"}
 captured:="COMPLETE";if s.failed||!s.responseComplete{captured="TRUNCATED"};if len(manifests)==0{captured="MISSING"};e:=s.event("FINAL","final");e["status"]=status;e["captureState"]=captured;if s.httpStatus>=100&&s.httpStatus<=599{e["httpStatus"]=s.httpStatus};if len(manifests)>0{e["partManifest"]=manifests};emit(s,e)
}
