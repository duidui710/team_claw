import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import ts from 'typescript';
const source = await readFile(new URL('../src/rest-mcp.ts',import.meta.url),'utf8');
const js = ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;
const {restToolRows,restToolsIssue,restToolWithSource,restMcpHasDifferentSource} = await import('data:text/javascript;base64,'+Buffer.from(js).toString('base64'));
const tool=(name,path,args=[])=>({name,path,description:'用于查询',arguments:args});
test('legacy version reads as one tool without mutating the saved document',()=>{
 const legacy={toolName:'lookup',description:'用于查询',arguments:[]};
 assert.deepEqual(restToolRows(legacy,'/query'),[tool('lookup','/query')]);
 assert.equal(restToolsIssue(legacy,'/query'),undefined);
 assert.equal('tools' in legacy,false);
});
test('new configuration retains independent paths and identifies the bad tool or parameter',()=>{
 const one=tool('lookup','/lookup');
 assert.equal(restToolsIssue({tools:[one,tool('estimate','/estimate')]}),undefined);
 assert.match(restToolsIssue({tools:[one,tool('lookup','/estimate')]}),/工具 2.*重复/);
 assert.match(restToolsIssue({tools:[one,tool('estimate','https://external.test/estimate')]}),/工具 2.*HTTP 路径/);
 assert.match(restToolsIssue({tools:[one,tool('estimate','/foo/../estimate')]}),/工具 2.*HTTP 路径/);
 const field={name:'q',type:'string',description:''};
 assert.match(restToolsIssue({tools:[tool('lookup','/lookup',[field,field])]}),/参数名称.*重复/);
});

test('a tool selection stays explicit even if currently equal to the default; restoring inheritance omits the field',()=>{
 const original=tool('lookup','/lookup');
 const explicit=restToolWithSource(original,'orders');
 assert.deepEqual(original,tool('lookup','/lookup'));
 assert.equal(restToolRows({tools:[explicit]})[0].upstreamId,'orders');
 assert.equal(restMcpHasDifferentSource({tools:[explicit]},'orders'),false);
 assert.equal(restMcpHasDifferentSource({tools:[explicit]},'other-default'),true);
 assert.equal(restMcpHasDifferentSource({tools:[original]},'other-default'),false);
 assert.match(restToolsIssue({tools:[restToolWithSource(original,'https://missing.test')]}),/重新选择上游服务/);
 assert.deepEqual(restToolWithSource(explicit),original);
});
