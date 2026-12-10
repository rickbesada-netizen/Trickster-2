"""Proxy checks and "is this account still logged in" checks for browser profiles.

Nothing here opens a website in the profile's browser. The proxy check makes one small request
through the profile's proxy. The login check only looks at the names and expiry dates of the
profile's saved cookies (never their values) and only for TikTok and Instagram.
"""
import shutil
import sqlite3
import tempfile
import time
import urllib.parse
from pathlib import Path

SLOW_MS = 4000
CHECK_URL = "http://ip-api.com/json/?fields=status,country,countryCode,timezone,query"

# app -> (cookie domain, cookie names that mean "signed in")
SESSION_COOKIES = {
    "tiktok": ("tiktok.com", ("sessionid", "sid_tt")),
    "instagram": ("instagram.com", ("sessionid",)),
}
_CHROME_EPOCH_OFFSET = 11644473600  # seconds between 1601 and 1970


def _proxy_url(proxy):
    server = proxy.get("server") or ""
    parsed = urllib.parse.urlparse(server)
    user, pw = proxy.get("username") or "", proxy.get("password") or ""
    if user:
        cred = urllib.parse.quote(user, safe="") + ":" + urllib.parse.quote(pw, safe="") + "@"
        return f"{parsed.scheme}://{cred}{parsed.hostname}:{parsed.port}"
    return server


def _clean(err, proxy):
    text = str(err)
    for secret in (proxy.get("password"), proxy.get("username")):
        if secret:
            text = text.replace(str(secret), "***")
    return text[:120]


def check_proxy(profile, timeout=15, client_factory=None):
    """Returns {"state": none|ok|slow|mismatch|failed, "message", "ip", "country", "ms"}."""
    proxy = profile.get("proxy") or {}
    server = proxy.get("server") or ""
    if not server or "your-proxy-host" in server:
        return {"state": "none", "message": "No proxy set on this profile."}
    if server.lower().startswith("socks"):
        return {"state": "unknown", "message": "This is a SOCKS proxy. Trickster can't test those yet."}
    if client_factory is None:
        import httpx
        client_factory = lambda url: httpx.Client(proxy=url, timeout=timeout)  # noqa: E731
    started = time.time()
    try:
        with client_factory(_proxy_url(proxy)) as client:
            data = client.get(CHECK_URL).json()
    except Exception as e:  # noqa: BLE001
        return {"state": "failed", "message": "The proxy did not respond: " + _clean(e, proxy)}
    ms = int((time.time() - started) * 1000)
    if data.get("status") != "success":
        return {"state": "failed", "message": "The proxy answered but the test could not read the location.", "ms": ms}
    out = {"ip": data.get("query", ""), "country": data.get("country", ""), "ms": ms}
    tz_profile, tz_proxy = profile.get("timezone_id") or "", data.get("timezone") or ""
    locale = profile.get("locale") or ""
    cc_profile = locale.split("-")[-1].upper() if "-" in locale else ""
    problems = []
    if tz_profile and tz_proxy and tz_profile != tz_proxy:
        problems.append(f"the profile's time zone is {tz_profile} but the proxy is in {tz_proxy}")
    if cc_profile and data.get("countryCode") and cc_profile != data["countryCode"]:
        problems.append(f"the profile's language is for {cc_profile} but the proxy is in {data['countryCode']}")
    if problems:
        return {**out, "state": "mismatch", "message": "Works, but " + " and ".join(problems) + "."}
    if ms > SLOW_MS:
        return {**out, "state": "slow", "message": f"Works but slow ({ms / 1000:.1f} s)."}
    return {**out, "state": "ok", "message": f"Working ({ms} ms), {out['country']}."}


def _cookie_db(user_data_dir):
    base = Path(user_data_dir) / "Default"
    for rel in ("Network/Cookies", "Cookies"):
        if (base / rel).exists():
            return base / rel
    return None


def login_status(user_data_dir, now=None):
    """{"tiktok": "logged_in"|"logged_out"|"unknown", "instagram": ...}.
    'unknown' means the profile has no saved data yet or its cookie file is in use (profile open)."""
    now = time.time() if now is None else now
    db = _cookie_db(user_data_dir)
    if db is None:
        return {app: "unknown" for app in SESSION_COOKIES}
    tmp = Path(tempfile.mkdtemp(prefix="trk_cookies_"))
    try:
        copy = tmp / "c.db"
        try:
            shutil.copyfile(db, copy)
        except OSError:
            return {app: "unknown" for app in SESSION_COOKIES}
        out = {}
        try:
            con = sqlite3.connect(str(copy))
            try:
                for app, (domain, names) in SESSION_COOKIES.items():
                    marks = ",".join("?" * len(names))
                    rows = con.execute(
                        f"select expires_utc from cookies where host_key like ? and name in ({marks})",
                        (f"%{domain}", *names)).fetchall()
                    alive = False
                    for (exp,) in rows:
                        if exp == 0 or (exp / 1_000_000 - _CHROME_EPOCH_OFFSET) > now:
                            alive = True
                    out[app] = "logged_in" if alive else "logged_out"
            finally:
                con.close()
        except sqlite3.Error:
            return {app: "unknown" for app in SESSION_COOKIES}
        return out
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


