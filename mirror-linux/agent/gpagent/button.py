"""The mirror's bottom button (new on Linux: the Android mirror has none Glass Panes can use).

LemonadeMirror's `mirror-buttond` publishes one event per line on /run/mirror-button/events.sock (the kiosk user is in group `input`):
press, release, tap (0.75 s after release), double, hold (2 s into a press). We use tap, double and hold:

- Each one can do something on the mirror itself: `button_tap`, `button_double`, `button_hold` = none (default), screen (switch
  the screen on/off) or reload (load the page again). Set with `sudo glass-panes set button_tap screen`.
- And, if `button_webhook` is set, each one is sent to Home Assistant: {"type":"button","event":"tap"}, so an automation can do
  anything (switch panes, lights...).
Never hold it 5 s or more: that is the board's own power-off, which Linux cannot change.
"""
from __future__ import annotations

import json
import socket
import threading
from typing import Any, Callable

SOCKET = "/run/mirror-button/events.sock"
EVENTS = ("tap", "double", "hold")
ACTIONS = ("none", "screen", "reload")


class Button:
    def __init__(self, agent: Any, post: Callable[[str, bytes], str], path: str = SOCKET):
        self.agent = agent
        self._post = post
        self.path = path
        self.last_event = ""
        self.last_report = "not set up"
        self.connected = False
        self._stop = threading.Event()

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
        hook = a.settings.get("button_webhook") or ""
        base = a.page_origin()
        if hook and base:
            body = json.dumps({"type": "button", "event": event, "action": action}).encode()

            def send() -> None:
                self.last_report = self._post(f"{base}/api/webhook/{hook}", body)
            threading.Thread(target=send, daemon=True).start()

    def run_forever(self) -> None:
        """Read the button's socket; reconnect every 5 s if it isn't there (buttond restarting, or a board without it)."""
        if not hasattr(socket, "AF_UNIX"):
            return
        while not self._stop.is_set():
            try:
                with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:      # type: ignore[attr-defined]
                    s.connect(self.path)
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
                "tap": g("button_tap"), "double": g("button_double"), "hold": g("button_hold"),
                "webhook_set": bool(g("button_webhook"))}
