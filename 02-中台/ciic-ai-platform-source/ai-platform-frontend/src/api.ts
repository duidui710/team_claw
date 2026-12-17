export class ApiError extends Error { constructor(public status:number, public code:string, message:string){super(message)} }
export function apiRoot(){return '/api/v1'}
let csrf:Record<string,string>={};
let lost:()=>void=()=>{};
export function onSessionLost(fn:()=>void){lost=fn}
export async function refreshCsrf(signal?:AbortSignal){const r=await fetch(apiRoot()+'/auth/csrf',{credentials:'same-origin',cache:'no-store',signal});if(!r.ok)throw new ApiError(r.status,'CSRF_UNAVAILABLE','无法准备安全会话，请检查后台服务。');const {data}=await r.json();csrf={[data.headerName]:data.token};}
export async function api<T=any>(path:string, options:{method?:string,body?:unknown,version?:number|string,idem?:string,signal?:AbortSignal,quietUnauthorized?:boolean}={}):Promise<T>{
 const method=options.method||'GET';
 const timeout=AbortSignal.timeout(30000);
 const signal=options.signal?AbortSignal.any([options.signal,timeout]):timeout;
 function transportError(e:unknown):never{
  const reason=signal.aborted?signal.reason:e;
  if(reason instanceof DOMException&&reason.name==='TimeoutError')throw new ApiError(0,'REQUEST_TIMEOUT',
   method==='GET'||method==='HEAD'?'读取超时，请重试。':'等待提交结果超时，请先刷新确认是否已保存。');
  if(signal.aborted||(reason instanceof DOMException&&reason.name==='AbortError'))throw reason;
  if(e instanceof ApiError)throw e;
  throw new ApiError(0,'NETWORK_UNAVAILABLE','无法连接后台服务，请检查网络后重试。');
 }
 let r:Response;
 try{
  signal.throwIfAborted();
  if(method!=='GET'&&method!=='HEAD')await refreshCsrf(signal);
  signal.throwIfAborted();
  const headers:Record<string,string>={Accept:'application/json',...(method==='GET'?{}:csrf)};
  if(options.body!==undefined)headers['Content-Type']='application/json';if(options.version!==undefined)headers['If-Match']=String(options.version);if(options.idem)headers['Idempotency-Key']=options.idem;
  r=await fetch(apiRoot()+path,{method,headers,credentials:'same-origin',cache:'no-store',body:options.body===undefined?undefined:JSON.stringify(options.body),signal});
  signal.throwIfAborted();
 }catch(e){return transportError(e)}
 if(r.status===204)return undefined as T;
 let value;
 try{
  value=await r.json();
  signal.throwIfAborted();
 }catch(e){
  if(signal.aborted||(e instanceof DOMException&&e.name==='AbortError'))transportError(e);
  if(r.ok)throw new ApiError(r.status,'INVALID_RESPONSE','后台返回了无法读取的数据，请重试。');
 }
 if(!r.ok){if(r.status===401&&!options.quietUnauthorized&&!path.startsWith('/auth/'))lost();const err=value?.error||value||{};throw new ApiError(r.status,err.code||'REQUEST_FAILED',err.message||(r.status===403?'当前账号无权执行此操作。':r.status===409?'资源已变化，请刷新后再操作。':r.status===404?'资源不存在或你已没有查看权限。':'操作未完成，请稍后重试。'))}return value?.data as T;
}
export function command<T=any>(path:string,body?:unknown,version?:number|string,method='POST'){return api<T>(path,{method,body,version,idem:crypto.randomUUID()})}
export function query(params:Record<string,unknown>){const q=new URLSearchParams();Object.entries(params).forEach(([k,v])=>{if(v!==undefined&&v!==null&&v!=='')q.set(k,String(v))});return q.toString()}
let gatewayEditingAvailability:Promise<any>|undefined;
export function gatewayEditingAvailable(kind:'route'|'source'='route'){const pending=gatewayEditingAvailability??=api('/platform/gateway').catch(()=>{gatewayEditingAvailability=undefined;return {}});return pending.then(value=>Boolean(kind==='source'?value.serviceSourceEditingAvailable:value.configurationEditingAvailable))}
export function productText(value:string){return value.replace(/Higress(?:原生)?(?:控制台)?/gi,'平台服务').replace(/原生控制台/g,'平台配置').replace(/原生网关/g,'平台服务').replace(/网关/g,'平台服务')}
function displayError(e:unknown,format:(value:string)=>string){
 if(e instanceof ApiError&&e.code==='NATIVE_WRITER_BUSY')return '平台正在处理另一项配置变更，本次未提交，请稍后重试。';
 return e instanceof Error?format(e.message):'操作未完成。';
}
export function errorMessage(e:unknown){return displayError(e,productText)}
// In the gateway workspace these are different systems, not interchangeable labels.
export function nativeErrorMessage(e:unknown){return displayError(e,value=>value)}
export interface Page<T=any>{items:T[];nextCursor:string|null;hasMore:boolean;limit:number}
function trialRequest(id:string,body:string,signal:AbortSignal,acknowledged:boolean|undefined,params:string,headers:Record<string,string>={},onRequestStart?:()=>void){
 return refreshCsrf().then(async()=>{
  if(!signal.aborted)onRequestStart?.();
  const response=await fetch(apiRoot()+'/trial-permissions/'+encodeURIComponent(id)+'/invoke'+(params?'?'+params:''),{
   method:'POST',credentials:'same-origin',headers:{...csrf,...headers,'Content-Type':'application/json',...(acknowledged===undefined?{}:{'X-Trial-Effect-Acknowledged':String(acknowledged)})},body,signal,
  });
  if(response.status===401){try{await api('/me')}catch{/* Only clear the management session if it expired. */}}
  return response;
 });
}
export function invokeTrial(id:string,body:string,signal:AbortSignal,acknowledged:boolean,previous?:string,protocol?:string,subscription?:{lastEventId?:string},onRequestStart?:()=>void){
 return trialRequest(id,body,signal,acknowledged,query({mcpPreviousCallId:previous,mcpProtocolVersion:protocol,mcpSubscription:subscription?true:undefined,mcpLastEventId:subscription?.lastEventId}),undefined,onRequestStart);
}
export function invokeModelTrial(id:string,body:string,signal:AbortSignal,sessionId:string,onRequestStart?:()=>void){
 return trialRequest(id,body,signal,undefined,'modelChat=true',{'X-Platform-Session-Id':sessionId},onRequestStart);
}
