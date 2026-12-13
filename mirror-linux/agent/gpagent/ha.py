"""Talking to the paired Home Assistant: one place for its address, the display id and the two kinds of call.

The saved page address (setting `url`, the player with `?display=<id>`) says both where Home Assistant is and which display this
mirror is. Presence, the still-alive message, swipes and the button all reach Home Assistant from it, so they share these helpers
instead of each parsing the address and opening its own connection (Dec 11, 2026 review: there were two copies of each).
"""
from __future__ import annotations

import urllib.error
import urllib.parse
import urllib.request


def origin_of(url: str) -> str:
    """scheme://host:port of an address ('' when it has none, or does not parse)."""
    try:
        u = urllib.parse.urlsplit(url or "")
    except ValueError:
        return ""
    return f"{u.scheme}://{u.netloc}" if u.scheme and u.netloc else ""


def display_of(url: str) -> str | None:
    """The display id in the page address (?display=...), or None."""
    try:
        q = urllib.parse.parse_qs(urllib.parse.urlsplit(url or "").query)
    except ValueError:
        return None
    return (q.get("display") or [""])[0].strip() or None


def call(method: str, url: str, body: bytes | None, token: str) -> tuple[int, bytes]:
    """A call with the display's own login. Answers (status, body); an HTTP error is (code, b''). A network failure raises, so the
    caller can say what went wrong."""
    req = urllib.request.Request(url, data=body, method=method,
                                 headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:            # noqa: S310 - the paired Home Assistant's own address
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, b""


def post_webhook(url: str, body: bytes) -> str:
    """POST to one of Home Assistant's webhooks (no login: the webhook id is the secret). Answers 'HTTP <code>' or 'failed: <why>'
    for /status; never raises."""
    req = urllib.request.Request(url, data=body, method="POST", headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=4) as r:            # noqa: S310 - Home Assistant's own address
            return f"HTTP {r.status}"
    except urllib.error.HTTPError as e:
        return f"HTTP {e.code}"
    except Exception as e:                                             # noqa: BLE001 - a lost report must never stop the agent
        return "failed: " + type(e).__name__
