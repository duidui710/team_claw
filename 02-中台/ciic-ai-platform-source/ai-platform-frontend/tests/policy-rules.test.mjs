import test from 'node:test';import assert from 'node:assert/strict';import fs from 'node:fs/promises';import ts from 'typescript';
async function loadTypescript(name){
 const source=await fs.readFile(new URL('../src/'+name+'.ts',import.meta.url),'utf8');
 const code=ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ES2022}}).outputText;
 return import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));
}
const {changeRule,newRule,ruleFields,policyRuleFields,bodyValueTypes,requestTransformRuleIssue,validateRuleNumbers}=await loadTypescript('policyRules');
const {applicable,policies}=await loadTypescript('policies');
const {policyPresentation,policyGroups,policyShortcuts,matchesPolicy}=await loadTypescript('policyNavigation');
test('changing a transform operation removes incompatible values without mutating the loaded revision or unrelated rules',()=>{const rows=[{operation:'ADD',target:'HEADER',key:'x-business',value:'ok',customFutureField:7},{operation:'RENAME',key:'a',newKey:'b'}];const changed=changeRule(rows,0,'operation','REMOVE');assert.equal(changed[0].value,undefined);assert.equal(rows[0].value,'ok');assert.equal(changed[0].customFutureField,7);assert.deepEqual(changed[1],rows[1]);const renamed=changeRule(rows,1,'operation','ADD');assert.equal(renamed[1].newKey,undefined)});
test('moving an object value out of a JSON body requires a new text value and does not stringify it into a header',()=>{const rows=[{target:'BODY',operation:'ADD',key:'payload',value:{a:1}}];const next=changeRule(rows,0,'target','HEADER');assert.equal(next[0].value,undefined);assert.deepEqual(rows[0].value,{a:1})});
test('new nested rules have independent lists; response transformations offer no query parameter target',()=>{const a=newRule(ruleFields['trafficTag.rules']),b=newRule(ruleFields['trafficTag.rules']);a.conditions.push({key:'x'});assert.equal(b.conditions.length,0);assert.deepEqual(ruleFields['messageTransform.responseRules'].find(f=>f.key==='target').options,['HEADER','BODY']);assert.ok(ruleFields['restMcp.arguments'].find(f=>f.key==='type').options.includes('array'))});
test('policy availability follows the interface protocol across business categories',()=>{
 const forCapability=(type,protocol)=>policies.filter(p=>applicable(p,protocol,type)).map(p=>p.key);
 assert(forCapability('MCP','MCP_STREAMABLE_HTTP').includes('restMcp'));
 assert(!forCapability('HTTP','HTTP').includes('restMcp'));
 assert(forCapability('HTTP','HTTP').includes('staticResponse'));
 for(const type of ['OCR','WORKFLOW']){
  assert.deepEqual(forCapability(type,'HTTP'),forCapability('HTTP','HTTP'));
 }
 assert.deepEqual(forCapability('OCR','OCR'),forCapability('HTTP','HTTP'));
 assert(forCapability('HTTP','MCP_STREAMABLE_HTTP').includes('restMcp'));
 assert(!forCapability('MCP','MCP_STREAMABLE_HTTP').includes('staticResponse'));
});
test('protocol and value controls offer only supported message transformations',()=>{
 const targets=(key,protocol)=>policyRuleFields('messageTransform.'+key,protocol).find(f=>f.key==='target').options;
 assert.deepEqual(targets('requestRules','MCP_STREAMABLE_HTTP'),['HEADER','QUERY']);
 assert.deepEqual(targets('responseRules','MCP_STREAMABLE_HTTP'),['HEADER']);
 assert.deepEqual(targets('requestRules','HTTP'),['HEADER','QUERY','BODY']);
 assert.deepEqual(bodyValueTypes,['string','number','boolean','object']);
});
test('each capability policy has a task category and recognizable search terms',()=>{
 for(const policy of policies){
  assert(policyPresentation[policy.key],policy.key);
  assert(policyGroups.some(group=>group.key===policyPresentation[policy.key].group));
 }
 const match=(key,search)=>matchesPolicy(search,{...policyPresentation[key],key,title:policies.find(p=>p.key===key).label});
 assert(match('trafficLimits','ＲＰＭ'));
 assert(match('ipAccess','白名单'));
 assert(match('restMcp','REST 转 MCP'));
 assert(!match('responseCache','白名单'));
 assert(matchesPolicy('会话粘连',policyShortcuts.base));
});

test('numeric limits match supported error statuses and traffic weights',()=>{
 assert.throws(()=>validateRuleNumbers([{status:600}],ruleFields['errorResponse.gatewayErrors'],'入口错误'),/400 至 599/);
 assert.throws(()=>validateRuleNumbers([{weight:101}],ruleFields['trafficTag.weights'],'标签权重'),/1 至 100/);
 assert.doesNotThrow(()=>validateRuleNumbers([{status:503}],ruleFields['errorResponse.gatewayErrors'],'入口错误'));
});
test('an explicit zero capture group is valid and a missing nested number identifies its field',()=>{
 const fields=ruleFields['pathRewrite.rules'];
 assert.doesNotThrow(()=>validateRuleNumbers([{variables:[{captureGroup:0}]}],fields,'路径规则'));
 assert.throws(()=>validateRuleNumbers([{variables:[{}]}],fields,'路径规则'),/提取匹配内容.*正则捕获组序号/);
});

test('model replacement points to the single-upstream binding and only blocks the protected request-body field',()=>{
 const replace={target:'BODY',operation:'REPLACE',key:'model',value:'upstream-model'};
 assert.match(requestTransformRuleIssue(replace,'model',true),/上游模型名/);
 assert.match(requestTransformRuleIssue({target:'BODY',operation:'RENAME',key:'other',newKey:'model'},'model'),/模型授权/);
 assert.match(requestTransformRuleIssue({target:'BODY',operation:'REMOVE',key:'action'},'action'),/action/);
 assert.equal(requestTransformRuleIssue({...replace,target:'QUERY'},'model'),undefined);
 assert.equal(requestTransformRuleIssue({...replace,key:'temperature'},'model'),undefined);
});
