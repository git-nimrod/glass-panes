"""The "still alive" message to Home Assistant, ported from AlivePayload.kt and AliveReport.kt (same JSON, same timing).

It lets Home Assistant tell "the mirror is gone" from "nobody is in front of it", and keeps the important diary lines even if the
mirror later dies. It has its OWN webhook id (`sudo glass-panes set alive_webhook <id>`), separate from presence on purpose, and does
nothing until one is set. How often: the `alive_report` recovery setting (0 = never, default 60 s). Numbers and short words only.
"""
from __future__ import annotations

import json
import threading
from typing import Any, Callable

# The diary lines worth copying to Home Assistant (the Linux names for the same moments the Android app reports).
IMPORTANT = {"started", "fully_booted", "kiosk_restart", "kiosk_facts", "kiosk_restart_failed", "pane", "paired", "screen", "button",
             "update_installed", "update_failed", "watchdog_error"}


def important(events: list[dict[str, Any]], limit: int = 10) -> list[dict[str, Any]]:
    return [e for e in events if e["kind"] in IMPORTANT][-limit:]


def due(interval_s: int, last_sent_ms: int, now_ms: int, important_pending: bool) -> bool:
    if interval_s <= 0:
        return False
    since = now_ms - last_sent_ms
    return since >= interval_s * 1000 or (important_pending and since >= 5_000)


def build(version: str, boot: dict[str, Any], pane: str, uptime_s: int, page_ok: bool, events: list[dict[str, Any]]) -> dict[str, Any]:
    return {"type": "alive", "version": version, "boot_id": boot["boot_id"], "fully_booted": boot["fully_booted"],
            "seconds_to_ready": boot["seconds_to_ready"], "waiting_for": boot["waiting_for"], "stuck": boot["stuck"],
            "pane": pane, "page_ok": page_ok, "uptime_s": uptime_s,
            "events": [{"boot": e["boot"], "t": e["t"], "kind": e["kind"], "detail": e["detail"]} for e in events]}


class AliveReport:
    def __init__(self, agent: Any, post: Callable[[str, bytes], str]):
        self.agent = agent
        self._post = post
        self.last = "not set up"
        self._last_sent_ms = -10**12
        self._seen = 0                      # how many of this run's diary lines Home Assistant has taken

    def maybe_send(self) -> bool:
        a = self.agent
        hook = a.settings.get("alive_webhook") or ""
        if not hook:
            self.last = "not set up"
            return False
        pending = important(a.log_book.added_since(self._seen))
        now = a.now()
        if not due(int(a.settings.get("alive_report_s")), self._last_sent_ms, now, bool(pending)):
            return False
        base = a.page_origin()
        if not base:
            self.last = "no page address set"
            return False
        up_to = a.log_book.added_count()
        from . import VERSION
        body = json.dumps(build(VERSION, a.boot.json(a.boot_id), a.shown_pane, (now - a.boot.started_ms) // 1000, a.page_ok(),
                                pending)).encode()
        self._last_sent_ms = now

        def send() -> None:
            result = self._post(f"{base}/api/webhook/{hook}", body)
            self.last = result
            if result.startswith("HTTP 2"):
                self._seen = up_to              # only count the lines as sent once Home Assistant took them
        threading.Thread(target=send, daemon=True).start()
        return True
