begin;
alter table palm_private.tasks drop constraint tasks_action_check;
alter table palm_private.tasks add constraint tasks_action_check check(action in ('open_url','open_app','share_text','update_app','screen','tap','swipe','type_text'));
create table palm_private.screens (
  id uuid primary key references palm_private.tasks(id) on delete cascade,
  image text not null check(length(image) between 4 and 130000),
  expires timestamptz not null default now()+interval '60 seconds'
);
alter table palm_private.screens enable row level security;
revoke all on palm_private.screens from public,anon,authenticated;
grant select,insert,delete on palm_private.screens to service_role;
create or replace function palm_private.sweep() returns void language plpgsql security invoker set search_path='' as $$
begin
  delete from palm_private.screens where expires<=now();
  update palm_private.tasks set state=case when state='pending' then 'expired' else 'unknown' end
    where state in ('pending','claimed') and expires<=now();
  delete from palm_private.tasks where expires<now()-interval '10 minutes';
  update palm_private.device set session=null where deadline<=now();
end $$;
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
    delete from palm_private.screens;
    update palm_private.tasks set state=case when state='pending' then 'cancelled' else 'unknown' end where state in ('pending','claimed');
    update palm_private.device set session=gen_random_uuid(),last_seen=now(),deadline=now()+interval '30 minutes' where singleton returning * into d;
    return jsonb_build_object('session',d.session);
  end if;
  if d.session is null or d.session is distinct from p_session or d.deadline<=now() then raise exception 'Session expired'; end if;
  update palm_private.device set last_seen=now() where singleton;
  if p_op='stop' then
    delete from palm_private.screens;
    update palm_private.device set session=null where singleton;
    update palm_private.tasks set state=case when state='pending' then 'cancelled' else 'unknown' end where state in ('pending','claimed');
    return jsonb_build_object('ok',true);
  elsif p_op='poll' then
    select * into t from palm_private.tasks where state='pending' order by expires limit 1;
    return jsonb_build_object('task',case when t.id is null then null else to_jsonb(t)-'expires' end);
  elsif p_op='claim' or p_op='decline' then
    update palm_private.tasks set state=case when p_op='claim' then 'claimed' else 'declined' end,
      expires=case when p_op='claim' then now()+interval '20 seconds' else expires end
      where id=p_id and state='pending' and expires>now() returning * into t;
  elsif p_op='result' and p_state in ('launched','failed') then
    update palm_private.tasks set state=p_state where id=p_id and state='claimed' and expires>now() and (action<>'screen' or p_state='failed') returning * into t;
  else raise exception 'Unsupported operation'; end if;
  if t.id is null then raise exception 'Task not actionable'; end if;
  return to_jsonb(t)-'expires';
end $$;
create or replace function palm_private.pair(p_hash text) returns text language plpgsql security invoker set search_path='' as $$
begin
  if p_hash is null or p_hash !~ '^[a-f0-9]{64}$' then raise exception 'Invalid pairing fingerprint'; end if;
  perform pg_advisory_xact_lock(82491831);
  delete from palm_private.screens;
  update palm_private.tasks set state=case when state='pending' then 'cancelled' else 'unknown' end where state in ('pending','claimed');
  insert into palm_private.device(singleton,fingerprint) values(true,p_hash)
    on conflict(singleton) do update set fingerprint=excluded.fingerprint,session=null,last_seen=null,deadline=null;
  return 'Phone fingerprint registered';
end $$;
create or replace function palm_private.request(p_action text,p_value text) returns jsonb language plpgsql security invoker set search_path='' as $$
declare t palm_private.tasks%rowtype; a jsonb;
begin
  perform pg_advisory_xact_lock(82491831);
  perform palm_private.sweep();
  if not palm_private.online() then raise exception 'Phone offline'; end if;
  if p_action is null or p_action not in ('open_url','open_app','share_text','update_app','screen','tap','swipe','type_text') or p_value is null or length(p_value) not between 1 and 1000 or p_value ~ '[[:cntrl:]]' then raise exception 'Invalid action'; end if;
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
    if jsonb_typeof(a)<>'object' or coalesce(a->>'package','') !~ '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$' then raise exception 'Explicit target package required'; end if;
    if p_action in ('tap','swipe') and (jsonb_typeof(a->'x') is distinct from 'number' or jsonb_typeof(a->'y') is distinct from 'number' or (a->>'x')::numeric not between 0.06 and 0.94 or (a->>'y')::numeric not between 0.06 and 0.94) then raise exception 'Coordinates must be normalized within screen bounds'; end if;
    if p_action='swipe' and (jsonb_typeof(a->'x2') is distinct from 'number' or jsonb_typeof(a->'y2') is distinct from 'number' or (a->>'x2')::numeric not between 0.06 and 0.94 or (a->>'y2')::numeric not between 0.06 and 0.94) then raise exception 'Swipe endpoint required'; end if;
    if p_action='type_text' and (jsonb_typeof(a->'text') is distinct from 'string' or length(a->>'text') not between 1 and 300 or a->>'text' ~ '[[:cntrl:]]') then raise exception 'Plain text required'; end if;
  end if;
  if exists(select 1 from palm_private.tasks where state in ('pending','claimed')) then raise exception 'One task at a time'; end if;
  if (select count(*) from palm_private.tasks)>=100 then raise exception 'Task limit'; end if;
  insert into palm_private.tasks(action,value) values(p_action,p_value) returning * into t;
  return to_jsonb(t)-'expires';
end $$;

create function public.palm_screen_result(p_hash text,p_session uuid,p_id uuid,p_image text)
returns jsonb language plpgsql security invoker set search_path='' as $$
declare d palm_private.device%rowtype; t palm_private.tasks%rowtype;
begin
  perform pg_advisory_xact_lock(82491831);
  perform palm_private.sweep();
  select * into d from palm_private.device where singleton and fingerprint=p_hash and session=p_session and deadline>now();
  if not found then raise exception 'Device session unavailable'; end if;
  if p_image is null or length(p_image) not between 4 and 130000 or p_image !~ '^[A-Za-z0-9+/]+={0,2}$' then raise exception 'Invalid image'; end if;
  update palm_private.tasks set state='launched'
    where id=p_id and action='screen' and state='claimed' and expires>now() returning * into t;
  if not found then raise exception 'Screen request expired'; end if;
  insert into palm_private.screens(id,image) values(p_id,p_image);
  return jsonb_build_object('id',p_id,'state','launched');
end $$;
revoke all on function public.palm_screen_result(text,uuid,uuid,text) from public,anon,authenticated;
grant execute on function public.palm_screen_result(text,uuid,uuid,text) to service_role;
create function palm_private.screen_chunk(p_id uuid,p_offset integer default 1)
returns jsonb language sql stable security invoker set search_path='' as $$
select jsonb_build_object('length',length(image),'offset',p_offset,'chunk',substring(image from p_offset for 10000))
from palm_private.screens where id=p_id and expires>now() and p_offset>=1 and p_offset<=length(image)
$$;
revoke all on function palm_private.screen_chunk(uuid,integer) from public,anon,authenticated,service_role;
commit;
