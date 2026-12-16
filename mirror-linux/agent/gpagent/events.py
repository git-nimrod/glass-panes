"""GET /events: "tell me when something changed", so Home Assistant and the page need not ask every few seconds (capability
`events`, the kiosk 0.1.7; the Android app's Events.kt answers the same).

The caller sends the number it last got (`since`, 0 the first time) and how long it will wait (`wait`, seconds, at most 25). The
answer comes as soon as the number differs, or when the wait is over:

    {"ok": true, "seq": 7, "changed": ["presence"], "topics": {"presence": 7, "audio": 3, "screen": 1, "page": 2, "sign": 5}}

`topics` says at which number each subject last changed; `changed` is the ones newer than `since` (all of them when the kiosk has
restarted and its numbers are behind the caller's). The caller then reads what it follows (/presence, /audio, /cast, /status,
/sign) as before. Nothing is watched while nobody waits: a waiting call looks at a few values already in memory four times a
second. No pictures, no names and no settings travel in the answer.
"""
from __future__ import annotations

import threading
import time
from typing import Any, Callable

TOPICS = ("presence", "audio", "screen", "page", "sign")
MAX_WAIT_S = 25
LOOK_EVERY_S = 0.25


def wait_seconds(text: str | None) -> float:
    """?wait= as seconds between 0 and MAX_WAIT_S (anything else: no waiting)."""
    try:
        value = float(text or 0)
    except ValueError:
        return 0.0
    return min(float(MAX_WAIT_S), max(0.0, value)) if value == value else 0.0


class Events:
    def __init__(self, marks: Callable[[], dict[str, Any]], clock: Callable[[], float] = time.monotonic,
                 sleep: Callable[[float], None] = time.sleep):
        self._marks = marks              # topic -> any value that compares equal while nothing changed
        self._clock, self._sleep = clock, sleep
        self._lock = threading.Lock()
        self._last: dict[str, Any] = {}
        self.seq = 0
        self.topics: dict[str, int] = {}

    def look(self) -> int:
        """Compare the marks with the last look; a subject that changed takes the next number. Returns the newest number."""
        try:
            now = self._marks()
        except Exception:                                    # noqa: BLE001 - a part that is restarting must not end the wait
            return self.seq
        with self._lock:
            for topic in TOPICS:
                if topic not in now:
                    continue
                if topic not in self.topics or now[topic] != self._last.get(topic):
                    self.seq += 1
                    self.topics[topic] = self.seq
                    self._last[topic] = now[topic]
            return self.seq

    def answer(self, since: int) -> dict[str, Any]:
        with self._lock:
            behind = since > self.seq                        # the kiosk restarted: everything may have changed
            changed = [t for t in TOPICS if t in self.topics and (behind or self.topics[t] > since)]
            return {"ok": True, "seq": self.seq, "changed": changed, "topics": dict(self.topics)}

    def wait(self, since: int, wait_s: float) -> dict[str, Any]:
        end = self._clock() + wait_s
        while True:
            if self.look() != since or self._clock() >= end:
                return self.answer(since)
            self._sleep(LOOK_EVERY_S)

    def wait_topic(self, topic: str, since: int | None, wait_s: float) -> int:
        """Wait until [topic]'s number differs from `since` (None: no waiting). Returns that number as it is now."""
        end = self._clock() + wait_s
        while True:
            self.look()
            at = self.topics.get(topic, 0)
            if since is None or at != since or self._clock() >= end:
                return at
            self._sleep(LOOK_EVERY_S)
