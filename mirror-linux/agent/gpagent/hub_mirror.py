"""The mirror's own settings, for the builder's Settings page on a mirror that runs without Home Assistant (hub.py).

With Home Assistant every setting of a mirror is an entity (a brightness number, a screen switch) and the builder's Settings page
reads and writes those entities. So the hub shows the same entities, under the ids Home Assistant would give them, and the page
works unchanged. Each one is read from this kiosk's own /status, shaped by the integration's own code (mirror_lib.shape_status),
and written through this kiosk's own control calls, with the same checks as when Home Assistant asks.

What is not here yet is not listed, and the Settings page leaves those rows out: the screen schedule and the walk-up pane
(Home Assistant runs those), voice, the Bluetooth proxy and the speaker entities (they are Home Assistant features by nature).
"""
from __future__ import annotations

from typing import Any, Callable

from .hub import DISPLAY_ID, Hub, HubError

Call = Callable[[str, dict[str, Any] | None], dict[str, Any]]     # one control call to this kiosk; raises HubError when refused


def entity_id(domain: str, suffix: str) -> str:
    return f"{domain}.glass_panes_{DISPLAY_ID}_{suffix}"


def _onoff(value: Any) -> str:
    return "on" if value is True else "off" if value is False else "unknown"


def _number(value: Any) -> str:
    return f"{value:g}" if isinstance(value, (int, float)) and not isinstance(value, bool) else "unknown"


PERCENT = {"min": 0, "max": 100, "step": 1, "mode": "slider", "unit_of_measurement": "%"}

# name (what the builder calls it) -> (domain, id suffix, the kiosk capability it needs or None, friendly name)
ENTITIES: dict[str, tuple[str, str, str | None, str]] = {
    "screen": ("switch", "screen", "screen", "Screen"),
    "brightness": ("number", "brightness", None, "Brightness"),
    "brightness_now": ("sensor", "brightness_now", "presence_screen", "Brightness now"),
    "presence": ("switch", "presence", "presence", "Presence detection"),
    "someone_there": ("binary_sensor", "someone_there", "presence", "Someone there"),
    "presence_sensitivity": ("select", "presence_sensitivity", "presence", "Presence sensitivity"),
    "presence_hold": ("select", "presence_hold", "presence", "Stay on after"),
    "screen_follows_presence": ("switch", "screen_follows_presence", "presence_screen", "Screen follows presence"),
    "away_brightness": ("number", "away_brightness", "presence_screen", "Away brightness"),
    "swipe_between_panes": ("switch", "swipe_between_panes", "swipes", "Swipe between panes"),
    "startup_logo": ("switch", "startup_logo", "boot_screen", "Start-up logo"),
    "orientation": ("select", "orientation", "rotation", "Orientation"),
    "update_style": ("select", "update_style", None, "Update style"),
    "fade_in": ("select", "fade_in", None, "Fade in"),
    "button_tap": ("select", "button_tap", "button", "Button tap"),
    "button_double": ("select", "button_double", "button", "Button double press"),
    "button_hold": ("select", "button_hold", "button", "Button hold"),
    "page_loaded": ("binary_sensor", "page_loaded", None, "Page loaded"),
    "memory_available": ("sensor", "memory_available", None, "Memory available"),
    "app_version": ("sensor", "app_version", None, "Version"),
    "app_uptime": ("sensor", "app_uptime", None, "Uptime"),
    "reload_page": ("button", "reload_page", None, "Reload page"),
    # run by the mirror itself here (Routines below); Home Assistant runs them for a mirror it has
    "screen_mode": ("select", "screen_mode", "screen", "Screen mode"),
    "quiet_start": ("time", "quiet_start", "screen", "Screen quiet hours start"),
    "quiet_end": ("time", "quiet_end", "screen", "Screen quiet hours end"),
    "walk_up_pane": ("select", "walk_up_pane", "presence", "Pane when someone walks up"),
    "walk_up_after": ("select", "walk_up_after", "presence", "Go back after"),
}

WALK_UP_STAY = "Stay on the same pane"            # the same words as the integration's select (a pane id is lowercase, so it can't be this)
WALK_UP_AFTER = {"m1": 1, "m2": 2, "m5": 5, "m10": 10}


