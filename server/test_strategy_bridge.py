import json
import unittest
import test_backend as backend
from ai import kin_input
from store import ApiError

class Bridge(backend.ServiceTest):
    # The runner selects only the methods defined here; reuse the existing private loopback test harness.
    def request_fixture(self):
        return dict(requestId='soc-client-000001', preference='balanced',
                    telemetry=dict(current=dict(battery_bias='0', learn_progress=-1, learn_rate=80), cpuLoadPct=32),
                    strategy=dict(version=3, kind='profile', target='performance', current=dict(little=1996800,big=2112000,gpu=382)))

    def test_bridge_shapes(self):
        body=self.request_fixture()
        for bad in [dict(body, context={}),dict(body, installation='ab'*16),dict(body,answers={}),dict(body,telemetry={}),
                    dict(body,telemetry={'current':{'battery_bias':0,'learn_progress':-1,'learn_rate':80}}),
                    dict(body, strategy=dict(body['strategy'], current={'gpu':False}))]:
            with self.assertRaises(ApiError):kin_input(bad)
        req=dict(body, installationId='ab'*16)
        for bad in [dict(req, installation='ab'*16),dict(req, installationId='0'*32),dict(req,telemetry={'current':None})]:
            self.assertEqual(self.http('/ai/kin-tune',bad)[0],400)
        self.assertEqual(self.http('/ai/guest/tune',req)[0],400)
        self.assertEqual(len(self.model.calls),0)

    def test_bridge_replay(self):
        req=dict(self.request_fixture(), installationId='ab'*16)
        answer=self.strategy_reply({'little':1,'big':0,'gpu':-1})
        code,r=self.http('/ai/kin-tune',req)
        self.assertEqual(code,200,r); self.assertEqual(r['recommendation'],answer)
        self.assertEqual(self.http('/ai/kin-tune',req),(code,r)); self.assertEqual(len(self.model.calls),1)
        self.assertNotIn('installationId',json.dumps(self.model.calls))
        self.assertEqual(self.http('/ai/kin-tune',dict(req,preference='smooth'))[0],409)
        self.assertEqual(self.http('/ai/guest/quota',{'installation':req['installationId']})[1]['quota']['used'],1)

    def test_bridge_state_and_categories(self):
        for kind, names in [('state','deep_idle light_idle moderate heavy sustained'),('category','video social news audio')]:
            for name in names.split():
                req=dict(self.request_fixture(),strategy=dict(version=3,kind=kind,target=name,current={'little':41,'big':53,'gpu':0}))
                self.assertEqual(kin_input(req)[1]['strategy'],req['strategy'])


def load_tests(loader, standard_tests, pattern):
    return loader.loadTestsFromNames(['Bridge.'+x for x in Bridge.__dict__ if x.startswith('test_bridge_')], __import__(__name__))
