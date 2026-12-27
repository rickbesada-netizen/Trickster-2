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
