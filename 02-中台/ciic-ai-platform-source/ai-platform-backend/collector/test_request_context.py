import base64,json,pathlib,tempfile,unittest
from .raw_batches import RawJournal
from .test_raw_batches import wire
class RequestContextTest(unittest.TestCase):
 def setUp(self):self.tmp=tempfile.TemporaryDirectory();self.path=pathlib.Path(self.tmp.name);self.key='1'*64;self.j=RawJournal(self.path,self.key);self.fields={'applicationId':'app_test','requestContextExpected':True};self.target='/read?a=1&a=2&x=%2f+%E4%B8%AD&empty=';self.body=json.dumps({'version':1,'method':'GET','scheme':'https','authority':'Example.internal:443','target':self.target,'url':'https://Example.internal:443'+self.target}).encode()
 def tearDown(self):self.tmp.cleanup()
 def offer(self,context=True,gap=False):
  self.j.offer(wire(**self.fields))
  if context:self.j.offer(wire('REQUEST_CONTEXT',self.body,location='REQUEST_CLIENT',mediaType='application/json',**self.fields))
  self.j.offer(wire('FINAL',status='SUCCEEDED',httpStatus=204,gap=gap,**self.fields))
 def test_exact_attachment_encrypted_restart_and_replay(self):
  self.offer();self.assertTrue(all(self.target.encode() not in p.read_bytes() for p in self.path.iterdir()));events=[];self.j.drain(lambda e:events.append(e) or False);replayed=[];RawJournal(self.path,self.key).drain(lambda e:replayed.append(e) or True);self.assertEqual(events[0]['eventId'],replayed[0]['eventId']);part=next(e['part'] for e in replayed if e['type']=='BODY_PART');self.assertEqual(part['contentId'],'request-context');self.assertEqual(part['kind'],'ATTACHMENT');self.assertEqual(base64.b64decode(part['dataBase64']),self.body);self.assertEqual(replayed[-1]['captureState'],'COMPLETE');self.assertEqual(self.j.status()['pendingEvents'],0)
 def test_late_context_never_pretends_complete(self):
  self.offer(False);events=[];self.j.drain(lambda e:events.append(e) or True);self.assertNotIn('FINAL',[e['type'] for e in events]);self.j.offer(wire('REQUEST_CONTEXT',self.body,location='REQUEST_CLIENT',mediaType='application/json',**self.fields));events=[];self.j.drain(lambda e:events.append(e) or True);self.assertEqual(events[-1]['captureState'],'COMPLETE')
 def test_loss_with_explicit_gap_is_partial(self):
  self.offer(False,True);events=[];self.j.drain(lambda e:events.append(e) or True);self.assertEqual(events[-1]['captureState'],'PARTIAL');self.assertNotIn('partManifest',events[-1])
 def test_malformed_context_never_acknowledged(self):
  for changes in [{'method':'POST'},{'url':'https://different'},{'target':'/x\r\n'},{'version':True},{'target':'/'+'x'*32768}]:
   payload=json.loads(self.body);payload.update(changes)
   with self.assertRaises(ValueError):self.j.offer(wire('REQUEST_CONTEXT',json.dumps(payload).encode(),location='REQUEST_CLIENT',mediaType='application/json',**self.fields))
