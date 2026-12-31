"""Fix flows for Glass Panes' repair issues (Settings > Repairs). Home Assistant finds this file by its name."""

from __future__ import annotations

from typing import Any

from homeassistant.components.repairs import RepairsFlow
from homeassistant.core import HomeAssistant
from homeassistant.helpers import issue_registry as ir

from .const import DOMAIN


class CardsDashboardFlow(RepairsFlow):
    """The cards dashboard was changed by a person (cards_dashboard.py): replace it with the panes' cards, or keep it as it is."""

    async def async_step_init(self, user_input: dict[str, Any] | None = None):
        return self.async_show_menu(step_id="init", menu_options=["replace", "keep"])

    async def async_step_replace(self, user_input: dict[str, Any] | None = None):
        manager = self.hass.data.get(DOMAIN, {}).get("manager")
        result = await manager.sync_cards(force=True) if manager is not None else "failed"
        if result not in ("saved", "same"):
            return self.async_abort(reason="not_replaced")
        return self.async_create_entry(data={})                 # Home Assistant removes the issue

    async def async_step_keep(self, user_input: dict[str, Any] | None = None):
        ir.async_get(self.hass).async_ignore(DOMAIN, self.issue_id, True)
        return self.async_abort(reason="kept")


async def async_create_fix_flow(hass: HomeAssistant, issue_id: str, data: dict[str, Any] | None) -> RepairsFlow:
    return CardsDashboardFlow()
