"""The mirror's diary, ported from the Android app's EventLog.kt. Same file format and the same /log JSON.

One line per event: boot|seconds into that boot|wall clock ms|kind|detail. "Seconds into that boot" is the reliable time (the wall clock
jumps when the mirror finds the real time on the network). Tokens and keys are blanked out of every line before it is written.
"""
from __future__ import annotations

import re
import threading
from pathlib import Path
from typing import Any

_SECRET = re.compile(r"(#t=|(?:^|[?&;\s])(?:key|token|webhook|t)=)[^&\s#]*", re.IGNORECASE)


def clean(text: str, limit: int) -> str:
    """One line of plain text: no line breaks, no '|', secrets blanked, shortened to `limit` characters."""
    s = _SECRET.sub(lambda m: m.group(1) + "<hidden>", text)
    s = s.replace("\n", " ").replace("\r", " ").replace("|", "/")
    return s[: limit - 1] + "…" if len(s) > limit else s


class EventLog:
    def __init__(self, path: Path | None, max_events: int = 500):
        self.path = path
        self.max = max_events
        self._lock = threading.Lock()
        self._events: list[dict[str, Any]] = []
        self._since_rewrite = 0
        self._added = 0
        try:
            if path is not None and path.exists():
                for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
                    ev = self._parse(line)
                    if ev:
                        self._events.append(ev)
                self._events = self._events[-self.max:]
        except OSError:
            self._events = []

    def add(self, boot: int, at_s: int, wall_ms: int, kind: str, detail: str = "") -> None:
        ev = {"boot": boot, "t": at_s, "ms": wall_ms, "kind": clean(kind, 40), "detail": clean(detail, 300)}
        with self._lock:
            self._events.append(ev)
            self._added += 1
            self._events = self._events[-self.max:]
            if self.path is None:
                return
            try:
                self.path.parent.mkdir(parents=True, exist_ok=True)
                self._since_rewrite += 1
                if self._since_rewrite >= self.max // 4:       # now and then rewrite, so the file never grows past about max lines
                    self.path.write_text("".join(self._line(e) + "\n" for e in self._events), encoding="utf-8")
                    self._since_rewrite = 0
                else:
                    with self.path.open("a", encoding="utf-8") as f:
                        f.write(self._line(ev) + "\n")
            except OSError:
                pass                                            # a full or unwritable disk must never break the mirror

    def all(self) -> list[dict[str, Any]]:
        with self._lock:
            return list(self._events)

    def added_count(self) -> int:
        with self._lock:
            return self._added

    def added_since(self, seen: int) -> list[dict[str, Any]]:
        with self._lock:
            n = max(0, min(self._added - seen, len(self._events)))
            return self._events[len(self._events) - n:] if n else []

    def last_boot(self) -> int:
        with self._lock:
            return max((e["boot"] for e in self._events), default=0)

    def json(self, boot: int | None, after_index: int = 0) -> dict[str, Any]:
        with self._lock:
            matching = [e for e in self._events if boot is None or e["boot"] == boot]
        after = max(0, after_index)
        shown = [{"n": after + i, **e} for i, e in enumerate(matching[after:])]
        return {"ok": True, "count": len(matching), "events": shown}

    @staticmethod
    def _line(e: dict[str, Any]) -> str:
        return f"{e['boot']}|{e['t']}|{e['ms']}|{e['kind']}|{e['detail']}"

    @staticmethod
    def _parse(line: str) -> dict[str, Any] | None:
        p = line.split("|", 4)
        if len(p) < 4:
            return None
        try:
            return {"boot": int(p[0]), "t": int(p[1]), "ms": int(p[2]), "kind": p[3], "detail": p[4] if len(p) > 4 else ""}
        except ValueError:
            return None
