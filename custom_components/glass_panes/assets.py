"""Serves the player, panel, shipped panes and schemas from /glass_panes/<folder>/<file>.

Home Assistant's own static file serving has no way to say "always re-check this file", so browsers guess how long to keep a
copy and can keep running an old panel or player for days after an update. These files are served with `Cache-Control: no-cache`
instead: the browser keeps its copy but asks every time whether it changed (a cheap "not modified" answer when it did not), so
an update shows up on the next page load.

Like before, these are served without a login, so only layouts and code may live in these folders, never entities or secrets.
"""

from __future__ import annotations

from pathlib import Path

from aiohttp import web
from homeassistant.components.http import HomeAssistantView
from homeassistant.core import HomeAssistant

from . import icons as icons_lib
from .const import DOMAIN

STATIC_FOLDERS = ("player", "panes", "schema", "panel")
# people's own widgets: /glass_panes/widgets/<name>/widget.js is config/glass_panes/widgets/<name>/widget.js (custom_widgets.py).
# Served without a login like config/www is at /local/, so only these kinds of file, never a stray secrets file left in the folder.
CUSTOM_FOLDER = "widgets"
CUSTOM_SUFFIXES = {".js", ".mjs", ".css", ".json", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".woff", ".woff2", ".ttf"}
# the registry and schema the builder and player read include the custom widgets, so they come from the manager, not the disk
LIVE_SCHEMA = ("schema", "pane.schema.json"), ("schema", "widgets.json")


class AssetsView(HomeAssistantView):
    """GET /glass_panes/<folder>/<path>: one file from one of the static folders, never anything outside them."""

    url = f"/{DOMAIN}/{{folder}}/{{path:.*}}"
    name = f"{DOMAIN}:assets"
    requires_auth = False

    def __init__(self, hass: HomeAssistant, base: Path) -> None:
        self._hass = hass
        self._base = base

    def _find(self, folder: str, path: str) -> Path | None:
        """The file to send, or None. Runs off the event loop because it touches the disk."""
        if folder == CUSTOM_FOLDER:
            if Path(path).suffix.lower() not in CUSTOM_SUFFIXES:
                return None
            root = Path(self._hass.config.path(DOMAIN, CUSTOM_FOLDER)).resolve()
        elif folder in STATIC_FOLDERS:
            root = (self._base / folder).resolve()
        else:
            return None
        target = (root / path).resolve()
        if root != target and root not in target.parents:       # a path that climbs out of the folder
            return None
        return target if target.is_file() else None

    async def get(self, request: web.Request, folder: str, path: str) -> web.StreamResponse:
        manager = self._hass.data.get(DOMAIN, {}).get("manager")
        if (folder, path) in LIVE_SCHEMA and manager is not None and manager.pane_schema:
            body = manager.pane_schema if path == "pane.schema.json" else {"schema_version": 1, "widgets": manager.registry}
            return web.json_response(body, headers={"Cache-Control": "no-cache"})
        target = await self._hass.async_add_executor_job(self._find, folder, path)
        if target is None:
            raise web.HTTPNotFound()
        return web.FileResponse(target, headers={"Cache-Control": "no-cache"})


class IconsView(HomeAssistantView):
    """GET /glass_panes/icons?names=home,thermometer: the path data of just those icons (see icons.py). Public icon geometry, so no login."""

    url = f"/{DOMAIN}/icons"
    name = f"{DOMAIN}:icons"
    requires_auth = False

    def __init__(self, hass: HomeAssistant, folder: Path) -> None:
        self._hass = hass
        self._library = icons_lib.IconLibrary(folder)

    async def get(self, request: web.Request) -> web.StreamResponse:
        names = icons_lib.parse_names(request.query.get("names", ""))
        found = await self._hass.async_add_executor_job(self._library.paths, names) if names else {}
        return web.json_response(found, headers={"Cache-Control": "no-cache"})
