"""Where things are kept: Home Assistant's own storage (config/.storage/glass_panes.*).

- glass_panes.bindings  which entity feeds which widget (see bindings.py)
- glass_panes.panes     panes saved from the builder (the shipped examples are files and are not copied here)
- glass_panes.displays  the displays and which pane each is showing
- glass_panes.media     the index of uploaded images and videos (the files themselves are in config/glass_panes/media/)
- glass_panes.drafts    panes an agent is still building (a draft becomes a saved pane when the agent finishes it)
- glass_panes.groups    reusable widget groups you saved from the builder (see groups.py)
- glass_panes.cards     a hash of what was last written to the cards dashboard (see cards_dashboard.py)
"""

from __future__ import annotations

import copy
from typing import Any

from homeassistant.core import HomeAssistant
from homeassistant.helpers.dispatcher import async_dispatcher_send
from homeassistant.helpers.storage import Store

from . import bindings as bindings_lib
from . import displays as displays_lib
from . import groups as groups_lib
from . import media as media_lib
from . import panes as panes_lib
from .const import DOMAIN, LOGGER, SIGNAL_PANES_CHANGED

STORAGE_VERSION = 1
STORAGE_KEY = f"{DOMAIN}.bindings"          # kept under this name so existing installs keep their bindings
PANES_KEY = f"{DOMAIN}.panes"
DISPLAYS_KEY = f"{DOMAIN}.displays"
MEDIA_KEY = f"{DOMAIN}.media"
DRAFTS_KEY = f"{DOMAIN}.drafts"
GROUPS_KEY = f"{DOMAIN}.groups"
CARDS_KEY = f"{DOMAIN}.cards"


async def _keep_unreadable(hass: HomeAssistant, key: str, stored: Any, problems: list[str]) -> None:
    """A whole file this version can't read (say, from a newer version) is copied to <key>.unreadable before anything can be saved
    over it, so going back to an older version never loses it for good."""
    LOGGER.warning("Stored %s can't be read by this version and was copied to %s.unreadable: %s", key, key, "; ".join(problems[:5]))
    await Store(hass, STORAGE_VERSION, f"{key}.unreadable", private=True).async_save(stored)


class BindingsStore:
    """The current bindings document, loaded once and saved whenever it is replaced. A pane's bindings this version can't read are
    set aside and written back on every save (like PaneStore), so a version change never erases them."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._hass = hass
        self._store: Store[dict[str, Any]] = Store(hass, STORAGE_VERSION, STORAGE_KEY, private=True)
        self.data: dict[str, Any] = bindings_lib.empty()
        self.set_aside: dict[str, Any] = {}

    async def async_load(self) -> None:
        stored = await self._store.async_load()
        if stored is None:
            return
        if not isinstance(stored, dict) or not isinstance(stored.get("bindings"), dict) or stored.get("schema_version") != bindings_lib.SCHEMA_VERSION:
            await _keep_unreadable(self._hass, STORAGE_KEY, stored, ["not a bindings document this version knows"])
            return
        good: dict[str, Any] = {}
        for pane_id, widgets in stored["bindings"].items():
            problems = bindings_lib.validate({"schema_version": bindings_lib.SCHEMA_VERSION, "bindings": {pane_id: widgets}})
            if problems:
                LOGGER.warning("Stored bindings of pane '%s' can't be read by this version; kept as they were: %s", pane_id, "; ".join(problems[:3]))
                self.set_aside[pane_id] = widgets
            else:
                good[pane_id] = widgets
        self.data = {"schema_version": bindings_lib.SCHEMA_VERSION, "bindings": good}

    async def async_set(self, document: Any) -> list[str]:
        """Replace everything. Returns the problems found; nothing is saved if there are any."""
        problems = bindings_lib.validate(document)
        if problems:
            return problems
        self.data = copy.deepcopy(document)
        for pane_id in self.data["bindings"]:
            self.set_aside.pop(pane_id, None)          # bindings saved now for that pane replace the old ones
        await self._store.async_save({**self.data, "bindings": {**self.set_aside, **self.data["bindings"]}})
        async_dispatcher_send(self._hass, SIGNAL_PANES_CHANGED)     # a pane on screen picks up its new entities (pane_revision)
        return []


class PaneStore:
    """Panes saved from the builder, by id. A saved pane with the id of a shipped one replaces it."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._store: Store[dict[str, Any]] = Store(hass, STORAGE_VERSION, PANES_KEY)
        self.panes: dict[str, dict[str, Any]] = {}
        # Saved panes that failed the check: not shown or served, but written back on every save, so an update with a stricter
        # schema (or a widget this version does not have) never erases someone's pane. A newer version may read them again.
        self.set_aside: dict[str, Any] = {}

    async def async_load(self, check) -> None:
        """`check(pane) -> list of problems` is applied to everything read back; a pane that fails is set aside, not trusted."""
        stored = await self._store.async_load()
        if not isinstance(stored, dict) or not isinstance(stored.get("panes"), dict):
            return
        for pane_id, pane in stored["panes"].items():
            if panes_lib.upgrade_pane(pane):
                LOGGER.info("Saved pane '%s' used the sports layout taken out in 1.0 (bug): it shows the score rows now", pane_id)
            problems = check(pane)
            if problems or not isinstance(pane, dict) or pane.get("id") != pane_id:
                LOGGER.warning("Saved pane '%s' is not valid for this version, so it is not shown; it is kept as it was: %s",
                               pane_id, "; ".join(problems[:3]))
                self.set_aside[pane_id] = pane
                continue
            self.panes[pane_id] = pane

    async def _save(self) -> None:
        await self._store.async_save({"schema_version": 1, "panes": {**self.set_aside, **self.panes}})

    async def async_put(self, pane: dict[str, Any]) -> None:
        self.panes[pane["id"]] = copy.deepcopy(pane)
        self.set_aside.pop(pane["id"], None)          # a pane saved now under the same id replaces the old one
        await self._save()

    async def async_remove(self, pane_id: str) -> bool:
        if pane_id not in self.panes:
            return False
        del self.panes[pane_id]
        await self._save()
        return True


