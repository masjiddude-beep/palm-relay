-- An explicit, idempotent finish signal revokes only the latest approved task's
-- transport grant. Existing Android releases already disarm on session invalidation.
begin;
alter table palm_private.tasks add column grant_session uuid;
alter table palm_private.tasks add column finished_at timestamptz;
-- On an upgrade, recognize only the latest successful invitation from the
-- currently attached transport. Claims expire 20 seconds after acceptance.
with latest as (
  select t.id,d.session from palm_private.tasks t cross join palm_private.device d
  where d.singleton and d.session is not null and d.deadline>now()
    and t.action in ('assist_phone','assist_session') and t.state='launched'
    and t.expires-interval '20 seconds'>=d.deadline-interval '30 minutes'
  order by t.expires desc,t.id desc limit 1
)
update palm_private.tasks t set grant_session=l.session from latest l where t.id=l.id;

create function palm_private.finish_assistance(p_id uuid,p_plugin uuid default null)
returns jsonb language plpgsql security invoker set search_path='' as $$
declare t palm_private.tasks%rowtype; d palm_private.device%rowtype;
begin
  perform pg_advisory_xact_lock(82491831);
  perform palm_private.sweep();
  select * into t from palm_private.tasks where id=p_id and plugin_id is not distinct from p_plugin
    and action in ('assist_phone','assist_session') and state='launched';
  if not found then return jsonb_build_object('error','not_found'); end if;
  if t.finished_at is not null then return jsonb_build_object('finished',true,'already_finished',true); end if;
  select * into d from palm_private.device where singleton;
  if not found or d.session is null or t.grant_session is null or d.session is distinct from t.grant_session or d.deadline<=now() then
    return jsonb_build_object('finished',true,'already_ended',true);
  end if;
  if exists(select 1 from palm_private.tasks n where n.action in ('assist_phone','assist_session')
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
  delete from palm_private.screens;
  return jsonb_build_object('finished',true,'reconnecting',true);
end $$;
revoke all on function palm_private.finish_assistance(uuid,uuid) from public,anon,authenticated;
grant execute on function palm_private.finish_assistance(uuid,uuid) to service_role;

create or replace function public.palm_phone(p_hash text,p_op text,p_session uuid default null,p_id uuid default null,p_state text default null)
returns jsonb language plpgsql security invoker set search_path='' as $$
declare d palm_private.device%rowtype; t palm_private.tasks%rowtype;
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
      expires=case when p_op='claim' then now()+interval '20 seconds' else expires end
      where id=p_id and state='pending' and expires>now() returning * into t;
  elsif p_op='result' and p_state in ('launched','failed') then
    update palm_private.tasks set state=p_state,grant_session=case when p_state='launched' and action in ('assist_phone','assist_session') then d.session else null end where id=p_id and state='claimed' and expires>now() and (action<>'screen' or p_state='failed') returning * into t;
  elsif p_op='failure' and p_state in ('capture_android_error','capture_mask_failed','protected_or_unavailable_window','window_changed','action_rejected','upload_failed') then
    update palm_private.tasks set state='failed',detail=p_state where id=p_id and state='claimed' and expires>now() returning * into t;
  else raise exception 'Unsupported operation'; end if;
  if t.id is null then raise exception 'Task not actionable'; end if;
  return to_jsonb(t)-'expires'-'grant_session';
end $$;



create or replace function palm_private.status(p_id uuid) returns jsonb language sql stable security invoker set search_path='' as $$
select jsonb_build_object('id',id,'action',action,'state',case when expires<=now() and state='pending' then 'expired' when expires<=now() and state='claimed' then 'unknown' else state end,'detail',detail,'assistance_finished',case when action in ('assist_phone','assist_session') then finished_at is not null else null end)
from palm_private.tasks where id=p_id and expires>now()-interval '10 minutes'
$$;


create or replace function public.palm_plugin(p_hash text,p_op text,p_action text default null,p_value text default null,p_id uuid default null)
returns jsonb language plpgsql security invoker set search_path='' as $$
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
    if p_action is null or p_action not in ('open_url','open_app','share_text','screen','tap','swipe','type_text','update_app','assist_session','assist_phone') then return jsonb_build_object('error','unsupported'); end if;
    if (p_action in ('screen','tap','swipe','type_text','assist_session','assist_phone') and c.scope<>'control') or (p_action='update_app' and c.scope<>'updates') then return jsonb_build_object('error','scope_denied'); end if;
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
end $$;


commit;
