import base64,json,os,pathlib,struct,tempfile,time,unittest
from collector.raw_batches import RawJournal,STALLED_SECONDS,events_for
from collector.spool import RetiredNativeCapture

def wire(kind='START',data=b'',**fields):
 m={'callId':'call_'+'a'*32,'type':kind,'interfaceId':'capture-review-http','startedAt':'2026-10-09T08:00:00Z','sequence':0,'requestChunks':0,'responseChunks':0,'requestBytes':0,'responseBytes':0,'size':len(data),**fields}
 raw=json.dumps([m]).encode();return struct.pack('>I',len(raw))+raw+data
class RawBatchesTest(unittest.TestCase):
 def setUp(self):self.tmp=tempfile.TemporaryDirectory();self.path=pathlib.Path(self.tmp.name);self.key='1'*64;self.journal=RawJournal(self.path,self.key)
 def tearDown(self):self.tmp.cleanup()
 def test_restart_preserves_exact_body_and_no_plaintext_on_disk(self):
  body=b'{"password":"KEEP_ORIGINAL","file":"YWJj"}'
  self.assertTrue(self.journal.offer(wire()));self.assertTrue(self.journal.offer(wire('RAW_PART',body,location='REQUEST_CLIENT',mediaType='application/json; charset=utf-8')))
  for p in self.path.iterdir():self.assertNotIn(body,p.read_bytes())
  restarted=RawJournal(self.path,self.key);seen=[];restarted.drain(lambda e:seen.append(e) or True)
  self.assertEqual(restarted.status()['pendingEvents'],2) # No FINAL means never erase active body.
  self.assertTrue(restarted.offer(wire('FINAL',requestChunks=1,requestBytes=len(body),status='DENIED',httpStatus=401,gap=False)))
  restarted.drain(lambda e:seen.append(e) or True);parts=[e for e in seen if e['type']=='BODY_PART']
  self.assertEqual(base64.b64decode(parts[-1]['part']['dataBase64']),body);self.assertFalse(parts[-1]['part']['privacyApplied']);self.assertEqual(parts[-1]['contentPolicy'],'FULL_ORIGINAL');self.assertEqual(restarted.status()['pendingEvents'],0)
 def test_backend_failure_retains_journal_and_retry_ids_stable(self):
  self.journal.offer(wire());self.journal.offer(wire('FINAL',status='DENIED',httpStatus=401,gap=False));first=[]
  self.journal.drain(lambda e:first.append(e) or False);self.assertEqual(self.journal.status()['pendingEvents'],2)
  seen=[];RawJournal(self.path,self.key).drain(lambda e:seen.append(e) or True);self.assertEqual(first[0]['eventId'],seen[0]['eventId'])
 def test_bodyless_denial_omits_invalid_empty_manifest(self):
  self.journal.offer(wire());self.journal.offer(wire('FINAL',status='DENIED',httpStatus=401,gap=False));seen=[]
  self.journal.drain(lambda e:seen.append(e) or True);final=seen[-1]
  self.assertEqual(final['type'],'FINAL');self.assertEqual(final['status'],'DENIED');self.assertEqual(final['captureState'],'MISSING');self.assertNotIn('partManifest',final);self.assertEqual(self.journal.status()['pendingEvents'],0)
 def test_actual_revision_context_survives_journal(self):
  fields={'capabilityId':'cap_test','revisionId':'revision_test'}
  self.journal.offer(wire(**fields));self.journal.offer(wire('FINAL',status='DENIED',httpStatus=401,gap=False,routeRevisionId='revision_actual',**fields));seen=[]
  self.journal.drain(lambda e:seen.append(e) or True)
  self.assertEqual(seen[-1]['metadata']['revisionId'],'revision_actual')
  self.assertTrue(seen);self.assertTrue(all(e['capabilityId']=='cap_test' and e['metadata']['configurationRevisionId']=='revision_test' for e in seen))
 def test_conflicting_actual_revision_is_not_emitted(self):
  self.journal.offer(wire(capabilityId='cap_test',revisionId='revision_one'));self.journal.offer(wire('FINAL',status='DENIED',httpStatus=401,gap=False,capabilityId='cap_test',revisionId='revision_two'));seen=[]
  self.journal.drain(lambda e:seen.append(e) or True);self.assertEqual(seen,[])
 def test_duplicates_conflicts_and_budget(self):
  self.assertTrue(self.journal.offer(wire()));self.assertTrue(self.journal.offer(wire()));self.assertEqual(self.journal.status()['pendingEvents'],1)
  self.assertFalse(self.journal.offer(wire(applicationId='different')))
  tiny=RawJournal(self.path/'tiny',self.key,max_bytes=1);self.assertFalse(tiny.offer(wire()))
 def test_missing_chunk_never_complete_or_erased(self):
  self.journal.offer(wire());self.journal.offer(wire('FINAL',status='DENIED',httpStatus=401,gap=False,requestChunks=1,requestBytes=4));seen=[]
  self.journal.drain(lambda e:seen.append(e) or True);self.assertNotIn('FINAL',[e['type'] for e in seen]);self.assertEqual(self.journal.status()['pendingEvents'],2)
 def test_malformed_batch_has_no_partial_persistence(self):
  for data in [b'',wire()+b'x',wire(size=99),wire('UNKNOWN')]:
   with self.assertRaises(ValueError):self.journal.offer(data)
  self.assertEqual(self.journal.status()['pendingEvents'],0)
 def test_forged_ownership_in_one_call_is_rejected(self):
  self.journal.offer(wire());self.journal.offer(wire('IDENTITY',applicationId='app1'));self.journal.offer(wire('FINAL',applicationId='app2',status='SUCCEEDED',httpStatus=200,gap=False));seen=[]
  self.journal.drain(lambda e:seen.append(e) or True);self.assertEqual(seen,[]);self.assertEqual(self.journal.status()['pendingEvents'],3)
 def test_registered_native_call_keeps_outcome_without_creating_an_application(self):
  scope={'capabilityId':'nativecap_'+'a'*32,'interfaceId':'nativeiface_'+'b'*32,'revisionId':'native_revision_'+'c'*32}
  self.journal.profile_rules={(scope['interfaceId'],scope['revisionId']):0}
  self.journal.offer(wire(**scope))
  self.journal.offer(wire('FINAL',status='SUCCEEDED',httpStatus=200,gap=False,**scope))
  seen=[]
  self.journal.drain(lambda event:seen.append(event) or True)
  self.assertEqual(seen[-1]['status'],'SUCCEEDED')
  self.assertIsNone(seen[-1]['applicationId'])
 def test_retired_route_drops_only_after_all_packets_are_seen(self):
  def retired(event):
   self.assertEqual(event['type'],'START')
   raise RetiredNativeCapture()
  self.journal.offer(wire())
  self.journal.drain(retired)
  self.assertEqual(self.journal.status()['pendingEvents'],1)
  self.journal.offer(wire('FINAL',status='DENIED',httpStatus=401,gap=False))
  self.journal.drain(retired)
  self.assertEqual(self.journal.status()['pendingEvents'],0)
  self.assertEqual(self.journal.status()['retiredRouteCalls'],1)

 def test_stale_unknown_profile_frees_capacity_without_losing_encrypted_packet(self):
  journal=RawJournal(self.path/'packets',self.key,max_events=1,
                     profile_rules={('active-interface','revision-current'):0})
  self.assertTrue(journal.offer(wire(revisionId='revision-retired')))
  old=journal.pending_profiles.files()[0]
  encrypted=old.read_bytes()
  aged=time.time()-STALLED_SECONDS-10
  os.utime(old,(aged,aged))
  journal.drain(lambda event:self.fail('An unknown profile must produce no event'))
  self.assertEqual(journal.status()['pendingEvents'],0)
  self.assertEqual(journal.status()['heldEvents'],1)
  self.assertEqual(list((self.path/'held').glob('*/*.event'))[0].read_bytes(),encrypted)
  self.assertTrue(journal.offer(wire(interfaceId='active-interface',revisionId='revision-current')))
  journal.drain(lambda event:True)
  self.assertEqual(journal.status()['pendingEvents'],1)

 def test_pending_revisions_cannot_use_active_capacity(self):
  journal=RawJournal(self.path,self.key,max_events=1,profile_rules={('known','rev'):0})
  self.assertTrue(journal.offer(wire(revisionId='unknown')))
  self.assertFalse(journal.offer(wire(revisionId='unknown',callId='call_'+'b'*32)))
  self.assertTrue(journal.offer(wire(interfaceId='known',revisionId='rev',callId='call_'+'c'*32)))
  self.assertEqual(journal.spool.status()['pendingEvents'],1)
  self.assertEqual(journal.status()['pendingProfiles']['pendingEvents'],1)

 def test_profile_sync_joins_parts_and_deduplicates_replayed_start(self):
  scope={'interfaceId':'capture-review-http','revisionId':'new-revision'}
  pending=RawJournal(self.path,self.key,profile_rules={})
  self.assertTrue(pending.offer(wire(**scope)))
  journal=RawJournal(self.path,self.key,profile_rules={(scope['interfaceId'],scope['revisionId']):0})
  self.assertTrue(journal.offer(wire(**scope)))
  body=b'example request'
  self.assertTrue(journal.offer(wire('RAW_PART',body,location='REQUEST_CLIENT',mediaType='text/plain',**scope)))
  self.assertTrue(journal.offer(wire('FINAL',status='DENIED',httpStatus=401,gap=False,
                                     requestChunks=1,requestBytes=len(body),**scope)))
  seen=[]
  journal.drain(lambda event:seen.append(event) or True)
  self.assertEqual([event['type'] for event in seen],['START','BODY_PART','FINAL'])
  self.assertEqual(seen[-1]['captureState'],'COMPLETE')
  self.assertEqual(journal.status()['pendingEvents'],0)

