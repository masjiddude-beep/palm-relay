-- Owner-only transfer to a replacement installation. Normal pair() continues
-- to revoke old device-bound access; never invoke this automatically.
begin;
create or replace function palm_private.migrate_pairing(p_hash text)
returns jsonb language plpgsql security invoker set search_path='' as $$
declare prior_hash text; moved integer;
begin
  if p_hash is null or p_hash !~ '^[a-f0-9]{64}$' then raise exception 'Invalid pairing fingerprint'; end if;
  perform pg_advisory_xact_lock(82491831);
  select fingerprint into prior_hash from palm_private.device where singleton for update;
  if not found then return jsonb_build_object('error','not_paired'); end if;
  if prior_hash=p_hash then return jsonb_build_object('migrated',true,'already_paired',true); end if;
  if exists(select 1 from palm_private.plugins where fingerprint=p_hash) then raise exception 'Fingerprint conflicts with a plugin'; end if;
  -- The normal pairing path cancels in-flight work, clears screen data and
  -- invalidates the old phone transport. Only the user can approve the new
  -- local assistance grants after reconnecting.
  perform palm_private.pair(p_hash);
  -- Preserve exactly the still-active registrations from the immediately
  -- preceding pairing. Never resurrect obsolete, expired or revoked keys.
  update palm_private.plugins set device_fingerprint=p_hash
    where device_fingerprint=prior_hash and not revoked and expires>now();
  get diagnostics moved=row_count;
  return jsonb_build_object('migrated',true,'preserved_connectors',moved,'requires_new_task_approval',true);
end $$;
revoke all on function palm_private.migrate_pairing(text) from public,anon,authenticated,service_role;

-- A still-active credential can be renewed by the authenticated owner without
-- asking the AI to replace its API key. Expired or revoked credentials are not revived.
create or replace function palm_private.plugin_extend(p_id uuid,p_days integer default 90)
returns jsonb language plpgsql security invoker set search_path='' as $$
declare p palm_private.plugins%rowtype;
begin
  if p_days is null or p_days not between 1 and 90 then raise exception 'Invalid renewal interval'; end if;
  perform pg_advisory_xact_lock(82491831);
  update palm_private.plugins set expires=greatest(expires,now()+make_interval(days=>p_days))
    where id=p_id and not revoked and expires>now()
      and device_fingerprint=(select fingerprint from palm_private.device where singleton)
    returning * into p;
  if not found then return jsonb_build_object('error','not_active'); end if;
  return jsonb_build_object('id',p.id,'label',p.label,'scope',p.scope,'expires',p.expires);
end $$;
revoke all on function palm_private.plugin_extend(uuid,integer) from public,anon,authenticated,service_role;
commit;
