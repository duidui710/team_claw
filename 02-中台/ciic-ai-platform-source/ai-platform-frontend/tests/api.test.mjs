import test from 'node:test';import assert from 'node:assert/strict';import fs from 'node:fs/promises';import ts from 'typescript';
async function client(){const src=await fs.readFile(new URL('../src/api.ts',import.meta.url),'utf8');const code=ts.transpileModule(src,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;return import('data:text/javascript;base64,'+Buffer.from(code).toString('base64')+'#'+Math.random())}
test('writes use same-origin Cookie/CSRF and version/idempotency without an application Bearer key',async()=>{const original=global.fetch,calls=[];try{global.fetch=async(url,init)=>{calls.push({url,init});return Response.json({data:url.endsWith('/csrf')?{headerName:'X-CSRF-TOKEN',token:'ephemeral-token'}:{accepted:true}})};const m=await client();assert.deepEqual(await m.api('/applications',{method:'POST',body:{name:'用户应用'},version:3,idem:'command-1'}),{accepted:true});assert.equal(calls.length,2);assert.equal(calls[1].init.credentials,'same-origin');assert.equal(calls[1].init.headers['X-CSRF-TOKEN'],'ephemeral-token');assert.equal(calls[1].init.headers['If-Match'],'3');assert.equal(calls[1].init.headers['Idempotency-Key'],'command-1');assert.equal(calls[1].init.headers.Authorization,undefined)}finally{global.fetch=original}});
test('failed mutations are not automatically replayed',async()=>{const original=global.fetch;let writes=0;try{global.fetch=async url=>url.endsWith('/csrf')?Response.json({data:{headerName:'X-CSRF',token:'t'}}):(writes++,Response.json({code:'UNAVAILABLE',message:'后台不可用'},{status:503}));const m=await client();await assert.rejects(()=>m.command('/capabilities/c/release',{impactAcknowledgement:true},4),e=>e.status===503&&e.code==='UNAVAILABLE');assert.equal(writes,1)}finally{global.fetch=original}});
test('session expiry clears identity through the session-lost hook',async()=>{const original=global.fetch;try{global.fetch=async()=>Response.json({code:'UNAUTHENTICATED'},{status:401});const m=await client();let lost=false;m.onSessionLost(()=>lost=true);await assert.rejects(()=>m.api('/calls/page'));assert.equal(lost,true)}finally{global.fetch=original}});
test('trial transport sends only internal Cookie/CSRF, explicit effect acknowledgment and linked MCP call',async()=>{const original=global.fetch,calls=[];try{global.fetch=async(url,init)=>{calls.push({url,init});return url.endsWith('/csrf')?Response.json({data:{headerName:'X-CSRF',token:'t'}}):new Response('data: [DONE]\n\n',{status:200})};const m=await client(),controller=new AbortController();await m.invokeTrial('permit-1','{}',controller.signal,true,'call-1','2024-11-05');assert.equal(calls[1].init.headers['X-Trial-Effect-Acknowledged'],'true');assert.equal(calls[1].init.headers.Authorization,undefined);assert.equal(calls[1].init.signal,controller.signal);assert.match(calls[1].url,/mcpPreviousCallId=call-1/)}finally{global.fetch=original}});

test('upstream trial 401 retains a valid management session without replaying the trial',async()=>{const original=global.fetch;let lost=0,invokes=0;try{global.fetch=async url=>url.endsWith('/csrf')?Response.json({data:{headerName:'X-CSRF',token:'t'}}):url.endsWith('/me')?Response.json({data:{userId:'u'}}):(invokes++,new Response('upstream denied',{status:401}));const m=await client();m.onSessionLost(()=>lost++);const r=await m.invokeTrial('permit','{}',new AbortController().signal,false);assert.equal(r.status,401);assert.equal(lost,0);assert.equal(invokes,1)}finally{global.fetch=original}});
test('trial 401 still clears an actually expired management session',async()=>{const original=global.fetch;let lost=0;try{global.fetch=async url=>url.endsWith('/csrf')?Response.json({data:{headerName:'X-CSRF',token:'t'}}):Response.json({code:'UNAUTHENTICATED'},{status:401});const m=await client();m.onSessionLost(()=>lost++);await m.invokeTrial('permit','{}',new AbortController().signal,false);assert.equal(lost,1)}finally{global.fetch=original}});

test('legacy console meta cannot change the market API for management, CSRF or streaming trials',async()=>{const original=global.fetch,doc=global.document,calls=[];try{global.document={querySelector:()=>({getAttribute:()=>'/platform-ui/api/v1'})};global.fetch=async(url,init)=>{calls.push({url,init});return url.endsWith('/csrf')?Response.json({data:{headerName:'X-CSRF-TOKEN',token:'t'}}):Response.json({data:{ok:true}})};const m=await client();await m.command('/applications',{});await m.invokeTrial('p','{}',new AbortController().signal,false);assert.equal(calls.length,4);assert.ok(calls.every(x=>x.url.startsWith('/api/v1/')))}finally{global.fetch=original;if(doc===undefined)delete global.document;else global.document=doc}});
test('untrusted API meta values cannot redirect credentials off origin',async()=>{const doc=global.document;try{global.document={querySelector:()=>({getAttribute:()=> 'https://untrusted.invalid/api/v1'})};assert.equal((await client()).apiRoot(),'/api/v1')}finally{if(doc===undefined)delete global.document;else global.document=doc}});

test('busy direct configuration save explains rejection without promising an automatic retry',async()=>{const m=await client();assert.equal(m.errorMessage(new m.ApiError(503,'NATIVE_WRITER_BUSY','共享网关配置正在更新，后台将重试')),'平台正在处理另一项配置变更，本次未提交，请稍后重试。');assert.equal(m.errorMessage(new m.ApiError(409,'VERSION_CONFLICT','请刷新')),'请刷新')});
test('every new write and trial obtains a fresh session token without replaying the mutation',async()=>{
 const original=global.fetch,calls=[];let session=1;
 try{global.fetch=async(url,init)=>{calls.push({url,init});if(url.endsWith('/csrf'))return Response.json({data:{headerName:'X-CSRF',token:'session-'+session}});return Response.json({data:{ok:true}})};
  const m=await client();await m.command('/capabilities/first',{});session=2;await m.command('/capabilities/second',{});session=3;await m.invokeTrial('permit','{}',new AbortController().signal,false);
  const writes=calls.filter(c=>!c.url.endsWith('/csrf'));assert.equal(writes.length,3);assert.deepEqual(writes.map(x=>x.init.headers['X-CSRF']),['session-1','session-2','session-3']);
 }finally{global.fetch=original}
});
test('a rejected write is not automatically retried, including a session rejection',async()=>{
 const original=global.fetch;let writes=0;
 try{global.fetch=async url=>url.endsWith('/csrf')?Response.json({data:{headerName:'X-CSRF',token:'new'}}):(writes++,Response.json({code:'FORBIDDEN'},{status:403}));const m=await client();await assert.rejects(()=>m.command('/capabilities/c/release',{}),e=>e.status===403);assert.equal(writes,1)}finally{global.fetch=original}
});

test('native lookup wording keeps Higress distinct from the Market while consumer wording is unchanged',async()=>{const m=await client();const hint=new m.ApiError(409,'NATIVE_AI_ROUTE_INCOMPLETE','请在原版 Higress 核对网关配置');assert.equal(m.nativeErrorMessage(hint),'请在原版 Higress 核对网关配置');assert.equal(m.errorMessage(hint),'请在原版 平台服务 核对平台服务配置');assert.equal(m.nativeErrorMessage(new m.ApiError(409,'NATIVE_WRITER_BUSY','raw')),m.errorMessage(new m.ApiError(409,'NATIVE_WRITER_BUSY','raw')))});

test('canceling a write while obtaining CSRF never sends the mutation',async()=>{
 const original=global.fetch,controller=new AbortController();let csrfStarted,writes=0;
 const started=new Promise(resolve=>{csrfStarted=resolve});
 try{
  global.fetch=async(url,init)=>{
   if(!url.endsWith('/csrf')){writes++;return Response.json({data:{}})}
   return new Promise((_,reject)=>{init.signal.addEventListener('abort',()=>reject(init.signal.reason),{once:true});csrfStarted()});
  };
  const m=await client();
  const request=m.api('/trial-permissions',{method:'POST',body:{},idem:'fixture',signal:controller.signal});
  const rejected=assert.rejects(request,{name:'AbortError'});
  await Promise.race([started,rejected]);controller.abort();await rejected;assert.equal(writes,0);
 }finally{global.fetch=original}
});

test('a request timeout still applies when navigation supplies a cancellation signal',async()=>{
 const original=global.fetch, originalTimeout=AbortSignal.timeout;
 const caller=new AbortController(), deadline=new AbortController();
 try{
  AbortSignal.timeout=()=>deadline.signal;
  global.fetch=async(_url,{signal})=>new Promise((_,reject)=>{
   signal.addEventListener('abort',()=>reject(signal.reason),{once:true});
   deadline.abort(new DOMException('deadline','TimeoutError'));
  });
  const m=await client();
  await assert.rejects(m.api('/capabilities/c',{signal:caller.signal}),{code:'REQUEST_TIMEOUT',message:'读取超时，请重试。'});
  assert.equal(caller.signal.aborted,false);
 }finally{global.fetch=original;AbortSignal.timeout=originalTimeout}
});

test('deadlines and navigation cancellation still apply while reading the response body',async()=>{
 const original=global.fetch, originalTimeout=AbortSignal.timeout;
 try{
  const m=await client();
  for(const expired of [true,false]){
   const caller=new AbortController(),deadline=new AbortController();
   AbortSignal.timeout=()=>deadline.signal;
   global.fetch=async(_url,{signal})=>({status:200,ok:true,json:()=>new Promise((_,reject)=>{
    signal.addEventListener('abort',()=>reject(new DOMException('body aborted','AbortError')),{once:true});
    if(expired)deadline.abort(new DOMException('deadline','TimeoutError'));
    else caller.abort();
   })});
   await assert.rejects(m.api('/capabilities/c',{signal:caller.signal}),expired?{code:'REQUEST_TIMEOUT'}:{name:'AbortError'});
  }
 }finally{global.fetch=original;AbortSignal.timeout=originalTimeout}
});

test('an unreadable success response is not treated as loaded data',async()=>{
 const original=global.fetch;
 try{
  global.fetch=async()=>new Response('not a JSON response');
  await assert.rejects((await client()).api('/capabilities/c'),{code:'INVALID_RESPONSE'});
 }finally{global.fetch=original}
});
