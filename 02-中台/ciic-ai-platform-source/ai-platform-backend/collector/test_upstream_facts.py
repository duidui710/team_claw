import unittest
from collector.raw_batches import decode,events_for
from collector.test_raw_batches import wire
from collector.usage import stream_output_timing
class UpstreamFactsTest(unittest.TestCase):
 def rows(self,**facts):
  return [(str(n),p) for n,p in enumerate(decode(wire('START'))+decode(wire('FINAL',status='INCOMPLETE',httpStatus=200,gap=False,**facts)))]
 def test_actual_final_facts_survive_as_metadata_without_synthetic_deployment(self):
  e=events_for(self.rows(upstreamCluster='outbound|18883||platform-ai-abc.dns',responseCodeDetails='upstream_reset_after_response_started',upstreamAttempts=1))[-1]
  self.assertEqual(e['metadata']['upstreamAttempts'],1);self.assertEqual(e['metadata']['responseCodeDetails'],'upstream_reset_after_response_started');self.assertNotIn('deploymentId',e['metadata']);self.assertEqual(e['status'],'INCOMPLETE')
 def test_missing_upstream_properties_remain_missing(self):
  self.assertNotIn('upstreamAttempts',events_for(self.rows())[-1]['metadata'])
 def test_gateway_timings_survive_delivery_and_preserve_zero_first_body(self):
  terminal=events_for(self.rows(durationMs=510,firstBodyMs=0))[-1]
  self.assertEqual(terminal['metadata']['durationMs'],510)
  self.assertEqual(terminal['metadata']['firstBodyMs'],0)
  self.assertNotIn('responseBytes',terminal['metadata'])
  self.assertNotIn('durationMs',events_for(self.rows())[-1]['metadata'])
 def test_gateway_timings_validate_terminal_boundary(self):
  for bad in [{'durationMs':True},{'durationMs':-1},{'durationMs':86_400_001},{'firstBodyMs':0},{'durationMs':10,'firstBodyMs':11}]:
   with self.assertRaises(ValueError):self.rows(**bad)
  with self.assertRaises(ValueError):decode(wire('START',durationMs=50))
 def test_facts_are_bounded_and_terminal_only(self):
  for f in [{'upstreamAttempts':True},{'upstreamAttempts':-1},{'upstreamAttempts':17},{'upstreamCluster':'a'*257},{'responseCodeDetails':'bad\nvalue'}]:
   with self.assertRaises(ValueError):self.rows(**f)
  with self.assertRaises(ValueError):decode(wire('START',upstreamAttempts=1))
 def test_stream_timings_are_derived_from_delivered_content_and_ignore_usage_tail(self):
  parts=[
      (b'data: {"choices":[{"delta":{"role":"assistant"}}]}\r\n\r\n',30),
      (b'data: {"choices":[{"delta":{"reasoning_content":',70),
      (b'"think"}}]}\r\n\r\n',90),
      (b'data: {"choices":[{"delta":{"content":"answer"},"finish_reason":"stop"}]}\n\n',210),
      (b'data: {"usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10}}\n\n',520),
      (b'data: [DONE]\n\n',540),
  ]
  app={'applicationId':'app_test'}
  packets=[wire(**app)]+[
      wire('RAW_PART',body,location='RESPONSE_CLIENT',mediaType='text/event-stream',sequence=index,responseChunkMs=stamp,**app)
      for index,(body,stamp) in enumerate(parts)
  ]
  packets.append(wire('FINAL',durationMs=550,firstBodyMs=30,status='SUCCEEDED',httpStatus=200,gap=False,
       responseChunks=len(parts),responseBytes=sum(len(body) for body,_ in parts),**app))
  events=events_for([(None,row) for packet in packets for row in decode(packet)],['capture-review-http'])
  final=next(event for event in events if event['type']=='FINAL')
  self.assertEqual(final['metadata']['firstOutputMs'],90)
  self.assertEqual(final['metadata']['outputSpanMs'],120)
  self.assertEqual(events[-1]['usage']['outputTokens'],3)
  self.assertEqual(stream_output_timing([(b''.join(body for body,_ in parts),90)],550),{'firstOutputMs':90})
  self.assertEqual(stream_output_timing([*parts[:-1],(parts[-1][0],None)],550),{})
  self.assertEqual(stream_output_timing(parts,500),{})
  with self.assertRaises(ValueError):
   decode(wire('RAW_PART',b'{}',location='RESPONSE_CLIENT',mediaType='application/json',responseChunkMs=3))
