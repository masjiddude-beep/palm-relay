// Public phone endpoint. No anonymous DB access: only a paired 256-bit secret
// may invoke phone operations. The service key remains inside the Edge Function.
const ops = new Set(["begin","poll","stop","claim","decline","result","screen_result","failure","background_result"]);
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const reply = (status:number, value:unknown) => new Response(JSON.stringify(value), {
  status, headers:{"Content-Type":"application/json","Cache-Control":"no-store"}
});
Deno.serve(async (req:Request) => {
  if(req.method!=="POST" || req.headers.has("origin")) return reply(405,{error:"POST only"});
  const token = req.headers.get("Authorization")?.match(/^Bearer ([A-Za-z0-9_-]{43})$/)?.[1];
  if(!token) return reply(401,{error:"Device credential required"});
  const op=new URL(req.url).pathname.split("/").at(-1) || "";
  if(!ops.has(op)) return reply(404,{error:"Unknown operation"});
  try {
    const reader=req.body?.getReader();
    if(!reader) return reply(400,{error:"Missing body"});
    let bytes=0; const chunks:Uint8Array[]=[];
    while(true){const {value,done}=await reader.read();if(done)break;bytes+=value.length;if(bytes>(op==="screen_result"?140000:8192)){await reader.cancel();return reply(413,{error:"Body too large"});}chunks.push(value);}
    const data=new Uint8Array(bytes);let offset=0;for(const chunk of chunks){data.set(chunk,offset);offset+=chunk.length;}
    const b=JSON.parse(new TextDecoder().decode(data));
    if(!b || typeof b!=="object" || (op!=="begin" && !uuid.test(b.session)) || (["claim","decline","result","screen_result","failure","background_result"].includes(op)&&!uuid.test(b.id)))return reply(400,{error:"Invalid request"});
    if(op==="result" && !["launched","failed"].includes(b.state))return reply(400,{error:"Invalid result"});
    if(op==="failure"&&!["capture_android_error","capture_mask_failed","protected_or_unavailable_window","window_changed","action_rejected","upload_failed"].includes(b.reason))return reply(400,{error:"Invalid reason"});
    if(op==="screen_result"&&"package" in b&&(typeof b.package!=="string"||b.package.length>200||!/^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$/.test(b.package)))return reply(400,{error:"Invalid package"});
    if(op==="background_result"){
      const r=b.result;
      if(!r||typeof r!=="object"||Array.isArray(r)||Object.keys(r).length!==4||
         typeof r.filename!=="string"||!(/^[a-f0-9]{8}-[A-Za-z0-9][A-Za-z0-9._ -]{0,119}$/).test(r.filename)||
         !Number.isSafeInteger(r.bytes)||r.bytes<1||r.bytes>104857600||
         typeof r.sha256!=="string"||!(/^[a-f0-9]{64}$/).test(r.sha256)||typeof r.verified!=="boolean")
        return reply(400,{error:"Invalid download receipt"});
    }
    const hash=Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(token))),x=>x.toString(16).padStart(2,"0")).join("");
    const key=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
    const origin=Deno.env.get("SUPABASE_URL");
    if(!key||!origin)return reply(503,{error:"Relay unavailable"});
    if(op==="screen_result"&&(typeof b.image!=="string"||b.image.length>130000||!(/^[A-Za-z0-9+/]+={0,2}$/).test(b.image)))return reply(400,{error:"Invalid image"});
    const rpc=op==="screen_result"?("package" in b?"palm_screen_result_v2":"palm_screen_result"):"palm_phone";
    const args=op==="screen_result"?{p_hash:hash,p_session:b.session,p_id:b.id,p_image:b.image,...("package" in b?{p_package:b.package}:{})}:{p_hash:hash,p_op:op,p_session:op==="begin"?null:b.session,p_id:["claim","decline","result","failure","background_result"].includes(op)?b.id:null,p_state:op==="result"?b.state:op==="failure"?b.reason:op==="background_result"?JSON.stringify(b.result):null};
    const res=await fetch(origin+"/rest/v1/rpc/"+rpc,{
      method:"POST",headers:{"apikey":key,"Authorization":"Bearer "+key,"Content-Type":"application/json"},
      body:JSON.stringify(args)
    });
    if(!res.ok)return reply(403,{error:"Invalid pairing, session or task"});
    return reply(200,await res.json());
  } catch {return reply(400,{error:"Invalid request"});}
});
