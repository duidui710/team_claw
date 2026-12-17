import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import ts from 'typescript';

const source=await readFile(new URL('../src/interface-specifications.ts',import.meta.url),'utf8');
const code=ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.ESNext,target:ts.ScriptTarget.ES2022}}).outputText;
const {acceptsAiService,allowsAiPathOverride,providerPath,resolvedAiPath}=await import('data:text/javascript;base64,'+Buffer.from(code).toString('base64'));

test('Rerank uses the selected native AI provider and retains its registered path prefix',()=>{
  for (const contract of [{code:'VLLM_RERANK',path:'/v1/rerank'},{code:'COHERE_RERANK',path:'/v2/rerank'}]) {
    const enabled={...contract,aiService:true};
    assert.equal(acceptsAiService(enabled),true);
    assert.equal(providerPath({aiAddressMode:'BASE_URL',aiAddressPath:'/llm/apis/ais-v2'},enabled),'/llm/apis/ais-v2/rerank');
    assert.equal(providerPath({aiAddressMode:'ENDPOINT',aiAddressPath:'/api/v2/rerank'},enabled),'/api/v2/rerank');
    assert.equal(providerPath({aiAddressMode:'ENDPOINT',aiAddressPath:'/v1/embeddings'},enabled),'');
  }
  assert.equal(acceptsAiService({code:'HTTP',aiService:false}),false);
  assert.equal(acceptsAiService({code:'OPENAI_EMBEDDINGS'}),true);
});

test('only Rerank AI interfaces preserve an explicit upstream path on reload',()=>{
  for(const code of ['VLLM_RERANK','COHERE_RERANK']) {
    const form={code,aiService:true};
    assert.equal(allowsAiPathOverride(form),true);
    assert.equal(resolvedAiPath('', '/api/rerank', form),'/api/rerank');
    assert.equal(resolvedAiPath('/custom/ranking', '/api/rerank', form),'/custom/ranking');
  }
  const chat={code:'MODEL',aiService:true};
  assert.equal(allowsAiPathOverride(chat),false);
  assert.equal(resolvedAiPath('/custom', '/v1/chat/completions', chat),'/v1/chat/completions');
});
