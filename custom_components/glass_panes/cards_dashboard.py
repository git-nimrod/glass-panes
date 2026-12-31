"""Home Assistant cards in a pane (the `ha_card` widget): any Lovelace card a person already uses (built-in or HACS) on the mirror.

How it works: the cards live in one ordinary Home Assistant dashboard, `glass-panes-cards`, kept by this file. Each `ha_card` widget is
one view there, in panel layout, holding just that card. The player shows that view the same way the Home Assistant dashboard widget
does (player/dashboard.js), so Home Assistant draws the card itself, with the person's own HACS resources, theme and card-mod. Nothing
is copied or redrawn by us. The Android app's native renderer reads the card straight from the widget instead (Vitro).

- The dashboard is made once, by the builder, with Home Assistant's own `lovelace/dashboards/create` (a person is there to see it:
  it shows in Settings > Dashboards as "Lemon Glass Panes cards", out of the sidebar, open to every login so a mirror can show it).
  Home Assistant gives an integration no other way to make one. Until it exists, `sync` does nothing and reports it missing.
- After that, every pane change rewrites its views (`build_config` below), only when something changed. The integration remembers a
  hash of what it last wrote (storage.CardsStore). A dashboard that no longer matches it was edited by a person, and one that had
  content before the first write is somebody's own: neither is written over. A repair issue asks what to do (repairs.py).
- button-card and decluttering-card read their templates from the dashboard the card is on, so a card picked from a dashboard brings
  those templates along (`options.templates`), and they are put at the top of this one.
"""

from __future__ import annotations

import hashlib
import json
import re
from typing import Any, Iterable

from homeassistant.core import HomeAssistant

from .const import LOGGER
from .storage import CardsStore

URL_PATH = "glass-panes-cards"
TITLE = "Lemon Glass Panes cards"
ICON = "mdi:cards-outline"
TEMPLATE_KEYS = ("button_card_templates", "decluttering_templates")
MAX_YAML = 64 * 1024                 # a card pasted in the builder; the biggest real ones (a layout-card full of cards) are a few KB


def view_path(pane_id: str, widget_id: str) -> str:
    """The view's address inside the dashboard for one widget. The player works out the same (dashboard.js cardView)."""
    return re.sub(r"[^a-z0-9_-]+", "-", f"{pane_id}--{widget_id}".lower()).strip("-")


def build_config(panes: Iterable[dict[str, Any]]) -> dict[str, Any]:
    """The whole dashboard for these panes: one panel view per ha_card widget that has a card, plus every template the cards brought.
    When two cards bring a template with the same name, the later pane's wins (in pane id order, so the answer never flips)."""
    return _build(panes)[0]


def template_clashes(panes: Iterable[dict[str, Any]]) -> list[str]:
    """Template names that two cards bring with different contents (only one of them can be on the dashboard), sorted."""
    return _build(panes)[1]


def _build(panes: Iterable[dict[str, Any]]) -> tuple[dict[str, Any], list[str]]:
    clashes: set[str] = set()
    views: list[dict[str, Any]] = []
    templates: dict[str, dict[str, Any]] = {}
    for pane in sorted(panes, key=lambda p: str(p.get("id", ""))):
        for widget in pane.get("widgets", []):
            if widget.get("type") != "ha_card":
                continue
            options = widget.get("options") or {}
            card = options.get("card")
            if not isinstance(card, dict) or not card.get("type"):
                continue
            view = {"path": view_path(str(pane["id"]), str(widget["id"])), "title": f"{pane.get('name') or pane['id']}: {widget['id']}",
                    "type": "panel", "cards": [card]}
            if options.get("theme"):
                view["theme"] = options["theme"]                    # a Lovelace view can carry its own theme
            views.append(view)
            for key in TEMPLATE_KEYS:
                found = (options.get("templates") or {}).get(key)
                if isinstance(found, dict):
                    have = templates.setdefault(key, {})
                    clashes.update(name for name, body in found.items() if name in have and have[name] != body)
                    have.update(found)
    return {**templates, "views": views}, sorted(clashes)


