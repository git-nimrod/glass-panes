"""Who may call the control server: the Android app's rules (Origins.kt, PairLogic.kt, ControlService.kt), in one place so they are
tested without a network.

- Host: the name the caller used must be an IP address, localhost, a .local name or a home-network name (one word, or ending in
  .lan, .home, .home.arpa, .internal, .localdomain). A web page that points its own name at the mirror (DNS rebinding) sends its own
  name here and is refused.
- Origin: a request from a web page must come from the paired player's site, or from this agent's own screens (127.0.0.1:8099).
  "null" is refused on the mirror itself.
- Not paired yet (no key): other devices may only pair it and read its status.
- Key: other devices need it, in the X-Glass-Panes-Key header (or ?key= from older integrations). On the mirror itself only the player's own page and a few harmless calls skip it.
"""
from __future__ import annotations

import hmac
import ipaddress

OPEN_BEFORE_PAIRING = frozenset({"/pair", "/status", "/"})
# Calls the page on the mirror may make without the key even when it sends no Origin (an older player calls some with mode no-cors).
OPEN_ON_THE_MIRROR = frozenset({"/alive", "/status", "/sign", "/light", "/video/stop"})
# This agent's own screens (the pairing and start-up pages Chromium shows from 127.0.0.1:8099).
OWN_SCREENS = frozenset({"/start", "/setup/state", "/boot/state", "/boot/tree.png"})
KEY_HEADER = "X-Glass-Panes-Key"        # the control key (and, on /pair, the new key); integration 1.4 on
TOKEN_HEADER = "X-Glass-Panes-Token"    # the display's login on /pair
HOME_SUFFIXES = (".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain")


def host_name(host_header: str) -> str:
    """The name from a Host header, lower case, without the port or the brackets of an IPv6 address."""
    h = (host_header or "").strip().lower()
    if h.startswith("["):
        return h[1:h.find("]")] if "]" in h else ""
    if h.count(":") == 1:
        h = h.split(":", 1)[0]
    return h.rstrip(".")


def host_ok(host_header: str) -> bool:
    """An empty Host (HTTP/1.0, some scripts) is fine: a browser always sends one."""
    if not (host_header or "").strip():
        return True
    name = host_name(host_header)
    if not name:
        return False
    try:
        ipaddress.ip_address(name)
        return True
    except ValueError:
        pass
    if name == "localhost" or "." not in name:
        return True
    return name.endswith(HOME_SUFFIXES)


def own_origin(origin: str) -> bool:
    return origin in ("http://127.0.0.1:8099", "http://localhost:8099")


def origin_ok(origin: str, page_origin: str, local: bool) -> bool:
    if not origin:
        return True
    if page_origin and origin == page_origin:
        return True
    if local:
        return own_origin(origin)
    return origin == "null"


def same_site(origin: str, host_header: str) -> bool:
    """The page that sent the request was served by this mirror itself, under the name the request used."""
    return bool(origin) and bool(host_header.strip()) and origin.lower() == "http://" + host_header.strip().lower()


def refuse_hub(*, host: str, origin: str, local: bool) -> tuple[int, str] | None:
    """The hub's addresses (/hub, /glass_panes/, /api/: hub_web.py). They don't use the control key: the files are public and the
    rest asks for a login. The Host rule is the same, and a web page may call only when this mirror served it (or, on the mirror
    itself, when it is one of the agent's own screens), so no other site can act with a signed-in browser."""
    if not host_ok(host):
        return 403, "not allowed from this address name"
    if origin and not (same_site(origin, host) or (local and own_origin(origin))):
        return 403, "not allowed from this web page"
    return None


def local_needs_key(path: str, origin: str, page_origin: str) -> bool:
    if origin and origin == page_origin:
        return False
    if path in OPEN_ON_THE_MIRROR or path in OWN_SCREENS or path.startswith("/brightness/"):
        return False
    return True


def given_key(args: dict[str, str], headers) -> str:
    """The key from the header, else from ?key= (integrations before the header; accepted for now, to be dropped in a later release)."""
    return (headers.get(KEY_HEADER) or "").strip() or args.get("key", "")


def pair_args(args: dict[str, str], headers) -> dict[str, str]:
    """/pair's token and new key from the headers when sent there (they stay out of the address), else from the query."""
    out = dict(args)
    for name, header in (("token", TOKEN_HEADER), ("key", KEY_HEADER)):
        value = (headers.get(header) or "").strip()
        if value:
            out[name] = value
    return out


def refuse(path: str, *, host: str, origin: str, page_origin: str, local: bool, want_key: str, key: str) -> tuple[int, str] | None:
    """None when the call may go on; otherwise (status, error)."""
    if not host_ok(host):
        return 403, "not allowed from this address name"
    if not origin_ok(origin, page_origin, local):
        return 403, "not allowed from this web page"
    if want_key:
        if path == "/pair":
            return None
        if hmac.compare_digest(want_key.encode(), key.encode()):
            return None
        if local and not local_needs_key(path, origin, page_origin):
            return None
        return 403, "bad key"
    if not local and path not in OPEN_BEFORE_PAIRING:
        return 403, "this mirror is not paired yet: pair it from Home Assistant first"
    return None
