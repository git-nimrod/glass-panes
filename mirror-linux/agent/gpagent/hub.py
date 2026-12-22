"""The hub: Lemon Glass Panes on a mirror with no Home Assistant.

Home Assistant normally keeps the panes, says which pane a mirror shows and feeds the widgets. On a mirror set up without it, this
does those jobs on the mirror itself, and answers the player and the builder in the same words Home Assistant's integration uses
(the same addresses under /api/glass_panes/, the same builder commands, the pane selector as select.glass_panes_<mirror>). So the
player page and the builder run unchanged, and a pane made here is a pane Home Assistant accepts later.

What is kept (JSON files under /var/lib/glass-panes/hub, written whole and moved into place):
- panes.json     panes saved from the builder (the shipped ones are files and are not copied)
- bindings.json  which source feeds which widget (bindings.py's document)
- displays.json  this mirror: its name, time zone and the pane it shows
- groups.json    saved sets
- logins.json    who may sign in: only a SHA-256 of each login, never the login itself

Logins: the mirror's own page gets one (role "mirror": it may read, and say which pane it switched to). A person gets one by typing
the six-digit code the mirror shows (role "person": may change things), one per phone or computer, so one can be removed alone.
This file has no network code: hub_web.py serves it and hub_ws.py carries the live connection.
"""
from __future__ import annotations

import copy
import hashlib
import hmac
import json
import os
import secrets
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable

from .hub_shared import Shared

DISPLAY_ID = "mirror"                 # one mirror, one display: its own
SELECT_ID = f"select.glass_panes_{DISPLAY_ID}"
MAX_LOGINS = 12                       # phones and computers signed in at once; the oldest person login goes when a 13th signs in
MIRROR, PERSON = "mirror", "person"


class HubError(Exception):
    """A command that can't be done. `code` and the message go back to the builder the way Home Assistant sends an error."""

    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


class JsonFile:
    """One JSON document on disk. A missing or damaged file reads as None; a damaged one is kept beside it as <name>.unreadable."""

    def __init__(self, path: Path, private: bool = False):
        self.path = path
        self.private = private

    def read(self) -> Any:
        try:
            return json.loads(self.path.read_text(encoding="utf-8"))
        except FileNotFoundError:
            return None
        except (OSError, ValueError):
            self.set_aside()
            return None

    def set_aside(self) -> None:
        try:
            os.replace(self.path, self.path.with_suffix(".unreadable"))
        except OSError:
            pass

    def write(self, data: Any) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600 if self.private else 0o644)
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=1)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, self.path)


def _hash(login: str) -> str:
    return hashlib.sha256(login.encode()).hexdigest()


def _iso(when: float) -> str:
    return datetime.fromtimestamp(when, timezone.utc).isoformat()