class DisplayStore:
    """The displays: id -> {name, timezone, pane, and optionally login_user_id, endpoint, key}.

    `private=True` makes Home Assistant write the file readable by its own user only, because it can hold a mirror's key."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._hass = hass
        self._store: Store[dict[str, Any]] = Store(hass, STORAGE_VERSION, DISPLAYS_KEY, private=True)
        self.displays: dict[str, dict[str, Any]] = {}
        self.set_aside: dict[str, Any] = {}             # records this version can't read; written back unchanged (see async_load)

    async def async_load(self) -> None:
        stored = await self._store.async_load()
        if stored is None:
            return
        if not isinstance(stored, dict) or not isinstance(stored.get("displays"), dict) or stored.get("schema_version") != displays_lib.SCHEMA_VERSION:
            await _keep_unreadable(self._hass, DISPLAYS_KEY, stored, ["not a displays document this version knows"])
            return
        for display_id, record in stored["displays"].items():
            problems = displays_lib.validate_document({"schema_version": displays_lib.SCHEMA_VERSION, "displays": {display_id: record}})
            if problems:
                # set aside, not dropped: its mirror key, address and login stay in the file, and removal still revokes the login
                LOGGER.warning("Stored display '%s' can't be read by this version; kept as it was: %s", display_id, "; ".join(problems[:3]))
                self.set_aside[display_id] = record
            else:
                self.displays[display_id] = record

    async def async_save(self) -> None:
        await self._store.async_save({"schema_version": displays_lib.SCHEMA_VERSION, "displays": {**self.set_aside, **self.displays}})


class MediaStore:
    """The index of uploaded media: id -> {id, name, kind, ext, size, created}."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._store: Store[dict[str, Any]] = Store(hass, STORAGE_VERSION, MEDIA_KEY)
        self._hass = hass
        self.media: dict[str, dict[str, Any]] = {}
        self.set_aside: dict[str, Any] = {}             # records this version can't read; written back unchanged

    async def async_load(self) -> None:
        stored = await self._store.async_load()
        if stored is None:
            return
        problems = media_lib.validate_document(stored)
        if problems and (not isinstance(stored, dict) or not isinstance(stored.get("media"), dict) or stored.get("schema_version") != 1):
            await _keep_unreadable(self._hass, MEDIA_KEY, stored, problems)
            return
        if problems:
            LOGGER.warning("Some uploaded files can't be read by this version; kept as they were: %s", "; ".join(problems[:5]))
        for media_id, record in stored["media"].items():
            bad = media_lib.validate_document({"schema_version": 1, "media": {media_id: record}}) if problems else []
            (self.set_aside if bad else self.media)[media_id] = record

    async def _save(self) -> None:
        await self._store.async_save({"schema_version": 1, "media": {**self.set_aside, **self.media}})

    async def async_put(self, record: dict[str, Any]) -> None:
        self.media[record["id"]] = record
        await self._save()

    async def async_remove(self, media_id: str) -> bool:
        if media_id not in self.media:
            return False
        del self.media[media_id]
        await self._save()
        return True


