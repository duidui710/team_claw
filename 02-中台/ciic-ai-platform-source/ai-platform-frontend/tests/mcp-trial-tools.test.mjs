import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import ts from 'typescript';
const source = await readFile(new URL('../src/mcpTrialTools.ts',import.meta.url),'utf8');
const js = ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;
const {mcpTrialResult,mcpTrialTools,mcpTrialArguments} = await import('data:text/javascript;base64,'+Buffer.from(js).toString('base64'));
const rpc = (id,result) => JSON.stringify({jsonrpc:'2.0',id,result});
const event = (text) => `event: message\r\ndata: ${text}\r\n\r\n`;
const tool = (name, properties, required) => ({name,inputSchema:{type:'object',properties,required}});

test('discovery response must be the unique successful result for this ID',()=>{
 const result = {tools:[]};
 assert.deepEqual(mcpTrialResult(rpc(1,result),1,'application/json'),result);
 assert.deepEqual(mcpTrialResult(`:heartbeat\r\n\r\n${event(rpc(2,{}))}data: {\r\ndata: "jsonrpc":"2.0","id":1,"result":{"tools":[]}}\r\n\r\n`,1,'text/event-stream;charset=utf-8'),result);
 assert.equal(mcpTrialResult(rpc('1',result),1,'application/json'),undefined);
 assert.equal(mcpTrialResult(event(rpc(1,result))+event(rpc(1,result)),1,'text/event-stream'),undefined);
 assert.equal(mcpTrialResult(event(rpc(1,result)).trimEnd(),1,'text/event-stream'),undefined);
 assert.equal(mcpTrialResult('{"jsonrpc":"2.0","id":1,"result":{},"error":{"code":1}}',1,'application/json'),undefined);
});

test('unsupported schemas keep named tools available in raw JSON without guessing constraints',()=>{
 const out = mcpTrialTools({tools:[tool('lookup',{q:{type:'string'}},['q']),tool('estimate',{n:{type:'integer',minimum:1}},[])],nextCursor:'more'});
 assert.equal(out.hasMore,true);
 assert.deepEqual(out.tools[0].parameters,[{name:'q',required:true,type:'string',description:''}]);
 assert.equal(out.tools[1].parameters,undefined);
 assert.equal(mcpTrialTools({tools:[tool('lookup',{},[]),tool('lookup',{},[])]}),undefined);
});

test('form arguments preserve requested types, omit only optional blanks, and handle literal keys',()=>{
 const schema = JSON.parse('{"q":{"type":"string"},"count":{"type":"integer"},"valid":{"type":"boolean"},"__proto__":{"type":"object"},"optional":{"type":"array"}}');
 const [input] = mcpTrialTools({tools:[tool('lookup',schema,['q','count','valid'])]}).tools;
 const entries = new Map([['q',' 订单 '],['count','0'],['valid','false'],['__proto__','{"fixture":true}'],['extra','not allowed']]);
 const values = mcpTrialArguments(input.parameters, entries).args;
 assert.equal(JSON.stringify(values),'{"q":" 订单 ","count":0,"valid":false,"__proto__":{"fixture":true}}');
 assert.equal(Object.getPrototypeOf(values),Object.prototype);
 entries.set('count','1.2'); assert.equal(mcpTrialArguments(input.parameters,entries).field,'count');
 entries.set('count','9007199254740993'); assert.equal(mcpTrialArguments(input.parameters,entries).field,'count');
 entries.delete('q'); assert.equal(mcpTrialArguments(input.parameters,entries).field,'q');
});
