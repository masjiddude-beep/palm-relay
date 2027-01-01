-- Background Mode: additive actions, same transport and existing connector keys.
begin;
alter table palm_private.tasks drop constraint tasks_action_check;
alter table palm_private.tasks add constraint tasks_action_check check(action in ('open_url','open_app','share_text','update_app','screen','tap','swipe','type_text','assist_session','assist_phone','background_download','assist_background','background_navigate','background_scroll','background_screen'));
create or replace function palm_private.background_grant(p_plugin uuid)
returns boolean language sql stable security invoker set search_path='' as $$
select coalesce((
  select t.action='assist_background' and t.plugin_id is not distinct from p_plugin
    and t.finished_at is null and t.expires>now()-interval '9 minutes 40 seconds'
  from palm_private.tasks t join palm_private.device d on d.singleton and t.grant_session=d.session
  where d.deadline>now() and t.state='launched' and t.action in ('assist_phone','assist_session','assist_background')
  order by t.expires desc,t.id desc limit 1
),false)
$$;
revoke all on function palm_private.background_grant(uuid) from public,anon,authenticated;
grant execute on function palm_private.background_grant(uuid) to service_role;
CREATE OR REPLACE FUNCTION palm_private.status(p_id uuid)
 RETURNS jsonb
 LANGUAGE sql
 STABLE
 SET search_path TO ''
AS $function$
select jsonb_build_object('id',id,'action',action,'state',case when expires<=now() and state='pending' then 'expired' when expires<=now() and state='claimed' then 'unknown' else state end,'detail',detail,'assistance_finished',case when action in ('assist_phone','assist_session','assist_background') then finished_at is not null else null end)
from palm_private.tasks where id=p_id and expires>now()-interval '10 minutes'
$function$;