class Routines:
    """What Home Assistant does for a mirror by itself, done by the mirror: the screen schedule (the integration's own rules,
    screen_lib) and the walk-up pane (the logic of the integration's walk_up.py). `step` runs about once a second."""

    def __init__(self, hub: Hub, present: Callable[[], Any], screen_on: Callable[[], Any], set_screen: Callable[[bool], None],
                 local_time: Callable[[], Any], now_ms: Callable[[], int]):
        self.hub, self.rules = hub, hub.shared.screen_lib
        self._present_now, self._screen_on, self._set_screen, self._local_time, self._now = present, screen_on, set_screen, local_time, now_ms
        self._quiet: bool | None = None          # auto: whether the last look was inside quiet hours (it acts on the edges only)
        self._present: Any = None
        self._gone_at = 0
        self.back_to: str | None = None          # the pane to go back to, while a walk-up is showing

    def settings(self) -> dict[str, Any]:
        return self.rules.clean_settings(self.hub.screen)

    def change(self, **changes: Any) -> str | None:
        """Change the mode or a quiet-hours time. The screen is put right for the new settings at once. Returns why not, or None."""
        merged = {**self.settings(), **changes}
        if merged["mode"] not in self.rules.MODES:
            return "That is not one of the choices"
        for field in ("quiet_start", "quiet_end"):
            parsed = self.rules.parse_time(merged[field])
            if parsed is None:
                return "A time looks like 23:00"
            merged[field] = parsed.strftime("%H:%M")
        self.hub.set_screen_schedule(merged)
        self._quiet = None
        want = self.rules.wanted(merged, self._local_time())
        if want is not None:
            self._set_screen(want)
        return None

    def step(self) -> None:
        self._screen_step()
        self._walk_up_step()

    def _screen_step(self) -> None:
        settings = self.settings()
        if settings["mode"] == "auto":
            start, end = self.rules.parse_time(settings["quiet_start"]), self.rules.parse_time(settings["quiet_end"])
            quiet = self.rules.in_quiet_hours(self._local_time(), start, end)
            if self._quiet is not None and quiet != self._quiet:
                self._set_screen(not quiet)                  # only at the two edges: a look by hand in between is left alone
            self._quiet = quiet
            return
        self._quiet = None
        back = self.rules.needs_putting_back(settings, self._screen_on())
        if back is not None:
            self._set_screen(back)

    def _walk_up_step(self) -> None:
        present = self._present_now()
        if not isinstance(present, bool):
            return
        was, self._present = self._present, present
        record = self.hub.display
        if present and was is False:
            self._gone_at = 0
            pane = record.get("walk_up_pane")
            if pane and pane in self.hub.pane_ids() and record.get("pane") != pane:
                self.back_to = record.get("pane")
                if self.hub.show_pane(pane):
                    self.back_to = None
        elif not present and was is True and self.back_to:
            self._gone_at = self._now() + int(record.get("walk_up_after") or 2) * 60_000
        if self._gone_at and not present and self._now() >= self._gone_at:
            back, self.back_to, self._gone_at = self.back_to, None, 0
            if back and record.get("pane") == record.get("walk_up_pane"):      # another pane chosen meanwhile is kept
                self.hub.show_pane(back)


