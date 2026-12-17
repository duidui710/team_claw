import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';

const source=await fs.readFile(new URL('../src/refresh-on-return.ts',import.meta.url),'utf8');
const compiled=ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;
const {refreshOnReturn}=await import('data:text/javascript;base64,'+Buffer.from(compiled).toString('base64'));

test('refreshes a visible directory once, preserves an active form, and removes listeners',async()=>{
 const page=new EventTarget(),win=new EventTarget();page.visibilityState='visible';let allowed=true,calls=0,finish;
 const detach=refreshOnReturn(page,win,()=>{calls++;return new Promise(resolve=>finish=resolve)},()=>allowed);
 win.dispatchEvent(new Event('focus'));page.dispatchEvent(new Event('visibilitychange'));await Promise.resolve();
 assert.equal(calls,1);finish();await new Promise(resolve=>setImmediate(resolve));
 page.visibilityState='hidden';win.dispatchEvent(new Event('focus'));await Promise.resolve();assert.equal(calls,1);
 page.visibilityState='visible';allowed=false;page.dispatchEvent(new Event('visibilitychange'));await Promise.resolve();assert.equal(calls,1);
 allowed=true;page.dispatchEvent(new Event('visibilitychange'));await Promise.resolve();assert.equal(calls,2);
 finish();await new Promise(resolve=>setImmediate(resolve));detach();win.dispatchEvent(new Event('focus'));await Promise.resolve();assert.equal(calls,2);
});
test('a queued refresh does not run after the page is closed',async()=>{
 const page=new EventTarget(),win=new EventTarget();page.visibilityState='visible';let calls=0;
 const detach=refreshOnReturn(page,win,async()=>{calls++},()=>true);
 win.dispatchEvent(new Event('focus'));detach();await Promise.resolve();assert.equal(calls,0);
});