class DraftStore:
    """Panes an agent is still building. A draft is {id, name, target, pane, bindings, created, updated}; it is not shown on any display
    and does not appear in the pane list until it is finished (see Manager.finish_draft)."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._store: Store[dict[str, Any]] = Store(hass, STORAGE_VERSION, DRAFTS_KEY)
        self.drafts: dict[str, dict[str, Any]] = {}

    async def async_load(self, check) -> None:
        """`check(pane) -> problems` is applied to every draft's pane; a damaged draft is dropped, not trusted."""
        stored = await self._store.async_load()
        if not isinstance(stored, dict) or not isinstance(stored.get("drafts"), dict):
            return
        for draft_id, draft in stored["drafts"].items():
            if not isinstance(draft, dict) or not isinstance(draft.get("pane"), dict) or not isinstance(draft.get("bindings", {}), dict):
                LOGGER.warning("A saved draft '%s' is not valid and was dropped", draft_id)
                continue
            panes_lib.upgrade_pane(draft["pane"])
            problems = check(draft["pane"])
            if problems:
                LOGGER.warning("A saved draft '%s' is not valid and was dropped: %s", draft_id, "; ".join(problems[:3]))
                continue
            self.drafts[draft_id] = draft

    async def async_save(self) -> None:
        await self._store.async_save({"schema_version": 1, "drafts": self.drafts})


class GroupStore:
    """Reusable widget groups, by id (see groups.py). Loaded the first time they are needed."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._store: Store[dict[str, Any]] = Store(hass, STORAGE_VERSION, GROUPS_KEY, private=True)      # private: may hold your entity ids
        self.groups: dict[str, dict[str, Any]] = {}
        self.set_aside: dict[str, Any] = {}             # groups this version can't read; written back unchanged
        self.loaded = False

    async def async_load(self) -> None:
        """Read the saved groups. `loaded` becomes true only once the read has worked: if it raises, nothing is marked loaded, so the next
        save cannot write a list that is missing everything stored before."""
        stored = await self._store.async_load()
        if isinstance(stored, dict) and isinstance(stored.get("groups"), dict):
            for group_id, group in stored["groups"].items():
                if groups_lib.is_stored_group(group_id, group):
                    panes_lib.upgrade_widgets(group["widgets"])
                    self.groups[group_id] = group
                else:
                    LOGGER.warning("A saved widget group can't be read by this version; kept as it was: %s", group_id)
                    self.set_aside[group_id] = group
        self.loaded = True

    async def _save(self) -> None:
        await self._store.async_save({"schema_version": 1, "groups": {**self.set_aside, **self.groups}})

    async def async_put(self, group: dict[str, Any]) -> None:
        self.groups[group["id"]] = copy.deepcopy(group)
        await self._save()

    async def async_remove(self, group_id: str) -> bool:
        if group_id not in self.groups:
            return False
        del self.groups[group_id]
        await self._save()
        return True


class CardsStore:
    """A hash of the config this integration last wrote to the cards dashboard, so an edit made there by a person can be told apart."""

    def __init__(self, hass: HomeAssistant) -> None:
        self._store: Store[dict[str, Any]] = Store(hass, STORAGE_VERSION, CARDS_KEY, private=True)
        self.last: str | None = None
        self.loaded = False

    async def async_load(self) -> None:
        stored = await self._store.async_load()
        last = stored.get("written") if isinstance(stored, dict) else None
        self.last = last if isinstance(last, str) else None
        self.loaded = True

    async def async_remember(self, fingerprint: str) -> None:
        if fingerprint != self.last:
            self.last = fingerprint
            await self._store.async_save({"schema_version": 1, "written": fingerprint})
