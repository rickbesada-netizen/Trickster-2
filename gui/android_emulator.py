"""Starts and stops Google's official Android Emulator from Trickster.

This is a plain launcher for the emulator that comes with Android Studio.
It isn't tied to any profile and changes nothing about the virtual phone:
make and edit phones in Android Studio's Device Manager, start them here.
"""

import os
import platform
import re
import shutil
import subprocess
import tempfile
import threading
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ANDROID_STUDIO_URL = "https://developer.android.com/studio"

# Where Google publishes the Android system images the emulator runs.
_IMAGE_TAG = "google_apis_playstore"  # Android with the Google Play Store
_IMAGE_REPO = "https://dl.google.com/android/repository/sys-img/google_apis_playstore/"
_IMAGE_INDEX = _IMAGE_REPO + "sys-img2-4.xml"
# Android 14: well supported by every recent emulator. Newer ones are used only
# if 14 isn't offered any more.
_PREFERRED_API = 34


def sdk_root():
    """Where the Android SDK is installed, or None."""
    candidates = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")]
    if platform.system() == "Windows":
        candidates.append(os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk"))
    elif platform.system() == "Darwin":
        candidates.append(str(Path.home() / "Library" / "Android" / "sdk"))
    else:
        candidates.append(str(Path.home() / "Android" / "Sdk"))
    for c in candidates:
        if c and Path(c).is_dir():
            return Path(c)
    return None


def _tool(*parts):
    root = sdk_root()
    if root is None:
        return None
    exe = root.joinpath(*parts)
    if platform.system() == "Windows":
        exe = exe.with_suffix(".exe")
    return exe if exe.exists() else None


def _run(args, timeout=15):
    kwargs = {}
    if platform.system() == "Windows":
        kwargs["creationflags"] = subprocess.CREATE_NO_WINDOW
    out = subprocess.run(args, capture_output=True, text=True, timeout=timeout, **kwargs)
    return out.stdout


def list_phones():
    """Names of the virtual phones made in Android Studio's Device Manager."""
    emu = _tool("emulator", "emulator")
    if emu is None:
        return []
    try:
        lines = _run([str(emu), "-list-avds"]).splitlines()
    except (OSError, subprocess.SubprocessError):
        return []
    # Newer emulators print INFO/WARNING lines too; phone names have no spaces or "|".
    return [ln.strip() for ln in lines if ln.strip() and " " not in ln.strip() and "|" not in ln]


def running():
    """{phone name: adb serial} for virtual phones that are on right now."""
    adb = _tool("platform-tools", "adb")
    if adb is None:
        return {}
    out = {}
    try:
        lines = _run([str(adb), "devices"]).splitlines()[1:]
    except (OSError, subprocess.SubprocessError):
        return {}
    for ln in lines:
        parts = ln.split()
        if len(parts) >= 2 and parts[0].startswith("emulator-") and parts[1] == "device":
            try:
                name = _run([str(adb), "-s", parts[0], "emu", "avd", "name"], timeout=5).splitlines()[0].strip()
            except (OSError, subprocess.SubprocessError, IndexError):
                name = parts[0]
            out[name] = parts[0]
    return out


def status():
    root = sdk_root()
    if root is None or _tool("emulator", "emulator") is None:
        return {"installed": False, "phones": [],
                "message": "The Android Emulator isn't installed. Install Android Studio, then make a phone "
                           "in its Device Manager and it will show up here."}
    on = running()
    template = get_template()
    phones = [{"name": n, "running": n in on, "serial": on.get(n), "template": n == template} for n in list_phones()]
    msg = "" if phones else "No phones yet. Press New phone to make one."
    acc = acceleration()
    return {"installed": True, "phones": phones, "message": msg, "template": template,
            "accel_warning": "" if acc["ok"] else acc["message"]}


def _upgrade_weak_phone(name):
    """Older Trickster phones got 2 cores / 2 GB, which makes Android show
    "System UI isn't responding". Give them the same as new phones."""
    cfg = _avd_home() / f"{name}.avd" / "config.ini"
    try:
        lines = cfg.read_text(encoding="utf-8").splitlines()
    except OSError:
        return
    want = {"hw.cpu.ncore": 4, "hw.ramSize": 3072}
    changed, seen, out = False, set(), []
    for ln in lines:
        key, _, val = ln.partition("=")
        if key in want:
            seen.add(key)
            try:
                low = int(re.sub(r"[^0-9]", "", val) or 0) < want[key]
            except ValueError:
                low = False
            if low:
                ln, changed = f"{key}={want[key]}", True
        out.append(ln)
    for key in want.keys() - seen:
        out.append(f"{key}={want[key]}")
        changed = True
    if changed:
        try:
            cfg.write_text("\n".join(out) + "\n", encoding="utf-8")
        except OSError:
            pass


_accel = {"checked": False, "ok": True, "message": ""}


def acceleration():
    """Whether Windows lets the emulator run at full speed. Checked once."""
    if _accel["checked"]:
        return dict(_accel)
    _accel["checked"] = True
    emu = _tool("emulator", "emulator")
    if emu is None:
        return dict(_accel)
    try:
        out = subprocess.run([str(emu), "-accel-check"], capture_output=True, text=True, timeout=30,
                             **({"creationflags": subprocess.CREATE_NO_WINDOW} if platform.system() == "Windows" else {}))
        text = (out.stdout or "") + (out.stderr or "")
        if out.returncode != 0 or "is not installed" in text or "not usable" in text.lower():
            _accel.update(ok=False, message=(
                "Phones will be very slow: Windows isn't letting the emulator use your processor's speed-up. "
                "Fix: Start menu > 'Turn Windows features on or off' > tick 'Windows Hypervisor Platform' > OK, then restart the computer."))
    except (OSError, subprocess.SubprocessError):
        pass
    return dict(_accel)


def start(name, cold=False):
    emu = _tool("emulator", "emulator")
    if emu is None:
        return {"ok": False, "message": "The Android Emulator isn't installed."}
    if name not in list_phones():
        return {"ok": False, "message": f"No virtual phone called {name}."}
    _upgrade_weak_phone(name)
    # Use Google's and Cloudflare's address lookup instead of the computer's own.
    # A flaky lookup (common on hotspots, VPNs and some routers) makes Google's
    # sign-in hang on "Checking info..." even when web pages load.
    args = [str(emu), "-avd", name, "-dns-server", "8.8.8.8,1.1.1.1"]
    if cold:
        args.append("-no-snapshot-load")
    kwargs = {}
    if platform.system() == "Windows":
        kwargs["creationflags"] = subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP
    else:
        kwargs["start_new_session"] = True
    try:
        subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, **kwargs)
    except OSError as e:
        return {"ok": False, "message": f"Couldn't start {name}: {e}"}
    return {"ok": True, "message": f"Starting {name}. The phone window appears in 10-60 seconds."}


