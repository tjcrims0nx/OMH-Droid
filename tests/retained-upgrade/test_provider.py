import http.client,json,unittest
from retained_install import serve_fixture

class ProviderTest(unittest.TestCase):
    def setUp(self): self.s,self.values,self.accepted,self.rejected=serve_fixture('testseed')
    def tearDown(self): self.s.shutdown(); self.s.server_close()
    def ask(self,phase,key=None,drop=False,old_client=False):
        first,a,second,b,secret,model=self.values
        msgs=[dict(role='user',content=first)]
        if phase==2: msgs += [dict(role='assistant',content=a),dict(role='user',content=second)]
        body=dict(messages=msgs[-1:] if drop else msgs,model=model)
        if phase==2 and not old_client:body['stream']=True
        conn=http.client.HTTPConnection('127.0.0.1',self.s.server_port,timeout=3)
        try:
            conn.request('POST','/v1/chat/completions',json.dumps(body),{'Authorization':'Bearer '+(key or secret)})
            r=conn.getresponse();data=r.read()
            return (r.status,json.loads(data)['choices'][0]['message']['content']) if r.status==200 else (r.status,None)
        finally:conn.close()
    def test_auth_and_full_history(self):
        self.assertEqual(self.ask(1),(200,self.values[1]));self.assertEqual(self.ask(2),(200,self.values[3]))
        self.assertEqual(self.accepted,[1,2]);self.assertEqual(self.rejected,[])
    def test_no_missing_credential(self):
        self.assertEqual(self.ask(1,'wrong')[0],400);self.assertEqual(self.accepted,[])
    def test_no_lost_history(self):
        self.ask(1);self.assertEqual(self.ask(2,drop=True)[0],400);self.assertEqual(self.accepted,[1])
    def test_alpha_uses_old_credential_after_rejection(self):
        self.s.shutdown();self.s.server_close()
        self.s,self.values,self.accepted,self.rejected=serve_fixture('testseed',retained=False)
        self.assertEqual(self.ask(1),(200,self.values[1]));self.assertEqual(self.ask(2,old_client=True),(200,self.values[3]))
        self.assertEqual(self.accepted,[1,2]);self.assertEqual(self.rejected,[])
    def test_no_duplicate(self):
        self.ask(1);self.assertEqual(self.ask(1)[0],400);self.assertEqual(self.accepted,[1])
if __name__=='__main__':unittest.main()