CREATE OR REPLACE FUNCTION palm_private.request(p_action text, p_value text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SET search_path TO ''
AS $function$
declare t palm_private.tasks%rowtype; a jsonb;
begin
  perform pg_advisory_xact_lock(82491831);
  perform palm_private.sweep();
  if not palm_private.online() then raise exception 'Phone offline'; end if;
  if p_action is null or p_action not in ('open_url','open_app','share_text','update_app','screen','tap','swipe','type_text','assist_session','assist_phone','background_download','assist_background','background_navigate','background_scroll','background_screen') or p_value is null or length(p_value) not between 1 and 1000 or p_value ~ '[[:cntrl:]]' then raise exception 'Invalid action'; end if;
  if p_action='open_url' and (p_value !~ '^https://[A-Za-z0-9][A-Za-z0-9.-]*(:[0-9]+)?([/?#][^[:space:]]*)?$' or position(chr(92) in p_value)>0) then raise exception 'HTTPS URLs only'; end if;
  if p_action='open_app' and p_value !~ '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$' then raise exception 'Package name required'; end if;
  if p_action='update_app' then
    a=p_value::jsonb;
    if jsonb_typeof(a)<>'object' or not (a ?& array['url','sha256','package']) or (select count(*) from jsonb_object_keys(a))<>3 or
      coalesce(a->>'sha256','') !~ '^[a-f0-9]{64}$' or coalesce(a->>'package','') !~ '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$' or
      coalesce(a->>'url','') !~ '^https://[A-Za-z0-9][A-Za-z0-9.-]*(:[0-9]+)?([/?#][^[:space:]]*)?$' or position(chr(92) in a->>'url')>0 then
      raise exception 'Update requires HTTPS url, SHA-256 and package';
    end if;
  end if;
  if p_action in ('screen','tap','swipe','type_text') then
    a=p_value::jsonb;
    if jsonb_typeof(a)<>'object' or (coalesce(a->>'package','') !~ '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$' and not (p_action='screen' and coalesce(a->>'package','')='current')) then raise exception 'Explicit target package required'; end if;
    if p_action in ('tap','swipe') and (jsonb_typeof(a->'x') is distinct from 'number' or jsonb_typeof(a->'y') is distinct from 'number' or (a->>'x')::numeric not between 0.06 and 0.94 or (a->>'y')::numeric not between 0.06 and 0.94) then raise exception 'Coordinates must be normalized within screen bounds'; end if;
    if p_action='swipe' and (jsonb_typeof(a->'x2') is distinct from 'number' or jsonb_typeof(a->'y2') is distinct from 'number' or (a->>'x2')::numeric not between 0.06 and 0.94 or (a->>'y2')::numeric not between 0.06 and 0.94) then raise exception 'Swipe endpoint required'; end if;
    if p_action='type_text' and (jsonb_typeof(a->'text') is distinct from 'string' or length(a->>'text') not between 1 and 300 or a->>'text' ~ '[[:cntrl:]]') then raise exception 'Plain text required'; end if;
  end if;
  if p_action='assist_session' then
    a=p_value::jsonb;
    if jsonb_typeof(a) is distinct from 'object' or not (a ?& array['package','purpose']) or (select count(*) from jsonb_object_keys(a))<>2 or
       coalesce(a->>'package','') !~ '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$' or jsonb_typeof(a->'purpose') is distinct from 'string' or
       length(trim(coalesce(a->>'purpose',''))) not between 1 and 160 or a->>'purpose' ~ '[[:cntrl:]]' then
      raise exception 'App and task purpose required';
    end if;
  end if;
  if p_action='assist_phone' then
    a=p_value::jsonb;
    if jsonb_typeof(a) is distinct from 'object' or not (a ? 'purpose') or (select count(*) from jsonb_object_keys(a))<>1 or
       jsonb_typeof(a->'purpose') is distinct from 'string' or length(trim(coalesce(a->>'purpose',''))) not between 1 and 160 or a->>'purpose' ~ '[[:cntrl:]]' then
      raise exception 'Task purpose required';
    end if;
  end if;
  if p_action in ('background_download','assist_background','background_navigate','background_scroll','background_screen') then
    a=p_value::jsonb;
    if jsonb_typeof(a) is distinct from 'object' then raise exception 'Invalid background request'; end if;
    if p_action in ('background_download','assist_background') and
      (jsonb_typeof(a->'purpose') is distinct from 'string' or length(trim(coalesce(a->>'purpose',''))) not between 1 and 160 or a->>'purpose' ~ '[[:cntrl:]]') then
      raise exception 'Background task purpose required';
    end if;
    if p_action in ('background_download','assist_background','background_navigate') and
      (jsonb_typeof(a->'url') is distinct from 'string' or length(a->>'url')>800 or
       coalesce(a->>'url','') !~ '^https://[A-Za-z0-9][A-Za-z0-9.-]*([/?#][^[:space:]]*)?$' or position(chr(92) in a->>'url')>0) then
      raise exception 'Public HTTPS URL required';
    end if;
    if p_action='background_download' and
      (not (a ?& array['purpose','url','filename','sha256']) or (select count(*) from jsonb_object_keys(a))<>4 or length(a->>'url')>550 or
       jsonb_typeof(a->'filename') is distinct from 'string' or coalesce(a->>'filename','') !~ '^[A-Za-z0-9][A-Za-z0-9._ -]{0,119}$' or
       a->>'filename' ~ '[. ]$' or position('..' in a->>'filename')>0 or
       jsonb_typeof(a->'sha256') is distinct from 'string' or coalesce(a->>'sha256','') !~ '^([a-f0-9]{64})?$') then raise exception 'Invalid download specification'; end if;
    if p_action='assist_background' and (not (a ?& array['purpose','url']) or (select count(*) from jsonb_object_keys(a))<>2) then raise exception 'Invalid private browser specification'; end if;
    if p_action='background_navigate' and (not (a ? 'url') or (select count(*) from jsonb_object_keys(a))<>1) then raise exception 'Invalid navigation'; end if;
    if p_action='background_scroll' and (not (a ? 'pixels') or (select count(*) from jsonb_object_keys(a))<>1 or
       jsonb_typeof(a->'pixels') is distinct from 'number' or a->>'pixels' !~ '^-?[0-9]+$' or (a->>'pixels')::numeric not between -1600 and 1600 or (a->>'pixels')::numeric=0) then raise exception 'Invalid scroll'; end if;
    if p_action='background_screen' and a<>'{}'::jsonb then raise exception 'No screen arguments expected'; end if;
  end if;
  if exists(select 1 from palm_private.tasks where state in ('pending','claimed')) then raise exception 'One task at a time'; end if;
  if (select count(*) from palm_private.tasks)>=100 then raise exception 'Task limit'; end if;
  insert into palm_private.tasks(action,value) values(p_action,p_value) returning * into t;
  return to_jsonb(t)-'expires';
end $function$;

CREATE OR REPLACE FUNCTION public.palm_plugin(p_hash text, p_op text, p_action text DEFAULT NULL::text, p_value text DEFAULT NULL::text, p_id uuid DEFAULT NULL::uuid)
 RETURNS jsonb
 LANGUAGE plpgsql
 SET search_path TO ''
AS $function$
declare c palm_private.plugins%rowtype; d palm_private.device%rowtype; answer jsonb; image_data text; actual text;
begin
  perform pg_advisory_xact_lock(82491831);
  select * into d from palm_private.device where singleton;
  select * into c from palm_private.plugins where fingerprint=p_hash and not revoked and expires>now() and device_fingerprint=d.fingerprint;
  if not found then return jsonb_build_object('error','unauthorized'); end if;
  if c.window_started<=now()-interval '1 minute' then
    update palm_private.plugins set window_started=now(),window_calls=1 where id=c.id;
  elsif c.window_calls>=120 then return jsonb_build_object('error','rate_limited');
  else update palm_private.plugins set window_calls=window_calls+1 where id=c.id; end if;
  perform palm_private.sweep();
  if p_op='auth' then return jsonb_build_object('scope',c.scope); end if;
  if p_op='online' then return jsonb_build_object('online',palm_private.online()); end if;
  if p_op='request' then
    if p_action is null or p_action not in ('open_url','open_app','share_text','screen','tap','swipe','type_text','update_app','assist_session','assist_phone','background_download','assist_background','background_navigate','background_scroll','background_screen') then return jsonb_build_object('error','unsupported'); end if;
    if (p_action in ('screen','tap','swipe','type_text','assist_session','assist_phone','background_download','assist_background','background_navigate','background_scroll','background_screen') and c.scope<>'control') or (p_action='update_app' and c.scope<>'updates') then return jsonb_build_object('error','scope_denied'); end if;
    if p_action in ('background_navigate','background_scroll','background_screen') and not palm_private.background_grant(c.id) then return jsonb_build_object('error','background_grant_required'); end if;
    if c.last_request>now()-interval '3 seconds' then return jsonb_build_object('error','rate_limited'); end if;
    if not palm_private.online() then return jsonb_build_object('error','phone_offline'); end if;
    if exists(select 1 from palm_private.tasks where state in ('pending','claimed')) then return jsonb_build_object('error','phone_busy'); end if;
    begin
      answer:=palm_private.request(p_action,p_value);
      update palm_private.tasks set plugin_id=c.id where id=(answer->>'id')::uuid;
      update palm_private.plugins set last_request=now() where id=c.id;
      return jsonb_build_object('id',answer->>'id','state','pending','requires_phone_approval',true);
    exception when others then return jsonb_build_object('error','invalid_request'); end;
  end if;
  if p_op not in ('status','cancel','screen','finish') then return jsonb_build_object('error','unsupported'); end if;
  if p_id is null or not exists(select 1 from palm_private.tasks where id=p_id and plugin_id=c.id) then return jsonb_build_object('error','not_found'); end if;
  if p_op='status' then return coalesce(palm_private.status(p_id),jsonb_build_object('error','not_found')); end if;
  if p_op='cancel' then return jsonb_build_object('cancelled',palm_private.cancel(p_id)); end if;
  if c.scope<>'control' then return jsonb_build_object('error','scope_denied'); end if;
  if p_op='finish' then return palm_private.finish_assistance(p_id,c.id); end if;
  if not palm_private.online() then return jsonb_build_object('error','phone_offline'); end if;
  select image,actual_package into image_data,actual from palm_private.screens where id=p_id and expires>now();
  if not found then return jsonb_build_object('error','screen_unavailable'); end if;
  return jsonb_build_object('image',image_data,'package',actual);
end $function$;

CREATE OR REPLACE FUNCTION public.palm_phone(p_hash text, p_op text, p_session uuid DEFAULT NULL::uuid, p_id uuid DEFAULT NULL::uuid, p_state text DEFAULT NULL::text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SET search_path TO ''
AS $function$
declare d palm_private.device%rowtype; t palm_private.tasks%rowtype; a jsonb;
begin
  -- Serialize lifecycle transitions for the single paired device.
  perform pg_advisory_xact_lock(82491831);
  select * into d from palm_private.device where singleton and fingerprint=p_hash;
  if not found then raise exception 'Device not paired'; end if;
  perform palm_private.sweep();
  if p_op='begin' then
    delete from palm_private.screens where id in (select id from palm_private.tasks);
    update palm_private.tasks set state=case when state='pending' then 'cancelled' else 'unknown' end where state in ('pending','claimed');
    update palm_private.device set session=gen_random_uuid(),last_seen=now(),deadline=now()+interval '30 minutes' where singleton returning * into d;
    return jsonb_build_object('session',d.session);
  end if;
  if d.session is null or d.session is distinct from p_session or d.deadline<=now() then raise exception 'Session expired'; end if;
  update palm_private.device set last_seen=now() where singleton;
  if p_op='stop' then
    delete from palm_private.screens where id in (select id from palm_private.tasks);
    update palm_private.device set session=null where singleton;
    update palm_private.tasks set state=case when state='pending' then 'cancelled' else 'unknown' end where state in ('pending','claimed');
    return jsonb_build_object('ok',true);
  elsif p_op='poll' then
    select * into t from palm_private.tasks where state='pending' order by expires limit 1;
    return jsonb_build_object('task',case when t.id is null then null else (to_jsonb(t)-'expires'-'grant_session') || jsonb_build_object('requested_by',coalesce((select label from palm_private.plugins where id=t.plugin_id),'ChatGPT / owner')) end);
  elsif p_op='claim' or p_op='decline' then
    update palm_private.tasks set state=case when p_op='claim' then 'claimed' else 'declined' end,
      expires=case when p_op='claim' then now()+case when action='background_download' then interval '120 seconds' else interval '20 seconds' end else expires end
      where id=p_id and state='pending' and expires>now() returning * into t;
  elsif p_op='result' and p_state in ('launched','failed') then
    update palm_private.tasks set state=p_state,grant_session=case when p_state='launched' and action in ('assist_phone','assist_session','assist_background') then d.session else null end where id=p_id and state='claimed' and expires>now() and (action not in ('screen','background_screen','background_download') or p_state='failed') returning * into t;
  elsif p_op='background_result' then
    if p_state is null or length(p_state)>1024 then raise exception 'Invalid result'; end if;
    a=p_state::jsonb;
    select * into t from palm_private.tasks where id=p_id and action='background_download' and state='claimed' and expires>now();
    if not found or jsonb_typeof(a) is distinct from 'object' or not (a ?& array['filename','bytes','sha256','verified']) or (select count(*) from jsonb_object_keys(a))<>4 or
      a->>'filename' is distinct from (left(t.id::text,8)||'-'||(t.value::jsonb->>'filename')) or
      jsonb_typeof(a->'bytes') is distinct from 'number' or coalesce(a->>'bytes','') !~ '^[0-9]+$' or (a->>'bytes')::numeric not between 1 and 104857600 or
      coalesce(a->>'sha256','') !~ '^[a-f0-9]{64}$' or jsonb_typeof(a->'verified') is distinct from 'boolean' or
      (a->>'verified')::boolean is distinct from ((t.value::jsonb->>'sha256')<>'') or
      ((t.value::jsonb->>'sha256')<>'' and a->>'sha256' is distinct from (t.value::jsonb->>'sha256')) then raise exception 'Invalid download receipt'; end if;
    update palm_private.tasks set state='launched',detail=a::text where id=t.id returning * into t;
  elsif p_op='failure' and p_state in ('capture_android_error','capture_mask_failed','protected_or_unavailable_window','window_changed','action_rejected','upload_failed') then
    update palm_private.tasks set state='failed',detail=p_state where id=p_id and state='claimed' and expires>now() returning * into t;
  else raise exception 'Unsupported operation'; end if;
  if t.id is null then raise exception 'Task not actionable'; end if;
  return to_jsonb(t)-'expires'-'grant_session';
end $function$;

CREATE OR REPLACE FUNCTION public.palm_screen_result_v2(p_hash text, p_session uuid, p_id uuid, p_image text, p_package text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SET search_path TO ''
AS $function$
declare d palm_private.device%rowtype; t palm_private.tasks%rowtype;
begin
  perform pg_advisory_xact_lock(82491831);
  perform palm_private.sweep();
  select * into d from palm_private.device where singleton and fingerprint=p_hash and session=p_session and deadline>now();
  if not found then raise exception 'Device session unavailable'; end if;
  if p_image is null or length(p_image) not between 4 and 130000 or p_image !~ '^/9j/[A-Za-z0-9+/]*={0,2}$' then raise exception 'Invalid image'; end if;
  if p_package is null or length(p_package)>200 or p_package !~ '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$' then raise exception 'Invalid package'; end if;
  update palm_private.tasks set state='launched' where id=p_id and state='claimed' and expires>now()
    and ((action='screen' and p_package<>'com.palmrelay.mobile.background' and value::jsonb->>'package' in (p_package,'current'))
      or (action='background_screen' and p_package='com.palmrelay.mobile.background' and palm_private.background_grant(plugin_id))) returning * into t;
  if not found then raise exception 'Screen request expired or app changed'; end if;
  insert into palm_private.screens(id,image,actual_package) values(p_id,p_image,p_package);
  return jsonb_build_object('id',p_id,'state','launched');
end $function$;

CREATE OR REPLACE FUNCTION palm_private.finish_assistance(p_id uuid, p_plugin uuid DEFAULT NULL::uuid)
 RETURNS jsonb
 LANGUAGE plpgsql
 SET search_path TO ''
AS $function$
declare t palm_private.tasks%rowtype; d palm_private.device%rowtype;
begin
  perform pg_advisory_xact_lock(82491831);
  perform palm_private.sweep();
  select * into t from palm_private.tasks where id=p_id and plugin_id is not distinct from p_plugin
    and action in ('assist_phone','assist_session','assist_background') and state='launched';
  if not found then return jsonb_build_object('error','not_found'); end if;
  if t.finished_at is not null then return jsonb_build_object('finished',true,'already_finished',true); end if;
  select * into d from palm_private.device where singleton;
  if not found or d.session is null or t.grant_session is null or d.session is distinct from t.grant_session or d.deadline<=now() then
    return jsonb_build_object('finished',true,'already_ended',true);
  end if;
  if exists(select 1 from palm_private.tasks n where n.action in ('assist_phone','assist_session','assist_background')
    and n.state='launched' and n.grant_session=d.session and (n.expires,n.id)>(t.expires,t.id)) then
    return jsonb_build_object('error','superseded');
  end if;
  if exists(select 1 from palm_private.tasks where state in ('pending','claimed')) then
    return jsonb_build_object('error','phone_busy');
  end if;
  -- Invalidate the transport; the existing device client immediately disarms
  -- on its next poll, then reconnects without any assistance grant.
  update palm_private.device set session=null where singleton and session=t.grant_session;
  update palm_private.tasks set finished_at=now() where id=t.id;
  -- All screenshots reference tasks (ON DELETE CASCADE); explicit scope is required by safeupdate.
  delete from palm_private.screens where id in (select id from palm_private.tasks);
  return jsonb_build_object('finished',true,'reconnecting',true);
end $function$;

commit;
