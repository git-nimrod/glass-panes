"""Binary sensors for every display that has a mirror.

- Someone there: the mirror's camera presence (numbers only, never pictures), read every PRESENCE_EVERY seconds with the light /presence
  call. It needs no webhook and works with every app version, so automations ("switch to the full pane when someone walks up") and
  the player's "show when someone's there" rule can use it straight away. Unknown while presence detection is switched off.
- Page loaded (diagnostic): whether the mirror's page is showing.
"""

from __future__ import annotations

from datetime import timedelta

from homeassistant.components.binary_sensor import BinarySensorDeviceClass, BinarySensorEntity
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.helpers.event import async_track_state_change_event, async_track_time_interval

from .mirror_entities import MirrorControl, async_setup_controls

PRESENCE_EVERY = timedelta(seconds=3)       # quick enough for "walk up and it changes"; the call is a few hundred bytes on the home network


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    await async_setup_controls(hass, entry, async_add_entities, "binary_sensor", SomeoneThere.suffix, SomeoneThere)
    await async_setup_controls(hass, entry, async_add_entities, "binary_sensor", PageLoaded.suffix, PageLoaded)


class SomeoneThere(MirrorControl, BinarySensorEntity):
    """Someone in front of the mirror, as the mirror decides it: its camera, plus the display's other presence sensor when one is
    chosen in its Settings (for a room too dark for the camera). That sensor's changes are passed to the mirror straight away, and
    every read checks the mirror still has them right (a mirror that restarted, or one that was off when it changed, catches up)."""

    suffix = "someone_there"
    _attr_name = "Someone there"
    _attr_device_class = BinarySensorDeviceClass.OCCUPANCY

    def __init__(self, manager, display_id: str) -> None:
        super().__init__(manager, display_id)
        self._present: bool | None = None
        self._read_at: float | None = None        # when the mirror was last asked (mirror_events' clock)
        self._watched: str | None = None
        self._unwatch = None

    async def async_added_to_hass(self) -> None:
        async def read() -> None:
            before = (self._present, self._attr_available)
            await self.async_update()
            if (self._present, self._attr_available) != before:      # write only when it changes: no state churn every 3 seconds
                self.async_write_ha_state()

        async def poll(_now) -> None:
            # a mirror that says when presence changes (its `events` capability) is asked once a minute, not every 3 seconds
            if not self._manager.mirror_events.slow(self._display_id, self._read_at):
                await read()

        self.async_on_remove(async_track_time_interval(self.hass, poll, PRESENCE_EVERY, cancel_on_shutdown=True))
        self.async_on_remove(self._manager.mirror_events.listen(self._display_id, {"presence"}, read))
        self.async_on_remove(self._stop_watching)

    def _stop_watching(self) -> None:
        if self._unwatch:
            self._unwatch()
        self._unwatch = None
        self._watched = None

    def _sensor_on(self, entity_id: str) -> bool:
        state = self.hass.states.get(entity_id)
        return state is not None and state.state == "on"

    def _watch(self) -> None:
        """Follow the display's other presence sensor (it can be chosen, changed or cleared at any time)."""
        wanted = self._manager.presence_sensor_of(self._display_id)
        if wanted == self._watched:
            return
        self._stop_watching()
        if not wanted:
            return
        self._watched = wanted

        async def changed(event) -> None:
            await self._manager.mirror_external_presence(self._display_id, self._sensor_on(wanted))
        self._unwatch = async_track_state_change_event(self.hass, [wanted], changed)

    async def async_update(self) -> None:
        self._watch()
        problem, result = await self._manager.mirror_presence(self._display_id)
        self._read_at = self._manager.mirror_events.now()
        ok = problem is None and bool(result) and result.get("ok") is True
        self._attr_available = ok
        # the camera may be off or missing while the other presence sensor says someone is there: that counts on its own
        self._present = bool(result.get("present")) if ok and (result.get("running") or result.get("external")) else None
        if ok and isinstance(result.get("external"), bool):
            # what the mirror holds against what the sensor says: only a difference is sent, so a quiet room costs nothing
            want = self._sensor_on(self._watched) if self._watched else False
            if result["external"] != want:
                await self._manager.mirror_external_presence(self._display_id, want)

    @property
    def is_on(self) -> bool | None:
        return self._present


class PageLoaded(MirrorControl, BinarySensorEntity):
    suffix = "page_loaded"
    _attr_name = "Page loaded"
    _attr_icon = "mdi:web-check"
    _attr_entity_category = EntityCategory.DIAGNOSTIC

    @property
    def is_on(self) -> bool | None:
        value = (self._status or {}).get("page_ok")
        return value if isinstance(value, bool) else None
