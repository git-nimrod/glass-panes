"""The mirror's bottom button (new on Linux: the Android mirror has none Glass Panes can use).

LemonadeMirror's `mirror-buttond` publishes one event per line on /run/mirror-button/events.sock (the kiosk user is in group `input`):
press, release, tap (0.75 s after release), double, hold (2 s into a press). We use tap, double and hold:

- Each one can do something on the mirror itself: `button_tap`, `button_double`, `button_hold` = none (default), screen (switch
  the screen on/off), reload (load the page again), next or back (the next or previous pane, the way a swipe steps). Set from Home
  Assistant (the three Button selects on the mirror's device page, GET /button) or with `sudo glass-panes set button_tap next`.
- And each one is reported to Home Assistant as the display's Gesture event (button_tap, button_double, button_hold), with the
  display's own login, the way the Android app reports a swipe up, so an automation can do anything (lights, music...).
Never hold it 5 s or more: that is the board's own power-off, which Linux cannot change.
"""
from __future__ import annotations

import json
import socket
import threading
from pathlib import Path
from typing import Any, Callable

from . import ha

EVENTS = ("tap", "double", "hold")
ACTIONS = ("none", "screen", "reload", "next", "back")


class Button:
    def __init__(self, agent: Any, path: Path, http: Callable[[str, str, bytes | None, str], tuple[int, bytes]] = ha.call):
        self.agent = agent
        self.path = path
        self._http = http
        self.last_event = ""
        self.last_report = "not sent yet"
        self.connected = False
        self._stop = threading.Event()

    def available(self) -> bool:
        """The board has the button daemon (a Mirror 1.1 on LemonadeMirror); other Linux boards don't."""
        return self.connected or self.path.exists()

    def handle(self, event: str) -> None:
        """One event from the button: do the chosen action, then tell Home Assistant."""
        event = event.strip().lower()
        if event not in EVENTS:
            return
        a = self.agent
        self.last_event = event
        action = a.settings.get(f"button_{event}") or "none"
        a.log("button", f"{event} -> {action}")
        if action == "screen":
            a.set_screen(not a.screen_on())
        elif action == "reload":
            a.restart_browser(f"button {event}")
        elif action in ("next", "back"):
            threading.Thread(target=a.gestures.switch_pane, args=(action == "next",), name="button-pane", daemon=True).start()
        threading.Thread(target=self.report, args=(event,), name="button-report", daemon=True).start()

    def report(self, event: str) -> None:
        """The display's Gesture event fires in Home Assistant (POST /api/glass_panes/displays/<id>/gesture). Answer kept for /status."""
        url, token = str(self.agent.settings.get("url") or ""), str(self.agent.settings.get("token") or "")
        display, base = ha.display_of(url), ha.origin_of(url)
        if not token or not display or not base:
            self.last_report = "not paired"
            return
        try:
            code, _ = self._http("POST", f"{base}/api/glass_panes/displays/{display}/gesture",
                                 json.dumps({"gesture": f"button_{event}"}).encode(), token)
            self.last_report = f"HTTP {code}"       # 400 = an older integration that has no button events
        except Exception as e:                      # noqa: BLE001 - a lost report never stops the button
            self.last_report = "failed: " + type(e).__name__

    def set(self, values: dict[str, str]) -> str | None:
        """GET /button?tap=next&double=screen&hold=reload: save the actions given. Returns what is wrong, or None."""
        bad = [k for k in values if k not in EVENTS]
        if bad:
            return "use tap, double and hold"
        if any(v not in ACTIONS for v in values.values()):
            return "an action must be one of " + ", ".join(ACTIONS)
        if values:
            self.agent.settings.update(**{f"button_{k}": v for k, v in values.items()})
            self.agent.log("settings", "button: " + ", ".join(f"{k} {v}" for k, v in values.items()))
        return None

    def run_forever(self) -> None:
        """Read the button's socket; reconnect every 5 s if it isn't there (buttond restarting, or a board without it)."""
        if not hasattr(socket, "AF_UNIX"):
            return
        while not self._stop.is_set():
            try:
                with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:      # type: ignore[attr-defined]
                    s.connect(str(self.path))
                    self.connected = True
                    buf = b""
                    while not self._stop.is_set():
                        chunk = s.recv(256)
                        if not chunk:
                            break
                        buf += chunk
                        while b"\n" in buf:
                            line, buf = buf.split(b"\n", 1)
                            self.handle(line.decode(errors="replace"))
            except OSError:
                pass
            self.connected = False
            self._stop.wait(5)

    def json(self) -> dict[str, Any]:
        g = self.agent.settings.get
        return {"connected": self.connected, "last_event": self.last_event, "last_report": self.last_report,
                "tap": g("button_tap"), "double": g("button_double"), "hold": g("button_hold")}
