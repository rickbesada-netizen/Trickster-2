"""The session manager: the decision logic over store + oauth.

Core rule for "am I still logged in?":
  - access token still valid              -> VALID (nothing to do)
  - access expired, refresh still valid,
    and inside the maximum session window -> renew silently via refresh grant
  - refresh expired OR max session passed
    OR provider rejects the grant         -> NEEDS_AUTH (user must log in again)
"""

from __future__ import annotations

import time
from typing import Optional

from . import crypto, oauth, store

VALID = "valid"
RENEWED = "renewed"
NEEDS_AUTH = "needs_auth"
REVOKED = "revoked"
ERROR = "error"


def _absolute_window_passed(session: dict, now: float) -> bool:
    exp = session.get("session_absolute_expiry")
    return exp is not None and now >= exp


def check(session_id: str, site_id: Optional[str] = None, http=None, _auto_renew: bool = True) -> dict:
    """Report session state, renewing silently when that's allowed."""
    now = time.time()
    session = store.get_session(session_id, site_id=site_id)
    if not session:
        return {"state": NEEDS_AUTH, "reason": "no such session for this site"}
    if session["status"] == "revoked":
        return {"state": REVOKED, "reason": "session was revoked"}

    if _absolute_window_passed(session, now):
        store.set_status(session_id, "needs_auth")
        store.log_event(session_id, session["site_id"], "expired", True, "maximum session duration reached")
        return {"state": NEEDS_AUTH, "reason": "maximum session duration reached"}

    if session["access_expires_at"] and now < session["access_expires_at"] - 5:
        return {"state": VALID, "subject": session["subject"],
                "access_expires_at": session["access_expires_at"]}

    # Access token has expired (or is about to). Can we refresh?
    if not session.get("refresh_token_enc"):
        store.set_status(session_id, "needs_auth")
        return {"state": NEEDS_AUTH, "reason": "no refresh token on file"}
    if session["refresh_expires_at"] and now >= session["refresh_expires_at"]:
        store.set_status(session_id, "needs_auth")
        store.log_event(session_id, session["site_id"], "expired", True, "refresh token expired")
        return {"state": NEEDS_AUTH, "reason": "refresh token expired"}

    if not _auto_renew:
        return {"state": NEEDS_AUTH, "reason": "access token expired (renewal not requested)"}

    return renew(session_id, site_id=site_id, http=http)


def renew(session_id: str, site_id: Optional[str] = None, http=None) -> dict:
    now = time.time()
    session = store.get_session(session_id, site_id=site_id)
    if not session:
        return {"state": NEEDS_AUTH, "reason": "no such session for this site"}
    if session["status"] == "revoked":
        return {"state": REVOKED, "reason": "session was revoked"}

    site = store.get_site(session["site_id"])
    if not site:
        return {"state": ERROR, "reason": "site configuration missing"}

    refresh_token = crypto.decrypt(session["refresh_token_enc"])
    if not refresh_token:
        store.set_status(session_id, "needs_auth")
        return {"state": NEEDS_AUTH, "reason": "no refresh token on file"}

    # Replay / rotation guard: a refresh token we have already retired must
    # never be presented again. If it is, the grant may be compromised — kill
    # the whole session rather than issue new tokens.
    if store.refresh_hash_is_retired(session_id, crypto.hash_token(refresh_token)):
        store.set_status(session_id, "revoked")
        store.log_event(session_id, session["site_id"], "reuse_detected", False,
                        "retired refresh token presented again; session revoked")
        return {"state": REVOKED, "reason": "refresh-token reuse detected; session revoked"}

    client_secret = crypto.decrypt(site["client_secret_enc"]) if site.get("client_secret_enc") else None
    try:
        tokens = oauth.refresh_grant(site, refresh_token, client_secret, http=http)
    except oauth.OAuthError as exc:
        if exc.needs_interactive:
            store.set_status(session_id, "needs_auth")
            store.log_event(session_id, session["site_id"], "renew", False,
                            f"interactive auth required: {exc.error}")
            return {"state": NEEDS_AUTH, "reason": "provider requires interactive login",
                    "provider_error": exc.error}
        store.log_event(session_id, session["site_id"], "renew", False, str(exc))
        return {"state": ERROR, "reason": str(exc)}

    store.rotate_tokens(session_id, tokens, site)
    store.log_event(session_id, session["site_id"], "renew", True, "renewed via refresh grant")
    updated = store.get_session(session_id)
    return {"state": RENEWED, "subject": updated["subject"],
            "access_expires_at": updated["access_expires_at"]}


def revoke(session_id: str, site_id: Optional[str] = None, http=None) -> dict:
    session = store.get_session(session_id, site_id=site_id)
    if not session:
        return {"state": NEEDS_AUTH, "reason": "no such session for this site"}
    site = store.get_site(session["site_id"])
    client_secret = crypto.decrypt(site["client_secret_enc"]) if site and site.get("client_secret_enc") else None
    token = crypto.decrypt(session["refresh_token_enc"]) if session.get("refresh_token_enc") else None
    provider_ok = False
    if site and token:
        provider_ok = oauth.revoke(site, token, client_secret, http=http)
    store.set_status(session_id, "revoked")
    store.log_event(session_id, session["site_id"], "revoked", True,
                    "revoked at provider" if provider_ok else "revoked locally")
    return {"state": REVOKED, "provider_revoked": provider_ok}


def complete_initial_auth(site_id: str, code: str, code_verifier: str, redirect_uri: str, http=None) -> dict:
    """Exchange an authorization code (after the user logged in + did 2FA at
    the provider) for the first set of tokens, and open a session."""
    site = store.get_site(site_id)
    if not site:
        return {"state": ERROR, "reason": "unknown site"}
    client_secret = crypto.decrypt(site["client_secret_enc"]) if site.get("client_secret_enc") else None
    try:
        tokens = oauth.exchange_code(site, code, code_verifier, redirect_uri, client_secret, http=http)
    except oauth.OAuthError as exc:
        store.log_event(None, site_id, "created", False, str(exc))
        return {"state": ERROR, "reason": str(exc)}
    subject = oauth.fetch_subject(site, tokens["access_token"], http=http)
    session_id = store.create_session(site_id, tokens, subject)
    return {"state": "created", "session_id": session_id, "subject": subject}
