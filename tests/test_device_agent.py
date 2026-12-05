import sys, tempfile, unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import device_agent
import app_api


def ago(seconds):
    return (datetime.now(timezone.utc) - timedelta(seconds=seconds)).isoformat()


class FakeStore:
    def __init__(self):
        self.device_id = ""
        self.devices = []
        self.commands, self.jobs, self.finished, self.reports = [], [], {}, []

    def report(self, name, open_profiles, jobs_running, version):
        self.reports.append((name, open_profiles, jobs_running, version))

    def claim_commands(self):
        out = [c for c in self.commands if c["device_id"] == self.device_id and c["status"] == "queued"]
        for c in out:
            c["status"] = "running"
        return out

    def finish_command(self, cid, ok, result):
        self.finished[cid] = (ok, result)

    def claim(self, worker, limit):
        return []

    def heartbeat(self, jid): pass
    def finish(self, jid, ok, result): pass
    def list_devices(self): return self.devices

    def add_command(self, device_id, command, profile_id):
        self.commands.append({"id": f"c{len(self.commands)}", "device_id": device_id, "command": command,
                              "profile_id": profile_id, "status": "queued", "created_at": ago(1)})

    def add_job(self, device_id, profile_id, pages):
        self.jobs.append({"id": f"j{len(self.jobs)}", "device_id": device_id, "profile_id": profile_id,
                          "pages": pages, "status": "queued", "created_at": ago(1)})

    def remove_device(self, device_id):
        self.devices = [d for d in self.devices if d['device_id'] != device_id]

    def recent_commands(self, limit=12): return self.commands
    def recent_jobs(self, limit=12): return self.jobs


class FakeRunner:
    def __init__(self):
        self.open_ids, self.started = [], []

    def opened(self): return [{"profile_id": p} for p in self.open_ids]

    def start(self, path, **kw):
        self.started.append((path.stem, kw))
        self.open_ids.append(path.stem)

    def close(self, pid):
        if pid in self.open_ids:
            self.open_ids.remove(pid)
            return True
        return False

    def close_all(self, wait=0):
        gone, self.open_ids = self.open_ids, []
        return gone


