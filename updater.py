"""
Automatic updates and one-time data move for the installed Trickster.

- Update: on start, compares this build's number (version.txt, written by the
  GitHub build) with the "latest" release. If a newer TricksterSetup.exe
  exists it is downloaded and installed silently, then Trickster reopens.
- Move: if this install has no profiles yet, looks in Downloads/Desktop/
  Documents for an older Trickster's `profiles` folder and copies it here
  (logins included). The old folder is left untouched.

Everything is best-effort: any problem is logged and Trickster just starts.
"""
import os
import re
import shutil
import subprocess
import sys
import time
import tempfile
import threading
import ssl
import urllib.request


def _ssl_context():
    """Build an SSL context that can actually verify GitHub's certificate.
    In the packaged app Python can't find a system CA store, which caused
    'CERTIFICATE_VERIFY_FAILED: unable to get local issuer certificate'.
    certifi ships a CA bundle that PyInstaller bundles alongside the exe."""
    try:
        import certifi
        return ssl.create_default_context(cafile=certifi.where())
    except Exception:  # noqa: BLE001
        return ssl.create_default_context()


_SSL = _ssl_context()
from pathlib import Path

REPO = "rickbesada-netizen/Trickster-2"
API = f"https://api.github.com/repos/{REPO}/releases/tags/latest"


def local_build(resource_dir):
    try:
        return int((Path(resource_dir) / "version.txt").read_text().strip())
    except Exception:
        return 0


def _json(url, timeout=15):
    import json
    req = urllib.request.Request(url, headers={"User-Agent": "Trickster", "Accept": "application/vnd.github+json"})
    return json.loads(urllib.request.urlopen(req, timeout=timeout, context=_SSL).read().decode())


def _attempt_file():
    return Path(tempfile.gettempdir()) / "trickster_update_attempt.txt"


def _mark_attempt():
    try:
        import time
        _attempt_file().write_text(str(time.time()))
    except OSError:
        pass


def _recently_tried(minutes=30):
    try:
        import time
        return time.time() - float(_attempt_file().read_text()) < minutes * 60
    except Exception:
        return False


def check(resource_dir, ignore_cooldown=False):
    """Compare installed build to GitHub release and explain skipped checks."""
    mine = local_build(resource_dir)
    response = {"available": False, "build": 0, "current": mine, "url": None,
                "reason": "", "cooldown": False}
    if mine <= 0:
        response["reason"] = "This application has no bundled build number. Use the official installed Trickster version."
        return response
    if _recently_tried() and not ignore_cooldown:
        response["reason"] = "A recent update attempt triggered a 30-minute retry cooldown."
        response["cooldown"] = True
        return response
    rel = _json(API)
    m = re.search(r"Build\s+(\d+)", rel.get("body") or "")
    theirs = int(m.group(1)) if m else 0
    url = next((asset.get("browser_download_url") for asset in rel.get("assets", [])
                if asset.get("name") == "TricksterSetup.exe"
                and str(asset.get("browser_download_url", "")).startswith(
                    "https://github.com/" + REPO + "/releases/download/latest/")), None)
    response.update(build=theirs, available=bool(url and theirs > mine), url=url)
    if not url or not theirs:
        response["reason"] = "Could not identify the expected installer or build number in the release."
    elif theirs <= mine:
        response["reason"] = "You are running the latest published build."
    return response


