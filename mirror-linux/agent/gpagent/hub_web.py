"""The hub's web side: what the control server (server.py) answers on a mirror set up without Home Assistant.

- /hub/                      the page a phone or computer opens: sign in with the code on the mirror, then the builder
- /hub/state /login /code    who this mirror answers to, signing in, and asking the mirror to show a sign-in code
- /glass_panes/...           the player, the builder and the shipped panes: the integration's own files, at Home Assistant's addresses
- /api/glass_panes/...       what the player page reads (panes, bindings, this display), in the integration's own answers
- /api/states/<id>           one state, as Home Assistant answers it
- /api/file_upload           a picture or video from the builder (hub_media.py); /api/glass_panes/media/<id> serves one
- /api/websocket             the live connection (hub_ws.py)

Who may call is decided here, not by the control key: the files are public (layouts and code only, as on Home Assistant), and
everything else needs a login in `Authorization: Bearer ...` (hub.py). A page on another site can't use someone's login: a browser
does not attach that header by itself, and access.py refuses a request whose Origin is not this mirror's own address.
"""
from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any
from urllib.parse import unquote

from . import hub_ws
from .hub import DISPLAY_ID, MIRROR, PERSON, HubError

STATIC_FOLDERS = ("player", "panes", "schema", "panel")
TYPES = {".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".mjs": "text/javascript; charset=utf-8",
         ".css": "text/css; charset=utf-8", ".json": "application/json", ".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg",
         ".gif": "image/gif", ".webp": "image/webp", ".svg": "image/svg+xml", ".woff": "font/woff", ".woff2": "font/woff2",
         ".ttf": "font/ttf", ".ico": "image/x-icon", ".txt": "text/plain; charset=utf-8"}
MAX_BODY = 4 * 1024 * 1024
_PAGE_FILE = re.compile(r"^[a-z0-9][a-z0-9.\-]{0,60}\.(html|js|css|png|svg|json)$")
_ICON_NAME = re.compile(r"^[a-z0-9-]{1,64}$")
_RANGE = re.compile(r"^bytes=(\d{0,18})-(\d{0,18})$")


def is_hub_path(path: str) -> bool:
    return path == "/hub" or path.startswith(("/hub/", "/glass_panes/", "/api/"))


def _reply(h: Any, code: int, body: bytes, ctype: str, cache: str = "no-store", extra: dict[str, str] | None = None) -> None:
    h.send_response(code)
    h.send_header("Content-Type", ctype)
    h.send_header("Cache-Control", cache)
    h.send_header("X-Content-Type-Options", "nosniff")
    h.send_header("Referrer-Policy", "no-referrer")
    for k, v in (extra or {}).items():
        h.send_header(k, v)
    h.send_header("Content-Length", str(len(body)))
    h.send_header("Connection", "close")
    h.end_headers()
    if h.command != "HEAD":
        h.wfile.write(body)


def _json(h: Any, code: int, data: Any) -> None:
    _reply(h, code, json.dumps(data, separators=(",", ":"), default=str).encode(), "application/json")


def _message(h: Any, code: int, text: str) -> None:
    _json(h, code, {"message": text})


def _file(h: Any, root: Path, relative: str) -> None:
    """One file from under `root`, never anything outside it. `no-cache`: the browser asks each time whether it changed."""
    target = (root / relative).resolve()
    base = root.resolve()
    if (base != target and base not in target.parents) or not target.is_file() or target.suffix.lower() not in TYPES:
        return _message(h, 404, "Not found")
    stamp = f'"{int(target.stat().st_mtime)}-{target.stat().st_size}"'
    if h.headers.get("If-None-Match") == stamp:
        return _reply(h, 304, b"", TYPES[target.suffix.lower()], "no-cache", {"ETag": stamp})
    _reply(h, 200, target.read_bytes(), TYPES[target.suffix.lower()], "no-cache", {"ETag": stamp})


def _login(h: Any) -> str:
    value = h.headers.get("Authorization", "")
    return value[7:].strip() if value[:7].lower() == "bearer " else ""


def _body(h: Any) -> Any:
    """The JSON body of a POST, or None when there is none, it is too big or it is not JSON."""
    try:
        length = int(h.headers.get("Content-Length", "0"))
    except ValueError:
        return None
    if not 0 < length <= MAX_BODY:
        return None
    try:
        return json.loads(h.rfile.read(length))
    except ValueError:
        return None


def handle(h: Any, method: str, path: str, args: dict[str, str]) -> None:
    """Answer one request for a hub address. `h` is the control server's request handler; its agent has the hub (or None)."""
    a = h.agent
    hub = a.hub
    if hub is None:
        return _message(h, 404, "This mirror's kiosk was installed without the parts that run it without Home Assistant")
    if path == "/hub":
        return _reply(h, 302, b"", "text/plain", extra={"Location": "/hub/"})
    if path.startswith("/hub/"):
        return _hub(h, method, path[5:], args)
    if path.startswith("/glass_panes/"):
        if method != "GET":
            return _message(h, 405, "Only GET")
        return _static(h, unquote(path[len("/glass_panes/"):]), args)
    return _api(h, method, path[len("/api/"):], args)


