"""The agent's side of the hub (hub.py): setting a mirror up without Home Assistant, and signing a phone or computer in.

Setting up: a mirror that is not paired shows a six-digit code. Typed into Home Assistant, the code pairs it with Home Assistant
(pairing.py). Typed into the mirror's own page (http://<mirror>:8099/hub), it sets the mirror up by itself: the mirror's page
becomes the player served by this agent, with a login of its own, exactly as if a Home Assistant at 127.0.0.1:8099 had paired it.
Everything else in the agent (the heartbeat, the start-up screen, swipes, the button) then works as it does with Home Assistant.

Signing in later (another phone, a cleared browser): anyone on the home network may ask the mirror to SHOW a code; only someone
standing at the mirror can read it. It is good for three minutes and once, with the same five-wrong-tries lock as pairing.
"""
from __future__ import annotations

import datetime
import json
import os
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

from . import hub_shared
from .access import KEY_HEADER
from .hub import MIRROR, PERSON, Hub, HubError
from .hub_mirror import MirrorControls, Routines
from .hub_lists import Lists
from .hub_media import Media
from .hub_sources import Sources
from .hub_sports import Sports
from .hub_update import ENTITY_ID as UPDATE_ID, SelfUpdate
from .pairing import LOCKED, OK, Pairing, pretty, random_code

OWN_ORIGIN = "http://127.0.0.1:8099"
OWN_PAGE = OWN_ORIGIN + "/glass_panes/player/index.html?display=mirror&kiosk=1&tokenkey=glass_panes_token"
CODE_SHOWN_MS = 180_000
CODE_AGAIN_MS = 20_000          # asking again sooner keeps the code already on the screen
CONTROLS_EVERY_MS = 10_000      # how often the mirror's own controls are read again for the builder (each change reads at once)


