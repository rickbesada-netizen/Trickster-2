-- Trickster clients: consent, phone numbers and verification codes for accounts you manage.
-- Run once in Supabase -> SQL Editor -> New query -> paste -> Run.

create table if not exists managed_clients (
  id uuid primary key default gen_random_uuid(),
  org_id uuid not null references organizations(id) on delete cascade,
  name text not null,
  email text,
  phone text,
  phone_os text check (phone_os in ('android', 'iphone', 'other')),
  token text not null unique
    default replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', ''),
  status text not null default 'invited' check (status in ('invited', 'active', 'revoked')),
  consent_name text,
  consent_at timestamptz,
  consent_version text,
  revoked_at timestamptz,
  created_at timestamptz not null default now()
);

-- Who added the client, and when their access ends (empty = until switched off).
alter table managed_clients add column if not exists created_by uuid default auth.uid();
alter table managed_clients add column if not exists access_until timestamptz;

alter table managed_clients enable row level security;
drop policy if exists "members manage their org's clients" on managed_clients;
create policy "members manage their org's clients"
  on managed_clients for all
  using (org_id in (select org_id from memberships where user_id = auth.uid()))
  with check (org_id in (select org_id from memberships where user_id = auth.uid()));

create table if not exists code_requests (
  id uuid primary key default gen_random_uuid(),
  org_id uuid not null references organizations(id) on delete cascade,
  client_id uuid not null references managed_clients(id) on delete cascade,
  platform text not null check (platform in ('tiktok', 'instagram', 'facebook', 'youtube')),
  requested_by uuid default auth.uid(),
  status text not null default 'waiting'
    check (status in ('waiting', 'received', 'used', 'expired', 'cancelled')),
  code text,
  created_at timestamptz not null default now(),
  expires_at timestamptz not null default now() + interval '15 minutes',
  received_at timestamptz,
  used_at timestamptz
);

create index if not exists code_requests_idx on code_requests (client_id, status);

alter table code_requests enable row level security;
drop policy if exists "members manage their org's code requests" on code_requests;
create policy "members manage their org's code requests"
  on code_requests for all
  using (org_id in (select org_id from memberships where user_id = auth.uid()))
  with check (org_id in (select org_id from memberships where user_id = auth.uid()));

-- A log of who asked for what, and when. Never contains a code.
create table if not exists code_audit (
  id bigint generated always as identity primary key,
  org_id uuid not null,
  client_id uuid,
  platform text,
  action text not null,
  actor uuid,
  at timestamptz not null default now()
);

alter table code_audit enable row level security;
drop policy if exists "members read their org's audit log" on code_audit;
create policy "members read their org's audit log"
  on code_audit for select
  using (org_id in (select org_id from memberships where user_id = auth.uid()));

create or replace function audit_code_request() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  if tg_op = 'INSERT' then
    insert into code_audit (org_id, client_id, platform, action, actor)
    values (new.org_id, new.client_id, new.platform, 'requested', auth.uid());
  elsif new.status is distinct from old.status then
    insert into code_audit (org_id, client_id, platform, action, actor)
    values (new.org_id, new.client_id, new.platform, new.status, auth.uid());
  end if;
  return null;
end;
$$;
drop trigger if exists code_requests_audit on code_requests;
create trigger code_requests_audit after insert or update on code_requests
  for each row execute function audit_code_request();

-- Codes that nobody picked up are erased after 15 minutes. A client whose access period
-- has ended is switched off and their number erased.
create or replace function tidy_code_requests() returns void
language plpgsql security definer set search_path = public as $$
declare r record;
begin
  update code_requests set status = 'expired', code = null
   where status in ('waiting', 'received') and expires_at < now();
  for r in
    with ended as (
      update managed_clients set status = 'revoked', revoked_at = now(), phone = null
       where status in ('invited', 'active') and access_until is not null and access_until < now()
      returning id, org_id)
    select id, org_id from ended
  loop
    update code_requests set status = 'cancelled', code = null
     where client_id = r.id and status in ('waiting', 'received');
    insert into code_audit (org_id, client_id, action) values (r.org_id, r.id, 'access_ended');
  end loop;
end;
$$;

