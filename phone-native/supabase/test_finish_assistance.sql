-- Run on a disposable, unpaired development database after all migrations.
-- The transaction rolls back all synthetic data; never run on a paired project.
begin;
select pg_advisory_xact_lock(82491831);
do $$begin
  if exists(select 1 from palm_private.device) then raise exception 'Unpaired dev project required'; end if;
end$$;
select palm_private.pair(repeat('1',64));
select palm_private.plugin_register('Finish test',repeat('2',64),'control',1);
select palm_private.plugin_register('Other test',repeat('3',64),'control',1);
set local role service_role;
do $$
declare s uuid; invite uuid; shot uuid; p jsonb;
begin
  s:=(public.palm_phone(repeat('1',64),'begin')->>'session')::uuid;
  p:=public.palm_plugin(repeat('2',64),'request','assist_phone','{"purpose":"Synthetic finish regression"}');
  invite:=(p->>'id')::uuid;
  if invite is null then raise exception 'Invitation request failed'; end if;
  perform public.palm_phone(repeat('1',64),'claim',s,invite);
  perform public.palm_phone(repeat('1',64),'result',s,invite,'launched');
  if public.palm_plugin(repeat('3',64),'finish',null,null,invite)->>'error' is distinct from 'not_found' then
    raise exception 'Cross-plugin finish accepted';
  end if;
  shot:=(palm_private.request('screen','{"package":"com.example.app"}')->>'id')::uuid;
  if public.palm_plugin(repeat('2',64),'finish',null,null,invite)->>'error' is distinct from 'phone_busy' then
    raise exception 'Finished with pending step';
  end if;
  perform public.palm_phone(repeat('1',64),'claim',s,shot);
  perform public.palm_screen_result_v2(repeat('1',64),s,shot,'/9j/2Q==','com.example.app');
  p:=public.palm_plugin(repeat('2',64),'finish',null,null,invite);
  if p->>'finished' is distinct from 'true' or p->>'reconnecting' is distinct from 'true' then
    raise exception 'Finish failed';
  end if;
  if exists(select 1 from palm_private.device where session is not null)
    or exists(select 1 from palm_private.screens)
    or not exists(select 1 from palm_private.tasks where id=invite and finished_at is not null) then
    raise exception 'Cleanup/revocation incomplete';
  end if;
  if public.palm_plugin(repeat('2',64),'finish',null,null,invite)->>'already_finished' is distinct from 'true' then
    raise exception 'Finish not idempotent';
  end if;
end$$;
reset role;
select 'PASS: finish ownership, busy guard, cleanup, revocation and idempotency' as result;
rollback;
