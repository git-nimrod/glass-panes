"""Diagnostic sensors for every display that has a mirror: what the mirror itself measures (its /status, read every 30 seconds
with the other controls). They fill the device page's Diagnostic section and can drive automations (for example a warning when
memory runs low).
"""

from __future__ import annotations

from typing import Any

from homeassistant.components.sensor import SensorDeviceClass, SensorEntity, SensorStateClass
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import EntityCategory, UnitOfInformation, UnitOfTime
from homeassistant.core import HomeAssistant
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .mirror_entities import MirrorControl, async_setup_controls


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    for cls in (MemoryAvailable, AppMemory, AppUptime, AppVersion, ClockBehind, BrightnessNow, RoomLight):
        await async_setup_controls(hass, entry, async_add_entities, "sensor", cls.suffix, cls)


class _Diagnostic(MirrorControl, SensorEntity):
    _attr_entity_category = EntityCategory.DIAGNOSTIC

    def _memory(self, field: str) -> Any:
        value = ((self._status or {}).get("memory") or {}).get(field)
        return value if isinstance(value, (int, float)) and not isinstance(value, bool) and value >= 0 else None


class MemoryAvailable(_Diagnostic):
    suffix = "memory_available"
    _attr_name = "Memory available"
    _attr_icon = "mdi:memory"
    _attr_device_class = SensorDeviceClass.DATA_SIZE
    _attr_native_unit_of_measurement = UnitOfInformation.MEGABYTES
    _attr_state_class = SensorStateClass.MEASUREMENT

    @property
    def native_value(self) -> Any:
        return self._memory("available_mb")


class AppMemory(_Diagnostic):
    suffix = "app_memory"
    _attr_name = "Mirror app memory"
    _attr_icon = "mdi:memory"
    _attr_device_class = SensorDeviceClass.DATA_SIZE
    _attr_native_unit_of_measurement = UnitOfInformation.MEGABYTES
    _attr_state_class = SensorStateClass.MEASUREMENT

    @property
    def native_value(self) -> Any:
        return self._memory("app_total_pss_mb")


class AppUptime(_Diagnostic):
    suffix = "app_uptime"
    _attr_name = "Mirror app running for"
    _attr_icon = "mdi:timer-outline"
    _attr_device_class = SensorDeviceClass.DURATION
    _attr_native_unit_of_measurement = UnitOfTime.SECONDS
    _attr_suggested_unit_of_measurement = UnitOfTime.HOURS

    @property
    def native_value(self) -> Any:
        value = (self._status or {}).get("uptime_s")
        # in steps of 5 minutes: a new number at every 30 s poll was a history row each time, 2,880 a day per mirror
        return int(value) // 300 * 300 if isinstance(value, (int, float)) and not isinstance(value, bool) else None


class AppVersion(_Diagnostic):
    """The app's version. A test build (a four-part name such as 0.13.8.12, which every test build keeps) also shows the build number
    that is running, since only that number tells test builds apart: "0.13.8.12 (build 130824)". A release shows just "1.0.0"."""

    suffix = "app_version"
    _attr_name = "Mirror app version"
    _attr_icon = "mdi:application-cog-outline"

    @property
    def native_value(self) -> Any:
        return app_version_text(self._status)


class ClockBehind(_Diagnostic):
    """How far the mirror's own clock is behind Home Assistant's (Mirror app 1.4.1). A Gen 1 mirror has no clock battery and can start
    in 1970; when its built-in app may not set the clock, the pane draws Home Assistant's time instead and reports the gap here
    (public #62). 0 means the clocks agree. Unknown with an older app or the Linux kiosk."""

    suffix = "clock_behind"
    _attr_name = "Clock behind Home Assistant"
    _attr_icon = "mdi:clock-alert-outline"
    _attr_device_class = SensorDeviceClass.DURATION
    _attr_native_unit_of_measurement = UnitOfTime.SECONDS

    @property
    def native_value(self) -> Any:
        value = ((self._status or {}).get("clock") or {}).get("offset_s")
        return value if isinstance(value, int) and not isinstance(value, bool) else None


def app_version_text(status: dict[str, Any] | None) -> str | None:
    """The Mirror app version sensor's text (see AppVersion)."""
    status = status or {}
    version = status.get("version")
    if not isinstance(version, str) or not version:
        return None
    update = status.get("update") if isinstance(status.get("update"), dict) else {}
    build = update.get("running_version_code") or update.get("version_code")
    if version.count(".") >= 3 and isinstance(build, int) and not isinstance(build, bool):
        return f"{version} (build {build})"
    return version


class BrightnessNow(MirrorControl, SensorEntity):
    """What the screen shows right now (0-100 %). Differs from the Brightness number while the screen is off or, with Screen follows
    presence, dimmed because nobody is there. Only a kiosk that reports `brightness_now` (app 1.0.0 and the Linux kiosk)."""

    suffix = "brightness_now"
    _attr_name = "Brightness now"
    _attr_icon = "mdi:brightness-percent"
    _attr_native_unit_of_measurement = "%"

    def _value(self) -> Any:
        v = (self._status or {}).get("brightness_now")
        return v if isinstance(v, int) and not isinstance(v, bool) and 0 <= v <= 100 else None

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or self._value() is not None)

    @property
    def native_value(self) -> int | None:
        return self._value()


def room_light(status: dict[str, Any] | None) -> int | None:
    """How bright the camera's picture is, as 0-100 %, from the presence block of /status (`picture_brightness`, 0-255).
    None while the camera is not running or has not looked yet. Numbers only: no picture ever leaves the mirror."""
    presence = (status or {}).get("presence") or {}
    v = presence.get("picture_brightness")
    if presence.get("state") != "running" or not isinstance(v, (int, float)) or isinstance(v, bool) or not 0 <= v <= 255:
        return None
    return round(v * 100 / 255)


class RoomLight(MirrorControl, SensorEntity):
    """How light the room looks to the mirror's presence camera (0-100 %), read with the other controls every 30 seconds. A rough,
    relative level for automations (dim the mirror in a dark room), not lux: the camera adjusts its own exposure and looks through
    the glass. Unavailable while presence detection is off."""

    suffix = "room_light"
    _attr_name = "Room light"
    _attr_icon = "mdi:theme-light-dark"
    _attr_native_unit_of_measurement = "%"
    _attr_state_class = SensorStateClass.MEASUREMENT

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or room_light(self._status) is not None)

    @property
    def native_value(self) -> int | None:
        return room_light(self._status)
