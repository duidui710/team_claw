import base64, json, pathlib, tempfile, unittest
from collector.usage import extract, MAX_RESPONSE_BYTES
from collector.raw_batches import RawJournal
from collector.test_raw_batches import wire

def parts(raw, media='application/json'):
    return [{'part': {'location': 'RESPONSE_CLIENT', 'mediaType': media,
                     'dataBase64': base64.b64encode(raw).decode()}}]

def usage(a=7, b=3, c=10):
    return {'prompt_tokens': a, 'completion_tokens': b, 'total_tokens': c}

class UsageTest(unittest.TestCase):
    def test_zero_missing_and_invalid_are_distinct(self):
        self.assertEqual(extract(parts(json.dumps({'usage': usage(0,0,0)}).encode()))['state'], 'MEASURED')
        for body in ({}, {'usage':usage(-1,3,2)}, {'usage':usage(True,3,4)}, {'usage':usage(1.0,3,4)}, {'usage':usage(7,3,11)}):
            self.assertEqual(extract(parts(json.dumps(body).encode()))['state'], 'PENDING_USAGE')

    def test_sse_uses_last_complete_snapshot_not_sum(self):
        raw=b': comment\r\n\r\n'+b''.join(('data: '+json.dumps({'usage':u})+'\r\n\r\n').encode() for u in (usage(7,1,8),usage()))+b'data: [DONE]\r\n\r\n'
        result=extract(parts(raw,'text/event-stream'))
        self.assertEqual((result['inputTokens'],result['outputTokens'],result['totalTokens']),(7,3,10))

    def test_cancellation_retains_complete_usage_before_partial_tail(self):
        raw=('data: '+json.dumps({'usage':usage()})+'\n\n'+'data: {"usage":').encode()
        self.assertEqual(extract(parts(raw,'text/event-stream'))['totalTokens'],10)

    def test_malformed_and_later_invalid_usage_cannot_claim_measured(self):
        for raw in (b'not-json\n\n',('data: '+json.dumps({'usage':usage()})+'\n\ndata: '+json.dumps({'usage':usage(7,3,99)})+'\n\n').encode()):
            self.assertEqual(extract(parts(raw,'text/event-stream'))['state'],'PENDING_USAGE')

    def test_bounded_parser_does_not_truncate_into_zero(self):
        self.assertEqual(extract(parts(b'x'*(MAX_RESPONSE_BYTES+1)))['state'],'PENDING_USAGE')
        self.assertEqual(extract(parts(b'\xff'))['state'],'PENDING_USAGE')

    def test_usage_retry_preserves_original_final_and_journal_until_ack(self):
        with tempfile.TemporaryDirectory() as tmp:
            path=pathlib.Path(tmp); journal=RawJournal(path,'1'*64,usage_interfaces=['capture-review-http'])
            raw=json.dumps({'usage':usage()}).encode(); context={'applicationId':'app_test'}
            for data in (wire(**context), wire('RAW_PART',raw,location='RESPONSE_CLIENT',mediaType='application/json',**context),wire('FINAL',responseChunks=1,responseBytes=len(raw),status='UPSTREAM_ERROR',httpStatus=503,gap=False,**context)):
                self.assertTrue(journal.offer(data))
            first=[];journal.drain(lambda e:first.append(e) or e['type']!='USAGE')
            self.assertGreater(journal.status()['pendingEvents'],0)
            retry=[];RawJournal(path,'1'*64,usage_interfaces=['capture-review-http']).drain(lambda e:retry.append(e) or True)
            self.assertEqual(first,retry);self.assertEqual(retry[-1]['usage']['totalTokens'],10)
            self.assertEqual(next(e for e in retry if e['type']=='FINAL')['status'],'UPSTREAM_ERROR')
            self.assertEqual(journal.status()['pendingEvents'],0)
            self.assertEqual(retry[-1]['schemaVersion'],5)

    def test_profile_opt_in_does_not_mutate_prior_events(self):
        from collector.raw_batches import decode,events_for
        rows=[(None,p) for w in (wire(applicationId='app_test'),wire('FINAL',applicationId='app_test',status='CANCELLED',httpStatus=200,gap=True)) for p in decode(w)]
        original=events_for(rows);extended=events_for(rows,['capture-review-http'])
        self.assertEqual(original,extended[:-1]);self.assertEqual(extended[-1]['usage']['state'],'PENDING_USAGE')
        self.assertEqual(events_for(rows,['another-interface']),original)