def _static(h: Any, rest: str, args: dict[str, str]) -> None:
    hub = h.agent.hub
    if rest == "icons":
        names = [n for n in args.get("names", "").split(",") if _ICON_NAME.match(n)][:200]
        return _json(h, 200, h.agent.hub_icons().paths(names) if names else {})
    folder, _, name = rest.partition("/")
    if folder not in STATIC_FOLDERS or not name:
        return _message(h, 404, "Not found")
    _file(h, hub.shared.folder / folder, name)


def _hub(h: Any, method: str, rest: str, args: dict[str, str]) -> None:
    a = h.agent
    hub = a.hub
    if rest == "state" and method == "GET":
        role = hub.role_of(_login(h))
        return _json(h, 200, {"ok": True, "mode": a.hub_mode(), "name": hub.display["name"], "version": a.status_version(),
                              "signed_in": role == PERSON, "address": a.address_now()})
    if rest == "login" and method == "POST":
        body = _body(h)
        code, answer = a.hub_sign_in((body or {}).get("code", "") if isinstance(body, dict) else "",
                                     (body or {}).get("name", "") if isinstance(body, dict) else "")
        return _json(h, code, answer)
    if rest == "code" and method == "POST":
        code, answer = a.hub_show_code()
        return _json(h, code, answer)
    if rest == "logout" and method == "POST":
        hub.forget_login(_login(h))
        return _json(h, 200, {"ok": True})
    if method != "GET":
        return _message(h, 405, "Not allowed")
    pages = a.hub_pages()
    name = rest or "index.html"
    if pages is None or not _PAGE_FILE.match(name):
        return _message(h, 404, "Not found")
    _file(h, pages, name)


def _api(h: Any, method: str, rest: str, args: dict[str, str]) -> None:
    a = h.agent
    hub = a.hub
    role = hub.role_of(_login(h))
    if rest == "websocket" and method == "GET":
        return _websocket(h)              # its login comes in the first message, as with Home Assistant
    parts = [unquote(p) for p in rest.split("/")]
    if len(parts) == 3 and parts[:2] == ["glass_panes", "media"] and method == "GET" and hub.media is not None:
        # an uploaded picture or video: a login, or the expiring signed address the mirror gave out (an <img> sends no login)
        if role is None and not hub.media.signed(parts[2], args.get("expires"), args.get("sig")):
            return _message(h, 401, "Unauthorized")
        found = hub.media.path(parts[2])
        return _stream(h, *found) if found else _message(h, 404, "There is no such upload")
    if role is None:
        return _message(h, 401, "Unauthorized")
    if rest == "file_upload" and method == "POST":           # Home Assistant's own upload address, which the builder already uses
        return _upload(h, role)
    if parts[0] == "states" and len(parts) == 2 and method == "GET":
        with hub.lock:
            state = hub.states.get(parts[1])
        return _json(h, 200, state) if state else _message(h, 404, "Entity not found.")
    if parts[0] == "calendars" and len(parts) == 2 and method == "GET":          # Home Assistant's own calendar address
        try:
            events = hub.sources.events(parts[1], args.get("start"), args.get("end")) if hub.sources else None
        except HubError as e:
            return _message(h, 400, str(e))
        return _json(h, 200, events) if events is not None else _message(h, 404, "Entity not found.")
    if parts[0] != "glass_panes":
        return _message(h, 404, "Not available on a mirror without Home Assistant")
    parts = parts[1:]
    if method == "GET":
        if parts == ["bindings"]:
            with hub.lock:
                return _json(h, 200, hub.bindings)
        if len(parts) == 2 and parts[0] == "panes":
            found = hub.get_pane(parts[1])
            return _json(h, 200, found[0]) if found else _message(h, 404, "There is no such pane")
        if parts == ["displays"]:
            return _json(h, 200, {"displays": [hub.public_display()]})
        if len(parts) == 2 and parts[0] == "displays":
            return _json(h, 200, hub.public_display()) if parts[1] == DISPLAY_ID else _message(h, 404, "There is no such display")
        if parts == ["forecast"]:
            try:
                found = hub.sources.forecast(args.get("entity_id"), args.get("type", "daily")) if hub.sources else None
            except HubError as e:
                return _message(h, 400, str(e))
            return _json(h, 200, {"service_response": {args.get("entity_id"): {"forecast": found}}}) if found is not None else _message(h, 404, "Entity not found.")
        if parts == ["todo"]:
            found = hub.lists.items(args.get("entity_id"), args.get("status") or None) if hub.lists else None
            return _json(h, 200, {"service_response": {args.get("entity_id"): {"items": found}}}) if found is not None else _message(h, 404, "Entity not found.")
        if parts == ["feed"]:
            try:
                return _json(h, 200, hub.widget_feed(args.get("pane", ""), args.get("widget", "")))
            except HubError as e:
                return _message(h, 404, str(e))
        if parts == ["media"]:
            return _json(h, 200, {"media": hub.media.list() if hub.media else []})
        if parts == ["slideshow"]:
            return _json(h, 200, hub.media.slideshow(args.get("name")) if hub.media else {"items": [], "count": 0, "problem": "folder_not_found"})
        return _message(h, 404, "Not available on a mirror without Home Assistant yet")
    if method == "POST" and len(parts) == 3 and parts[0] == "displays" and parts[2] in ("pane", "gesture"):
        if parts[1] != DISPLAY_ID:
            return _message(h, 404, "There is no such display")
        body = _body(h)
        if not isinstance(body, dict):
            return _message(h, 400, "The body must be JSON")
        if parts[2] == "gesture":                  # nothing listens for gestures here yet; accepted so the kiosk does not log a failure
            return _json(h, 200, {"display": DISPLAY_ID, "gesture": body.get("gesture")})
        problem = hub.show_pane(body.get("pane"))
        return _message(h, 404, problem) if problem else _json(h, 200, {"display": DISPLAY_ID, "pane": body.get("pane")})
    _message(h, 404, "Not available on a mirror without Home Assistant yet")


