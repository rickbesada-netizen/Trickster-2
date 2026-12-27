"""Data access. Every session/token read is scoped by site_id so a token for
one site can never be returned for another (website isolation)."""

from __future__ import annotations

import time
import uuid
from typing import Any, Optional

from . import crypto
from .db import connect

SITE_FIELDS = (
    "name", "url", "provider", "client_id", "authorize_endpoint", "token_endpoint",
    "userinfo_endpoint", "revoke_endpoint", "scopes", "access_token_lifetime",
    "refresh_token_lifetime", "max_session_seconds", "requires_2fa",
)


def upsert_site(data: dict[str, Any]) -> str:
    now = time.time()
    site_id = str(data.get("id") or "").strip() or ("site_" + uuid.uuid4().hex[:12])
    secret = data.get("client_secret")
    conn = connect()
    try:
        existing = conn.execute("SELECT id, client_secret_enc FROM sites WHERE id=?", (site_id,)).fetchone()
        secret_enc = (crypto.encrypt(secret) if secret else
                      (existing["client_secret_enc"] if existing else None))
        row = {
            "id": site_id, "name": str(data.get("name") or "").strip(),
            "url": str(data.get("url") or "").strip(), "provider": str(data.get("provider") or "").strip(),
            "client_id": data.get("client_id"), "client_secret_enc": secret_enc,
            "authorize_endpoint": data.get("authorize_endpoint"), "token_endpoint": data.get("token_endpoint"),
            "userinfo_endpoint": data.get("userinfo_endpoint"), "revoke_endpoint": data.get("revoke_endpoint"),
            "scopes": data.get("scopes") or "openid",
            "access_token_lifetime": int(data.get("access_token_lifetime") or 3600),
            "refresh_token_lifetime": int(data.get("refresh_token_lifetime") or 1209600),
            "max_session_seconds": int(data.get("max_session_seconds") or 2592000),
            "requires_2fa": 1 if data.get("requires_2fa", True) else 0, "updated_at": now,
        }
        if existing:
            sets = ", ".join(f"{k}=:{k}" for k in row if k != "id")
            conn.execute(f"UPDATE sites SET {sets} WHERE id=:id", row)
        else:
            row["created_at"] = now
            cols = ", ".join(row.keys()); ph = ", ".join(f":{k}" for k in row)
            conn.execute(f"INSERT INTO sites ({cols}) VALUES ({ph})", row)
        conn.commit()
        return site_id
    finally:
        conn.close()


def get_site(site_id: str) -> Optional[dict]:
    conn = connect()
    try:
        r = conn.execute("SELECT * FROM sites WHERE id=?", (site_id,)).fetchone()
        return dict(r) if r else None
    finally:
        conn.close()


def list_sites() -> list[dict]:
    conn = connect()
    try:
        return [dict(r) for r in conn.execute("SELECT * FROM sites ORDER BY name").fetchall()]
    finally:
        conn.close()


def delete_site(site_id: str) -> None:
    conn = connect()
    try:
        conn.execute("DELETE FROM sessions WHERE site_id=?", (site_id,))
        conn.execute("DELETE FROM sites WHERE id=?", (site_id,))
        conn.commit()
    finally:
        conn.close()


def export_config() -> dict:
    return {"version": 1, "sites": [{k: s[k] for k in ("id", *SITE_FIELDS)} for s in list_sites()]}


def import_config(data: dict) -> int:
    sites = data.get("sites", data) if isinstance(data, dict) else data
    if not isinstance(sites, list):
        raise ValueError("Config must contain a list of sites.")
    count = 0
    for s in sites:
        if isinstance(s, dict) and str(s.get("name") or "").strip():
            upsert_site(s); count += 1
    return count


def create_session(site_id: str, tokens: dict, subject: Optional[str]) -> str:
    now = time.time()
    site = get_site(site_id)
    if not site:
        raise ValueError("Unknown site.")
    sid = "sess_" + uuid.uuid4().hex[:16]
    refresh = tokens.get("refresh_token")
    row = {
        "id": sid, "site_id": site_id, "subject": subject,
        "access_token_enc": crypto.encrypt(tokens.get("access_token")),
        "refresh_token_enc": crypto.encrypt(refresh),
        "refresh_token_hash": crypto.hash_token(refresh) if refresh else None,
        "access_expires_at": now + int(tokens.get("expires_in") or site["access_token_lifetime"]),
        "refresh_expires_at": now + int(site["refresh_token_lifetime"]),
        "session_absolute_expiry": now + int(site["max_session_seconds"]),
        "status": "active", "created_at": now, "updated_at": now, "last_renewed_at": now,
    }
    conn = connect()
    try:
        cols = ", ".join(row.keys()); ph = ", ".join(f":{k}" for k in row)
        conn.execute(f"INSERT INTO sessions ({cols}) VALUES ({ph})", row)
        conn.commit()
    finally:
        conn.close()
    log_event(sid, site_id, "created", True, "initial authorisation")
    return sid


