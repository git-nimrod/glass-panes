"""The Home Assistant address inside the saved page address, and moving the page when Home Assistant's address changes.

A router restart gave Home Assistant a new IP (Dec 15, 2026) and the mirror kept trying the one it was paired with. Home Assistant can
still reach the mirror, so it sends its new address (GET /page/address?origin=..., with the key). Only the scheme, host and port may
change: the path and query (which display this is) stay, so nobody can point the mirror at another page. The same rules as the Android
app's PageAddress.kt.
"""
from __future__ import annotations

import re
import ssl
import urllib.error
import urllib.parse
import urllib.request

from .pairing import _PLAYER

CANT_REACH_AFTER_S = 60          # the start-up screen names the address once loading has failed this long
_ORIGIN = re.compile(r"^(https?)://([A-Za-z0-9.\-]{1,253}|\[[0-9A-Fa-f:.]{2,45}\])(?::([0-9]{1,5}))?$", re.IGNORECASE)


def origin(url: str | None) -> str:
    """'http://192.0.2.5:8123' from a page address (the port only when written), or '' when there is none."""
    try:
        u = urllib.parse.urlsplit(url or "")
    except ValueError:
        return ""
    if u.scheme.lower() not in ("http", "https") or not u.hostname:
        return ""
    host = f"[{u.hostname}]" if ":" in u.hostname else u.hostname
    try:
        port = u.port
    except ValueError:
        return ""
    return f"{u.scheme.lower()}://{host}" + (f":{port}" if port else "")


def host_port(url: str | None) -> str:
    return origin(url).split("://", 1)[-1] if origin(url) else ""


def _norm(value: str) -> tuple[str, str, int] | None:
    o = origin(value)
    if not o:
        return None
    u = urllib.parse.urlsplit(o)
    return u.scheme, (u.hostname or "").lower(), u.port or (443 if u.scheme == "https" else 80)


def with_origin(saved: str, new_origin: str) -> tuple[str | None, str | None]:
    """The saved page address with `new_origin` in place of its scheme, host and port: (new address, None) or (None, reason)."""
    if not origin(saved):
        return None, "this mirror has no page address yet: pair it first"
    given = (new_origin or "").strip().rstrip("/")
    m = _ORIGIN.match(given)
    if not m:
        return None, "the address must be just http(s)://host:port"
    host = m.group(2).rstrip(".") if not m.group(2).startswith("[") else m.group(2)
    port = m.group(3) or ""
    if port and not 0 < int(port) < 65536:
        return None, "the port must be 1 to 65535"
    clean = m.group(1).lower() + "://" + host + (":" + port if port else "")
    if _norm(clean) == _norm(saved):
        return None, "the mirror already uses that address"
    u = urllib.parse.urlsplit(saved)
    nxt = clean + u.path + ("?" + u.query if u.query else "")
    if not _PLAYER.match(nxt):
        return None, "the new page address is not a Lemon Glass Panes player address"
    return nxt, None


def cant_reach_line(hp: str, seconds: int) -> str:
    """The start-up screen's line: "Can't reach Home Assistant at 192.0.2.5:8123 · 3 min"."""
    time = f"{seconds} s" if seconds < 120 else f"{seconds // 60} min"
    return ("Can't reach Home Assistant at " + hp if hp else "Can't reach Home Assistant") + " · " + time


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):          # noqa: ANN002, ANN003 - a redirect is an answer, not a place to go
        return None


def probe(url: str) -> str | None:
    """Load the player page once (a few KB, no login: the login is never in the address): None when Home Assistant answered 200,
    else a short reason. Only whether the address answers is checked, so an https certificate is not judged here (Chromium does)."""
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE                        # nothing secret is sent; this only asks "is anyone there"
    opener = urllib.request.build_opener(_NoRedirect, urllib.request.HTTPSHandler(context=ctx))
    try:
        with opener.open(urllib.request.Request(url, method="GET"), timeout=3) as r:      # noqa: S310 - the paired Home Assistant
            return None if r.status == 200 else f"it answered {r.status}"
    except urllib.error.HTTPError as e:
        return f"it answered {e.code}"
    except Exception as e:                                 # noqa: BLE001 - any failure is the answer
        return type(e).__name__
