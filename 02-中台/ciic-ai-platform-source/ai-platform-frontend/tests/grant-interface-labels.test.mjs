import test from 'node:test';
import assert from 'node:assert/strict';
import { grantInterfaceLabels } from '../src/capability-labels.ts';

test('authorization lists exact HTTP and model interface labels without exposing access IDs', () => {
  assert.deepEqual(grantInterfaceLabels({
    interfaceIds: ['live-http', 'live-model', 'removed-interface'],
    interfaceScopes: [
      { interfaceId:'live-http', key:'查询', path:'/query', operation:{method:'GET'} },
      { interfaceId:'live-model', key:'对话', path:'/chat', operation:{method:'POST',jsonField:'model',jsonValue:'production'} },
      { interfaceId:'wrong-identity', key:'旧接口', path:'/old' },
    ],
  }), {labels:[{key:'查询',endpoint:'GET /query'}, {key:'对话',endpoint:'POST /chat · model = production'}], unknownCount:1});
});

test('authorization omits missing scope facts and never resolves by name or path', () => {
  assert.deepEqual(grantInterfaceLabels({interfaceIds:['legacy']}), {labels:[],unknownCount:1});
  assert.deepEqual(grantInterfaceLabels({}), {labels:[],unknownCount:0});
});
