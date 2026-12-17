import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import ts from 'typescript';
const source=await fs.readFile(new URL('../src/nativeCorsPolicy.ts',import.meta.url),'utf8');
const code=ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;
const {readCorsPolicy,corsPolicyFields}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));
test('CORS values read and write through the native schema including boolean and multiple lines',()=>{const f=readCorsPolicy({enabled:true,settings:{allow_origins:['https://a.example'],allow_credentials:true,max_age:600}});f.origins+='\nhttps://b.example';assert.deepEqual(corsPolicyFields(f).origins,['https://a.example','https://b.example']);assert.equal(corsPolicyFields(f).allowCredentials,true);assert.equal(corsPolicyFields(f).maxAge,600)});
test('CORS defaults, unsupported values and wildcard credentials are handled safely',()=>{const f=readCorsPolicy({settings:{}});assert.equal(corsPolicyFields(f).allowCredentials,null);assert.equal(corsPolicyFields(f).maxAge,null);assert.throws(()=>readCorsPolicy({settings:{allow_origins:['a\nb']}}),/无法通过此表单/);assert.throws(()=>corsPolicyFields({...f,origins:'*',allowCredentials:'yes'}),/来源模式/);assert.throws(()=>corsPolicyFields({...f,maxAge:'-1'}),/缓存时间/)});
