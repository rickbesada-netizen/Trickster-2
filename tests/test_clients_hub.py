import sys, unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import clients_hub


class FakeStore:
    def __init__(self):
        self.clients, self.requests, self.codes, self.log, self.n = [], [], {}, [], 0

    def tidy(self): pass
    def list_clients(self): return list(self.clients)

    def add_client(self, name, email):
        self.n += 1
        c = {"id": f"c{self.n}", "name": name, "email": email, "token": f"tok{self.n}", "status": "invited"}
        self.clients.append(c)
        return c

    def revoke_client(self, cid):
        for c in self.clients:
            if c["id"] == cid:
                c.update(status="revoked", phone=None)
        self.requests = [r for r in self.requests if r["client_id"] != cid]

    def delete_client(self, cid): self.clients = [c for c in self.clients if c["id"] != cid]
    def open_requests(self): return list(self.requests)

    def add_request(self, cid, platform):
        self.n += 1
        r = {"id": f"r{self.n}", "client_id": cid, "platform": platform, "status": "waiting", "expires_at": "x"}
        self.requests.append(r)
        return r

    def take_code(self, rid): return self.codes.pop(rid, None)
    assigned, linked = None, None

    def assignments(self): return [{"client_id": c, "user_id": u} for c, u in (self.assigned or [])]
    def assign(self, c, u): self.assigned = (self.assigned or []) + [(c, u)]
    def unassign(self, c, u): self.assigned = [x for x in (self.assigned or []) if x != (c, u)]
    def links(self): return [{"client_id": c, "profile_id": p} for c, p in (self.linked or [])]
    def link_profile(self, c, p): self.linked = (self.linked or []) + [(c, p)]
    def unlink_profile(self, c, p): self.linked = [x for x in (self.linked or []) if x != (c, p)]
    def set_access_until(self, c, when):
        for cl in self.clients:
            if cl["id"] == c: cl["access_until"] = when
    def audit(self, limit=15): return self.log


