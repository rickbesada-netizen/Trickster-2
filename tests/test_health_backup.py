import json, sqlite3, sys, tempfile, time, unittest, zipfile
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import backup, health


class FakeClient:
    def __init__(self, data=None, boom=None): self.data, self.boom = data, boom
    def __enter__(self): return self
    def __exit__(self, *a): return False
    def get(self, url):
        if self.boom: raise self.boom
        class R:
            def json(s): return self.data
        return R()


PROFILE = {"proxy": {"server": "http://p.example:8000", "username": "u", "password": "secretpw"},
           "timezone_id": "Europe/Paris", "locale": "fr-FR"}
GOOD = {"status": "success", "query": "1.2.3.4", "country": "France", "countryCode": "FR", "timezone": "Europe/Paris"}


class ProxyTests(unittest.TestCase):
    def test_no_proxy(self):
        self.assertEqual(health.check_proxy({"proxy": {"server": "http://your-proxy-host:1"}})["state"], "none")
        self.assertEqual(health.check_proxy({})["state"], "none")

    def test_ok_mismatch_failed_and_password_hidden(self):
        self.assertEqual(health.check_proxy(PROFILE, client_factory=lambda u: FakeClient(GOOD))["state"], "ok")
        bad = dict(GOOD, timezone="Asia/Tokyo", countryCode="JP")
        r = health.check_proxy(PROFILE, client_factory=lambda u: FakeClient(bad))
        self.assertEqual(r["state"], "mismatch"); self.assertIn("Asia/Tokyo", r["message"])
        r = health.check_proxy(PROFILE, client_factory=lambda u: FakeClient(boom=RuntimeError("407 for u:secretpw")))
        self.assertEqual(r["state"], "failed"); self.assertNotIn("secretpw", r["message"])
        self.assertEqual(health.check_proxy({"proxy": {"server": "socks5://h:1"}})["state"], "unknown")

    def test_url_has_encoded_credentials(self):
        url = health._proxy_url({"server": "http://h:80", "username": "a@b", "password": "p:w"})
        self.assertEqual(url, "http://a%40b:p%3Aw@h:80")


class CookieTests(unittest.TestCase):
    def make(self, d, rows):
        net = Path(d) / "Default" / "Network"; net.mkdir(parents=True)
        con = sqlite3.connect(str(net / "Cookies"))
        con.execute("create table cookies(host_key text, name text, expires_utc integer)")
        con.executemany("insert into cookies values(?,?,?)", rows); con.commit(); con.close()

    def test_login_states(self):
        future = int((time.time() + 86400 + 11644473600) * 1_000_000)
        past = int((time.time() - 86400 + 11644473600) * 1_000_000)
        with tempfile.TemporaryDirectory() as d:
            self.make(d, [(".tiktok.com", "sessionid", future), (".instagram.com", "sessionid", past),
                          (".instagram.com", "csrftoken", future)])
            r = health.login_status(d)
            self.assertEqual(r, {"tiktok": "logged_in", "instagram": "logged_out"})
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(health.login_status(d)["tiktok"], "unknown")

    def test_platform_logins(self):
        future = int((time.time() + 86400 + 11644473600) * 1_000_000)
        past = int((time.time() - 86400 + 11644473600) * 1_000_000)
        with tempfile.TemporaryDirectory() as d:
            self.make(d, [(".youtube.com", "LOGIN_INFO", future), (".facebook.com", "c_user", past),
                          ("www.instagram.com", "sessionid", 0), (".notx.com", "auth_token", future)])
            r = health.platform_logins(d)
            self.assertEqual(r, {"youtube": "logged_in", "tiktok": "logged_out", "instagram": "logged_in",
                                 "x": "logged_out", "facebook": "logged_out"})
        live = [{"domain": ".tiktok.com", "name": "sessionid", "expires": time.time() + 99},
                {"domain": ".twitter.com", "name": "auth_token", "expires": -1}]
        r = health.platform_logins(None, cookies=live)
        self.assertEqual((r["tiktok"], r["x"], r["youtube"]), ("logged_in", "logged_in", "logged_out"))


class BackupTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); t = Path(self.tmp.name)
        self.profiles, self.ud, self.dest = t / "profiles", t / "ud", t / "out"
        self.profiles.mkdir(); (self.ud / "p1" / "Default").mkdir(parents=True)
        (self.ud / "p1" / "Default" / "Cookies").write_text("c")
        (self.ud / "p1" / "Default" / "Cache").mkdir(); (self.ud / "p1" / "Default" / "Cache" / "big").write_text("x" * 10)
        (self.profiles / "profile_001.json").write_text(json.dumps({"profile_id": "p1"}))

    def tearDown(self): self.tmp.cleanup()

    def test_round_trip_skips_caches(self):
        z = backup.make_backup("profile_001.json", self.profiles, self.ud, self.dest)
        names = zipfile.ZipFile(z).namelist()
        self.assertIn("user_data/Default/Cookies", names)
        self.assertFalse(any("Cache" in n for n in names))
        (self.profiles / "profile_001.json").unlink(); (self.ud / "p1" / "Default" / "Cookies").unlink()
        self.assertEqual(backup.restore_backup(z, self.profiles, self.ud), "profile_001.json")
        self.assertEqual((self.ud / "p1" / "Default" / "Cookies").read_text(), "c")
        with self.assertRaises(FileExistsError):
            backup.restore_backup(z, self.profiles, self.ud)
        backup.restore_backup(z, self.profiles, self.ud, overwrite=True)

    def test_zip_slip_and_non_backup_rejected(self):
        evil = Path(self.tmp.name) / "evil.zip"
        with zipfile.ZipFile(evil, "w") as z:
            z.writestr("trickster-backup.json", json.dumps({"profile_file": "profile_001.json", "profile_id": "p1"}))
            z.writestr("user_data/../../escape.txt", "x")
        with self.assertRaisesRegex(ValueError, "unsafe"):
            backup.restore_backup(evil, self.profiles / "new", self.ud)
        other = Path(self.tmp.name) / "o.zip"
        with zipfile.ZipFile(other, "w") as z: z.writestr("a.txt", "x")
        with self.assertRaisesRegex(ValueError, "isn't a Trickster backup"):
            backup.restore_backup(other, self.profiles, self.ud)


if __name__ == "__main__":
    unittest.main()
