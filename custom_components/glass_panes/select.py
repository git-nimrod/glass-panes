"""One `select` entity per display: its options are the panes, its state is the pane the display is showing.

Choosing an option (select.select_option, or an automation doing the same) makes the display switch panes, so every
native Home Assistant trigger already works for switching: a state change, a time, a presence sensor, a scene.
"""

from __future__ import annotations

from typing import Any

from homeassistant.components.select import SelectEntity
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import EntityCategory
from homeassistant.core import HomeAssistant, callback
from homeassistant.exceptions import ServiceValidationError
from homeassistant.helpers import device_registry as dr
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from .const import (
    DOMAIN,
    SIGNAL_DISPLAY_ADDED,
    SIGNAL_DISPLAY_REMOVED,
    SIGNAL_DISPLAY_UPDATED,
    SIGNAL_PANES_CHANGED,
)
from .manager import Manager
from . import mirror_lib
from .mirror_entities import MirrorControl, ScheduleSetting, async_setup_controls
from .screen_lib import MODES
from .walk_up import WalkUp


async def async_setup_entry(
    hass: HomeAssistant, entry: ConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback
) -> None:
    manager: Manager = hass.data[DOMAIN]["manager"]
    async_add_entities([DisplayPaneSelect(manager, display_id) for display_id in sorted(manager.display_store.displays)])

    @callback
    def display_added(display_id: str) -> None:
        async_add_entities([DisplayPaneSelect(manager, display_id)])

    @callback
    def display_removed(display_id: str) -> None:
        entities = er.async_get(hass)
        if entity_id := entities.async_get_entity_id("select", DOMAIN, f"{DOMAIN}_{display_id}"):
            entities.async_remove(entity_id)
        devices = dr.async_get(hass)
        if device := devices.async_get_device_by_identifier((DOMAIN, display_id), entry.entry_id):
            devices.async_remove_device(device.id)

    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_DISPLAY_ADDED, display_added))
    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_DISPLAY_REMOVED, display_removed))
    await async_setup_controls(hass, entry, async_add_entities, "select", DisplayScreenMode.suffix, DisplayScreenMode)
    for cls in (PresenceSensitivity, PresenceHold, UpdateStyle, FadeIn, WalkUpPane, WalkUpAfter, ButtonTap, ButtonDouble, ButtonHold,
                ScreenOrientation):
        await async_setup_controls(hass, entry, async_add_entities, "select", cls.suffix, cls)


class DisplayPaneSelect(SelectEntity):
    """The pane a display is showing."""

    _attr_has_entity_name = True
    _attr_name = None            # the entity takes the device's name, so it is select.glass_panes_<display>
    _attr_should_poll = False
    _attr_icon = "mdi:monitor-dashboard"

    def __init__(self, manager: Manager, display_id: str) -> None:
        self._manager = manager
        self._display_id = display_id
        self._attr_unique_id = f"{DOMAIN}_{display_id}"
        self._refresh()

    def _refresh(self) -> None:
        record = self._manager.display_store.displays.get(self._display_id)
        options = self._manager.pane_ids()
        preview = self._manager.preview_pane_id(self._display_id)      # a live "show on the mirror" preview takes over for a while
        pane = preview or (record["pane"] if record else None)
        if preview and preview not in options:
            options = [*options, preview]
        self._attr_options = options
        self._attr_current_option = pane if pane in options else None
        # changes whenever the pane on screen (or its bindings) is saved, so the mirror reloads it without a pane switch
        self._attr_extra_state_attributes = {"pane_revision": self._manager.pane_revision(self._display_id, self._attr_current_option)}
        # a camera in a corner over the pane (glass_panes.show_camera); the player draws it while this is here
        if overlay := self._manager.camera_overlay(self._display_id):
            self._attr_extra_state_attributes["camera_overlay"] = overlay
        # entity -> a number: an image widget fetches that entity's picture again when its number changes (glass_panes.refresh_picture)
        if pictures := self._manager.picture_revisions(self._display_id):
            self._attr_extra_state_attributes["picture_revisions"] = pictures
        self._device_name = f"Glass Panes {record['name']}" if record else None
        if record:
            self._attr_device_info = DeviceInfo(
                identifiers={(DOMAIN, self._display_id)},
                # The device name stays "Glass Panes <name>" after the Lemon Glass Panes rename (Dec 1, 2026): every entity id is made
                # from it (select.glass_panes_<display>, binary_sensor.glass_panes_<display>_someone_there ...), and automations use them.
                name=self._device_name,
                manufacturer="Lemon Glass Panes",
                model="Display",
            )

    async def async_added_to_hass(self) -> None:
        @callback
        def display_updated(display_id: str) -> None:
            if display_id == self._display_id:
                self._changed()

        @callback
        def panes_changed() -> None:
            self._changed()

        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_DISPLAY_UPDATED, display_updated))
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_PANES_CHANGED, panes_changed))

    @callback
    def _changed(self) -> None:
        self._refresh()
        # keep the device's name in step if the display was renamed (unless the user renamed the device themselves)
        devices = dr.async_get(self.hass)
        entry_id = self.registry_entry.config_entry_id if self.registry_entry else None
        device = devices.async_get_device_by_identifier((DOMAIN, self._display_id), entry_id) if entry_id else None
        # our own copy of the name: reading it back out of DeviceInfo stops working in Home Assistant 2027.12
        if device and self._device_name and device.name != self._device_name:
            devices.async_update_device(device.id, name=self._device_name)
        self.async_write_ha_state()

    async def async_select_option(self, option: str) -> None:
        problem = await self._manager.set_display_pane(self._display_id, option)
        if problem:
            raise ServiceValidationError(problem)


