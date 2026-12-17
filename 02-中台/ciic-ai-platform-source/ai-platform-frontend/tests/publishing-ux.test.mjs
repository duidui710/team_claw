import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';
async function module(name){const source=await fs.readFile(new URL('../src/'+name+'.ts',import.meta.url),'utf8');return import('data:text/javascript;base64,'+Buffer.from(ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText).toString('base64'))}
const {followOperation,abortableDelay,trialTargetFields,operationLabel,releaseProgress,retirementProgress,releaseSourceIssue}=await module('operation-tracking');
const {mergePageItems,pageParameters}=await module('paged-options');
test('accepted publish is followed through retry wait to terminal success without reissuing a command',async()=>{
 const states=['ACCEPTED','RETRY_WAIT','SUCCEEDED'],seen=[],reads=[];
 const controller=new AbortController();
 const final=await followOperation(async signal=>{reads.push(signal);return{operationId:'release-1',state:states.shift(),kind:'RELEASE'}},v=>seen.push(v.state),controller.signal,async()=>{});
 assert.deepEqual(seen,['ACCEPTED','RETRY_WAIT','SUCCEEDED']);assert.equal(reads.length,3);assert.ok(reads.every(s=>s===controller.signal));assert.equal(final.state,'SUCCEEDED');assert.equal(operationLabel(final),'发布已完成');
});
test('failed operation is terminal and does not trigger polling or mutation retries',async()=>{
 let reads=0,waits=0;const result=await followOperation(async()=>{reads++;return{operationId:'r',state:'FAILED',errorCode:'UPSTREAM_REJECTED'}},()=>{},new AbortController().signal,async()=>{waits++});
 assert.equal(result.errorCode,'UPSTREAM_REJECTED');assert.equal(reads,1);assert.equal(waits,0);
});
test('the first route and credential checks are shown as progress for an active release',()=>{
 const pending={operationId:'r',kind:'RELEASE',state:'RETRY_WAIT',attempts:1};
 const route={...pending,phase:'VERIFY_PREPARED',errorCode:'RELEASE_ROUTE_PENDING'};
 const cleanup={...pending,phase:'CLEANUP',errorCode:'PROBE_KEY_STILL_ACTIVE',attempts:2};
 assert.equal(releaseProgress(route).title,'正在准备接口检查');
 assert.equal(operationLabel(cleanup),'正在确认联调授权已撤销');
 assert.equal(releaseProgress({...pending,state:'EXECUTING',phase:'VERIFY'}).title,'正在验证正式接口');
});
test('upstream errors, a prolonged check, and a blocked release keep their diagnostics',()=>{
 const pending={operationId:'r',kind:'RELEASE',state:'RETRY_WAIT',phase:'VERIFY_PREPARED',attempts:1};
 for(const errorCode of ['PROBE_HTTP_401','PROBE_HTTP_404'])
  assert.equal(releaseProgress({...pending,errorCode}),undefined);
 const cleanup={...pending,phase:'CLEANUP',errorCode:'PROBE_KEY_STILL_ACTIVE'};
 assert.equal(releaseProgress({...cleanup,attempts:4}),undefined);
 assert.equal(releaseProgress({...cleanup,state:'BLOCKED'}),undefined);
 assert.equal(releaseProgress({...cleanup,phase:'VERIFY'}),undefined);
 assert.equal(releaseProgress({...pending,errorCode:'RELEASE_ROUTE_PENDING',attempts:4}),undefined);
});
test('an authorization recheck stays in progress until release actually stops',()=>{
 const checking={operationId:'r',kind:'RELEASE',phase:'VERIFY',errorCode:'AUTH_NOT_EFFECTIVE',attempts:5};
 for(const state of ['RETRY_WAIT','EXECUTING']){
  assert.equal(operationLabel({...checking,state}),'正在确认网关授权');
  assert.match(releaseProgress({...checking,state}).text,/复查未授权的请求/);
 }
 for(const state of ['FAILED','BLOCKED','SUCCEEDED'])assert.equal(releaseProgress({...checking,state}),undefined);
 assert.equal(releaseProgress({...checking,state:'RETRY_WAIT',phase:'VERIFY_PREPARED'}),undefined);
});
test('temporary gateway configuration read failure explains waiting before the release switches',()=>{
 const reading={operationId:'r',kind:'RELEASE',phase:'PREPARE',errorCode:'NATIVE_UNAVAILABLE',attempts:8};
 for(const state of ['RETRY_WAIT','EXECUTING']){
  assert.equal(operationLabel({...reading,state}),'正在重试读取网关配置');
  assert.match(releaseProgress({...reading,state}).text,/尚未切换版本。系统会自动重试，不用重新提交/);
 }
 for(const state of ['FAILED','BLOCKED','SUCCEEDED','CANCELLED'])assert.equal(releaseProgress({...reading,state}),undefined);
 assert.equal(releaseProgress({...reading,state:'RETRY_WAIT',phase:'VERIFY'}),undefined);
 assert.equal(releaseProgress({...reading,state:'RETRY_WAIT',kind:'UNPUBLISH'}),undefined);
});
test('navigation abort prevents a late response from updating the new view',async()=>{
 const controller=new AbortController();let resolve,updates=0;
 const pending=followOperation(()=>new Promise(r=>resolve=r),()=>updates++,controller.signal,async()=>{});
 controller.abort();resolve({operationId:'old',state:'SUCCEEDED'});await assert.rejects(pending,{name:'AbortError'});assert.equal(updates,0);
});
test('transport error stops status tracking without replay and can be explicitly resumed',async()=>{
 let reads=0;await assert.rejects(followOperation(async()=>{reads++;throw Error('connection lost')},()=>{},new AbortController().signal,async()=>{}),/connection lost/);assert.equal(reads,1);
});
test('abort cancels a scheduled poll immediately',async()=>{
 const controller=new AbortController(),pending=abortableDelay(1500,controller.signal);controller.abort();await assert.rejects(pending,{name:'AbortError'});
});
test('current trial target prefill reads the immutable configuration and clears absent model',()=>{
 assert.deepEqual(trialTargetFields({configuration:{upstreamId:'selected-after-page-1',upstreamPath:'/ocr',upstreamModel:'m'},revisionId:'r'}),{upstream:'selected-after-page-1',path:'/ocr',model:'m'});
 assert.deepEqual(trialTargetFields({configuration:{upstreamId:'http',upstreamPath:'/echo'}}),{upstream:'http',path:'/echo',model:''});
});
test('candidate paging retains selections after item100 and updates duplicate metadata',()=>{
 const page=n=>Array.from({length:50},(_,i)=>({upstreamId:'u'+(n*50+i),name:'service'+(n*50+i)}));
 let rows=mergePageItems(page(0),page(1),v=>v.upstreamId);rows=mergePageItems(rows,page(2),v=>v.upstreamId);rows=mergePageItems(rows,[{upstreamId:'u120',name:'updated'}],v=>v.upstreamId);
 assert.equal(rows.length,150);assert.equal(rows.find(v=>v.upstreamId==='u120').name,'updated');
 const params=new URLSearchParams(pageParameters(' OCR 模型 ','opaque+cursor/='));assert.equal(params.get('q'),'OCR 模型');assert.equal(params.get('cursor'),'opaque+cursor/=');assert.equal(params.get('limit'),'50');assert.equal(new URLSearchParams(pageParameters('')).has('q'),false);
});


test('linked source conflict explains the difference and the recovery path',()=>{
 assert.match(releaseSourceIssue('UPSTREAM_SOURCE_CHANGED'),/Higress.*已被修改.*上游服务资源.*重新关联/);
 assert.match(releaseSourceIssue('UPSTREAM_SOURCE_RECREATED'),/同名不代表是原资源/);
 assert.equal(releaseSourceIssue('NATIVE_PERMISSION_DENIED'),undefined);
});


test('retirement shows progress, not completion, until gateway checks finish',()=>{
 const attempt={operationId:'offline',kind:'UNPUBLISH',phase:'VERIFY_RETIRED',state:'RETRY_WAIT',errorCode:'REST_MCP_RETIREMENT_PENDING'};
 assert.equal(operationLabel(attempt),'正在确认入口已关闭');
 assert.match(retirementProgress(attempt).text,/不用重新提交/);
 assert.equal(retirementProgress({...attempt,state:'BLOCKED'}),undefined);
 assert.equal(retirementProgress({...attempt,errorCode:'NATIVE_DRIFT'}),undefined);
 assert.equal(operationLabel({...attempt,state:'SUCCEEDED'}),'下架已完成');
});
