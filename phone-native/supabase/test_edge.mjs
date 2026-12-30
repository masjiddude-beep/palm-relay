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
