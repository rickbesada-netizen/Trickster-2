"""Auto Sign-In tests (stdlib unittest, no third-party test deps).

Uses a pure-Python stub provider injected as the http client, so it runs under
the same `python -m unittest discover` the rest of the suite uses."""

import json
import tempfile
import time
import unittest

import autosignin
from autosignin import crypto, login, manager, store
from autosignin.db import connect, init_db


class StubResp:
    def __init__(self, status_code, body):
        self.status_code = status_code
        self._body = body

    def json(self):
        return self._body


class StubProvider:
    """Behaves like an OAuth2 provider for the two grants we use."""

    def __init__(self):
        self.codes = {}
        self.access = {}
        self.refresh = {}
        self.used = set()
        self.reject = set()
        self.revoked = set()

    def _new(self, sub):
        import secrets
        at, rt = "at_" + secrets.token_hex(6), "rt_" + secrets.token_hex(6)
        self.access[at] = sub
        self.refresh[rt] = sub
        return {"access_token": at, "refresh_token": rt, "expires_in": 3600, "token_type": "Bearer"}

    def post(self, url, data=None):
        data = data or {}
        if "/token" in url:
            gt = data.get("grant_type")
            if gt == "authorization_code":
                sub = self.codes.pop(data.get("code"), None)
                if not sub:
                    return StubResp(400, {"error": "invalid_grant"})
                return StubResp(200, self._new(sub))
            if gt == "refresh_token":
                rt = data.get("refresh_token")
                if rt in self.reject or rt in self.revoked or rt in self.used:
                    return StubResp(400, {"error": "invalid_grant"})
                sub = self.refresh.get(rt)
                if not sub:
                    return StubResp(400, {"error": "invalid_grant"})
                del self.refresh[rt]
                self.used.add(rt)
                return StubResp(200, self._new(sub))
            return StubResp(400, {"error": "unsupported_grant_type"})
        if "/revoke" in url:
            self.revoked.add(data.get("token"))
            return StubResp(200, {"ok": True})
        return StubResp(404, {"error": "not_found"})

    def get(self, url, headers=None):
        tok = (headers or {}).get("Authorization", "").replace("Bearer ", "")
        sub = self.access.get(tok)
        return StubResp(200, {"sub": sub}) if sub else StubResp(401, {"error": "invalid_token"})


class AutoSignInTests(unittest.TestCase):
    def setUp(self):
        autosignin.configure(tempfile.mkdtemp(prefix="asi_"))
        crypto._fernet = None
        crypto._key_bytes = None
        init_db()
        self.p = StubProvider()
        self.site_id = store.upsert_site({
            "id": "mine", "name": "My Portal", "url": "https://portal.example.com",
            "provider": "mine", "client_id": "c1", "client_secret": "topsecret",
            "authorize_endpoint": "https://auth.example.com/authorize",
            "token_endpoint": "https://auth.example.com/token",
            "userinfo_endpoint": "https://auth.example.com/userinfo",
            "revoke_endpoint": "https://auth.example.com/revoke",
            "scopes": "openid offline_access",
        })

    def _login(self, sub="u1"):
        code = "code_" + sub
        self.p.codes[code] = sub
        store.save_pending("st_" + sub, self.site_id, "verifier", "nonce", login.redirect_uri())
        r = login.complete("st_" + sub, code, http=self.p)
        self.assertTrue(r["ok"], r)
        return r["session_id"]

    def _expire_access(self, sid):
        c = connect()
        c.execute("UPDATE sessions SET access_expires_at=? WHERE id=?", (time.time() - 10, sid))
        c.commit(); c.close()

    def test_initial_login_stores_encrypted(self):
        sid = self._login()
        s = store.get_session(sid)
        self.assertEqual(s["subject"], "u1")
        self.assertFalse(s["access_token_enc"].startswith("at_"))
        self.assertTrue(crypto.decrypt(s["access_token_enc"]).startswith("at_"))

    def test_valid_then_silent_renew(self):
        sid = self._login()
        self.assertEqual(manager.check(sid, site_id="mine", http=self.p)["state"], manager.VALID)
        self._expire_access(sid)
        self.assertEqual(manager.check(sid, site_id="mine", http=self.p)["state"], manager.RENEWED)

    def test_refresh_token_rotation(self):
        sid = self._login()
        old = crypto.decrypt(store.get_session(sid)["refresh_token_enc"])
        self._expire_access(sid)
        manager.check(sid, site_id="mine", http=self.p)
        new = crypto.decrypt(store.get_session(sid)["refresh_token_enc"])
        self.assertNotEqual(old, new)
        self.assertTrue(store.refresh_hash_is_retired(sid, crypto.hash_token(old)))

    def test_replay_of_retired_token_revokes(self):
        sid = self._login()
        old = crypto.decrypt(store.get_session(sid)["refresh_token_enc"])
        self._expire_access(sid)
        manager.check(sid, site_id="mine", http=self.p)
        c = connect()
        c.execute("UPDATE sessions SET access_expires_at=?, refresh_token_enc=?, refresh_token_hash=? WHERE id=?",
                  (time.time() - 10, crypto.encrypt(old), crypto.hash_token(old), sid))
        c.commit(); c.close()
        self.assertEqual(manager.renew(sid, site_id="mine", http=self.p)["state"], manager.REVOKED)

    def test_provider_rejection_needs_login(self):
        sid = self._login()
        rt = crypto.decrypt(store.get_session(sid)["refresh_token_enc"])
        self.p.reject.add(rt)
        self._expire_access(sid)
        self.assertEqual(manager.check(sid, site_id="mine", http=self.p)["state"], manager.NEEDS_AUTH)

    def test_revoke(self):
        sid = self._login()
        self.assertEqual(manager.revoke(sid, site_id="mine", http=self.p)["state"], manager.REVOKED)
        self.assertEqual(manager.check(sid, site_id="mine", http=self.p)["state"], manager.REVOKED)

    def test_website_isolation(self):
        store.upsert_site({"id": "other", "name": "Other", "url": "https://o.example.com",
                           "token_endpoint": "https://auth.example.com/token"})
        sid = self._login()
        self.assertIsNone(store.get_session(sid, site_id="other"))
        self.assertEqual(manager.check(sid, site_id="other", http=self.p)["state"], manager.NEEDS_AUTH)

    def test_single_use_login_state(self):
        self.p.codes["cc"] = "u2"
        store.save_pending("one", self.site_id, "v", "n", login.redirect_uri())
        self.assertTrue(login.complete("one", "cc", http=self.p)["ok"])
        self.assertFalse(login.complete("one", "cc", http=self.p)["ok"])

    def test_config_export_hides_secret(self):
        exported = json.dumps(store.export_config())
        self.assertNotIn("topsecret", exported)

    def test_save_rejects_plain_http(self):
        self.assertFalse(autosignin.api.save_site({"name": "x", "url": "http://insecure.example.com"})["ok"])
        self.assertTrue(autosignin.api.save_site({"name": "x", "url": "https://ok.example.com"})["ok"])


if __name__ == "__main__":
    unittest.main()