class DisplayScreenMode(ScheduleSetting, SelectEntity):
    """How the screen of a display's mirror is run: Manual (the default, the schedule does nothing), Auto (off during quiet hours),
    On or Off (kept that way). Exists while the display has a mirror; the rules are in screen_lib.py."""

    suffix = "screen_mode"
    runs_schedule = True
    _attr_name = "Screen mode"
    _attr_icon = "mdi:monitor-shimmer"
    _attr_options = list(MODES)
    _attr_translation_key = "screen_mode"

    @property
    def current_option(self) -> str | None:
        return self._setting("mode")

    async def async_select_option(self, option: str) -> None:
        if option not in MODES:
            raise ServiceValidationError(f"Screen mode must be one of {', '.join(MODES)}")
        await self._schedule.async_update(self._display_id, mode=option)


class PresenceSensitivity(MirrorControl, SelectEntity):
    """How easily the mirror notices someone, from Up close only to Anything it sees (mirror_lib.PRESENCE_SENSITIVITY). Shows the choice closest to what the
    mirror has, so exact numbers set under Advanced still show their nearest name."""

    suffix = "presence_sensitivity"
    _attr_name = "Presence sensitivity"
    _attr_icon = "mdi:motion-sensor"
    _attr_options = list(mirror_lib.PRESENCE_SENSITIVITY)
    _attr_translation_key = "presence_sensitivity"

    @property
    def current_option(self) -> str | None:
        return mirror_lib.nearest_sensitivity(((self._status or {}).get("presence") or {}).get("settings") or {})

    async def async_select_option(self, option: str) -> None:
        if option not in mirror_lib.PRESENCE_SENSITIVITY:
            raise ServiceValidationError("Presence sensitivity must be " + ", ".join(mirror_lib.PRESENCE_SENSITIVITY))
        await self._command(lambda: self._manager.mirror_tune(self._display_id, dict(mirror_lib.PRESENCE_SENSITIVITY[option])))


class PresenceHold(MirrorControl, SelectEntity):
    """How long "someone there" lasts after the last movement: 30 s, 1, 2, 5 or 10 minutes (600 s, the most the mirror takes)."""

    suffix = "presence_hold"
    _attr_name = "Presence stays on for"
    _attr_icon = "mdi:timer-sand"
    _attr_options = list(mirror_lib.PRESENCE_HOLD)
    _attr_translation_key = "presence_hold"

    @property
    def current_option(self) -> str | None:
        return mirror_lib.nearest_hold(((self._status or {}).get("presence") or {}).get("settings") or {})

    async def async_select_option(self, option: str) -> None:
        if option not in mirror_lib.PRESENCE_HOLD:
            raise ServiceValidationError("Choose 30 seconds, 1, 2, 5 or 10 minutes")
        await self._command(lambda: self._manager.mirror_tune(self._display_id, {"hold": mirror_lib.PRESENCE_HOLD[option]}))