-- Shows a code to staff exactly once, then erases it.
create or replace function take_code(p_request uuid) returns text
language plpgsql as $$
declare v text;
begin
  select code into v from code_requests where id = p_request and status = 'received' for update;
  if v is null then
    return null;
  end if;
  update code_requests set status = 'used', used_at = now(), code = null where id = p_request;
  return v;
end;
$$;

-- Which apps a client has allowed. Only these can ever send you a code. Banks and money apps are never on the list.
alter table managed_clients add column if not exists allowed_apps text[] not null default array['tiktok', 'instagram'];

alter table code_requests drop constraint if exists code_requests_platform_check;
alter table code_requests add constraint code_requests_platform_check
  check (platform in ('tiktok', 'instagram', 'facebook', 'youtube'));

create or replace function known_apps() returns text[]
language sql immutable as $$ select array['tiktok', 'instagram', 'facebook', 'youtube'] $$;

-- A code can only be requested for an app the client has allowed.
create or replace function check_app_allowed() returns trigger
language plpgsql security definer set search_path = public as $$
declare ok boolean;
begin
  select new.platform = any(allowed_apps) and status = 'active' into ok
    from managed_clients where id = new.client_id;
  if not coalesce(ok, false) then
    raise exception 'This client has not allowed that app (or is not active).';
  end if;
  return new;
end;
$$;
drop trigger if exists code_requests_allowed on code_requests;
create trigger code_requests_allowed before insert on code_requests
  for each row execute function check_app_allowed();

-- What the client's own page can do. They only ever hold their private link (the token).
create or replace function client_info(p_token text) returns jsonb
language plpgsql security definer set search_path = public as $$
declare c managed_clients;
begin
  perform tidy_code_requests();
  select * into c from managed_clients where token = p_token;
  if not found then
    return jsonb_build_object('found', false);
  end if;
  return jsonb_build_object(
    'found', true, 'name', c.name, 'status', c.status, 'consent_version', c.consent_version,
    'allowed_apps', to_jsonb(c.allowed_apps), 'known_apps', to_jsonb(known_apps()),
    'access_until', c.access_until,
    'requests', coalesce((
      select jsonb_agg(jsonb_build_object('id', r.id, 'platform', r.platform, 'expires_at', r.expires_at)
                       order by r.created_at)
        from code_requests r where r.client_id = c.id and r.status = 'waiting'), '[]'::jsonb),
    'activity', coalesce((
      select jsonb_agg(jsonb_build_object('action', a.action, 'platform', a.platform, 'at', a.at)
                       order by a.at desc)
        from (select action, platform, at from code_audit
               where client_id = c.id order by at desc limit 40) a), '[]'::jsonb));
end;
$$;

-- The client picks which apps may send you a code.
create or replace function client_set_apps(p_token text, p_apps text[]) returns jsonb
language plpgsql security definer set search_path = public as $$
declare c managed_clients; v_new text[];
begin
  select * into c from managed_clients where token = p_token and status in ('invited', 'active') for update;
  if not found then
    return jsonb_build_object('ok', false, 'message', 'This link is not active.');
  end if;
  select coalesce(array_agg(distinct a), '{}') into v_new
    from unnest(coalesce(p_apps, '{}')) a where a = any(known_apps());
  update managed_clients set allowed_apps = v_new where id = c.id;
  update code_requests set status = 'cancelled', code = null
   where client_id = c.id and status in ('waiting', 'received') and not (platform = any(v_new));
  insert into code_audit (org_id, client_id, action) values (c.org_id, c.id, 'apps_changed');
  return jsonb_build_object('ok', true, 'allowed_apps', to_jsonb(v_new));
end;
$$;

create or replace function client_consent(p_token text, p_name text, p_phone text, p_os text, p_version text)
returns jsonb
language plpgsql security definer set search_path = public as $$
declare c managed_clients; v_phone text;
begin
  select * into c from managed_clients where token = p_token for update;
  if not found then
    return jsonb_build_object('ok', false, 'message', 'This link is not valid.');
  end if;
  if c.status <> 'invited' then
    return jsonb_build_object('ok', false, 'message', 'This link has already been used.');
  end if;
  if length(trim(coalesce(p_name, ''))) < 2 then
    return jsonb_build_object('ok', false, 'message', 'Please type your full name.');
  end if;
  v_phone := regexp_replace(coalesce(p_phone, ''), '[^0-9+]', '', 'g');
  if length(v_phone) < 8 then
    return jsonb_build_object('ok', false, 'message', 'Please enter a valid mobile number.');
  end if;
  update managed_clients
     set status = 'active', phone = v_phone,
         phone_os = case when p_os in ('android', 'iphone') then p_os else 'other' end,
         consent_name = trim(p_name), consent_at = now(), consent_version = p_version
   where id = c.id;
  insert into code_audit (org_id, client_id, action) values (c.org_id, c.id, 'consented');
  return jsonb_build_object('ok', true);