def stop(name):
    adb = _tool("platform-tools", "adb")
    serial = running().get(name)
    if adb is None or not serial:
        return {"ok": False, "message": f"{name} isn't running."}
    try:
        _run([str(adb), "-s", serial, "emu", "kill"], timeout=10)
    except (OSError, subprocess.SubprocessError) as e:
        return {"ok": False, "message": f"Couldn't turn off {name}: {e}"}
    return {"ok": True, "message": f"Turning off {name}."}


# --- Making new phones ---------------------------------------------------
# A virtual phone is two small text files in the avd folder plus a shared
# copy of Android (a "system image") in the SDK. Phones are standard Android
# Studio phones: Studio's Device Manager shows and edits them too.

_job = {"running": False, "message": "", "percent": None, "error": False}


def job_status():
    return dict(_job)


def _avd_home():
    if os.environ.get("ANDROID_AVD_HOME"):
        return Path(os.environ["ANDROID_AVD_HOME"])
    if os.environ.get("ANDROID_USER_HOME"):
        return Path(os.environ["ANDROID_USER_HOME"]) / "avd"
    return Path.home() / ".android" / "avd"


def _installed_images():
    """[(api, relative sysdir)] of Play Store x86_64 images already downloaded."""
    root = sdk_root()
    out = []
    if root is None:
        return out
    for d in (root / "system-images").glob(f"android-*/{_IMAGE_TAG}/x86_64"):
        if (d / "system.img").exists() or (d / "source.properties").exists():
            m = re.match(r"android-(\d+)", d.parent.parent.name)
            api = int(m.group(1)) if m else 0
            out.append((api, d.parent.parent.name, d.relative_to(root)))
    out.sort(key=lambda x: (x[0] == _PREFERRED_API, x[0]), reverse=True)
    return out


