"""The hub's live connection: a websocket at /api/websocket that speaks the small part of Home Assistant's websocket API the player
page and the builder use, so both run unchanged on a mirror without Home Assistant.

What it answers: the login (auth_required, auth, auth_ok / auth_invalid), ping, subscribe_entities (whole states in the short
form Home Assistant sends: s, a, c, lc, lu), unsubscribe_events, call_service for the pane selector, and the builder's
glass_panes/... commands (hub.py). Anything else gets an error answer, never silence, so a widget shows "not available" at once.

The mirror's own page may read and follow; only a person's login may change things.
RFC 6455 by hand (the agent has no dependencies): text frames, ping/pong, close; a frame from a browser is always masked.
"""
from __future__ import annotations

import base64
import hashlib
import json
import struct
import threading
from typing import Any, BinaryIO, Callable

from .hub import MIRROR, PERSON, SELECT_ID, Hub, HubError

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
MAX_MESSAGE = 4 * 1024 * 1024           # a pane is a few hundred KB at most
PREFIX = "glass_panes/"
# what the mirror's own page may ask for (it only reads); a person's login may ask for everything
MIRROR_MAY = frozenset({"panes/list", "panes/get", "displays/list", "bindings/get", "widgets/list", "groups/list"})


def accept_key(key: str) -> str:
    return base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()


def encode_frame(opcode: int, payload: bytes) -> bytes:
    head = bytes([0x80 | opcode])
    n = len(payload)
    if n < 126:
        head += bytes([n])
    elif n < 65536:
        head += bytes([126]) + struct.pack(">H", n)
    else:
        head += bytes([127]) + struct.pack(">Q", n)
    return head + payload


def _exactly(stream: BinaryIO, n: int) -> bytes:
    data = b""
    while len(data) < n:
        chunk = stream.read(n - len(data))
        if not chunk:
            raise ConnectionError("closed")
        data += chunk
    return data


