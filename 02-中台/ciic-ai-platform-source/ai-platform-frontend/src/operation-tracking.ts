export type Operation = {operationId:string;state:string;kind?:string;phase?:string;attempts?:number;errorCode?:string};
export const operationTerminal=(state:string)=>['SUCCEEDED','FAILED','CANCELLED','BLOCKED'].includes(state);
const releaseStages:Record<string,{title:string;text:string}>={
 VERIFY_PREPARED:{title:'正在准备接口检查',text:'发布配置生效后，系统会自动检查上游接口。'},
 VERIFY:{title:'正在验证正式接口',text:'正在检查新版本的调用与授权。'},
 CLEANUP:{title:'正在确认联调授权已撤销',text:'确认后，新版本会自动在市场上线。'},
};
const sourceConflicts: Record<string,string> = {
 UPSTREAM_SOURCE_CHANGED:'Higress 中的服务来源已被修改。',
 UPSTREAM_SOURCE_MISSING:'Higress 中已找不到原来关联的服务来源。',
 UPSTREAM_SOURCE_RECREATED:'原生来源的所属资源已被重建，同名不代表是原资源。',
 UPSTREAM_SOURCE_TARGET_CHANGED:'当前网关和原来的服务来源不属于同一个目标。',
 UPSTREAM_SOURCE_UNVERIFIED:'服务来源的旧关联尚未核对。',
};
export function releaseSourceIssue(code: string): string | undefined {
 const reason = sourceConflicts[code];
 return typeof reason === 'string' ? reason+'请在市场的「上游服务资源」核对后重新关联，或选择其他上游再发布。' : undefined;
}
export function isWaitingForGatewayConfig(value?:Operation){
 return value?.kind==='RELEASE' && ['EXECUTING','RETRY_WAIT'].includes(value.state)
  && value.phase==='PREPARE' && value.errorCode==='NATIVE_UNAVAILABLE';
}
export function releaseProgress(value?:Operation){
 if(value?.kind!=='RELEASE'||!['EXECUTING','RETRY_WAIT'].includes(value.state))return;
 if(isWaitingForGatewayConfig(value))return {title:'正在重试读取网关配置',text:'本次发布尚未切换版本。系统会自动重试，不用重新提交。'};
 const stage=releaseStages[value.phase||''];
 if(!value.errorCode)return stage;
 if(value.phase==='VERIFY'&&value.errorCode==='AUTH_NOT_EFFECTIVE'){
  return {title:'正在确认网关授权',text:'系统正在复查未授权的请求是否会被拦截，确认后继续发布。'};
 }
 if(value.attempts===undefined||value.attempts>3)return;
 if(value.errorCode==='RELEASE_ROUTE_PENDING'&&['VERIFY_PREPARED','VERIFY'].includes(value.phase||''))return stage;
 if(value.errorCode==='PROBE_KEY_STILL_ACTIVE'&&value.phase==='CLEANUP')return stage;
}
export function retirementProgress(value?:Operation){
 if(value?.kind!=='UNPUBLISH'||value.phase!=='VERIFY_RETIRED'||!['EXECUTING','RETRY_WAIT'].includes(value.state))return;
 if(value.errorCode&&value.errorCode!=='REST_MCP_RETIREMENT_PENDING')return;
 return {title:'正在确认入口已关闭',text:'系统正在逐个确认网关不再接收正式调用和试用请求。确认后会自动完成下架，不用重新提交。'};
}
export function operationLabel(value:Operation){
 const kind:Record<string,string>={RELEASE:'发布',PUBLISH:'发布',UNPUBLISH:'下架',TRIAL_PREPARE:'试用准备'};
 const title=kind[value.kind||'']||'配置变更';
 if(value.state==='SUCCEEDED')return title+'已完成';
 if(['FAILED','BLOCKED'].includes(value.state))return title+'未完成，请查看原因后处理';
 if(value.state==='CANCELLED')return title+'已取消';
 const progress=releaseProgress(value)||retirementProgress(value);
 if(progress)return progress.title;
 if(value.state==='RETRY_WAIT')return title+'正在等待后端重试';
 return title+'处理中，结果会自动更新';
}
export function abortableDelay(ms:number,signal:AbortSignal){return new Promise<void>((resolve,reject)=>{
 if(signal.aborted){reject(new DOMException('已停止跟踪','AbortError'));return}
 const abort=()=>{clearTimeout(timer);reject(new DOMException('已停止跟踪','AbortError'))};
 const timer=setTimeout(()=>{signal.removeEventListener('abort',abort);resolve()},ms);
 signal.addEventListener('abort',abort,{once:true});
})}
/** Only reads an accepted operation; never resubmits a mutation on failure. */
export async function followOperation<T extends Operation>(read:(signal:AbortSignal)=>Promise<T>,update:(value:T)=>void,signal:AbortSignal,wait=abortableDelay){
 while(!signal.aborted){
  const value=await read(signal);
  if(signal.aborted)throw new DOMException('已停止跟踪','AbortError');
  update(value);
  if(operationTerminal(value.state))return value;
  await wait(1500,signal);
 }
 throw new DOMException('已停止跟踪','AbortError');
}
export function trialTargetFields(target:any){const c=target?.configuration||{};return{upstream:String(c.upstreamId||''),path:String(c.upstreamPath||''),model:String(c.upstreamModel||'')}}
