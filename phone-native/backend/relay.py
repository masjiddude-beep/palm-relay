"""Single-owner, ephemeral task relay. Publish only /phone/* via HTTPS."""
import hmac, json, os, secrets, threading, time, urllib.parse, re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ACTIONS = {"open_url", "open_app", "share_text", "update_app"}
MAX_BODY = 8192
class Relay:
    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self.lock = threading.RLock()
        self.session = None
        self.deadline = self.last_seen = 0
        self.tasks = {}
    def sweep(self):
        now = self.clock()
        if self.session and now >= self.deadline:
            self.stop()
        for task in self.tasks.values():
            if task["state"] in ("pending", "claimed") and now >= task["expires"]:
                task["state"] = "expired" if task["state"] == "pending" else "unknown"
        for key in list(self.tasks):
            if now > self.tasks[key]["expires"] + 600:
                del self.tasks[key]
    def stop(self):
        self.session = None
        for t in self.tasks.values():
            if t["state"] == "pending": t["state"] = "cancelled"
            elif t["state"] == "claimed": t["state"] = "unknown"
    def begin(self):
        self.stop()
        self.session = secrets.token_urlsafe(24)
        self.last_seen = self.clock()
        self.deadline = self.last_seen + 1800
        return {"session": self.session}
    def check(self, session):
        self.sweep()
        if not self.session or session != self.session:
            raise ValueError("Session unavailable")
        self.last_seen = self.clock()
    def online(self):
        return bool(self.session and self.clock() - self.last_seen < 15)
    def request(self, action, value):
        self.sweep()
        if not self.online(): raise ValueError("Phone offline; start a session in Palm Relay")
        if not isinstance(action,str) or action not in ACTIONS or not isinstance(value,str) or not value or len(value)>1000:
            raise ValueError("Invalid action or value")
        if any(ord(c)<32 or ord(c)==127 or c in "\u202e\u202d\u2066\u2067\u2068\u2069" for c in value):
            raise ValueError("Control characters are not permitted")
        if action == "open_url":
            u = urllib.parse.urlsplit(value)
            if u.scheme != "https" or not u.hostname or u.username or u.password or not value.isascii() or "\\" in value or any(c.isspace() for c in value):
                raise ValueError("Only explicit HTTPS links without credentials are supported")
        if action == "update_app":
            try:
                a=json.loads(value)
                if set(a)!={"url","sha256","package"} or not re.fullmatch(r"[0-9a-f]{64}",a["sha256"]) or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+",a["package"]): raise ValueError()
                u=urllib.parse.urlsplit(a["url"])
                if u.scheme!="https" or not u.hostname or u.username or u.password or not a["url"].isascii() or "\\" in a["url"] or any(c.isspace() for c in a["url"]): raise ValueError()
            except (ValueError,TypeError,KeyError): raise ValueError("Expected update JSON with HTTPS url, sha256 and package")
        if action == "open_app" and not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+",value):
            raise ValueError("Expected an Android package name")
        if any(t["state"] in ("pending","claimed") for t in self.tasks.values()):
            raise ValueError("One task at a time")
        if len(self.tasks)>=100: raise ValueError("Task limit reached; retry later")
        key = secrets.token_urlsafe(18)
        self.tasks[key] = dict(id=key, action=action, value=value, state="pending", expires=self.clock()+120)
        return self.public(self.tasks[key])
    def public(self,t):
        return {k:v for k,v in t.items() if k!="expires"}
    def status(self,key):
        if key not in self.tasks: raise ValueError("Unknown task")
        return self.public(self.tasks[key])
    def phone(self,path,b):
        self.sweep()
        if path == "/phone/begin": return self.begin()
        self.check(b.get("session"))
        if path == "/phone/stop": self.stop(); return {"ok":True}
        if path == "/phone/poll":
            return {"task":next((self.public(t) for t in self.tasks.values() if t["state"]=="pending"),None)}
        t = self.tasks.get(b.get("id"))
        if not t: raise ValueError("Unknown task")
        if path in ("/phone/claim","/phone/decline") and t["state"]=="pending":
            t["state"] = "claimed" if path.endswith("claim") else "declined"
            if t["state"]=="claimed": t["expires"]=self.clock()+20
        elif path == "/phone/result" and t["state"]=="claimed" and b.get("state") in ("launched","failed"):
            t["state"]=b["state"]
        else: raise ValueError("Task no longer actionable")
        return self.public(t)