class MirrorControls:
    def __init__(self, hub: Hub, read_status: Callable[[], dict[str, Any]], call: Call, now_iso: Callable[[], str]):
        self.hub = hub
        self.lib = hub.shared.mirror_lib
        self._read, self._call, self._now_iso = read_status, call, now_iso
        self._names: dict[str, str] = {}                   # entity id -> name, of the ones this kiosk has
        self.routines: Routines | None = None              # set by the agent: the screen schedule and the walk-up pane

    # ------------------------------------------------------------------ reading

    def status(self) -> dict[str, Any]:
        shaped = self.lib.shape_status(self._read())
        if shaped is None:
            raise HubError("mirror", "The mirror's own status could not be read")
        return shaped

    def entities(self) -> dict[str, str]:
        """name -> entity id of every control this kiosk has (what a display's `entities` lists)."""
        return {name: eid for eid, name in self._names.items()}

    def publish(self) -> None:
        """Read the status once and show every control's state. Called on a timer and after each change."""
        try:
            st = self.status()
        except Exception:            # noqa: BLE001 - a part that is restarting: keep what was shown
            return
        d = self.hub.public_display()
        names: dict[str, str] = {}
        for name, (domain, suffix, capability, label) in ENTITIES.items():
            if capability and not self.lib.can(st, capability):
                continue
            state, attrs = self._state(name, st, d)
            eid = entity_id(domain, suffix)
            names[eid] = name
            self.hub.set_state(eid, state, {"friendly_name": f"Glass Panes {d['name']} {label}", **attrs})
        self._names = names
        fade = self.lib.fade_to_send(st, d.get("fade_in"))      # a mirror that dims itself raises its own light over the Fade in time
        if fade is not None:
            try:
                self._call("/presence/tune", {"fade": fade})
            except HubError:
                pass

    def _state(self, name: str, st: dict[str, Any], d: dict[str, Any]) -> tuple[str, dict[str, Any]]:
        lib = self.lib
        presence = st.get("presence") or {}
        settings = presence.get("settings") or {}
        if name == "screen":
            screen = st.get("screen") or {}
            return _onoff(screen.get("on")), ({"off_ready": screen["off_ready"]} if isinstance(screen.get("off_ready"), bool) else {})
        if name == "brightness":
            level = st.get("brightness")
            return (_number(level) if isinstance(level, (int, float)) and 0 <= level <= 100 else "unknown"), dict(PERCENT)
        if name == "brightness_now":
            return _number(st.get("brightness_now")), {"unit_of_measurement": "%"}
        if name == "presence":
            return _onoff(settings.get("enabled")), {}
        if name == "someone_there":
            return (_onoff(presence.get("present")) if settings.get("enabled") else "unknown"), {"device_class": "occupancy"}
        if name == "presence_sensitivity":
            return lib.nearest_sensitivity(settings) or "unknown", {"options": list(lib.PRESENCE_SENSITIVITY)}
        if name == "presence_hold":
            return lib.nearest_hold(settings) or "unknown", {"options": list(lib.PRESENCE_HOLD)}
        if name == "screen_follows_presence":
            return _onoff(settings.get("screen_follows")), {}
        if name == "away_brightness":
            return _number(settings.get("away_brightness")), dict(PERCENT)
        if name == "swipe_between_panes":
            panes = settings.get("swipe_panes")
            return _onoff(settings.get("swipes")), ({"panes": panes} if isinstance(panes, list) else {})
        if name == "startup_logo":
            return _onoff((st.get("boot_screen") or {}).get("logo")), {}
        if name == "orientation":
            return st.get("orientation") or "unknown", {"options": list(lib.ORIENTATIONS)}
        if name == "update_style":
            return d.get("update_style") or "live", {"options": list(lib.UPDATE_STYLES)}
        if name == "fade_in":
            return d.get("fade_in") or "off", {"options": list(lib.FADE_INS)}
        if name.startswith("button_"):
            return (st.get("button") or {}).get(name[len("button_"):]) or "unknown", {"options": list(lib.BUTTON_ACTIONS)}
        if name == "page_loaded":
            return _onoff(st.get("page_ok")), {"device_class": "connectivity"}
        if name == "memory_available":
            return _number((st.get("memory") or {}).get("available_mb")), {"unit_of_measurement": "MB"}
        if name == "app_version":
            return st.get("version") or "unknown", {}
        if name == "app_uptime":
            return _number(st.get("uptime_s")), {"unit_of_measurement": "s"}
        if name in ("screen_mode", "quiet_start", "quiet_end") and self.routines is not None:
            schedule = self.routines.settings()
            if name == "screen_mode":
                return schedule["mode"], {"options": list(self.routines.rules.MODES)}
            return schedule[name] + ":00", {}
        if name == "walk_up_pane":
            panes = self.hub.pane_ids()
            return (d.get("walk_up_pane") if d.get("walk_up_pane") in panes else WALK_UP_STAY), {"options": [WALK_UP_STAY, *panes]}
        if name == "walk_up_after":
            minutes = d.get("walk_up_after") or 2
            return next((k for k, v in WALK_UP_AFTER.items() if v == minutes), "m2"), {"options": list(WALK_UP_AFTER)}
        return "unknown", {}                                   # reload_page: a button has no state

    # ------------------------------------------------------------------ writing

    def service(self, domain: str, service: str, data: dict[str, Any]) -> str | None:
        """One Home Assistant service call on one of the controls above. None = done; otherwise why not, in plain words."""
        target = data.get("entity_id")
        name = self._names.get(target) if isinstance(target, str) else None
        if name is None or ENTITIES[name][0] != domain:
            return "This mirror has no such control"
        try:
            self._write(name, domain, service, data)
        except HubError as e:
            return str(e)
        self.publish()
        return None

    def _tune(self, values: dict[str, Any]) -> None:
        clean, problems = self.lib.validate_tune(values)
        if problems:
            raise HubError("invalid", "; ".join(problems))
        self._call("/presence/tune", clean)

    def _write(self, name: str, domain: str, service: str, data: dict[str, Any]) -> None:
        lib = self.lib
        if domain == "switch" and service in ("turn_on", "turn_off"):
            on = service == "turn_on"
            if name == "screen":
                self._call("/screen/on" if on else "/screen/off", None)
            elif name == "presence":
                self._call("/presence/on" if on else "/presence/off", None)
            elif name == "screen_follows_presence":
                self._tune({"screen": int(on)})
            elif name == "swipe_between_panes":
                self._tune({"swipes": int(on)})
            elif name == "startup_logo":
                self._call("/boot/screen", {"logo": int(on)})
            return
        if domain == "number" and service == "set_value":
            number, problem = lib.validate_brightness(data.get("value"))
            if problem:
                raise HubError("invalid", problem)
            if name == "brightness":
                self._call(f"/brightness/{number}", None)
            else:
                self._tune({"away": number})
            return
        if domain == "select" and service == "select_option":
            option = data.get("option")
            if name in ("screen_mode", "walk_up_pane", "walk_up_after"):
                if name == "screen_mode":
                    problem = self.routines.change(mode=option) if self.routines is not None else "not available"
                elif name == "walk_up_pane":
                    errors, _ = self.hub.save_display({"walk_up_pane": "" if option == WALK_UP_STAY else option})
                    problem = "; ".join(errors) or None
                elif option not in WALK_UP_AFTER:
                    problem = "That is not one of the choices"
                else:
                    errors, _ = self.hub.save_display({"walk_up_after": WALK_UP_AFTER[option]})
                    problem = "; ".join(errors) or None
                if problem:
                    raise HubError("invalid", problem)
                return
            choices = {"presence_sensitivity": lib.PRESENCE_SENSITIVITY, "presence_hold": lib.PRESENCE_HOLD, "orientation": lib.ORIENTATIONS,
                       "update_style": lib.UPDATE_STYLES, "fade_in": lib.FADE_INS}.get(name, lib.BUTTON_ACTIONS)
            if not isinstance(option, str) or option not in choices:
                raise HubError("invalid", "That is not one of the choices")
            if name == "presence_sensitivity":
                self._tune(dict(lib.PRESENCE_SENSITIVITY[option]))
            elif name == "presence_hold":
                self._tune({"hold": lib.PRESENCE_HOLD[option]})
            elif name == "orientation":
                self._call("/rotation/" + option, None)
            elif name in ("update_style", "fade_in"):
                errors, _ = self.hub.save_display({name: option})
                if errors:
                    raise HubError("invalid", "; ".join(errors))
            else:
                self._call("/button", {name[len("button_"):]: option})
            return
        if domain == "time" and service == "set_value" and self.routines is not None:
            problem = self.routines.change(**{name: data.get("time")})
            if problem:
                raise HubError("invalid", problem)
            return
        if domain == "button" and service == "press" and name == "reload_page":
            self._call("/reload", None)
            return
        raise HubError("unknown_service", "This control cannot do that")

    # ------------------------------------------------------------------ the builder's mirror commands (glass_panes/mirror/...)

    def command(self, kind: str, msg: dict[str, Any]) -> dict[str, Any]:
        """Answers shaped like the integration's. A call the kiosk refuses is ok:false with its reason, which the page shows."""
        lib = self.lib
        try:
            if kind == "mirror/status":
                st = self.status()
                return {"ok": True, "endpoint": "", "key_set": True, **st, "measured_at": self._now_iso(),
                        "verdict": lib.verdict(st["memory"]), "measuring": False}
            if kind == "mirror/tune":
                values = {k: v for k, v in msg.items() if k not in ("type", "id", "display_id")}
                clean, problems = lib.validate_tune(values)
                if problems:
                    raise HubError("invalid_format", "; ".join(problems))
                self._call("/presence/tune", clean)
                answer: dict[str, Any] = {"ok": True, "applied": clean}
            elif kind == "mirror/swipe_panes":
                clean_panes = lib.swipe_panes(msg.get("panes"))
                if clean_panes is None:
                    raise HubError("invalid_format", f"panes must be a list of up to {lib.SWIPE_PANES_MAX} pane ids")
                unknown = [p for p in clean_panes if p not in set(self.hub.pane_ids())]
                if unknown:
                    raise HubError("invalid_format", "no pane called " + ", ".join(unknown))
                self._call("/gesture/swipes", {"panes": ",".join(clean_panes)})
                answer = {"ok": True, "panes": clean_panes}
            elif kind == "mirror/gesture_tune":
                values = {k: v for k, v in msg.items() if k not in ("type", "id", "display_id")}
                clean, problems = lib.validate_gesture_tune(values)
                if problems:
                    raise HubError("invalid_format", "; ".join(problems))
                answer = {"ok": True, "gesture": lib.shape_gesture(self._call("/gesture/tune", clean))}
            elif kind == "mirror/gesture_setup":
                clean, problems = lib.validate_gesture_setup(msg.get("action"))
                if problems:
                    raise HubError("invalid_format", "; ".join(problems))
                gesture = lib.shape_gesture(self._call("/gesture/setup", clean))
                answer = {"ok": True, "action": msg.get("action"), "setup": gesture.get("setup") if gesture else None}
            elif kind == "mirror/log":
                boot = msg.get("boot", "current")
                if not (boot in ("current", "previous") or (isinstance(boot, str) and boot.isdigit())):
                    raise HubError("invalid_format", "boot must be current, previous or a run number")
                events = self._call("/log", {"boot": boot}).get("events")
                return {"ok": True, "events": (events if isinstance(events, list) else [])[-200:]}
            else:
                raise HubError("unknown_command", "Not available on a mirror without Home Assistant yet")
        except HubError as e:
            if e.code == "mirror":
                return {"ok": False, "error": str(e)}
            raise
        self.publish()
        return answer
