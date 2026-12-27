"""Facade the host app (Trickster) calls. Every function returns a plain dict
with an "ok" flag, ready to hand back to the web UI. Tokens and secrets are
never included in anything returned here."""

from __future__ import annotations

import json
import time

from . import login as login_mod
from . import manager, store
from .db import init_db

_ready = False


def _ensure():
    global _ready
    if not _ready:
        init_db()
        _ready = True


def _safe_site(s: dict) -> dict:
    s = dict(s)
    s.pop("client_secret_enc", None)
    s["configured"] = bool(s.get("client_id") and s.get("authorize_endpoint") and s.get("token_endpoint"))
    return s


def _label(s: dict) -> str:
    now = time.time()
    if s["status"] == "revoked":
        return "revoked"
    if s.get("session_absolute_expiry") and now >= s["session_absolute_expiry"]:
        return "needs login"
    if s["status"] == "needs_auth":
        return "needs login"
    if s.get("access_expires_at") and now < s["access_expires_at"]:
        return "signed in"
    if s.get("refresh_expires_at") and now < s["refresh_expires_at"]:
        return "will refresh"
    return "needs login"


def _safe_session(s: dict) -> dict:
    s = dict(s)
    for k in ("access_token_enc", "refresh_token_enc", "refresh_token_hash"):
        s.pop(k, None)
    s["label"] = _label(s)
    return s


# ---- config ----
def sites() -> dict:
    _ensure()
    return {"ok": True, "sites": [_safe_site(s) for s in store.list_sites()]}


def save_site(fields: dict) -> dict:
    _ensure()
    name = str(fields.get("name") or "").strip()
    url = str(fields.get("url") or "").strip()
    if not name or not url:
        return {"ok": False, "message": "Name and website URL are required."}
    if not (url.startswith("https://") or url.startswith("http://localhost") or url.startswith("http://127.0.0.1")):
        return {"ok": False, "message": "Website URL must start with https:// (http only for localhost)."}
    try:
        sid = store.upsert_site(fields)
    except Exception as e:  # noqa: BLE001
        return {"ok": False, "message": str(e)}
    return {"ok": True, "id": sid}


def delete_site(site_id: str) -> dict:
    _ensure()
    store.delete_site(site_id)
    return {"ok": True}


def export_config() -> dict:
    _ensure()
    return {"ok": True, "json": json.dumps(store.export_config(), indent=2)}


def import_config(text: str) -> dict:
    _ensure()
    try:
        data = json.loads(text)
    except (ValueError, TypeError) as e:
        return {"ok": False, "message": "That isn't valid JSON: " + str(e).splitlines()[0]}
    try:
        n = store.import_config(data)
    except ValueError as e:
        return {"ok": False, "message": str(e)}
    return {"ok": True, "imported": n}


# ---- sessions ----
def session_list(site_id: str | None = None) -> dict:
    _ensure()
    return {"ok": True, "sessions": [_safe_session(s) for s in store.list_sessions(site_id)]}


def check(session_id: str, site_id: str | None = None) -> dict:
    _ensure()
    return {"ok": True, **manager.check(session_id, site_id=site_id)}


def renew(session_id: str, site_id: str | None = None) -> dict:
    _ensure()
    return {"ok": True, **manager.renew(session_id, site_id=site_id)}


def revoke(session_id: str, site_id: str | None = None) -> dict:
    _ensure()
    return {"ok": True, **manager.revoke(session_id, site_id=site_id)}


def events(site_id: str | None = None, limit: int = 60) -> dict:
    _ensure()
    return {"ok": True, "events": store.recent_events(limit=limit, site_id=site_id)}


# ---- login ----
def login(site_id: str, port: int = login_mod.DEFAULT_PORT) -> dict:
    """Open the site's login in the browser and wait for it to complete."""
    _ensure()
    return login_mod.run_interactive(site_id, port=port)


def login_url(site_id: str, port: int = login_mod.DEFAULT_PORT) -> dict:
    """For UIs that prefer to open the URL themselves: returns the login URL
    (and arms the loopback listener is the caller's job via login())."""
    _ensure()
    return login_mod.begin(site_id, port=port)
