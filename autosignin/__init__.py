"""Auto Sign-In — embedded first-party session keeper for Trickster.

Keeps you signed in to websites *you own and control* (where you run the
login system / your own OAuth provider), so you skip the password on later
visits. It runs inside Trickster — no separate app, no server to host — and
stores everything in Trickster's own data folder.

It does NOT log in to third-party sites (Google, Instagram, TikTok, …) for
you and never stores passwords. Login always happens at the provider, and if
the provider wants a password or 2FA, Auto Sign-In stops and asks you to do it.

Call configure(data_dir) once at startup, then use the functions in api.py.
"""

from . import api, paths

__all__ = ["api", "paths", "configure"]


def configure(data_dir) -> None:
    paths.configure(data_dir)