class HubSide:
    """Mixed into Agent. Uses its settings, pairing, log, now, restart_browser and write_browser_policy."""

    hub: Hub | None = None

    def _hub_init(self) -> None:
        self.hub = None
        self.hub_pairing = Pairing()
        self._hub_code_until = 0
        self._hub_code_since = 0
        self._hub_icons: Any = None
        self._hub_controls_at = 0
        self.hub_port = 8099                    # the port this agent's own control server listens on (make_server sets it)
        folder = hub_shared.files_dir(self.paths.root)                                  # type: ignore[attr-defined]
        if folder is None:
            return
        try:
            self.hub = Hub(self.paths.state_dir / "hub", hub_shared.Shared(folder))      # type: ignore[attr-defined]
            self.hub.mirror = MirrorControls(self.hub, lambda: self.status(), self.hub_kiosk,      # type: ignore[attr-defined]
                                             lambda: time.strftime("%Y-%m-%dT%H:%M:%S+00:00", time.gmtime()))
            self.hub.mirror.routines = Routines(
                self.hub, lambda: self.presence.present if self.presence.enabled() else None,      # type: ignore[attr-defined]
                lambda: self.screen_on(), lambda on: self.set_screen(on), self.hub_local_time, lambda: self.now())   # type: ignore[attr-defined]
            self.hub.system_timezone = self._hub_system_zone()
            self.hub.sources = Sources(self.hub, self.paths.state_dir / "hub", self.hub_zone)      # type: ignore[attr-defined]
            self.hub.media = Media(self.hub, self.paths.state_dir / "hub")      # type: ignore[attr-defined]
            self.hub.lists = Lists(self.hub, self.paths.state_dir / "hub")      # type: ignore[attr-defined]
            self.hub.sports = Sports(self.hub, self.paths.state_dir / "hub")      # type: ignore[attr-defined]
            self.hub.updates = SelfUpdate(self.hub, self.updater)               # type: ignore[attr-defined]
        except Exception as e:          # noqa: BLE001 - a hub that can't start must never stop a mirror paired with Home Assistant
            self.log("hub_failed", type(e).__name__)                                    # type: ignore[attr-defined]

    def hub_mode(self) -> str:
        """new = shows the pairing code, nothing chosen yet; standalone = set up without Home Assistant; home_assistant = paired."""
        if self.pairing_open():                                                          # type: ignore[attr-defined]
            return "new"
        if self.hub is not None and self.page_origin() == OWN_ORIGIN and self.hub.set_up():   # type: ignore[attr-defined]
            return "standalone"
        return "home_assistant"

    def hub_pages(self) -> Path | None:
        return hub_shared.page_dir(self.paths.root)                                    # type: ignore[attr-defined]

    def hub_icons(self) -> Any:
        if self._hub_icons is None:
            self._hub_icons = self.hub.shared.icons.IconLibrary(self.hub.shared.folder / "player" / "icons")   # type: ignore[union-attr]
        return self._hub_icons

    def hub_service(self, domain: str, service: str, data: dict[str, Any]) -> str | None:
        """A Home Assistant service the builder called for one of the mirror's own controls. None = done, else why not."""
        if self.hub is None or self.hub.mirror is None or self.hub_mode() != "standalone":
            return "That control is not available on this mirror"
        if domain == "update" and service == "install" and data.get("entity_id") == UPDATE_ID and self.hub.updates is not None:
            return self.hub.updates.install()
        return self.hub.mirror.service(domain, service, data)

    def hub_kiosk(self, path: str, args: dict[str, Any] | None = None) -> dict[str, Any]:
        """One control call to this kiosk itself, the way Home Assistant makes it (same key, same checks, same answers).
        Raises HubError("mirror", why) when the kiosk says no."""
        query = "?" + urllib.parse.urlencode(args) if args else ""
        request = urllib.request.Request(f"http://127.0.0.1:{self.hub_port}{path}{query}",
                                         headers={KEY_HEADER: self.settings.get("key") or ""})    # type: ignore[attr-defined]
        try:
            with urllib.request.urlopen(request, timeout=15) as answer:      # noqa: S310 - this machine, a fixed address
                body = answer.read(1_000_000)
        except urllib.error.HTTPError as e:
            body = e.read(100_000)
        except OSError:
            raise HubError("mirror", "The mirror did not answer itself. Try again in a moment.") from None
        try:
            data = json.loads(body.decode("utf-8", "replace"))
        except ValueError:
            data = None
        if not isinstance(data, dict) or data.get("ok") is False:
            why = data.get("error") if isinstance(data, dict) and isinstance(data.get("error"), str) else "it gave no reason"
            raise HubError("mirror", f"The mirror did not accept that ({why[:160]}).")
        return data

    def hub_tick(self) -> None:
        """About once a second: run the screen schedule and the walk-up pane, and keep the controls the builder shows in step."""
        if self.hub is None or self.hub.mirror is None or self.hub_mode() != "standalone":
            return
        self.hub.mirror.routines.step()
        if self.hub.sources is not None:
            self.hub.sources.tick()
        if self.hub.sports is not None:
            self.hub.sports.tick()
        if self.hub.updates is not None:
            self.hub.updates.tick()
        now = self.now()                                                                 # type: ignore[attr-defined]
        if now - self._hub_controls_at >= CONTROLS_EVERY_MS:
            self._hub_controls_at = now
            self.hub.mirror.publish()

    def _hub_system_zone(self) -> str:
        """The mirror's own time zone by name (what a display with no zone of its own follows), or UTC when it can't be told."""
        root = self.paths.root                                                           # type: ignore[attr-defined]
        try:
            name = (root / "etc" / "timezone").read_text(encoding="utf-8").strip()
            if name:
                return name[:64]
        except OSError:
            pass
        try:
            target = os.readlink(root / "etc" / "localtime")
            if "zoneinfo/" in target:
                return target.split("zoneinfo/", 1)[1][:64]
        except OSError:
            pass
        return "UTC"

    def hub_local_time(self) -> datetime.time:
        """The time of day quiet hours are judged in: the display's own zone when it has one, else the mirror's clock."""
        assert self.hub is not None
        return datetime.datetime.now(self.hub_zone()).time()

    def hub_zone(self) -> datetime.tzinfo:
        """The zone this mirror shows times in: the display's own when it has one, else the mirror's clock's."""
        name = (self.hub.display.get("timezone") if self.hub is not None else None) or (self.hub.system_timezone if self.hub is not None else "UTC")
        try:
            from zoneinfo import ZoneInfo
            return ZoneInfo(name)
        except Exception:                # noqa: BLE001 - an unknown zone name, or no zone data on this system
            return datetime.datetime.now().astimezone().tzinfo or datetime.timezone.utc

    def hub_code_on_screen(self) -> str | None:
        """The sign-in code the mirror's page shows right now (through /sign), or None."""
        return pretty(self.hub_pairing.code) if self.now() < self._hub_code_until else None   # type: ignore[attr-defined]

    def hub_show_code(self) -> tuple[int, dict[str, Any]]:
        if self.hub is None or self.hub_mode() != "standalone":
            return 409, {"ok": False, "error": "this mirror already shows its code" if self.hub_mode() == "new" else "this mirror is run by Home Assistant"}
        now = self.now()                                                                 # type: ignore[attr-defined]
        if not (now < self._hub_code_until and now - self._hub_code_since < CODE_AGAIN_MS):
            self.hub_pairing.code = random_code()
            self._hub_code_since, self._hub_code_until = now, now + CODE_SHOWN_MS
            self.log("hub_code", "a sign-in code is on the screen")                       # type: ignore[attr-defined]
        return 200, {"ok": True, "seconds": max(1, (self._hub_code_until - now) // 1000)}

    def hub_sign_in(self, code: Any, name: Any) -> tuple[int, dict[str, Any]]:
        """Sign a phone or computer in with the code on the mirror. On a mirror that is not set up yet this sets it up first."""
        mode = self.hub_mode()
        if self.hub is None or mode == "home_assistant":
            return 409, {"ok": False, "error": "this mirror is run by Home Assistant: open Lemon Glass Panes there"}
        if not isinstance(code, str) or not 6 <= len(code) <= 12:
            return 400, {"ok": False, "error": "type the six digits the mirror shows"}
        now = self.now()                                                                 # type: ignore[attr-defined]
        if mode == "new":
            result = self.pairing.check(code, now)                                       # type: ignore[attr-defined]
        elif now >= self._hub_code_until:
            return 403, {"ok": False, "error": "that code is no longer on the mirror: ask it to show a new one"}
        else:
            result = self.hub_pairing.check(code, now)
        if result == LOCKED:
            return 403, {"ok": False, "error": "too many wrong codes: wait a minute"}
        if result != OK:
            self.log("hub_sign_in_refused", "wrong code")                                # type: ignore[attr-defined]
            return 403, {"ok": False, "error": "wrong code"}
        self._hub_code_until = 0
        if mode == "new":
            self._hub_set_up()
            if self.hub.mirror is not None:
                self.hub.mirror.publish()           # the builder that opens next finds the mirror's controls
        login = self.hub.new_login(PERSON, name if isinstance(name, str) else "")
        self.log("hub_signed_in", "a phone or computer signed in")                       # type: ignore[attr-defined]
        return 200, {"ok": True, "login": login, "set_up": mode == "new"}

    def _hub_set_up(self) -> None:
        """Point the mirror's page at this agent's own player, with a login only the page has. Panes saved earlier stay."""
        assert self.hub is not None
        self.hub.forget_everything_signed_in()               # a mirror set up again starts with nobody signed in
        token = self.hub.new_login(MIRROR)
        self.settings.update(url=OWN_PAGE, token=token, key=secrets.token_urlsafe(24), pairing=False)   # type: ignore[attr-defined]
        self.write_browser_policy()                                                      # type: ignore[attr-defined]
        self.log("hub_set_up", "set up without Home Assistant")                           # type: ignore[attr-defined]
        self.restart_browser("set up without Home Assistant: opening the player")         # type: ignore[attr-defined]
