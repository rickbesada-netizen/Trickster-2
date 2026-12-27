import sys
import tempfile
import unittest
from datetime import datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent.parent))
import tasks_store as T


class TaskStoreTests(unittest.TestCase):
    def setUp(self):
        T.configure(Path(tempfile.mkdtemp()))

    def test_rejects_nameless(self):
        self.assertIsNone(T.validate_task({"url": "x"}))

    def test_roundtrip_unique_ids(self):
        a = T.validate_task({"name": "A"})
        b = T.validate_task({"name": "B", "id": a["id"]})
        T.save_tasks([a, b])
        got = T.load_tasks()
        self.assertEqual(len(got), 2)
        self.assertEqual(len({x["id"] for x in got}), 2)

    def test_corrupt_recovers_from_backup(self):
        T.save_tasks([T.validate_task({"name": "first"})])
        T.save_tasks([T.validate_task({"name": "first"}), T.validate_task({"name": "second"})])
        T._tasks_file().write_text("{ broken", encoding="utf-8")
        self.assertEqual([x["name"] for x in T.load_tasks()], ["first"])

    def test_schedule(self):
        t = {"name": "d", "schedule": {"mode": "daily", "time": "09:00"}}
        self.assertEqual(T.next_due(t, datetime(2026, 12, 27, 10, 0)), datetime(2026, 12, 28, 9, 0))
        self.assertTrue(T.is_due(t, datetime(2026, 12, 27, 9, 0)))
        once = {"name": "o", "schedule": {"mode": "once", "date": "2026-12-30", "time": "14:30"}}
        self.assertEqual(T.next_due(once, datetime(2026, 12, 27, 0, 0)), datetime(2026, 12, 30, 14, 30))


if __name__ == "__main__":
    unittest.main()


class TaskRunStateTests(unittest.TestCase):
    """Run/pause/resume transitions, per-assignment checklist, cancellation,
    persistence of progress."""

    def setUp(self):
        T.configure(Path(tempfile.mkdtemp()))

    def _task(self, **kw):
        base = {"name": "Job", "profiles": ["p1", "p2", "p3"]}
        base.update(kw)
        return T.validate_task(base)

    def test_validate_keeps_done_and_paused(self):
        t = T.validate_task({"name": "x", "status": "paused", "done": ["p1"], "profiles": ["p1"]})
        self.assertEqual(t["status"], "paused")
        self.assertEqual(t["done"], ["p1"])

    def test_start_sets_running(self):
        t = self._task()
        T.start(t)
        self.assertEqual(t["status"], "running")

    def test_restart_clears_progress(self):
        t = self._task(status="completed", done=["p1", "p2", "p3"])
        T.start(t)
        self.assertEqual(t["status"], "running")
        self.assertEqual(t["done"], [])

    def test_assignment_tracking_and_progress(self):
        t = self._task()
        self.assertEqual(T.progress(t), (0, 3))
        T.set_assignment(t, "p2", True)
        T.set_assignment(t, "p1", True)
        self.assertEqual(t["done"], ["p1", "p2"])
        self.assertEqual(T.progress(t), (2, 3))
        T.set_assignment(t, "p2", False)
        self.assertEqual(t["done"], ["p1"])

    def test_assignment_ignores_unknown_profile(self):
        t = self._task()
        T.set_assignment(t, "ghost", True)
        self.assertEqual(t["done"], [])

    def test_cancellation(self):
        t = self._task(schedule={"mode": "daily", "time": "09:00"})
        t["status"] = "cancelled"
        self.assertFalse(T.is_due(t))

    def test_persistence_of_progress_and_status(self):
        t = self._task()
        T.start(t)
        T.set_assignment(t, "p1", True)
        T.set_assignment(t, "p3", True)
        T.save_tasks([t])
        loaded = T.load_tasks()
        self.assertEqual(loaded[0]["status"], "running")
        self.assertEqual(loaded[0]["done"], ["p1", "p3"])
        self.assertEqual(T.progress(loaded[0]), (2, 3))
