"""The one place that knows about panes, displays and bindings together.

The web endpoints, the websocket API, the services and the select entities all go through this, so they follow the same
rules (a display can only show a pane that exists, a pane in use cannot be deleted, and so on).
"""

from __future__ import annotations

import asyncio
import base64
import copy
import hashlib
import ipaddress
import json
import secrets
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any
from urllib.parse import urlencode, urlsplit

from homeassistant.auth.const import GROUP_ID_READ_ONLY
from homeassistant.auth.models import TOKEN_TYPE_LONG_LIVED_ACCESS_TOKEN
from homeassistant.components.http.auth import async_sign_path
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers import issue_registry as ir
from homeassistant.helpers.event import async_call_later
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.util import dt as dt_util

from . import bindings as bindings_lib
from . import displays as displays_lib
from . import app_update_lib, mirror, mirror_lib
from .app_updates import AppUpdater
from .mirror_events import MirrorEvents
from . import panes as panes_lib
from .const import (
    DEFAULT_PANE,
    DOMAIN,
    LOGGER,
    PREVIEW_PANE_PREFIX,
    SIGNAL_DISPLAY_ADDED,
    SIGNAL_DISPLAY_REMOVED,
    SIGNAL_DISPLAY_UPDATED,
    SIGNAL_GESTURE,
    SIGNAL_PANES_CHANGED,
)
from . import groups as groups_lib
from . import media as media_lib
from . import photos as photos_lib
from . import widget_ops
from . import custom_widgets
from .storage import BindingsStore, CardsStore, DisplayStore, DraftStore, GroupStore, MediaStore, PaneStore


async def remove_user_by_id(hass: HomeAssistant, user_id: str | None) -> None:
    """Delete one display login user (which also ends all its tokens). Never touches an owner or an administrator."""
    user = await hass.auth.async_get_user(user_id) if user_id else None
    if user is not None and not user.is_owner and not user.is_admin:        # never touch anyone who is not one of ours
        await hass.auth.async_remove_user(user)


async def remove_login_user(hass: HomeAssistant, record: dict[str, Any]) -> None:
    """Delete the Home Assistant user behind one display record (which also ends all its tokens) and forget its id.

    Safe to call when the user is already gone or the record has no login. Never touches an owner or an administrator."""
    await remove_user_by_id(hass, record.pop("login_user_id", None))


def widget_media(widget: dict[str, Any]) -> set[str]:
    """Every media-library id a widget uses: its own picture or video (`options.media`) and an art pond's cut-outs (`options.pieces`)."""
    options = widget.get("options") or {}
    found = {options["media"]} if isinstance(options.get("media"), str) else set()
    pieces = options.get("pieces")
    if isinstance(pieces, list):
        found.update(p["media"] for p in pieces if isinstance(p, dict) and isinstance(p.get("media"), str))
    return found



PICTURE_LINK_LIFE = timedelta(hours=1)      # signed links to live entity pictures (cameras, image entities, cover art)

