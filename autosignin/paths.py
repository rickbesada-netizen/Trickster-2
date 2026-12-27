"""Where Auto Sign-In keeps its data. configure() is called once by the host
app (Trickster) with its writable data folder."""

from __future__ import annotations

from pathlib import Path

_data_dir: Path | None = None


def configure(data_dir) -> None:
    global _data_dir
    _data_dir = Path(data_dir)
    _data_dir.mkdir(parents=True, exist_ok=True)


def _dir() -> Path:
    if _data_dir is None:
        # Fallback to a local folder if the host forgot to configure().
        d = Path.home() / ".trickster_autosignin"
        d.mkdir(parents=True, exist_ok=True)
        return d
    return _data_dir


def db_path() -> Path:
    return _dir() / "autosignin.db"


def key_path() -> Path:
    return _dir() / "autosignin.key"