def _pick_remote_image():
    """(folder name e.g. 'android-34', download url, size in bytes) from Google's list."""
    with urllib.request.urlopen(urllib.request.Request(_IMAGE_INDEX, headers={"User-Agent": "Trickster"}), timeout=30) as r:
        root = ET.fromstring(r.read())
    options = []
    for pkg in root.iter():
        if not pkg.tag.endswith("remotePackage"):
            continue
        path = pkg.get("path") or ""
        parts = path.split(";")
        if len(parts) != 4 or parts[2] != _IMAGE_TAG or parts[3] != "x86_64":
            continue
        if pkg.get("obsolete") == "true" or any(ch.tag.endswith("obsolete") for ch in pkg):
            continue
        chan = next((ch.get("ref") for ch in pkg if ch.tag.endswith("channelRef")), "channel-0")
        if chan != "channel-0":  # stable releases only
            continue
        m = re.fullmatch(r"android-(\d+)", parts[1])
        if not m:
            continue
        url = size = None
        for el in pkg.iter():
            if el.tag.endswith("url") and url is None:
                url = el.text.strip()
            if el.tag.endswith("size") and size is None:
                size = int(el.text.strip())
        if url:
            options.append((int(m.group(1)), parts[1], url if url.startswith("http") else _IMAGE_REPO + url, size or 0))
    if not options:
        raise RuntimeError("Google's list of Android versions didn't have a usable one.")
    preferred = [o for o in options if o[0] == _PREFERRED_API]
    best = preferred[0] if preferred else max(options)
    return best[1], best[2], best[3]


def _download_image():
    root = sdk_root()
    folder, url, size = _pick_remote_image()
    target_parent = root / "system-images" / folder / _IMAGE_TAG
    tmp = Path(tempfile.mkdtemp(prefix="trickster_android_"))
    try:
        zpath = tmp / "image.zip"
        got = 0
        with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "Trickster"}), timeout=60) as r, \
                open(zpath, "wb") as out:
            while True:
                chunk = r.read(1 << 20)
                if not chunk:
                    break
                out.write(chunk)
                got += len(chunk)
                if size:
                    _job["percent"] = int(got * 100 / size)
                _job["message"] = (f"Downloading Android ({got >> 20} MB of {size >> 20} MB). "
                                   "Only needed once; later phones are instant.")
        _job["percent"] = None
        _job["message"] = "Unpacking Android..."
        unpack = tmp / "unpacked"
        with zipfile.ZipFile(zpath) as zf:
            zf.extractall(unpack)
        tops = [d for d in unpack.iterdir() if d.is_dir()]
        if len(tops) != 1:
            raise RuntimeError("The Android download wasn't in the expected shape.")
        target_parent.mkdir(parents=True, exist_ok=True)
        dest = target_parent / "x86_64"
        if dest.exists():
            shutil.rmtree(dest)
        shutil.move(str(tops[0]), str(dest))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def _clean_name(name):
    name = re.sub(r"[^A-Za-z0-9._-]+", "_", (name or "").strip()).strip("._-")
    return name[:40]


def next_free_name():
    taken = set(list_phones())
    i = 1
    while f"Phone_{i}" in taken:
        i += 1
    return f"Phone_{i}"


def _write_avd(name, api_folder, sysdir_rel):
    home = _avd_home()
    home.mkdir(parents=True, exist_ok=True)
    avd_dir = home / f"{name}.avd"
    avd_dir.mkdir()
    api = api_folder.replace("android-", "")
    sysdir = str(sysdir_rel).replace("/", "\\") + "\\" if platform.system() == "Windows" else str(sysdir_rel) + "/"
    config = {
        "AvdId": name,
        "avd.ini.displayname": name.replace("_", " "),
        "avd.ini.encoding": "UTF-8",
        "PlayStore.enabled": "true",
        "abi.type": "x86_64",
        "hw.cpu.arch": "x86_64",
        "hw.cpu.ncore": "4",
        "hw.ramSize": "3072",
        "vm.heapSize": "256",
        "disk.dataPartition.size": "6G",
        "hw.lcd.width": "1080",
        "hw.lcd.height": "2400",
        "hw.lcd.density": "420",
        "hw.keyboard": "yes",
        "hw.gpu.enabled": "yes",
        "hw.gpu.mode": "auto",
        "hw.sdCard": "yes",
        "sdcard.size": "512M",
        "showDeviceFrame": "no",
        "skin.dynamic": "yes",
        "image.sysdir.1": sysdir,
        "tag.id": _IMAGE_TAG,
        "tag.display": "Google Play",
        "target": f"android-{api}",
        "fastboot.forceColdBoot": "no",
    }
    (avd_dir / "config.ini").write_text("".join(f"{k}={v}\n" for k, v in config.items()), encoding="utf-8")
    (home / f"{name}.ini").write_text(
        f"avd.ini.encoding=UTF-8\npath={avd_dir}\npath.rel=avd{os.sep}{name}.avd\ntarget=android-{api}\n",
        encoding="utf-8")


