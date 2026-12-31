-- Single-owner relay. All tables private, RLS enabled, no direct client access.
begin;
create schema palm_private;
revoke all on schema palm_private from public, anon, authenticated;
grant usage on schema palm_private to service_role;
create table palm_private.device (
  singleton boolean primary key default true check(singleton),
  fingerprint text not null check(fingerprint ~ '^[0-9a-f]{64}$'),
  session uuid,
  last_seen timestamptz,
  deadline timestamptz
);
create table palm_private.tasks (
  id uuid primary key default gen_random_uuid(),
  action text not null check(action in ('open_url','open_app','share_text','update_app')),
  value text not null check(length(value) between 1 and 1000),
  state text not null default 'pending' check(state in ('pending','claimed','declined','launched','failed','cancelled','expired','unknown')),
  expires timestamptz not null default now()+interval '120 seconds'
);
alter table palm_private.device enable row level security;
alter table palm_private.tasks enable row level security;
revoke all on all tables in schema palm_private from public,anon,authenticated;
grant select,insert,update,delete on all tables in schema palm_private to service_role;
create function palm_private.sweep() returns void language plpgsql security invoker set search_path='' as $$
begin
  update palm_private.tasks set state=case when state='pending' then 'expired' else 'unknown' end
    where state in ('pending','claimed') and expires<=now();
  delete from palm_private.tasks where expires<now()-interval '10 minutes';
  update palm_private.device set session=null where deadline<=now();
end $$;
revoke all on function palm_private.sweep() from public,anon,authenticated;
grant execute on function palm_private.sweep() to service_role;
create function public.palm_phone(p_hash text,p_op text,p_session uuid default null,p_id uuid default null,p_state text default null)
returns jsonb language plpgsql security invoker set search_path='' as $$
declare d palm_private.device%rowtype; t palm_private.tasks%rowtype;
begin
  -- Serialize lifecycle transitions for the single paired device.
  perform pg_advisory_xact_lock(82491831);
  select * into d from palm_private.device where singleton and fingerprint=p_hash;
  if not found then raise exception 'Device not paired'; end if;
  perform palm_private.sweep();
  if p_op='begin' then
    update palm_private.tasks set state=case when state='pending' then 'cancelled' else 'unknown' end where state in ('pending','claimed');
    update palm_private.device set session=gen_random_uuid(),last_seen=now(),deadline=now()+interval '30 minutes' where singleton returning * into d;
    return jsonb_build_object('session',d.session);
  end if;
  if d.session is null or d.session is distinct from p_session or d.deadline<=now() then raise exception 'Session expired'; end if;
  update palm_private.device set last_seen=now() where singleton;
  if p_op='stop' then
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
    update palm_private.tasks set state=p_state where id=p_id and state='claimed' and expires>now() returning * into t;
  else raise exception 'Unsupported operation'; end if;
  if t.id is null then raise exception 'Task not actionable'; end if;
  return to_jsonb(t)-'expires';
end $$;
revoke all on function public.palm_phone(text,text,uuid,uuid,text) from public,anon,authenticated;
grant execute on function public.palm_phone(text,text,uuid,uuid,text) to service_role;

-- Administrative functions are only callable from the authenticated owner's
-- database connector (postgres) or a privileged, separate service account.
create function palm_private.pair(p_hash text) returns text language plpgsql security invoker set search_path='' as $$
begin
  if p_hash is null or p_hash !~ '^[a-f0-9]{64}$' then raise exception 'Invalid pairing fingerprint'; end if;
  perform pg_advisory_xact_lock(82491831);
  update palm_private.tasks set state=case when state='pending' then 'cancelled' else 'unknown' end where state in ('pending','claimed');
  insert into palm_private.device(singleton,fingerprint) values(true,p_hash)
    on conflict(singleton) do update set fingerprint=excluded.fingerprint,session=null,last_seen=null,deadline=null;
  return 'Phone fingerprint registered';
end $$;
create function palm_private.online() returns boolean language sql stable security invoker set search_path='' as $$
select coalesce((select session is not null and deadline>now() and last_seen>now()-interval '15 seconds' from palm_private.device where singleton),false)
$$;
create function palm_private.request(p_action text,p_value text) returns jsonb language plpgsql security invoker set search_path='' as $$
declare t palm_private.tasks%rowtype; a jsonb;
begin
  perform pg_advisory_xact_lock(82491831);
  perform palm_private.sweep();
  if not palm_private.online() then raise exception 'Phone offline'; end if;
  if p_action is null or p_action not in ('open_url','open_app','share_text','update_app') or p_value is null or length(p_value) not between 1 and 1000 or p_value ~ '[[:cntrl:]]' then raise exception 'Invalid action'; end if;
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
  if exists(select 1 from palm_private.tasks where state in ('pending','claimed')) then raise exception 'One task at a time'; end if;
  if (select count(*) from palm_private.tasks)>=100 then raise exception 'Task limit'; end if;
  insert into palm_private.tasks(action,value) values(p_action,p_value) returning * into t;
  return to_jsonb(t)-'expires';
end $$;
create function palm_private.status(p_id uuid) returns jsonb language sql stable security invoker set search_path='' as $$
select jsonb_build_object('id',id,'action',action,'state',case when expires<=now() and state='pending' then 'expired' when expires<=now() and state='claimed' then 'unknown' else state end) from palm_private.tasks where id=p_id and expires>now()-interval '10 minutes'
$$;
create function palm_private.cancel(p_id uuid) returns boolean language plpgsql security invoker set search_path='' as $$
begin
  perform pg_advisory_xact_lock(82491831);
  update palm_private.tasks set state='cancelled' where id=p_id and state='pending' and expires>now();
  return found;
end $$;
revoke all on all functions in schema palm_private from public,anon,authenticated;
grant execute on function palm_private.sweep() to service_role;
commit;
