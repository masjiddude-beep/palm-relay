import test from 'node:test';
import assert from 'node:assert/strict';
let handler,auth={scope:'basic'},result={id:'12345678-1234-1234-1234-123456789abc',state:'pending'},calls=[];
globalThis.Deno={serve:f=>handler=f,env:{get:k=>k==='SUPABASE_URL'?'https://db.example':'mock-service-key'}};
await import('./plugin.ts');
globalThis.fetch=async(u,o)=>{let b=JSON.parse(o.body);calls.push(b);return Response.json(b.p_op==='auth'?auth:result)};
const key='prk_'+'a'.repeat(43),uuid='12345678-1234-1234-1234-123456789abc';
function req(method,params={},headers={},token=key,withId=true){const msg={jsonrpc:'2.0',method,params};if(withId)msg.id=1;return new Request('https://relay.example/mcp',{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+token,...headers},body:JSON.stringify(msg)})}
const invoke=(name,args={})=>handler(req('tools/call',{name,arguments:args}));
const parsed=async r=>(await r.json()).result;
test('missing and phone credentials rejected',async()=>{assert.equal((await handler(req('tools/list',{}, {},''))).status,401);assert.equal((await handler(req('tools/list',{}, {},'a'.repeat(43)))).status,401);assert.equal(calls.length,0)});
test('origin rejected',async()=>assert.equal((await handler(req('tools/list',{}, {Origin:'https://evil.example'}))).status,403));
test('handshake and notifications',async()=>{let r=await parsed(await handler(req('initialize',{protocolVersion:'2025-11-25'})));assert.equal(r.protocolVersion,'2025-11-25');assert.equal((await handler(req('notifications/initialized',{}, {},key,false))).status,202)});
test('hash only',async()=>{await handler(req('tools/list'));assert.equal(calls.at(-1).p_hash,Buffer.from(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(key))).toString('hex'));assert.ok(!JSON.stringify(calls).includes(key))});
test('basic scope',async()=>{let r=await parsed(await handler(req('tools/list')));assert.ok(r.tools.some(t=>t.name==='open_url'));assert.ok(!r.tools.some(t=>t.name==='tap'||t.name==='request_update'));assert.equal((await (await invoke('tap',{package:'com.example.app',x:.5,y:.5})).json()).error.code,-32602)});
test('request and hints',async()=>{let r=await parsed(await handler(req('tools/list')));assert.equal(r.tools.find(t=>t.name==='phone_status').annotations.readOnlyHint,true);assert.equal(r.tools.find(t=>t.name==='open_url').annotations.readOnlyHint,false);assert.equal((await parsed(await invoke('open_url',{url:'https://example.org'}))).structuredContent.state,'pending');assert.equal(calls.at(-1).p_value,'https://example.org')});
test('invalid URLs and extras',async()=>{for(const a of [{url:'http://example.org'},{url:'https://a:b@example.org'},{url:'https://example.org',extra:1}])assert.equal((await (await invoke('open_url',a)).json()).error.code,-32602)});
test('control scope and screenshots',async()=>{auth={scope:'control'};assert.equal((await (await invoke('tap',{package:'com.example.app',x:0,y:.5})).json()).error.code,-32602);assert.equal((await parsed(await invoke('tap',{package:'com.example.app',x:.5,y:.5}))).structuredContent.state,'pending');result={image:'/9j/2Q=='};assert.equal((await parsed(await invoke('read_screen',{id:uuid}))).content[0].type,'image');result={error:'not_found'};assert.equal((await parsed(await invoke('read_screen',{id:uuid}))).isError,true)});
test('update scope separate',async()=>{auth={scope:'updates'};let r=await parsed(await handler(req('tools/list')));assert.ok(r.tools.some(t=>t.name==='request_update'));assert.ok(!r.tools.some(t=>t.name==='read_screen'));assert.equal((await (await invoke('request_update',{package:'com.example.app',url:'https://example.org/a.apk',sha256:'BAD'})).json()).error.code,-32602)});
test('revoked/invalid credentials and rate limits',async()=>{auth={error:'unauthorized'};assert.equal((await handler(req('tools/list'))).status,401);auth={error:'rate_limited'};assert.equal((await handler(req('tools/list'))).status,429)});