end;
$$;

create or replace function client_submit_code(p_token text, p_request uuid, p_code text) returns jsonb
language plpgsql security definer set search_path = public as $$
declare c managed_clients; v_code text;
begin
  select * into c from managed_clients where token = p_token;
  if not found or c.status <> 'active' then
    return jsonb_build_object('ok', false, 'message', 'This link is not active.');
  end if;
  v_code := regexp_replace(coalesce(p_code, ''), '\s', '', 'g');
  if v_code !~ '^[0-9A-Za-z-]{3,12}$' then
    return jsonb_build_object('ok', false, 'message', 'That does not look like a code.');
  end if;
  update code_requests set code = v_code, status = 'received', received_at = now()
   where id = p_request and client_id = c.id and status = 'waiting' and expires_at > now();
  if not found then
    return jsonb_build_object('ok', false, 'message', 'That request has expired. Ask for a new one.');
  end if;
  return jsonb_build_object('ok', true);
end;
$$;

-- Switching everything off: the number and any waiting codes are erased straight away.
create or replace function client_revoke(p_token text) returns jsonb
language plpgsql security definer set search_path = public as $$
declare c managed_clients;
begin
  update managed_clients set status = 'revoked', revoked_at = now(), phone = null
   where token = p_token and status in ('invited', 'active')
  returning * into c;
  if not found then
    return jsonb_build_object('ok', false, 'message', 'This link is not active.');
  end if;
  update code_requests set status = 'cancelled', code = null
   where client_id = c.id and status in ('waiting', 'received');
  insert into code_audit (org_id, client_id, action) values (c.org_id, c.id, 'revoked');
  return jsonb_build_object('ok', true);
end;
$$;

-- iPhone Shortcut: the client's phone sends a text message here. Anything that is not from TikTok or
-- Instagram (or another app the client allowed) is thrown away unread. Otherwise the code is pulled out and given to the request that is
-- waiting right now. The message itself is never stored.
create or replace function client_forward_text(p_token text, p_text text) returns jsonb
language plpgsql security definer set search_path = public as $$
declare c managed_clients; v_low text; v_platform text; v_code text; v_id uuid; v_app text;
begin
  select * into c from managed_clients where token = p_token;
  if not found or c.status <> 'active' then
    return jsonb_build_object('ok', false, 'message', 'This link is not active.');
  end if;
  v_low := lower(left(coalesce(p_text, ''), 1000));
  -- Only apps the client has allowed are ever looked for. Anything else is thrown away unread.
  foreach v_app in array c.allowed_apps loop
    if v_low like '%' || v_app || '%' then
      v_platform := v_app;
      exit;
    end if;
  end loop;
  if v_platform is null then
    return jsonb_build_object('ok', true, 'sent', false);
  end if;
  perform tidy_code_requests();
  select id into v_id from code_requests
   where client_id = c.id and platform = v_platform and status = 'waiting' and expires_at > now()
   order by created_at desc limit 1 for update;
  if v_id is null then
    return jsonb_build_object('ok', true, 'sent', false);
  end if;
  v_code := coalesce(
    substring(v_low from '(?:^|\D)(\d{3}[ -]?\d{3})\s+is your'),
    substring(v_low from 'code[^0-9]{0,25}(\d{3}[ -]?\d{3}|\d{4,8})(?:\D|$)'),
    substring(v_low from '(?:use|enter)\s+(\d{4,8})(?:\D|$)'),
    substring(v_low from '(?:^|[^0-9.])(\d{4,8})(?:[^0-9.]|$)'));
  if v_code is null then
    return jsonb_build_object('ok', true, 'sent', false);
  end if;
  v_code := regexp_replace(v_code, '[ -]', '', 'g');
  update code_requests set code = v_code, status = 'received', received_at = now() where id = v_id;
  return jsonb_build_object('ok', true, 'sent', true);
