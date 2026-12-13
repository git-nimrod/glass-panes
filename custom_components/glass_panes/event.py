"""The Gesture event of every display that has a mirror.

A mirror that takes a swipe (left, right, up or down), or a press of a Gen 2 mirror's bottom button (button_tap, button_double,
button_hold), says so to Lemon Glass Panes (api.DisplayGestureView), and this entity fires with that event type, so an automation can
act on it: a swipe up for the lights, a button hold for the music. Only the word arrives; the camera's numbers and pictures never leave
the mirror. Sideways swipes, and a button set to next or back, still change the pane by themselves on the mirror.
"""

from __future__ import annotations

from homeassistant.components.event import EventEntity
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import mirror_lib
from .const import SIGNAL_GESTURE
from .mirror_entities import MirrorControl, async_setup_controls


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    await async_setup_controls(hass, entry, async_add_entities, "event", Gesture.suffix, Gesture)


class Gesture(MirrorControl, EventEntity):
    """A gesture made in front of the mirror, as the mirror reported it."""

    suffix = "gesture"
    _attr_name = "Gesture"
    _attr_icon = "mdi:gesture-swipe"
    _attr_event_types = list(mirror_lib.GESTURES)

    async def async_added_to_hass(self) -> None:
        @callback
        def made(display_id: str, gesture: str) -> None:
            if display_id == self._display_id and gesture in self.event_types:
                self._trigger_event(gesture)
                self.async_write_ha_state()

        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_GESTURE, made))

    async def async_update(self) -> None:
        """Nothing to read: the mirror tells Home Assistant when a gesture is made."""
