"""The shared catalogue of widget sets: sets other people made, listed in the builder under Add > Saved sets > Shared sets.

- The catalogue is one JSON file in the public Lemon Glass Panes repository (shared-sets/catalogue.json). Home Assistant fetches it
  only when someone opens Shared sets in the builder (or an agent asks), keeps it for 6 hours, and keeps the last good copy when a
  fetch fails. Displays never fetch it.
- A set is data only: widgets and their looks, never code and never entity ids. Every set is checked like a pane before it is
  offered; a set with a widget type this version does not know is still listed, marked as needing a newer Lemon Glass Panes.
- Adding a set copies it into the person's own saved sets (manager.add_shared_set), unbound. Nothing else changes.
"""

from __future__ import annotations

import asyncio
import json
import time
from typing import Any, Callable

import aiohttp
from homeassistant.core import HomeAssistant
from homeassistant.helpers.aiohttp_client import async_get_clientsession

from . import groups as groups_lib
from .const import LOGGER
from .mirror import read_capped

CATALOGUE_URL = "https://raw.githubusercontent.com/git-nimrod/glass-panes/main/shared-sets/catalogue.json"
KEEP_S = 6 * 3600
TIMEOUT_S = 15
MAX_BYTES = 1_000_000
USER_AGENT = "GlassPanes-HomeAssistant (+https://github.com/git-nimrod/glass-panes)"


class SharedSets:
    def __init__(self, hass: HomeAssistant, check: Callable[[dict[str, Any]], list[str]], known_types: Callable[[], set[str]]) -> None:
        self.hass = hass
        self._check = check                 # the pane checker
        self._known = known_types           # widget types this version draws
        self._doc: Any = None
        self._fetched = 0.0
        self._problem: str | None = None
        self._lock = asyncio.Lock()

    async def _fetch(self) -> Any:
        session = async_get_clientsession(self.hass)
        async with session.get(CATALOGUE_URL, timeout=aiohttp.ClientTimeout(total=TIMEOUT_S), headers={"User-Agent": USER_AGENT}) as reply:
            if reply.status != 200:
                raise ValueError(f"the shared catalogue answered {reply.status}")
            body = await read_capped(reply.content, MAX_BYTES)
            if len(body) > MAX_BYTES:
                raise ValueError("the shared catalogue is too big")

            return json.loads(body)

    async def listing(self, refresh: bool = False) -> dict[str, Any]:
        """{sets: [{id, name, description, author, widgets, widget_count, problem}], problem, fetched}. `problem` on a set says why it
        cannot be added (needs a newer version, or not valid); `problem` at the top says why the catalogue could not be fetched (the
        last good copy, if any, is still listed)."""
        async with self._lock:
            if refresh or self._doc is None or time.time() - self._fetched > KEEP_S:
                try:
                    self._doc = await self._fetch()
                    self._problem = None
                except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as err:
                    LOGGER.debug("Shared sets: %s", err)
                    self._problem = "Couldn't reach the shared catalogue" + (f" ({err})" if isinstance(err, ValueError) else "")
                self._fetched = time.time()       # a failure waits for the same 6 hours (or Refresh) before trying again
        sets, _ = groups_lib.read_catalogue(self._doc) if self._doc is not None else ([], [])
        known = self._known()
        out = []
        for s in sets:
            unknown = sorted({str(w.get("type")) for w in s["widgets"]} - known)
            if unknown:
                problem = "needs a newer Lemon Glass Panes (" + ", ".join(unknown) + ")"
            else:
                errors = self._check(groups_lib.stand_in_pane(s["name"], s["widgets"]))
                problem = ("not valid: " + "; ".join(errors[:3])) if errors else None
            out.append({**s, "widget_count": len(s["widgets"]), "problem": problem})
        return {"sets": out, "problem": self._problem, "fetched": self._fetched or None}

    async def find(self, set_id: str) -> dict[str, Any] | None:
        return next((s for s in (await self.listing())["sets"] if s["id"] == set_id), None)
