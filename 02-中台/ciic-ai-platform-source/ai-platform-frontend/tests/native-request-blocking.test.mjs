import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';

const source=await fs.readFile(new URL('../src/nativeRequestBlocking.ts',import.meta.url),'utf8');
const code=ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;
const {readRequestBlocking,updateRequestBlocking,requestBlockingUpdateInput,exactUrlsNeedSubstring}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));

test('URL edits retain other live rules and do not split commas or mutate the original',()=>{
 const before={enabled:true,settings:{block_urls:['old'],block_headers:['sensitive'],block_bodies:['private'],future_option:{value:3}}};
 const fields=readRequestBlocking(before);fields.urls='/first?a=b,c\n/second';fields.status='451';
 const after=updateRequestBlocking(before,fields);
 assert.deepEqual(after.settings.block_urls,['/first?a=b,c','/second']);
 assert.deepEqual(after.settings.block_headers,['sensitive']);assert.deepEqual(after.settings.block_bodies,['private']);
 assert.deepEqual(after.settings.future_option,{value:3});assert.equal(after.settings.blocked_code,451);
 assert.deepEqual(before.settings.block_urls,['old']);assert.equal(before.settings.blocked_code,undefined);
});

test('defaults remain absent and unsupported existing values cannot be silently changed',()=>{
 const fields=readRequestBlocking({enabled:false,settings:{}});assert.equal(fields.caseSensitive,'default');
 assert.deepEqual(updateRequestBlocking({enabled:false,settings:{}},fields).settings,{});
 assert.throws(()=>readRequestBlocking({settings:{block_urls:[{unexpected:true}]}}),/无法通过此表单安全编辑/);
 assert.throws(()=>readRequestBlocking({settings:{case_sensitive:'unknown'}}),/无法通过此表单安全编辑/);
 assert.throws(()=>updateRequestBlocking({settings:{}},{...fields,status:'999'}),/状态码/);
});

test('header and body conditions round trip without splitting commas or hidden values',()=>{
 const before={enabled:true,settings:{block_headers:['[已隐藏凭据]'],block_bodies:['old']}};
 const fields=readRequestBlocking(before);fields.headers+='\nX-Blocked,extra';fields.bodies='new content';
 const after=updateRequestBlocking(before,fields);
 assert.deepEqual(after.settings.block_headers,['[已隐藏凭据]','X-Blocked,extra']);assert.deepEqual(after.settings.block_bodies,['new content']);
 assert.deepEqual(before.settings.block_bodies,['old']);
 assert.throws(()=>readRequestBlocking({settings:{block_bodies:['one\ntwo']}}),/无法通过此表单安全编辑/);
});


test('native exact targets and response body are visible and not rewritten when unchanged',()=>{
 const before={enabled:true,settings:{block_urls:['/health'],block_exact_urls:['[已隐藏凭据]','/admin?a=b,c'],blocked_message:''}};
 const fields=readRequestBlocking(before);
 assert.equal(fields.exactUrls,'[已隐藏凭据]\n/admin?a=b,c');assert.equal(fields.message,'');
 const unchanged=requestBlockingUpdateInput(before,{...fields,status:'451'});
 assert.ok(!Object.hasOwn(unchanged,'exactUrls'));assert.ok(!Object.hasOwn(unchanged,'message'));
 const updated=requestBlockingUpdateInput(before,{...fields,exactUrls:fields.exactUrls+'\n/extra',message:null});
 assert.deepEqual(updated.exactUrls,['[已隐藏凭据]','/admin?a=b,c','/extra']);assert.equal(updated.message,null);
 assert.deepEqual(requestBlockingUpdateInput(before,{...fields,exactUrls:''}).exactUrls,[]);
 assert.equal(requestBlockingUpdateInput({settings:{}},{...readRequestBlocking({settings:{}}),message:''}).message,'');
});

test('header and body conditions do not let the market submit an enabled exact-only rule',()=>{
 const before={enabled:false,settings:{block_exact_urls:['/admin'],block_headers:['X-Blocked'],block_bodies:['private']}};
 const fields=readRequestBlocking(before);
 assert.throws(()=>requestBlockingUpdateInput(before,{...fields,enabled:true}),/不能独立执行/);
 assert.equal(requestBlockingUpdateInput(before,{...fields,enabled:false}).enabled,false);
 assert.equal(requestBlockingUpdateInput(before,{...fields,enabled:true,urls:'/configured'}).enabled,true);
});


test('draft and live editors distinguish empty rows from usable URL rules',()=>{
 assert.equal(exactUrlsNeedSubstring('/admin?mode=debug', '   \n'),true);
 assert.equal(exactUrlsNeedSubstring('\n    ', ''),false);
 assert.equal(exactUrlsNeedSubstring('/admin?mode=debug', '/private/'),false);
});