# Google ends a sign-in that hasn't been used for a while, even though the
# cookies themselves say they last for a year or more. So a profile that is
# signed in but hasn't been opened for this many days is flagged early.
GOOGLE_STALE_DAYS = 14


def google_signin(user_data_dir, now=None):
    """How this profile's Google sign-in looks, read from its saved files
    without opening it. Returns {"state", "last_used"}:
      none        - no Google sign-in saved in this profile
      signed_in   - signed in and used recently
      getting_old - signed in, but not used for GOOGLE_STALE_DAYS or more;
                    open it soon or Google may sign it out
      expired     - the saved sign-in has run out; sign in again
      unknown     - can't tell (profile is open right now, or never opened)
    last_used is the last time the browser used any of its cookies (unix
    seconds), or None."""
    now = time.time() if now is None else now
    db = _cookie_db(user_data_dir)
    if db is None:
        return {"state": "unknown", "last_used": None}
    tmp = Path(tempfile.mkdtemp(prefix="trk_cookies_"))
    try:
        copy = tmp / "c.db"
        try:
            shutil.copyfile(db, copy)
        except OSError:
            return {"state": "unknown", "last_used": None}
        try:
            con = sqlite3.connect(str(copy))
            try:
                (last,) = con.execute("select max(last_access_utc) from cookies").fetchone()
                rows = con.execute(
                    "select expires_utc from cookies where host_key like '%google.com' "
                    "and name in ('SID', '__Secure-1PSID')").fetchall()
            finally:
                con.close()
        except sqlite3.Error:
            return {"state": "unknown", "last_used": None}
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    last_used = (last / 1_000_000 - _CHROME_EPOCH_OFFSET) if last else None
    if not rows:
        return {"state": "none", "last_used": last_used}
    alive = any(exp == 0 or (exp / 1_000_000 - _CHROME_EPOCH_OFFSET) > now for (exp,) in rows)
    if not alive:
        return {"state": "expired", "last_used": last_used}
    if last_used is not None and now - last_used >= GOOGLE_STALE_DAYS * 86400:
        return {"state": "getting_old", "last_used": last_used}
    return {"state": "signed_in", "last_used": last_used}


# platform -> list of (cookie domain, cookie names that mean "signed in"); any match counts
PLATFORM_COOKIES = {
    "youtube": [("google.com", ("SID", "__Secure-1PSID")), ("youtube.com", ("LOGIN_INFO",))],
    "tiktok": [("tiktok.com", ("sessionid", "sid_tt"))],
    "instagram": [("instagram.com", ("sessionid",))],
    "x": [("x.com", ("auth_token",)), ("twitter.com", ("auth_token",))],
    "facebook": [("facebook.com", ("c_user",))],
}


def _platform_states(rows, now):
    """rows: (host_key, name, expires_unix_or_None). None/0 expiry = session cookie (alive)."""
    out = {}
    for plat, specs in PLATFORM_COOKIES.items():
        seen = alive = False
        for host, name, exp in rows:
            host = (host or "").lstrip(".").lower()
            for domain, names in specs:
                if name in names and (host == domain or host.endswith("." + domain)):
                    seen = True
                    if not exp or exp > now:
                        alive = True
        out[plat] = "logged_in" if alive else "logged_out"
    return out


def platform_logins(user_data_dir, now=None, cookies=None):
    """Which of YouTube, TikTok, Instagram, X and Facebook this profile is signed into:
    {"youtube": "logged_in"|"logged_out"|"unknown", ...}. Reads only cookie names and expiry
    dates, never values. Pass `cookies` (a running browser's cookie list) to read those instead
    of the saved file, which is locked while the profile is open."""
    now = time.time() if now is None else now
    if cookies is not None:
        rows = [(c.get("domain"), c.get("name"), (c.get("expires") if (c.get("expires") or -1) > 0 else None))
                for c in cookies]
        return _platform_states(rows, now)
    db = _cookie_db(user_data_dir)
    if db is None:
        return {p: "unknown" for p in PLATFORM_COOKIES}
    tmp = Path(tempfile.mkdtemp(prefix="trk_cookies_"))
    try:
        copy = tmp / "c.db"
        try:
            shutil.copyfile(db, copy)
        except OSError:
            return {p: "unknown" for p in PLATFORM_COOKIES}
        try:
            con = sqlite3.connect(str(copy))
            try:
                raw = con.execute("select host_key, name, expires_utc from cookies").fetchall()
            finally:
                con.close()
        except sqlite3.Error:
            return {p: "unknown" for p in PLATFORM_COOKIES}
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    rows = [(h, n, (e / 1_000_000 - _CHROME_EPOCH_OFFSET) if e else None) for h, n, e in raw]
    return _platform_states(rows, now)
