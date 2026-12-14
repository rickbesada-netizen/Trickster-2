"""
Trickster devices: every Trickster signed in to the same account shows up in a
list, and any one of them can act as the controller for the rest.

Each signed-in app does two things in the background:
  * reports in every few seconds ("I'm online, these profiles are open")
  * picks up commands and jobs addressed to it (open / close a profile, visit
    these pages) and runs them

The controller is simply whichever app you click Send in. It writes the
commands into the cloud; the other apps collect them within a few seconds.
No network setup, no ports, no VPN - it all goes through the same cloud
account the profiles already sync with.

Cloud tables: see SETUP_SQL below (also supabase/devices.sql).
"""
import platform
import re
import threading
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path

ONLINE_SECONDS = 45          # a device that hasn't reported for this long shows as offline
HEARTBEAT_SECONDS = 15
POLL_SECONDS = 3
COMMANDS = ("open", "close", "close_all", "manage")

SETUP_SQL = """-- Trickster devices: lets one signed-in Trickster control the others.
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
"""


def _now():
    return datetime.now(timezone.utc).isoformat()


def _age_seconds(stamp):
    """Seconds since an ISO timestamp from the cloud (large number if unreadable)."""
    try:
        t = datetime.fromisoformat(str(stamp).replace("Z", "+00:00"))
        if t.tzinfo is None:
            t = t.replace(tzinfo=timezone.utc)
        return (datetime.now(timezone.utc) - t).total_seconds()
    except (TypeError, ValueError):
        return 10 ** 9


def make_device_id():
    """Same value every time on the same computer + Windows user, so reinstalling Trickster
    doesn't make this computer look like a new one."""
    import hashlib
    try:
        user = Path.home().name
    except Exception:  # noqa: BLE001
        user = ""
    raw = f"{platform.system()}|{platform.node()}|{uuid.getnode()}|{user}"
    return hashlib.sha1(raw.encode()).hexdigest()[:12]


def load_identity(path: Path):
    """This computer's cloud identity: a stable id and a friendly name (kept in a small file
    so it survives restarts and can be renamed)."""
    import json
    data = {}
    try:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        pass
    changed = False
    if not data.get("device_id"):
        data["device_id"] = make_device_id()
        changed = True
    if not data.get("name"):
        data["name"] = platform.node() or "This computer"
        changed = True
    if changed:
        try:
            Path(path).write_text(json.dumps(data), encoding="utf-8")
        except OSError:
            pass
    return data


def save_name(path: Path, name: str):
    import json
    data = load_identity(path)
    data["name"] = name
    Path(path).write_text(json.dumps(data), encoding="utf-8")
    return data


class CloudDeviceStore:
    """The devices / commands / jobs tables in Supabase."""

    def __init__(self, cloud, device_id):
        self.cloud = cloud
        self.device_id = device_id

    @property
    def _c(self):
        return self.cloud._get_client()

    @property
    def org_id(self):
        return self.cloud.org_id

    # -- setup check --
    def tables_ready(self):
        try:
            self._c.table("devices").select("id").limit(1).execute()
            self._c.table("device_commands").select("id,args").limit(1).execute()  # args: phone-app commands
            self._c.table("jobs").select("device_id").limit(1).execute()
            return True
        except Exception as e:  # noqa: BLE001
            text = str(e).lower()
            if any(w in text for w in ("does not exist", "pgrst205", "pgrst204", "could not find", "42p01", "42703")):
                return False
            raise

    # -- this device --
    def report(self, name, open_profiles, jobs_running, version):
        self._c.table("devices").upsert({
            "org_id": self.org_id, "device_id": self.device_id, "name": name,
            "last_seen": _now(), "open_profiles": open_profiles,
            "jobs_running": jobs_running, "app_version": version,
        }, on_conflict="org_id,device_id").execute()

    def claim_commands(self):
        return self._c.rpc("claim_commands", {"p_device": self.device_id}).execute().data or []

    def finish_command(self, cid, ok, result):
        self._c.table("device_commands").update({
            "status": "done" if ok else "failed", "result": result, "finished_at": _now(),
        }).eq("id", cid).execute()

    # -- jobs (same table the server worker uses) --
    def claim(self, worker, limit):
        return self._c.rpc("claim_jobs", {"p_worker": worker, "p_limit": limit,
                                           "p_device": self.device_id}).execute().data or []

    def heartbeat(self, job_id):
        self._c.table("jobs").update({"heartbeat": _now()}).eq("id", job_id).execute()

    def finish(self, job_id, ok, result):
        self._c.table("jobs").update({
            "status": "done" if ok else "failed", "finished_at": _now(), "result": result,
        }).eq("id", job_id).execute()

    def remove_device(self, device_id):
        self._c.table("devices").delete().eq("org_id", self.org_id).eq("device_id", device_id).execute()

    # -- controller side --
    def list_devices(self):
        try:
            return self._c.rpc("list_devices_status").execute().data or []
        except Exception:  # noqa: BLE001 - older setup without the function: fall back to the plain table
            return self._c.table("devices").select("*").order("name").execute().data or []

    def add_command(self, device_id, command, profile_id, args=None):
        row = {"org_id": self.org_id, "device_id": device_id, "command": command}
        if profile_id:
            row["profile_id"] = profile_id
        if args:
            row["args"] = args
        return self._c.table("device_commands").insert(row).execute().data

    def add_job(self, device_id, profile_id, pages):
        row = {"org_id": self.org_id, "device_id": device_id, "profile_id": profile_id, "pages": pages}
        return self._c.table("jobs").insert(row).execute().data

    def recent_commands(self, limit=12):
        return (self._c.table("device_commands").select("*").order("created_at", desc=True)
                .limit(limit).execute().data or [])

    def recent_jobs(self, limit=12):
        return (self._c.table("jobs").select("id,profile_id,device_id,status,result,created_at,pages")
                .not_.is_("device_id", "null").order("created_at", desc=True).limit(limit).execute().data or [])