def _template_file():
    return _avd_home() / "trickster_template.txt"


def get_template():
    """The phone new phones are copied from, or "" for none."""
    try:
        name = _template_file().read_text(encoding="utf-8").strip()
    except OSError:
        return ""
    return name if (_avd_home() / f"{name}.avd").is_dir() else ""


def set_template(name):
    home = _avd_home()
    if name and not (home / f"{name}.avd").is_dir():
        return {"ok": False, "message": f"No phone called {name}."}
    home.mkdir(parents=True, exist_ok=True)
    if name:
        _template_file().write_text(name, encoding="utf-8")
        return {"ok": True, "message": f"New phones will now be copies of {name}, with its apps."}
    try:
        _template_file().unlink()
    except OSError:
        pass
    return {"ok": True, "message": "New phones will start empty again."}


def create_phone(name=None):
    """Starts making a new phone in the background; poll job_status().
    If a template phone is set, the new phone is a copy of it (same apps)."""
    template = get_template()
    if template:
        if template in running():
            return {"ok": False, "message": f"Turn {template} off first - new phones are copied from it."}
        return copy_phone(template, _clean_name(name) or next_free_name())
    if _job["running"]:
        return {"ok": False, "message": "Already making a phone, one moment."}
    if sdk_root() is None or _tool("emulator", "emulator") is None:
        return {"ok": False, "message": "The Android Emulator isn't installed. Install Android Studio first."}
    name = _clean_name(name) or next_free_name()
    if name in list_phones() or (_avd_home() / f"{name}.avd").exists():
        return {"ok": False, "message": f"There's already a phone called {name}."}

    def work():
        _job.update(running=True, error=False, percent=None, message=f"Making {name}...")
        try:
            images = _installed_images()
            if not images:
                _download_image()
                images = _installed_images()
                if not images:
                    raise RuntimeError("Android downloaded but couldn't be found afterwards.")
            api, folder, rel = images[0]
            _write_avd(name, folder, rel)
            _job.update(message=f"{name} is ready. Press Start to turn it on.")
        except Exception as e:  # noqa: BLE001
            _job.update(error=True, message=f"Couldn't make the phone: {e}")
        finally:
            _job.update(running=False, percent=None)

    threading.Thread(target=work, daemon=True).start()
    return {"ok": True, "message": f"Making {name}..."}


def _force_remove(func, path, *_):
    """Clear the read-only flag Windows puts on some emulator files, then retry."""
    import stat
    try:
        os.chmod(path, stat.S_IWRITE)
        func(path)
    except OSError:
        pass


def delete_phone(name):
    if name in running():
        return {"ok": False, "message": f"Turn {name} off first."}
    home = _avd_home()
    ini = home / f"{name}.ini"
    avd_dir = home / f"{name}.avd"
    # Phones made in Android Studio can keep their files somewhere else; the .ini says where.
    try:
        for ln in ini.read_text(encoding="utf-8").splitlines():
            if ln.startswith("path=") and Path(ln[5:].strip()).is_dir():
                avd_dir = Path(ln[5:].strip())
    except OSError:
        pass
    if not ini.exists() and not avd_dir.exists():
        return {"ok": False, "message": f"No phone called {name}."}
    try:
        if avd_dir.exists():
            shutil.rmtree(avd_dir, onerror=_force_remove)
        if avd_dir.exists():
            leftover = next((str(f.name) for f in avd_dir.rglob("*") if f.is_file()), "")
            return {"ok": False, "message": (
                f"Some of {name}'s files are still in use{f' ({leftover})' if leftover else ''}. "
                "The emulator can keep running in the background for a little while after the phone "
                "window closes. Wait 30 seconds and try again; if it still won't go, restart the computer and delete it then.")}
        if ini.exists():
            os.chmod(ini, 0o666)
            ini.unlink()
    except OSError as e:
        return {"ok": False, "message": f"Couldn't delete {name}: {e}"}
    if get_template() == "" :
        try:
            _template_file().unlink()
        except OSError:
            pass
    return {"ok": True, "message": f"Deleted {name}."}