test('assistance requires explicit app and task purpose and control scope',async()=>{
 auth={scope:'basic'};let r=await parsed(await handler(req('tools/list')));assert.ok(!r.tools.some(t=>t.name==='request_assistance'));
 auth={scope:'control'};result={id:uuid,state:'pending',requires_phone_approval:true};
 r=await parsed(await handler(req('tools/list')));assert.ok(r.tools.some(t=>t.name==='request_assistance'));
 assert.equal((await (await invoke('request_assistance',{package:'com.example.app'})).json()).error.code,-32602);
 const ok=await parsed(await invoke('request_assistance',{package:'com.example.app',purpose:'Open the settings screen within this app'}));
 assert.equal(ok.structuredContent.requires_phone_approval,true);assert.equal(calls.at(-1).p_action,'assist_session');
 assert.equal(JSON.parse(calls.at(-1).p_value).package,'com.example.app');
});

test('phone-wide request and current-screen discovery stay in control scope',async()=>{
 auth={scope:'basic'};
 let r=await parsed(await handler(req('tools/list')));
 assert.ok(!r.tools.some(t=>t.name==='request_phone_assistance'||t.name==='request_current_screen'));
 auth={scope:'control'};result={id:uuid,state:'pending',requires_phone_approval:true};
 assert.equal((await (await invoke('request_phone_assistance',{})).json()).error.code,-32602);
 await invoke('request_phone_assistance',{purpose:'Find my APK and open it'});
 assert.equal(calls.at(-1).p_action,'assist_phone');
 assert.deepEqual(JSON.parse(calls.at(-1).p_value),{purpose:'Find my APK and open it'});
 await invoke('request_current_screen');
 assert.equal(calls.at(-1).p_action,'screen');
 assert.deepEqual(JSON.parse(calls.at(-1).p_value),{package:'current'});
 result={image:'/9j/2Q==',package:'com.example.app'};
 r=await parsed(await invoke('read_screen',{id:uuid}));
 assert.equal(JSON.parse(r.content[1].text).package,'com.example.app');
});

test('finish assistance is control-only and sends original grant id',async()=>{
 auth={scope:'basic'};
 let r=await parsed(await handler(req('tools/list')));
 assert.ok(!r.tools.some(t=>t.name==='finish_assistance'));
 assert.equal((await (await invoke('finish_assistance',{id:uuid})).json()).error.code,-32602);
 auth={scope:'control'};result={finished:true,reconnecting:true};
 r=await parsed(await handler(req('tools/list')));
 assert.ok(r.tools.some(t=>t.name==='finish_assistance'));
 assert.equal((await (await invoke('finish_assistance',{id:'bad'})).json()).error.code,-32602);
 r=await parsed(await invoke('finish_assistance',{id:uuid}));
 assert.equal(r.structuredContent.finished,true);
 assert.equal(calls.at(-1).p_op,'finish');assert.equal(calls.at(-1).p_id,uuid);
});

test('Turbo tools preserve scope, validate arguments and do not fall back to extra actions',async()=>{
 auth={scope:'basic'};let r=await parsed(await handler(req('tools/list')));
 assert.ok(!r.tools.some(t=>t.name==='observe'||t.name==='tap_and_observe'||t.name==='wait_for_task'));
 auth={scope:'control'};r=await parsed(await handler(req('tools/list')));
 assert.ok(r.tools.some(t=>t.name==='observe'&&t.annotations.idempotentHint===false));
 assert.equal((await (await invoke('tap_and_observe',{package:'com.example.app',x:0,y:.5})).json()).error.code,-32602);
 let trace=[];const prev=globalThis.fetch;
 globalThis.fetch=async(u,o)=>{const b=JSON.parse(o.body);trace.push(b);return Response.json(b.p_op==='auth'?auth:b.p_op==='request'?{id:uuid,state:'launched'}:b.p_op==='screen'?{image:'/9j/2Q==',package:'com.example.app'}:{id:uuid,state:'launched'});};
 try{
  r=await parsed(await invoke('observe'));assert.equal(r.content[0].type,'image');
  assert.deepEqual(trace.map(b=>b.p_op),['auth','request','screen']);
  assert.deepEqual(JSON.parse(trace[1].p_value),{package:'current'});
  trace=[];r=await parsed(await invoke('tap_and_observe',{package:'com.example.app',x:.5,y:.5}));
  assert.equal(r.content[0].type,'image');
  assert.deepEqual(trace.map(b=>b.p_op),['auth','request','request','screen']);
  assert.equal(trace[1].p_action,'tap');assert.equal(trace[2].p_action,'screen');
 }finally{globalThis.fetch=prev;}
});

