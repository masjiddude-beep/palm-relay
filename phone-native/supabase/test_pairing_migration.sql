-- Rollback regression for an unpaired disposable project only.
begin;
select pg_advisory_xact_lock(82491831);
do $$begin
  if exists(select 1 from palm_private.device) then raise exception 'Unpaired dev project required'; end if;
  if has_function_privilege('anon','palm_private.migrate_pairing(text)','EXECUTE')
      or has_function_privilege('authenticated','palm_private.migrate_pairing(text)','EXECUTE')
      or has_function_privilege('service_role','palm_private.migrate_pairing(text)','EXECUTE')
      or has_function_privilege('service_role','palm_private.plugin_extend(uuid,integer)','EXECUTE') then
    raise exception 'Unexpected migration privileges';
  end if;
end$$;
select palm_private.pair(repeat('a',64));
select palm_private.plugin_register('Keep',repeat('b',64),'control',30);
select palm_private.plugin_register('Revoked',repeat('c',64),'control',30);
select palm_private.plugin_register('Expired',repeat('d',64),'basic',30);
select palm_private.plugin_revoke(id) from palm_private.plugins where label='Revoked';
update palm_private.plugins set expires=now()-interval '1 day' where label='Expired';
do $$
declare before_expiry timestamptz; result jsonb; s uuid;
begin
  select expires into before_expiry from palm_private.plugins where label='Keep';
  s:=(public.palm_phone(repeat('a',64),'begin')->>'session')::uuid;
  perform palm_private.request('open_url','https://example.org/');
  result:=palm_private.migrate_pairing(repeat('e',64));
  if result->>'preserved_connectors' is distinct from '1' then raise exception 'Unexpected migration count'; end if;
  if exists(select 1 from palm_private.device where session is not null)
      or exists(select 1 from palm_private.tasks where state in ('pending','claimed')) then
    raise exception 'Old transport or task persisted';
  end if;
  if not exists(select 1 from palm_private.plugins where label='Keep' and device_fingerprint=repeat('e',64)
      and scope='control' and expires=before_expiry and not revoked) then raise exception 'Connector changed'; end if;
  if exists(select 1 from palm_private.plugins where label in ('Revoked','Expired') and device_fingerprint=repeat('e',64)) then
    raise exception 'Inactive connector migrated';
  end if;
  if public.palm_plugin(repeat('b',64),'auth')->>'scope' is distinct from 'control'
      or public.palm_plugin(repeat('c',64),'auth')->>'error' is distinct from 'unauthorized'
      or public.palm_plugin(repeat('d',64),'auth')->>'error' is distinct from 'unauthorized' then
    raise exception 'Authentication regression';
  end if;
  result:=palm_private.plugin_extend((select id from palm_private.plugins where label='Keep'),90);
  if result->>'scope' is distinct from 'control' or (result->>'expires')::timestamptz<=before_expiry then
    raise exception 'Renewal failed';
  end if;
  if palm_private.plugin_extend((select id from palm_private.plugins where label='Revoked'))->>'error' is distinct from 'not_active' then
    raise exception 'Revoked connector renewed';
  end if;
end$$;
select 'PASS: owner-only migration, old transport revoked, active keys preserved, no revival, renewal' as result;
rollback;
