import datetime as dt
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from .native_observation import Observations, tool_outcome
from .observation_shipper import collect, deliver, destination, reconcile_manifest, Source, SourceError, sources_from_file, state

now=dt.datetime.now(dt.UTC)-dt.timedelta(seconds=15)


def binding(route, family, **kw):
    return dict(gateway='local',route=route,capability='cap_'+route,interface='iface_'+route,revision='rev_'+route,family=family,
                valid_from=(now-dt.timedelta(days=1)).isoformat(),valid_until=(now+dt.timedelta(days=1)).isoformat(),policy='METADATA_ONLY',**kw)


def access(route, **kw):
    return dict({'route_name': route, 'start_time':now.isoformat(), 'response_flags':'-', 'response_code':200, 'duration':17},**kw)


class ObservationTests(unittest.TestCase):
    def setUp(self):
        self.adapter=Observations.from_config([binding('http','HTTP',consumers={'actual-consumer':'app_allowed'}),
          binding('chat','MODEL',model='selected',token_usage=True),binding('mcp','MCP')])

    def test_http_scope_flags_and_no_sensitive_fields(self):
        statuses=[({'response_code':403},'DENIED'),({'response_flags':'DC','response_code':0},'CANCELLED'),
                  ({'response_flags':'UF','response_code':503},'UPSTREAM_ERROR'),({'response_code':0},'INCOMPLETE')]
        for fields, expected in statuses:
            evt=self.adapter.event('local',access('http',**fields,**{'x-mse-consumer':'actual-consumer','body':'private','path':'/abc?key=SECRET'}),'stable:1')
            self.assertEqual(expected,evt['status']); self.assertIsNone(evt['applicationId'])
            self.assertNotIn('SECRET',json.dumps(evt)); self.assertNotIn('private',json.dumps(evt))
        self.assertEqual('app_allowed',self.adapter.event('local',access('http'),'stable:1',trusted_consumer='actual-consumer')['applicationId'])
        self.assertIsNone(self.adapter.event('unknown',access('http'),'stable:1'))
        self.assertIsNone(self.adapter.event('local',access('unmapped'),'stable:1'))
        with self.assertRaises(ValueError): self.adapter.event('local',access('http',response_code=600),'stable:1')

    def test_chat_counts_and_known_model_only(self):
        for tokens, expected in [(dict(input_token=7,output_token=3,total_token=10),10),
                                 (dict(input_token=0,output_token=0,total_token=0),0),
                                 (dict(input_token=7,output_token=3,total_token=11),None),
                                 (dict(input_token=7),None)]:
            event=self.adapter.event('local',access('chat',ai_log=json.dumps(dict(model='selected',**tokens,content='private'))),'stable:22')
            self.assertEqual(expected,(event['usage'] or {}).get('totalTokens')); self.assertNotIn('private',json.dumps(event))
        self.assertIsNone(self.adapter.event('local',access('chat',ai_log={'model':'unknown'}),'stable:1'))
        self.assertIsNone(self.adapter.event('local',access('chat',ai_log='-'),'stable:1'))

    def test_mcp_tool_not_transport(self):
        self.assertIsNone(self.adapter.event('local',access('mcp'),'stable:2'))
        self.assertIsNone(self.adapter.event('local',access('mcp',method='tools/list'),'stable:2',source='MCP_TOOL'))
        for result,outcome in [({'result':{'isError':True}},'TOOL_ERROR'),({'error':{'code':-32000}},'RPC_ERROR'),
                               ({'result':{}},'RESULT'),({'result':{'isError':'true'}},'INCOMPLETE')]:
            observed=tool_outcome(dict(jsonrpc='2.0',id=8,**result),8)
            self.assertEqual(outcome,observed)
            event=self.adapter.event('local',access('mcp',method='tools/call',outcome=observed,tool='read_record'),'mcp:2',source='MCP_TOOL')
            self.assertEqual(outcome,event['metadata']['mcpOutcome']); self.assertIsNone(event['usage'])
        self.assertEqual('INCOMPLETE',tool_outcome({'jsonrpc':'2.0','id':'8','result':{}},8))

    def test_binding_windows_and_no_shared_route_guessing(self):
        with self.assertRaises(ValueError): Observations.from_config([binding('http','HTTP')]*2)
        with self.assertRaises(ValueError): Observations.from_config([binding('http','HTTP') | {'policy':'FULL_ORIGINAL'}])
        future= binding('future','HTTP') | {'valid_from':(now+dt.timedelta(hours=1)).isoformat()}
        self.assertIsNone(Observations.from_config([future]).event('local',access('future'),'stable:1'))
        adapter=Observations.from_config([binding('one','MODEL',model=m) | {'interface':m} for m in ('model_a','model_b')])
        self.assertEqual('model_b',adapter.event('local',access('one',ai_log={'model':'model_b'}),'stable:1')['interfaceId'])


