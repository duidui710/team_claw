import unittest,hashlib,json,base64
from .profiles import validate
from .raw_batches import events_for
class ProfileTests(unittest.TestCase):
 def snapshot(self,items):
  digest=hashlib.sha256(('capture-profiles-v1\n'+'\n'.join(sorted(':'.join(i[k] for k in ['interfaceId','revisionId','protocol']) for i in items))).encode()).hexdigest()
  return {'schemaVersion':1,'configurationDigest':digest,'items':items}
 def test_same_interface_different_version_does_not_reclassify_http(self):
  r=validate(self.snapshot([{'interfaceId':'interface_1','revisionId':'revision_1','protocol':'HTTP'},{'interfaceId':'interface_1','revisionId':'revision_2','protocol':'MODEL'}]));self.assertEqual(r[('interface_1','revision_1')],'HTTP');self.assertEqual(r[('interface_1','revision_2')],2)
 def test_digest_duplicates_and_unknown_protocol_rejected(self):
  item={'interfaceId':'interface_1','revisionId':'revision_1','protocol':'MODEL'}
  for value in [self.snapshot([item,item]),self.snapshot([{**item,'protocol':'INVALID'}]),{**self.snapshot([item]),'configurationDigest':'a'*64},{**self.snapshot([item]),'secret':'forbidden'}]:
   with self.assertRaises(ValueError):validate(value)
 def rows(self):
  start={'callId':'call_'+'a'*32,'type':'START','source':'TRIAL','userId':'user_1','capabilityId':'cap_1','revisionId':'revision_1','interfaceId':'interface_1','startedAt':'2026-10-12T00:00:00Z','sessionId':''};body=b'{"usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10,"prompt_tokens_details":{"cached_tokens":4}}}'
  return [(None,{'meta':start}),(None,{'meta':{**start,'type':'RAW_PART','location':'RESPONSE_CLIENT','sequence':0,'mediaType':'application/json'},'dataBase64':base64.b64encode(body).decode()}),(None,{'meta':{**start,'type':'FINAL','responseChunks':1,'responseBytes':len(body),'requestChunks':0,'requestBytes':0,'status':'SUCCEEDED','httpStatus':200,'gap':False}})]
 def test_unknown_revision_is_retained_until_profile_arrives(self):
  self.assertEqual(events_for(self.rows(),profile_rules={}),[]);events=events_for(self.rows(),profile_rules={('interface_1','revision_1'):2});self.assertEqual(next(e for e in events if e['type']=='USAGE')['usage']['cachedInputTokens'],4)
 def test_http_echo_usage_is_not_inferred_to_model_usage(self):
  events=events_for(self.rows(),profile_rules={('interface_1','revision_1'):0});self.assertFalse(any(e['type']=='USAGE' for e in events));self.assertTrue(any(e['type']=='FINAL' for e in events))