end;
$$;

-- ---------------------------------------------------------------------------
-- Employee access. Owners and admins see every client. Staff see only the clients they added
-- or were given. Codes, requests and the activity log follow the same rule.
-- ---------------------------------------------------------------------------
create table if not exists client_assignments (
  client_id uuid not null references managed_clients(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  org_id uuid not null references organizations(id) on delete cascade,
  primary key (client_id, user_id)
);

-- Which browser profiles belong to which client.
create table if not exists client_profiles (
  client_id uuid not null references managed_clients(id) on delete cascade,
  org_id uuid not null references organizations(id) on delete cascade,
  profile_id text not null,
  primary key (client_id, profile_id)
);

create or replace function is_org_admin(p_org uuid) returns boolean
language sql security definer stable set search_path = public as $$
  select exists (select 1 from memberships
                  where org_id = p_org and user_id = auth.uid() and role in ('owner', 'admin'));
$$;

create or replace function can_see_client(p_client uuid) returns boolean
language sql security definer stable set search_path = public as $$
  select exists (
    select 1 from managed_clients c
      join memberships m on m.org_id = c.org_id and m.user_id = auth.uid()
     where c.id = p_client
       and (m.role in ('owner', 'admin')
            or c.created_by = auth.uid()
            or exists (select 1 from client_assignments a
                        where a.client_id = c.id and a.user_id = auth.uid())));
$$;

alter table client_assignments enable row level security;
drop policy if exists "admins manage assignments" on client_assignments;
create policy "admins manage assignments" on client_assignments for all
  using (is_org_admin(org_id)) with check (is_org_admin(org_id));
drop policy if exists "people see their own assignments" on client_assignments;
create policy "people see their own assignments" on client_assignments for select
  using (user_id = auth.uid());

alter table client_profiles enable row level security;
drop policy if exists "people manage links for clients they can see" on client_profiles;
create policy "people manage links for clients they can see" on client_profiles for all
  using (can_see_client(client_id))
  with check (can_see_client(client_id) and org_id in (select org_id from memberships where user_id = auth.uid()));

drop policy if exists "members manage their org's clients" on managed_clients;
drop policy if exists "see clients you may see" on managed_clients;
-- created_by is checked on the row itself so a brand-new client is visible straight away.
create policy "see clients you may see" on managed_clients for select
  using (created_by = auth.uid() or can_see_client(id));
drop policy if exists "add clients to your org" on managed_clients;
create policy "add clients to your org" on managed_clients for insert
  with check (org_id in (select org_id from memberships where user_id = auth.uid()));
drop policy if exists "change clients you may see" on managed_clients;
create policy "change clients you may see" on managed_clients for update
  using (can_see_client(id))
  with check (org_id in (select org_id from memberships where user_id = auth.uid()));
drop policy if exists "admins delete clients" on managed_clients;
create policy "admins delete clients" on managed_clients for delete using (is_org_admin(org_id));

drop policy if exists "members manage their org's code requests" on code_requests;
drop policy if exists "manage requests for clients you may see" on code_requests;
create policy "manage requests for clients you may see" on code_requests for all
  using (can_see_client(client_id))
  with check (can_see_client(client_id));

drop policy if exists "members read their org's audit log" on code_audit;
drop policy if exists "read the log for clients you may see" on code_audit;
create policy "read the log for clients you may see" on code_audit for select
  using (can_see_client(client_id) or (client_id is null and is_org_admin(org_id)));

grant execute on function client_info(text) to anon, authenticated;
grant execute on function client_consent(text, text, text, text, text) to anon, authenticated;
grant execute on function client_submit_code(text, uuid, text) to anon, authenticated;
grant execute on function client_revoke(text) to anon, authenticated;
grant execute on function client_forward_text(text, text) to anon, authenticated;
grant execute on function client_set_apps(text, text[]) to anon, authenticated;
grant execute on function tidy_code_requests() to authenticated;
grant execute on function take_code(uuid) to authenticated;
grant execute on function can_see_client(uuid) to authenticated;
grant execute on function is_org_admin(uuid) to authenticated;
