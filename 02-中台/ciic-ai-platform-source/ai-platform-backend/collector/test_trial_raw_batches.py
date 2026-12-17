import base64,json,pathlib,tempfile,unittest
from collector.raw_batches import PUBLICATION_CHECK, RawJournal
from collector.test_raw_batches import wire

class TrialRawBatchesTest(unittest.TestCase):
 def setUp(self):
  self.tmp=tempfile.TemporaryDirectory();self.journal=RawJournal(pathlib.Path(self.tmp.name),'a'*64,usage_interfaces=('interface_test',));self.context={'callId':'call-'+'1'*32,'source':'TRIAL','userId':'user_test','capabilityId':'cap_test','interfaceId':'interface_test','revisionId':'revision_test','startedAt':'2026-10-12T00:00:00Z'}
 def tearDown(self):self.tmp.cleanup()
 def test_trusted_trial_preserves_start_final_original_and_usage_without_app(self):
  raw=b'{"file":"YWJj"}';response=b'{"usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10}}'
  for kind,data,extra in [('START',b'',{}),('RAW_PART',raw,{'location':'REQUEST_CLIENT','mediaType':'application/json'}),('RAW_PART',response,{'location':'RESPONSE_CLIENT','mediaType':'application/json'}),('FINAL',b'',{'requestChunks':1,'requestBytes':len(raw),'responseChunks':1,'responseBytes':len(response),'status':'SUCCEEDED','httpStatus':200,'gap':False,'routeRevisionId':'revision_test'})]:self.assertTrue(self.journal.offer(wire(kind,data,**self.context,**extra)))
  seen=[];self.journal.drain(lambda e:seen.append(e) or True);self.assertEqual(self.journal.status()['pendingEvents'],0);self.assertTrue(all(e['source']=='TRIAL' and e['userId']=='user_test' and e['applicationId'] is None and e['metadata']['revisionId']=='revision_test' for e in seen));self.assertEqual([e for e in seen if e['type']=='FINAL'][0]['status'],'SUCCEEDED');self.assertEqual([e for e in seen if e['type']=='USAGE'][0]['usage']['totalTokens'],10);self.assertIn(raw,[base64.b64decode(e['part']['dataBase64']) for e in seen if e['type']=='BODY_PART'])
 def test_publication_receipt_does_not_wait_for_profile_or_forward_probe_body(self):
  journal=RawJournal(pathlib.Path(self.tmp.name),'a'*64,profile_rules={})
  ctx={**self.context,'userId':PUBLICATION_CHECK}
  self.assertTrue(journal.offer(wire(**ctx)))
  seen=[];journal.drain(lambda e:seen.append(e) or True)
  self.assertEqual([(e['type'],e['metadata']['configurationRevisionId']) for e in seen],[('START','revision_test')])
  self.assertEqual(journal.status()['pendingProfiles']['pendingEvents'],0)
  body=b'{"probe":"synthetic"}'
  self.assertTrue(journal.offer(wire('RAW_PART',body,location='REQUEST_CLIENT',mediaType='application/json',**ctx)))
  self.assertTrue(journal.offer(wire('FINAL',requestChunks=1,requestBytes=len(body),status='SUCCEEDED',httpStatus=200,gap=False,routeRevisionId='revision_test',**ctx)))
  seen.clear();journal.drain(lambda e:seen.append(e) or True)
  self.assertEqual([e['type'] for e in seen],['START'])
  self.assertTrue(all('part' not in e and 'body' not in e for e in seen))
  self.assertEqual(journal.status()['pendingEvents'],0)
 def test_ordinary_trial_still_waits_for_its_profile(self):
  journal=RawJournal(pathlib.Path(self.tmp.name),'a'*64,profile_rules={})
  self.assertTrue(journal.offer(wire(**self.context)))
  seen=[];journal.drain(lambda e:seen.append(e) or True)
  self.assertFalse(seen)
  self.assertEqual(journal.status()['pendingProfiles']['pendingEvents'],1)
 def test_untrusted_or_formal_user_fields_rejected_before_journaling(self):
  for fields in [{'source':'TRIAL'},{'source':'TRIAL','userId':'user','applicationId':'app'},{'source':'FORMAL','userId':'user'}]:
   with self.assertRaises(ValueError):self.journal.offer(wire(**fields))
  self.assertEqual(self.journal.status()['pendingEvents'],0)
 def test_context_change_retains_journal_without_reattribution(self):
  self.journal.offer(wire(**self.context));changed={**self.context,'userId':'other'};self.journal.offer(wire('FINAL',status='SUCCEEDED',httpStatus=200,gap=False,**changed));seen=[];self.journal.drain(lambda e:seen.append(e) or True);self.assertEqual(seen,[]);self.assertEqual(self.journal.status()['pendingEvents'],2)
 def test_disabled_backend_keeps_trial_identity_and_original_for_retry(self):
  self.journal.offer(wire(**self.context));self.journal.offer(wire('FINAL',status='CANCELLED',httpStatus=200,gap=False,**self.context));self.journal.drain(lambda e:False);seen=[];RawJournal(pathlib.Path(self.tmp.name),'a'*64).drain(lambda e:seen.append(e) or True);self.assertEqual(seen[-1]['source'],'TRIAL');self.assertEqual(seen[-1]['status'],'CANCELLED');self.assertEqual(self.journal.status()['pendingEvents'],0)

if __name__=='__main__':unittest.main()