TOOLS=[
 {"name":"phone_status","description":"Check if the phone is connected and awaiting requests.","inputSchema":{"type":"object","properties":{},"additionalProperties":False},"annotations":{"readOnlyHint":True}},
 {"name":"phone_request","description":"Propose one Android action. The owner must review and approve it on the unlocked phone. Never claim it has executed until status reports launched. open_url opens HTTPS; open_app accepts a package; share_text opens a system chooser; update_app opens an update review for JSON {url,sha256,package}, with installed package signature and hash verification before Android’s install prompt.","inputSchema":{"type":"object","properties":{"action":{"type":"string","enum":sorted(ACTIONS)},"value":{"type":"string","maxLength":1000}},"required":["action","value"],"additionalProperties":False},"annotations":{"readOnlyHint":False,"destructiveHint":False,"openWorldHint":True}},
 {"name":"phone_task_status","description":"Read the state of a previously requested task. Launched means Android accepted the intent, not that downstream work completed.","inputSchema":{"type":"object","properties":{"id":{"type":"string"}},"required":["id"],"additionalProperties":False},"annotations":{"readOnlyHint":True}},
 {"name":"phone_cancel","description":"Cancel a pending request, before approval.","inputSchema":{"type":"object","properties":{"id":{"type":"string"}},"required":["id"],"additionalProperties":False},"annotations":{"readOnlyHint":False,"destructiveHint":False}}]
def mcp(relay,req):
    method=req.get("method"); rid=req.get("id")
    def ok(result): return {"jsonrpc":"2.0","id":rid,"result":result}
    if req.get("jsonrpc")!="2.0": return {"jsonrpc":"2.0","id":rid,"error":{"code":-32600,"message":"Invalid request"}}
    if method=="initialize":
        version=req.get("params",{}).get("protocolVersion")
        return ok({"protocolVersion":version if version in ("2025-03-26","2025-06-18","2025-11-25") else "2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"palm-relay","version":"2.0.0-alpha"},"instructions":"Every action requires phone-side approval. Never infer completion from a pending or claimed state."})
    if method=="notifications/initialized": return None
    if method=="ping": return ok({})
    if method=="tools/list": return ok({"tools":TOOLS})
    if method=="tools/call":
        try:
            p=req["params"]; n=p["name"]; a=p.get("arguments",{})
            relay.sweep()
            if n=="phone_status": result={"online":relay.online()}
            elif n=="phone_request": result=relay.request(a["action"],a["value"])
            elif n=="phone_task_status": result=relay.status(a["id"])
            elif n=="phone_cancel":
                t=relay.tasks.get(a["id"])
                if not t or t["state"]!="pending": raise ValueError("Not pending")
                t["state"]="cancelled"; result=relay.public(t)
            else: raise ValueError("Unknown tool")
            return ok({"content":[{"type":"text","text":json.dumps(result)}]})
        except (ValueError,KeyError,TypeError) as exc:
            return ok({"isError":True,"content":[{"type":"text","text":str(exc)}]})
    return {"jsonrpc":"2.0","id":rid,"error":{"code":-32601,"message":"Method not found"}}
def handler(relay, token, side):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args): pass # no task data or credentials in access logs
        def reply(self,status,body=None):
            data=json.dumps(body).encode() if body is not None else b""
            self.send_response(status); self.send_header("Content-Type","application/json"); self.send_header("Cache-Control","no-store"); self.send_header("Content-Length",str(len(data))); self.end_headers(); self.wfile.write(data)
        def do_GET(self): self.reply(405,{"error":"POST required"})
        def do_POST(self):
            self.connection.settimeout(8)
            if self.headers.get("Origin"): return self.reply(403,{"error":"Browser origins rejected"})
            if side=="phone":
                if self.path not in ("/phone/begin","/phone/stop","/phone/poll","/phone/claim","/phone/decline","/phone/result"): return self.reply(404)
                if not hmac.compare_digest(self.headers.get("Authorization","").encode(),("Bearer "+token).encode()): return self.reply(401)
            elif self.path!="/mcp": return self.reply(404)
            try:
                length=int(self.headers.get("Content-Length","0"))
                if not 0<length<=MAX_BODY: return self.reply(413)
                b=json.loads(self.rfile.read(length))
                if not isinstance(b,dict): raise ValueError("Expected JSON object")
                with relay.lock:
                    result=relay.phone(self.path,b) if side=="phone" else mcp(relay,b)
                return self.reply(200 if result is not None else 202,result)
            except (ValueError, KeyError, TypeError, TimeoutError): return self.reply(400,{"error":"Invalid or expired request"})
    return Handler
def main():
    token=os.environ.get("PALM_PHONE_TOKEN","")
    if len(token)<43 or not re.fullmatch(r"[A-Za-z0-9_-]+",token): raise SystemExit("Set PALM_PHONE_TOKEN to a random 32-byte URL-safe token")
    relay=Relay()
    # Both ports bind to loopback: only phone HTTPS proxy and trusted MCP tunnel may connect.
    phone=ThreadingHTTPServer(("127.0.0.1",8766),handler(relay,token,"phone"))
    mcp_server=ThreadingHTTPServer(("127.0.0.1",8767),handler(relay,token,"mcp"))
    threading.Thread(target=phone.serve_forever,daemon=True).start()
    print("Palm Relay: phone :8766; private MCP :8767",flush=True)
    mcp_server.serve_forever()
if __name__=="__main__": main()
