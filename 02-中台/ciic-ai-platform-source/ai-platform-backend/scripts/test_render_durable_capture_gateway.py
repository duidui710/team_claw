import unittest
from copy import deepcopy
from render_durable_capture_gateway import bundle
from durable_capture_router_guard import STATE_KEY


class StrictGatewayRenderTest(unittest.TestCase):
    def setUp(self):
        self.settings = {'namespace':'higress-durable', 'managedBy':'ai-platform',
            'dedicatedGatewaySelector':{'app':'dedicated', 'platform.ciic.com/dedicated-durable-capture':'true'},
            'artifactUrl':'https://artifacts.example.net/sha/' + 'a'*64 + '.wasm',
            'collectorServiceDns':'ai-platform-collector-durable.capture.svc.cluster.local',
            'routes':[{'ingress':'sample', 'envoyRoute':'sample','interface_id':'iface','capability_id':'cap',
                       'revision_id':'rev','protocol':'MODEL'}]}

    def test_native_gate_and_explicit_mtls_scoped_pair(self):
        gate, client, upstream = bundle(self.settings)['items']
        self.assertEqual(gate['kind'], 'EnvoyFilter')
        guard, tls = gate['spec']['configPatches']
        self.assertEqual(guard['match']['listener']['filterChain']['filter']['subFilter']['name'], 'envoy.filters.http.router')
        rules = guard['patch']['value']['typed_config']['rules']
        self.assertEqual(rules['action'], 'ALLOW')
        self.assertEqual(rules['policies']['committed_capture']['principals'],
                         [{'filter_state': {'key': STATE_KEY,'string_match': {'exact': 'committed'}}}])
        transport = tls['patch']['value']['transport_socket']['typed_config']
        self.assertEqual(transport['sni'], self.settings['collectorServiceDns'])
        ctx = transport['common_tls_context']
        self.assertEqual(ctx['validation_context']['match_typed_subject_alt_names'][0]['matcher']['exact'],transport['sni'])
        self.assertEqual(len(ctx['tls_certificates']), 1)
        a, b = client['spec'], upstream['spec']
        self.assertEqual([a['phase'], b['phase']], ['AUTHN','STATS'])
        for spec in (a,b):
            self.assertTrue(spec['defaultConfigDisable'])
            self.assertNotIn('defaultConfig',spec)
            self.assertEqual(spec['failStrategy'],'FAIL_CLOSE')
            self.assertEqual(spec['sha256'],'a'*64)
            self.assertEqual(spec['matchRules'][0]['ingress'],['sample'])
            self.assertTrue(spec['matchRules'][0]['config']['durable_ack'])
            self.assertEqual(spec['matchRules'][0]['config']['collector_cluster'],tls['patch']['value']['name'])
        self.assertEqual(a['matchRules'][0]['config']['native_routes'],b['matchRules'][0]['config']['native_routes'])

    def test_rejects_shared_workload_mutable_artifact_legacy_writer_and_route_ambiguity(self):
        for k,v in [('dedicatedGatewaySelector',{'app':'existing'}), ('artifactUrl','https://artifacts.example.net/plugin.wasm'),
                    ('collectorServiceDns','ai-platform-collector.capture.svc.cluster.local')]:
            bad = self.settings | {k:v}
            with self.subTest(k=k), self.assertRaises(ValueError):
                bundle(bad)
        for name in ('sample-other','sample/router'):
            bad=deepcopy(self.settings)
            bad['routes'][0]['envoyRoute']=name
            with self.assertRaises(ValueError):
                bundle(bad)
        bad = deepcopy(self.settings)
        bad['routes'] *= 2
        with self.assertRaises(ValueError):
            bundle(bad)
