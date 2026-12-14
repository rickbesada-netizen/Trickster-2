-- Trickster devices: lets one signed-in Trickster control the others.
-- Run once in Supabase -> SQL Editor -> New query -> paste -> Run.

create table if not exists devices (
  id uuid primary key default gen_random_uuid(),
  org_id uuid not null references organizations(id) on delete cascade,
  device_id text not null,
  name text not null,
  last_seen timestamptz not null default now(),
  open_profiles jsonb not null default '[]',
  jobs_running int not null default 0,
  app_version text,
  created_at timestamptz not null default now(),
  unique (org_id, device_id)
);

alter table devices enable row level security;
drop policy if exists "members can manage their org's devices" on devices;
create policy "members can manage their org's devices"
  on devices for all
  using (org_id in (select org_id from memberships where user_id = auth.uid()))
  with check (org_id in (select org_id from memberships where user_id = auth.uid()));

create table if not exists device_commands (
  id uuid primary key default gen_random_uuid(),
  org_id uuid not null references organizations(id) on delete cascade,
  device_id text not null,
  command text not null,
  profile_id text,
  status text not null default 'queued'
    check (status in ('queued', 'running', 'done', 'failed')),
  result jsonb,
  created_at timestamptz not null default now(),
  finished_at timestamptz
);

-- "manage" commands (from the phone app) carry their details here.
alter table device_commands add column if not exists args jsonb;
-- Older setups only allowed open/close/close_all; allow "manage" too.
alter table device_commands drop constraint if exists device_commands_command_check;
alter table device_commands add constraint device_commands_command_check
  check (command in ('open', 'close', 'close_all', 'manage'));

create index if not exists device_commands_idx on device_commands (org_id, device_id, status);

alter table device_commands enable row level security;
drop policy if exists "members can manage their org's device commands" on device_commands;
create policy "members can manage their org's device commands"
  on device_commands for all
  using (org_id in (select org_id from memberships where user_id = auth.uid()))
  with check (org_id in (select org_id from memberships where user_id = auth.uid()));

-- The cloud stamps "last seen" itself, so a wrong clock on any computer can't make it look offline.
create or replace function devices_touch() returns trigger
language plpgsql as $$
begin
  new.last_seen = now();
  return new;
end;
$$;
drop trigger if exists devices_touch_trg on devices;
create trigger devices_touch_trg before insert or update on devices
  for each row execute function devices_touch();

create or replace function list_devices_status()
returns table (device_id text, name text, open_profiles jsonb, jobs_running int, app_version text,
               last_seen timestamptz, seconds_ago int)
language sql
as $$
  select d.device_id, d.name, d.open_profiles, d.jobs_running, d.app_version, d.last_seen,
         extract(epoch from (now() - d.last_seen))::int
    from devices d order by d.name;
$$;

-- The job list (pages to visit on a profile). Created here if it was never set up.
create table if not exists jobs (
  id uuid primary key default gen_random_uuid(),
  org_id uuid not null references organizations(id) on delete cascade,
  profile_id text not null,
  pages jsonb not null,
  run_at timestamptz not null default now(),
  status text not null default 'queued'
    check (status in ('queued', 'running', 'done', 'failed')),
  worker text,
  attempts int not null default 0,
  heartbeat timestamptz,
  started_at timestamptz,
  finished_at timestamptz,
  result jsonb,
  created_at timestamptz not null default now()
);

create index if not exists jobs_queue_idx on jobs (org_id, status, run_at);

alter table jobs enable row level security;
drop policy if exists "members can manage their org's jobs" on jobs;
create policy "members can manage their org's jobs"
  on jobs for all
  using (org_id in (select org_id from memberships where user_id = auth.uid()))
  with check (org_id in (select org_id from memberships where user_id = auth.uid()));

-- Jobs can now be aimed at one device. Empty = any worker (as before).
alter table jobs add column if not exists device_id text;

-- A device picks up its own commands (anything older than 10 minutes is dropped).
create or replace function claim_commands(p_device text)
returns setof device_commands
language plpgsql
as $$
begin
  update device_commands
     set status = 'failed', result = '{"message": "expired before the device picked it up"}',
         finished_at = now()
   where device_id = p_device and status = 'queued' and created_at < now() - interval '10 minutes';
  return query
    update device_commands set status = 'running'
     where id in (
       select id from device_commands
        where device_id = p_device and status = 'queued'
        order by created_at
        for update skip locked)
    returning *;
end;
$$;

-- Same job picker as before, now also handing out jobs aimed at this device.
drop function if exists claim_jobs(text, int);
create or replace function claim_jobs(p_worker text, p_limit int, p_device text default null)
returns setof jobs
language sql
as $$
  update jobs set
    status = 'running', worker = p_worker, attempts = attempts + 1,
    started_at = now(), heartbeat = now(), finished_at = null
  where id in (
    select id from jobs
    where ((status = 'queued' and run_at <= now())
        or (status = 'running' and heartbeat < now() - interval '10 minutes'))
      and attempts < 3
      and (device_id is null or device_id = p_device)
    order by run_at
    limit p_limit
    for update skip locked
  )
  returning *;
$$;
