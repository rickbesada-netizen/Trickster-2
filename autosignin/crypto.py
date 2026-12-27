"""Encrypt tokens at rest and hash refresh tokens for reuse detection. The
encryption key lives in a file in Trickster's data folder (created once)."""

from __future__ import annotations

import hashlib
import hmac

from cryptography.fernet import Fernet

from . import paths

_fernet: Fernet | None = None
_key_bytes: bytes | None = None


def _load() -> Fernet:
    global _fernet, _key_bytes
    if _fernet is not None:
        return _fernet
    kp = paths.key_path()
    if kp.exists():
        _key_bytes = kp.read_bytes().strip()
    else:
        _key_bytes = Fernet.generate_key()
        kp.write_bytes(_key_bytes)
        try:
            kp.chmod(0o600)
        except OSError:
            pass
    _fernet = Fernet(_key_bytes)
    return _fernet


def encrypt(plaintext: str | None) -> str | None:
    if plaintext is None:
        return None
    return _load().encrypt(plaintext.encode()).decode()


def decrypt(token: str | None) -> str | None:
    if token is None:
        return None
    return _load().decrypt(token.encode()).decode()


def hash_token(token: str) -> str:
    _load()
    return hmac.new(_key_bytes, token.encode(), hashlib.sha256).hexdigest()
