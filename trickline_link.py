"""TrickLine link: shows each profile's phone number and the codes it receives.

TrickLine (your phone-number website) keeps your numbers and the texts they get.
Trickster only stores which number belongs to which profile, plus the address
and key for your TrickLine site. Make the key in TrickLine: Settings, Trickster link.

Only uses the Python standard library, so nothing extra has to be installed.
"""
from __future__ import annotations

import json
import os
import re
import threading
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

TIMEOUT = 15
_E164 = re.compile(r"^\+\d{6,15}$")
_lock = threading.Lock()


class TrickLineError(Exception):
    """A message that can be shown to the person as it is."""


# ---------------------------------------------------------------- settings
class TrickLineSettings:
    """Keeps the TrickLine address and key in a small JSON file."""

    def __init__(self, path: str | Path):
        self.path = Path(path)

    def load(self) -> dict[str, str]:
        try:
            data = json.loads(self.path.read_text(encoding="utf-8"))
            return {"url": str(data.get("url") or ""), "key": str(data.get("key") or "")}
        except (OSError, ValueError):
            return {"url": "", "key": ""}

    def save(self, url: str, key: str) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps({"url": clean_url(url), "key": key.strip()}, indent=2), encoding="utf-8")
        os.replace(tmp, self.path)

    def clear(self) -> None:
        try:
            self.path.unlink()
        except OSError:
            pass

    def client(self) -> "TrickLineClient | None":
        s = self.load()
        return TrickLineClient(s["url"], s["key"]) if s["url"] and s["key"] else None


def clean_url(url: str) -> str:
    url = (url or "").strip().rstrip("/")
    if url and not url.lower().startswith(("http://", "https://")):
        url = "https://" + url
    # People often paste a page address; we only want the site.
    parts = urllib.parse.urlsplit(url)
    return f"{parts.scheme}://{parts.netloc}" if parts.netloc else url


# ---------------------------------------------------------------- API client
class TrickLineClient:
    def __init__(self, url: str, key: str):
        self.url = clean_url(url)
        self.key = (key or "").strip()
        if not self.url.startswith("https://") and "localhost" not in self.url and "127.0.0.1" not in self.url:
            raise TrickLineError("The TrickLine address must start with https://")

    def _call(self, path: str, method: str = "GET", body: dict | None = None) -> Any:
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(self.url + "/api/ext" + path, data=data, method=method, headers={
            "Authorization": "Bearer " + self.key, "Content-Type": "application/json",
            "Accept": "application/json", "User-Agent": "Trickster-TrickLine-link",
        })
        try:
            with urllib.request.urlopen(req, timeout=TIMEOUT) as res:
                raw = res.read()
        except urllib.error.HTTPError as e:
            try:
                msg = json.loads(e.read() or b"{}").get("error")
            except ValueError:
                msg = None
            if e.code == 404 and not msg:
                msg = "That address doesn't look like your TrickLine site. Check it and try again."
            raise TrickLineError(msg or f"TrickLine said no (error {e.code}).") from None
        except (urllib.error.URLError, TimeoutError, OSError):
            raise TrickLineError("Couldn't reach TrickLine. Check your internet and the TrickLine address.") from None
        try:
            return json.loads(raw or b"null")
        except ValueError:
            raise TrickLineError("That address doesn't look like your TrickLine site. Check it and try again.") from None

    def ping(self) -> dict:
        return self._call("/ping")

    def numbers(self) -> list[dict]:
        return self._call("/numbers") or []

    def messages(self, number: str | None = None, after: int = 0, limit: int = 30) -> list[dict]:
        q: dict[str, Any] = {"limit": limit}
        if number:
            q["number"] = number
        if after:
            q["after"] = int(after)
        return self._call("/messages?" + urllib.parse.urlencode(q)) or []

    def set_label(self, number: str, label: str) -> None:
        self._call("/label", "POST", {"number": number, "label": label})


# ---------------------------------------------------------------- codes
_CODE_PATTERNS = [
    re.compile(r"\b([A-Z]{1,3}-\d{4,8})\b"),                     # G-482913
    re.compile(r"(?i)(?:code|otp|pin|passcode|password)\D{0,25}?(\d[\d -]{2,9}\d)"),
    re.compile(r"\b(\d{3}[ -]\d{3})\b"),                           # 123 456 / 123-456
    re.compile(r"(?<![\d+])(\d{4,8})(?!\d)"),
]


def find_code(text: str) -> str:
    """The one-time code in a text, or "" if it has none."""
    text = text or ""
    for pattern in _CODE_PATTERNS:
        m = pattern.search(text)
        if m:
            code = m.group(1)
            digits = re.sub(r"\D", "", code)
            if "-" in code and code[:1].isalpha():
                return code                                       # keep the G- prefix
            if 4 <= len(digits) <= 8:
                return digits
    return ""


def valid_number(number: str) -> bool:
    return bool(_E164.fullmatch((number or "").strip()))


def pretty_number(number: str) -> str:
    """+61412345678 -> 0412 345 678; other countries stay in + form."""
    n = (number or "").strip()
    if n.startswith("+614") and len(n) == 12:
        d = "0" + n[3:]
        return f"{d[:4]} {d[4:7]} {d[7:]}"
    if n.startswith("+61") and len(n) == 12:
        d = "0" + n[3:]
        return f"({d[:2]}) {d[2:6]} {d[6:]}"
    return n


def when(iso: str) -> str:
    """Short local time for a TrickLine timestamp."""
    from datetime import datetime
    try:
        t = datetime.fromisoformat(str(iso).replace("Z", "+00:00")).astimezone()
    except ValueError:
        return str(iso or "")
    now = datetime.now(t.tzinfo)
    return t.strftime("%I:%M %p").lstrip("0") if t.date() == now.date() else t.strftime("%d %b, %I:%M %p")


def message_view(m: dict) -> dict:
    """A text, ready to show: who sent it, when, the code (if any) and the text."""
    return {"id": m.get("id"), "number": m.get("number"), "sender": m.get("sender") or "",
            "when": when(m.get("created_at", "")), "code": find_code(m.get("body", "")), "body": m.get("body", "")}
