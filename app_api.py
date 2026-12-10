"""
Built-in local API for the Profile Manager app.

Runs INSIDE the desktop app (no separate server to start, no Flask to
install) on 127.0.0.1:53200 by default - the same port and response shape as
ixBrowser's local API, so scripts written for that need little change.

Everything is addressed by the same profile NO. you see in the table's first
column, or by profile name, so you can say "open 14", "open 3-8", or
"open profile_014_windows_desktop":

    POST /api/v2/profile-list            {"name": "...", "group": "...", "page": 1, "limit": 50}
    POST /api/v2/profile-open            {"profile_id": 14}              (or "no": 14, or a name)
    POST /api/v2/profile-open-batch      {"profiles": ["1-5", 14, "profile_020_ios_phone"]}
    POST /api/v2/profile-opened-list     {}
    POST /api/v2/profile-close           {"profile_id": 14}
    POST /api/v2/profile-close-in-batches{"profile_id": [14, 15]}
    POST /api/v2/profile-close-all       {}
    POST /api/v2/profile-update-proxy    {"profile_id": 14, "proxy": "host:port:user:pass"}
    POST /api/v2/proxy-bulk-assign       {"text": "14,host:port:user:pass\\n15,..."}
    GET/POST /api/v2/ping

profile-open returns data.ws - a Chrome DevTools (CDP) websocket you drive
with Playwright / patchright / Puppeteer / Selenium 4:

    browser = playwright.chromium.connect_over_cdp(data["ws"])

Security (this API can open logged-in browsers, so it is locked down):
  * listens on 127.0.0.1 only - not reachable from other computers
  * every request needs the token shown in the app:
        Authorization: Bearer <token>        (or header  X-API-Key: <token>)
  * requests that carry a browser Origin header, or a Host other than
    localhost/127.0.0.1, are refused - so a web page you happen to visit
    can't call it.
"""

import base64
import hmac
import json
import math
import os
import re
import shutil
import sys
import secrets
import queue
import socket
import threading
import time
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Callable, Dict, List, Optional

import bulk_proxy

DEFAULT_PORT = 53200
OPEN_TIMEOUT_SECONDS = 90


# --------------------------------------------------------------------------
# config (enabled / port / token) persisted next to the app
# --------------------------------------------------------------------------

def load_config(path: Path) -> dict:
    cfg = {}
    try:
        cfg = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        pass
    changed = False
    if not isinstance(cfg.get("token"), str) or len(cfg["token"]) < 16:
        cfg["token"] = secrets.token_urlsafe(24)
        changed = True
    if not isinstance(cfg.get("port"), int) or not (1024 <= cfg["port"] <= 65535):
        cfg["port"] = DEFAULT_PORT
        changed = True
    if not isinstance(cfg.get("enabled"), bool):
        cfg["enabled"] = True
        changed = True
    if changed:
        save_config(path, cfg)
    return cfg


def save_config(path: Path, cfg: dict) -> None:
    try:
        path.write_text(json.dumps(cfg, indent=2), encoding="utf-8")
    except OSError:
        pass


# --------------------------------------------------------------------------
# tiny CDP websocket client - just enough to send Browser.close
# --------------------------------------------------------------------------