class AgentTests(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.store, self.runner = FakeStore(), FakeRunner()
        files = [self.tmp / "profile_001_windows_desktop.json", self.tmp / "profile_014_windows_desktop.json"]
        self.agent = device_agent.DeviceAgent(self.store, self.runner, lambda: files, lambda: None,
                                              self.tmp / "id.json", version="7", log=lambda *a: None)
        me = self.agent.device_id
        self.store.devices = [
            {"device_id": me, "name": self.agent.name, "last_seen": ago(3), "open_profiles": [], "jobs_running": 0},
            {"device_id": "b", "name": "Laptop B", "last_seen": ago(5), "open_profiles": ["x"], "jobs_running": 1},
            {"device_id": "c", "name": "Laptop C", "last_seen": ago(600), "open_profiles": []},
        ]

    def test_identity_is_kept_and_renamed(self):
        again = device_agent.DeviceAgent(self.store, self.runner, lambda: [], lambda: None, self.tmp / "id.json",
                                         log=lambda *a: None)
        self.assertEqual(again.device_id, self.agent.device_id)
        self.assertEqual(self.agent.rename("  Office PC "), "Office PC")
        self.assertEqual(device_agent.load_identity(self.tmp / "id.json")["name"], "Office PC")
        with self.assertRaises(ValueError):
            self.agent.rename("  ")

    def test_remove_offline_but_not_self(self):
        self.agent.remove_device("c")
        self.assertNotIn("Laptop C", [d["name"] for d in self.agent.devices()])
        with self.assertRaises(ValueError):
            self.agent.remove_device(self.agent.device_id)

    def test_id_is_stable_for_this_computer(self):
        self.assertEqual(device_agent.make_device_id(), device_agent.make_device_id())

    def test_reinstall_leftover_with_same_name_is_dropped(self):
        self.store.devices.append({"device_id": "old", "name": self.agent.name, "last_seen": ago(900), "open_profiles": []})
        self.agent.report()
        self.assertNotIn("old", [d["device_id"] for d in self.agent.devices()])

    def test_online_and_offline(self):
        by = {d["name"]: d for d in self.agent.devices()}
        self.assertTrue(by["Laptop B"]["online"])
        self.assertFalse(by["Laptop C"]["online"])
        self.assertTrue(by[self.agent.name]["this"])

    def test_cloud_clock_wins_over_local_clock(self):
        # laptop's own timestamp looks ancient (wrong clock) but the cloud says it reported 4 seconds ago
        self.store.devices[1].update({"last_seen": ago(5000), "seconds_ago": 4})
        by = {d["name"]: d for d in self.agent.devices()}
        self.assertTrue(by["Laptop B"]["online"])
        self.assertEqual(by["Laptop B"]["seconds_ago"], 4)

    def test_all_goes_to_online_only(self):
        res = self.agent.send_command("all", "open", "14")
        self.assertEqual(sorted(res["sent_to"]), sorted([self.agent.name, "Laptop B"]))
        self.assertEqual(len(self.store.commands), 2)

    def test_named_and_offline_targets(self):
        res = self.agent.send_command(["laptop b", "Laptop C", "Nope"], "close", "1")
        self.assertEqual(res["sent_to"], ["Laptop B"])
        self.assertEqual({s["device"]: s["reason"] for s in res["skipped"]},
                         {"Laptop C": "offline", "Nope": "no device with that name"})

    def test_needs_profile(self):
        with self.assertRaises(ValueError):
            self.agent.send_command("all", "open", "")
        with self.assertRaises(ValueError):
            self.agent.send_job("all", "1", [])
        with self.assertRaises(ValueError):
            self.agent.send_command("all", "explode", "1")

    def test_job_goes_to_every_target(self):
        self.agent.send_job(["Laptop B"], "profile_001_windows_desktop", [{"url": "https://a.com", "seconds": 10}])
        self.assertEqual([j["device_id"] for j in self.store.jobs], ["b"])

    def test_this_device_runs_its_commands(self):
        self.store.add_command(self.agent.device_id, "open", "14")      # by NO.
        self.store.add_command(self.agent.device_id, "open", "profile_001_windows_desktop")
        self.store.add_command("b", "open", "1")                         # someone else's
        self.agent.tick()
        self.assertEqual([s[0] for s in self.runner.started],
                         ["profile_014_windows_desktop", "profile_001_windows_desktop"])
        self.assertTrue(all(ok for ok, _ in self.store.finished.values()))
        self.assertEqual(len(self.store.finished), 2)
        self.store.add_command(self.agent.device_id, "close", "1")
        self.agent.tick()
        self.assertEqual(self.runner.open_ids, ["profile_014_windows_desktop"])
        self.store.add_command(self.agent.device_id, "close_all", None)
        self.agent.tick()
        self.assertEqual(self.runner.open_ids, [])

    def test_unknown_profile_reports_failure(self):
        self.store.add_command(self.agent.device_id, "open", "999")
        self.agent.tick()
        ok, result = self.store.finished["c0"]
        self.assertFalse(ok)
        self.assertIn("isn't on this computer", result["message"])

    def test_reports_open_profiles(self):
        self.runner.open_ids = ["p1"]
        self.agent.report()
        self.assertEqual(self.store.reports[-1][1], ["p1"])

    def test_activity_lists_commands_and_jobs(self):
        self.agent.send_command(["Laptop B"], "open", "1")
        self.agent.send_job(["Laptop B"], "1", [{"url": "https://a.com", "seconds": 10}])
        rows = self.agent.activity()
        self.assertEqual({r["device"] for r in rows}, {"Laptop B"})
        self.assertEqual(len(rows), 2)

    def test_sql_file_matches(self):
        sql = (Path(__file__).resolve().parent.parent / "supabase" / "devices.sql").read_text()
        self.assertEqual(sql, device_agent.SETUP_SQL)


class LocalApiTests(unittest.TestCase):
    def make(self, agent):
        return app_api.LocalApi(FakeRunner(), lambda: [], lambda p, n: None, lambda s: {}, devices_fn=lambda: agent)

    def test_needs_sign_in(self):
        with self.assertRaises(app_api.ApiError) as cm:
            self.make(None).dispatch("devices-list", {})
        self.assertEqual(cm.exception.code, 1010)

    def test_routes(self):
        t = AgentTests("test_online_and_offline")
        t.setUp()
        api = self.make(t.agent)
        names = [d["name"] for d in api.dispatch("devices-list", {})["devices"]]
        self.assertIn("Laptop B", names)
        res = api.dispatch("devices-open-profile", {"devices": "all", "profile_id": "14"})
        self.assertEqual(len(res["sent_to"]), 2)
        res = api.dispatch("devices-run-pages", {"devices": ["Laptop B"], "profile_id": "1", "url": "https://a.com", "seconds": 20})
        self.assertEqual(res["sent_to"], ["Laptop B"])
        self.assertEqual(t.store.jobs[0]["pages"][0]["seconds"], 20)
        with self.assertRaises(app_api.ApiError):
            api.dispatch("devices-open-profile", {"devices": "all"})


if __name__ == "__main__":
    unittest.main()
