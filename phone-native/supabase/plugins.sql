-- Private per-AI credentials. Apply after schema.sql and control.sql.
-- Registration/revocation require the owner's authenticated database connection.
begin;
create table palm_private.plugins (
  id uuid primary key default gen_random_uuid(),
  label text not null check(length(label) between 1 and 64),
  fingerprint text unique not null check(fingerprint ~ '^[a-f0-9]{64}$'),
  device_fingerprint text not null check(device_fingerprint ~ '^[a-f0-9]{64}$'),
  scope text not null check(scope in ('basic','control','updates')),
  expires timestamptz not null,
  revoked boolean not null default false,
  last_request timestamptz,
  window_started timestamptz not null default now(),
  window_calls integer not null default 0
);
alter table palm_private.plugins enable row level security;
revoke all on palm_private.plugins from public,anon,authenticated;
grant select,update on palm_private.plugins to service_role;
alter table palm_private.tasks add column plugin_id uuid references palm_private.plugins(id);
create index palm_tasks_plugin_idx on palm_private.tasks(plugin_id);
grant execute on function palm_private.online(),palm_private.request(text,text),palm_private.status(uuid),palm_private.cancel(uuid) to service_role;

create function palm_private.plugin_register(p_label text,p_hash text,p_scope text default 'basic',p_days integer default 30)
returns jsonb language plpgsql security invoker set search_path='' as $$
declare d palm_private.device%rowtype; p palm_private.plugins%rowtype;
begin
  perform pg_advisory_xact_lock(82491831);
  select * into d from palm_private.device where singleton;
  if not found then raise exception 'Pair your phone first'; end if;
  if p_label is null or length(trim(p_label)) not between 1 and 64 or p_label ~ '[[:cntrl:]]' or
     p_hash is null or p_hash !~ '^[a-f0-9]{64}$' or p_hash=d.fingerprint or
     p_scope is null or p_scope not in ('basic','control','updates') or
     p_days is null or p_days not between 1 and 90 then raise exception 'Invalid plugin registration'; end if;
  if (select count(*) from palm_private.plugins where not revoked and expires>now())>=20 then raise exception 'Plugin limit'; end if;
  insert into palm_private.plugins(label,fingerprint,device_fingerprint,scope,expires)
    values(trim(p_label),p_hash,d.fingerprint,p_scope,now()+make_interval(days=>p_days)) returning * into p;
  return jsonb_build_object('id',p.id,'label',p.label,'scope',p.scope,'expires',p.expires);
end $$;
create function palm_private.plugin_list() returns jsonb language sql stable security invoker set search_path='' as $$
  select coalesce(jsonb_agg(jsonb_build_object('id',p.id,'label',p.label,'scope',p.scope,'expires',p.expires,'active',not p.revoked and p.expires>now() and exists(select 1 from palm_private.device d where d.singleton and d.fingerprint=p.device_fingerprint)) order by p.label),'[]'::jsonb) from palm_private.plugins p
$$;
create function palm_private.plugin_revoke(p_id uuid) returns boolean language plpgsql security invoker set search_path='' as $$
begin
  perform pg_advisory_xact_lock(82491831);
  update palm_private.plugins set revoked=true where id=p_id and not revoked;
  if not found then return false; end if;
  update palm_private.tasks set state='cancelled' where plugin_id=p_id and state='pending';
  delete from palm_private.screens s using palm_private.tasks t where s.id=t.id and t.plugin_id=p_id;
  return true;
end $$;
revoke all on function palm_private.plugin_register(text,text,text,integer),palm_private.plugin_list(),palm_private.plugin_revoke(uuid) from public,anon,authenticated,service_role;

-- Never authorize by the supplied plugin ID. Resolve authenticated credential to
-- one live, device-bound registration, and enforce scope/ownership atomically.
create function public.palm_plugin(p_hash text,p_op text,p_action text default null,p_value text default null,p_id uuid default null)
returns jsonb language plpgsql security invoker set search_path='' as $$
declare c palm_private.plugins%rowtype; d palm_private.device%rowtype; answer jsonb; image_data text;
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
    if p_action is null or p_action not in ('open_url','open_app','share_text','screen','tap','swipe','type_text','update_app') then return jsonb_build_object('error','unsupported'); end if;
    if (p_action in ('screen','tap','swipe','type_text') and c.scope<>'control') or (p_action='update_app' and c.scope<>'updates') then return jsonb_build_object('error','scope_denied'); end if;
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
  if p_op not in ('status','cancel','screen') then return jsonb_build_object('error','unsupported'); end if;
  if p_id is null or not exists(select 1 from palm_private.tasks where id=p_id and plugin_id=c.id) then return jsonb_build_object('error','not_found'); end if;
  if p_op='status' then return coalesce(palm_private.status(p_id),jsonb_build_object('error','not_found')); end if;
  if p_op='cancel' then return jsonb_build_object('cancelled',palm_private.cancel(p_id)); end if;
  if c.scope<>'control' then return jsonb_build_object('error','scope_denied'); end if;
  if not palm_private.online() then return jsonb_build_object('error','phone_offline'); end if;
  select image into image_data from palm_private.screens where id=p_id and expires>now();
  if not found then return jsonb_build_object('error','screen_unavailable'); end if;
  return jsonb_build_object('image',image_data);
end $$;
revoke all on function public.palm_plugin(text,text,text,text,uuid) from public,anon,authenticated;
grant execute on function public.palm_plugin(text,text,text,text,uuid) to service_role;

-- Expiry/revocation must also prevent a pending request from being claimed.
-- The original phone endpoint invokes sweep before polling/claiming.
create or replace function palm_private.sweep() returns void language plpgsql security invoker set search_path='' as $$
begin
  delete from palm_private.screens where expires<=now();
  update palm_private.tasks set state='cancelled'
    where state='pending' and plugin_id in (
      select p.id from palm_private.plugins p where p.revoked or p.expires<=now() or not exists(select 1 from palm_private.device d where d.singleton and d.fingerprint=p.device_fingerprint)
    );
  update palm_private.tasks set state=case when state='pending' then 'expired' else 'unknown' end
    where state in ('pending','claimed') and expires<=now();
  delete from palm_private.tasks where expires<now()-interval '10 minutes';
  update palm_private.device set session=null where deadline<=now();
end $$;
commit;