def parse_card(text: str) -> tuple[dict[str, Any] | None, str | None]:
    """A card pasted in the builder (YAML, as Home Assistant's card editor shows it, or JSON) as a plain JSON object: (card, None), or
    (None, why not). A list with one card (copied from a dashboard's `cards:`) is that card. Read with PyYAML's safe reader (it
    comes with Home Assistant), which refuses !include, !secret and every other tag (there is no file to read them from), and here
    refuses anchors too."""
    import yaml

    if not isinstance(text, str) or not text.strip():
        return None, "Paste a card first."
    if len(text) > MAX_YAML:
        return None, f"That is longer than a card can be here ({MAX_YAML // 1024} KB)."
    try:
        card = json.loads(json.dumps(_read_yaml(text)))         # plain dicts and lists, as the pane store keeps them
    except _AliasRefused:
        return None, "That card uses YAML anchors (*name). Paste it without them, as Home Assistant's code editor shows it."
    except (yaml.YAMLError, ValueError, TypeError) as err:
        return None, f"That is not a card Home Assistant can read: {str(err).splitlines()[0][:200]}"
    if isinstance(card, list) and len(card) == 1:
        card = card[0]
    if isinstance(card, dict) and isinstance(card.get("type"), str) and card["type"].strip():
        return card, None
    return None, "A card needs a type, like type: entities or type: custom:mushroom-entity-card."


class _AliasRefused(Exception):
    pass


def _no_alias_loader():
    """PyYAML's safe loader without aliases: a few lines of nested *anchors can unfold into billions of items (a "YAML bomb") once
    copied out, inside Home Assistant's event loop. Home Assistant's own card editor never writes them."""
    import yaml

    class Loader(yaml.SafeLoader):
        def compose_node(self, parent, index):  # noqa: ANN001, ANN201
            if self.check_event(yaml.AliasEvent):
                raise _AliasRefused
            return super().compose_node(parent, index)

    return Loader


def _read_yaml(text: str) -> Any:
    """yaml.safe_load, with _no_alias_loader's SafeLoader (the same steps safe_load takes)."""
    loader = _no_alias_loader()(text)
    try:
        return loader.get_single_data()
    finally:
        loader.dispose()


def _dashboards(hass: HomeAssistant) -> dict[Any, Any] | None:
    try:
        from homeassistant.components.lovelace.const import LOVELACE_DATA
    except ImportError:                                  # a Home Assistant without the lovelace constants we know
        return None
    data = hass.data.get(LOVELACE_DATA)
    return getattr(data, "dashboards", None)


def state(hass: HomeAssistant) -> str:
    """'ready' (ours to write), 'missing' (not made yet) or 'not_storage' (a YAML dashboard holds our address: we never write a file)."""
    dashboards = _dashboards(hass)
    board = dashboards.get(URL_PATH) if dashboards else None
    if board is None:
        return "missing"
    return "ready" if getattr(board, "mode", None) == "storage" else "not_storage"


def fingerprint(config: Any) -> str:
    """A hash of a dashboard's config, the same whatever order its keys are in."""
    return hashlib.sha256(json.dumps(config, sort_keys=True, default=str).encode()).hexdigest()


async def sync(hass: HomeAssistant, panes: Iterable[dict[str, Any]], written: CardsStore, force: bool = False) -> str:
    """Write the views for these panes into the dashboard. Returns 'saved', 'same', 'missing' (not made yet), 'not_storage' (someone
    made a YAML dashboard with our address: we never write over a file) or 'edited' (it holds something this integration did not
    write, so it is left alone). `force` writes over that too: only for a person who said so. Raises when the dashboard can't be read."""
    from homeassistant.components.lovelace.const import ConfigNotFound

    dashboards = _dashboards(hass)
    board = dashboards.get(URL_PATH) if dashboards else None
    if board is None:
        return "missing"
    if getattr(board, "mode", None) != "storage":
        return "not_storage"
    config = build_config(panes)
    try:
        current = await board.async_load(False)
    except ConfigNotFound:                               # just made, nothing in it yet
        current = None
    if current == config:
        await written.async_remember(fingerprint(config))   # also how a dashboard from before 1.4.7 becomes a known one
        return "same"
    empty = current is None or (written.last is None and current in ({}, {"views": []}))
    if not (force or empty or fingerprint(current) == written.last):
        return "edited"
    await board.async_save(config)
    await written.async_remember(fingerprint(config))
    LOGGER.debug("Saved %d card views to the %s dashboard", len(config["views"]), URL_PATH)
    return "saved"
