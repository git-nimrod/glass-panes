"""A brightness `number` (0 to 100 %) for every display that has a mirror: the backlight level asked for.

While "Screen follows presence" is on (app 1.0.0 or the Linux kiosk), the screen may show less than this while nobody is there: the `Brightness now`
sensor shows what it really shows, and `Away brightness` (also here) is the level it dims to.

Setting it does what the Settings page's brightness slider does. The mirror reports -1 when Android is in charge of the backlight
(nothing has been set); the number then shows as unknown until a value is set. Note: on the tested mirror Android refuses a backlight
below about 4 % (10 of 255), so 0 means "as dark as the panel goes", not "off" (see the plan for the screen switch).
"""

from __future__ import annotations

from homeassistant.components.number import NumberEntity, NumberMode
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import PERCENTAGE, EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import mirror_lib
from .manager import Manager
from .mirror_entities import MirrorControl, async_setup_controls


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    await async_setup_controls(hass, entry, async_add_entities, "number", DisplayBrightness.suffix, DisplayBrightness)
    await async_setup_controls(hass, entry, async_add_entities, "number", AwayBrightness.suffix, AwayBrightness)


class DisplayBrightness(MirrorControl, NumberEntity):
    suffix = "brightness"
    _attr_name = "Brightness"
    _attr_icon = "mdi:brightness-6"
    _attr_native_min_value = 0
    _attr_native_max_value = 100
    _attr_native_step = 1
    _attr_native_unit_of_measurement = PERCENTAGE
    _attr_mode = NumberMode.SLIDER

    def __init__(self, manager: Manager, display_id: str) -> None:
        super().__init__(manager, display_id)

    @property
    def native_value(self) -> float | None:
        value = (self._status or {}).get("brightness")
        return float(value) if isinstance(value, (int, float)) and 0 <= value <= 100 else None

    async def async_set_native_value(self, value: float) -> None:
        await self._command(lambda: self._manager.mirror_set_brightness(self._display_id, int(round(value))))


class AwayBrightness(MirrorControl, NumberEntity):
    """The light level the mirror dims to by itself while nobody is there (0 = dark), when Screen follows presence is on."""

    suffix = "away_brightness"
    _attr_name = "Away brightness"
    _attr_icon = "mdi:brightness-4"
    _attr_entity_category = EntityCategory.CONFIG
    _attr_native_min_value = 0
    _attr_native_max_value = 100
    _attr_native_step = 1
    _attr_native_unit_of_measurement = PERCENTAGE
    _attr_mode = NumberMode.SLIDER

    def _value(self) -> Any:
        return ((self._status or {}).get("presence") or {}).get("settings", {}).get("away_brightness")

    @property
    def available(self) -> bool:
        v = self._value()
        return super().available and (self._status is None or (mirror_lib.can(self._status, "presence_screen")
                                                               and isinstance(v, int) and not isinstance(v, bool)))

    @property
    def native_value(self) -> float | None:
        v = self._value()
        return float(v) if isinstance(v, int) and not isinstance(v, bool) and 0 <= v <= 100 else None

    async def async_set_native_value(self, value: float) -> None:
        await self._command(lambda: self._manager.mirror_tune(self._display_id, {"away": int(round(value))}))