if __name__=='__main__':unittest.main()

class PartialRecoveryTest(unittest.TestCase):
 setUp=RawBatchesTest.setUp
 tearDown=RawBatchesTest.tearDown
 def test_missing_middle_publishes_only_contiguous_prefix_then_completes(self):
  chunks=[b'one',b'two',b'three']
  def part(i):return wire('RAW_PART',chunks[i],location='RESPONSE_CLIENT',mediaType='text/plain',sequence=i)
  final=wire('FINAL',status='SUCCEEDED',httpStatus=200,gap=False,responseChunks=3,responseBytes=sum(map(len,chunks)))
  for packet in (wire(applicationId="app_test"),final,part(0),part(2)):self.assertTrue(self.journal.offer(packet))
  events=[];self.journal.drain(lambda x:events.append(x) or True)
  self.assertEqual([x['type'] for x in events],['START'])
  for path in self.journal.spool.files():os.utime(path,(1,1))
  # Stay inside the journal's late-retransmit window.
  from unittest.mock import patch
  events=[]
  with patch('collector.raw_batches.time.time',return_value=601):
   self.journal.drain(lambda x:events.append(x) or True)
  self.assertEqual([x['type'] for x in events],['START','BODY_PART','ARCHIVE_GAP'])
  self.assertEqual(base64.b64decode(events[1]['part']['dataBase64']),chunks[0])
  self.assertNotIn('httpStatus',events[-1]);self.assertNotIn('status',events[-1]);self.assertEqual(len(self.journal.spool.files()),4)
  self.assertTrue(self.journal.offer(part(1)))
  recovered=[];self.journal.drain(lambda x:recovered.append(x) or True)
  self.assertEqual(recovered[-1]['captureState'],'COMPLETE')
  self.assertNotEqual(events[1]['eventId'],recovered[1]['eventId'])
  self.assertEqual(b''.join(base64.b64decode(x['part']['dataBase64']) for x in recovered if x['type']=='BODY_PART'),b''.join(chunks))
  self.assertEqual(self.journal.status()['pendingEvents'],0)

 def test_missing_terminal_publishes_prefix_before_parking(self):
  self.journal.offer(wire());self.journal.offer(wire('RAW_PART',b'prefix',location='REQUEST_CLIENT',mediaType='text/plain'))
  for path in self.journal.spool.files():os.utime(path,(1,1))
  seen=[];self.journal.drain(lambda e:seen.append(e) or e['type']!='ARCHIVE_GAP')
  self.assertEqual(self.journal.status()['pendingEvents'],2)
  seen=[];self.journal.drain(lambda e:seen.append(e) or True)
  self.assertEqual([e['type'] for e in seen],['START','BODY_PART','ARCHIVE_GAP'])
  self.assertEqual(self.journal.status()['pendingEvents'],0);self.assertEqual(self.journal.status()['heldEvents'],2)

 def test_reserves_spool_capacity_for_terminal_packets(self):
  journal=RawJournal(self.path,self.key,max_events=16)
  self.assertTrue(journal.offer(wire()))
  for seq in range(13):self.assertTrue(journal.offer(wire('RAW_PART',b'x',location='REQUEST_CLIENT',sequence=seq)))
  self.assertFalse(journal.offer(wire('RAW_PART',b'overflow',location='REQUEST_CLIENT',sequence=13)))
  self.assertTrue(journal.offer(wire('FINAL',status='SUCCEEDED',httpStatus=200,gap=True,requestChunks=13,requestBytes=13)))
