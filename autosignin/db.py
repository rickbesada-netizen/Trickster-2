"""SQLite storage, in Trickster's data folder. One connection per call."""

from __future__ import annotations

import sqlite3

from . import paths

SCHEMA = """
CREATE TABLE IF NOT EXISTS sites (
    id TEXT PRIMARY KEY, name TEXT NOT NULL, url TEXT NOT NULL, provider TEXT,
    client_id TEXT, client_secret_enc TEXT, authorize_endpoint TEXT,
    token_endpoint TEXT, userinfo_endpoint TEXT, revoke_endpoint TEXT,
    scopes TEXT DEFAULT 'openid', access_token_lifetime INTEGER DEFAULT 3600,
    refresh_token_lifetime INTEGER DEFAULT 1209600,
    max_session_seconds INTEGER DEFAULT 2592000, requires_2fa INTEGER DEFAULT 1,
    created_at REAL NOT NULL, updated_at REAL NOT NULL);

CREATE TABLE IF NOT EXISTS sessions (
    id TEXT PRIMARY KEY, site_id TEXT NOT NULL, subject TEXT,
    access_token_enc TEXT, refresh_token_enc TEXT, refresh_token_hash TEXT,
    access_expires_at REAL, refresh_expires_at REAL, session_absolute_expiry REAL,
    status TEXT NOT NULL DEFAULT 'active', created_at REAL NOT NULL,
    updated_at REAL NOT NULL, last_renewed_at REAL);

CREATE TABLE IF NOT EXISTS renewal_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT, site_id TEXT,
    kind TEXT NOT NULL, ok INTEGER NOT NULL, message TEXT, created_at REAL NOT NULL);

CREATE TABLE IF NOT EXISTS retired_refresh_hashes (
    hash TEXT PRIMARY KEY, session_id TEXT NOT NULL, retired_at REAL NOT NULL);

CREATE TABLE IF NOT EXISTS auth_pending (
    state TEXT PRIMARY KEY, site_id TEXT NOT NULL, code_verifier TEXT NOT NULL,
    nonce TEXT NOT NULL, redirect_uri TEXT NOT NULL, created_at REAL NOT NULL);

CREATE INDEX IF NOT EXISTS idx_sessions_site ON sessions(site_id);
"""


def connect() -> sqlite3.Connection:
    conn = sqlite3.connect(paths.db_path())
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    return conn


def init_db() -> None:
    conn = connect()
    try:
        conn.executescript(SCHEMA)
        conn.commit()
    finally:
        conn.close()