class Hub:
    def __init__(self, data_dir: Path, shared: Shared, clock: Callable[[], float] = time.time, mirror_name: str = "Mirror"):
        self.dir = data_dir
        self.shared = shared
        self.clock = clock
        self.lock = threading.RLock()
        self._files = {name: JsonFile(data_dir / f"{name}.json", private=name == "logins")
                       for name in ("panes", "bindings", "displays", "groups", "logins")}
        self.shipped, self.pane_schema, self.registry, self.shipped_problems = shared.panes.load_shipped(shared.folder)
        self._checker = shared.panes.PaneChecker(self.pane_schema)
        self.panes: dict[str, dict[str, Any]] = {}
        self.set_aside: dict[str, Any] = {}                # saved panes this version can't read: kept and written back, never erased
        self.bindings: dict[str, Any] = shared.bindings.empty()
        self.groups: dict[str, dict[str, Any]] = {}
        self.logins: dict[str, dict[str, Any]] = {}
        self.display: dict[str, Any] = {"name": mirror_name, "timezone": None, "pane": self._default_pane()}
        self.states: dict[str, dict[str, Any]] = {}
        self.screen: dict[str, Any] = {}        # the screen schedule (mode and quiet hours), checked by screen_lib wherever it is read
        self._listeners: list[Callable[[str, dict[str, Any] | None], None]] = []
        self.system_timezone = "UTC"           # the mirror's own zone, set by the agent
        self.sports: Any = None          # followed teams' scores read by the mirror itself (hub_sports.Sports), set by the agent
        self.lists: Any = None           # to-do lists kept on the mirror (hub_lists.Lists), set by the agent
        self.updates: Any = None         # looking for and installing a newer kiosk (hub_update.SelfUpdate), set by the agent
        self.media: Any = None           # uploaded pictures and videos (hub_media.Media), set by the agent
        self.sources: Any = None         # weather, calendars and news feeds read by the mirror itself (hub_sources.Sources), set by the agent
        self.mirror: Any = None          # the mirror's own settings as entities (hub_mirror.MirrorControls), set by the agent
        self._load()
        self._publish_select()

    # ------------------------------------------------------------------ loading
    def _load(self) -> None:
        stored = self._files["panes"].read()
        for pane_id, pane in (stored.get("panes", {}) if isinstance(stored, dict) else {}).items():
            if isinstance(pane, dict):
                self.shared.panes.upgrade_pane(pane)
            if isinstance(pane, dict) and pane.get("id") == pane_id and not self._checker.check(pane):
                self.panes[pane_id] = pane
            else:
                self.set_aside[pane_id] = pane
        stored = self._files["bindings"].read()
        if isinstance(stored, dict) and not self.shared.bindings.validate(stored):
            self.bindings = stored
        elif stored is not None:
            self._files["bindings"].set_aside()
        stored = self._files["groups"].read()
        for group_id, group in (stored.get("groups", {}) if isinstance(stored, dict) else {}).items():
            if self.shared.groups.is_stored_group(group_id, group):
                self.groups[group_id] = group
        stored = self._files["logins"].read()
        for digest, record in (stored.get("logins", {}) if isinstance(stored, dict) else {}).items():
            if isinstance(record, dict) and record.get("role") in (MIRROR, PERSON) and len(digest) == 64:
                self.logins[digest] = record
        stored = self._files["displays"].read()
        record = (stored.get("displays", {}) if isinstance(stored, dict) else {}).get(DISPLAY_ID)
        if isinstance(record, dict) and not self.shared.displays.validate_fields({"id": DISPLAY_ID, **record}):
            self.display.update(record)
        if self.display["pane"] not in self.pane_ids():
            self.display["pane"] = self._default_pane()
        if isinstance(stored, dict) and isinstance(stored.get("screen"), dict):
            self.screen = stored["screen"]

    def _save(self, name: str) -> None:
        if name == "panes":
            self._files[name].write({"schema_version": 1, "panes": {**self.set_aside, **self.panes}})
        elif name == "bindings":
            self._files[name].write(self.bindings)
        elif name == "groups":
            self._files[name].write({"schema_version": 1, "groups": self.groups})
        elif name == "logins":
            self._files[name].write({"schema_version": 1, "logins": self.logins})
        elif name == "displays":
            self._files[name].write({"schema_version": 1, "displays": {DISPLAY_ID: self.display}, "screen": self.screen})

    # ------------------------------------------------------------------ logins
    def set_up(self) -> bool:
        """True once this mirror has been set up without Home Assistant (its own page has a login)."""
        with self.lock:
            return any(r["role"] == MIRROR for r in self.logins.values())

    def new_login(self, role: str, name: str = "") -> str:
        """Make a login and return it once. Only its SHA-256 is kept, so reading the mirror's disk gives nobody a working login."""
        login = secrets.token_urlsafe(32)
        with self.lock:
            if role == MIRROR:                         # the page has one login; a new one replaces it
                self.logins = {d: r for d, r in self.logins.items() if r["role"] != MIRROR}
            people = sorted((d for d, r in self.logins.items() if r["role"] == PERSON), key=lambda d: self.logins[d].get("used", 0))
            if role == PERSON and len(people) >= MAX_LOGINS:
                del self.logins[people[0]]
            now = self.clock()
            self.logins[_hash(login)] = {"role": role, "name": (name or "")[:60], "made": now, "used": now}
            self._save("logins")
        return login

    def role_of(self, login: Any) -> str | None:
        """The role a login has, or None. Compared in constant time against every kept hash."""
        if not isinstance(login, str) or not 20 <= len(login) <= 200:
            return None
        digest = _hash(login)
        with self.lock:
            found = None
            for known, record in self.logins.items():
                if hmac.compare_digest(known, digest):
                    found = record
            if found is None:
                return None
            if self.clock() - found.get("used", 0) > 3600:        # remembered about hourly: enough to know which login is the oldest
                found["used"] = self.clock()
                self._save("logins")
            return found["role"]

    def list_logins(self) -> list[dict[str, Any]]:
        with self.lock:
            return [{"id": d[:12], "name": r.get("name", ""), "made": _iso(r.get("made", 0)), "used": _iso(r.get("used", 0))}
                    for d, r in sorted(self.logins.items(), key=lambda kv: kv[1].get("made", 0)) if r["role"] == PERSON]

    def remove_login(self, short_id: Any) -> bool:
        with self.lock:
            match = [d for d, r in self.logins.items() if r["role"] == PERSON and isinstance(short_id, str) and len(short_id) == 12 and d.startswith(short_id)]
            for d in match:
                del self.logins[d]
            if match:
                self._save("logins")
            return bool(match)

    def forget_login(self, login: Any) -> bool:
        """Sign one phone or computer out (its own login). The mirror's page login can't be removed this way."""
        if not isinstance(login, str):
            return False
        with self.lock:
            record = self.logins.get(_hash(login))
            if not record or record["role"] != PERSON:
                return False
            del self.logins[_hash(login)]
            self._save("logins")
            return True

    def forget_everything_signed_in(self) -> None:
        """Every login goes (the mirror is being handed to Home Assistant, or set up again). Panes and sets stay."""
        with self.lock:
            self.logins = {}
            self._save("logins")

    # ------------------------------------------------------------------ states (what a widget or the builder reads as an entity)
    def on_change(self, fn: Callable[[str, dict[str, Any] | None], None]) -> Callable[[], None]:
        with self.lock:
            self._listeners.append(fn)

        def stop() -> None:
            with self.lock:
                if fn in self._listeners:
                    self._listeners.remove(fn)
        return stop

    def set_state(self, entity_id: str, state: str, attributes: dict[str, Any] | None = None) -> None:
        with self.lock:
            old = self.states.get(entity_id)
            attributes = attributes or {}
            if old and old["state"] == state and old["attributes"] == attributes:
                return
            ts = self.clock()
            now, fresh = _iso(ts), not old or old["state"] != state
            new = {"entity_id": entity_id, "state": state, "attributes": attributes,
                   "last_changed": now if fresh else old["last_changed"], "last_updated": now,
                   "lc": ts if fresh else old["lc"], "lu": ts,      # the same two times as numbers, for the live connection
                   "context": {"id": secrets.token_hex(8), "parent_id": None, "user_id": None}}
            self.states[entity_id] = new
            listeners = list(self._listeners)
        for fn in listeners:
            fn(entity_id, new)

    def remove_state(self, entity_id: str) -> None:
        with self.lock:
            if self.states.pop(entity_id, None) is None:
                return
            listeners = list(self._listeners)
        for fn in listeners:
            fn(entity_id, None)

    def _publish_select(self) -> None:
        with self.lock:
            pane = self.display["pane"]
            self.set_state(SELECT_ID, pane, {"options": self.pane_ids(), "friendly_name": f"Glass Panes {self.display['name']}",
                                             "pane_revision": self.pane_revision(pane)})

    # ------------------------------------------------------------------ panes
    def _default_pane(self) -> str:
        ids = self.pane_ids()
        return "mirror" if "mirror" in ids else (ids[0] if ids else "mirror")

    def pane_ids(self) -> list[str]:
        return sorted(self.shipped) + sorted(i for i in self.panes if i not in self.shipped)

    def get_pane(self, pane_id: Any) -> tuple[dict[str, Any], str] | None:
        with self.lock:
            if isinstance(pane_id, str) and pane_id in self.panes:
                return self.panes[pane_id], "user"
            if isinstance(pane_id, str) and pane_id in self.shipped:
                return self.shipped[pane_id], "shipped"
            return None

    def list_panes(self) -> list[dict[str, Any]]:
        with self.lock:
            out = []
            for pane_id in self.pane_ids():
                pane, source = self.get_pane(pane_id)  # type: ignore[misc]
                out.append(self.shared.panes.summarize(pane, source, source == "user" and pane_id in self.shipped))
            return out

    def pane_revision(self, pane_id: str | None) -> str | None:
        """A short fingerprint of a pane and its bindings: the page reloads a pane saved while it is on screen when this changes."""
        found = self.get_pane(pane_id)
        if not found:
            return None
        binds = (self.bindings.get("bindings") or {}).get(pane_id) or {}
        text = json.dumps([found[0], binds], sort_keys=True, separators=(",", ":"), default=str)
        return hashlib.sha1(text.encode("utf-8"), usedforsecurity=False).hexdigest()[:12]

    def save_pane(self, pane: Any) -> list[str]:
        errors = self._checker.check(pane)
        if errors:
            return errors
        with self.lock:
            if pane["id"] not in self.panes and len(self.panes) >= self.shared.panes.MAX_USER_PANES:
                return [f"too many saved panes (the limit is {self.shared.panes.MAX_USER_PANES})"]
            self.panes[pane["id"]] = copy.deepcopy(pane)
            self.set_aside.pop(pane["id"], None)
            self._save("panes")
            self._publish_select()
        return []

    def create_pane(self, name: Any, description: Any = "", copy_from: Any = None, orientation: Any = None) -> tuple[list[str], dict[str, Any] | None]:
        lib = self.shared.panes
        if not isinstance(name, str) or not 1 <= len(name.strip()) <= 80:
            return ["name must be 1 to 80 characters"], None
        if not isinstance(description, str) or len(description) > 400:
            return ["description must be text of at most 400 characters"], None
        if orientation is not None and orientation not in lib.ORIENTATIONS:
            return ["orientation must be tall or wide"], None
        if orientation is not None and copy_from is not None:
            return ["a copy keeps the shape of the pane it copies: leave orientation out"], None
        with self.lock:
            if copy_from is not None:
                source = self.get_pane(copy_from)
                if source is None:
                    return [f"there is no pane '{copy_from}' to copy"], None
                pane = copy.deepcopy(source[0])
            else:
                pane = {"schema_version": 1, "id": "", "name": "", "canvas": lib.canvas_for(orientation or "tall"),
                        "background": "#000000", "motion": {"widgets": "fade"}, "widgets": []}
            pane["id"] = self.shared.displays.unique_id(name, set(self.pane_ids()) | set(self.set_aside), "pane")
            pane["name"] = name.strip()
            pane["description"] = description.strip()
            errors = self.save_pane(pane)
            return (errors, None) if errors else ([], pane)

    def update_pane_details(self, pane_id: Any, name: Any = None, description: Any = None) -> list[str]:
        found = self.get_pane(pane_id)
        if found is None:
            return [f"there is no pane '{pane_id}'"]
        pane = copy.deepcopy(found[0])
        if name is not None:
            pane["name"] = name.strip() if isinstance(name, str) else name
        if description is not None:
            pane["description"] = description.strip() if isinstance(description, str) else description
        return self.save_pane(pane)

    def delete_pane(self, pane_id: Any) -> str | None:
        with self.lock:
            if pane_id not in self.panes:
                return "only a saved pane can be deleted" if pane_id in self.shipped else "there is no such pane"
            if pane_id not in self.shipped and self.display["pane"] == pane_id:
                return f"it is showing on {self.display['name']}; switch the mirror to another pane first"
            del self.panes[pane_id]
            self._save("panes")
            if pane_id not in self.shipped and pane_id in (self.bindings.get("bindings") or {}):
                del self.bindings["bindings"][pane_id]
                self._save("bindings")
            self._publish_select()
        return None

    # ------------------------------------------------------------------ bindings
    def set_bindings(self, document: Any) -> list[str]:
        problems = self.shared.bindings.validate(document)
        if problems:
            return problems
        with self.lock:
            self.bindings = copy.deepcopy(document)
            self._save("bindings")
            self._publish_select()
        return []

    # ------------------------------------------------------------------ saved sets
    def list_groups(self) -> list[dict[str, Any]]:
        with self.lock:
            return [self.shared.groups.shape(g) for g in sorted(self.groups.values(), key=lambda g: g["name"].lower())]

    def save_group(self, name: Any, widgets: Any, bindings: Any) -> tuple[list[str], dict[str, Any] | None]:
        lib = self.shared.groups
        errors = lib.validate_request(name, widgets, bindings) or self._checker.check(lib.stand_in_pane(name, widgets)) \
            or self.shared.bindings.validate(self.shared.bindings.wrap({lib.PANE_ID: bindings}))
        if errors:
            return errors, None
        with self.lock:
            if len(self.groups) >= lib.MAX_GROUPS:
                return [f"too many saved sets (the limit is {lib.MAX_GROUPS})"], None
            group = {"id": lib.unique_id(name, set(self.groups)), "name": name.strip(), "widgets": copy.deepcopy(widgets),
                     "bindings": copy.deepcopy(bindings), "created": _iso(self.clock())}
            self.groups[group["id"]] = group
            self._save("groups")
            return [], lib.shape(group)

    def delete_group(self, group_id: Any) -> bool:
        with self.lock:
            if not isinstance(group_id, str) or group_id not in self.groups:
                return False
            del self.groups[group_id]
            self._save("groups")
            return True

    # ------------------------------------------------------------------ this mirror, as the display the builder and the page know
    def public_display(self) -> dict[str, Any]:
        with self.lock:
            d = self.display
            return {"id": DISPLAY_ID, "name": d["name"], "timezone": d.get("timezone"), "pane": d["pane"], "entity_id": SELECT_ID,
                    "update_style": d.get("update_style") or "live", "fade_in": d.get("fade_in") or "off",
                    "entities": {**(self.mirror.entities() if self.mirror is not None else {}),
                                 **({"app_update": "update.glass_panes_mirror_app_update"} if self.updates is not None else {})},
                    "presence_sensor": None, "walk_up_pane": d.get("walk_up_pane"), "walk_up_after": d.get("walk_up_after") or 2,
                    "ha_timezone": self.system_timezone, "has_login": self.set_up(), "has_mirror": True, "key_set": True,
                    "standalone": True}

    def save_display(self, data: Any) -> tuple[list[str], dict[str, Any] | None]:
        """Change this mirror's name, time zone, pane or update style. There is one display here: no other can be added."""
        if not isinstance(data, dict):
            return ["a display must be an object"], None
        if any(k in data for k in ("key", "endpoint", "presence_sensor")):
            return ["that belongs to Home Assistant; this mirror runs without it"], None
        if data.get("id") not in (None, DISPLAY_ID):
            return ["this mirror runs by itself: it has one display, its own"], None
        errors = self.shared.displays.validate_fields(data)
        if errors:
            return errors, None
        with self.lock:
            record = dict(self.display)
            if "name" in data:
                record["name"] = data["name"].strip()
            if "timezone" in data:
                record["timezone"] = data["timezone"] or None
            if "pane" in data:
                record["pane"] = data["pane"]
            for key in ("update_style", "fade_in"):
                if data.get(key):
                    record[key] = data[key]
            if "walk_up_pane" in data:
                if data["walk_up_pane"] and data["walk_up_pane"] not in self.pane_ids():
                    return [f"pane '{data['walk_up_pane']}' does not exist"], None
                record["walk_up_pane"] = data["walk_up_pane"] or None
            if data.get("walk_up_after") is not None:
                record["walk_up_after"] = data["walk_up_after"]
            if record["pane"] not in self.pane_ids():
                return [f"pane '{record['pane']}' does not exist"], None
            self.display = record
            self._save("displays")
            self._publish_select()
            return [], self.public_display()

    def widget_feed(self, pane_id: Any, widget_id: Any, url: Any = None, may_use_url: bool = False) -> dict[str, Any]:
        """The stories of one news feed widget, as the integration answers. The address is the saved widget's own; only someone
        signed in (the builder, for a widget not saved yet) may pass one."""
        found = self.get_pane(pane_id) if isinstance(pane_id, str) else None
        widget = next((w for w in (found[0].get("widgets", []) if found else []) if w.get("id") == widget_id), None)
        if url and may_use_url:
            options = {**((widget or {}).get("options") or {}), "url": url}
        elif found is None:
            raise HubError("not_found", f"there is no pane '{pane_id}'")
        elif widget is None or widget.get("type") != "rss":
            raise HubError("not_found", f"pane '{pane_id}' has no news feed widget '{widget_id}'")
        else:
            options = widget.get("options") or {}
        if self.sources is None:
            return {"items": [], "hash": "", "problem": "unavailable"}
        return self.sources.feed(options.get("url"), options.get("refresh_minutes"))

    def set_screen_schedule(self, settings: dict[str, Any]) -> None:
        with self.lock:
            self.screen = dict(settings)
            self._save("displays")

    def show_pane(self, pane_id: Any) -> str | None:
        """Make the mirror show a pane. Returns the reason it cannot, or None."""
        with self.lock:
            if not isinstance(pane_id, str) or pane_id not in self.pane_ids():
                return f"there is no pane '{pane_id}'"
            if self.display["pane"] != pane_id:
                self.display["pane"] = pane_id
                self._save("displays")
            self._publish_select()
        return None

    def step_pane(self, forward: bool, order: list[str] | None = None) -> str | None:
        """The next or previous pane (the button, a swipe): through `order` when given, else every pane. Returns the pane now shown."""
        with self.lock:
            known = self.pane_ids()
            chosen = [p for p in (order or []) if p in known] or known
            target = self.shared.mirror_lib.step_pane(chosen, self.display["pane"], forward)
            if target:
                self.show_pane(target)
            return target

    # ------------------------------------------------------------------ the builder's commands (the names Home Assistant's integration uses)
    def command(self, kind: str, msg: dict[str, Any]) -> Any:
        """Answer one builder command. Raises HubError for anything refused; the answer has the shape the integration's has."""
        def fail(errors: list[str], code: str = "invalid") -> None:
            raise HubError(code, "; ".join(errors[:5]))

        def need(name: str, kinds: type | tuple[type, ...]) -> Any:
            if name not in msg or not isinstance(msg[name], kinds):
                raise HubError("invalid_format", f"'{name}' is missing or not the right kind of value")
            return msg[name]

        if kind == "panes/list":
            return {"panes": self.list_panes()}
        if kind == "panes/get":
            found = self.get_pane(need("pane_id", str))
            if found is None:
                raise HubError("not_found", "There is no such pane")
            return {"pane": found[0], "source": found[1]}
        if kind == "panes/save":
            errors = self.save_pane(need("pane", dict))
            if errors:
                fail(errors)
            return {"panes": self.list_panes()}
        if kind == "panes/create":
            if msg.get("dashboard") is not None:
                raise HubError("needs_home_assistant", "A dashboard pane shows a Home Assistant dashboard; this mirror runs without Home Assistant")
            errors, pane = self.create_pane(need("name", str), msg.get("description", ""), msg.get("copy_from"), msg.get("orientation"))
            if errors:
                fail(errors)
            return {"pane": pane, "panes": self.list_panes()}
        if kind == "panes/update":
            errors = self.update_pane_details(need("pane_id", str), msg.get("name"), msg.get("description"))
            if errors:
                fail(errors)
            return {"panes": self.list_panes()}
        if kind == "panes/delete":
            problem = self.delete_pane(need("pane_id", str))
            if problem:
                fail([problem], "not_allowed")
            return {"panes": self.list_panes()}
        if kind == "displays/list":
            return {"displays": [self.public_display()]}
        if kind == "displays/save":
            errors, display = self.save_display(need("display", dict))
            if errors:
                fail(errors)
            return {"display": display, "displays": [self.public_display()]}
        if kind == "displays/delete":
            raise HubError("not_allowed", "This mirror runs by itself, so its own display can't be removed")
        if kind == "bindings/get":
            with self.lock:
                return copy.deepcopy(self.bindings)
        if kind == "bindings/set":
            errors = self.set_bindings(need("bindings", dict))
            if errors:
                fail(errors)
            with self.lock:
                return copy.deepcopy(self.bindings)
        if kind in ("widgets/list", "widgets/reload"):
            return {"widgets": self.registry, "custom": {"folder": "", "widgets": [], "problems": []}}
        if kind == "groups/list":
            return {"groups": self.list_groups()}
        if kind == "groups/save":
            errors, group = self.save_group(msg.get("name"), msg.get("widgets"), msg.get("bindings"))
            if errors:
                fail(errors)
            return {"group": group, "groups": self.list_groups()}
        if kind == "groups/delete":
            if not self.delete_group(msg.get("group_id")):
                raise HubError("not_found", "There is no such saved set")
            return {"groups": self.list_groups()}
        if kind == "logins/list":
            return {"logins": self.list_logins()}
        if kind == "logins/remove":
            if not self.remove_login(msg.get("login_id")):
                raise HubError("not_found", "There is no such sign-in")
            return {"logins": self.list_logins()}
        if self.lists is not None and kind.startswith("lists/"):
            lists = self.lists
            if kind == "lists/add":
                lists.add_list(msg.get("name"))
            elif kind == "lists/remove":
                lists.remove_list(msg.get("list_id"))
            elif kind == "lists/item_add":
                lists.add_item(msg.get("list_id"), msg.get("summary"))
            elif kind == "lists/item_set":
                lists.set_item(msg.get("list_id"), msg.get("uid"), msg.get("done"))
            elif kind == "lists/item_remove":
                lists.remove_item(msg.get("list_id"), msg.get("uid"))
            elif kind == "lists/clear_done":
                lists.clear_done(msg.get("list_id"))
            elif kind != "lists/get":
                raise HubError("unknown_command", "Not available on a mirror without Home Assistant")
            return lists.public()
        if self.sports is not None and kind.startswith("sports/"):
            if kind == "sports/teams":
                return {"teams": self.sports.league_teams(msg.get("league"))}
            if kind == "sports/add":
                self.sports.add_team(msg.get("league"), msg.get("team_id"))
            elif kind == "sports/remove":
                self.sports.remove_team(msg.get("id"))
            elif kind != "sports/get":
                raise HubError("unknown_command", "Not available on a mirror without Home Assistant")
            return self.sports.public()
        if self.media is not None:
            if kind == "media/list":
                return {"media": self.media.list()}
            if kind == "media/add":
                made = self.media.add(msg.get("file_id"), msg.get("name"))
                return {"media": made, "all": self.media.list()}
            if kind == "media/delete":
                self.media.delete(msg.get("media_id"))
                return {"all": self.media.list()}
            if kind == "slideshow/list":
                return self.media.slideshow(msg.get("name"))
        if self.sources is not None:
            if kind == "sources/get":
                return self.sources.public()
            if kind == "sources/places":
                return {"places": self.sources.find_places(msg.get("name"))}
            if kind == "sources/weather":
                self.sources.set_place(msg.get("place"))
                return self.sources.public()
            if kind == "sources/calendar_add":
                self.sources.add_calendar(msg.get("name"), msg.get("url"))
                return self.sources.public()
            if kind == "sources/news_add":
                self.sources.add_news(msg.get("name"), msg.get("url"))
                return self.sources.public()
            if kind == "sources/news_remove":
                self.sources.remove_news(msg.get("news_id"))
                return self.sources.public()
            if kind == "sources/calendar_remove":
                self.sources.remove_calendar(msg.get("calendar_id"))
                return self.sources.public()
            if kind == "feed/get":
                return self.widget_feed(msg.get("pane"), msg.get("widget"), msg.get("url"), may_use_url=True)
        if kind.startswith("mirror/") and self.mirror is not None:
            return self.mirror.command(kind, msg)
        raise HubError("unknown_command", "Not available on a mirror without Home Assistant yet")
