"""Exact, independent originals and authoritative upstream usage after transformation."""
import base64,json,pathlib,tempfile,unittest
from collector.raw_batches import RawJournal,decode,events_for,FOUR_VIEWS
from collector.test_raw_batches import wire

class FourViewsTest(unittest.TestCase):
    locations=('REQUEST_CLIENT','REQUEST_UPSTREAM','RESPONSE_UPSTREAM','RESPONSE_CLIENT')
    def packets(self, missing=None, upstream=b'{"usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10}}', cache=None):
        bodies=[b'{"file":"YWJj","input":"client"}',b'{"file":"YWJj","input":"upstream"}',upstream,b'{"usage":{"prompt_tokens":900,"completion_tokens":100,"total_tokens":1000}}']
        fields={'applicationId':'app_test','captureViews':FOUR_VIEWS}
        packets=[wire(**fields)]
        for location,body in zip(self.locations,bodies):
            if location!=missing:packets.append(wire('RAW_PART',body,location=location,mediaType='application/json',**fields))
        counters={}
        for prefix,body in zip(('request','requestUpstream','responseUpstream','response'),bodies):
            counters[prefix+'Chunks']=1;counters[prefix+'Bytes']=len(body)
        packets.append(wire('FINAL',status='SUCCEEDED',httpStatus=200,gap=False,**counters,**fields,**({'responseCacheStatus':cache} if cache else {})))
        return packets,bodies
    def events(self, packets):
        return events_for([(None,p) for w in packets for p in decode(w)],['capture-review-http'])
    def test_four_exact_originals_independent_ids_and_usage(self):
        packets,bodies=self.packets();events=self.events(packets)
        parts=[e['part'] for e in events if e['type']=='BODY_PART']
        self.assertEqual([p['contentId'] for p in parts],['request','response','request-upstream','response-upstream'])
        actual={p['location']:base64.b64decode(p['dataBase64']) for p in parts}
        self.assertEqual(actual,dict(zip(self.locations,bodies)))
        self.assertEqual(events[-1]['usage']['totalTokens'],10)
        self.assertEqual(next(e for e in events if e['type']=='FINAL')['captureState'],'COMPLETE')
    def test_missing_upstream_never_complete_or_fallback_to_client(self):
        events=self.events(self.packets(missing='RESPONSE_UPSTREAM')[0])
        self.assertNotIn('FINAL',[e['type'] for e in events]);self.assertNotIn('USAGE',[e['type'] for e in events])
        events=self.events(self.packets(upstream=b'{}')[0]);self.assertEqual(events[-1]['usage']['state'],'PENDING_USAGE')
    def test_restart_retry_preserves_all_originals_encrypted_and_ids(self):
        packets,bodies=self.packets()
        with tempfile.TemporaryDirectory() as tmp:
            path=pathlib.Path(tmp);journal=RawJournal(path,'1'*64,usage_interfaces=['capture-review-http'])
            for w in packets:self.assertTrue(journal.offer(w))
            for f in path.iterdir():
                for body in bodies:self.assertNotIn(body,f.read_bytes())
            first=[];journal.drain(lambda e:first.append(e) or e['type']!='USAGE')
            self.assertGreater(journal.status()['pendingEvents'],0)
            retry=[];RawJournal(path,'1'*64,usage_interfaces=['capture-review-http']).drain(lambda e:retry.append(e) or True)
            self.assertEqual(first,retry);self.assertEqual(journal.status()['pendingEvents'],0)
    def test_undeclared_views_and_incomplete_manifest_rejected(self):
        with self.assertRaises(ValueError):decode(wire('RAW_PART',b'{}',location='REQUEST_UPSTREAM',mediaType='application/json'))
        with self.assertRaises(ValueError):decode(wire('FINAL',captureViews=FOUR_VIEWS,status='SUCCEEDED',httpStatus=200,gap=False))
        for bad in ('NEW_VERSION',True,None):
            with self.assertRaises(ValueError):decode(wire(captureViews=bad))
    def test_mode_cannot_change_mid_call_and_views_cannot_collide(self):
        packets,_=self.packets();packets[0]=wire(applicationId='app_test')
        with self.assertRaises(ValueError):self.events(packets)
        packets,_=self.packets();ids=[p['eventId'] for w in packets for p in decode(w)]
        self.assertEqual(len(ids),len(set(ids)))
    def test_cache_hit_still_has_no_model_cost(self):
        events=self.events(self.packets(cache='HIT')[0]);self.assertEqual(events[-1]['usage']['state'],'MODEL_NOT_CALLED');self.assertIsNone(events[-1]['usage']['totalTokens'])
    def test_separate_observer_manifest_waits_and_merges_without_mixing(self):
        packets,bodies=self.packets()
        rows=[p for w in packets for p in decode(w)]
        for p in rows:p['meta']['upstreamCaptureExpected']=True
        final=rows[-1];upstream=json.loads(json.dumps(final));upstream['meta']['type']='UPSTREAM_FINAL'
        for prefix in ('request','response'):
            upstream['meta'][prefix+'Chunks']=0;upstream['meta'][prefix+'Bytes']=0
        for prefix in ('requestUpstream','responseUpstream'):
            final['meta'][prefix+'Chunks']=0;final['meta'][prefix+'Bytes']=0
        waiting=events_for([(None,p) for p in rows],['capture-review-http'])
        self.assertNotIn('FINAL',[e['type'] for e in waiting])
        done=events_for([(None,p) for p in rows+[upstream]],['capture-review-http'])
        self.assertEqual(done[-1]['usage']['totalTokens'],10)
        self.assertEqual(len(next(e for e in done if e['type']=='FINAL')['partManifest']),4)
        upstream['meta']['gap']=True
        done=events_for([(None,p) for p in rows+[upstream]],['capture-review-http'])
        self.assertEqual(next(e for e in done if e['type']=='FINAL')['captureState'],'PARTIAL')
    def test_explicit_unreached_observer_finalizes_partial_without_fake_originals(self):
        fields={'applicationId':'app_test','captureViews':FOUR_VIEWS,'upstreamCaptureExpected':True}
        counters={p+s:0 for p in ('requestUpstream','responseUpstream') for s in ('Chunks','Bytes')}
        packets=[wire(**fields),wire('FINAL',status='DENIED',httpStatus=401,gap=True,**counters,**fields)]
        events=self.events(packets)
        final=next(e for e in events if e['type']=='FINAL')
        self.assertEqual(final['captureState'],'PARTIAL');self.assertNotIn('partManifest',final)
        self.assertEqual(events[-1]['usage']['state'],'PENDING_USAGE')
    def test_partial_upstream_sse_usage_is_retained_on_cancel(self):
        from collector.usage import extract
        raw=b'data: {"usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10}}\n\ndata: {'
        parts=[{'part':{'location':'RESPONSE_UPSTREAM','mediaType':'text/event-stream','dataBase64':base64.b64encode(raw).decode()}}]
        self.assertEqual(extract(parts,location='RESPONSE_UPSTREAM')['totalTokens'],10)
        self.assertEqual(extract(parts)['state'],'PENDING_USAGE')
    def test_no_upstream_static_reply_has_only_actual_client_originals(self):
        packets,bodies=self.packets();rows=[p for w in packets for p in decode(w)]
        rows=[p for p in rows if p['meta'].get('location') not in ('REQUEST_UPSTREAM','RESPONSE_UPSTREAM')]
        for p in rows:p['meta']['upstreamCaptureExpected']=False
        for prefix in ('requestUpstream','responseUpstream'):
            rows[-1]['meta'][prefix+'Chunks']=0;rows[-1]['meta'][prefix+'Bytes']=0
        result=events_for([(None,p) for p in rows],[])
        final=next(e for e in result if e['type']=='FINAL')
        self.assertEqual(final['captureState'],'COMPLETE')
        self.assertEqual({p['location'] for p in final['partManifest']},{'REQUEST_CLIENT','RESPONSE_CLIENT'})
        self.assertNotIn('USAGE',[e['type'] for e in result])

    def test_separate_cache_hit_completes_only_actual_views_without_waiting_for_upstream(self):
        packets,_=self.packets(cache='HIT');rows=[p for w in packets for p in decode(w)]
        rows=[p for p in rows if p['meta'].get('location') not in ('REQUEST_UPSTREAM','RESPONSE_UPSTREAM')]
        for p in rows:p['meta']['upstreamCaptureExpected']=True
        for prefix in ('requestUpstream','responseUpstream'):
            rows[-1]['meta'][prefix+'Chunks']=0;rows[-1]['meta'][prefix+'Bytes']=0
        result=events_for([(None,p) for p in rows],['capture-review-http'])
        final=next(e for e in result if e['type']=='FINAL')
        self.assertEqual(final['captureState'],'COMPLETE')
        self.assertEqual({p['location'] for p in final['partManifest']},{'REQUEST_CLIENT','RESPONSE_CLIENT'})
        self.assertEqual(result[-1]['usage']['state'],'MODEL_NOT_CALLED')
        rows[-1]['meta']['responseCacheStatus']='UNCONFIRMED'
        result=events_for([(None,p) for p in rows],['capture-review-http'])
        self.assertEqual(next(e for e in result if e['type']=='FINAL')['captureState'],'PARTIAL')
        self.assertEqual(result[-1]['usage']['state'],'PENDING_USAGE')

    def cache_packets(self, gap=False):
        fields={'applicationId':'app_test','captureViews':FOUR_VIEWS,'upstreamCaptureExpected':True}
        request=b'{"file":"YWJj","sample":"cache-durable"}'
        response=b'{"result":"cached","usage":{"total_tokens":99}}'
        counters={prefix+suffix:0 for prefix in ('requestUpstream','responseUpstream') for suffix in ('Chunks','Bytes')}
        return [wire(**fields),wire('RAW_PART',request,location='REQUEST_CLIENT',mediaType='application/json',**fields),wire('RAW_PART',response,location='RESPONSE_CLIENT',mediaType='application/json',**fields),wire('FINAL',status='SUCCEEDED',httpStatus=200,gap=gap,responseCacheStatus='HIT',requestChunks=1,requestBytes=len(request),responseChunks=1,responseBytes=len(response),**counters,**fields)],request,response

    def test_cache_hit_restart_retry_keeps_exact_originals_and_event_identity(self):
        packets,request,response=self.cache_packets()
        with tempfile.TemporaryDirectory() as tmp:
            path=pathlib.Path(tmp);journal=RawJournal(path,'2'*64,usage_interfaces=['capture-review-http'])
            for packet in packets:self.assertTrue(journal.offer(packet))
            first=[];journal.drain(lambda e:first.append(e) or e['type']!='FINAL')
            self.assertGreater(journal.status()['pendingEvents'],0)
            for file in path.iterdir():
                self.assertNotIn(request,file.read_bytes());self.assertNotIn(response,file.read_bytes())
            retry=[];RawJournal(path,'2'*64,usage_interfaces=['capture-review-http']).drain(lambda e:retry.append(e) or True)
            self.assertEqual(first,retry[:len(first)])
            actual={e['part']['location']:base64.b64decode(e['part']['dataBase64']) for e in retry if e['type']=='BODY_PART'}
            self.assertEqual(actual,{'REQUEST_CLIENT':request,'RESPONSE_CLIENT':response})
            self.assertEqual(next(e for e in retry if e['type']=='FINAL')['captureState'],'COMPLETE')
            self.assertEqual(next(e for e in retry if e['type']=='USAGE')['usage']['state'],'MODEL_NOT_CALLED')
            self.assertEqual(RawJournal(path,'2'*64).status()['pendingEvents'],0)

    def test_confirmed_cache_hit_does_not_hide_real_capture_gap(self):
        packets,_,_=self.cache_packets(gap=True);events=self.events(packets)
        self.assertEqual(next(e for e in events if e['type']=='FINAL')['captureState'],'PARTIAL')
        self.assertEqual(next(e for e in events if e['type']=='USAGE')['usage']['state'],'MODEL_NOT_CALLED')



    def local_mcp_packets(self,gap=False):
        packets,request,response=self.cache_packets(gap)
        rows=[p for w in packets for p in decode(w)]
        final=rows[-1]['meta'];final.pop('responseCacheStatus');final.update(localReplyNoUpstream=True,responseCodeDetails='via_wasm::review.owned::mcp:owned:initialize')
        encoded=[]
        for p in rows:
            meta=dict(p['meta']);body=base64.b64decode(p['dataBase64']);kind=meta.pop('type');meta.pop('size');encoded.append(wire(kind,body,**meta))
        return encoded,request,response

    def test_local_mcp_exact_originals_no_upstream_no_model_usage(self):
        packets,request,response=self.local_mcp_packets();events=events_for([(None,p) for w in packets for p in decode(w)],[])
        self.assertEqual(next(e for e in events if e['type']=='FINAL')['captureState'],'COMPLETE')
        self.assertEqual({e['part']['location']:base64.b64decode(e['part']['dataBase64']) for e in events if e['type']=='BODY_PART'},{'REQUEST_CLIENT':request,'RESPONSE_CLIENT':response})
        self.assertNotIn('USAGE',[e['type'] for e in events])
        packets,_,_=self.local_mcp_packets(True)
        events=events_for([(None,p) for w in packets for p in decode(w)],[])
        self.assertEqual(next(e for e in events if e['type']=='FINAL')['captureState'],'PARTIAL')

    def test_local_mcp_conflicting_upstream_rejected(self):
        packets,_,_=self.local_mcp_packets();rows=[p for w in packets for p in decode(w)]
        up=json.loads(json.dumps(rows[-1]));up['meta'].pop('localReplyNoUpstream');up['meta'].pop('responseCodeDetails');up['meta']['type']='UPSTREAM_FINAL'
        with self.assertRaises(ValueError):events_for([(None,p) for p in rows+[up]],[])
        rows.append(decode(wire('RAW_PART',b'{}',applicationId='app_test',captureViews=FOUR_VIEWS,upstreamCaptureExpected=True,location='REQUEST_UPSTREAM',mediaType='application/json'))[0])
        with self.assertRaises(ValueError):events_for([(None,p) for p in rows],[])

    def test_local_mcp_flag_not_accepted_from_nonterminal_packets(self):
        with self.assertRaises(ValueError):decode(wire(localReplyNoUpstream=True,captureViews=FOUR_VIEWS,upstreamCaptureExpected=True,responseCodeDetails='via_wasm::owned'))

    def test_local_mcp_restart_replay_keeps_originals(self):
        packets,request,response=self.local_mcp_packets()
        with tempfile.TemporaryDirectory() as tmp:
            path=pathlib.Path(tmp);journal=RawJournal(path,'3'*64)
            for packet in packets:self.assertTrue(journal.offer(packet))
            first=[];journal.drain(lambda e:first.append(e) or e['type']!='FINAL')
            retry=[];RawJournal(path,'3'*64).drain(lambda e:retry.append(e) or True)
            self.assertEqual(first,retry);self.assertEqual(journal.status()['pendingEvents'],0)
            self.assertEqual(next(e for e in retry if e['type']=='FINAL')['captureState'],'COMPLETE')

if __name__=='__main__':unittest.main()