class ScreenOrientation(MirrorControl, SelectEntity):
    """Which way up the mirror's picture is: portrait (the panel stood up, as shipped), landscape for a mirror mounted on its side, or
    either one upside down. The mirror applies it at once and keeps it. A setting, so it sits under Configuration. Only a kiosk with
    the rotation capability (every Android app, and the Linux kiosk when wlr-randr is installed). Panes keep their tall 1080x1920
    layout: on a wide screen the player shows them as a tall strip in the middle."""

    suffix = "orientation"
    _attr_name = "Screen orientation"
    _attr_icon = "mdi:phone-rotate-landscape"
    _attr_entity_category = EntityCategory.CONFIG
    _attr_options = list(mirror_lib.ORIENTATIONS)
    _attr_translation_key = "orientation"

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or mirror_lib.can(self._status, "rotation"))

    @property
    def current_option(self) -> str | None:
        return (self._status or {}).get("orientation")

    async def async_select_option(self, option: str) -> None:
        if option not in mirror_lib.ORIENTATIONS:
            raise ServiceValidationError("Screen orientation must be one of " + ", ".join(mirror_lib.ORIENTATIONS))
        await self._command(lambda: self._manager.mirror_set_orientation(self._display_id, option))


class UpdateStyle(MirrorControl, SelectEntity):
    """How often the display redraws: Live (as things change), Calm (in batches every few seconds) or Still (about once a minute, with
    animations paused, like an e-ink screen). Stored in Home Assistant with the display; the player follows this entity."""

    suffix = "update_style"
    _attr_name = "Update style"
    _attr_icon = "mdi:update"
    _attr_options = list(mirror_lib.UPDATE_STYLES)
    _attr_translation_key = "update_style"

    async def async_added_to_hass(self) -> None:
        """Nothing to read on the mirror: follow the stored setting."""
        @callback
        def changed(display_id: str) -> None:
            if display_id == self._display_id:
                self.async_write_ha_state()

        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_DISPLAY_UPDATED, changed))

    async def async_update(self) -> None:
        """Nothing to read: the value lives in Home Assistant."""

    @property
    def current_option(self) -> str | None:
        record = self._manager.display_store.displays.get(self._display_id) or {}
        return record.get("update_style") or "live"

    async def async_select_option(self, option: str) -> None:
        problem = await self._manager.set_update_style(self._display_id, option)
        if problem:
            raise ServiceValidationError(problem)


class FadeIn(UpdateStyle):
    """How long the pane takes to fade in when the screen light comes on (for example when someone walks up and an automation turns
    the brightness up): Off, 0.5, 1, 2 or 3 seconds. Stored in Home Assistant with the display, like the update style; the player
    keeps the pane invisible while the screen is dark and fades it in when the light comes on (player/fadein.js)."""

    suffix = "fade_in"
    _attr_name = "Fade in"
    _attr_icon = "mdi:transition"
    _attr_options = list(mirror_lib.FADE_INS)
    _attr_translation_key = "fade_in"

    @property
    def current_option(self) -> str | None:
        record = self._manager.display_store.displays.get(self._display_id) or {}
        return record.get("fade_in") or "off"

    async def async_select_option(self, option: str) -> None:
        problem = await self._manager.set_fade_in(self._display_id, option)
        if problem:
            raise ServiceValidationError(problem)


WALK_UP_STAY = "Stay on the same pane"            # the walk-up pane option for "no walk-up" (a pane id is lowercase, so it can't be this)
WALK_UP_AFTER = {"m1": 1, "m2": 2, "m5": 5, "m10": 10}


