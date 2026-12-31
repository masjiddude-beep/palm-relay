-- Clear screenshots at relay lifecycle boundaries using an explicit task scope.
-- Hosted PostgREST enables safeupdate; bare DELETE is rejected in real HTTP calls.
begin;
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
  delete from palm_private.screens where id in (select id from palm_private.tasks);
  update palm_private.tasks set state=case when state='pending' then 'cancelled' else 'unknown' end where state in ('pending','claimed');
  insert into palm_private.device(singleton,fingerprint) values(true,p_hash)
    on conflict(singleton) do update set fingerprint=excluded.fingerprint,session=null,last_seen=null,deadline=null;
  return 'Phone fingerprint registered';
end $$;
commit;