class CachedUsageTest(unittest.TestCase):
    def parse(self, cached, media='application/json'):
        u=usage();u['prompt_tokens_details']={'cached_tokens':cached}
        raw=json.dumps({'usage':u}).encode()
        if media=='text/event-stream':raw=b'data: '+raw+b'\n\n'
        return extract(parts(raw,media),2)

    def test_measured_cached_zero_and_partial_in_json_and_sse(self):
        for media in ('application/json','text/event-stream'):
            for cached in (0,4,7):
                u=self.parse(cached,media)
                self.assertEqual((u['state'],u['cacheState'],u['cachedInputTokens'],u['uncachedInputTokens']),('MEASURED','MEASURED',cached,7-cached))

    def test_missing_invalid_cache_keeps_total_and_never_claims_zero(self):
        for cached in (None,-1,8,True,1.5,'4'):
            u=self.parse(cached)
            self.assertEqual((u['state'],u['inputTokens'],u['cacheState'],u['cachedInputTokens']),('MEASURED',7,'UNKNOWN',None))
        u=extract(parts(b'{}'),2)
        self.assertEqual((u['state'],u['cacheState'],u['inputTokens']),('PENDING_USAGE','UNKNOWN',None))

    def test_last_snapshot_owns_cached_counts_not_previous_frame(self):
        a=usage();a['prompt_tokens_details']={'cached_tokens':4}
        raw=b''.join(('data: '+json.dumps({'usage':u})+'\n\n').encode() for u in (a,usage()))
        u=extract(parts(raw,'text/event-stream'),2)
        self.assertEqual((u['totalTokens'],u['cacheState'],u['cachedInputTokens']),(10,'UNKNOWN',None))

    def test_profiles_preserve_v1_events_and_cached_fact_retry_identity(self):
        from collector.raw_batches import decode,events_for
        data=json.dumps({'usage':{**usage(),'prompt_tokens_details':{'cached_tokens':4}}}).encode()
        rows=[(None,p) for w in (wire(applicationId='app_test'),wire('RAW_PART',data,location='RESPONSE_CLIENT',mediaType='application/json',applicationId='app_test'),wire('FINAL',applicationId='app_test',status='SUCCEEDED',httpStatus=200,gap=False,responseChunks=1,responseBytes=len(data))) for p in decode(w)]
        old=events_for(rows,['capture-review-http']);new=events_for(rows,(),['capture-review-http'])
        self.assertEqual(old[:-1],new[:-1]);self.assertNotEqual(old[-1]['eventId'],new[-1]['eventId'])
        self.assertEqual(new[-1]['usage']['cachedInputTokens'],4)
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(ValueError):RawJournal(pathlib.Path(tmp),'1'*64,usage_interfaces=['x'],cache_usage_interfaces=['x'])

if __name__=='__main__': unittest.main()

class ResponseCacheFactTest(unittest.TestCase):
    def test_hit_preserves_original_response_but_never_bills_old_usage(self):
        from collector.raw_batches import decode,events_for
        raw=json.dumps({'usage':usage()}).encode()
        rows=[(None,p) for w in (wire(applicationId='app_test'),wire('RAW_PART',raw,location='RESPONSE_CLIENT',mediaType='application/json',applicationId='app_test'),wire('FINAL',applicationId='app_test',status='SUCCEEDED',httpStatus=200,gap=False,responseChunks=1,responseBytes=len(raw),responseCacheStatus='HIT')) for p in decode(w)]
        for profiles in (([],[]),(['capture-review-http'],[]),([],['capture-review-http'])):
            result=events_for(rows,*profiles);facts=[e for e in result if e['type']=='USAGE']
            self.assertEqual(len(facts),1);self.assertEqual(facts[0]['usage']['state'],'MODEL_NOT_CALLED');self.assertIsNone(facts[0]['usage']['totalTokens'])
            self.assertEqual(base64.b64decode(next(e for e in result if e['type']=='BODY_PART')['part']['dataBase64']),raw)
            self.assertNotIn('responseCacheStatus',next(e for e in result if e['type']=='FINAL'))
    def test_hit_is_only_allowed_on_successful_final(self):
        from collector.raw_batches import decode
        for packet in (wire(responseCacheStatus='HIT'),wire('FINAL',status='UPSTREAM_ERROR',httpStatus=503,gap=False,responseCacheStatus='HIT'),wire('FINAL',status='SUCCEEDED',httpStatus=200,gap=False,responseCacheStatus='MISS')):
            with self.assertRaises(ValueError):decode(packet)

class UnconfirmedResponseCacheTest(unittest.TestCase):
    def test_unconfirmed_source_never_reuses_cached_usage_with_any_profile(self):
        from collector.raw_batches import decode,events_for
        raw=json.dumps({'usage':usage()}).encode()
        rows=[(None,p) for w in (wire(applicationId='app_test'),wire('RAW_PART',raw,location='RESPONSE_CLIENT',mediaType='application/json',applicationId='app_test'),wire('FINAL',applicationId='app_test',status='SUCCEEDED',httpStatus=200,gap=False,responseChunks=1,responseBytes=len(raw),responseCacheStatus='UNCONFIRMED')) for p in decode(w)]
        for profiles in (([],[]),(['capture-review-http'],[]),([],['capture-review-http'])):
            result=events_for(rows,*profiles);facts=[e for e in result if e['type']=='USAGE'];self.assertEqual(len(facts),1);self.assertEqual(facts[0]['usage']['state'],'PENDING_USAGE');self.assertIsNone(facts[0]['usage']['inputTokens']);self.assertEqual(base64.b64decode(next(e for e in result if e['type']=='BODY_PART')['part']['dataBase64']),raw)
