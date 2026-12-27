"""The first-time login handshake, done the desktop way: Trickster opens the
site's own login page in a browser, the user signs in (and does 2FA) at the
provider, and the provider redirects back to a tiny loopback address that
Trickster listens on just for that moment.

Register this redirect URI with your provider:  http://127.0.0.1:<port>/callback
(providers that support "desktop"/"native" apps allow 127.0.0.1 loopback.)
"""

from __future__ import annotations

import threading
import time
import webbrowser
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlparse

from . import manager, oauth, store

DEFAULT_PORT = 8731


def redirect_uri(port: int = DEFAULT_PORT) -> str:
    return f"http://127.0.0.1:{port}/callback"


def begin(site_id: str, port: int = DEFAULT_PORT) -> dict:
    """Prepare a login: returns the provider URL to open and the one-time
    state. Stashes PKCE verifier + state for the callback."""
    site = store.get_site(site_id)
    if not site:
        return {"ok": False, "message": "Unknown site."}
    if not site.get("authorize_endpoint") or not site.get("client_id"):
        return {"ok": False, "message": "This site needs an authorize endpoint and client ID first."}
    ruri = redirect_uri(port)
    info = oauth.build_authorization_url(site, ruri)
    store.save_pending(info["state"], site_id, info["code_verifier"], info["nonce"], ruri)
    return {"ok": True, "url": info["url"], "state": info["state"], "redirect_uri": ruri}


def complete(state: str, code: str, http=None) -> dict:
    """Finish a login from the values the provider sent back."""
    pending = store.take_pending(state)  # single-use → replay-safe
    if not pending:
        return {"ok": False, "message": "This login expired or was already used."}
    result = manager.complete_initial_auth(pending["site_id"], code, pending["code_verifier"],
                                           pending["redirect_uri"], http=http)
    if result.get("state") != "created":
        return {"ok": False, "message": result.get("reason", "Login failed.")}
    return {"ok": True, "session_id": result["session_id"], "subject": result.get("subject")}


def run_interactive(site_id: str, port: int = DEFAULT_PORT, timeout: int = 180,
                    open_browser: bool = True, http=None) -> dict:
    """Blocking: open the login page and wait on a loopback server for the
    provider to redirect back. Returns the session result."""
    started = begin(site_id, port)
    if not started.get("ok"):
        return started

    captured: dict = {}
    done = threading.Event()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *a):  # silence
            pass

        def do_GET(self):
            qs = parse_qs(urlparse(self.path).query)
            captured["code"] = (qs.get("code") or [""])[0]
            captured["state"] = (qs.get("state") or [""])[0]
            captured["error"] = (qs.get("error") or [""])[0]
            self.send_response(200)
            self.send_header("Content-Type", "text/html")
            self.end_headers()
            self.wfile.write(b"<p>You can close this window and return to Trickster.</p>")
            done.set()

    try:
        server = HTTPServer(("127.0.0.1", port), Handler)
    except OSError as e:
        return {"ok": False, "message": f"Could not open the loopback port {port}: {e}"}

    t = threading.Thread(target=server.serve_forever, daemon=True)
    t.start()
    try:
        if open_browser:
            webbrowser.open(started["url"])
        if not done.wait(timeout):
            return {"ok": False, "message": "Timed out waiting for the login to finish."}
    finally:
        server.shutdown()
        server.server_close()

    if captured.get("error"):
        return {"ok": False, "message": f"Provider returned: {captured['error']}"}
    if captured.get("state") != started["state"]:
        return {"ok": False, "message": "Login state did not match (possible replay) — cancelled."}
    return complete(captured.get("state", ""), captured.get("code", ""), http=http)