def update_helper_script():
    """PowerShell helper runs OUTSIDE Trickster and waits for its EXE to exit.

    Do not run Inno Setup in the current process: Windows keeps Trickster.exe
    locked until the last process handle closes. Never forcibly terminate
    unrelated processes or overwrite an EXE still in use.
    """
    return r'''
param(
  [Parameter(Mandatory=$true)][int]$ParentPid,
  [Parameter(Mandatory=$true)][string]$SetupPath,
  [Parameter(Mandatory=$true)][string]$InstalledExe,
  [Parameter(Mandatory=$true)][string]$LogPath
)
$ErrorActionPreference = 'Stop'
function Write-UpdateLog($message) {
  Add-Content -LiteralPath $LogPath -Value "[$(Get-Date -Format o)] $message"
}
# This helper was started by the packaged Trickster and so inherited its
# PyInstaller settings (_PYI_*, _MEIPASS2), which point at the OLD version's
# temporary folder. Passed on to the new Trickster, they make it look for
# python312.dll in that folder after it has been deleted -> "Failed to load
# Python DLL". Clear them so the new Trickster starts fresh.
Get-ChildItem Env: | Where-Object { $_.Name -like '_PYI*' -or $_.Name -like '_MEI*' } |
  ForEach-Object { Remove-Item -LiteralPath ("Env:" + $_.Name) -ErrorAction SilentlyContinue }
$env:PYINSTALLER_RESET_ENVIRONMENT = '1'
try {
  Write-UpdateLog "Waiting for Trickster PID $ParentPid to exit"
  try {
    Wait-Process -Id $ParentPid -Timeout 120 -ErrorAction Stop
  } catch {
    if (Get-Process -Id $ParentPid -ErrorAction SilentlyContinue) {
      throw "Trickster did not exit within 120 seconds; update cancelled"
    }
  }
  # The packaged app can leave a short-lived second Trickster.exe (its launcher)
  # for a moment after the main window closes. Give it up to 60 seconds to go
  # away on its own. Never force-close anything: if something really is still
  # running (a second window, say), stop and say so.
  $target = [IO.Path]::GetFullPath($InstalledExe)
  $other = $null
  for ($i = 0; $i -lt 60; $i++) {
    $other = @(Get-CimInstance Win32_Process -Filter "name = 'Trickster.exe'" |
      Where-Object { $_.ExecutablePath -and
        [string]::Equals([IO.Path]::GetFullPath($_.ExecutablePath), $target,
          [StringComparison]::OrdinalIgnoreCase) })
    if ($other.Count -eq 0) { break }
    if ($i -eq 0) { Write-UpdateLog ("Waiting for other Trickster process(es): " + (($other | ForEach-Object { $_.ProcessId }) -join ',')) }
    Start-Sleep -Seconds 1
  }
  if ($other.Count -gt 0) {
    throw "Another Trickster process is running; close it and retry the update"
  }
  # Windows (or antivirus scanning the exe) can keep Trickster.exe locked for a
  # few seconds after the app has closed. Installing over a locked file is what
  # made setup stop half-way with exit code 1. Wait until it can be opened for
  # writing, up to 60 seconds.
  for ($i = 0; $i -lt 60; $i++) {
    try {
      $fs = [IO.File]::Open($target, 'Open', 'ReadWrite', 'None')
      $fs.Close()
      break
    } catch {
      if ($i -eq 0) { Write-UpdateLog "Trickster.exe is still in use; waiting for it to be released" }
      Start-Sleep -Seconds 1
    }
  }
  Write-UpdateLog "Trickster exited; starting silent setup"
  $setupArgs = @(
    '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART',
    ('/LOG=' + (Join-Path ([IO.Path]::GetTempPath()) 'trickster_setup.log'))
  )
  $process = Start-Process -FilePath $SetupPath -ArgumentList $setupArgs -PassThru -Wait
  Write-UpdateLog "Setup exited with code $($process.ExitCode)"
  $setupLog = Join-Path ([IO.Path]::GetTempPath()) 'trickster_setup.log'
  if ($process.ExitCode -ne 0) {
    try { Write-UpdateLog ("Setup log ends with: " + ((Get-Content -LiteralPath $setupLog -Tail 6) -join ' | ')) } catch {}
    Start-Sleep -Seconds 10
    Write-UpdateLog "Trying the installer once more"
    $process = Start-Process -FilePath $SetupPath -ArgumentList $setupArgs -PassThru -Wait
    Write-UpdateLog "Setup exited with code $($process.ExitCode)"
  }
  if ($process.ExitCode -ne 0) {
    try { Write-UpdateLog ("Setup log ends with: " + ((Get-Content -LiteralPath $setupLog -Tail 6) -join ' | ')) } catch {}
    # Quiet install keeps failing: open the normal installer window so the person
    # can see what's wrong and finish it themselves, instead of just giving up.
    Write-UpdateLog "Opening the installer window instead"
    $process = Start-Process -FilePath $SetupPath -ArgumentList @('/SUPPRESSMSGBOXES') -PassThru -Wait
    Write-UpdateLog "Visible setup exited with code $($process.ExitCode)"
    if ($process.ExitCode -ne 0) {
      throw "Installer exited with code $($process.ExitCode)"
    }
    # The visible installer offers "Open Trickster now" itself.
    Remove-Item -LiteralPath $SetupPath -Force -ErrorAction SilentlyContinue
    return
  }
  if (-not (Test-Path -LiteralPath $InstalledExe)) {
    throw "Updated application executable is missing"
  }
  Write-UpdateLog "Update installed successfully; restarting Trickster"
  Start-Process -FilePath $InstalledExe
  Remove-Item -LiteralPath $SetupPath -Force -ErrorAction SilentlyContinue
} catch {
  Write-UpdateLog "UPDATE FAILED: $($_.Exception.Message)"
  # Never leave the person with nothing: reopen the current Trickster and say what happened.
  try { if (Test-Path -LiteralPath $InstalledExe) { Start-Process -FilePath $InstalledExe } } catch {}
  try {
    Add-Type -AssemblyName System.Windows.Forms
    [void][System.Windows.Forms.MessageBox]::Show(
      "Trickster could not update itself this time:`n`n" + $_.Exception.Message +
      "`n`nTrickster has been reopened on your current version. Close it fully and try Update again, " +
      "or download the newest setup from the link Claude sent you.",
      "Trickster update")
  } catch {}
}
'''


