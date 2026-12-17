// Route-scoped cumulative quota admission. Consumption is durable asynchronous platform work.
package main
import("bytes";"encoding/json";"errors";"strconv";"strings";"github.com/higress-group/proxy-wasm-go-sdk/proxywasm";"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types";"github.com/tidwall/resp";"github.com/higress-group/wasm-go/pkg/wrapper")
type config struct {Routes map[string]string `json:"routes"`; Consumers map[string]string `json:"consumers"`; RedisService string `json:"redis_service"`; RedisPort int64 `json:"redis_port"`; RedisPassword string `json:"redis_password"`; Timeout int64 `json:"timeout_ms"`;redis *redisClient}
func(c config) valid()bool {if len(c.Routes)!=1||len(c.Consumers)>1000||c.RedisService!="platform-governance-redis"||c.RedisPort<1||c.RedisPort>65535||c.Timeout<1||c.Timeout>100{return false};for p,prefix:=range c.Routes{if !strings.HasPrefix(p,"/")||len(p)>256||strings.ContainsAny(p,"?*#%\\")||strings.Contains(p,"..")||!strings.HasPrefix(prefix,"platform-quota:{")||len(prefix)>128{return false}};for k,v:=range c.Consumers{if k==""||len(k)>128||v==""||len(v)>64{return false}};return true}
// Redis error/corrupt data is UNKNOWN and fail-open; a genuine missing balance is unallocated.
func decision(v resp.Value)string {if v.Error()!=nil{return "UNAVAILABLE"};if v.IsNull(){return "UNALLOCATED"};n,err:=strconv.ParseInt(v.String(),10,64);if err!=nil{return "UNAVAILABLE"};if n<=0{return "EXHAUSTED"};return "ALLOW"}
func parse(raw []byte)(config,error){var fields map[string]json.RawMessage;if len(raw)>1048576||json.Unmarshal(raw,&fields)!=nil{return config{},errors.New("invalid quota config")};data:=raw;if rules,ok:=fields["_rules_"];ok{var r []json.RawMessage;if json.Unmarshal(rules,&r)!=nil||len(r)!=1{return config{},errors.New("ambiguous quota scope")};var fields map[string]json.RawMessage;var names []string;if json.Unmarshal(r[0],&fields)!=nil||json.Unmarshal(fields["_match_route_"],&names)!=nil||len(names)<1||len(names)>17{return config{},errors.New("invalid quota scope")};seen:=map[string]bool{};for _,n:=range names{if n==""||seen[n]{return config{},errors.New("invalid quota route")};seen[n]=true};data=r[0]};var c config;if json.Unmarshal(data,&c)!=nil{return c,errors.New("invalid quota config")};if len(c.Routes)==0&&len(c.Consumers)==0&&c.RedisService==""{return c,nil};if !c.valid(){return c,errors.New("invalid quota policy")};return c,nil}
// Direct host calls avoid the wrapper debug logger that includes Redis payloads.
type redisClient struct {
	cluster, password string
	timeout           uint32
	ready             bool
}

func (r *redisClient) init() error {
	err := proxywasm.RedisInit(r.cluster+"?buffer_flush_timeout=0&max_buffer_size_before_flush=0", "", r.password, r.timeout)
	r.ready = err == nil
	return err
}
func (r *redisClient) Ready() bool {
	if !r.ready {
		_ = r.init()
	}
	return r.ready
}
func (r *redisClient) call(args []string, callback func(resp.Value)) error {
	if !r.Ready() {
		return errors.New("cache unavailable")
	}
	var buf bytes.Buffer
	values := make([]resp.Value, len(args))
	for i, arg := range args {
		values[i] = resp.StringValue(arg)
	}
	if resp.NewWriter(&buf).WriteArray(values) != nil {
		return errors.New("cache command rejected")
	}
	_, err := proxywasm.DispatchRedisCall(r.cluster, buf.Bytes(), func(status, size int) {
		if status != 0 || size > 4096 {
			callback(resp.ErrorValue(errors.New("cache unavailable")))
			return
		}
		raw, err := proxywasm.GetRedisCallResponse(0, size)
		if err != nil {
			callback(resp.ErrorValue(errors.New("cache unavailable")))
			return
		}
		value, _, err := resp.NewReader(bytes.NewReader(raw)).ReadValue()
		if err != nil {
			callback(resp.ErrorValue(errors.New("cache invalid")))
			return
		}
		if value.Error() != nil && strings.Contains(value.Error().Error(), "NOAUTH") {
			r.ready = false
		}
		callback(value)
	})
	return err
}
func (r *redisClient) Get(key string, callback func(resp.Value)) error {
	return r.call([]string{"GET", key}, callback)
}
func (r *redisClient) SetEx(key, value string, ttl int, callback func(resp.Value)) error {
	return r.call([]string{"SETEX", key, strconv.Itoa(ttl), value}, callback)
}



func main(){}
func init(){wrapper.SetCtx("platform-token-quota",wrapper.ParseRawConfig(parseNative),wrapper.ProcessRequestHeaders(requestHeaders),wrapper.ProcessResponseHeaders(responseHeaders))}
// Let the maintained SDK match trusted native ingress rules, not rewritten client paths.
func parseNative(raw []byte,out *config)error{c,err:=parse(raw);if err!=nil{return err};if len(c.Routes)>0{c.redis=&redisClient{cluster:"outbound|"+strconv.FormatInt(c.RedisPort,10)+"||"+c.RedisService+".dns",password:c.RedisPassword,timeout:uint32(c.Timeout)};_ = c.redis.init()};*out=c;return nil}
func requestHeaders(ctx wrapper.HttpContext,c config)types.Action{if c.redis==nil{return types.ActionContinue};consumer,_:=proxywasm.GetHttpRequestHeader("x-mse-consumer");app,known:=c.Consumers[consumer];if !known{return types.ActionContinue};ctx.DisableReroute();ctx.DontReadRequestBody();prefix:="";for _,v:=range c.Routes{prefix=v};err:=c.redis.Get(prefix+app,func(v resp.Value){d:=decision(v);if d=="EXHAUSTED"||d=="UNALLOCATED"{_ = proxywasm.SendHttpResponseWithDetail(429,"platform.token-quota.exhausted",[][2]string{{"content-type","application/json"},{"cache-control","no-store"}},[]byte(`{"code":"TOKEN_QUOTA_EXHAUSTED"}`),-1);return};ctx.SetContext("quotaDegraded",d=="UNAVAILABLE");_ = proxywasm.ResumeHttpRequest()});if err!=nil{ctx.SetContext("quotaDegraded",true);return types.ActionContinue};return types.HeaderStopAllIterationAndWatermark}
func responseHeaders(ctx wrapper.HttpContext,_ config)types.Action{ctx.DontReadResponseBody();_ = proxywasm.RemoveHttpResponseHeader("x-platform-quota-state");if ctx.GetContext("quotaDegraded")==true{_ = proxywasm.AddHttpResponseHeader("x-platform-quota-state","UNAVAILABLE")};return types.ActionContinue}
