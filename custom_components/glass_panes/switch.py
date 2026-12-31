"""Switches for every display that has a mirror.

- Presence detection: the camera presence on the mirror (someone in front of it). On means the mirror is watching its camera for
  changes in light (numbers only, never pictures).
- Screen (mirror app 0.13.0 and later): the screen on or off. Off is Android's sleep, which mirror-android-2 and later make fully
  black. The CPU and network stay awake, so Home Assistant can switch it back on. Switching off needs a one-time step on the mirror
  (`adb shell dpm set-active-admin com.nimrod.mirrorkiosk/.ScreenAdmin`); without it the switch reports the mirror's plain-words reason.
  With an older app the switch is unavailable.

- Bluetooth proxy, Voice, Wake word (mirror app 0.13.0 and later): all OFF by default, and the
  mirror runs nothing for them until one is switched on. With Bluetooth proxy or Voice on, the mirror shows up in Home Assistant as
  an ESPHome device (Settings > Devices & services, "Discovered"); adding it there is what makes Home Assistant use it, and Home
  Assistant then hands the mirror an encryption key by itself. Voice works only after that (the switch's `voice_state` says what it
  waits for). Wake word listens on the mirror itself and needs Voice; a sign shows on the mirror's screen whenever its mic is open.
  With an older app these switches are unavailable.

The Screen switch works with the display's Screen mode (select) and quiet hours (two time entities), see screen_schedule.py. While the
mode is Always on or Always off, switching it the other way is refused with a plain reason.

- Start-up logo (mirror app 1.2.0 and later, Linux kiosk 0.1.4): the logo above the loading bar while the mirror starts. On by default; off leaves only
  the bar. Either way, words show only when a start-up step is slow.

Both follow the mirror's real state, so they change by themselves if something else changes it.
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from homeassistant.components.switch import SwitchEntity
from homeassistant.config_entries import ConfigEntry
from homeassistant.const import EntityCategory
from homeassistant.core import HomeAssistant
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback
from homeassistant.helpers.event import async_call_later

from . import mirror_lib
from .mirror_entities import MirrorControl, async_setup_controls

REREAD_AFTER_S = 4          # the Screen switch reads the mirror again this long after a switch (DisplayScreen._read_again_soon)


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry, async_add_entities: AddConfigEntryEntitiesCallback) -> None:
    await async_setup_controls(hass, entry, async_add_entities, "switch", DisplayPresence.suffix, DisplayPresence)
    await async_setup_controls(hass, entry, async_add_entities, "switch", DisplayScreen.suffix, DisplayScreen)
    await async_setup_controls(hass, entry, async_add_entities, "switch", ScreenFollowsPresence.suffix, ScreenFollowsPresence)
    await async_setup_controls(hass, entry, async_add_entities, "switch", SwipeBetweenPanes.suffix, SwipeBetweenPanes)
    await async_setup_controls(hass, entry, async_add_entities, "switch", StartupLogo.suffix, StartupLogo)
    # "Casting from phones" (CastingFromPhones, below) is held back from 1.0 (owner, Nov 30, 2026): only Android and desktop apps
    # speak FCast, no iPhone app does. It is on the roadmap; the mirror's receiver stays in the app, off, until then.
    await async_setup_controls(hass, entry, async_add_entities, "switch", MusicAssistantPlayer.suffix, MusicAssistantPlayer)
    for cls in (DisplayBluetoothProxy, DisplayVoice, DisplayWakeWord, DisplayWakeChime, EsphomeLock):
        await async_setup_controls(hass, entry, async_add_entities, "switch", cls.suffix, cls)


class DisplayPresence(MirrorControl, SwitchEntity):
    suffix = "presence"
    _attr_name = "Presence detection"
    _attr_icon = "mdi:motion-sensor"

    @property
    def is_on(self) -> bool | None:
        enabled = ((self._status or {}).get("presence") or {}).get("settings", {}).get("enabled")
        return enabled if isinstance(enabled, bool) else None

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_set_presence(self._display_id, True))

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_set_presence(self._display_id, False))


class DisplayScreen(MirrorControl, SwitchEntity):
    suffix = "screen"
    _attr_name = "Screen"
    _attr_icon = "mdi:monitor"

    def _screen(self) -> dict[str, Any]:
        return (self._status or {}).get("screen") or {}

    @property
    def available(self) -> bool:
        # only a kiosk that lists "screen" in its capabilities (kiosk API, mirror_lib.kiosk_info) and reports the screen state
        return super().available and (self._status is None or (mirror_lib.can(self._status, "screen") and isinstance(self._screen().get("on"), bool)))

    @property
    def is_on(self) -> bool | None:
        on = self._screen().get("on")
        return on if isinstance(on, bool) else None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        ready = self._screen().get("off_ready")
        return {"off_ready": ready} if isinstance(ready, bool) else {}

    async def async_update(self) -> None:
        await super().async_update()
        schedule = self._manager.screen_schedule
        # a Screen mode of Always on / Always off is put back here, from the read this switch makes anyway (no extra calls)
        if schedule is not None and await schedule.observe(self._display_id, self._status):
            self._manager.forget_status_read(self._display_id)      # the read before the change would say the old state for 30 more seconds
            await super().async_update()

    def _forced(self) -> str | None:
        schedule = self._manager.screen_schedule
        if schedule is None or not schedule.is_running(self._display_id):
            return None
        mode = schedule.settings(self._display_id)["mode"]
        return mode if mode in ("on", "off") else None

    async def _switch(self, on: bool) -> None:
        forced = self._forced()
        if forced is not None and (forced == "on") != on:
            raise HomeAssistantError(f"This mirror's screen is set to Always {forced}. Change Screen on the mirror's page to switch it yourself.")
        if self._manager.screen_schedule is not None:
            self._manager.screen_schedule.missed.pop(self._display_id, None)      # the person's choice wins over a switch the schedule still owed
        await self._command(lambda: self._manager.mirror_set_screen(self._display_id, on))
        self._read_again_soon()

    _cancel_reread: Callable[[], None] | None = None

    def _read_again_soon(self) -> None:
        """Read the mirror once more a few seconds after a switch: a screen that went off and lit straight back up (public #63, the
        stock Swipe lock screen) was dark at the read right after the command, so the switch said "off" until the next poll."""
        if self._cancel_reread is not None:
            self._cancel_reread()

        async def again(_now) -> None:
            self._cancel_reread = None
            self._manager.forget_status_read(self._display_id)
            await self.async_update()
            self.async_write_ha_state()

        self._cancel_reread = async_call_later(self.hass, REREAD_AFTER_S, again)

    async def async_will_remove_from_hass(self) -> None:
        if self._cancel_reread is not None:
            self._cancel_reread()
            self._cancel_reread = None
        await super().async_will_remove_from_hass()

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._switch(True)

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._switch(False)


class ScreenFollowsPresence(MirrorControl, SwitchEntity):
    """The mirror lights its own screen the moment its camera sees someone and dims it to Away brightness after "Presence stays on
    for", with no trip through Home Assistant (so no polling delay). Only a kiosk with the presence_screen capability (app 1.0.0
    and the Linux kiosk); the Brightness number stays the level asked for, and the Brightness now sensor shows what the screen really shows."""

    suffix = "screen_follows_presence"
    _attr_name = "Screen follows presence"
    _attr_icon = "mdi:account-eye"

    def _settings(self) -> dict[str, Any]:
        return ((self._status or {}).get("presence") or {}).get("settings") or {}

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or (mirror_lib.can(self._status, "presence_screen")
                                                               and isinstance(self._settings().get("screen_follows"), bool)))

    @property
    def is_on(self) -> bool | None:
        on = self._settings().get("screen_follows")
        return on if isinstance(on, bool) else None

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_tune(self._display_id, {"screen": 1}))

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_tune(self._display_id, {"screen": 0}))


class SwipeBetweenPanes(MirrorControl, SwitchEntity):
    """A quick sideways sweep of a hand in front of the mirror shows the next pane (towards the person's left) or the one before,
    stepping through the panes chosen on the mirror's Settings page (all of them when none are chosen). The mirror sees it as
    motion only and changes its own pane selector. Only a kiosk with the swipes capability."""

    suffix = "swipe_between_panes"
    _attr_name = "Swipe between panes"
    _attr_icon = "mdi:gesture-swipe-horizontal"

    def _settings(self) -> dict[str, Any]:
        return ((self._status or {}).get("presence") or {}).get("settings") or {}

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or (mirror_lib.can(self._status, "swipes")
                                                               and isinstance(self._settings().get("swipes"), bool)))

    @property
    def is_on(self) -> bool | None:
        on = self._settings().get("swipes")
        return on if isinstance(on, bool) else None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        panes = self._settings().get("swipe_panes")
        return {"panes": panes} if isinstance(panes, list) else {}

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_tune(self._display_id, {"swipes": 1}))

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_tune(self._display_id, {"swipes": 0}))


# shortcut: held back until AirPlay/Google Cast (an iPhone can then cast too), see docs/roadmap.md; async_setup_entry does not add it.
class CastingFromPhones(MirrorControl, SwitchEntity):
    """Phone apps that speak FCast (Grayjay, FUTO's FCast sender) can find the mirror on the home network and send it a video, song or
    picture to show full screen. Off by default: while it is on, anyone on the Wi-Fi can put something on the mirror. Only a kiosk
    with the cast capability (Mirror app 1.0.0, the Linux kiosk)."""

    suffix = "casting_from_phones"
    _attr_name = "Casting from phones"
    _attr_icon = "mdi:cast"

    def _cast(self) -> dict[str, Any]:
        return (self._status or {}).get("cast") or {}

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or (mirror_lib.can(self._status, "cast")
                                                               and isinstance(self._cast().get("fcast"), bool)))

    @property
    def is_on(self) -> bool | None:
        on = self._cast().get("fcast")
        return on if isinstance(on, bool) else None

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_cast(self._display_id, "fcast", {"on": 1}))

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_cast(self._display_id, "fcast", {"on": 0}))


class MusicAssistantPlayer(MirrorControl, SwitchEntity):
    """The mirror as a Music Assistant speaker of its own (Sendspin), in step with Music Assistant's other Sendspin speakers, without
    the Speaker media player in between. Off by default. Music Assistant pairs with it by itself through Home Assistant's ESPHome
    integration (Home Assistant 2026.11 and later), so the mirror must be added there too. Only a kiosk with the music_player
    capability."""

    suffix = "music_player"
    _attr_name = "Music Assistant player"
    _attr_icon = "mdi:speaker-wireless"

    def _music(self) -> dict[str, Any]:
        return (self._status or {}).get("music") or {}

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or (mirror_lib.can(self._status, "music_player")
                                                               and isinstance(self._music().get("on"), bool)))

    @property
    def is_on(self) -> bool | None:
        on = self._music().get("on")
        return on if isinstance(on, bool) else None

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        """Never the pairing code: attributes are open to every user and kept by the recorder. The builder, which is for administrators,
        reads the code from the glass_panes/mirror/status command."""
        m = self._music()
        return {k: m[k] for k in ("state", "paired", "server", "volume", "status") if m.get(k) is not None}

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_music(self._display_id, True))

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_music(self._display_id, False))


class StartupLogo(MirrorControl, SwitchEntity):
    """The logo above the loading bar on the mirror's start-up screen. Off leaves only the bar. A setting, so it sits under
    Configuration. Only a kiosk with the boot_screen capability (mirror app 1.2.0, and the Linux kiosk 0.1.4)."""

    suffix = "startup_logo"
    _attr_name = "Start-up logo"
    _attr_icon = "mdi:image-filter-hdr"
    _attr_entity_category = EntityCategory.CONFIG

    def _boot_screen(self) -> dict[str, Any]:
        return (self._status or {}).get("boot_screen") or {}

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or (mirror_lib.can(self._status, "boot_screen")
                                                               and isinstance(self._boot_screen().get("logo"), bool)))

    @property
    def is_on(self) -> bool | None:
        on = self._boot_screen().get("logo")
        return on if isinstance(on, bool) else None

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_boot_logo(self._display_id, True))

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_boot_logo(self._display_id, False))


class EsphomeLock(MirrorControl, SwitchEntity):
    """On (the mirror's default): the mirror's ESPHome port (6053) takes connections only from the Home Assistant address it was paired
    with. Switch it off when Home Assistant reaches the mirror from another address (paired through a domain name or a reverse proxy),
    or the ESPHome integration cannot connect. A setting, so it sits under Configuration. Any kiosk with the esphome capability."""

    suffix = "esphome_lock"
    _attr_name = "ESPHome lock"
    _attr_icon = "mdi:lock-check"
    _attr_entity_category = EntityCategory.CONFIG

    def _esphome(self) -> dict[str, Any]:
        return (self._status or {}).get("esphome") or {}

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or (mirror_lib.can(self._status, "esphome") and isinstance(self._esphome().get("lock_to_ha"), bool)))

    @property
    def is_on(self) -> bool | None:
        on = self._esphome().get("lock_to_ha")
        return on if isinstance(on, bool) else None

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_esphome_lock(self._display_id, True))

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._command(lambda: self._manager.mirror_esphome_lock(self._display_id, False))


class EsphomeFeature(MirrorControl, SwitchEntity):
    """One of the mirror's ESPHome-side features (Bluetooth proxy, voice, wake word): its state comes from /status `esphome`."""

    capability = ""             # the kiosk API name (schema/kiosk_api.json)
    field = ""                  # its on/off field in the `esphome` block

    def _esphome(self) -> dict[str, Any]:
        return (self._status or {}).get("esphome") or {}

    @property
    def available(self) -> bool:
        return super().available and (self._status is None or (mirror_lib.can(self._status, self.capability) and isinstance(self._esphome().get(self.field), bool)))

    @property
    def is_on(self) -> bool | None:
        on = self._esphome().get(self.field)
        return on if isinstance(on, bool) else None

    async def _switch(self, on: bool) -> None:
        await self._command(lambda: self._manager.mirror_set_esphome(self._display_id, self.capability, on))

    async def async_turn_on(self, **kwargs: Any) -> None:
        await self._switch(True)

    async def async_turn_off(self, **kwargs: Any) -> None:
        await self._switch(False)


class DisplayBluetoothProxy(EsphomeFeature):
    suffix = "bluetooth_proxy"
    capability = "bluetooth_proxy"
    field = "bluetooth"
    _attr_name = "Bluetooth proxy"
    _attr_icon = "mdi:bluetooth"

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        e = self._esphome()
        return {k: e[k] for k in ("ble_scanning", "advertisements_sent", "ha_connected") if e.get(k) is not None}


class DisplayVoice(EsphomeFeature):
    suffix = "voice"
    capability = "voice"
    field = "voice"
    _attr_name = "Voice"
    _attr_icon = "mdi:microphone-message"

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        e = self._esphome()
        out = {k: e[k] for k in ("voice_state", "encrypted", "ha_connected", "mic_open", "turns") if e.get(k) is not None}
        if e.get("name"):
            out["esphome_name"] = e["name"]           # the name the mirror has in Home Assistant's ESPHome integration
        return out


class DisplayWakeWord(EsphomeFeature):
    suffix = "wake_word"
    capability = "wake_word"
    field = "wake_word"
    _attr_name = "Wake word"
    _attr_icon = "mdi:account-voice"

    @property
    def extra_state_attributes(self) -> dict[str, Any]:
        e = self._esphome()
        w = e.get("wake") or {}
        out = {k: w[k] for k in ("phrase", "listening", "wakes") if w.get(k) is not None}
        if w.get("model_ms_per_s") is not None:
            out["cpu_ms_per_second"] = w["model_ms_per_s"]
        return out

    async def async_turn_on(self, **kwargs: Any) -> None:
        if self._esphome().get("voice") is False:
            raise HomeAssistantError("Switch this mirror's Voice on first: the wake word starts a voice conversation.")
        await super().async_turn_on(**kwargs)


class DisplayWakeChime(EsphomeFeature):
    """The short sound the Linux kiosk plays when it hears the wake word (public #49). On by default on the kiosk."""
    suffix = "wake_chime"
    capability = "wake_chime"
    field = "wake_chime"
    _attr_name = "Wake chime"
    _attr_icon = "mdi:bell-ring-outline"
    _attr_entity_category = EntityCategory.CONFIG
