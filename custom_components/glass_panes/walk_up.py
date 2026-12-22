"""Walk-up: show a pane when someone walks up to a mirror, and go back when they have gone.

Two settings per display, stored with the display (displays.py): `walk_up_pane` (none: stay on the same pane) and `walk_up_after`
(minutes). Both are select entities on the mirror's device page (select.py), so automations and agents can change them like any
other setting. This replaced the Home Assistant automation the panel used to write for each mirror (Dec 2, 2026).

The runner follows the display's own "Someone there" binary sensor:
- it turns on and a walk-up pane is set: remember what the display shows, then show the walk-up pane;
- it stays off for `walk_up_after` minutes: go back to the remembered pane, but only if the display still shows the walk-up pane
  (a pane someone or an automation chose in the meantime is left alone);
- someone comes back before then: the timer is cancelled and nothing changes.
A display running a draft preview is left alone. Nothing here talks to the mirror; it only changes the display's pane.
"""

from __future__ import annotations

from typing import Any

from homeassistant.core import CALLBACK_TYPE, Event, HomeAssistant, callback
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.event import async_call_later, async_track_state_change_event

from .const import DOMAIN, LOGGER

DEFAULT_AFTER = 2


class WalkUp:
    """The walk-up logic of one display. Started by its walk-up pane entity, stopped when that entity goes."""

    def __init__(self, hass: HomeAssistant, manager: Any, display_id: str) -> None:
        self.hass = hass
        self._manager = manager
        self._display_id = display_id
        self._sensor: str | None = None
        self._unsub_state: CALLBACK_TYPE | None = None
        self._unsub_timer: CALLBACK_TYPE | None = None
        self.back_to: str | None = None          # the pane to go back to, while a walk-up is showing

    def _record(self) -> dict[str, Any]:
        return self._manager.display_store.displays.get(self._display_id) or {}

    def _sensor_id(self) -> str | None:
        return er.async_get(self.hass).async_get_entity_id("binary_sensor", DOMAIN, f"{DOMAIN}_{self._display_id}_someone_there")

    @callback
    def start(self) -> None:
        """Follow the display's Someone there sensor (again, if it changed: the mirror was connected after this started)."""
        sensor = self._sensor_id()
        if sensor == self._sensor and self._unsub_state:
            return
        if self._unsub_state:
            self._unsub_state()
            self._unsub_state = None
        self._sensor = sensor
        if sensor:
            self._unsub_state = async_track_state_change_event(self.hass, [sensor], self._changed)

    @callback
    def stop(self) -> None:
        for unsub in (self._unsub_state, self._unsub_timer):
            if unsub:
                unsub()
        self._unsub_state = self._unsub_timer = None
        self.back_to = None

    @callback
    def _cancel_timer(self) -> None:
        if self._unsub_timer:
            self._unsub_timer()
            self._unsub_timer = None

    @callback
    def _changed(self, event: Event) -> None:
        new = event.data.get("new_state")
        old = event.data.get("old_state")
        state = new.state if new else None
        if state == (old.state if old else None):
            return
        if state == "on":
            self._cancel_timer()
            self.hass.async_create_task(self._arrived())
        elif state == "off" and self.back_to:
            self._cancel_timer()
            minutes = self._record().get("walk_up_after") or DEFAULT_AFTER
            self._unsub_timer = async_call_later(self.hass, minutes * 60, self._gone)

    async def _arrived(self) -> None:
        record = self._record()
        pane = record.get("walk_up_pane")
        if not pane or pane not in self._manager.pane_ids() or self._manager.preview_pane_id(self._display_id):
            return
        if self.back_to:
            return                                   # the same visit (they stood still, or the sensor blinked): keep what they chose since
        now = record.get("pane")
        if now == pane:
            return                                   # already there (a second walk-up, or the person chose it): nothing to go back to
        self.back_to = now
        problem = await self._manager.set_display_pane(self._display_id, pane)
        if problem:
            self.back_to = None
            LOGGER.warning("Walk-up on %s could not show %s: %s", self._display_id, pane, problem)

    @callback
    def _gone(self, _now: Any) -> None:
        self._unsub_timer = None
        self.hass.async_create_task(self._go_back())

    async def _go_back(self) -> None:
        back, self.back_to = self.back_to, None
        record = self._record()
        if not back or self._manager.preview_pane_id(self._display_id):
            return
        if record.get("pane") != record.get("walk_up_pane"):
            return                                   # someone chose another pane while they were there: keep it
        problem = await self._manager.set_display_pane(self._display_id, back)
        if problem:
            LOGGER.warning("Walk-up on %s could not go back to %s: %s", self._display_id, back, problem)