class DeviceAgent:
    def __init__(self, store, runner, files_fn, plan_factory, identity_path, version="",
                 beat=HEARTBEAT_SECONDS, poll=POLL_SECONDS, sleep=time.sleep, log=print,
                 manage_fn=None):
        # manage_fn(args) -> (ok, message): does a "manage" command (rename,
        # group, proxy, make profiles...) with the app's own code.
        self.manage_fn = manage_fn
        self.store = store
        self.runner = runner
        self.files_fn = files_fn
        self.plan_factory = plan_factory
        self.identity_path = Path(identity_path)
        self.version = version
        self.beat = beat
        self.poll = poll
        self._sleep = sleep
        self._log = log
        self._stop = threading.Event()
        self._thread = None
        self._last_beat = 0.0
        self.last_error = None
        self.ident = load_identity(self.identity_path)
        self.store.device_id = self.ident["device_id"]
        self._worker = None

    # ---------- identity ----------
    @property
    def device_id(self):
        return self.ident["device_id"]

    @property
    def name(self):
        return self.ident["name"]

    def rename(self, name):
        name = (name or "").strip()[:60]
        if not name:
            raise ValueError("Give this computer a name.")
        self.ident = save_name(self.identity_path, name)
        self.report()
        return name

    def remove_device(self, device_id):
        """Takes an offline computer off the list (it comes back by itself if it signs in again)."""
        if device_id == self.device_id:
            raise ValueError("That's this computer.")
        self.store.remove_device(device_id)

    def _drop_old_copies(self):
        """A reinstall can leave an older offline entry with this computer's name: remove it."""
        for d in self.devices():
            if d["name"] == self.name and d["device_id"] != self.device_id and not d["online"]:
                try:
                    self.store.remove_device(d["device_id"])
                except Exception:  # noqa: BLE001
                    pass

    # ---------- background loop ----------
    def start(self):
        if self._thread and self._thread.is_alive():
            return
        import worker as worker_mod
        self._worker = worker_mod.Worker(self.store, self.plan_factory, self.files_fn,
                                         name=f"{self.name}-{self.device_id}", max_parallel=4,
                                         poll=self.poll, sleep=self._sleep)
        self._stop.clear()
        self._thread = threading.Thread(target=self._loop, daemon=True, name="device-agent")
        self._thread.start()

    def stop(self):
        self._stop.set()
        if self._worker:
            self._worker.stop()

    def _loop(self):
        while not self._stop.is_set():
            self.tick()
            self._stop.wait(self.poll)

    def tick(self):
        """One round: report in if due, run any commands, start any jobs."""
        if time.monotonic() - self._last_beat >= self.beat:
            self.report()
        try:
            for cmd in self.store.claim_commands():
                self.run_command(cmd)
        except Exception as e:  # noqa: BLE001
            self._note_error(f"couldn't check commands: {e}")
        if self._worker:
            try:
                self._worker.tick()
            except Exception as e:  # noqa: BLE001
                self._note_error(f"couldn't check jobs: {e}")

    def report(self):
        try:
            opened = [e["profile_id"] for e in self.runner.opened()]
            running = self._worker.running() if self._worker else 0
            self.store.report(self.name, opened, running, self.version)
            first = self._last_beat == 0.0
            self._last_beat = time.monotonic()
            self.last_error = None
            if first:
                self._drop_old_copies()
        except Exception as e:  # noqa: BLE001
            self._note_error(f"couldn't report in: {e}")

    def _note_error(self, msg):
        self.last_error = msg
        self._log(f"[devices] {msg}")

    # ---------- commands this device receives ----------
    def _find_profile(self, ref):
        ref = str(ref or "").strip()
        if not ref:
            return None
        files = self.files_fn()
        for p in files:
            if p.stem == ref:
                return p
        if ref.isdigit():
            for p in files:
                m = re.match(r"profile_0*(\d+)_", p.stem)
                if m and m.group(1) == ref.lstrip("0"):
                    return p
        hits = [p for p in files if ref.lower() in p.stem.lower()]
        return hits[0] if len(hits) == 1 else None

    def run_command(self, cmd):
        """Does one command and reports the outcome. Never raises."""
        ok, result = False, {}
        try:
            kind, ref = cmd.get("command"), cmd.get("profile_id")
            if kind == "close_all":
                closed = self.runner.close_all(wait=15.0)
                ok, result = True, {"message": f"closed {len(closed)} profile(s)"}
            elif kind in ("open", "close"):
                path = self._find_profile(ref)
                if path is None:
                    result = {"message": f"profile '{ref}' isn't on this computer (sync from the cloud first)"}
                elif kind == "open":
                    self.runner.start(path, source="remote", with_cdp=True)
                    ok, result = True, {"message": f"opened {path.stem}"}
                else:
                    if self.runner.close(path.stem):
                        ok, result = True, {"message": f"closed {path.stem}"}
                    else:
                        result = {"message": f"{path.stem} wasn't open"}
            elif kind == "manage":
                if self.manage_fn is None:
                    result = {"message": "this computer can't do that yet - update Trickster"}
                else:
                    ok, msg = self.manage_fn(cmd.get("args") or {})
                    result = {"message": msg}
            else:
                result = {"message": f"unknown command '{kind}' - update Trickster on this computer"}
        except Exception as e:  # noqa: BLE001
            result = {"message": f"{type(e).__name__}: {e}"}
        try:
            self.store.finish_command(cmd["id"], ok, result)
        except Exception as e:  # noqa: BLE001
            self._note_error(f"couldn't report command: {e}")
        self.report()
        return ok, result

    # ---------- controller side ----------
    def devices(self):
        """Every device on the account, with online/offline."""
        out = []
        for d in self.store.list_devices():
            ago = d.get("seconds_ago")           # measured by the cloud's clock when available
            if ago is None:
                ago = _age_seconds(d.get("last_seen"))
            out.append({
                "device_id": d["device_id"], "name": d.get("name") or d["device_id"],
                "online": ago <= ONLINE_SECONDS, "seconds_ago": int(ago),
                "open_profiles": d.get("open_profiles") or [],
                "jobs_running": d.get("jobs_running") or 0,
                "app_version": d.get("app_version") or "",
                "this": d["device_id"] == self.device_id,
            })
        return out

    def resolve_targets(self, spec):
        """spec: 'all' / None, or a device name / id, or a list of them.
        Returns (online_devices, skipped) - skipped are offline or unknown."""
        devs = self.devices()
        if spec in (None, "", "all", ["all"]):
            return [d for d in devs if d["online"]], []
        wanted = spec if isinstance(spec, list) else [spec]
        chosen, skipped = [], []
        for w in wanted:
            key = str(w).strip().lower()
            match = [d for d in devs if d["device_id"].lower() == key or d["name"].lower() == key]
            if not match:
                skipped.append({"device": str(w), "reason": "no device with that name"})
            elif not match[0]["online"]:
                skipped.append({"device": match[0]["name"], "reason": "offline"})
            elif match[0] not in chosen:
                chosen.append(match[0])
        return chosen, skipped

    def send_command(self, spec, command, profile_id=None):
        if command not in COMMANDS:
            raise ValueError(f"command must be one of {', '.join(COMMANDS)}")
        if command in ("open", "close") and not str(profile_id or "").strip():
            raise ValueError("Pick a profile first.")
        targets, skipped = self.resolve_targets(spec)
        for d in targets:
            self.store.add_command(d["device_id"], command, profile_id)
        return {"sent_to": [d["name"] for d in targets], "skipped": skipped}

    def send_job(self, spec, profile_id, pages):
        if not str(profile_id or "").strip():
            raise ValueError("Pick a profile first.")
        if not pages:
            raise ValueError("Add at least one page.")
        targets, skipped = self.resolve_targets(spec)
        for d in targets:
            self.store.add_job(d["device_id"], profile_id, pages)
        return {"sent_to": [d["name"] for d in targets], "skipped": skipped}

    def activity(self):
        """Recent things sent to devices, newest first, for the panel."""
        names = {d["device_id"]: d["name"] for d in self.store.list_devices()}
        rows = []
        for c in self.store.recent_commands():
            label = {"open": "Open", "close": "Close", "close_all": "Close all"}.get(c["command"], c["command"])
            if c.get("profile_id"):
                label += f" {c['profile_id']}"
            rows.append({"when": c.get("created_at"), "device": names.get(c["device_id"], c["device_id"]),
                         "what": label, "status": c["status"],
                         "note": (c.get("result") or {}).get("message", "")})
        for j in self.store.recent_jobs():
            pages = j.get("pages") or []
            what = f"Visit {pages[0].get('url', '')}" if pages else "Job"
            if len(pages) > 1:
                what += f" (+{len(pages) - 1} more)"
            rows.append({"when": j.get("created_at"), "device": names.get(j.get("device_id"), j.get("device_id")),
                         "what": f"{what} on {j['profile_id']}", "status": j["status"],
                         "note": (j.get("result") or {}).get("error", "")})
        rows.sort(key=lambda r: str(r["when"]), reverse=True)
        return rows[:15]
