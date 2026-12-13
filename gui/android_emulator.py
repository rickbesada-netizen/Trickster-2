"""Starts and stops Google's official Android Emulator from Trickster.

This is a plain launcher for the emulator that comes with Android Studio.
It isn't tied to any profile and changes nothing about the virtual phone:
make and edit phones in Android Studio's Device Manager, start them here.
"""

import os
import platform
import subprocess
from pathlib import Path

ANDROID_STUDIO_URL = "https://developer.android.com/studio"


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
    phones = [{"name": n, "running": n in on, "serial": on.get(n)} for n in list_phones()]
    msg = "" if phones else "No virtual phones yet. Make one in Android Studio: More Actions > Virtual Device Manager > +."
    return {"installed": True, "phones": phones, "message": msg}


def start(name, cold=False):
    emu = _tool("emulator", "emulator")
    if emu is None:
        return {"ok": False, "message": "The Android Emulator isn't installed."}
    if name not in list_phones():
        return {"ok": False, "message": f"No virtual phone called {name}."}
    args = [str(emu), "-avd", name]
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
