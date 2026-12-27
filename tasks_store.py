"""Profile Task Manager storage for Trickster 2 (mirror of Trickster 3's tasks module).

To-do items attached to profiles: name, optional website, a schedule that only
*reminds*, and a status moved along by hand. Nothing here drives the browser.
One JSON file with an atomic write, a .bak copy, validation and recovery.
"""
from __future__ import annotations

import json
import os
import tempfile
import time
import uuid
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Optional

_DIR: Optional[Path] = None

STATUSES = ("pending", "ready", "running", "paused", "completed", "failed", "cancelled")
TYPES = ("open_url", "availability_check", "site_test", "reminder")
PRIORITIES = ("low", "normal", "high")
SCHEDULE_MODES = ("none", "once", "daily", "weekly", "monthly")


def configure(writable_dir) -> None:
    global _DIR
    _DIR = Path(writable_dir)


def _dir() -> Path:
    return _DIR or Path(__file__).parent


def _tasks_file() -> Path:
    return _dir() / "tasks.json"


def _backup_file() -> Path:
    return _dir() / "tasks.json.bak"


def _now_ms() -> int:
    return int(time.time() * 1000)


def _clean_schedule(raw: Any) -> dict:
    raw = raw if isinstance(raw, dict) else {}
    mode = raw.get("mode")
    if mode not in SCHEDULE_MODES:
        mode = "none"
    out: dict = {"mode": mode}
    for key in ("time", "date"):
        val = str(raw.get(key) or "").strip()[:20]
        if val:
            out[key] = val
    weekday = raw.get("weekday")
    if isinstance(weekday, int) and 0 <= weekday <= 6:
        out["weekday"] = weekday
    day = raw.get("day")
    if isinstance(day, int) and 1 <= day <= 31:
        out["day"] = day
    return out


def validate_task(raw: Any) -> Optional[dict]:
    if not isinstance(raw, dict):
        return None
    name = str(raw.get("name") or "").strip()
    if not name:
        return None
    return {
        "id": str(raw.get("id") or "").strip() or ("task_" + uuid.uuid4().hex[:12]),
        "name": name[:200],
        "description": str(raw.get("description") or "").strip()[:2000],
        "url": str(raw.get("url") or "").strip()[:2000],
        "type": raw.get("type") if raw.get("type") in TYPES else "open_url",
        "priority": raw.get("priority") if raw.get("priority") in PRIORITIES else "normal",
        "status": raw.get("status") if raw.get("status") in STATUSES else "pending",
        "group": str(raw.get("group") or "").strip()[:80],
        "notes": str(raw.get("notes") or "").strip()[:2000],
        "profiles": [str(p) for p in raw.get("profiles", []) if str(p).strip()][:5000],
        "done": [str(p) for p in raw.get("done", []) if str(p).strip()][:5000],
        "schedule": _clean_schedule(raw.get("schedule")),
        "created_at": int(raw.get("created_at") or _now_ms()),
        "last_activity": int(raw.get("last_activity") or 0),
        "last_result": str(raw.get("last_result") or "").strip()[:500],
        "history": [h for h in raw.get("history", []) if isinstance(h, dict)][-50:],
    }


def _dedupe(tasks: list) -> list:
    seen: set = set()
    out = []
    for t in tasks:
        tid = t["id"]
        while tid in seen:
            tid = "task_" + uuid.uuid4().hex[:12]
        t["id"] = tid
        seen.add(tid)
        out.append(t)
    return out


def _parse(text: str):
    try:
        data = json.loads(text)
    except (ValueError, TypeError):
        return None
    if isinstance(data, dict):
        data = data.get("tasks", [])
    if not isinstance(data, list):
        return None
    return _dedupe([t for t in (validate_task(x) for x in data) if t])


def load_tasks() -> list:
    for path in (_tasks_file(), _backup_file()):
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, ValueError):
            continue
        parsed = _parse(text)
        if parsed is not None:
            return parsed
    return []


def save_tasks(tasks: list) -> None:
    tasks = _dedupe([t for t in (validate_task(x) for x in tasks) if t])
    _dir().mkdir(parents=True, exist_ok=True)
    try:
        if _tasks_file().is_file():
            _backup_file().write_text(_tasks_file().read_text(encoding="utf-8"), encoding="utf-8")
    except OSError:
        pass
    fd, tmp = tempfile.mkstemp(prefix="tasks.", suffix=".json.tmp", dir=str(_dir()))
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            fh.write(json.dumps({"tasks": tasks}, indent=2))
        os.replace(tmp, _tasks_file())
    except BaseException:
        try:
            Path(tmp).unlink()
        except OSError:
            pass
        raise


def _hm(value: str):
    try:
        h, m = value.split(":")[:2]
        return max(0, min(23, int(h))), max(0, min(59, int(m)))
    except (ValueError, AttributeError):
        return 9, 0


def next_due(task: dict, now: Optional[datetime] = None):
    sch = task.get("schedule") or {}
    mode = sch.get("mode", "none")
    now = now or datetime.now()
    if mode == "none":
        return None
    if mode == "once":
        stamp = (sch.get("date") or "").strip()
        if not stamp:
            return None
        hh, mm = _hm(sch.get("time") or "09:00")
        try:
            return datetime.strptime(stamp[:10], "%Y-%m-%d").replace(hour=hh, minute=mm)
        except ValueError:
            return None
    hh, mm = _hm(sch.get("time") or "09:00")
    base = now.replace(hour=hh, minute=mm, second=0, microsecond=0)
    if mode == "daily":
        return base if base > now else base + timedelta(days=1)
    if mode == "weekly":
        ahead = (sch.get("weekday", 0) - now.weekday()) % 7
        cand = base + timedelta(days=ahead)
        return cand if cand > now else cand + timedelta(days=7)
    if mode == "monthly":
        day = sch.get("day", 1)
        y, mo = now.year, now.month
        for _ in range(3):
            try:
                cand = base.replace(year=y, month=mo, day=day)
            except ValueError:
                cand = None
            if cand and cand > now:
                return cand
            mo += 1
            if mo > 12:
                mo, y = 1, y + 1
        return None
    return None


def is_due(task: dict, now: Optional[datetime] = None) -> bool:
    if task.get("status") in ("completed", "cancelled"):
        return False
    now = now or datetime.now()
    sch = task.get("schedule") or {}
    if sch.get("mode", "none") == "none":
        return False
    nd = next_due(task, now - timedelta(minutes=1))
    return bool(nd and nd <= now)


# ---- run state + per-assignment checklist (pure helpers, unit-tested) ----
def start(task: dict) -> dict:
    """Begin running. Re-starting a finished task clears its progress."""
    if task.get("status") in ("completed", "cancelled"):
        task["done"] = []
    task["status"] = "running"
    return task


def set_assignment(task: dict, profile_id, done: bool) -> dict:
    """Tick/untick one assigned profile; keep only still-assigned profiles,
    in assignment order."""
    doneset = set(task.get("done", []))
    pid = str(profile_id)
    if done:
        doneset.add(pid)
    else:
        doneset.discard(pid)
    task["done"] = [p for p in task.get("profiles", []) if p in doneset]
    return task


def progress(task: dict):
    """(# completed assignments, # total assignments)."""
    profs = task.get("profiles", [])
    done = set(task.get("done", []))
    return sum(1 for p in profs if p in done), len(profs)