class HubTests(unittest.TestCase):
    def setUp(self):
        self.store = FakeStore()
        self.hub = clients_hub.ClientsHub(self.store, "https://example.netlify.app/")

    def active_client(self):
        res = self.hub.add_client("Sam Smith", "sam@example.com")
        self.store.clients[-1].update(status="active", phone="0412345678", phone_os="android")
        return res["id"]

    def test_only_allowed_apps_can_be_requested(self):
        cid = self.active_client()
        self.assertEqual(self.hub.status()["clients"][0]["allowed_apps"], ["tiktok", "instagram"])
        with self.assertRaisesRegex(ValueError, "hasn't allowed Facebook"):
            self.hub.request_code(cid, "facebook")
        self.store.clients[0]["allowed_apps"] = ["facebook", "youtube"]
        self.assertFalse(self.hub.request_code(cid, "facebook")["already"])
        with self.assertRaisesRegex(ValueError, "hasn't allowed Tiktok"):
            self.hub.request_code(cid, "tiktok")
        with self.assertRaises(ValueError):
            self.hub.request_code(cid, "paypal")

    def test_sql_has_allowed_apps_and_activity(self):
        for w in ("allowed_apps", "client_set_apps", "check_app_allowed", "'activity'"):
            self.assertIn(w, clients_hub.SETUP_SQL)

    def test_staff_cannot_assign_but_admin_can(self):
        cid = self.active_client()
        staff = clients_hub.ClientsHub(self.store, "https://x.app", role="staff")
        with self.assertRaisesRegex(ValueError, "owner or an admin"):
            staff.assign(cid, "u2")
        self.assertEqual(staff.status()["members"], [])
        admin = clients_hub.ClientsHub(self.store, "https://x.app", role="admin",
                                       people=lambda: [{"user_id": "u2", "email": "jo@x.com"}], me="u1")
        admin.assign(cid, "u2")
        st = admin.status()
        self.assertEqual(st["clients"][0]["assigned"], ["u2"])
        self.assertEqual(st["members"], [{"user_id": "u2", "name": "jo"}])
        admin.assign(cid, "u2", on=False)
        self.assertEqual(admin.status()["clients"][0]["assigned"], [])

    def test_link_profiles_and_access_period(self):
        cid = self.active_client()
        self.hub.link_profile(cid, "profile_007")
        self.assertEqual(self.hub.status()["clients"][0]["profiles"], ["profile_007"])
        with self.assertRaises(ValueError):
            self.hub.link_profile(cid, "  ")
        self.hub.link_profile(cid, "profile_007", on=False)
        self.assertEqual(self.hub.status()["clients"][0]["profiles"], [])
        res = self.hub.set_access(cid, 30)
        self.assertTrue(res["access_until"])
        self.assertIsNone(self.hub.set_access(cid, 0)["access_until"])
        with self.assertRaises(ValueError):
            self.hub.set_access(cid, -5)

    def test_consent_record_has_no_codes_and_names_staff(self):
        cid = self.active_client()
        self.store.clients[0].update(consent_name="Sam Smith", consent_at="2026-12-06T07:58:18+00:00",
                                     consent_version="v2")
        self.store.log = [{"client_id": cid, "action": "requested", "platform": "tiktok", "actor": "u9",
                           "at": "2026-12-06T07:58:27+00:00"}]
        hub = clients_hub.ClientsHub(self.store, "https://x.app",
                                     people=lambda: [{"user_id": "u9", "email": "jo@x.com"}])
        html = hub.consent_record(cid)
        for w in ("Sam Smith", "v2", "requested", "Tiktok", "jo", "never stored"):
            self.assertIn(w, html)

    def test_add_client_gives_private_link(self):
        res = self.hub.add_client("  Sam  ", "")
        self.assertEqual(res["link"], "https://example.netlify.app/?t=tok1")
        self.assertEqual(self.store.clients[0]["name"], "Sam")

    def test_name_required(self):
        with self.assertRaises(ValueError):
            self.hub.add_client(" ", "")

    def test_cannot_request_before_consent_or_after_revoke(self):
        cid = self.hub.add_client("Sam", "")["id"]
        with self.assertRaisesRegex(ValueError, "hasn't accepted"):
            self.hub.request_code(cid, "tiktok")
        self.store.clients[0]["status"] = "revoked"
        with self.assertRaisesRegex(ValueError, "switched their access off"):
            self.hub.request_code(cid, "tiktok")

    def test_platform_checked(self):
        cid = self.active_client()
        with self.assertRaises(ValueError):
            self.hub.request_code(cid, "facebook")

    def test_one_waiting_request_per_platform(self):
        cid = self.active_client()
        a = self.hub.request_code(cid, "tiktok")
        b = self.hub.request_code(cid, "tiktok")
        self.assertFalse(a["already"])
        self.assertTrue(b["already"])
        self.assertEqual(a["id"], b["id"])
        self.assertFalse(self.hub.request_code(cid, "instagram")["already"])

    def test_code_is_shown_once(self):
        cid = self.active_client()
        rid = self.hub.request_code(cid, "tiktok")["id"]
        self.store.codes[rid] = "123456"
        self.assertEqual(self.hub.take_code(rid), "123456")
        with self.assertRaisesRegex(ValueError, "no longer available"):
            self.hub.take_code(rid)

    def test_status_groups_requests_and_hides_nothing_needed(self):
        cid = self.active_client()
        self.hub.request_code(cid, "tiktok")
        self.store.log.append({"at": "t", "client_id": cid, "platform": "tiktok", "action": "requested"})
        st = self.hub.status()
        row = st["clients"][0]
        self.assertEqual(row["phone"], "0412345678")
        self.assertEqual(row["requests"][0]["platform"], "tiktok")
        self.assertEqual(st["audit"][0]["client"], "Sam Smith")
        self.assertNotIn("code", row["requests"][0])

    def test_revoke_clears_phone_and_requests(self):
        cid = self.active_client()
        self.hub.request_code(cid, "tiktok")
        self.hub.revoke(cid)
        self.assertIsNone(self.store.clients[0]["phone"])
        self.assertEqual(self.store.requests, [])

    def test_sql_file_matches(self):
        sql = (Path(__file__).resolve().parent.parent / "supabase" / "clients.sql").read_text()
        self.assertEqual(sql, clients_hub.SETUP_SQL)
        self.assertIn('client_forward_text', sql)


if __name__ == "__main__":
    unittest.main()