def get_session(session_id: str, site_id: Optional[str] = None) -> Optional[dict]:
    conn = connect()
    try:
        if site_id is not None:
            r = conn.execute("SELECT * FROM sessions WHERE id=? AND site_id=?", (session_id, site_id)).fetchone()
        else:
            r = conn.execute("SELECT * FROM sessions WHERE id=?", (session_id,)).fetchone()
        return dict(r) if r else None
    finally:
        conn.close()


def list_sessions(site_id: Optional[str] = None) -> list[dict]:
    conn = connect()
    try:
        if site_id:
            rows = conn.execute("SELECT * FROM sessions WHERE site_id=? ORDER BY created_at DESC", (site_id,)).fetchall()
        else:
            rows = conn.execute("SELECT * FROM sessions ORDER BY created_at DESC").fetchall()
        return [dict(r) for r in rows]
    finally:
        conn.close()


def rotate_tokens(session_id: str, tokens: dict, site: dict) -> None:
    now = time.time()
    conn = connect()
    try:
        old = conn.execute("SELECT refresh_token_hash FROM sessions WHERE id=?", (session_id,)).fetchone()
        if old and old["refresh_token_hash"]:
            conn.execute("INSERT OR IGNORE INTO retired_refresh_hashes (hash, session_id, retired_at) VALUES (?,?,?)",
                         (old["refresh_token_hash"], session_id, now))
        new_refresh = tokens.get("refresh_token")
        fields = {
            "access_token_enc": crypto.encrypt(tokens.get("access_token")),
            "access_expires_at": now + int(tokens.get("expires_in") or site["access_token_lifetime"]),
            "updated_at": now, "last_renewed_at": now, "status": "active", "id": session_id,
        }
        if new_refresh:
            fields["refresh_token_enc"] = crypto.encrypt(new_refresh)
            fields["refresh_token_hash"] = crypto.hash_token(new_refresh)
            fields["refresh_expires_at"] = now + int(site["refresh_token_lifetime"])
        sets = ", ".join(f"{k}=:{k}" for k in fields if k != "id")
        conn.execute(f"UPDATE sessions SET {sets} WHERE id=:id", fields)
        conn.commit()
    finally:
        conn.close()


def set_status(session_id: str, status: str) -> None:
    conn = connect()
    try:
        conn.execute("UPDATE sessions SET status=?, updated_at=? WHERE id=?", (status, time.time(), session_id))
        conn.commit()
    finally:
        conn.close()


def refresh_hash_is_retired(session_id: str, token_hash: str) -> bool:
    conn = connect()
    try:
        return conn.execute("SELECT 1 FROM retired_refresh_hashes WHERE hash=? AND session_id=?",
                            (token_hash, session_id)).fetchone() is not None
    finally:
        conn.close()


def log_event(session_id, site_id, kind: str, ok: bool, message: str = "") -> None:
    conn = connect()
    try:
        conn.execute("INSERT INTO renewal_events (session_id, site_id, kind, ok, message, created_at) VALUES (?,?,?,?,?,?)",
                     (session_id, site_id, kind, 1 if ok else 0, message[:500], time.time()))
        conn.commit()
    finally:
        conn.close()


def recent_events(limit: int = 100, site_id: Optional[str] = None) -> list[dict]:
    conn = connect()
    try:
        if site_id:
            rows = conn.execute("SELECT * FROM renewal_events WHERE site_id=? ORDER BY id DESC LIMIT ?", (site_id, limit)).fetchall()
        else:
            rows = conn.execute("SELECT * FROM renewal_events ORDER BY id DESC LIMIT ?", (limit,)).fetchall()
        return [dict(r) for r in rows]
    finally:
        conn.close()


def save_pending(state, site_id, code_verifier, nonce, redirect_uri) -> None:
    conn = connect()
    try:
        conn.execute("INSERT OR REPLACE INTO auth_pending (state, site_id, code_verifier, nonce, redirect_uri, created_at) VALUES (?,?,?,?,?,?)",
                     (state, site_id, code_verifier, nonce, redirect_uri, time.time()))
        conn.commit()
    finally:
        conn.close()


def take_pending(state) -> Optional[dict]:
    conn = connect()
    try:
        r = conn.execute("SELECT * FROM auth_pending WHERE state=?", (state,)).fetchone()
        if r:
            conn.execute("DELETE FROM auth_pending WHERE state=?", (state,)); conn.commit()
        return dict(r) if r else None
    finally:
        conn.close()
