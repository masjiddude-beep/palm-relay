-- Follow-up to finish_assistance.sql; preserve task ownership and transport checks.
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
  -- All screenshots reference tasks (ON DELETE CASCADE); explicit scope is required by safeupdate.
  delete from palm_private.screens where id in (select id from palm_private.tasks);
  return jsonb_build_object('finished',true,'reconnecting',true);
end $function$;
