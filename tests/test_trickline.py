import json
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from trickline_link import (TrickLineClient, TrickLineError, TrickLineSettings, clean_url, find_code,
                                      message_view, pretty_number)

KEY = "tlk_test"


class FakeTrickLine(BaseHTTPRequestHandler):
    labels: dict = {}

    def log_message(self, *args):
        pass

    def _send(self, status, body):
        raw = json.dumps(body).encode()
        self.send_response(status); self.send_header("Content-Type", "application/json"); self.end_headers(); self.wfile.write(raw)

    def _authorised(self):
        if self.headers.get("Authorization") != "Bearer " + KEY:
            self._send(401, {"error": "That TrickLine key isn't right."}); return False
        return True

    def do_GET(self):
        if not self._authorised():
            return
        if self.path == "/api/ext/ping":
            return self._send(200, {"ok": True, "business": "Tricks", "provider": "twilio"})
        if self.path == "/api/ext/numbers":
            return self._send(200, [{"e164": "+61412345678", "label": None, "status": "in_stock"}])
        if self.path.startswith("/api/ext/messages"):
            return self._send(200, [{"id": 5, "number": "+61412345678", "sender": "Google", "body": "G-123456 is your Google verification code.",
                                     "created_at": "2026-12-21T07:00:00Z"}])
        self._send(404, {})

    def do_POST(self):
        if not self._authorised():
            return
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        FakeTrickLine.labels[body["number"]] = body["label"]
        self._send(200, {"ok": True})


class TrickLineLinkTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), FakeTrickLine)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.url = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def test_finds_codes_in_common_texts(self):
        self.assertEqual(find_code("Your Google verification code is G-482913"), "G-482913")
        self.assertEqual(find_code("123456 is your Instagram code. Don't share it."), "123456")
        self.assertEqual(find_code("Your TikTok code is 718 204"), "718204")
        self.assertEqual(find_code("WhatsApp code 381-226"), "381226")
        self.assertEqual(find_code("See you at 5"), "")

    def test_formats_australian_numbers(self):
        self.assertEqual(pretty_number("+61412345678"), "0412 345 678")
        self.assertEqual(pretty_number("+12125551234"), "+12125551234")

    def test_keeps_only_the_site_address(self):
        self.assertEqual(clean_url("trickline-tricks.netlify.app/admin/#settings"), "https://trickline-tricks.netlify.app")

    def test_refuses_plain_http_sites(self):
        with self.assertRaises(TrickLineError):
            TrickLineClient("http://example.com", KEY)

    def test_reads_numbers_and_texts(self):
        client = TrickLineClient(self.url, KEY)
        self.assertEqual(client.ping()["business"], "Tricks")
        self.assertEqual(client.numbers()[0]["e164"], "+61412345678")
        view = message_view(client.messages("+61412345678")[0])
        self.assertEqual(view["code"], "G-123456")
        client.set_label("+61412345678", "Sarah")
        self.assertEqual(FakeTrickLine.labels["+61412345678"], "Sarah")

    def test_wrong_key_gives_a_readable_message(self):
        with self.assertRaises(TrickLineError) as caught:
            TrickLineClient(self.url, "tlk_wrong").ping()
        self.assertIn("key", str(caught.exception))

    def test_settings_are_saved(self):
        with tempfile.TemporaryDirectory() as folder:
            settings = TrickLineSettings(Path(folder) / "trickline.json")
            self.assertIsNone(settings.client())
            settings.save("trickline-tricks.netlify.app", " tlk_abc ")
            self.assertEqual(settings.load(), {"url": "https://trickline-tricks.netlify.app", "key": "tlk_abc"})
            settings.clear()
            self.assertIsNone(settings.client())


if __name__ == "__main__":
    unittest.main()