def _upload(h: Any, role: str) -> None:
    hub = h.agent.hub
    if role != PERSON or hub.media is None:
        return _message(h, 403, "Only someone signed in to this mirror can upload")
    kind, _, rest = h.headers.get("Content-Type", "").partition(";")
    boundary = next((part.strip()[9:].strip('"') for part in rest.split(";") if part.strip().lower().startswith("boundary=")), "")
    try:
        length = int(h.headers.get("Content-Length", "-1"))
    except ValueError:
        length = -1
    if kind.strip().lower() != "multipart/form-data" or not 0 < len(boundary) <= 100 or length < 0:
        return _message(h, 400, "That is not a file upload")
    try:
        return _json(h, 200, {"file_id": hub.media.receive(h.rfile, length, boundary.encode("ascii", "replace"))})
    except HubError as e:
        return _message(h, 413 if e.code == "too_big" else 503 if e.code == "busy" else 400, str(e))
    except OSError:
        return _message(h, 500, "The mirror could not keep that file")


def _stream(h: Any, target: Path, ctype: str) -> None:
    """A picture or video, a piece at a time (a video is never read whole into memory). One byte range is honoured: a browser
    asks for a video in ranges, and will not seek or loop some of them without."""
    size = target.stat().st_size
    start, end = 0, size - 1
    asked = _RANGE.match(h.headers.get("Range", ""))
    if asked and (asked.group(1) or asked.group(2)):
        if asked.group(1):
            start = int(asked.group(1))
            end = min(int(asked.group(2)), size - 1) if asked.group(2) else size - 1
        else:
            start = max(0, size - int(asked.group(2)))
        if start > end or start >= size:
            h.send_response(416)
            h.send_header("Content-Range", f"bytes */{size}")
            h.send_header("Content-Length", "0")
            h.send_header("Connection", "close")
            h.end_headers()
            return
    else:
        asked = None
    h.send_response(206 if asked else 200)
    h.send_header("Content-Type", ctype)
    h.send_header("Cache-Control", "private, max-age=3600")
    h.send_header("X-Content-Type-Options", "nosniff")
    h.send_header("Referrer-Policy", "no-referrer")
    h.send_header("Accept-Ranges", "bytes")
    if asked:
        h.send_header("Content-Range", f"bytes {start}-{end}/{size}")
    h.send_header("Content-Length", str(end - start + 1))
    h.send_header("Connection", "close")
    h.end_headers()
    if h.command == "HEAD":
        return
    left = end - start + 1
    with target.open("rb") as f:
        f.seek(start)
        while left > 0:
            piece = f.read(min(262144, left))
            if not piece:
                break
            try:
                h.wfile.write(piece)
            except OSError:
                return                    # the browser went away (it does, for a video it only wanted the start of)
            left -= len(piece)


def _websocket(h: Any) -> None:
    key = h.headers.get("Sec-WebSocket-Key", "")
    if h.headers.get("Upgrade", "").lower() != "websocket" or not key or h.headers.get("Sec-WebSocket-Version") != "13":
        return _message(h, 400, "This address is a websocket")
    h.send_response(101, "Switching Protocols")
    h.send_header("Upgrade", "websocket")
    h.send_header("Connection", "Upgrade")
    h.send_header("Sec-WebSocket-Accept", hub_ws.accept_key(key))
    h.end_headers()
    h.close_connection = True
    hub_ws.serve(h.agent.hub, h.rfile, h.wfile, h.agent.hub_service)


__all__ = ["handle", "is_hub_path", "MIRROR", "PERSON"]