class ShipperTests(unittest.TestCase):
    def setUp(self):
        folder=TemporaryDirectory();self.addCleanup(folder.cleanup)
        self.root=Path(folder.name);self.path=self.root/'gateway.log';self.adapter=Observations.from_config([binding('http','HTTP')]);self.line=json.dumps(access('http',body='never written')).encode()

    def ingest(self,db,fmt='access-jsonl'):
        return collect(db,self.adapter,'local','pod-uid.0',self.path,fmt)

    def test_checkpoint_restart_and_backend_failure_keeps_fact(self):
        self.path.write_bytes(self.line+b'\n'+self.line)
        with state(self.root/'state') as db:
            self.assertEqual((1,1,len(self.line)+1),self.ingest(db))
            self.assertNotIn('never written',db.execute('SELECT event FROM pending').fetchone()[0])
            with self.assertRaises(SourceError): deliver(db,destination('http://127.0.0.1:1'),'v'*32)
        with self.path.open('ab') as f: f.write(b'\n')
        with state(self.root/'state') as db:
            self.assertEqual((1,1,2*(len(self.line)+1)),self.ingest(db))
            self.assertEqual(0,self.ingest(db)[0]); self.assertEqual(2,db.execute('SELECT COUNT(*) FROM pending').fetchone()[0])
            self.path.write_bytes(b'')
            with self.assertRaises(SourceError): self.ingest(db)

    def test_cri_partial_does_not_advance_until_full_message(self):
        prefix=b'2026-12-14T00:00:00Z stdout '
        before=prefix+b'F '+self.line+b'\n'
        self.path.write_bytes(before+prefix+b'P '+self.line[:12]+b'\n')
        with state(self.root/'state') as db:
            self.assertEqual((1,1,len(before)),self.ingest(db,'cri-access'))
            self.assertEqual((0,0,len(before)),self.ingest(db,'cri-access'))
        with self.path.open('ab') as f:
            f.write(prefix.replace(b'stdout',b'stderr')+b'F diagnostics\n'+prefix+b'F '+self.line[12:]+b'\n')
        with state(self.root/'state') as db:
            self.assertEqual((1,1,self.path.stat().st_size),self.ingest(db,'cri-access'))
            self.assertEqual(2,db.execute('SELECT COUNT(*) FROM pending').fetchone()[0])

    def test_rotation_keeps_cursor_on_renamed_segment_and_rejects_reuse(self):
        self.path.write_bytes(self.line+b'\n')
        with state(self.root/'state') as db:
            self.assertEqual(1,self.ingest(db)[1])
            rotated=self.path.rename(self.root/'gateway.log.rotated')
            self.path.write_bytes(self.line+b'\n')
            with self.assertRaises(SourceError): self.ingest(db)
            self.assertEqual(0,collect(db,self.adapter,'local','pod-uid.0',rotated,'access-jsonl')[1])
            self.assertEqual(1,collect(db,self.adapter,'local','pod-uid.1',self.path,'access-jsonl')[1])

    def test_manifest_only_retires_after_a_durable_final_checkpoint(self):
        row=self.line+b'\n'
        self.path.write_bytes(row+row)
        base=('local','pod-uid.0',self.path,'access-jsonl')
        with state(self.root/'state') as db:
            reconcile_manifest(db,[Source(*base)])
            self.assertEqual(1,collect(db,self.adapter,*base,batch=1)[1])
            with self.assertRaisesRegex(SourceError,'before its final checkpoint'):
                reconcile_manifest(db,[])
        rotated=self.path.rename(self.root/'gateway.log.rotated')
        sealed=Source('local','pod-uid.0',rotated,'access-jsonl',len(row)*2)
        with state(self.root/'state') as db:
            reconcile_manifest(db,[sealed])
            with self.assertRaisesRegex(SourceError,'before its final checkpoint'):
                reconcile_manifest(db,[])
            self.assertEqual((1,1,len(row)*2),collect(db,self.adapter,'local','pod-uid.0',rotated,'access-jsonl',final_bytes=sealed.final_bytes))
        with state(self.root/'state') as db:
            reconcile_manifest(db,[])
            rotated.unlink()
            self.assertEqual(2,db.execute('SELECT COUNT(*) FROM pending').fetchone()[0])
            with self.assertRaisesRegex(SourceError,'cannot be reused'):
                reconcile_manifest(db,[sealed])

    def test_seal_needs_validation_even_if_declared_size_is_prior_offset(self):
        row=self.line+b'\n'
        self.path.write_bytes(row+row)
        base=('local','pod-uid.0',self.path,'access-jsonl')
        with state(self.root/'state') as db:
            reconcile_manifest(db,[Source(*base)])
            collect(db,self.adapter,*base,batch=1)
            reconcile_manifest(db,[Source(*base,len(row))])
            with self.assertRaisesRegex(SourceError,'declared size'):
                collect(db,self.adapter,*base,final_bytes=len(row))
            with self.assertRaisesRegex(SourceError,'before its final checkpoint'):
                reconcile_manifest(db,[])
            with self.assertRaisesRegex(SourceError,'changed a sealed source'):
                reconcile_manifest(db,[Source(*base,len(row)*2)])

    def test_sealed_torn_cri_fragment_cannot_be_retired(self):
        prefix=b'2026-12-14T00:00:00Z stdout '
        raw=prefix+b'F '+self.line+b'\n'+prefix+b'P '+self.line[:12]+b'\n'
        self.path.write_bytes(raw)
        base=('local','pod-uid.0',self.path,'cri-access')
        with state(self.root/'state') as db:
            reconcile_manifest(db,[Source(*base,len(raw))])
            with self.assertRaisesRegex(SourceError,'incomplete final record'):
                collect(db,self.adapter,*base,final_bytes=len(raw))
            self.assertEqual(0,db.execute('SELECT COUNT(*) FROM pending').fetchone()[0])
            with self.assertRaisesRegex(SourceError,'before its final checkpoint'):
                reconcile_manifest(db,[])

    def test_manifest_rejects_double_read_and_invalid_size(self):
        manifest=self.root/'manifest.json'
        row=dict(gateway='local',segment='first',input=str(self.path),format='cri-access',final_bytes=0)
        manifest.write_text(json.dumps([row]))
        self.assertEqual(0,sources_from_file(manifest)[0].final_bytes)
        for invalid in ([row,row|{'segment':'second'}], [row|{'final_bytes':True}], [row|{'final_bytes':None}]):
            manifest.write_text(json.dumps(invalid))
            with self.assertRaises(SourceError):
                sources_from_file(manifest)

    def test_forbid_cleartext_off_host_and_credentials_in_url(self):
        for url in ('http://example.test','https://user:pass@example.test','https://example.test/internal','file:///tmp/socket'):
            with self.assertRaises(SourceError): destination(url)

if __name__=='__main__':
    unittest.main()