class Manager:
    def __init__(
        self,
        hass: HomeAssistant,
        shipped: dict[str, dict[str, Any]],
        checker: panes_lib.PaneChecker,
        registry: dict[str, Any],
        bindings: BindingsStore,
        pane_store: PaneStore,
        display_store: DisplayStore,
        media_store: MediaStore,
        draft_store: DraftStore | None = None,
    ) -> None:
        self.hass = hass
        self.shipped = shipped
        self.registry = registry
        self.bindings = bindings
        self.pane_store = pane_store
        self.display_store = display_store
        self.media_store = media_store
        self.draft_store = draft_store
        self._checker = checker
        self.group_store = GroupStore(hass)                    # loaded the first time a group is asked for
        self._last_seen: dict[str, datetime] = {}           # when each paired mirror last answered (for the offline repair issue)
        self._page_moves: dict[str, float] = {}          # when Home Assistant last sent each mirror its own address (monotonic seconds)
        self._status_read_at: dict[str, float] = {}           # when that read finished (loop time), for sharing it briefly
        self._status_reads: dict[str, asyncio.Task] = {}      # the /status read under way for each display, so the controls of one display share it
        self.mirror_events = MirrorEvents(hass, self._mirror_target, before=self.forget_status_read)   # one waiting call per mirror that lists `events` (mirror_events.py)
        self._photo_lock = asyncio.Lock()                    # one picture is shrunk at a time, so a big folder cannot starve Home Assistant
        self._cards_lock = asyncio.Lock()                    # cards_dashboard.sync, one at a time
        self._cards_store = CardsStore(hass)                  # what was last written to the cards dashboard
        self._cards_edited = False                            # the cards dashboard holds something we did not write: left alone
        self.feed_cache: Any = None                           # feed_cache.FeedCache, made the first time an rss widget asks
        self.shared_sets: Any = None                          # shared_sets.SharedSets, made the first time someone opens Shared sets
        self.screen_schedule: Any = None                      # screen_schedule.ScreenSchedule, set up in __init__.py
        self.pane_schema: dict[str, Any] = {}                 # the pane JSON Schema with the custom widgets' options, for tools, agents and the builder
        self.base_registry = registry                         # the shipped widget registry; self.registry adds the custom widgets to it
        self.base_schema: dict[str, Any] = {}                 # the shipped pane schema (set in __init__.py)
        self.custom_found: dict[str, Any] = {"folder": "", "widgets": {}, "options": {}, "problems": []}   # custom_widgets.scan
        self._mirror_locks: dict[str, asyncio.Lock] = {}     # one per display: a measurement and a presence switch must not overlap
        self._update_locks: dict[str, asyncio.Lock] = {}     # one per display: one app update at a time
        self.app_updater = AppUpdater(hass)                   # Mirror Kiosk releases from GitHub, shared by every display's update entity
        self._lock = asyncio.Lock()        # one change at a time, so two requests cannot interleave their saves
        self._previews: dict[str, dict[str, Any]] = {}   # display_id -> {pane, bindings, prev (the pane to go back to), unsub}
        self._pictures: dict[str, dict[str, int]] = {}   # display_id -> {entity: n}: refresh_picture asks for a picture again (#65)
        self._overlays: dict[str, dict[str, Any]] = {}   # display_id -> {entity, corner, size, unsub}: a camera over the pane (picture in picture)

    # ------------------------------------------------------------------ panes

    def refresh_shipped(self, shipped: dict[str, dict[str, Any]], checker: panes_lib.PaneChecker, registry: dict[str, Any]) -> None:
        """Swap in freshly read shipped panes (after an update) and tell the select entities the options may have changed."""
        self.shipped = shipped
        self._checker = checker
        self.base_registry = registry
        self.pane_schema, self.registry = custom_widgets.merge(self.base_schema, registry, self.custom_found)
        async_dispatcher_send(self.hass, SIGNAL_PANES_CHANGED)

    # ------------------------------------------------------------------ custom widgets (custom_widgets.py)

    def custom_widgets_folder(self) -> Path:
        return Path(self.hass.config.path(DOMAIN, "widgets"))

    async def reload_custom_widgets(self) -> dict[str, Any]:
        """Read config/glass_panes/widgets/ again and add what is there to the registry and schema. Returns what the builder shows."""
        found = await self.hass.async_add_executor_job(
            custom_widgets.scan, self.custom_widgets_folder(), custom_widgets.style_schema(self.base_schema))
        for problem in found["problems"]:
            LOGGER.warning("A custom widget was skipped: %s", problem)
        if found["widgets"]:
            LOGGER.info("Custom widgets: %s", ", ".join(sorted(found["widgets"])))
        self.custom_found = found
        self.pane_schema, self.registry = custom_widgets.merge(self.base_schema, self.base_registry, found)
        return custom_widgets.public_status(found)

    async def async_repair_displays(self) -> None:
        """After an update that removes a shipped pane, a display may still point at it. Put such a display on the default pane."""
        ids = set(self.pane_ids())
        fixed = [d for d, record in self.display_store.displays.items() if record["pane"] not in ids]
        if not fixed:
            return
        async with self._lock:
            for display_id in fixed:
                self.display_store.displays[display_id]["pane"] = self._default_pane()
            await self.display_store.async_save()
        for display_id in fixed:
            LOGGER.warning("Display '%s' was showing a pane that no longer exists; it now shows '%s'", display_id, self._default_pane())
            async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)

    def pane_ids(self) -> list[str]:
        """Every pane a display can show: the shipped ones, then any saved ones with new ids."""
        return sorted(self.shipped) + sorted(i for i in self.pane_store.panes if i not in self.shipped)

    # ------------------------------------------------------------------ "Show on the mirror for N minutes": a draft shown live, then undone
    def is_preview_id(self, pane_id: Any) -> bool:
        return isinstance(pane_id, str) and pane_id.startswith(PREVIEW_PANE_PREFIX)

    def preview_pane_id(self, display_id: str) -> str | None:
        """The reserved pane id a display is previewing right now, or None."""
        return f"{PREVIEW_PANE_PREFIX}{display_id}" if display_id in self._previews else None

    def pane_revision(self, display_id: str, pane_id: str | None) -> str | None:
        """A short fingerprint of what the display shows for `pane_id`: the pane and its bindings (a live preview's draft for the
        reserved id). The select entity carries it as `pane_revision`, so a mirror reloads a pane that was saved while on screen."""
        if not pane_id:
            return None
        preview = self._previews.get(display_id)
        if preview and pane_id == preview["pane"]["id"]:
            pane, binds = preview["pane"], preview.get("bindings") or {}
        else:
            found = self.get_pane(pane_id)
            if not found:
                return None
            pane, binds = found[0], (self.bindings.data.get("bindings") or {}).get(pane_id) or {}
        text = json.dumps([pane, binds], sort_keys=True, separators=(",", ":"), default=str)
        return hashlib.sha1(text.encode("utf-8"), usedforsecurity=False).hexdigest()[:12]

    def bindings_data(self) -> dict[str, Any]:
        """The bindings served to players, with any live preview's bindings merged under its reserved pane id."""
        if not self._previews:
            return self.bindings.data
        data = dict(self.bindings.data)
        merged = dict(data.get("bindings") or {})
        for preview in self._previews.values():
            merged[preview["pane"]["id"]] = preview.get("bindings") or {}
        data["bindings"] = merged
        return data

    async def start_preview(self, display_id: str, pane: Any, bindings: Any, seconds: Any = 120) -> str | None:
        """Show a draft on a display for a while, then put its own pane back. Returns the reason it cannot, or None."""
        if display_id not in self.display_store.displays:
            return f"there is no display '{display_id}'"
        errors = self._checker.check(pane)
        if errors:
            return "the pane is not valid: " + "; ".join(errors[:8])
        try:
            seconds = max(10, min(600, int(seconds)))
        except (TypeError, ValueError):
            seconds = 120
        reserved = f"{PREVIEW_PANE_PREFIX}{display_id}"
        existing = self._previews.get(display_id)
        prev = existing["prev"] if existing else self.display_store.displays[display_id]["pane"]
        if existing and existing.get("unsub"):
            existing["unsub"]()                             # replace an in-flight preview on the same display
        draft = copy.deepcopy(pane)
        draft["id"] = reserved
        @callback
        def time_up(_now: datetime) -> None:
            # a @callback runs on the event loop; a plain lambda ran in a worker thread, where async_create_task is refused (#16)
            self.hass.async_create_task(self._end_preview(display_id))

        unsub = async_call_later(self.hass, seconds, time_up)
        self._previews[display_id] = {"pane": draft, "bindings": copy.deepcopy(bindings) if isinstance(bindings, dict) else {}, "prev": prev, "unsub": unsub}
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)   # the select flips to the reserved id; the player follows
        return None

    async def _end_preview(self, display_id: str) -> None:
        preview = self._previews.pop(display_id, None)
        if not preview:
            return
        if preview.get("unsub"):
            preview["unsub"]()
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)   # the select goes back to the display's own pane

    async def stop_preview(self, display_id: str) -> bool:
        """End a preview now (its own pane comes back). True if one was running."""
        running = display_id in self._previews
        await self._end_preview(display_id)
        return running

    async def stop_all_previews(self) -> None:
        """End every running preview (the integration is unloading; the manager itself lives on until Home Assistant restarts)."""
        for display_id in list(self._previews):
            await self._end_preview(display_id)
        for display_id in list(self._overlays):
            await self.hide_camera(display_id)

    # ------------------------------------------------------------------ fetching a picture again now (#65)
    MAX_PICTURES = 20          # entities remembered per display; the oldest is dropped (the select's attributes stay small)

    def picture_revisions(self, display_id: str) -> dict[str, int] | None:
        """What the display's select carries as `picture_revisions`: entity -> a number that goes up with each refresh_picture.
        An image widget showing that entity's picture fetches it again when its number changes. Kept in memory only."""
        return dict(self._pictures[display_id]) if self._pictures.get(display_id) else None

    def refresh_picture(self, entities: Any, display: Any = None) -> str | None:
        """Make the image widgets showing these entities' pictures fetch them again now (a Local File camera whose file a script
        rewrote keeps its state, so nothing else tells the mirror). Every display, or only `display`. Returns the reason it cannot, or None."""
        if isinstance(entities, str):
            entities = [entities]
        if not isinstance(entities, list) or not entities or len(entities) > self.MAX_PICTURES or not all(isinstance(e, str) for e in entities):
            return f"entity_id must be one entity id or a list of up to {self.MAX_PICTURES}"
        missing = [e for e in entities if self.hass.states.get(e) is None]
        if missing:
            return "not in Home Assistant: " + ", ".join(missing)
        if display is not None and display not in self.display_store.displays:
            return f"there is no display '{display}'"
        for display_id in [display] if display is not None else list(self.display_store.displays):
            revs = self._pictures.setdefault(display_id, {})
            for entity in entities:
                revs[entity] = revs.pop(entity, 0) + 1      # moved to the end: the newest stays when the oldest is dropped
            while len(revs) > self.MAX_PICTURES:
                revs.pop(next(iter(revs)))
            async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)
        return None

    # ------------------------------------------------------------------ a camera in a corner, over whatever pane is showing
    OVERLAY_CORNERS = ("top_left", "top_right", "bottom_left", "bottom_right")
    OVERLAY_SIZES = ("small", "medium", "large")

    def camera_overlay(self, display_id: str) -> dict[str, str] | None:
        """What the display's select carries as `camera_overlay` while a camera is up, or None. The player follows it."""
        o = self._overlays.get(display_id)
        return {"entity": o["entity"], "corner": o["corner"], "size": o["size"]} if o else None

    async def show_camera(self, display_id: str, entity: Any, seconds: Any = 30, corner: Any = "bottom_right", size: Any = "medium") -> str | None:
        """Put a live camera in a corner of a display, over the pane it shows, for a while. Returns the reason it cannot, or None.
        A second call while one is up replaces it and starts the time again."""
        if display_id not in self.display_store.displays:
            return f"there is no display '{display_id}'"
        if not isinstance(entity, str) or not entity.startswith("camera.") or self.hass.states.get(entity) is None:
            return f"'{entity}' is not a camera entity in Home Assistant"
        if corner not in self.OVERLAY_CORNERS:
            return "corner must be one of " + ", ".join(self.OVERLAY_CORNERS)
        if size not in self.OVERLAY_SIZES:
            return "size must be one of " + ", ".join(self.OVERLAY_SIZES)
        try:
            seconds = max(5, min(600, int(seconds)))
        except (TypeError, ValueError):
            seconds = 30
        existing = self._overlays.get(display_id)
        if existing and existing.get("unsub"):
            existing["unsub"]()

        @callback
        def time_up(_now: datetime) -> None:
            self.hass.async_create_task(self.hide_camera(display_id))

        self._overlays[display_id] = {"entity": entity, "corner": corner, "size": size, "unsub": async_call_later(self.hass, seconds, time_up)}
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)
        return None

    async def hide_camera(self, display_id: str) -> bool:
        """Take the corner camera away now. True if one was up."""
        o = self._overlays.pop(display_id, None)
        if not o:
            return False
        if o.get("unsub"):
            o["unsub"]()
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)
        return True

    def get_pane(self, pane_id: str) -> tuple[dict[str, Any], str] | None:
        """A pane and where it came from ('user' when a saved pane exists, replacing a shipped one of the same id)."""
        if self.is_preview_id(pane_id):
            for preview in self._previews.values():
                if preview["pane"]["id"] == pane_id:
                    return preview["pane"], "preview"
            return None
        if pane_id in self.pane_store.panes:
            return self.pane_store.panes[pane_id], "user"
        if pane_id in self.shipped:
            return self.shipped[pane_id], "shipped"
        return None

    def list_panes(self) -> list[dict[str, Any]]:
        out = []
        for pane_id in self.pane_ids():
            pane, source = self.get_pane(pane_id)  # type: ignore[misc]
            out.append(panes_lib.summarize(pane, source, source == "user" and pane_id in self.shipped))
        return out

    async def save_pane(self, pane: Any) -> list[str]:
        """Save a pane from the builder. Returns the problems; nothing is saved if there are any."""
        errors = self._checker.check(pane)
        if errors:
            return errors
        async with self._lock:
            if pane["id"] not in self.pane_store.panes and len(self.pane_store.panes) >= panes_lib.MAX_USER_PANES:
                return [f"too many saved panes (the limit is {panes_lib.MAX_USER_PANES})"]
            await self.pane_store.async_put(pane)
        self.note_hidden_panes()                    # a pane saved over a hidden one's id replaces it
        async_dispatcher_send(self.hass, SIGNAL_PANES_CHANGED)
        return []

    @callback
    def note_hidden_panes(self) -> None:
        """A repair issue (Settings > Repairs) while saved panes are set aside: this version can't read them (a widget or setting from
        another build or a newer version), so they are not shown. They are kept in storage, so saying which ones matters: a person
        who changed versions would otherwise only see panes missing. Gone once none are set aside."""
        hidden = self.pane_store.set_aside
        if not hidden:
            ir.async_delete_issue(self.hass, DOMAIN, "panes_set_aside")
            return
        names = sorted(str(p.get("name") or pid) if isinstance(p, dict) else str(pid) for pid, p in hidden.items())
        ir.async_create_issue(self.hass, DOMAIN, "panes_set_aside", is_fixable=False, severity=ir.IssueSeverity.WARNING,
                              translation_key="panes_set_aside",
                              translation_placeholders={"names": ", ".join(names)})

    # ------------------------------------------------------------------ reusable widget groups

    async def _groups(self) -> dict[str, dict[str, Any]]:
        if not self.group_store.loaded:
            await self.group_store.async_load()
        return self.group_store.groups

    async def list_groups(self) -> list[dict[str, Any]]:
        groups = await self._groups()
        return [groups_lib.shape(g) for g in sorted(groups.values(), key=lambda g: g["name"].lower())]

    async def save_group(self, name: Any, widgets: Any, bindings: Any) -> tuple[list[str], dict[str, Any] | None]:
        """Save a set of widgets (and what they are bound to) under a name. The widgets are checked as a pane would be, so a group
        can never hold something a pane could not."""
        errors = groups_lib.validate_request(name, widgets, bindings)
        if errors:
            return errors, None
        errors = self._checker.check(groups_lib.stand_in_pane(name, widgets))
        if not errors:
            errors = bindings_lib.validate(bindings_lib.wrap({groups_lib.PANE_ID: bindings}))
        if errors:
            return errors, None
        async with self._lock:
            groups = await self._groups()
            if len(groups) >= groups_lib.MAX_GROUPS:
                return [f"too many saved groups (the limit is {groups_lib.MAX_GROUPS})"], None
            group = {"id": groups_lib.unique_id(name, set(groups) | set(self.group_store.set_aside)), "name": name.strip(), "widgets": copy.deepcopy(widgets),
                     "bindings": copy.deepcopy(bindings), "created": datetime.now(timezone.utc).isoformat()}
            await self.group_store.async_put(group)
        return [], groups_lib.shape(group)

    def _shared(self):
        if self.shared_sets is None:
            from .shared_sets import SharedSets                # here: only when someone opens Shared sets

            self.shared_sets = SharedSets(self.hass, lambda pane: self._checker.check(pane), lambda: set(self.registry))   # read each time: an update swaps both
        return self.shared_sets

    async def list_shared_sets(self, refresh: bool = False) -> dict[str, Any]:
        """The shared catalogue (shared_sets.py)."""
        return await self._shared().listing(refresh)

    async def add_shared_set(self, set_id: Any) -> tuple[list[str], dict[str, Any] | None]:
        """Copy a set from the shared catalogue into the saved sets, with nothing bound."""
        found = await self._shared().find(set_id) if isinstance(set_id, str) else None
        if found is None:
            return [f"there is no shared set '{set_id}'"], None
        if found["problem"]:
            return [f"the set '{found['name']}' {found['problem']}"], None
        return await self.save_group(found["name"], found["widgets"], {})

    # ------------------------------------------------------------------ Home Assistant cards (ha_card; cards_dashboard.py)

    async def sync_cards(self, force: bool = False) -> str:
        """Bring the cards dashboard in step with the saved panes. Never raises: a failed write is logged and tried again at the
        next pane change. A dashboard a person edited is left alone and a repair issue asks what to do; `force` is their answer
        that it may be replaced."""
        from . import cards_dashboard

        try:
            async with self._cards_lock:                       # one write at a time: the first load of the dashboard store is not cached
                if not self._cards_store.loaded:
                    await self._cards_store.async_load()
                result = await cards_dashboard.sync(self.hass, list(self.pane_store.panes.values()), self._cards_store, force)
                self._note_cards_edited(result == "edited")
                return result
        except Exception:                                     # noqa: BLE001 - the dashboard store belongs to Home Assistant
            LOGGER.exception("Could not update the %s dashboard", cards_dashboard.URL_PATH)
            return "failed"

    @callback
    def _note_cards_edited(self, edited: bool) -> None:
        """A repair issue (Settings > Repairs) while the cards dashboard is left alone because a person changed it; its fix flow is in
        repairs.py. Gone once the dashboard is ours again, or deleted."""
        self._cards_edited = edited
        if not edited:
            ir.async_delete_issue(self.hass, DOMAIN, "cards_dashboard_edited")
            return
        ir.async_create_issue(self.hass, DOMAIN, "cards_dashboard_edited", is_fixable=True, severity=ir.IssueSeverity.WARNING,
                              translation_key="cards_dashboard_edited")

    def cards_status(self) -> dict[str, Any]:
        """{url_path, ready, state, count, template_clashes}: whether the cards dashboard exists and is ours to write (state ready,
        missing, not_storage or edited), how many card widgets the saved panes hold, and templates two cards bring with different contents."""
        from . import cards_dashboard

        panes = list(self.pane_store.panes.values())
        count = sum(1 for p in panes for w in p.get("widgets", []) if w.get("type") == "ha_card")
        state = cards_dashboard.state(self.hass)
        if state == "ready" and self._cards_edited:
            state = "edited"
        return {"url_path": cards_dashboard.URL_PATH, "title": cards_dashboard.TITLE, "icon": cards_dashboard.ICON,
                "ready": state == "ready", "state": state, "count": count, "template_clashes": cards_dashboard.template_clashes(panes)}

    async def delete_group(self, group_id: Any) -> bool:
        async with self._lock:
            await self._groups()
            return isinstance(group_id, str) and await self.group_store.async_remove(group_id)

    async def create_pane(self, name: Any, description: Any = "", copy_from: Any = None, dashboard: Any = None,
                          dashboard_options: Any = None, orientation: Any = None) -> tuple[list[str], dict[str, Any] | None]:
        """Make a new pane, blank, a copy of an existing one, or showing a Home Assistant dashboard view (`dashboard`, like ang-day/today:
        one dashboard widget filling the pane, `dashboard_options` its look). Its id comes from the name and never changes after that."""
        if not isinstance(name, str) or not 1 <= len(name.strip()) <= 80:
            return ["name must be 1 to 80 characters"], None
        if not isinstance(description, str) or len(description) > 400:
            return ["description must be text of at most 400 characters"], None
        if copy_from is not None and dashboard is not None:
            return ["use copy_from or dashboard, not both"], None
        if orientation is not None and orientation not in panes_lib.ORIENTATIONS:
            return ["orientation must be tall or wide"], None
        if orientation is not None and copy_from is not None:
            return ["a copy keeps the shape of the pane it copies: leave orientation out"], None
        if dashboard is not None:
            problems, pane = panes_lib.dashboard_pane(dashboard, dashboard_options, orientation or "tall")
            if problems:
                return problems, None
        elif copy_from is not None:
            source = self.get_pane(copy_from) if isinstance(copy_from, str) else None
            if source is None:
                return [f"there is no pane '{copy_from}' to copy"], None
            pane = json.loads(json.dumps(source[0]))      # a deep copy, so the original is never touched
        else:
            pane = {"schema_version": 1, "id": "", "name": "", "canvas": panes_lib.canvas_for(orientation or "tall"),
                    "background": "#000000", "motion": {"widgets": "fade"}, "widgets": []}
        async with self._lock:
            pane["id"] = self._new_pane_id(name)
            pane["name"] = name.strip()
            pane["description"] = description.strip()
            errors = self._checker.check(pane)
            if errors:
                return errors, None
            if len(self.pane_store.panes) >= panes_lib.MAX_USER_PANES:
                return [f"too many saved panes (the limit is {panes_lib.MAX_USER_PANES})"], None
            await self.pane_store.async_put(pane)
            if pane["id"] in self.bindings.data["bindings"]:             # left by a deleted pane of the same name: a new pane starts unbound
                document = copy.deepcopy(self.bindings.data)
                del document["bindings"][pane["id"]]
                await self.bindings.async_set(document)
        async_dispatcher_send(self.hass, SIGNAL_PANES_CHANGED)
        return [], pane

    def _new_pane_id(self, name: str) -> str:
        """An id no pane has, including the ones this version can't read: saving over one of those would erase it for good."""
        return displays_lib.unique_id(name, set(self.pane_ids()) | set(self.pane_store.set_aside), "pane")

    async def update_pane_details(self, pane_id: str, name: Any = None, description: Any = None) -> list[str]:
        """Rename a pane or change its description. The id stays the same, so automations that use it keep working."""
        found = self.get_pane(pane_id)
        if found is None:
            return [f"there is no pane '{pane_id}'"]
        pane = json.loads(json.dumps(found[0]))
        if name is not None:
            pane["name"] = name.strip() if isinstance(name, str) else name
        if description is not None:
            pane["description"] = description.strip() if isinstance(description, str) else description
        return await self.save_pane(pane)

    async def delete_pane(self, pane_id: str) -> str | None:
        """Delete a saved pane (a shipped pane it replaced comes back). Returns the reason it cannot be, or None."""
        async with self._lock:
            if pane_id not in self.pane_store.panes:
                return "only a saved pane can be deleted" if pane_id in self.shipped else "there is no such pane"
            if pane_id not in self.shipped:
                users = [d["name"] for d in self.display_store.displays.values() if d["pane"] == pane_id]
                if users:
                    return "it is showing on " + ", ".join(users) + "; switch those displays first"
            await self.pane_store.async_remove(pane_id)
        async_dispatcher_send(self.hass, SIGNAL_PANES_CHANGED)
        if pane_id not in self.shipped:                                  # a shipped pane comes back, so a list naming it stays right
            self.hass.async_create_task(self.prune_swipe_lists())
        return None

    async def prune_swipe_lists(self) -> None:
        """Take panes Home Assistant no longer has out of every mirror's swipe lists. The lists live on the mirror, so a deleted pane
        stayed in them, and a swipe that landed on it was refused: the mirror got stuck at that end of the list. A mirror that does not
        answer now is skipped (its app skips such panes too, from app 1.1.1)."""
        known = self.pane_ids()
        for display_id, record in list(self.display_store.displays.items()):
            if not record.get("endpoint"):
                continue
            problem, status = await self.mirror_status(display_id)
            if problem:
                continue
            fixes = mirror_lib.stale_swipe_lists(status, known)
            if "panes" in fixes:
                await self.mirror_swipe_panes(display_id, fixes["panes"])
            if "up_down_panes" in fixes:
                await self.mirror_gesture_tune(display_id, {"up_down_panes": fixes["up_down_panes"]})
            if fixes:
                LOGGER.info("Removed deleted panes from the swipe lists of display %s", display_id)

    async def set_pane_bindings(self, pane_id: Any, mapping: Any) -> list[str]:
        """Replace the entities bound to ONE pane (widget id -> slot -> entity). Every other pane's bindings are left exactly as they are.
        An empty mapping (or None) clears that pane's bindings. Returns the problems; nothing is saved if there are any."""
        if not isinstance(pane_id, str) or pane_id not in self.pane_ids():
            return [f"there is no pane '{pane_id}'"]
        if mapping is not None and not isinstance(mapping, dict):
            return ["bindings must be an object: widget id -> slot -> entity id or list"]
        async with self._lock:
            document = copy.deepcopy(self.bindings.data)
            if mapping:
                document["bindings"][pane_id] = mapping
            else:
                document["bindings"].pop(pane_id, None)
            return await self.bindings.async_set(document)

    # ------------------------------------------------------------------ drafts (a pane an agent is still building)
    # An agent builds in a draft: nothing is shown on a display and nothing appears in the pane list until it finishes. Every step is
    # checked exactly like saving a pane, so a draft is always a valid pane, and finishing it saves a normal pane the person can open and
    # edit by hand in the builder. Finishing never overwrites a pane unless it is asked to (`replace`).

    MAX_DRAFTS = 10
    DRAFT_DAYS = 7

    def _drafts(self) -> dict[str, dict[str, Any]]:
        return self.draft_store.drafts if self.draft_store is not None else {}

    def _draft_summary(self, draft: dict[str, Any]) -> dict[str, Any]:
        pane = draft["pane"]
        return {
            "draft": draft["id"], "name": pane.get("name", ""), "description": pane.get("description", ""),
            "widgets": [{"id": w["id"], "type": w["type"], "name": w.get("name", w["id"]), "x": w["x"], "y": w["y"], "w": w["w"], "h": w["h"]} for w in pane.get("widgets", [])],
            "theme": pane.get("theme"), "edits": draft.get("target"), "created": draft.get("created"), "updated": draft.get("updated"),
        }

    def list_drafts(self) -> list[dict[str, Any]]:
        return [self._draft_summary(d) for d in self._drafts().values()]

    def get_draft(self, draft_id: Any) -> dict[str, Any] | None:
        draft = self._drafts().get(draft_id) if isinstance(draft_id, str) else None
        if draft is None:
            return None
        return {**self._draft_summary(draft), "pane": copy.deepcopy(draft["pane"]), "bindings": copy.deepcopy(draft["bindings"])}

    async def start_draft(self, name: Any = None, description: Any = "", copy_from: Any = None, edit: Any = None) -> tuple[list[str], dict[str, Any] | None]:
        """Start a draft: blank, a copy of a pane (`copy_from`), or a working copy of a pane you want to change (`edit`)."""
        if self.draft_store is None:
            return ["drafts are not available"], None
        if copy_from is not None and edit is not None:
            return ["use copy_from or edit, not both"], None
        source_id = edit if edit is not None else copy_from
        source = self.get_pane(source_id) if isinstance(source_id, str) else None
        if source_id is not None and source is None:
            return [f"there is no pane '{source_id}'"], None
        if source is None and (not isinstance(name, str) or not 1 <= len(name.strip()) <= 80):
            return ["name the new pane (1 to 80 characters)"], None
        if not isinstance(description, str) or len(description) > 400:
            return ["description must be text of at most 400 characters"], None
        async with self._lock:
            cutoff = (datetime.now(timezone.utc) - timedelta(days=self.DRAFT_DAYS)).isoformat()
            stale = [d for d, rec in self._drafts().items() if rec.get("updated", rec.get("created", "")) < cutoff]
            for draft_id in stale:
                del self.draft_store.drafts[draft_id]
            if len(self._drafts()) >= self.MAX_DRAFTS:
                return [f"there are already {self.MAX_DRAFTS} drafts. Finish or discard one first (list_drafts shows them)"], None
            draft_id = "d_" + uuid.uuid4().hex[:8]
            if source is not None:
                pane = copy.deepcopy(source[0])
                bindings = copy.deepcopy(self.bindings.data["bindings"].get(source_id, {}))
                if isinstance(name, str) and name.strip():
                    pane["name"] = name.strip()
                elif edit is None:
                    pane["name"] = f"{pane.get('name', source_id)} (copy)"
            else:
                pane = {"schema_version": 1, "id": "", "name": name.strip(), "canvas": {"width": panes_lib.CANVAS_WIDTH, "height": panes_lib.CANVAS_HEIGHT},
                        "background": "#000000", "motion": {"widgets": "fade"}, "widgets": []}
                bindings = {}
            pane["id"] = draft_id
            if description.strip():
                pane["description"] = description.strip()
            problems = self._checker.check(pane)
            if problems:
                return problems, None
            now = datetime.now(timezone.utc).isoformat()
            self.draft_store.drafts[draft_id] = {"id": draft_id, "target": edit if edit is not None else None, "pane": pane, "bindings": bindings, "created": now, "updated": now}
            await self.draft_store.async_save()
            return [], self._draft_summary(self.draft_store.drafts[draft_id])

    async def edit_draft(self, draft_id: Any, action: str, **args: Any) -> tuple[list[str], dict[str, Any] | None]:
        """Change a draft with one step. Actions: add_widget, update_widget, place_widget, remove_widget, align_widgets, bind_widget, set_pane.
        The step is refused with its reasons (and the draft left as it was) if the result would not be a valid pane."""
        ops = widget_ops
        async with self._lock:
            draft = self._drafts().get(draft_id) if isinstance(draft_id, str) else None
            if draft is None:
                return [f"there is no draft '{draft_id}' (list_drafts shows yours)"], None
            pane, bindings = draft["pane"], draft["bindings"]
            widget: dict[str, Any] | None = None
            added: list[str] = []
            try:
                if action == "add_widget":
                    entities = args.pop("entities", None)
                    pane, widget = ops.add_widget(pane, args.pop("type", None), self.registry, **args)
                    if entities is not None:
                        if not isinstance(entities, dict):
                            raise ops.OpError("entities must be an object: slot name -> entity id (or list)")
                        for slot, value in entities.items():
                            bindings = ops.bind(pane, bindings, self.registry, widget["id"], slot, value)
                elif action == "add_group":
                    saved = (await self._groups()).get(args.get("group")) if isinstance(args.get("group"), str) else None
                    if saved is None:
                        names = ", ".join(f"{g['id']} ({g['name']})" for g in sorted((await self._groups()).values(), key=lambda g: g["id"])) or "none yet"
                        raise ops.OpError(f"there is no saved group '{args.get('group')}'. Saved groups: {names}")
                    pane, bindings, added = ops.add_group(pane, bindings, saved)
                elif action == "update_widget":
                    pane, widget = ops.update_widget(pane, args.pop("widget", None), **args)
                elif action == "place_widget":
                    pane, widget = ops.place_widget(pane, args.pop("widget", None), **args)
                elif action == "remove_widget":
                    gone = args.get("widget")
                    pane = ops.remove_widget(pane, gone)
                    bindings = {k: v for k, v in bindings.items() if k != gone}
                elif action == "align_widgets":
                    pane = ops.align_widgets(pane, args.get("widgets"), args.get("mode"))
                elif action == "bind_widget":
                    widget_id = args.get("widget")
                    bindings = ops.bind(pane, bindings, self.registry, widget_id, args.get("slot"), args.get("entity"))
                    widget = pane["widgets"][ops.widget_index(pane, widget_id)]
                elif action == "set_pane":
                    pane = ops.set_pane_fields(pane, **args)
                else:
                    return [f"unknown step '{action}'"], None
            except ops.OpError as error:
                return error.problems, None
            problems = self._checker.check(pane)
            if not problems:
                problems = bindings_lib.validate(bindings_lib.wrap({pane["id"]: bindings}))
            if not problems:
                # bindings that point at a widget that no longer exists are dropped, so a draft never keeps stale entities
                ids = {w["id"] for w in pane["widgets"]}
                bindings = {k: v for k, v in bindings.items() if k in ids}
            if problems:
                return problems, None
            draft["pane"], draft["bindings"] = pane, bindings
            draft["updated"] = datetime.now(timezone.utc).isoformat()
            await self.draft_store.async_save()
            summary = self._draft_summary(draft)
            result: dict[str, Any] = {"draft": draft_id, "widgets": summary["widgets"]}
            if action == "add_group":
                result["added"] = added
            if widget is not None:
                result["widget"] = copy.deepcopy(widget)
                result["bindings"] = copy.deepcopy(bindings.get(widget["id"], {}))
            return [], result

    async def finish_draft(self, draft_id: Any, replace: Any = False) -> tuple[list[str], dict[str, Any] | None]:
        """Save a draft as a real pane. A new pane by default (its id comes from the name); with `replace`, a draft made with `edit` overwrites that pane."""
        draft = self._drafts().get(draft_id) if isinstance(draft_id, str) else None
        if draft is None:
            return [f"there is no draft '{draft_id}' (list_drafts shows yours)"], None
        if replace and not draft.get("target"):
            return ["only a draft started with `edit` can replace a pane. Finish it without `replace` to save it as a new pane"], None
        pane = copy.deepcopy(draft["pane"])
        bindings = copy.deepcopy(draft["bindings"])
        if replace:
            pane_id = draft["target"]
        else:
            pane_id = self._new_pane_id(pane["name"])
        pane["id"] = pane_id
        problems = self._checker.check(pane) or bindings_lib.validate(bindings_lib.wrap({pane_id: bindings}))
        if problems:
            return problems, None
        problems = await self.save_pane(pane)
        if problems:
            return problems, None
        problems = await self.set_pane_bindings(pane_id, bindings)
        if problems:
            return [f"the pane was saved but its entities were not: {'; '.join(problems[:5])}"], None
        async with self._lock:
            self.draft_store.drafts.pop(draft_id, None)
            await self.draft_store.async_save()
        return [], {"pane": pane_id, "name": pane["name"], "widgets": len(pane["widgets"]), "replaced": bool(replace),
                    "next": "Open Lemon Glass Panes in the sidebar to see it and edit it by hand, or show it on a display with show_pane."}

    async def discard_draft(self, draft_id: Any) -> bool:
        async with self._lock:
            if self.draft_store is None or not isinstance(draft_id, str) or draft_id not in self.draft_store.drafts:
                return False
            del self.draft_store.drafts[draft_id]
            await self.draft_store.async_save()
            return True

    # ------------------------------------------------------------------ media (uploaded images and videos)

    def media_dir(self) -> Path:
        return Path(self.hass.config.path(DOMAIN, "media"))

    def get_media(self, media_id: str) -> dict[str, Any] | None:
        return self.media_store.media.get(media_id) if media_lib.is_valid_id(media_id) else None

    def media_path(self, media_id: str) -> Path | None:
        record = self.get_media(media_id)
        return self.media_dir() / f"{record['id']}.{record['ext']}" if record else None

    def media_url(self, media_id: str) -> str:
        """An expiring signed address for one file, so a display can load it without a login. Tied to Home Assistant's read-only
        content user, so it opens nothing but media files."""
        return async_sign_path(self.hass, f"/api/{DOMAIN}/media/{media_id}", timedelta(days=7), use_content_user=True)

    def public_media(self, record: dict[str, Any]) -> dict[str, Any]:
        return {"id": record["id"], "name": record["name"], "kind": record["kind"], "size": record["size"],
                "created": record["created"], "url": self.media_url(record["id"])}

    def list_media(self) -> list[dict[str, Any]]:
        records = sorted(self.media_store.media.values(), key=lambda r: r["created"], reverse=True)
        return [self.public_media(r) for r in records]

    async def media_users(self, media_id: str) -> list[str]:
        """Names of the saved panes, unfinished drafts and saved sets that use this file."""
        users = [(p["name"], p) for p in self.pane_store.panes.values()]
        users += [(f"the draft {d['pane'].get('name') or d_id}", d["pane"]) for d_id, d in self._drafts().items()]
        users += [(f"the saved set {g['name']}", g) for g in (await self._groups()).values()]
        return [name for name, holder in users if any(media_id in widget_media(w) for w in holder.get("widgets", []))]

    # ------------------------------------------------------------------ photos (slideshow) and entity pictures

    def photo_roots(self) -> dict[str, Path]:
        """Home Assistant's media folders by name ("local" is /media on Home Assistant OS; network storage mounts appear under it too)."""
        dirs = getattr(self.hass.config, "media_dirs", None) or {}
        roots = {name: Path(path) for name, path in dirs.items()}
        return roots or {"local": Path(self.hass.config.path("media"))}

    def photo_location(self, folder: Any) -> tuple[Path, str]:
        """(media folder, folder inside it) for what was typed. The first part may name a media folder ("local/photos");
        otherwise the first media folder is used."""
        roots = self.photo_roots()
        text = str(folder or "").replace("\\", "/").strip().strip("/")
        head, _, rest = text.partition("/")
        if head in roots:
            return roots[head], rest
        return next(iter(roots.values())), text

    def photo_cache_dir(self) -> Path:
        return Path(self.hass.config.path(DOMAIN, "cache"))

    def photo_url(self, folder: Any, name: str, w: int, h: int) -> str:
        """An expiring signed address for one photo at one size (a display loads it without a login; it opens nothing else)."""
        query = urlencode({"folder": str(folder or ""), "name": name, "w": w, "h": h})
        return async_sign_path(self.hass, f"/api/{DOMAIN}/photo?{query}", timedelta(days=7), use_content_user=True)

    async def list_slideshow(self, folder: Any, w: Any, h: Any, name: Any = None) -> dict[str, Any]:
        """The photos in a folder as signed addresses sized for a widget of w by h. {"items": [...]} or a "problem".
        With `name`, only that one photo (a pane's single background photo): "photo_not_found" when the folder has no such photo."""
        root, rel = self.photo_location(folder)
        names = await self.hass.async_add_executor_job(photos_lib.list_photos, root, rel)
        if names is None:
            return {"items": [], "count": 0, "problem": "folder_not_found"}
        if name:
            names = [n for n in names if n == name]
            if not names:
                return {"items": [], "count": 0, "problem": "photo_not_found"}
        w, h = photos_lib.bucket(w), photos_lib.bucket(h)
        return {"items": [self.photo_url(folder, n, w, h) for n in names], "names": names, "count": len(names)}

    async def photo_file(self, folder: Any, name: Any, w: Any, h: Any) -> Path | None:
        """The shrunk copy of one photo (made now when it is not cached yet). None when there is no such photo.
        Raises ValueError when the file is not a readable picture."""
        root, rel = self.photo_location(folder)
        w, h = photos_lib.bucket(w), photos_lib.bucket(h)
        cache = self.photo_cache_dir()

        def work() -> Path | None:
            path = photos_lib.resolve_photo(root, rel, name)
            if path is None:
                return None
            fresh = not (cache / photos_lib.cache_name(path, w, h)).is_file()
            result = photos_lib.resized_file(path, cache, w, h)
            if fresh:
                photos_lib.prune(cache)
            return result

        async with self._photo_lock:
            return await self.hass.async_add_executor_job(work)

    # ------------------------------------------------------------------ entities an agent may look up (entity_lookup.py)

    def entity_rows(self) -> list[dict[str, Any]]:
        """Every visible entity as {entity_id, name, area_id, area, device_class}: no states. Hidden and disabled entities are left out."""
        from homeassistant.helpers import area_registry as ar
        from homeassistant.helpers import device_registry as dr

        entities, devices, areas = er.async_get(self.hass), dr.async_get(self.hass), ar.async_get(self.hass)
        rows = []
        for state in self.hass.states.async_all():
            entry = entities.async_get(state.entity_id)
            if entry is not None and (entry.hidden_by or entry.disabled_by):
                continue
            area_id = entry.area_id if entry is not None else None
            if area_id is None and entry is not None and entry.device_id:
                device = devices.async_get(entry.device_id)
                area_id = device.area_id if device is not None else None
            area = areas.async_get_area(area_id) if area_id else None
            rows.append({"entity_id": state.entity_id, "name": state.name, "area_id": area_id, "area": area.name if area else None,
                         "device_class": state.attributes.get("device_class")})
        return rows

    # ------------------------------------------------------------------ news feeds (the rss widget), fetched here, never by a display

    async def widget_feed(self, pane_id: Any, widget_id: Any, url: Any = None, may_use_url: bool = False) -> tuple[str | None, dict[str, Any] | None]:
        """The stories for one `rss` widget of a saved (or shipped, or previewed) pane: (problem, {title, items, hash, fetched, problem}).
        The feed address is the widget's own `url` option. Only an administrator (the builder, for a widget not saved yet) may pass `url`."""
        if url and may_use_url:
            options = {"url": url}
            if isinstance(pane_id, str) and isinstance(widget_id, str) and (found := self.get_pane(pane_id)):
                widget = next((w for w in found[0].get("widgets", []) if w.get("id") == widget_id), None)
                options = {**((widget or {}).get("options") or {}), "url": url}
        else:
            found = self.get_pane(pane_id) if isinstance(pane_id, str) else None
            if found is None:
                return f"there is no pane '{pane_id}'", None
            widget = next((w for w in found[0].get("widgets", []) if w.get("id") == widget_id), None)
            if widget is None or widget.get("type") != "rss":
                return f"pane '{pane_id}' has no news feed widget '{widget_id}'", None
            options = widget.get("options") or {}
        if self.feed_cache is None:
            from .feed_cache import FeedCache

            self.feed_cache = FeedCache(self.hass)
        return None, await self.feed_cache.get(options.get("url"), options.get("refresh_minutes"))

    def picture_url(self, entity_id: str, w: Any, h: Any) -> str:
        query = urlencode({"entity": entity_id, "w": photos_lib.bucket(w), "h": photos_lib.bucket(h)})
        # an hour, not days: this is a live picture (a camera's included), so a copied or logged link must stop working soon. The players ask
        # for a fresh link before then (the web player keeps one for 45 minutes, the native one asks on every fetch)
        return async_sign_path(self.hass, f"/api/{DOMAIN}/picture?{query}", PICTURE_LINK_LIFE, use_content_user=True)

    async def entity_picture(self, entity_id: str, w: Any, h: Any) -> bytes | None:
        """The current picture of an image or camera entity, or the cover art of a media player, shrunk to w by h as a JPEG. None when the entity
        gives no picture now. (A full-size cover decodes to several MB on the mirror, so Now playing asks for the size it draws.)
        Raises ValueError when what it gave is not a readable picture."""
        from homeassistant.exceptions import HomeAssistantError

        if not photos_lib.is_picture_entity(entity_id):
            return None
        w, h = photos_lib.bucket(w), photos_lib.bucket(h)
        if entity_id.split(".")[0] not in self.hass.config.components:       # the camera or image integration is not set up here
            return None
        try:
            if entity_id.startswith("camera."):
                from homeassistant.components import camera

                content = (await camera.async_get_image(self.hass, entity_id, 10, w, h)).content
            elif entity_id.startswith("media_player."):
                from homeassistant.components.media_player.const import DATA_COMPONENT

                player = self.hass.data[DATA_COMPONENT].get_entity(entity_id)
                content = (await player.async_get_media_image())[0] if player is not None else None
            else:
                from homeassistant.components import image

                content = (await image.async_get_image(self.hass, entity_id)).content
        except (HomeAssistantError, asyncio.TimeoutError, KeyError, ImportError, AttributeError):
            return None
        if not content:
            return None
        async with self._photo_lock:
            return await self.hass.async_add_executor_job(photos_lib.shrink, content, w, h)


    def _ingest(self, file_id: str, media_id: str) -> dict[str, Any]:
        from homeassistant.components.file_upload import process_uploaded_file

        with process_uploaded_file(self.hass, file_id) as path:        # removes the temporary upload afterwards
            return media_lib.ingest(path, self.media_dir(), media_id)

    async def add_media(self, file_id: Any, name: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Take a file uploaded through Home Assistant's upload endpoint into the media library. Returns (problem, record)."""
        if not isinstance(file_id, str) or not file_id:
            return "no file was given", None
        label = (name.strip() if isinstance(name, str) else "")[:80] or "Untitled"
        async with self._lock:
            if len(self.media_store.media) >= media_lib.MAX_MEDIA:
                return f"too many files (the limit is {media_lib.MAX_MEDIA}); delete some first", None
            media_id = media_lib.new_id(set(self.media_store.media))
            try:
                info = await self.hass.async_add_executor_job(self._ingest, file_id, media_id)
            except ValueError as err:
                return str(err), None
            record = {**info, "name": label, "created": datetime.now(timezone.utc).isoformat()}
            await self.media_store.async_put(record)
        return None, self.public_media(record)

    async def delete_media(self, media_id: str) -> str | None:
        """Delete an uploaded file. Returns the reason it cannot be deleted, or None."""
        record = self.get_media(media_id)
        if record is None:
            return "there is no such file"
        users = await self.media_users(media_id)
        if users:
            return "it is used by " + ", ".join(users) + "; change those first"
        path = self.media_path(media_id)
        async with self._lock:
            await self.media_store.async_remove(media_id)
        if path is not None:
            await self.hass.async_add_executor_job(lambda: path.unlink(missing_ok=True))
        return None

    # ------------------------------------------------------------------ displays

    def _public(self, display_id: str) -> dict[str, Any]:
        record = self.display_store.displays[display_id]
        registry = er.async_get(self.hass)
        entity_id = registry.async_get_entity_id("select", DOMAIN, f"{DOMAIN}_{display_id}")
        # the display's own entities, so the builder's Settings page reads and writes the same entities as the device page (HA parity),
        # and the player can follow "someone there" and the update style. Missing ones (no mirror yet) are left out.
        entities = {name: eid for name, (platform, suffix) in self.DISPLAY_ENTITIES.items()
                    if (eid := registry.async_get_entity_id(platform, DOMAIN, f"{DOMAIN}_{display_id}_{suffix}"))}
        return {"id": display_id, "name": record["name"], "timezone": record.get("timezone"), "pane": record["pane"], "entity_id": entity_id,
                "update_style": record.get("update_style") or "live", "fade_in": record.get("fade_in") or "off", "entities": entities,
                "presence_sensor": record.get("presence_sensor"),
                "walk_up_pane": record.get("walk_up_pane"), "walk_up_after": record.get("walk_up_after") or 2,
                # Home Assistant's own zone: a display with no zone of its own shows times in this one (read live, so a change follows)
                "ha_timezone": self.hass.config.time_zone,
                "has_login": bool(record.get("login_user_id")),
                # Only yes/no answers: the mirror's address is shown to administrators by the mirror commands, and the key is never shown
                "has_mirror": bool(record.get("endpoint")), "key_set": bool(record.get("key"))}

    # name -> (platform, unique-id suffix) of each display entity the builder and the player use (mirror_entities.unique_id)
    DISPLAY_ENTITIES = {
        "screen": ("switch", "screen"), "screen_mode": ("select", "screen_mode"),
        "quiet_start": ("time", "quiet_start"), "quiet_end": ("time", "quiet_end"), "brightness": ("number", "brightness"),
        "presence": ("switch", "presence"), "someone_there": ("binary_sensor", "someone_there"),
        "presence_sensitivity": ("select", "presence_sensitivity"), "presence_hold": ("select", "presence_hold"),
        "update_style": ("select", "update_style"), "fade_in": ("select", "fade_in"),
        "screen_follows_presence": ("switch", "screen_follows_presence"), "away_brightness": ("number", "away_brightness"),
        "swipe_between_panes": ("switch", "swipe_between_panes"),
        "startup_logo": ("switch", "startup_logo"), "orientation": ("select", "orientation"),
        "button_tap": ("select", "button_tap"), "button_double": ("select", "button_double"), "button_hold": ("select", "button_hold"),
        "walk_up_pane": ("select", "walk_up_pane"), "walk_up_after": ("select", "walk_up_after"),
        "screen_player": ("media_player", "screen"), "speaker": ("media_player", "audio"), "app_update": ("update", "app_update"),
        "brightness_now": ("sensor", "brightness_now"), "room_light": ("sensor", "room_light"), "voice": ("switch", "voice"), "bluetooth_proxy": ("switch", "bluetooth_proxy"),
        "wake_word": ("switch", "wake_word"), "wake_chime": ("switch", "wake_chime"), "music_player": ("switch", "music_player"), "page_loaded": ("binary_sensor", "page_loaded"),
        "memory_available": ("sensor", "memory_available"), "app_memory": ("sensor", "app_memory"),
        "app_uptime": ("sensor", "app_uptime"), "app_version": ("sensor", "app_version"), "clock_behind": ("sensor", "clock_behind"),
        "reload_page": ("button", "reload_page"),
    }

    def list_displays(self) -> list[dict[str, Any]]:
        return [self._public(i) for i in sorted(self.display_store.displays)]

    def get_display(self, display_id: str) -> dict[str, Any] | None:
        return self._public(display_id) if display_id in self.display_store.displays else None

    def _default_pane(self) -> str:
        ids = self.pane_ids()
        return DEFAULT_PANE if DEFAULT_PANE in ids else ids[0]

    async def save_display(self, data: Any) -> tuple[list[str], dict[str, Any] | None]:
        """Create a display, or update one that has the given id. Only the fields given are changed.

        `endpoint` (the mirror's address) may be given here. The mirror's `key` may NOT: it is set only through mirror_connect
        (the builder's websocket command), so it never passes through a service call, an automation or an agent."""
        if isinstance(data, dict) and "key" in data:
            return ["the mirror key cannot be set here; use the builder's Connect a mirror form"], None
        errors = displays_lib.validate_fields(data)
        if errors:
            return errors, None
        async with self._lock:
            existing = self.display_store.displays
            display_id = data.get("id")
            is_new = display_id is None or display_id not in existing
            if is_new:
                if "name" not in data:
                    return ["a new display needs a name"], None
                if len(existing) >= displays_lib.MAX_DISPLAYS:
                    return [f"too many displays (the limit is {displays_lib.MAX_DISPLAYS})"], None
                if display_id in self.display_store.set_aside:      # a record this version can't read keeps its id (and its login)
                    return [f"a display '{display_id}' is kept from another version; choose another id"], None
                display_id = display_id or displays_lib.unique_id(data["name"], set(existing) | set(self.display_store.set_aside))
                record = {"name": data["name"].strip(), "timezone": data.get("timezone") or None,
                          "pane": data.get("pane") or self._default_pane()}
                if data.get("endpoint"):
                    record["endpoint"] = mirror_lib.parse_endpoint(data["endpoint"])[0]
            else:
                record = dict(existing[display_id])
                if "name" in data:
                    record["name"] = data["name"].strip()
                if "timezone" in data:
                    record["timezone"] = data["timezone"] or None
                if "pane" in data:
                    record["pane"] = data["pane"]
                if "endpoint" in data:
                    self._set_endpoint(display_id, record, data["endpoint"])
            if data.get("update_style"):
                record["update_style"] = data["update_style"]
            if data.get("fade_in"):
                record["fade_in"] = data["fade_in"]
            if "presence_sensor" in data:                      # given empty: back to the camera alone
                record["presence_sensor"] = data["presence_sensor"] or None
            if "walk_up_pane" in data:                         # given empty: stay on the same pane when someone walks up
                if data["walk_up_pane"] and data["walk_up_pane"] not in self.pane_ids():
                    return [f"pane '{data['walk_up_pane']}' does not exist"], None
                if data["walk_up_pane"]:
                    record["walk_up_pane"] = data["walk_up_pane"]
                else:
                    record.pop("walk_up_pane", None)
            if data.get("walk_up_after") is not None:
                record["walk_up_after"] = data["walk_up_after"]
            if record["pane"] not in self.pane_ids():
                return [f"pane '{record['pane']}' does not exist"], None
            existing[display_id] = record
            await self.display_store.async_save()
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_ADDED if is_new else SIGNAL_DISPLAY_UPDATED, display_id)
        return [], self._public(display_id)

    @callback
    def _forget_offline(self, display_id: str) -> None:
        ir.async_delete_issue(self.hass, DOMAIN, f"mirror_offline_{display_id}")
        self._last_seen.pop(display_id, None)

    def _set_endpoint(self, display_id: str, record: dict[str, Any], endpoint: Any) -> None:
        """Set or clear a record's mirror address. A different address drops the saved key, so a key made for one device is never
        sent to another; an empty address removes both."""
        new = mirror_lib.parse_endpoint(endpoint)[0] if endpoint else None
        if new != record.get("endpoint"):
            record.pop("key", None)
            self._forget_offline(display_id)           # "offline" was about the old address
        if new:
            record["endpoint"] = new
        else:
            record.pop("endpoint", None)

    async def delete_display(self, display_id: str) -> bool:
        async with self._lock:
            if display_id not in self.display_store.displays:
                return False
            await self._remove_login(self.display_store.displays[display_id])        # its login goes with it
            del self.display_store.displays[display_id]
            await self.display_store.async_save()
        self._forget_offline(display_id)
        await self._end_preview(display_id)          # their timers would run on, and a new display of the same name would inherit them
        await self.hide_camera(display_id)
        self._pictures.pop(display_id, None)
        self.mirror_events.stop(display_id)
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_REMOVED, display_id)
        return True

    # ------------------------------------------------------------------ a display's own login
    # A display needs to read states and calendars, so it signs in as a user. Each display gets its OWN dedicated user (read-only, and
    # it can only sign in from the home network) with one long-lived token, shown once to the person who asked for it. Revoking removes
    # the user, which ends every token it had. It can read every entity and control none; the one change it makes is its own pane.

    async def _remove_login(self, record: dict[str, Any]) -> None:
        await remove_login_user(self.hass, record)

    async def create_display_login(self, display_id: str, keep_previous: bool = False) -> tuple[str | None, dict[str, Any] | None]:
        """Make (or replace) the display's login. Returns (problem, {"token", "user", "previous_user_id"}). The token is not kept anywhere.

        Normally the old login is removed first, so its token stops working at once. With `keep_previous` it is left alone and its user id
        is returned, so the caller can remove it once the new token has really reached the display (see pair_mirror)."""
        async with self._lock:
            record = self.display_store.displays.get(display_id)
            if record is None:
                return f"there is no display '{display_id}'", None
            previous = record.get("login_user_id") if keep_previous else None
            if not keep_previous:
                await self._remove_login(record)                  # replacing: the old token stops working
            # read-only: it can see everything a pane shows and change nothing in the house; the one change it makes, the pane it shows
            # after a swipe, goes through Glass Panes' own address for its own display only (api.DisplayPaneView)
            user = await self.hass.auth.async_create_user(f"Lemon Glass Panes: {record['name']}"[:80], group_ids=[GROUP_ID_READ_ONLY], local_only=True)
            try:
                refresh = await self.hass.auth.async_create_refresh_token(
                    user, client_name=f"Lemon Glass Panes display {display_id}", token_type=TOKEN_TYPE_LONG_LIVED_ACCESS_TOKEN,
                    access_token_expiration=timedelta(days=3650))
                token = self.hass.auth.async_create_access_token(refresh)
            except Exception:
                await self.hass.auth.async_remove_user(user)
                raise
            record["login_user_id"] = user.id
            await self.display_store.async_save()
        return None, {"token": token, "user": user.name, "previous_user_id": previous}

    async def _settle_login(self, display_id: str, login: dict[str, Any], delivered: bool) -> None:
        """After a pairing that kept the old login: once the new token was delivered the old user goes; if not, the new user goes and the
        old login is put back, so a failed pairing leaves the display exactly as it was."""
        async with self._lock:
            record = self.display_store.displays.get(display_id)
            if record is None:                       # deleted while pairing: that removed the new login, so the old one goes here
                await remove_user_by_id(self.hass, login.get("previous_user_id"))
                return
            new_id = record.get("login_user_id")
            if delivered:
                await remove_user_by_id(self.hass, login.get("previous_user_id"))
            else:
                await remove_user_by_id(self.hass, new_id)
                if login.get("previous_user_id"):
                    record["login_user_id"] = login["previous_user_id"]
                else:
                    record.pop("login_user_id", None)
            await self.display_store.async_save()

    async def revoke_display_login(self, display_id: str) -> str | None:
        async with self._lock:
            record = self.display_store.displays.get(display_id)
            if record is None:
                return f"there is no display '{display_id}'"
            await self._remove_login(record)
            await self.display_store.async_save()
        return None

    def display_login_user(self, display_id: str) -> str | None:
        """The HA user id of a display's own login, or None (no such display, or no login)."""
        record = self.display_store.displays.get(display_id)
        return record.get("login_user_id") if record else None

    def display_gesture(self, display_id: str, gesture: Any) -> str | None:
        """A mirror says a gesture was made in front of it (a swipe left, right, up or down): the display's Gesture event entity
        fires, for automations. Only the word arrives, never a number or a picture. Returns the reason it cannot, or None."""
        if display_id not in self.display_store.displays:
            return f"there is no display '{display_id}'"
        if gesture not in mirror_lib.GESTURES:
            return "gesture must be one of " + ", ".join(mirror_lib.GESTURES)
        async_dispatcher_send(self.hass, SIGNAL_GESTURE, display_id, gesture)
        return None

    async def set_display_pane(self, display_id: str, pane_id: str) -> str | None:
        """Make a display show a pane. Returns the reason it cannot, or None."""
        if display_id not in self.display_store.displays:
            return f"there is no display '{display_id}'"
        if pane_id not in self.pane_ids():
            return f"there is no pane '{pane_id}'"
        preview = self._previews.pop(display_id, None)          # choosing a pane ends a running preview, so it is not stuck behind it
        if preview and preview.get("unsub"):
            preview["unsub"]()
        async with self._lock:
            if self.display_store.displays[display_id]["pane"] != pane_id:
                self.display_store.displays[display_id]["pane"] = pane_id
                await self.display_store.async_save()
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)
        return None

    async def step_display_pane(self, display_id: str, forward: bool) -> tuple[str | None, str | None]:
        """Show the next (or previous) pane, the way a swipe or the Gen 2 button steps: through the mirror's Pane order (the list it keeps
        as swipe_panes, read from its status) or, with no list or no mirror, every pane in the pane selector's order. Wraps around.
        Returns (problem, the pane now shown)."""
        if display_id not in self.display_store.displays:
            return f"there is no display '{display_id}'", None
        order = self.pane_ids()
        chosen: list[str] = []
        _problem, status = await self.mirror_status_cached(display_id)      # a problem here = no mirror set up: every pane
        if isinstance(status, dict) and status.get("ok"):
            listed = mirror_lib.swipe_panes(((status.get("presence") or {}).get("settings") or {}).get("swipe_panes"))
            chosen = [p for p in (listed or []) if p in order]
        target = mirror_lib.step_pane(chosen or order, self.display_store.displays[display_id]["pane"], forward)
        if target is None:
            return "there are no panes to step through", None
        return await self.set_display_pane(display_id, target), target

    # ------------------------------------------------------------------ a display's mirror (the Mirror Kiosk app's control server)
    # Home Assistant makes these calls (see mirror.py). Every method returns (problem, result): `problem` is set when the request itself
    # cannot be done (no such display, no mirror set up, a value out of range, not confirmed); otherwise `result` is a dict with
    # "ok" True/False, and on False an "error" text for when the mirror itself could not be reached or said no. Nothing here raises
    # for a mirror problem, and nothing returned contains the key (it is also scrubbed from every text as a last line of defence).

    async def mirror_connect(self, display_id: str, endpoint: Any, key: Any = None, clear_key: bool = False) -> str | None:
        """Set, change or remove the mirror address (an empty address disconnects) and, optionally, the key. Returns a problem or None."""
        if not isinstance(endpoint, str):
            return "the address must be text"
        if endpoint.strip():
            problem = mirror_lib.parse_endpoint(endpoint)[1]
            if problem:
                return f"endpoint: {problem}"
        if key is not None:
            problem = mirror_lib.key_problem(key, new=True)
            if problem:
                return problem
        async with self._lock:
            record = self.display_store.displays.get(display_id)
            if record is None:
                return f"there is no display '{display_id}'"
            self._set_endpoint(display_id, record, endpoint.strip())          # a different address drops the old key
            if clear_key or not record.get("endpoint"):
                record.pop("key", None)
            if key is not None and record.get("endpoint"):
                record["key"] = key
            await self.display_store.async_save()
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)
        return None

    async def pair_mirror(self, display_id: Any, endpoint: Any, code: Any, base_url: Any) -> str | None:
        """Set a mirror up from the code it shows on its screen. Returns the problem, or None when it worked.

        1. the mirror is asked whether the code is right (nothing changes yet), so a typo cannot cost a working display its login;
        2. Home Assistant makes the display's login and sends the mirror its page address, the login token and a new control key, all
           straight over the home network: the token is never shown to the builder and never put in a log or an answer;
        3. the mirror's address and key are remembered, like the Connect a mirror form does.

        The display's previous login (if it had one) is only removed once the mirror has the new one, so a pairing that fails halfway leaves
        a working display working."""
        record = self.display_store.displays.get(display_id) if isinstance(display_id, str) else None
        if record is None:
            return f"there is no display '{display_id}'"
        problem = mirror_lib.code_problem(code)
        if problem:
            return problem
        if (not isinstance(endpoint, str) or not endpoint.strip()) and record.get("endpoint"):
            endpoint = record["endpoint"]          # pairing again: the mirror's address stays the one Home Assistant already has
        address, problem = mirror_lib.parse_endpoint(endpoint)
        if problem:
            return f"mirror address: {problem}"
        player, problem = mirror_lib.player_url(base_url, display_id)
        if problem:
            return problem
        digits = mirror_lib.clean_code(code)
        try:
            await mirror.call(self.hass, address, None, "/pair", {"code": digits, "check": 1})
        except mirror.MirrorError as err:
            return str(err)
        problem, login = await self.create_display_login(display_id, keep_previous=True)        # the old login keeps working until this one is delivered
        if problem or login is None:
            return problem or "could not make the display's login"
        key = secrets.token_urlsafe(24)
        try:
            if await mirror.learn(self.hass, address, record.get("key") if record.get("endpoint") == address else None):
                # the login and the new key travel in headers, never in the address (app and Linux kiosk with `key_header`)
                await mirror.call(self.hass, address, None, "/pair", {"code": digits, "url": player},
                                  headers={mirror.TOKEN_HEADER: login["token"], mirror.KEY_HEADER: key})
            else:
                await mirror.call(self.hass, address, None, "/pair", {"code": digits, "url": player, "token": login["token"], "key": key})
        except mirror.MirrorError as err:
            await self._settle_login(display_id, login, delivered=False)
            return str(err)
        except BaseException:
            await self._settle_login(display_id, login, delivered=False)
            raise
        await self._settle_login(display_id, login, delivered=True)
        async with self._lock:
            record = self.display_store.displays.get(display_id)
            if record is not None:
                self._set_endpoint(display_id, record, address)
                record["key"] = key
                await self.display_store.async_save()
        async_dispatcher_send(self.hass, SIGNAL_DISPLAY_UPDATED, display_id)
        return None

    def _mirror_target(self, display_id: Any) -> tuple[str | None, str | None, str | None]:
        record = self.display_store.displays.get(display_id) if isinstance(display_id, str) else None
        if record is None:
            return f"there is no display '{display_id}'", None, None
        if not record.get("endpoint"):
            return "this display has no mirror set up; connect one first", None, None
        return None, record["endpoint"], record.get("key")

    def _mirror_lock(self, display_id: str) -> asyncio.Lock:
        return self._mirror_locks.setdefault(display_id, asyncio.Lock())

    async def _mirror_run(self, display_id: Any, work) -> tuple[str | None, dict[str, Any] | None]:
        """Run `work(endpoint, key)` against the display's mirror; a mirror problem becomes {"ok": False, "error": text}."""
        problem, endpoint, key = self._mirror_target(display_id)
        if problem:
            return problem, None
        try:
            result = await work(endpoint, key)
        except mirror.MirrorError as err:
            result = {"ok": False, "error": str(err)}
        except Exception as err:  # noqa: BLE001  never raise into the caller; log only the kind of error (its text can hold the address)
            LOGGER.warning("Talking to the mirror of display %s failed unexpectedly (%s)", display_id, type(err).__name__)
            result = {"ok": False, "error": "Something unexpected went wrong talking to the mirror (see the Home Assistant log)."}
        return None, mirror_lib.scrub(result, key)

    # ------------------------------------------------------------------ audio (the mirror's own speaker, as a media player)

    AUDIO_PATHS = {"status": "/audio", "play": "/audio/play", "pause": "/audio/pause", "resume": "/audio/resume",
                   "stop": "/audio/stop", "seek": "/audio/seek", "volume": "/audio/volume"}

    CAST_PATHS = {"status": "/cast", "play": "/cast/play", "pause": "/cast/pause", "resume": "/cast/resume", "stop": "/cast/stop",
                  "seek": "/cast/seek", "volume": "/cast/volume", "fcast": "/cast/fcast"}

    async def mirror_cast(self, display_id: Any, action: str, params: dict[str, Any] | None = None) -> tuple[str | None, dict[str, Any] | None]:
        """One call to the mirror's screen player (only the fixed paths above). Returns (problem, {"ok": True, "cast": {...} or None})."""
        path = self.CAST_PATHS.get(action)
        if path is None:
            return f"unknown cast action '{action}'", None

        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, path, params)
            return {"ok": True, "cast": mirror_lib.shape_cast(data)}         # None when it was only an acknowledgement
        return await self._mirror_run(display_id, work)

    async def mirror_music(self, display_id: Any, on: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Switch the mirror's Music Assistant player (Sendspin) on or off; kept on the mirror, which reports it back in /status
        `music`. On sends the display's name, which is what Music Assistant lists the player as. Pairing then happens between Home
        Assistant's ESPHome integration and Music Assistant: no token passes through Lemon Glass Panes."""
        if not isinstance(on, bool):
            return "on must be true or false", None

        async def work(endpoint, key):
            if on:
                name = str(self.display_store.displays[display_id].get("name") or display_id)
                data = await mirror.call(self.hass, endpoint, key, "/music/on", {"name": name})
            else:
                data = await mirror.call(self.hass, endpoint, key, "/music/off")
            return {"ok": True, "music": mirror_lib.shape_music((data or {}).get("music"))}
        return await self._mirror_run(display_id, work)

    async def mirror_boot_logo(self, display_id: Any, on: bool) -> tuple[str | None, dict[str, Any] | None]:
        """Show or hide the logo on the mirror's start-up screen (the loading bar stays). Kept on the mirror, which reports it back."""
        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, "/boot/screen", {"logo": 1 if on else 0})
            return {"ok": True, "logo": bool((data or {}).get("logo"))}
        return await self._mirror_run(display_id, work)

    async def mirror_button(self, display_id: Any, press: Any, action: Any) -> tuple[str | None, dict[str, Any] | None]:
        """What one press of the mirror's bottom button (tap, double, hold) does on the mirror itself: none, screen, reload, next or
        back. Kept on the mirror, which reports it back. Presses fire the Gesture event whatever the action."""
        if press not in mirror_lib.BUTTON_PRESSES:
            return "press must be one of " + ", ".join(mirror_lib.BUTTON_PRESSES), None
        if action not in mirror_lib.BUTTON_ACTIONS:
            return "action must be one of " + ", ".join(mirror_lib.BUTTON_ACTIONS), None

        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, "/button", {press: action})
            return {"ok": True, "button": mirror_lib.shape_button((data or {}).get("button"))}
        return await self._mirror_run(display_id, work)

    async def mirror_set_orientation(self, display_id: Any, orientation: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Turn the mirror's picture (capability `rotation`): portrait stands the landscape panel up, landscape lays it down. The
        mirror applies it at once and keeps it for its next start."""
        if orientation not in mirror_lib.ORIENTATIONS:
            return "orientation must be one of " + ", ".join(mirror_lib.ORIENTATIONS), None

        async def work(endpoint, key):
            await mirror.call(self.hass, endpoint, key, "/rotation/" + orientation)
            return {"ok": True, "orientation": orientation}
        return await self._mirror_run(display_id, work)

    async def mirror_rollback(self, display_id: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Ask the mirror to go back to the last version of its app that ran well (or the one built into its image)."""
        async def work(endpoint, key):
            await mirror.call(self.hass, endpoint, key, "/update/rollback", None)
            return {"ok": True}
        return await self._mirror_run(display_id, work)

    async def mirror_audio(self, display_id: Any, action: str, params: dict[str, Any] | None = None) -> tuple[str | None, dict[str, Any] | None]:
        """One audio call to a display's mirror (only the fixed paths above). Returns (problem, {"ok": True, "audio": {...}} or {"ok": False, "error"})."""
        path = self.AUDIO_PATHS.get(action)
        if path is None:
            return f"unknown audio action '{action}'", None

        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, path, params)
            return {"ok": True, "audio": mirror_lib.shape_audio(data)}      # None when it was only an acknowledgement
        return await self._mirror_run(display_id, work)

    def _now(self) -> str:
        return dt_util.utcnow().isoformat(timespec="seconds")

    async def mirror_status(self, display_id: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Read the mirror's live status: page, presence, and REAL measured memory, with the time it was measured and a plain verdict."""
        async def work(endpoint, key):
            status = await mirror.read_status(self.hass, endpoint, key, self._now())
            return {"ok": True, "endpoint": endpoint, "key_set": bool(key), **status, "verdict": mirror_lib.verdict(status["memory"]),
                    "measuring": self._mirror_lock(display_id).locked()}
        problem, result = await self._mirror_run(display_id, work)
        if not problem and result and result.get("ok"):
            self._send_fade_if_needed(display_id, result)
            self._move_page_if_needed(display_id, result)
            if isinstance(display_id, str):
                self.mirror_events.note_status(display_id, result)
        return problem, result

    def _move_page_if_needed(self, display_id: Any, status: dict[str, Any]) -> None:
        """The mirror answers Home Assistant, but its page has not reached Home Assistant for a while: most likely Home Assistant's own
        address changed (a router restart gave it a new IP) and the mirror still tries the one it was paired with. Send it the address
        Home Assistant has now. The mirror only takes it after loading the page from it worked, so a wrong guess changes nothing."""
        now = asyncio.get_running_loop().time()
        if not isinstance(display_id, str) or not mirror_lib.page_move_due(status, self._page_moves.get(display_id), now):
            return
        self._page_moves[display_id] = now
        self.hass.async_create_task(self.mirror_move_page(display_id, (status.get("page_address") or {}).get("origin")))

    async def _home_assistant_origins(self, endpoint: str, current: str | None) -> list[str]:
        """Where the mirror at `endpoint` can reach Home Assistant now (see mirror_lib.home_assistant_origins)."""
        api = self.hass.config.api
        source_ip = api.local_ip if api else None
        host = urlsplit(endpoint).hostname or ""
        try:
            ipaddress.ip_address(host)                   # only an IP: a name would have to be looked up, which can block
            from homeassistant.components.network.util import async_get_source_ip
            source_ip = async_get_source_ip(host) or source_ip       # the address this machine reaches the mirror from, read now
        except ValueError:
            pass
        return mirror_lib.home_assistant_origins(self.hass.config.internal_url, source_ip, api.port if api else None,
                                                 bool(api and api.use_ssl), current)

    async def mirror_move_page(self, display_id: str, current: str | None) -> str | None:
        """Send the mirror Home Assistant's current address, trying each candidate until the mirror takes one. Returns the origin it
        moved to, or None. Logged either way (the address only, never the key or the token)."""
        problem, endpoint, key = self._mirror_target(display_id)
        if problem or not endpoint:
            return None
        tried = []
        for origin in await self._home_assistant_origins(endpoint, current):
            try:
                await mirror.call(self.hass, endpoint, key, "/page/address", {"origin": origin})
            except mirror.MirrorError as err:
                tried.append(f"{origin} ({err})")
                continue
            LOGGER.warning("The mirror of display %s could not reach Home Assistant at %s; it now uses %s", display_id, current, origin)
            return origin
        LOGGER.warning("The mirror of display %s cannot reach Home Assistant at %s, and no other address worked%s", display_id, current,
                       (": " + "; ".join(tried)) if tried else " (Home Assistant found none to offer: set its internal URL in Settings > System > Network)")
        return None

    async def mirror_show_code(self, display_id: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Pair again without a cable: the mirror shows a new pairing code (its pair_again capability). The code still pairs it."""
        async def work(endpoint, key):
            return {"ok": True, **(await mirror.call(self.hass, endpoint, key, "/pair/open") or {})}
        return await self._mirror_run(display_id, work)

    def _send_fade_if_needed(self, display_id: Any, status: dict[str, Any]) -> None:
        """A mirror that dims itself raises its own light over the display's Fade in time: send it when the mirror has another one."""
        record = self.display_store.displays.get(display_id) or {}
        fade = mirror_lib.fade_to_send(status, record.get("fade_in"))
        if fade is not None:
            self.hass.async_create_task(self.mirror_tune(display_id, {"fade": fade}))    # after this read, so it never waits on itself

    STATUS_FRESH_S = 5.0        # a finished /status read is shared for this long (see mirror_status_cached)

    async def mirror_status_cached(self, display_id: Any) -> tuple[str | None, dict[str, Any] | None]:
        """The mirror's status, ONE read per display for all of its controls. Callers that ask while a read is running join it, and
        a read that finished less than STATUS_FRESH_S ago is used again: a display has some twenty controls whose 30-second timers
        fire a little apart, and each fresh /status makes the mirror measure its memory. A command or a change the mirror reports
        calls forget_status_read first, so what follows those is always a new look."""
        running = self._status_reads.get(display_id)
        if running is not None and not running.done():
            return await asyncio.shield(running)
        loop = asyncio.get_running_loop()
        if (running is not None and not running.cancelled() and running.exception() is None
                and loop.time() - self._status_read_at.get(display_id, float("-inf")) < self.STATUS_FRESH_S):
            return running.result()
        task = self.hass.async_create_task(self.mirror_status(display_id))          # a tracked task, so Home Assistant waits for it on shutdown
        self._status_reads[display_id] = task
        problem, result = await asyncio.shield(task)
        self._status_read_at[display_id] = loop.time()
        if problem is None and isinstance(display_id, str):              # a problem means no mirror set up: nothing to warn about
            self._note_reachable(display_id, bool(result and result.get("ok")))
        return problem, result

    @callback
    def forget_status_read(self, display_id: str) -> None:
        """The next mirror_status_cached starts a fresh read instead of joining one that may predate a change just made."""
        self._status_reads.pop(display_id, None)
        self._status_read_at.pop(display_id, None)

    OFFLINE_AFTER = timedelta(minutes=15)

    @callback
    def _note_reachable(self, display_id: str, ok: bool) -> None:
        """A repair issue (Settings > Repairs) once a paired mirror has not answered for OFFLINE_AFTER; gone the moment it answers."""
        issue_id, now = f"mirror_offline_{display_id}", dt_util.utcnow()
        if ok:
            self._last_seen[display_id] = now
            ir.async_delete_issue(self.hass, DOMAIN, issue_id)
            return
        since = self._last_seen.setdefault(display_id, now)
        record = self.display_store.displays.get(display_id)
        if record and now - since >= self.OFFLINE_AFTER:
            ir.async_create_issue(self.hass, DOMAIN, issue_id, is_fixable=False, severity=ir.IssueSeverity.WARNING,
                                  translation_key="mirror_offline", translation_placeholders={"name": record["name"]})

    async def mirror_presence(self, display_id: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Is someone in front of the mirror right now? A light read of /presence (the full /status makes the mirror measure its memory,
        so it is not asked often). Works with every app version and needs no webhook."""
        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, "/presence")
            state = mirror_lib.clean_text((data or {}).get("state"), 80)
            external = (data or {}).get("external")
            return {"ok": True, "present": bool((data or {}).get("present")), "running": state == "running",
                    "external": external if isinstance(external, bool) else None}
        return await self._mirror_run(display_id, work)

    async def set_update_style(self, display_id: str, style: str) -> str | None:
        """Store how often a display redraws (live, calm, still); the player follows its update-style entity."""
        errors, _ = await self.save_display({"id": display_id, "update_style": style})
        return "; ".join(errors) if errors else None

    async def set_fade_in(self, display_id: str, fade: str) -> str | None:
        """Store how long the pane takes to fade in when the screen light comes on; the player follows its fade-in entity. A mirror that
        dims itself (presence_screen) gets the length too, from the last status read (the next read catches up if it is offline)."""
        errors, _ = await self.save_display({"id": display_id, "fade_in": fade})
        if errors:
            return "; ".join(errors)
        last = self._status_reads.get(display_id)
        if last is not None and last.done() and not last.cancelled() and last.exception() is None:
            problem, status = last.result()
            if not problem and status and status.get("ok"):
                self._send_fade_if_needed(display_id, status)
        return None

    async def mirror_set_presence(self, display_id: Any, enabled: Any) -> tuple[str | None, dict[str, Any] | None]:
        if not isinstance(enabled, bool):
            return "enabled must be true or false", None

        async def work(endpoint, key):
            if self._mirror_lock(display_id).locked():
                return {"ok": False, "error": "A measurement is running on this mirror; wait for it to finish (about half a minute)."}
            await mirror.call(self.hass, endpoint, key, "/presence/on" if enabled else "/presence/off")
            return {"ok": True, "presence": "on" if enabled else "off"}
        return await self._mirror_run(display_id, work)

    async def mirror_set_screen(self, display_id: Any, on: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Switch the mirror's screen on or off (app 0.13.0+). Off uses Android's sleep, which mirror-android-2 and later make fully
        black; it needs the one-time device-admin step on the mirror, and the mirror says so in plain words if that was skipped."""
        if not isinstance(on, bool):
            return "on must be true or false", None

        async def work(endpoint, key):
            await mirror.call(self.hass, endpoint, key, "/screen/on" if on else "/screen/off")
            return {"ok": True, "screen": "on" if on else "off"}
        return await self._mirror_run(display_id, work)

    ESPHOME_FEATURES = {"bluetooth_proxy": "bt", "voice": "voice", "wake_word": "wake", "wake_chime": "chime"}

    async def mirror_set_esphome(self, display_id: Any, feature: Any, on: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Switch a mirror's Bluetooth proxy, voice or wake word on or off (app 0.13.0+; switch.py). All three start off, and the
        mirror runs nothing for them until one is switched on. Home Assistant's own ESPHome integration then adds the mirror (it is
        found on the network) and hands it an encryption key by itself; voice works only once that is done."""
        path = self.ESPHOME_FEATURES.get(feature) if isinstance(feature, str) else None
        if path is None:
            return f"unknown feature '{feature}'", None
        if not isinstance(on, bool):
            return "on must be true or false", None

        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, f"/esphome/{path}/{'on' if on else 'off'}")
            return {"ok": True, "esphome": mirror_lib.shape_esphome((data or {}).get("esphome"))}
        return await self._mirror_run(display_id, work)

    async def mirror_esphome_lock(self, display_id: Any, on: Any) -> tuple[str | None, dict[str, Any] | None]:
        """The mirror's ESPHome lock (switch.py EsphomeLock): on (the mirror's default), port 6053 takes connections only from the
        Home Assistant address the mirror was paired with; off, from any address (still encrypted once Home Assistant has the key)."""
        if not isinstance(on, bool):
            return "on must be true or false", None

        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, f"/esphome/lock/{'on' if on else 'off'}")
            return {"ok": True, "esphome": mirror_lib.shape_esphome((data or {}).get("esphome"))}
        return await self._mirror_run(display_id, work)

    async def mirror_esphome_forget_key(self, display_id: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Make the mirror forget the encryption key Home Assistant's ESPHome integration handed it (button.py ForgetEsphomeKey). For a
        mirror whose ESPHome entry was deleted and added again, or that moved to another Home Assistant: the next Home Assistant to
        connect hands over a new key. Before this, it needed the mirror's control key, which Lemon Glass Panes never shows."""
        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, "/esphome/key/forget")
            return {"ok": True, "esphome": mirror_lib.shape_esphome((data or {}).get("esphome"))}
        return await self._mirror_run(display_id, work)

    # ------------------------------------------------------------------ app updates (update.py, app_updates.py, app_update_lib.py)

    INSTALL_WAIT_S = 5          # between looks while the mirror restarts as the new version (tests set it to 0)
    INSTALL_LOOKS = 36          # 36 x 5 s = 3 minutes

    async def mirror_install_app(self, display_id: Any, progress: Any = None) -> tuple[str | None, dict[str, Any] | None]:
        """Update a display's Mirror Kiosk app to the newest release: check the mirror can install by itself, fetch and check the APK
        (app_updates.AppUpdater), send it, and wait until the mirror is back as the new version. `progress(percent)` is told how far it got.

        Only ever runs when someone presses Install (or calls update.install): nothing is installed on its own."""
        def say(percent: int) -> None:
            if progress is not None:
                progress(percent)

        async def work(endpoint, key):
            lock = self._update_locks.setdefault(display_id, asyncio.Lock())
            if lock.locked():
                return {"ok": False, "error": "An update is already on its way to this mirror."}
            async with lock:
                status = await mirror.read_status(self.hass, endpoint, key, self._now())
                platform = (status.get("kiosk") or {}).get("platform") or "android"
                if not mirror_lib.can(status, "app_update"):
                    if platform == "linux":
                        return {"ok": False, "error": "This mirror cannot install updates by itself yet: its kiosk has no release key pinned. Run the installer from a release that includes one."}
                    return {"ok": False, "error": "This mirror cannot install updates by itself yet: that needs the app built into the mirror's Android image (the 2AO image from mirror-android-3 on). Install it with adb instead."}
                if not key:
                    return {"ok": False, "error": "This mirror has no control key in Home Assistant. Pair it again (Mirrors, Pair with a code), then try again."}
                release = await self.app_updater.latest(platform=platform)
                if release is None:
                    return {"ok": False, "error": self.app_updater.last_problem or "There is no mirror app release to install."}
                if not app_update_lib.is_newer(release["version"], status.get("version")):
                    return {"ok": False, "error": f"This mirror already has app {status.get('version')}, which is not older than {release['version']}."}
                say(5)
                problem, path = await self.app_updater.fetch_apk(release)
                if problem:
                    return {"ok": False, "error": problem}
                say(40)
                await mirror.upload(self.hass, endpoint, key, "/update/install", path, {"sha256": release["sha256"]})
                say(80)
                after: dict[str, Any] | None = None
                for _ in range(self.INSTALL_LOOKS):
                    await asyncio.sleep(self.INSTALL_WAIT_S)
                    try:
                        after = await mirror.read_status(self.hass, endpoint, key, self._now())
                    except mirror.MirrorError:
                        continue                          # restarting: not answering for a few seconds is expected
                    if mirror_lib.update_done(after, release["version"]):
                        say(100)
                        return {"ok": True, "version": release["version"]}
                    if (after.get("update") or {}).get("state") == "failed":
                        detail = (after.get("update") or {}).get("detail") or "no reason given"
                        return {"ok": False, "error": f"The mirror could not install it: {detail}."}
                if (after or {}).get("version") == release["version"]:
                    return {"ok": False, "error": f"App {release['version']} is installed, but the mirror is still running the old version. Turn the mirror off and on to finish."}
                return {"ok": False, "error": f"The mirror took the update but did not come back as {release['version']} within 3 minutes. Its diary (/log) says what happened."}
        return await self._mirror_run(display_id, work)

    async def mirror_tune(self, display_id: Any, values: Any) -> tuple[str | None, dict[str, Any] | None]:
        clean, problems = mirror_lib.validate_tune(values)
        if problems:
            return "; ".join(problems), None

        async def work(endpoint, key):
            await mirror.call(self.hass, endpoint, key, "/presence/tune", clean)
            return {"ok": True, "applied": clean}
        return await self._mirror_run(display_id, work)

    def presence_sensor_of(self, display_id: str) -> str | None:
        """The display's other presence sensor (a binary sensor chosen in its Settings), or None: the camera alone."""
        value = (self.display_store.displays.get(display_id) or {}).get("presence_sensor")
        return value if isinstance(value, str) and value else None

    async def mirror_external_presence(self, display_id: Any, on: bool) -> tuple[str | None, dict[str, Any] | None]:
        """Tell the mirror what the display's other presence sensor says (it counts like the camera seeing someone)."""
        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, "/presence/external", {"on": 1 if on else 0})
            return {"ok": True, "external": bool((data or {}).get("external"))}
        return await self._mirror_run(display_id, work)

    async def mirror_swipe_panes(self, display_id: Any, panes: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Which panes a swipe on the mirror steps through, in order (an empty list: all of them, in the pane selector's order).
        Kept on the mirror itself, like its other presence settings; the mirror reports them back in its status."""
        clean = mirror_lib.swipe_panes(panes)
        if clean is None:
            return f"panes must be a list of up to {mirror_lib.SWIPE_PANES_MAX} pane ids", None
        known = set(self.pane_ids())
        unknown = [p for p in clean if p not in known]
        if unknown:
            return "no pane called " + ", ".join(unknown), None

        async def work(endpoint, key):
            await mirror.call(self.hass, endpoint, key, "/gesture/swipes", {"panes": ",".join(clean)})
            return {"ok": True, "panes": clean}
        return await self._mirror_run(display_id, work)

    async def mirror_gesture_tune(self, display_id: Any, values: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Swipe tuning on the mirror: arm and hand swipes on or off, sensitivity, how its camera picture is turned. Kept on the mirror
        (it reports them back in its status, `gesture`). Needs the kiosk's gesture_tuning capability."""
        clean, problems = mirror_lib.validate_gesture_tune(values)
        if problems:
            return "; ".join(problems), None

        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, "/gesture/tune", clean)
            return {"ok": True, "gesture": mirror_lib.shape_gesture(data)}
        return await self._mirror_run(display_id, work)

    async def mirror_gesture_setup(self, display_id: Any, action: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Start, stop or forget the gesture setup on the mirror. The mirror's own screen leads it (stand still, ten sweeps each way,
        ten hand flicks each way) and keeps what it learns as numbers only; Home Assistant only presses the button and reads the
        `setup` block of its status. Needs the kiosk's gesture_setup capability."""
        clean, problems = mirror_lib.validate_gesture_setup(action)
        if problems:
            return "; ".join(problems), None

        async def work(endpoint, key):
            data = await mirror.call(self.hass, endpoint, key, "/gesture/setup", clean)
            gesture = mirror_lib.shape_gesture(data)
            return {"ok": True, "action": action, "setup": gesture.get("setup") if gesture else None}
        return await self._mirror_run(display_id, work)

    async def mirror_custom_wake(self, display_id: Any, action: Any, values: dict[str, Any] | None = None) -> tuple[str | None, dict[str, Any] | None]:
        """The mirror's custom wake word (kiosk capability custom_wake_word): "status" reads it, "forget" removes it, and "upload" sends
        a microWakeWord model that was uploaded through Home Assistant's upload endpoint (values: file_id, phrase, cutoff, window, and
        optionally language). The mirror checks the model runs, keeps it, and lists it to its wake word select; the ESPHome connection
        then drops and comes back, so the select shows the new phrase. The uploaded file is never kept in Home Assistant."""
        if action not in ("status", "forget", "upload"):
            return "action must be status, forget or upload", None
        if action != "upload":
            path = "/wakeword" if action == "status" else "/wakeword/custom/forget"

            async def read(endpoint, key):
                return {"ok": True, **(mirror_lib.shape_custom_wake(await mirror.call(self.hass, endpoint, key, path)) or {"custom": None})}
            return await self._mirror_run(display_id, read)
        values = values or {}
        query, problems = mirror_lib.validate_custom_wake(values.get("phrase"), values.get("cutoff"), values.get("window"), values.get("language"))
        file_id = values.get("file_id")
        if not isinstance(file_id, str) or not file_id:
            problems.append("no model file was given")
        if problems:
            return "; ".join(problems), None

        def take() -> bytes:
            from homeassistant.components.file_upload import process_uploaded_file

            with process_uploaded_file(self.hass, file_id) as path:        # removes the temporary upload afterwards
                if path.stat().st_size > mirror_lib.CUSTOM_WAKE_MAX_BYTES:
                    raise ValueError(f"the model is too big (at most {mirror_lib.CUSTOM_WAKE_MAX_BYTES // 1024} KB)")
                return path.read_bytes()
        try:
            data = await self.hass.async_add_executor_job(take)
        except ValueError as err:
            return str(err), None
        problem = mirror_lib.custom_wake_file_problem(data)
        if problem:
            return problem, None
        query["sha256"] = hashlib.sha256(data).hexdigest()

        async def send(endpoint, key):
            answer = await mirror.upload(self.hass, endpoint, key, "/wakeword/custom", None, query, content=data, what="the wake word", verb="keep")
            return {"ok": True, **(mirror_lib.shape_custom_wake(answer) or {"custom": None})}
        return await self._mirror_run(display_id, send)

    async def mirror_engine_tune(self, display_id: Any, values: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Change the mirror's browser-engine memory settings (they apply when the app starts again; restart=True does that now)."""
        clean, problems = mirror_lib.validate_engine_tune(values)
        if problems:
            return "; ".join(problems), None

        async def work(endpoint, key):
            answer = await mirror.call(self.hass, endpoint, key, "/engine/tune", clean)
            return {"ok": True, "applied": clean, "engine": answer.get("engine")}
        return await self._mirror_run(display_id, work)

    async def mirror_renderer(self, display_id: Any, mode: Any, restart: Any = False) -> tuple[str | None, dict[str, Any] | None]:
        """Switch how the mirror draws panes: "web" (the player in the browser engine, the default) or "native" (Android views, only
        for panes it can draw exactly; any other pane goes back to the web player by itself). Applies at the next app start."""
        if mode not in ("web", "native"):
            return "mode must be web or native", None

        async def work(endpoint, key):
            answer = await mirror.call(self.hass, endpoint, key, "/renderer", {"mode": mode, **({"restart": 1} if restart is True else {})})
            return {"ok": True, "renderer": answer.get("renderer"), "native": answer.get("native")}
        return await self._mirror_run(display_id, work)

    async def mirror_log(self, display_id: Any, boot: Any = "current") -> tuple[str | None, dict[str, Any] | None]:
        """The mirror's diary (/log): what the app did, kept across restarts. boot: "current", "previous" or a run number. The last
        200 lines; the diary never holds a token (the app blanks them) and the key is scrubbed from everything returned."""
        if not (boot in ("current", "previous") or (isinstance(boot, str) and boot.isdigit())):
            return "boot must be current, previous or a run number", None

        async def work(endpoint, key):
            answer = await mirror.call(self.hass, endpoint, key, "/log", {"boot": boot})
            events = answer.get("events") if isinstance(answer.get("events"), list) else []
            return {"ok": True, "events": events[-200:]}
        return await self._mirror_run(display_id, work)

    async def mirror_screen_capture(self, display_id: Any, scale: Any = 0.5) -> tuple[str | None, dict[str, Any] | None]:
        """A picture of what the mirror's screen shows right now, as a PNG data address ({ok, image, bytes}). Made only when asked, by
        the app from its own window (never the camera), passed straight back and kept nowhere. scale 0.25 to 1 (1 = full size)."""
        if isinstance(scale, bool) or not isinstance(scale, (int, float)) or not 0.25 <= float(scale) <= 1:
            return "scale must be a number from 0.25 to 1", None

        async def work(endpoint, key):
            png = await mirror.picture(self.hass, endpoint, key, "/screen/capture", {"scale": round(float(scale), 2)})
            return {"ok": True, "image": "data:image/png;base64," + base64.b64encode(png).decode("ascii"), "bytes": len(png)}
        return await self._mirror_run(display_id, work)

    async def mirror_free_memory(self, display_id: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Ask the mirror's browser engine to free what it can now (caches, decoded pictures, unused script memory)."""
        async def work(endpoint, key):
            answer = await mirror.call(self.hass, endpoint, key, "/engine/minimize")
            return {"ok": True, "started": bool(answer.get("started")), "times": answer.get("times")}
        return await self._mirror_run(display_id, work)

    async def mirror_reload(self, display_id: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Load the player page on the mirror again (/reload, which every kiosk has: the app reloads its page, the Linux kiosk restarts
        its browser). For a page that looks stuck or out of date; nothing is lost, the mirror shows its current pane again."""
        async def work(endpoint, key):
            await mirror.call(self.hass, endpoint, key, "/reload")
            return {"ok": True}
        return await self._mirror_run(display_id, work)

    async def mirror_set_brightness(self, display_id: Any, level: Any) -> tuple[str | None, dict[str, Any] | None]:
        number, problem = mirror_lib.validate_brightness(level)
        if problem:
            return problem, None

        async def work(endpoint, key):
            await mirror.call(self.hass, endpoint, key, f"/brightness/{number}")
            return {"ok": True, "brightness": number}
        return await self._mirror_run(display_id, work)

    async def mirror_measure(self, display_id: Any, confirm: Any) -> tuple[str | None, dict[str, Any] | None]:
        """Measure what presence costs: read status, turn presence off, wait, read again, and ALWAYS turn presence back on.

        Needs confirm=True (the builder asks the owner first). If presence was already off, nothing is touched. Whatever goes wrong
        after presence was switched off (the second reading fails, the request is cancelled), the `finally` below still sends
        "presence on"; if even that fails, the result says so in plain words."""
        if confirm is not True:
            return "measuring switches presence off for about half a minute; confirm to go ahead", None

        async def work(endpoint, key):
            lock = self._mirror_lock(display_id)
            if lock.locked():
                return {"ok": False, "error": "A measurement is already running on this mirror."}
            async with lock:
                before = await mirror.read_status(self.hass, endpoint, key, self._now())       # a failure here changed nothing
                if mirror_lib.presence_is_on(before) is not True:
                    return {"ok": False, "error": "Presence is already off (or the mirror does not say), so there is nothing to compare. Turn it on first. Nothing was changed."}
                failure = None
                after = None
                try:
                    await mirror.call(self.hass, endpoint, key, "/presence/off")
                    await asyncio.sleep(mirror.MEASURE_WAIT_S)
                    after = await mirror.read_status(self.hass, endpoint, key, self._now())
                    if mirror_lib.presence_is_on(after) is not False:
                        failure = "The mirror still says presence is on, so the second reading is not a fair comparison."
                        after = None
                except mirror.MirrorError as err:
                    failure = str(err)
                finally:
                    restore_problem = None
                    try:
                        await mirror.call(self.hass, endpoint, key, "/presence/on")
                    except mirror.MirrorError as err:
                        restore_problem = str(err)
                    except Exception as err:  # noqa: BLE001
                        LOGGER.warning("Turning presence back on for display %s failed unexpectedly (%s)", display_id, type(err).__name__)
                        restore_problem = "unexpected error"
            restored = restore_problem is None
            note = " Presence was switched back on." if restored else f" PRESENCE COULD NOT BE TURNED BACK ON ({restore_problem}). Turn it on yourself with the Presence switch."
            if failure or after is None:
                return {"ok": False, "error": f"The measurement did not finish: {failure or 'no second reading'}.{note}", "presence_restored": restored}
            result = {"ok": True, "presence_restored": restored, "before": before, "after": after,
                      "difference": mirror_lib.presence_cost(before, after, mirror.MEASURE_WAIT_S)}
            if not restored:
                result["error"] = note.strip()
            return result
        return await self._mirror_run(display_id, work)