def install(url, installed_exe, log=print):
    """Download setup, start a detached wait-for-exit helper, then exit app.

    Inno Setup starts only AFTER the current process is gone, preventing the
    'unable to automatically close all applications' update error.
    """
    if sys.platform != "win32":
        raise RuntimeError("In-app installation is supported only on Windows")
    installed_path = Path(installed_exe).resolve()
    if Path(sys.executable).resolve() != installed_path:
        raise RuntimeError("Please launch installed Trickster from its desktop shortcut")
    fd, path = tempfile.mkstemp(suffix=".exe", prefix="TricksterSetup_")
    os.close(fd)
    helper = None
    try:
        with urllib.request.urlopen(
            urllib.request.Request(url, headers={"User-Agent": "Trickster"}), timeout=60, context=_SSL
        ) as response, open(path, "wb") as out:
            shutil.copyfileobj(response, out)
        with open(path, "rb") as downloaded:
            if downloaded.read(2) != b"MZ":
                raise RuntimeError("Downloaded installer is not a Windows executable")
        helper_fd, helper = tempfile.mkstemp(suffix=".ps1", prefix="TricksterUpdateWait_")
        with os.fdopen(helper_fd, "w", encoding="utf-8-sig") as output:
            output.write(update_helper_script())
        log_path = str(Path(tempfile.gettempdir()) / "trickster_update.log")
        # Persist a diagnostic BEFORE starting PowerShell: previous versions
        # wrote their first log line only from the helper, so a startup error
        # left no file at all. Capture stderr (including script parameter errors)
        # in the same file for support.
        with open(log_path, "a", encoding="utf-8") as diagnostic:
            diagnostic.write(f"[update] {time.strftime('%Y-%m-%d %H:%M:%S')} "
                             f"launching helper for Trickster PID {os.getpid()}\n")
            diagnostic.write(f"[update] setup={path} helper={helper}\n")
        # CREATE_NO_WINDOW is sufficient; do not combine conflicting Windows
        # DETACHED_PROCESS / CREATE_NEW_PROCESS_GROUP creation flags.
        with open(log_path, "ab", buffering=0) as diagnostic:
            process = subprocess.Popen(
                [
                    "powershell.exe", "-NoProfile", "-NonInteractive",
                    "-ExecutionPolicy", "Bypass", "-File", helper,
                    "-ParentPid", str(os.getpid()),
                    "-SetupPath", path,
                    "-InstalledExe", str(installed_path),
                    "-LogPath", log_path,
                ],
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                env=clean_child_env(),
                close_fds=True,
                stdin=subprocess.DEVNULL,
                stdout=diagnostic,
                stderr=subprocess.STDOUT,
            )
        # Catch helpers that exit immediately before shutting down Trickster,
        # rather than silently closing the app and leaving the user on old build.
        time.sleep(0.35)
        if process.poll() is not None:
            raise RuntimeError(
                f"Update helper exited immediately (code {process.returncode}). "
                f"Read {log_path}"
            )
        log("[update] helper started; waiting for Trickster to exit")
        _mark_attempt()
        threading.Timer(1.0, os._exit, [0]).start()
    except Exception:
        try:
            os.unlink(path)
        except OSError:
            pass
        if helper:
            try:
                os.unlink(helper)
            except OSError:
                pass
        raise


def clean_child_env():
    """This process's environment minus the packaged app's own PyInstaller
    settings. Anything that ends up starting a new Trickster.exe must get
    this: inheriting those settings makes the new one look for its files in
    this one's temporary folder, which is deleted when this one exits, and it
    then fails with "Failed to load Python DLL ... python312.dll"."""
    env = {k: v for k, v in os.environ.items()
           if not (k.upper().startswith("_PYI") or k.upper().startswith("_MEI"))}
    env["PYINSTALLER_RESET_ENVIRONMENT"] = "1"
    return env


def installed_exe_path():
    return str(Path(os.environ.get("LOCALAPPDATA", "")) / "Programs" / "Trickster" / "Trickster.exe")


def _real_profiles(d: Path):
    try:
        return any(p.suffix == ".json" and not p.stem.endswith("_state") for p in d.iterdir())
    except OSError:
        return False


def migrate_old_data(profiles_dir: Path, log=print):
    """Copy an older Trickster's profiles (+ logins) here if this one has none."""
    profiles_dir = Path(profiles_dir)
    if _real_profiles(profiles_dir):
        return False
    home = Path.home()
    roots = [home / "Downloads", home / "Desktop", home / "Documents"]
    found = []
    for root in roots:
        if not root.exists():
            continue
        for depth_dir in [root] + [p for p in root.iterdir() if p.is_dir()][:200]:
            cand = depth_dir / "profiles"
            try:
                if cand.is_dir() and cand.resolve() != profiles_dir.resolve() and _real_profiles(cand):
                    found.append(cand)
            except OSError:
                continue
    if not found:
        return False
    best = max(found, key=lambda p: p.stat().st_mtime)
    log(f"[migrate] copying old profiles from {best}")
    profiles_dir.mkdir(parents=True, exist_ok=True)
    for item in best.iterdir():
        dest = profiles_dir / item.name
        try:
            if item.is_dir():
                shutil.copytree(item, dest, dirs_exist_ok=True)
            else:
                shutil.copy2(item, dest)
        except Exception as e:
            log(f"[migrate] skipped {item.name}: {e}")
    return True
