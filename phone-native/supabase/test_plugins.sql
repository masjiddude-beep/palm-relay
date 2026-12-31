-- Owner-run rollback test. Requires an unpaired development project.
begin;
select pg_advisory_xact_lock(82491831);
do $$begin
 if exists(select 1 from palm_private.device) then raise exception 'Unpaired dev project required'; end if;
 if has_function_privilege('anon','public.palm_plugin(text,text,text,text,uuid)','EXECUTE')
 or has_function_privilege('authenticated','public.palm_plugin(text,text,text,text,uuid)','EXECUTE')
 or has_function_privilege('service_role','palm_private.plugin_register(text,text,text,integer)','EXECUTE')
 or has_table_privilege('anon','palm_private.plugins','SELECT') then raise exception 'Unexpected permission';end if;
end$$;
select palm_private.pair(repeat('a',64));
select public.palm_phone(repeat('a',64),'begin');
select palm_private.plugin_register('Synthetic Basic',repeat('b',64),'basic',1);
select palm_private.plugin_register('Synthetic Control',repeat('c',64),'control',1);
select palm_private.plugin_register('Synthetic Updates',repeat('d',64),'updates',1);
set local role service_role;
do $$
declare t uuid;s uuid;c uuid;p jsonb;
begin
 if public.palm_plugin(repeat('e',64),'auth')->>'error' is distinct from 'unauthorized' then raise exception 'Invalid key accepted';end if;
 if public.palm_plugin(repeat('b',64),'auth')->>'scope' is distinct from 'basic' then raise exception 'Auth failed';end if;
 if public.palm_plugin(repeat('b',64),'request','screen','{"package":"com.example.app"}')->>'error' is distinct from 'scope_denied' then raise exception 'Scope escaped';end if;
 if public.palm_plugin(repeat('c',64),'request','update_app','{}')->>'error' is distinct from 'scope_denied' then raise exception 'Update scope escaped';end if;
 p:=public.palm_plugin(repeat('b',64),'request','open_url','https://example.org');
 t:=(p->>'id')::uuid;if t is null or p->>'state' is distinct from 'pending' then raise exception 'Request failed';end if;
 if public.palm_plugin(repeat('c',64),'status',null,null,t)->>'error' is distinct from 'not_found' or public.palm_plugin(repeat('c',64),'cancel',null,null,t)->>'error' is distinct from 'not_found' then raise exception 'Cross-client access';end if;
 select session into s from palm_private.device where singleton;
 if public.palm_phone(repeat('a',64),'poll',s)->'task'->>'id' is distinct from t::text then raise exception 'Phone did not receive task';end if;
 if public.palm_phone(repeat('a',64),'claim',s,t)->>'state' is distinct from 'claimed' then raise exception 'Phone approval failed';end if;
 if public.palm_phone(repeat('a',64),'result',s,t,'launched')->>'state' is distinct from 'launched' then raise exception 'Phone result failed';end if;
 p:=public.palm_plugin(repeat('c',64),'request','screen','{"package":"com.example.app"}');c:=(p->>'id')::uuid;if c is null then raise exception 'Control request failed';end if;
 if public.palm_plugin(repeat('c',64),'screen',null,null,c)->>'error' is distinct from 'screen_unavailable' then raise exception 'Unapproved screen available';end if;
 perform public.palm_phone(repeat('a',64),'claim',s,c);
 perform public.palm_screen_result(repeat('a',64),s,c,'/9j/2Q==');
 if public.palm_plugin(repeat('b',64),'screen',null,null,c)->>'error' is distinct from 'not_found' then raise exception 'Cross-client screenshot access';end if;
 if public.palm_plugin(repeat('c',64),'screen',null,null,c)->>'image' is distinct from '/9j/2Q==' then raise exception 'Owner screen missing';end if;
 p:=public.palm_plugin(repeat('d',64),'request','update_app',jsonb_build_object('url','https://example.org/a.apk','sha256',repeat('1',64),'package','com.example.app')::text);
 if p->>'state' is distinct from 'pending' then raise exception 'Update request failed';end if;
end$$;
reset role;
select palm_private.plugin_revoke(id) from palm_private.plugins where label in ('Synthetic Control','Synthetic Updates');
set local role service_role;
do $$begin
 if public.palm_plugin(repeat('c',64),'auth')->>'error' is distinct from 'unauthorized' then raise exception 'Revoked key accepted';end if;
 if exists(select 1 from palm_private.screens) or exists(select 1 from palm_private.tasks where state='pending') then raise exception 'Revoked results persisted';end if;
end$$;
reset role;
select palm_private.pair(repeat('f',64));
set local role service_role;
do $$begin
 if public.palm_plugin(repeat('b',64),'auth')->>'error' is distinct from 'unauthorized' then raise exception 'Old device key accepted';end if;
end$$;
reset role;
select 'PASS: privileges, scope, device binding, phone approval, ownership, screenshot, revocation' as result;
rollback;
