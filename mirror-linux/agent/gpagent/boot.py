"""How far this start has got, ported from the Android app's BootTimeline.kt (same steps, limits and /status JSON)."""
from __future__ import annotations

import threading
import time
from typing import Any, Callable

# key, label, seconds allowed before it counts as "taking longer than usual"
STEPS = (
    ("started", "Starting up", 0),
    ("server", "Starting the control server", 30),
    ("network", "Waiting for Wi-Fi", 180),
    ("page", "Loading the page", 120),
    ("pane", "Showing your pane", 120),
)


def mono_ms() -> int:
    """Milliseconds since power-on. Never jumps when the wall clock is corrected (the mirror has no clock battery)."""
    return time.monotonic_ns() // 1_000_000


class BootTimeline:
    def __init__(self, now: Callable[[], int] = mono_ms):
        self._now = now
        self._lock = threading.Lock()
        self.started_ms = now()
        self._reached: dict[str, int] = {}
        self.pane_tracked = False          # True once the player reports which pane it shows
        self.reach("started")

    def steps(self) -> list[tuple[str, str, int]]:
        return [s for s in STEPS if self.pane_tracked or s[0] != "pane"]

    def reach(self, key: str) -> bool:
        """Marks a step done. Only the first time counts; returns True if this was it."""
        with self._lock:
            if key in self._reached:
                return False
            self._reached[key] = self._now()
            return True

    def seconds_to(self, key: str) -> int:
        with self._lock:
            at = self._reached.get(key)
        return -1 if at is None else (at - self.started_ms) // 1000

    def waiting_for(self) -> tuple[str, str, int] | None:
        with self._lock:
            done = set(self._reached)
        return next((s for s in self.steps() if s[0] not in done), None)

    def fully_booted(self) -> bool:
        return self.waiting_for() is None

    def percent(self) -> int:
        with self._lock:
            done = set(self._reached)
        steps = self.steps()
        return sum(1 for s in steps if s[0] in done) * 100 // len(steps)

    def waited_s(self) -> int:
        with self._lock:
            since = max(self._reached.values(), default=self.started_ms)
        return max(0, self._now() - since) // 1000

    def stuck(self) -> bool:
        step = self.waiting_for()
        return step is not None and self.waited_s() > step[2]

    def problem_line(self) -> str:
        """The one line the start-up screen shows when a step is slow (BootTimeline.problemLine)."""
        step = self.waiting_for()
        if step is None:
            return ""
        s = self.waited_s()
        return step[1] + " · " + (f"{s} s" if s < 120 else f"{s // 60} min") + " · taking longer than usual"

    def seconds_to_ready(self) -> int:
        return self.seconds_to(self.steps()[-1][0]) if self.fully_booted() else -1

    def json(self, boot_id: int) -> dict[str, Any]:
        step = self.waiting_for()
        return {
            "boot_id": boot_id,
            "fully_booted": self.fully_booted(),
            "pane_tracked": self.pane_tracked,
            "percent": self.percent(),
            "seconds_to_ready": self.seconds_to_ready(),
            "waiting_for": step[0] if step else None,
            "waited_s": self.waited_s(),
            "stuck": self.stuck(),
            "steps": {key: self.seconds_to(key) for key, _, _ in STEPS},
        }
