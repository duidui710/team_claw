import json,pathlib,tempfile,unittest
from .raw_batches import RawJournal
from .test_raw_batches import wire
class McpSessionTest(unittest.TestCase):
 def setUp(self):self.tmp=tempfile.TemporaryDirectory();self.j=RawJournal(pathlib.Path(self.tmp.name),'1'*64)
 def tearDown(self):self.tmp.cleanup()
 def test_initial_response_links_before_body_and_final_with_stable_replay(self):
  self.j.offer(wire(applicationId='app_test'));self.j.offer(wire('FINAL',applicationId='app_test',status='SUCCEEDED',httpStatus=200,gap=False,mcpResponseSessionId='sid-1'));events=[];self.j.drain(lambda e:events.append(e) or e["type"]!="FINAL");linked=next(e for e in events if e['type']=='MCP_SESSION');self.assertEqual(linked['sessionId'],'sid-1');self.assertIsNone(events[0]['sessionId']);self.assertEqual(events[-1]['sessionId'],'sid-1');replayed=[];self.j.drain(lambda e:replayed.append(e) or True);self.assertEqual(linked['eventId'],next(e for e in replayed if e['type']=='MCP_SESSION')['eventId'])
 def test_existing_business_session_is_not_replaced(self):
  self.j.offer(wire(applicationId='app_test',sessionId='business-session'));self.j.offer(wire('FINAL',applicationId='app_test',sessionId='business-session',status='SUCCEEDED',httpStatus=200,gap=False,mcpResponseSessionId='sid-1'));events=[];self.j.drain(lambda e:events.append(e) or True);self.assertNotIn('MCP_SESSION',[e['type'] for e in events]);self.assertTrue(all(e['sessionId']=='business-session' for e in events))
 def test_app_identity_is_bound_before_session(self):
  self.j.offer(wire());self.j.offer(wire('FINAL',applicationId='app_test',status='SUCCEEDED',httpStatus=200,gap=False,mcpResponseSessionId='sid-1'));events=[];self.j.drain(lambda e:events.append(e) or True);self.assertEqual([e['type'] for e in events],['START','IDENTITY','MCP_SESSION','FINAL'])
 def test_invalid_response_session_never_acknowledged(self):
  for sid,code in [('bad space',200),('a'*129,200),('sid-1',503)]:
   with self.assertRaises(ValueError):self.j.offer(wire('FINAL',applicationId='app_test',status='SUCCEEDED',httpStatus=code,gap=False,mcpResponseSessionId=sid))