def read_frame(stream: BinaryIO) -> tuple[bool, int, bytes]:
    """(final, opcode, payload). Raises ConnectionError when the other side is gone or sends something a browser never would."""
    b1, b2 = _exactly(stream, 2)
    n = b2 & 0x7F
    if n == 126:
        n = struct.unpack(">H", _exactly(stream, 2))[0]
    elif n == 127:
        n = struct.unpack(">Q", _exactly(stream, 8))[0]
    if n > MAX_MESSAGE:
        raise ConnectionError("too big")
    if not b2 & 0x80:
        raise ConnectionError("not masked")
    mask = _exactly(stream, 4)
    data = _exactly(stream, n)
    # unmask 4 bytes at a time through one big integer: fast enough for a pane in plain Python
    full = mask * (n // 4 + 1)
    payload = (int.from_bytes(data, "big") ^ int.from_bytes(full[:n], "big")).to_bytes(n, "big") if n else b""
    return bool(b1 & 0x80), b1 & 0x0F, payload


def short_state(state: dict[str, Any]) -> dict[str, Any]:
    """A state the way Home Assistant's subscribe_entities sends it."""
    out = {"s": state["state"], "a": state["attributes"], "c": state["context"]["id"], "lc": state["lc"]}
    if state["lu"] != state["lc"]:
        out["lu"] = state["lu"]
    return out


class _Answered(Exception):
    """Raised by a command that already sent its own answer (subscribe_entities: the answer, then the first states)."""


class Session:
    """One connection, after the handshake. `send` writes one JSON message (safe from any thread)."""

    def __init__(self, hub: Hub, send: Callable[[dict[str, Any]], None], services: Callable[[str, str, dict[str, Any]], str | None] | None = None):
        self.hub = hub
        self.send = send
        self.services = services
        self.role: str | None = None
        self._subs: dict[int, Callable[[], None]] = {}

    def start(self) -> None:
        self.send({"type": "auth_required", "ha_version": "glass-panes-hub"})

    def close(self) -> None:
        for stop in list(self._subs.values()):
            stop()
        self._subs.clear()

    def handle(self, msg: Any) -> bool:
        """One message from the page. False = close the connection."""
        if not isinstance(msg, dict):
            return False
        if self.role is None:
            role = self.hub.role_of(msg.get("access_token")) if msg.get("type") == "auth" else None
            if role is None:
                self.send({"type": "auth_invalid", "message": "That sign-in is not known to this mirror"})
                return False
            self.role = role
            self.send({"type": "auth_ok", "ha_version": "glass-panes-hub"})
            return True
        ident, kind = msg.get("id"), msg.get("type")
        if not isinstance(ident, int) or isinstance(ident, bool) or not isinstance(kind, str):
            return False
        if kind == "ping":
            self.send({"id": ident, "type": "pong"})
            return True
        try:
            self._result(ident, self._answer(ident, kind, msg))
        except _Answered:
            pass
        except HubError as err:
            self.send({"id": ident, "type": "result", "success": False, "error": {"code": err.code, "message": str(err)}})
        return True

    def _result(self, ident: int, result: Any) -> None:
        self.send({"id": ident, "type": "result", "success": True, "result": result})

    def _answer(self, ident: int, kind: str, msg: dict[str, Any]) -> Any:
        if kind == "subscribe_entities":
            return self._subscribe(ident, msg.get("entity_ids"))
        if kind == "unsubscribe_events":
            stop = self._subs.pop(msg.get("subscription"), None)  # type: ignore[arg-type]
            if stop:
                stop()
            return None
        if kind == "get_states":
            with self.hub.lock:
                return list(self.hub.states.values())
        if kind == "call_service":
            return self._service(msg)
        if kind == "weather/subscribe_forecast":             # Home Assistant's own forecast call: one answer, then the list as an event
            found = self.hub.sources.forecast(msg.get("entity_id"), msg.get("forecast_type")) if self.hub.sources else None
            if found is None:
                raise HubError("invalid_entity_id", "There is no such weather here")
            self._result(ident, None)
            self.send({"id": ident, "type": "event", "event": {"type": msg.get("forecast_type"), "forecast": found}})
            raise _Answered
        if kind == "todo/item/list":                         # Home Assistant's own call for a to-do list's items
            found = self.hub.lists.items(msg.get("entity_id")) if self.hub.lists else None
            if found is None:
                raise HubError("not_found", "There is no such list here")
            return {"items": found}
        if kind.startswith(PREFIX):
            name = kind[len(PREFIX):]
            if self.role != PERSON and name not in MIRROR_MAY:
                raise HubError("unauthorized", "Only someone signed in to this mirror can change that")
            return self.hub.command(name, msg)
        raise HubError("unknown_command", "Not available on a mirror without Home Assistant")

    def _subscribe(self, ident: int, wanted: Any) -> None:
        ids = set(wanted) if isinstance(wanted, list) and all(isinstance(i, str) for i in wanted) else None
        if ident in self._subs:
            raise HubError("id_reuse", "That id is already in use")

        def changed(entity_id: str, state: dict[str, Any] | None) -> None:
            if ids is not None and entity_id not in ids:
                return
            self.send({"id": ident, "type": "event", "event": {"a": {entity_id: short_state(state)}} if state else {"r": [entity_id]}})

        # the answer and the first states go out before any change can, and no change is missed in between
        with self.hub.lock:
            now = {i: short_state(s) for i, s in self.hub.states.items() if ids is None or i in ids}
            self._result(ident, None)
            self.send({"id": ident, "type": "event", "event": {"a": now}})
            self._subs[ident] = self.hub.on_change(changed)
        raise _Answered

    def _service(self, msg: dict[str, Any]) -> Any:
        if self.role != PERSON:
            raise HubError("unauthorized", "Only someone signed in to this mirror can change that")
        domain, service = msg.get("domain"), msg.get("service")
        data = {**(msg.get("service_data") or {}), **(msg.get("target") or {})} if isinstance(msg.get("service_data") or {}, dict) else {}
        entity = data.get("entity_id")
        entity = entity[0] if isinstance(entity, list) and len(entity) == 1 else entity
        if (domain, service) == ("weather", "get_forecasts") and msg.get("return_response"):      # reading only, like the entities themselves
            found = self.hub.sources.forecast(entity, data.get("type")) if self.hub.sources else None
            if found is None:
                raise HubError("invalid_entity_id", "There is no such weather here")
            return {"context": None, "response": {entity: {"forecast": found}}}
        if (domain, service) == ("select", "select_option") and entity == SELECT_ID:
            problem = self.hub.show_pane(data.get("option"))
            if problem:
                raise HubError("invalid", problem)
            return {"context": None}
        if entity is not None:
            data["entity_id"] = entity
        problem = self.services(str(domain), str(service), data) if self.services else "not available"
        if problem:
            raise HubError("unknown_service", problem)
        return {"context": None}


def serve(hub: Hub, rfile: BinaryIO, wfile: BinaryIO, services: Callable[[str, str, dict[str, Any]], str | None] | None = None) -> None:
    """Run one connection until it closes. The HTTP side has already sent the 101 answer."""
    write_lock = threading.Lock()
    alive = [True]

    def raw(opcode: int, payload: bytes) -> None:
        with write_lock:
            if not alive[0]:
                return
            try:
                wfile.write(encode_frame(opcode, payload))
                wfile.flush()
            except OSError:
                alive[0] = False

    session = Session(hub, lambda m: raw(1, json.dumps(m, separators=(",", ":"), default=str).encode()), services)
    session.start()
    parts: list[bytes] = []
    try:
        while alive[0]:
            final, opcode, payload = read_frame(rfile)
            if opcode == 8:
                raw(8, payload[:2])
                break
            if opcode == 9:
                raw(10, payload)
                continue
            if opcode == 10:
                continue
            if opcode not in (0, 1):
                break                                   # binary: nothing here sends it
            parts.append(payload)
            if sum(len(p) for p in parts) > MAX_MESSAGE:
                break
            if not final:
                continue
            text, parts = b"".join(parts), []
            try:
                msg = json.loads(text)
            except ValueError:
                break
            if not session.handle(msg):
                break
    except (ConnectionError, OSError, struct.error):
        pass
    finally:
        session.close()
        alive[0] = False