test('a failed action never requests a screenshot or silently retries',async()=>{
 auth={scope:'control'};let trace=[];const prev=globalThis.fetch;
 globalThis.fetch=async(u,o)=>{const b=JSON.parse(o.body);trace.push(b);return Response.json(b.p_op==='auth'?auth:{id:uuid,state:'failed'});};
 try{const r=await parsed(await invoke('tap_and_observe',{package:'com.example.app',x:.5,y:.5}));assert.equal(r.structuredContent.action.state,'failed');assert.equal(trace.length,2);}
 finally{globalThis.fetch=prev;}
});

test('pending action returns its existing ID and never starts observation',async()=>{
 auth={scope:'control'};let trace=[];const prev=globalThis.fetch;
 globalThis.fetch=async(u,o)=>{const b=JSON.parse(o.body);trace.push(b);return Response.json(b.p_op==='auth'?auth:{id:uuid,state:'pending'});};
 try{const r=await parsed(await invoke('swipe_and_observe',{package:'com.example.app',x:.5,y:.8,x2:.5,y2:.2}));assert.equal(r.structuredContent.action.id,uuid);assert.equal(r.structuredContent.action.state,'pending');assert.equal(trace.filter(b=>b.p_op==='request').length,1);}
 finally{globalThis.fetch=prev;}
});

test('Background Mode tools require control scope and validate exact arguments',async()=>{
 auth={scope:'basic'};let r=await parsed(await handler(req('tools/list')));
 assert.ok(!r.tools.some(t=>t.name.includes('background')));
 auth={scope:'control'};result={id:uuid,state:'pending'};
 r=await parsed(await handler(req('tools/list')));assert.ok(r.tools.some(t=>t.name==='request_background_download'));assert.ok(r.tools.some(t=>t.name==='background_observe'));
 let a={purpose:'Download the requested APK',url:'https://example.org/a.apk',filename:'a.apk',sha256:''};
 assert.equal((await parsed(await invoke('request_background_download',a))).structuredContent.state,'pending');
 assert.equal(calls.at(-1).p_action,'background_download');
 assert.equal(JSON.parse(calls.at(-1).p_value).sha256,'');
 assert.equal((await (await invoke('request_background_download',{...a,filename:'../a.apk'})).json()).error.code,-32602);
 assert.equal((await (await invoke('background_scroll',{pixels:2.5})).json()).error.code,-32602);
 assert.equal((await (await invoke('request_background_browser',{purpose:'Read public page',url:'http://example.org'})).json()).error.code,-32602);
 await invoke('request_background_browser',{purpose:'Read public page',url:'https://example.org'});
 assert.equal(calls.at(-1).p_action,'assist_background');
});
test('Background observation requests only the private screen, not current phone screen',async()=>{
 auth={scope:'control'};let trace=[];const prev=globalThis.fetch;
 globalThis.fetch=async(u,o)=>{const b=JSON.parse(o.body);trace.push(b);return Response.json(b.p_op==='auth'?auth:b.p_op==='request'?{id:uuid,state:'launched'}:{image:'/9j/2Q==',package:'com.palmrelay.mobile.background'});};
 try{const r=await parsed(await invoke('background_observe'));assert.equal(r.content[0].type,'image');
 assert.deepEqual(trace.map(b=>b.p_op),['auth','request','screen']);
 assert.equal(trace[1].p_action,'background_screen');assert.equal(trace[1].p_value,'{}');
 }finally{globalThis.fetch=prev;}
});
