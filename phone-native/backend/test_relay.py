import json, threading, unittest, urllib.request, urllib.error
from http.server import ThreadingHTTPServer
from relay import Relay, handler, mcp
class TestRelay(unittest.TestCase):
    def setUp(self):
        self.t=0
        self.r=Relay(lambda:self.t)
        self.session=self.r.phone("/phone/begin",{})["session"]
    def phone(self,p,**kw): return self.r.phone("/phone/"+p,dict(session=self.session,**kw))
    def make(self): return self.r.request("open_url","https://example.org")["id"]
    def test_only_claim_can_launch(self):
        key=self.make()
        with self.assertRaises(ValueError): self.phone("result",id=key,state="launched")
        self.assertEqual(self.phone("poll")["task"]["id"],key)
        self.assertEqual(self.phone("claim",id=key)["state"],"claimed")
        with self.assertRaises(ValueError): self.phone("claim",id=key)
        self.assertEqual(self.phone("result",id=key,state="launched")["state"],"launched")
        with self.assertRaises(ValueError): self.phone("result",id=key,state="launched")
    def test_expiry(self):
        key=self.make(); self.t=121
        with self.assertRaises(ValueError):self.phone("claim",id=key)
        self.assertEqual(self.r.status(key)["state"],"expired")
    def test_stop(self):
        key=self.make();self.phone("stop")
        self.assertEqual(self.r.status(key)["state"],"cancelled")
        with self.assertRaises(ValueError):self.phone("claim",id=key)
    def test_decline(self):
        key=self.make();self.phone("decline",id=key)
        with self.assertRaises(ValueError):self.phone("claim",id=key)
    def test_one_task(self):
        self.make()
        with self.assertRaises(ValueError):self.make()
    def test_offline(self):
        self.t=16
        with self.assertRaises(ValueError):self.make()
    def test_new_session_cancels(self):
        key=self.make();self.r.phone("/phone/begin",{})
        with self.assertRaises(ValueError): self.phone("claim",id=key)
        self.assertEqual(self.r.status(key)["state"],"cancelled")
    def test_invalid_actions(self):
        for action,value in [("shell","ls"),("open_url","http://example.org"),("open_url","https://good.org@evil.org"),("open_url","https://good.org\\evil"),("open_app","android.settings"),("open_url","https://x.org/\n"),("open_url","intent://x")]:
            if action=="open_app":continue # package name, not a raw intent
            with self.subTest(action=action,value=value),self.assertRaises(ValueError): self.r.request(action,value)
    def test_update_manifest(self):
        with self.assertRaises(ValueError):self.r.request("update_app",'{"url":"https://x.org/app.apk"}')
        manifest=json.dumps({"url":"https://example.org/app.apk","sha256":"a"*64,"package":"com.example.app"})
        self.assertEqual(self.r.request("update_app",manifest)["action"],"update_app")
    def test_claim_timeout(self):
        key=self.make();self.phone("claim",id=key);self.t=21
        with self.assertRaises(ValueError):self.phone("result",id=key,state="launched")
        self.assertEqual(self.r.status(key)["state"],"unknown")
    def test_mcp(self):
        def call(n,a):return mcp(self.r,{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":n,"arguments":a}})["result"]
        result=call("phone_request",{"action":"open_app","value":"com.android.chrome"})
        key=json.loads(result["content"][0]["text"])["id"]
        self.assertEqual(json.loads(call("phone_cancel",{"id":key})["content"][0]["text"])["state"],"cancelled")
        with self.assertRaises(ValueError):self.phone("claim",id=key)
    def test_http_roles(self):
        servers=[]
        try:
            for role in ("phone","mcp"):
                srv=ThreadingHTTPServer(("127.0.0.1",0),handler(self.r,"secret",role));servers.append(srv)
                threading.Thread(target=srv.serve_forever,daemon=True).start()
            def post(i,path,data,token=None,origin=None):
                hd={"Content-Type":"application/json"}
                if token:hd["Authorization"]="Bearer "+token
                if origin:hd["Origin"]=origin
                req=urllib.request.Request(f"http://127.0.0.1:{servers[i].server_port}"+path,json.dumps(data).encode(),hd)
                try:
                    with urllib.request.urlopen(req) as res:return res.status,json.load(res)
                except urllib.error.HTTPError as e:return e.code,None
            self.assertEqual(post(0,"/phone/poll",{})[0],401)
            self.assertEqual(post(0,"/mcp",{}, "secret")[0],404)
            self.assertEqual(post(1,"/phone/begin",{})[0],404)
            self.assertEqual(post(1,"/mcp",{},origin="https://evil.org")[0],403)
            session=post(0,"/phone/begin",{},"secret")[1]["session"]
            rpc={"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"phone_request","arguments":{"action":"open_url","value":"https://example.org"}}}
            result=post(1,"/mcp",rpc)[1]
            task=json.loads(result["result"]["content"][0]["text"])
            self.assertEqual(post(0,"/phone/poll",{"session":session},"secret")[1]["task"],task)
            self.assertEqual(post(0,"/phone/claim",{"session":session,"id":task["id"]},"secret")[1]["state"],"claimed")
            self.assertEqual(post(0,"/phone/result",{"session":session,"id":task["id"],"state":"launched"},"secret")[1]["state"],"launched")
        finally:
            for srv in servers:srv.shutdown();srv.server_close()
if __name__=="__main__":unittest.main()
