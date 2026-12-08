"""Back up and restore a browser profile (its settings and its saved logins)."""
import json
import time
import zipfile
from pathlib import Path

# Big, rebuildable folders that do not need to be backed up.
SKIP_DIRS = {"cache", "code cache", "gpucache", "grshadercache", "shadercache", "dawncache",
             "component_crx_cache", "crashpad", "service worker", "media cache", "optimizationguidemodelstore"}


def _skip(rel_parts):
    return any(part.lower() in SKIP_DIRS for part in rel_parts)


def make_backup(profile_file, profiles_dir, user_data_root, dest_dir, now=None):
    """Zips profiles/<file> and user_data/<profile_id>. Returns the path of the zip."""
    profiles_dir, user_data_root, dest_dir = Path(profiles_dir), Path(user_data_root), Path(dest_dir)
    path = profiles_dir / profile_file
    if not path.exists():
        raise ValueError("That profile no longer exists.")
    data = json.loads(path.read_text())
    profile_id = data.get("profile_id", path.stem)
    ud = user_data_root / profile_id
    dest_dir.mkdir(parents=True, exist_ok=True)
    stamp = time.strftime("%Y-%m-%d %H%M", time.localtime(now))
    out = dest_dir / f"{path.stem} backup {stamp}.zip"
    skipped = 0
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("trickster-backup.json", json.dumps({"profile_file": path.name, "profile_id": profile_id, "version": 1}))
        z.write(path, f"profile/{path.name}")
        if ud.exists():
            for f in ud.rglob("*"):
                if not f.is_file():
                    continue
                rel = f.relative_to(ud)
                if _skip(rel.parts[:-1]):
                    continue
                try:
                    z.write(f, f"user_data/{rel.as_posix()}")
                except OSError:   # a file Chromium has locked (profile is open)
                    skipped += 1
    if skipped:
        out.unlink()
        raise ValueError("Close this profile first, then back it up. Some of its files are still in use.")
    return out


def restore_backup(zip_path, profiles_dir, user_data_root, overwrite=False):
    """Restores a backup made by make_backup. Returns the profile file name."""
    profiles_dir, user_data_root = Path(profiles_dir), Path(user_data_root)
    with zipfile.ZipFile(zip_path) as z:
        try:
            meta = json.loads(z.read("trickster-backup.json"))
        except KeyError:
            raise ValueError("That file isn't a Trickster backup.")
        profile_file, profile_id = meta["profile_file"], meta["profile_id"]
        if "/" in profile_file or "\\" in profile_file or ".." in profile_file or "/" in profile_id or ".." in profile_id:
            raise ValueError("That backup has an unsafe name.")
        target = profiles_dir / profile_file
        if target.exists() and not overwrite:
            raise FileExistsError(profile_file)
        base = (user_data_root / profile_id).resolve()
        for info in z.infolist():
            name = info.filename
            if name == "trickster-backup.json" or info.is_dir():
                continue
            if name == f"profile/{profile_file}":
                profiles_dir.mkdir(parents=True, exist_ok=True)
                target.write_bytes(z.read(info))
            elif name.startswith("user_data/"):
                dest = (base / name[len("user_data/"):]).resolve()
                if base not in dest.parents:          # zip-slip guard
                    raise ValueError("That backup contains an unsafe file path.")
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(z.read(info))
    return profile_file
