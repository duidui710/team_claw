import base64,hashlib,json,unittest
from collector.content_events import parts,final

class ContentEventsTest(unittest.TestCase):
    def start(self):return {'callId':'fixture-call','eventId':'fixture-start','type':'START','metadata':{'Authorization':'header-secret'}}
    def test_scrub_precedes_encoding_even_across_chunk_boundaries(self):
        events,manifest=parts(self.start(),'request',{'password':'body-secret','nested':{'Authorization':'Bearer key-secret'},'text':'legitimate content'},chunk_bytes=8)
        serialized=json.dumps(events)
        for secret in ('header-secret','body-secret','key-secret'):self.assertNotIn(secret,serialized)
        raw=b''.join(base64.b64decode(e['part']['dataBase64']) for e in events)
        value=json.loads(raw);self.assertEqual(value['password'],'[REDACTED]');self.assertEqual(value['text'],'legitimate content')
        self.assertEqual(hashlib.sha256(raw).hexdigest(),manifest['sha256'])
        self.assertEqual(len({e['eventId'] for e in events}),len(events))
        self.assertNotIn('header-secret',json.dumps(final(self.start(),[manifest])))
    def test_raw_content_requires_explicit_privacy_contract(self):
        for value in ('raw text',b'raw bytes'):
            with self.assertRaises(ValueError):parts(self.start(),'request',value)
    def test_chunk_and_content_limits_are_enforced(self):
        with self.assertRaises(ValueError):parts(self.start(),'request',b'x',privacy_applied=True,chunk_bytes=65537)
        with self.assertRaises(ValueError):parts(self.start(),'request',b'x'*1025,privacy_applied=True,chunk_bytes=1)
if __name__=='__main__':unittest.main()
