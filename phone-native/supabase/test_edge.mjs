import test from 'node:test';
import assert from 'node:assert/strict';
let handler;
globalThis.Deno={serve:f=>handler=f,env:{get:key=>key==="SUPABASE_URL"?"https://db.example":"test-service-role"}};
await import('./index.ts');
let calls=[];
globalThis.fetch=async (url,opts)=>{calls.push({url,opts});return new Response(JSON.stringify({session:"test-session"}),{status:200});};
const token='A'.repeat(43);
const make=(op,body={},credential=token)=>new Request('https://relay.example/phone/'+op,{method:'POST',headers:{Authorization:'Bearer '+credential},body:JSON.stringify(body)});
test('reject wrong credential shape',async()=>{assert.equal((await handler(make('begin',{},'bad'))).status,401);assert.equal(calls.length,0);});
test('reject unsupported operation',async()=>{assert.equal((await handler(make('run_shell'))).status,404);});
test('reject wrong session shape',async()=>{assert.equal((await handler(make('claim',{session:'bad',id:'bad'}))).status,400);});
test('hash private device token before privileged RPC',async()=>{
 const res=await handler(make('begin'));assert.equal(res.status,200);
 const body=JSON.parse(calls.at(-1).opts.body);
 const expected=Buffer.from(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(token))).toString('hex');
 assert.equal(body.p_hash,expected);assert.equal(body.p_session,null);assert.ok(!JSON.stringify(body).includes(token));
});
test('reject oversized bodies',async()=>assert.equal((await handler(make('begin',{x:'a'.repeat(9000)}))).status,413));
test('screen result uses separate authenticated RPC',async()=>{
 const id="12345678-1234-1234-1234-123456789abc";
 const res=await handler(make('screen_result',{session:id,id,image:'/9j/2Q=='}));
 assert.equal(res.status,200);
 const last=calls.at(-1);assert.ok(last.url.endsWith('/rpc/palm_screen_result'));assert.equal(JSON.parse(last.opts.body).p_image,'/9j/2Q==');
});
test('screen result rejects malformed image and excessive body',async()=>{
 const id="12345678-1234-1234-1234-123456789abc";
 assert.equal((await handler(make('screen_result',{session:id,id,image:'not base64!'}))).status,400);
 assert.equal((await handler(make('screen_result',{session:id,id,image:'A'.repeat(150000)}))).status,413);
});

test('v2 screenshot identifies actual app and failure has a whitelisted code',async()=>{
 const id="12345678-1234-1234-1234-123456789abc";
 assert.equal((await handler(make('screen_result',{session:id,id,image:'/9j/2Q==',package:'com.example.app'}))).status,200);
 assert.ok(calls.at(-1).url.endsWith('/rpc/palm_screen_result_v2'));
 assert.equal(JSON.parse(calls.at(-1).opts.body).p_package,'com.example.app');
 assert.equal((await handler(make('screen_result',{session:id,id,image:'/9j/2Q==',package:'current'}))).status,400);
 assert.equal((await handler(make('failure',{session:id,id,reason:'capture_android_error'}))).status,200);
 assert.equal(JSON.parse(calls.at(-1).opts.body).p_state,'capture_android_error');
 assert.equal((await handler(make('failure',{session:id,id,reason:'arbitrary'}))).status,400);
});

test('background download result validates the bounded receipt and forwards exact task id',async()=>{
 const id="12345678-1234-1234-1234-123456789abc";
 const result={filename:"12345678-test.apk",bytes:320,sha256:"a".repeat(64),verified:true};
 assert.equal((await handler(make('background_result',{session:id,id,result}))).status,200);
 const b=JSON.parse(calls.at(-1).opts.body);
 assert.equal(b.p_id,id);assert.equal(b.p_op,"background_result");assert.deepEqual(JSON.parse(b.p_state),result);
 assert.equal((await handler(make('background_result',{session:id,id,result:{...result,bytes:200000000}}))).status,400);
 assert.equal((await handler(make('background_result',{session:id,id,result:{...result,filename:"../private"}}))).status,400);
});