def _repoint_overlays(src_dir, dst_dir):
    """The phone's storage is layered files (.qcow2) on top of base files.
    A layer can name its base by full path, which after copying would still
    point into the ORIGINAL phone's folder - the copy would then read and
    change the original's apps and data. Point each copied layer at the
    copy's own base file instead."""
    qemu_img = _tool("emulator", "qemu-img")
    if qemu_img is None:
        return
    import json
    src_norm = os.path.normcase(os.path.abspath(src_dir))
    for layer in Path(dst_dir).glob("*.qcow2"):
        try:
            info = json.loads(_run([str(qemu_img), "info", "--output=json", str(layer)], timeout=30))
        except (OSError, subprocess.SubprocessError, ValueError):
            continue
        backing = info.get("full-backing-filename") or info.get("backing-filename")
        if not backing:
            continue
        b = os.path.normcase(os.path.abspath(backing))
        if b.startswith(src_norm + os.sep):
            new_backing = Path(dst_dir) / os.path.relpath(b, src_norm)
            fmt = info.get("backing-filename-format") or "raw"
            try:
                _run([str(qemu_img), "rebase", "-u", "-F", fmt, "-b", str(new_backing), str(layer)], timeout=30)
            except (OSError, subprocess.SubprocessError):
                pass


def copy_phone(source, new_name=None):
    """Copies a phone, including every app installed on it, so new phones
    don't need setting up from scratch. Runs in the background; poll job_status()."""
    if _job["running"]:
        return {"ok": False, "message": "Busy with another phone, one moment."}
    if source in running():
        return {"ok": False, "message": f"Turn {source} off first, then copy it."}
    home = _avd_home()
    src_dir = home / f"{source}.avd"
    if not src_dir.is_dir():
        return {"ok": False, "message": f"No phone called {source}."}
    taken = set(list_phones())
    name = _clean_name(new_name)
    if not name:
        i = 2
        while f"{source}_copy{i}" in taken or (home / f"{source}_copy{i}.avd").exists():
            i += 1
        name = f"{source}_copy{i}"
    if name in taken or (home / f"{name}.avd").exists():
        return {"ok": False, "message": f"There's already a phone called {name}."}

    def work():
        _job.update(running=True, error=False, percent=None, message=f"Copying {source} to {name}... (a minute or two)")
        dst_dir = home / f"{name}.avd"
        try:
            # Skip lock files and saved snapshots: a snapshot belongs to the
            # original phone's folder, so the copy does one normal start first.
            shutil.copytree(src_dir, dst_dir, ignore=shutil.ignore_patterns(
                "*.lock", "snapshots", "hardware-qemu.ini", "emulator-user.ini", "multiinstance.lock"))
            _repoint_overlays(src_dir, dst_dir)
            cfg = dst_dir / "config.ini"
            lines = []
            for ln in cfg.read_text(encoding="utf-8").splitlines():
                if ln.startswith("AvdId="):
                    ln = f"AvdId={name}"
                elif ln.startswith("avd.ini.displayname="):
                    ln = f"avd.ini.displayname={name.replace('_', ' ')}"
                lines.append(ln)
            cfg.write_text("\n".join(lines) + "\n", encoding="utf-8")
            src_ini = (home / f"{source}.ini").read_text(encoding="utf-8").splitlines()
            target = next((ln for ln in src_ini if ln.startswith("target=")), "target=android-34")
            (home / f"{name}.ini").write_text(
                f"avd.ini.encoding=UTF-8\npath={dst_dir}\npath.rel=avd{os.sep}{name}.avd\n{target}\n",
                encoding="utf-8")
            _job.update(message=f"{name} is ready, with the same apps as {source}. Its first start takes a minute.")
        except Exception as e:  # noqa: BLE001
            shutil.rmtree(dst_dir, ignore_errors=True)
            _job.update(error=True, message=f"Couldn't copy the phone: {e}")
        finally:
            _job.update(running=False, percent=None)

    threading.Thread(target=work, daemon=True).start()
    return {"ok": True, "message": f"Copying {source}..."}
