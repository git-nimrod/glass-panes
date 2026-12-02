"""Pairing rules, ported line for line from the Android app's PairLogic.kt.

A mirror that is not set up shows a six-digit code. Home Assistant sends the code with the page address, the login and the control key
(GET /pair). The code is the only credential: compared in constant time, five wrong tries lock pairing for a minute and change the code,
and a right code is used once.
"""
from __future__ import annotations

import hmac
import re
import secrets
import threading
from typing import Callable

OK, WRONG, LOCKED = "ok", "wrong", "locked"

_PLAYER = re.compile(r"^https?://[A-Za-z0-9.\-\[\]:]+/glass_panes/player/index\.html\?[A-Za-z0-9_=&%.\-]{1,300}$")
_TOKEN = re.compile(r"^[A-Za-z0-9._\-]{20,4096}$")
_KEY = re.compile(r"^[A-Za-z0-9._~\-]{16,128}$")


def random_code() -> str:
    return f"{secrets.randbelow(1_000_000):06d}"


def digits_only(text: str) -> str:
    """'482 913', '482-913' and '482913' are the same code."""
    return "".join(c for c in text if c.isdigit())


def pretty(code: str) -> str:
    return code[:3] + " " + code[3:] if len(code) == 6 else code


def payload_problem(url: str, token: str, key: str) -> str | None:
    """None when what Home Assistant sent is acceptable, otherwise a short reason."""
    if not _PLAYER.match(url):
        return "the page address is not a Lemon Glass Panes player address"
    if not _TOKEN.match(token):
        return "the login is not in the expected form"
    if not _KEY.match(key):
        return "the control key is not in the expected form"
    return None


class Pairing:
    def __init__(self, new_code: Callable[[], str] = random_code, max_tries: int = 5, lock_ms: int = 60_000):
        self._new_code = new_code
        self._max_tries = max_tries
        self._lock_ms = lock_ms
        self._mutex = threading.Lock()
        self.code = new_code()
        self._failures = 0
        self._locked_until = 0

    def check(self, given: str, now_ms: int, consume: bool = True) -> str:
        with self._mutex:
            if now_ms < self._locked_until:
                return LOCKED
            if hmac.compare_digest(self.code.encode(), digits_only(given).encode()):
                self._failures = 0
                if consume:
                    self.code = self._new_code()
                return OK
            self._failures += 1
            if self._failures >= self._max_tries:
                self._failures = 0
                self._locked_until = now_ms + self._lock_ms
                self.code = self._new_code()          # whoever was guessing starts again from nothing
            return WRONG

    def locked(self, now_ms: int) -> bool:
        with self._mutex:
            return now_ms < self._locked_until