class WalkUpPane(UpdateStyle):
    """The pane shown when someone walks up to the mirror, or "Stay on the same pane". While this entity exists and is enabled it
    also runs the walk-up (walk_up.py), so disabling it stops walk-up, like the Screen mode entity and its schedule."""

    suffix = "walk_up_pane"
    _attr_name = "Pane when someone walks up"
    _attr_icon = "mdi:walk"
    _attr_entity_category = EntityCategory.CONFIG
    _attr_translation_key = None

    def __init__(self, manager: Manager, display_id: str) -> None:
        super().__init__(manager, display_id)
        self._runner = WalkUp(manager.hass, manager, display_id)

    @property
    def options(self) -> list[str]:
        return [WALK_UP_STAY, *self._manager.pane_ids()]

    async def async_added_to_hass(self) -> None:
        @callback
        def changed(display_id: str) -> None:
            if display_id == self._display_id:
                self._runner.start()          # the Someone there sensor may have come or gone with the mirror
                self.async_write_ha_state()

        @callback
        def panes_changed(*_args) -> None:
            self.async_write_ha_state()

        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_DISPLAY_UPDATED, changed))
        self.async_on_remove(async_dispatcher_connect(self.hass, SIGNAL_PANES_CHANGED, panes_changed))
        self._runner.start()
        self.async_on_remove(self._runner.stop)

    @property
    def current_option(self) -> str | None:
        record = self._manager.display_store.displays.get(self._display_id) or {}
        pane = record.get("walk_up_pane")
        return pane if pane in self._manager.pane_ids() else WALK_UP_STAY

    async def async_select_option(self, option: str) -> None:
        if option != WALK_UP_STAY and option not in self._manager.pane_ids():
            raise ServiceValidationError(f"There is no pane '{option}'")
        errors, _ = await self._manager.save_display({"id": self._display_id, "walk_up_pane": "" if option == WALK_UP_STAY else option})
        if errors:
            raise ServiceValidationError("; ".join(errors))


class WalkUpAfter(UpdateStyle):
    """How long after the last person leaves the mirror goes back to what it showed before the walk-up: 1, 2, 5 or 10 minutes."""

    suffix = "walk_up_after"
    _attr_name = "Go back after"
    _attr_icon = "mdi:timer-sand"
    _attr_entity_category = EntityCategory.CONFIG
    _attr_options = list(WALK_UP_AFTER)
    _attr_translation_key = "walk_up_after"

    @property
    def current_option(self) -> str | None:
        record = self._manager.display_store.displays.get(self._display_id) or {}
        minutes = record.get("walk_up_after") or 2
        return next((k for k, v in WALK_UP_AFTER.items() if v == minutes), "m2")

    async def async_select_option(self, option: str) -> None:
        if option not in WALK_UP_AFTER:
            raise ServiceValidationError("Choose 1, 2, 5 or 10 minutes")
        errors, _ = await self._manager.save_display({"id": self._display_id, "walk_up_after": WALK_UP_AFTER[option]})
        if errors:
            raise ServiceValidationError("; ".join(errors))


class ButtonAction(MirrorControl, SelectEntity):
    """What one press of the mirror's bottom button does on the mirror: nothing, screen on/off, reload, next or previous pane. Every
    press also fires the Gesture event (button_tap, ...), so an automation can do more. Only a kiosk with the button capability
    (the Gen 2 mirror's Linux kiosk); a setting, so it sits under Configuration."""

    press = ""
    _attr_icon = "mdi:gesture-tap-button"
    _attr_entity_category = EntityCategory.CONFIG
    _attr_options = list(mirror_lib.BUTTON_ACTIONS)
    _attr_translation_key = "button_action"

    def _button(self) -> dict[str, Any]:
        return (self._status or {}).get("button") or {}

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or (mirror_lib.can(self._status, "button") and bool(self._button())))

    @property
    def current_option(self) -> str | None:
        return self._button().get(self.press)

    async def async_select_option(self, option: str) -> None:
        await self._command(lambda: self._manager.mirror_button(self._display_id, self.press, option))


class ButtonTap(ButtonAction):
    press = "tap"
    suffix = "button_tap"
    _attr_name = "Button tap"


class ButtonDouble(ButtonAction):
    press = "double"
    suffix = "button_double"
    _attr_name = "Button double press"


class ButtonHold(ButtonAction):
    press = "hold"
    suffix = "button_hold"
    _attr_name = "Button hold"
