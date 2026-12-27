"""OAuth 2.0 / OpenID Connect client calls.

We act only as a registered client of a provider *you* configured. We use the
authorization-code flow with PKCE for the initial login, then the standard
refresh-token grant to renew. We never see or send passwords, and we never
try to skip an interactive login or a 2FA prompt — if the provider demands
one, we surface that to the caller.

`http` is any object with requests-style .post(url, data=dict) and
.get(url, headers=dict), returning something with .status_code and .json().
The default uses stdlib urllib (no third-party HTTP dependency); tests inject
a Starlette TestClient."""

from __future__ import annotations

import base64
import hashlib
import json as _json
import os
import secrets
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Optional
from urllib.parse import urlencode

# Provider responses that mean "the grant is gone — the user must log in again
# interactively (and re-do 2FA if the provider requires it)".
INTERACTIVE_REQUIRED = {"invalid_grant", "interaction_required", "login_required",
                        "consent_required", "invalid_token"}


class _Resp:
    def __init__(self, status_code: int, body: bytes):
        self.status_code = status_code
        self._body = body

    def json(self) -> dict:
        try:
            return _json.loads(self._body.decode() or "{}")
        except Exception:  # noqa: BLE001
            return {}


class _UrllibClient:
    """Minimal stdlib HTTP client with a requests-style surface."""

    def __init__(self, timeout: float = 20.0):
        self.timeout = timeout

    def post(self, url: str, data: dict | None = None):
        body = urllib.parse.urlencode(data or {}).encode()
        req = urllib.request.Request(url, data=body, method="POST",
                                     headers={"Content-Type": "application/x-www-form-urlencoded",
                                              "Accept": "application/json"})
        return self._send(req)

    def get(self, url: str, headers: dict | None = None):
        req = urllib.request.Request(url, method="GET", headers=headers or {})
        return self._send(req)

    def _send(self, req):
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as r:
                return _Resp(r.getcode(), r.read())
        except urllib.error.HTTPError as e:
            return _Resp(e.code, e.read() or b"{}")


def _default_http() -> _UrllibClient:
    return _UrllibClient(timeout=20.0)


def make_pkce() -> tuple[str, str]:
    verifier = base64.urlsafe_b64encode(os.urandom(40)).rstrip(b"=").decode()
    challenge = base64.urlsafe_b64encode(
        hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    return verifier, challenge


def build_authorization_url(site: dict, redirect_uri: str) -> dict:
    """Return the provider URL to send the user to, plus the one-time state,
    PKCE verifier and nonce to stash until the callback."""
    verifier, challenge = make_pkce()
    state = secrets.token_urlsafe(24)
    nonce = secrets.token_urlsafe(16)
    params = {
        "response_type": "code",
        "client_id": site.get("client_id") or "",
        "redirect_uri": redirect_uri,
        "scope": site.get("scopes") or "openid",
        "state": state,
        "nonce": nonce,
        "code_challenge": challenge,
        "code_challenge_method": "S256",
    }
    url = (site.get("authorize_endpoint") or "") + "?" + urlencode(params)
    return {"url": url, "state": state, "code_verifier": verifier, "nonce": nonce}


class OAuthError(Exception):
    def __init__(self, error: str, description: str = ""):
        super().__init__(f"{error}: {description}".strip(": "))
        self.error = error
        self.description = description

    @property
    def needs_interactive(self) -> bool:
        return self.error in INTERACTIVE_REQUIRED


def _parse_token_response(resp) -> dict:
    try:
        body = resp.json()
    except Exception:  # noqa: BLE001
        body = {}
    if resp.status_code >= 400 or "error" in body:
        raise OAuthError(body.get("error", f"http_{resp.status_code}"),
                         body.get("error_description", ""))
    if not body.get("access_token"):
        raise OAuthError("invalid_response", "no access_token in provider response")
    return body


def exchange_code(site: dict, code: str, code_verifier: str, redirect_uri: str,
                  client_secret: Optional[str], http=None) -> dict:
    http = http or _default_http()
    data = {
        "grant_type": "authorization_code",
        "code": code,
        "redirect_uri": redirect_uri,
        "client_id": site.get("client_id") or "",
        "code_verifier": code_verifier,
    }
    if client_secret:
        data["client_secret"] = client_secret
    return _parse_token_response(http.post(site["token_endpoint"], data=data))


def refresh_grant(site: dict, refresh_token: str, client_secret: Optional[str], http=None) -> dict:
    http = http or _default_http()
    data = {
        "grant_type": "refresh_token",
        "refresh_token": refresh_token,
        "client_id": site.get("client_id") or "",
    }
    if client_secret:
        data["client_secret"] = client_secret
    return _parse_token_response(http.post(site["token_endpoint"], data=data))


def fetch_subject(site: dict, access_token: str, http=None) -> Optional[str]:
    """Best-effort: read the user id ('sub') from the userinfo endpoint. In a
    full OIDC integration you would instead verify the id_token signature
    against the provider's JWKS — see README ("Needs site-specific work")."""
    endpoint = site.get("userinfo_endpoint")
    if not endpoint:
        return None
    http = http or _default_http()
    try:
        r = http.get(endpoint, headers={"Authorization": f"Bearer {access_token}"})
        if r.status_code < 400:
            return (r.json() or {}).get("sub")
    except Exception:  # noqa: BLE001
        return None
    return None


def revoke(site: dict, token: str, client_secret: Optional[str], http=None) -> bool:
    endpoint = site.get("revoke_endpoint")
    if not endpoint:
        return False
    http = http or _default_http()
    data = {"token": token, "client_id": site.get("client_id") or ""}
    if client_secret:
        data["client_secret"] = client_secret
    try:
        r = http.post(endpoint, data=data)
        return r.status_code < 400
    except Exception:  # noqa: BLE001
        return False