def cdp_browser_close(ws_url: str, timeout: float = 5.0) -> bool:
    """Politely asks Chromium to quit ({"method": "Browser.close"}) over its
    DevTools websocket. Needs no third-party websocket library, and works from
    any thread (Playwright's own objects can't be touched across threads)."""
    u = urllib.parse.urlparse(ws_url)
    try:
        sock = socket.create_connection((u.hostname, u.port), timeout=timeout)
    except OSError:
        return False
    try:
        key = base64.b64encode(os.urandom(16)).decode()
        req = (
            f"GET {u.path} HTTP/1.1\r\nHost: {u.hostname}:{u.port}\r\n"
            f"Upgrade: websocket\r\nConnection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n"
        )
        sock.sendall(req.encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            chunk = sock.recv(4096)
            if not chunk:
                return False
            buf += chunk
        if b" 101 " not in buf.split(b"\r\n", 1)[0] + b" ":
            return False
        payload = b'{"id":1,"method":"Browser.close"}'
        mask = os.urandom(4)
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        sock.sendall(bytes([0x81, 0x80 | len(payload)]) + mask + masked)
        try:
            sock.recv(4096)  # the reply, or the connection dropping as it quits
        except OSError:
            pass
        return True
    except OSError:
        return False
    finally:
        try:
            sock.close()
        except OSError:
            pass


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def _cdp_ws(port: int) -> Optional[str]:
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/json/version", timeout=2) as r:
            return json.loads(r.read()).get("webSocketDebuggerUrl")
    except Exception:
        return None


# --------------------------------------------------------------------------
# tracks every open browser window (opened from the GUI or from the API)
# --------------------------------------------------------------------------

class ApiError(Exception):
    def __init__(self, code: int, message: str):
        super().__init__(message)
        self.code = code
        self.message = message


class ProfileRunner:
    """Owns the running-profile registry. Each profile runs launcher.launch()
    in its own thread (exactly what the GUI's Launch button always did), so
    this adds no new browser-launching code path."""

    def __init__(self, launcher_module, files_fn: Callable[[], List[Path]], cloud_fn: Callable[[], object]):
        self._launcher = launcher_module
        self._files = files_fn
        self._cloud = cloud_fn
        self._lock = threading.Lock()
        self._running: Dict[str, dict] = {}

    # -- queries --
    def is_open(self, profile_id: str) -> bool:
        with self._lock:
            return profile_id in self._running

    def info(self, profile_id: str) -> Optional[dict]:
        with self._lock:
            e = self._running.get(profile_id)
            return dict(e) if e else None

    def opened(self) -> List[dict]:
        with self._lock:
            return [
                {"profile_id": pid, "no": e["no"], "file": e["file"], "debugging_port": e["port"], "ws": e["ws"],
                 "source": e["source"]}
                for pid, e in self._running.items()
            ]

    # -- start --
    def start(self, path: Path, *, source: str, with_cdp: bool, headless: bool = False,
              check_mode: bool = False, start_url: Optional[str] = None) -> dict:
        """Starts the profile. Returns the registry entry (already-open
        profiles return their existing entry, flagged "already": True)."""
        files = self._files()
        try:
            no = files.index(path) + 1
        except ValueError:
            no = None
        profile = self._launcher.load_profile(str(path))
        pid = profile["profile_id"]

        with self._lock:
            existing = self._running.get(pid)
            if existing:
                out = dict(existing)
                out["already"] = True
                return out
            port = _free_port() if with_cdp else None
            entry = {"profile_id": pid, "no": no, "file": path.name, "port": port, "ws": None, "source": source,
                     "error": None, "started": time.time(), "stop": threading.Event(), "ready": threading.Event(),
                     "commands": queue.Queue()}
            self._running[pid] = entry

        def run():
            try:
                self._launcher.launch(profile, headless=headless, check_mode=check_mode, debug_port=port,
                                      display_number=no, cloud=self._cloud(), stop_event=entry["stop"],
                                      start_url=start_url, ready_event=entry["ready"], commands=entry["commands"])
            except Exception as e:  # noqa: BLE001 - surfaced to the API caller below
                entry["error"] = str(e)
                print(f"Launch error for {pid}: {e}")
            finally:
                with self._lock:
                    if self._running.get(pid) is entry:
                        del self._running[pid]

        threading.Thread(target=run, daemon=True, name=f"profile-{pid}").start()

        if with_cdp:
            deadline = time.time() + OPEN_TIMEOUT_SECONDS
            while time.time() < deadline:
                ws = _cdp_ws(port)
                if ws:
                    entry["ws"] = ws
                    break
                with self._lock:
                    if self._running.get(pid) is not entry:  # launch thread ended early
                        raise ApiError(2008, f"Launch failed: {entry['error'] or 'the browser exited during startup'}")
                time.sleep(0.25)
            else:
                raise ApiError(2008, f"Timed out after {OPEN_TIMEOUT_SECONDS}s waiting for the browser to start")
        return dict(entry)

    # -- run something on an open profile's page (executed on its own thread) --
    def submit(self, profile_id: str, fn) -> Optional[dict]:
        """Queues fn(page, stop_event) to run on the profile's browser thread.
        Returns a "done" dict ({"event": Event, "error": str|None}) to wait
        on, or None if that profile isn't open."""
        with self._lock:
            entry = self._running.get(profile_id)
        if not entry:
            return None
        done = {"event": threading.Event(), "error": None}
        entry["commands"].put((fn, done))
        return done

    # -- stop --
    def close_many(self, profile_ids: List[str], wait: float = 25.0) -> List[str]:
        """Closes several open profiles at once. Returns the ids that were
        open (and so were asked to close). Each is asked to shut down
        cleanly (so its session is saved/synced as normal); any still
        running after a while that has a DevTools port is told to quit."""
        with self._lock:
            entries = {pid: self._running[pid] for pid in profile_ids if pid in self._running}
        for e in entries.values():
            e["stop"].set()

        def gone(pid, e):
            with self._lock:
                return self._running.get(pid) is not e

        started = time.time()
        deadline = started + wait
        fallback_at = started + min(wait / 2, 10.0)
        tried_cdp = set()
        while time.time() < deadline:
            pending = {pid: e for pid, e in entries.items() if not gone(pid, e)}
            if not pending:
                break
            if time.time() >= fallback_at:
                for pid, e in pending.items():
                    if pid not in tried_cdp and e["port"]:
                        tried_cdp.add(pid)
                        ws = e["ws"] or _cdp_ws(e["port"])
                        if ws:
                            cdp_browser_close(ws)
            time.sleep(0.2)
        return list(entries)

    def close(self, profile_id: str, wait: float = 25.0) -> bool:
        return bool(self.close_many([profile_id], wait=wait))

    def close_all(self, wait: float = 25.0) -> List[str]:
        return self.close_many([e["profile_id"] for e in self.opened()], wait=wait)

    def reset(self, profile_id: str) -> bool:
        """Forgets a profile that is wrongly shown as open (its window is gone). Returns True if it was listed."""
        with self._lock:
            return self._running.pop(profile_id, None) is not None


# --------------------------------------------------------------------------
# the API itself
# --------------------------------------------------------------------------

class LocalApi:
    def __init__(self, runner: ProfileRunner, files_fn: Callable[[], List[Path]],
                 describe_fn: Callable[[Path, int], dict], bulk_assign_fn: Callable[[str], dict],
                 devices_fn: Optional[Callable[[], object]] = None):
        self.runner = runner
        self._devices = devices_fn or (lambda: None)
        self._files = files_fn
        self._describe = describe_fn
        self._bulk_assign = bulk_assign_fn

    # -- resolving what the caller means --
    def resolve(self, ref) -> List[Path]:
        files = self._files()
        if isinstance(ref, bool) or ref is None or ref == "":
            raise ApiError(1000, "profile_id is required")
        if isinstance(ref, int):
            ref = str(ref)
        matches, why = bulk_proxy.resolve_target(str(ref), files)
        if matches:
            return matches
        # Fall back to a unique partial-name match ("windows_desktop" alone is too broad, "profile_014_win" fine).
        needle = str(ref).strip().lower()
        partial = [p for p in files if needle and needle in p.stem.lower()]
        if len(partial) == 1:
            return partial
        if len(partial) > 1:
            raise ApiError(2007, f"'{ref}' matches {len(partial)} profiles - be more specific or use the NO.")
        raise ApiError(2007, f"Profile does not exist: {why or ref}")

    def resolve_one(self, body: dict) -> Path:
        ref = body.get("profile_id", body.get("no", body.get("name")))
        found = self.resolve(ref)
        if len(found) != 1:
            raise ApiError(1000, f"'{ref}' matches {len(found)} profiles; this call takes exactly one "
                                 "(use the -batch version for several)")
        return found[0]

    def _refs_from(self, body: dict, *keys) -> List[Path]:
        raw = None
        for k in keys:
            if k in body and body[k] not in (None, ""):
                raw = body[k]
                break
        if raw is None:
            raise ApiError(1000, f"one of {', '.join(keys)} is required")
        items = raw if isinstance(raw, list) else [raw]
        out: List[Path] = []
        for item in items:
            for p in self.resolve(item):
                if p not in out:
                    out.append(p)
        return out

    # -- endpoints: each takes the JSON body, returns "data" --
    def ping(self, body):
        return {"app": "Trickster", "profiles": len(self._files()), "open": len(self.runner.opened())}

    def profile_list(self, body):
        name = str(body.get("name") or "").lower()
        group = body.get("group")
        page = max(1, int(body.get("page", 1)))
        limit = max(1, min(1000, int(body.get("limit", 50))))
        rows = []
        for no, path in enumerate(self._files(), 1):
            d = self._describe(path, no)
            if not d:
                continue
            if name and name not in d["profile_id"].lower():
                continue
            if group is not None and (d.get("group") or "") != group:
                continue
            e = self.runner.info(d["profile_id"])
            d["is_open"] = bool(e)
            d["debugging_port"] = e["port"] if e else None
            rows.append(d)
        start = (page - 1) * limit
        return {"list": rows[start:start + limit], "total": len(rows), "page": page, "limit": limit}

    def _open_data(self, entry: dict) -> dict:
        return {
            "profile_id": entry["profile_id"], "no": entry["no"],
            "debugging_address": f"127.0.0.1:{entry['port']}" if entry["port"] else None,
            "debugging_port": entry["port"], "ws": entry["ws"],
        }

    def profile_open(self, body):
        path = self.resolve_one(body)
        entry = self.runner.start(path, source="api", with_cdp=True,
                                  headless=bool(body.get("headless", False)),
                                  check_mode=bool(body.get("check", False)),
                                  start_url=body.get("url") or None)
        if not entry["port"]:
            raise ApiError(2009, "This profile is already open from the app's Launch button, which has no "
                                 "automation port. Close that window first, then open it through the API.")
        return self._open_data(entry)

    def profile_open_batch(self, body):
        paths = self._refs_from(body, "profiles", "profile_id", "no")
        results = []
        for path in paths:
            try:
                entry = self.runner.start(path, source="api", with_cdp=True,
                                          headless=bool(body.get("headless", False)))
                if not entry["port"]:
                    raise ApiError(2009, "already open from the Launch button (no automation port)")
                results.append({"ok": True, **self._open_data(entry)})
            except ApiError as e:
                results.append({"ok": False, "profile_id": path.stem, "code": e.code, "message": e.message})
        return {"results": results, "opened": sum(1 for r in results if r["ok"]), "failed": sum(1 for r in results if not r["ok"])}

    def profile_opened_list(self, body):
        return {"list": self.runner.opened()}

    def profile_close(self, body):
        path = self.resolve_one(body)
        pid = self._pid(path)
        if not self.runner.close(pid):
            raise ApiError(1009, "Process not found (that profile isn't open)")
        return None

    def _pid(self, path: Path) -> str:
        d = self._describe(path, 0)
        return d["profile_id"] if d else path.stem

    def profile_close_batch(self, body):
        paths = self._refs_from(body, "profile_id", "profiles", "no")
        closed, not_found, failed = [], [], []
        for path in paths:
            pid = self._pid(path)
            try:
                (closed if self.runner.close(pid) else not_found).append(pid)
            except ApiError as e:
                failed.append({"profile_id": pid, "message": e.message})
        return {"closed": closed, "not_found": not_found, "failed": failed}

    def profile_close_all(self, body):
        return {"closed": self.runner.close_all(wait=15.0), "failed": []}

    def profile_update_proxy(self, body):
        path = self.resolve_one(body)
        raw = body.get("proxy")
        if isinstance(raw, dict):
            raw = ",".join([str(raw.get("server", "")), str(raw.get("username", "")), str(raw.get("password", ""))])
        proxy = bulk_proxy.parse_proxy_string(str(raw or ""))
        if not proxy:
            raise ApiError(1000, "proxy not recognised - use host:port:user:pass or http://host:port,user,pass")
        files = self._files()
        line = f"{files.index(path) + 1},{raw}"
        res = self._bulk_assign(line)
        if not res.get("ok"):
            raise ApiError(1000, res.get("message", "couldn't save the proxy"))
        return {"profile_id": self._pid(path), "server": proxy["server"]}

    def proxy_bulk_assign(self, body):
        text = body.get("text")
        if text is None and isinstance(body.get("lines"), list):
            text = "\n".join(str(x) for x in body["lines"])
        res = self._bulk_assign(text or "")
        if not res.get("ok"):
            raise ApiError(1000, res.get("message", "nothing assigned"))
        return {"message": res.get("message"), "assigned": res.get("details", []), "skipped": res.get("skipped", [])}

    # ---- more endpoints (the ixBrowser local API has the same ones) ----
    profiles_dir: Optional[Path] = None
    user_data_root: Optional[Path] = None

    def configure(self, profiles_dir, user_data_root):
        self.profiles_dir = Path(profiles_dir)
        self.user_data_root = Path(user_data_root)

    def _read(self, path: Path) -> dict:
        try:
            return json.loads(path.read_text())
        except (OSError, json.JSONDecodeError):
            raise ApiError(2007, f"Profile file {path.name} can't be read")

    def _write(self, path: Path, data: dict):
        path.write_text(json.dumps(data, indent=2))

    def _require_closed(self, path: Path):
        if self.runner.is_open(self._pid(path)):
            raise ApiError(2009, f"{self._pid(path)} is open - close it first")

    def _dir(self) -> Path:
        if not self.profiles_dir:
            raise ApiError(1000, "profiles folder isn't configured")
        return self.profiles_dir

    def _udd(self, path: Path) -> Path:
        return (self.user_data_root or self._dir() / "user_data") / self._pid(path)

    # fingerprint -------------------------------------------------------
    _IDENTITY_KEYS = ("profile_id", "proxy", "group", "start_url", "storage_state_path")

    def _reroll(self, path: Path) -> dict:
        import generate_profiles
        old = self._read(path)
        no = self._files().index(path) + 1
        used = set()
        for p in self._files():
            try:
                used.add(json.loads(p.read_text()).get("canvas_seed"))
            except (OSError, json.JSONDecodeError):
                pass
        new = generate_profiles.make_profile(no, used)
        for k in self._IDENTITY_KEYS:
            if k in old:
                new[k] = old[k]
        self._write(path, new)
        return {"profile_id": self._pid(path), "user_agent": new.get("user_agent"), "platform": new.get("platform"),
                "viewport": new.get("viewport"), "timezone": new.get("timezone_id"), "locale": new.get("locale")}

    def profile_random_fingerprint(self, body):
        path = self.resolve_one(body)
        self._require_closed(path)
        return self._reroll(path)

    def profile_open_random(self, body):
        path = self.resolve_one(body)
        self._require_closed(path)
        info = self._reroll(path)
        data = self.profile_open(body)
        data["fingerprint"] = info
        return data

    # create / copy / update / delete -------------------------------------
    def _next_number(self) -> int:
        nums = []
        for p in self._dir().glob("profile_*.json"):
            m = re.match(r"profile_(\d+)_", p.name)
            if m:
                nums.append(int(m.group(1)))
        return (max(nums) if nums else 0) + 1

    def profile_create(self, body):
        import generate_profiles
        count = int(body.get("count", 1))
        if count < 1 or count > 5000:
            raise ApiError(1000, "count must be 1 to 5000")
        self._dir().mkdir(parents=True, exist_ok=True)
        used = set()
        for p in self._dir().glob("*.json"):
            try:
                used.add(json.loads(p.read_text()).get("canvas_seed"))
            except (OSError, json.JSONDecodeError):
                pass
        start = self._next_number()
        made = []
        for i in range(start, start + count):
            prof = generate_profiles.make_profile(i, used)
            if body.get("group"):
                prof["group"] = str(body["group"]).strip()
            if body.get("url"):
                prof["start_url"] = str(body["url"]).strip()
            self._write(self._dir() / f"{prof['profile_id']}.json", prof)
            made.append(prof["profile_id"])
        return {"created": made, "count": len(made)}

    def profile_copy(self, body):
        import random
        path = self.resolve_one(body)
        count = max(1, min(500, int(body.get("count", 1))))
        src = self._read(path)
        made = []
        for _ in range(count):
            n = self._next_number()
            kind = re.sub(r"^profile_\d+_", "", src.get("profile_id", path.stem))
            new = dict(src)
            new["profile_id"] = f"profile_{n:03d}_{kind}"
            new["canvas_seed"] = random.randint(1, 2**31 - 1)
            new.pop("storage_state_path", None)
            self._write(self._dir() / f"{new['profile_id']}.json", new)
            made.append(new["profile_id"])
        return {"created": made, "count": len(made)}

    _UPDATABLE = ("group", "start_url", "locale", "timezone_id", "geolocation")

    def profile_update(self, body):
        path = self.resolve_one(body)
        data = self._read(path)
        changed = []
        for k in self._UPDATABLE:
            if k in body:
                v = body[k]
                if v in (None, ""):
                    data.pop(k, None)
                else:
                    data[k] = v
                changed.append(k)
        if "url" in body and "start_url" not in body:
            data["start_url"] = body["url"] or None
            if not data["start_url"]:
                data.pop("start_url")
            changed.append("start_url")
        if "proxy" in body:
            raw = body["proxy"]
            if isinstance(raw, dict):
                raw = ",".join([str(raw.get("server", "")), str(raw.get("username", "")), str(raw.get("password", ""))])
            proxy = bulk_proxy.parse_proxy_string(str(raw or ""))
            if not proxy:
                raise ApiError(1000, "proxy not recognised - use host:port:user:pass or http://host:port,user,pass")
            data["proxy"] = proxy
            changed.append("proxy")
        if not changed:
            raise ApiError(1000, "nothing to update (allowed: group, start_url, locale, timezone_id, geolocation, proxy)")
        self._write(path, data)
        return {"profile_id": self._pid(path), "updated": changed}

    def profile_delete(self, body):
        paths = self._refs_from(body, "profile_id", "profiles", "no")
        bin_dir = self._dir() / "_recycle"
        bin_dir.mkdir(exist_ok=True)
        deleted = []
        for path in paths:
            self._require_closed(path)
            path.replace(bin_dir / path.name)
            deleted.append(path.stem)
        return {"deleted": deleted, "note": "moved to the recycle bin; empty-recycle-bin removes them for good"}

    def empty_recycle_bin(self, body):
        bin_dir = self._dir() / "_recycle"
        n = 0
        if bin_dir.exists():
            for f in bin_dir.glob("*.json"):
                shutil.rmtree((self.user_data_root or self._dir() / "user_data") / f.stem, ignore_errors=True)
                f.unlink()
                n += 1
        return {"removed": n}

    # groups -----------------------------------------------------------------
    def _set_group(self, paths, name):
        for path in paths:
            d = self._read(path)
            if name:
                d["group"] = name
            else:
                d.pop("group", None)
            self._write(path, d)

    def group_list(self, body):
        counts: dict = {}
        for path in self._files():
            try:
                g = (json.loads(path.read_text()).get("group") or "").strip()
            except (OSError, json.JSONDecodeError):
                continue
            if g:
                counts[g] = counts.get(g, 0) + 1
        rows = [{"name": n, "count": c} for n, c in sorted(counts.items())]
        return {"list": rows, "total": len(rows)}

    def group_create(self, body):
        name = str(body.get("name") or "").strip()
        if not name:
            raise ApiError(1000, "name is required")
        return {"name": name, "note": "a group exists once a profile is in it - use profile-update-groups-in-batches"}

    def group_update(self, body):
        old = str(body.get("group") or body.get("old_name") or body.get("group_id") or "").strip()
        new = str(body.get("name") or body.get("new_name") or "").strip()
        if not old or not new:
            raise ApiError(1000, "group (current name) and name (new name) are required")
        hit = [p for p in self._files() if (self._read(p).get("group") or "").strip() == old]
        if not hit:
            raise ApiError(2007, f"No profiles in group '{old}'")
        self._set_group(hit, new)
        return {"renamed": len(hit)}

    def group_delete(self, body):
        old = str(body.get("group") or body.get("name") or body.get("group_id") or "").strip()
        hit = [p for p in self._files() if (self._read(p).get("group") or "").strip() == old]
        if not hit:
            raise ApiError(2007, f"No profiles in group '{old}'")
        self._set_group(hit, "")
        return {"ungrouped": len(hit)}

    def profile_update_groups(self, body):
        paths = self._refs_from(body, "profile_id", "profiles", "no")
        name = str(body.get("group") or body.get("group_id") or "").strip()
        self._set_group(paths, name)
        return {"updated": len(paths), "group": name or None}

    # cookies ----------------------------------------------------------------
    def _on_page(self, path: Path, fn):
        pid = self._pid(path)
        out = {}

        def run(page, stop_event):
            out["v"] = fn(page.context)
        done = self.runner.submit(pid, run)
        if done is None:
            raise ApiError(2009, "Open the profile first - cookies are read from the running browser")
        if not done["event"].wait(30):
            raise ApiError(2008, "Timed out talking to the browser")
        if done["error"]:
            raise ApiError(1000, str(done["error"]))
        return out.get("v")

    def profile_logins(self, body):
        """Every profile (or the ones named) with the social platforms it is signed into, read from
        cookie names and expiry dates only. Open profiles are read from their running browser."""
        import health
        paths = self._refs_from(body, "profile_id", "profile_ids", "no", "nos") if any(
            k in body for k in ("profile_id", "profile_ids", "no", "nos")) else self._files()
        rows = []
        # Logins saved in Trickster's cloud (made on another computer, or newer than this PC's copy)
        cloud_rows, cloud_note = {}, None
        try:
            cloud = self.runner._cloud() if getattr(self.runner, "_cloud", None) else None
            if cloud is not None and cloud.is_signed_in():
                root = self.user_data_root.parent if self.user_data_root else self._dir()
                cloud_rows = cloud.login_cookies([self._pid(p_) for p_ in paths], root / "cloud_logins_cache.json")
        except Exception as e:  # noqa: BLE001
            cloud_note = f"Couldn't read the cloud logins: {str(e)[:150]}"
        for no, path in enumerate(self._files(), 1):
            if path not in paths:
                continue
            d = self._describe(path, no)
            if not d:
                continue
            pid = self._pid(path)
            logins = None
            if self.runner.is_open(pid):
                try:
                    logins = health.platform_logins(None, cookies=self._on_page(path, lambda ctx: ctx.cookies()))
                except Exception:  # noqa: BLE001  (busy browser: fall back to the saved file)
                    logins = None
            if logins is None:
                logins = health.platform_logins(self._udd(path))
            d["cloud_only"] = []
            if pid in cloud_rows:
                cl = health.platform_logins(None, cookies=[{"domain": a, "name": b, "expires": c}
                                                           for a, b, c in cloud_rows[pid]])
                for plat, st in cl.items():
                    if st == "logged_in" and logins.get(plat) != "logged_in":
                        logins[plat] = "logged_in"
                        d["cloud_only"].append(plat)
                    elif logins.get(plat) == "unknown":
                        logins[plat] = st
            d["logins"] = logins
            d["is_open"] = self.runner.is_open(pid)
            rows.append(d)
        out = {"list": rows, "total": len(rows), "cloud_checked": len(cloud_rows)}
        if cloud_note:
            out["cloud_error"] = cloud_note
        return out

    def profile_get_cookies(self, body):
        path = self.resolve_one(body)
        return {"cookies": self._on_page(path, lambda ctx: ctx.cookies())}

    def profile_update_cookies(self, body):
        path = self.resolve_one(body)
        raw = body.get("cookie", body.get("cookies"))
        if raw is None:
            raise ApiError(1000, "cookie is required ('' clears all cookies)")
        if raw == "":
            self._on_page(path, lambda ctx: ctx.clear_cookies())
            return {"cleared": True}
        cookies = json.loads(raw) if isinstance(raw, str) else raw
        if isinstance(cookies, dict):
            cookies = cookies.get("cookies", [cookies])
        self._on_page(path, lambda ctx: ctx.add_cookies(cookies))
        return {"added": len(cookies)}

    # cache ------------------------------------------------------------------
    _CACHE_DIRS = ("Cache", "Code Cache", "GPUCache", "DawnCache", "GrShaderCache", "ShaderCache")
    _COOKIE_FILES = ("Cookies", "Cookies-journal", "Network/Cookies", "Network/Cookies-journal")
    _PASSWORD_FILES = ("Login Data", "Login Data-journal", "Login Data For Account", "Login Data For Account-journal")

    def _wipe(self, path: Path, dirs=(), files=()):
        self._require_closed(path)
        base = self._udd(path)
        for d in dirs:
            shutil.rmtree(base / d, ignore_errors=True)
            shutil.rmtree(base / "Default" / d, ignore_errors=True)
        for f in files:
            for root in (base, base / "Default"):
                try:
                    (root / f).unlink()
                except OSError:
                    pass
        return {"profile_id": self._pid(path)}

    def profile_clear_cache(self, body):
        return self._wipe(self.resolve_one(body), dirs=self._CACHE_DIRS)

    def profile_clear_cache_and_cookies(self, body):
        return self._wipe(self.resolve_one(body), dirs=self._CACHE_DIRS, files=self._COOKIE_FILES)

    def profile_clear_saved_password(self, body):
        return self._wipe(self.resolve_one(body), files=self._PASSWORD_FILES)

    # window tools -------------------------------------------------------------
    def profile_open_state_reset(self, body):
        path = self.resolve_one(body)
        return {"was_listed": self.runner.reset(self._pid(path))}

    def arrange_tile(self, body):
        if sys.platform != "win32":
            raise ApiError(1000, "tiling windows is Windows-only")
        import win32gui, win32api, win32con
        wins = []

        def enum(h, _):
            if win32gui.IsWindowVisible(h) and win32gui.GetClassName(h) == "Chrome_WidgetWin_1":
                l, t, r, b = win32gui.GetWindowRect(h)
                if (r - l) >= 300 and (b - t) >= 200 and not win32gui.GetWindow(h, win32con.GW_OWNER):
                    wins.append(h)
        win32gui.EnumWindows(enum, None)
        if not wins:
            return {"arranged": 0}
        sw, sh = win32api.GetSystemMetrics(0), win32api.GetSystemMetrics(1)
        cols = int(body.get("columns") or max(1, math.ceil(math.sqrt(len(wins)))))
        rows = math.ceil(len(wins) / cols)
        w, h = sw // cols, sh // rows
        for i, hwnd in enumerate(wins):
            win32gui.ShowWindow(hwnd, win32con.SW_RESTORE)
            win32gui.MoveWindow(hwnd, (i % cols) * w, (i // cols) * h, w, h, True)
        return {"arranged": len(wins), "columns": cols}

    # -- other computers signed in to the same account (see device_agent.py) --
    def _agent(self):
        agent = self._devices()
        if agent is None:
            raise ApiError(1010, "Sign in to your Trickster account in the app first - devices are linked through it.")
        return agent

    def _targets(self, body):
        return body.get("devices", body.get("device", "all"))

    def devices_list(self, body):
        try:
            return {"devices": self._agent().devices()}
        except ApiError:
            raise
        except Exception as e:  # noqa: BLE001
            raise ApiError(1011, f"Couldn't read the device list: {e}")

    def _device_send(self, fn):
        try:
            return fn()
        except ValueError as e:
            raise ApiError(1000, str(e))
        except ApiError:
            raise
        except Exception as e:  # noqa: BLE001
            raise ApiError(1011, f"Couldn't send that: {e}")

    def devices_open(self, body):
        agent = self._agent()
        return self._device_send(lambda: agent.send_command(self._targets(body), "open", body.get("profile_id")))

    def devices_close(self, body):
        agent = self._agent()
        return self._device_send(lambda: agent.send_command(self._targets(body), "close", body.get("profile_id")))

    def devices_close_all(self, body):
        agent = self._agent()
        return self._device_send(lambda: agent.send_command(self._targets(body), "close_all"))

    def devices_run(self, body):
        agent = self._agent()
        pages = body.get("pages")
        if not pages and body.get("url"):
            pages = [{"url": body["url"], "seconds": int(body.get("seconds", 30)), "scroll": bool(body.get("scroll", True))}]
        return self._device_send(lambda: agent.send_job(self._targets(body), body.get("profile_id"), pages or []))

    def native_opened_list(self, body):
        return {"list": [e for e in self.runner.opened() if e.get("source") != "api"]}

    ROUTES = {
        "ping": "ping",
        "profile-list": "profile_list",
        "profile-open": "profile_open",
        "profile-open-batch": "profile_open_batch",
        "profile-open-in-batches": "profile_open_batch",
        "profile-opened-list": "profile_opened_list",
        "profile-close": "profile_close",
        "profile-close-in-batches": "profile_close_batch",
        "profile-close-all": "profile_close_all",
        "profile-update-proxy": "profile_update_proxy",
        "proxy-bulk-assign": "proxy_bulk_assign",
        "profile-open-with-random-fingerprint": "profile_open_random",
        "profile-random-fingerprint-configuration": "profile_random_fingerprint",
        "profile-create": "profile_create",
        "profile-copy": "profile_copy",
        "profile-update": "profile_update",
        "profile-delete": "profile_delete",
        "empty-recycle-bin": "empty_recycle_bin",
        "group-list": "group_list",
        "group-create": "group_create",
        "group-update": "group_update",
        "group-delete": "group_delete",
        "profile-update-groups-in-batches": "profile_update_groups",
        "profile-logins": "profile_logins",
        "profile-get-cookies": "profile_get_cookies",
        "profile-update-cookies": "profile_update_cookies",
        "profile-clear-cache": "profile_clear_cache",
        "profile-clear-cache-keep-extensions": "profile_clear_cache",
        "profile-clear-cache-and-cookies": "profile_clear_cache_and_cookies",
        "profile-clear-saved-user-password": "profile_clear_saved_password",
        "profile-open-state-reset": "profile_open_state_reset",
        "profile-opened-list-arrange-tile": "arrange_tile",
        "native-client-profile-opened-list": "native_opened_list",
        "devices-list": "devices_list",
        "devices-open-profile": "devices_open",
        "devices-close-profile": "devices_close",
        "devices-close-all": "devices_close_all",
        "devices-run-pages": "devices_run",
    }

    def dispatch(self, route: str, body: dict):
        name = self.ROUTES.get(route)
        if not name:
            raise ApiError(404, f"Unknown endpoint: {route}")
        return getattr(self, name)(body)


# --------------------------------------------------------------------------
# HTTP server
# --------------------------------------------------------------------------

_LOCAL_HOSTS = {"127.0.0.1", "localhost", "[::1]", "::1"}


def _make_handler(api: LocalApi, token_fn: Callable[[], str]):
    class Handler(BaseHTTPRequestHandler):
        server_version = "AntidetectLocalApi/1"
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):  # keep the console quiet
            pass

        def _send(self, status: int, payload: dict):
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(raw)

        def _fail(self, status: int, code: int, message: str):
            self._send(status, {"error": {"code": code, "message": message}, "data": None})

        def _guard(self) -> bool:
            try:
                host = urllib.parse.urlsplit("//" + (self.headers.get("Host") or "")).hostname or ""
            except ValueError:
                host = ""
            if host.lower() not in _LOCAL_HOSTS:
                self._fail(403, 403, "Forbidden host")
                return False
            if self.headers.get("Origin"):
                self._fail(403, 403, "Browser-originated requests are not allowed")
                return False
            supplied = ""
            auth = self.headers.get("Authorization", "")
            if auth.lower().startswith("bearer "):
                supplied = auth[7:].strip()
            if not supplied:
                supplied = (self.headers.get("X-API-Key") or "").strip()
            if not supplied or not hmac.compare_digest(supplied.encode(), token_fn().encode()):
                self._fail(401, 401, "Missing or wrong API token (copy it from the app's API panel)")
                return False
            return True

        def _handle(self, body: dict):
            path = urllib.parse.urlparse(self.path).path
            prefix = "/api/v2/"
            if not path.startswith(prefix):
                return self._fail(404, 404, "Not found")
            try:
                data = api.dispatch(path[len(prefix):].strip("/"), body)
                self._send(200, {"error": {"code": 0, "message": "success"}, "data": data})
            except ApiError as e:
                self._send(404 if e.code == 404 else 200, {"error": {"code": e.code, "message": e.message}, "data": None})
            except (ValueError, TypeError) as e:
                self._send(200, {"error": {"code": 1000, "message": f"Bad request: {e}"}, "data": None})
            except Exception as e:  # noqa: BLE001
                self._send(500, {"error": {"code": 500, "message": f"Internal error: {e}"}, "data": None})

        def _welcome(self):
            page = (
                "<html><head><meta charset='utf-8'><title>Trickster API</title></head>"
                "<body style='font-family:Segoe UI,Arial,sans-serif;max-width:560px;margin:60px auto;line-height:1.5'>"
                "<h2>Trickster API is running</h2>"
                "<p>This address is for scripts and tools, not for a web browser, so you will not see "
                "anything useful here.</p>"
                "<p>To try it: go back to Trickster, open <b>API</b> in the left menu and click "
                "<b>Test it now</b>.</p></body></html>").encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(page)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(page)

        def do_GET(self):
            path = urllib.parse.urlparse(self.path).path
            if path in ("/", "/api/v2", "/api/v2/") and not self.headers.get("Authorization") \
                    and not self.headers.get("X-API-Key"):
                try:
                    host = urllib.parse.urlsplit("//" + (self.headers.get("Host") or "")).hostname or ""
                except ValueError:
                    host = ""
                if host.lower() in _LOCAL_HOSTS:
                    return self._welcome()
            if not self._guard():
                return
            q = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).items()}
            self._handle(q)

        def do_POST(self):
            if not self._guard():
                return
            try:
                length = int(self.headers.get("Content-Length") or 0)
            except ValueError:
                length = 0
            if length > 2_000_000:
                return self._fail(413, 413, "Body too large")
            raw = self.rfile.read(length) if length else b""
            try:
                body = json.loads(raw.decode("utf-8")) if raw.strip() else {}
                if not isinstance(body, dict):
                    raise ValueError("JSON body must be an object")
            except (ValueError, UnicodeDecodeError) as e:
                return self._fail(400, 1000, f"Invalid JSON: {e}")
            self._handle(body)

        def do_OPTIONS(self):  # no CORS: a browser preflight must fail
            self._fail(403, 403, "CORS is not enabled")

    return Handler


class LocalApiServer:
    def __init__(self, api: LocalApi, port: int, token_fn: Callable[[], str]):
        self._httpd = ThreadingHTTPServer(("127.0.0.1", port), _make_handler(api, token_fn))
        self._httpd.daemon_threads = True
        self.port = self._httpd.server_address[1]
        self._thread = threading.Thread(target=self._httpd.serve_forever, daemon=True, name="local-api")

    def start(self):
        self._thread.start()

    def stop(self):
        try:
            self._httpd.shutdown()
            self._httpd.server_close()
        except Exception:
            pass
