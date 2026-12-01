"""Home Assistant's voice timers and continued conversation, ported from the Android app (TimerLogic.kt, FollowUp, EspServer.Timers),
so "set a timer for 5 minutes" (issue #13) and the assistant asking you something back (issue #14) work on a Linux mirror too.

Home Assistant keeps the timers itself and only tells the mirror what happened (VoiceAssistantTimerEventResponse, message 115): started,
updated, cancelled, finished, each with the timer's id, name, total and remaining seconds and whether it runs. It sends them only to a
device that offers the TIMERS feature flag (8). The mirror keeps a copy (for /esphome) and rings when one finishes, until someone stops
it (the wake word, a voice turn, /voice/timer/stop) or RING_MAX_MS passes. The timer's name is never written to the diary.
"""
from __future__ import annotations

import io
import math
import struct
import subprocess
import threading
import time
import wave
from typing import Any, Callable

STARTED, UPDATED, CANCELLED, FINISHED = 0, 1, 2, 3
RING_MAX_MS = 120_000


class Timer:
    def __init__(self, id: str, name: str, total_s: int, left_s: int, active: bool, seen_ms: int):
        self.id, self.name, self.total_s, self.left_s, self.active, self.seen_ms = id, name, total_s, left_s, active, seen_ms

    def left_at(self, now_ms: int) -> int:
        """Seconds left now (a paused timer doesn't count down)."""
        return self.left_s if not self.active else max(0, self.left_s - (now_ms - self.seen_ms) // 1000)


class Board:
    """The running copy of the timers, plus which finished one is ringing. The caller locks."""

    def __init__(self) -> None:
        self.timers: dict[str, Timer] = {}
        self.ringing: str | None = None
        self._ring_since = 0

    def apply(self, event: int, t: Timer, now_ms: int) -> str:
        """One event from Home Assistant. Returns "start", "stop" or "" (what to do about the ring)."""
        if event in (STARTED, UPDATED):
            self.timers[t.id] = t
            return ""
        if event == CANCELLED:
            self.timers.pop(t.id, None)
            if self.ringing == t.id:
                self.ringing = None
                return "stop"
            return ""
        if event == FINISHED:
            self.timers.pop(t.id, None)
            self.ringing, self._ring_since = t.id, now_ms
            return "start"
        return ""

    def dismiss(self) -> bool:
        was = self.ringing is not None
        self.ringing = None
        return was

    def keep_ringing(self, now_ms: int) -> bool:
        if self.ringing is None:
            return False
        if now_ms - self._ring_since >= RING_MAX_MS:
            self.ringing = None
            return False
        return True

    def json(self, now_ms: int) -> dict[str, Any]:
        return {"ringing": self.ringing is not None,
                "timers": [{"name": t.name, "total_s": t.total_s, "left_s": t.left_at(now_ms), "running": t.active} for t in self.timers.values()]}


def parse(payload: bytes, now_ms: int) -> tuple[int, Timer]:
    """VoiceAssistantTimerEventResponse: event_type 1, timer_id 2, name 3, total_seconds 4, seconds_left 5, is_active 6."""
    from . import esp_proto as P
    f = P.parse(payload)
    return f.int(1), Timer(f.string(2), f.string(3), f.int(4), f.int(5), f.bool(6), now_ms)


def follow_up(data: dict[str, str]) -> str | None:
    """Home Assistant's intent-end event: the conversation to carry on when it expects an answer (continue_conversation "1"), else None."""
    return (data.get("conversation_id") or "") if data.get("continue_conversation") == "1" else None


def beep_wav(freq: int = 880, ms: int = 140, gap_ms: int = 90, rate: int = 16000) -> bytes:
    """Two short beeps as a WAV, made here (no sound file to ship): what the Android app's ToneGenerator BEEP2 plays."""
    frames = bytearray()
    for part in (ms, gap_ms, ms):
        silent = part == gap_ms
        for i in range(rate * part // 1000):
            v = 0 if silent else int(9000 * math.sin(2 * math.pi * freq * i / rate))
            frames += struct.pack("<h", v)
    out = io.BytesIO()
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(bytes(frames))
    return out.getvalue()


class Timers:
    """The board, the ring (two beeps every two seconds through aplay) and the diary lines."""

    def __init__(self, now: Callable[[], int], log: Callable[[str, str], None], speaking: Callable[[], bool],
                 play: Callable[[bytes], None] | None = None):
        self.now = now
        self._log = log
        self._speaking = speaking
        self._play = play or _aplay
        self.board = Board()
        self._lock = threading.Lock()
        self._ringer: threading.Thread | None = None
        self.error = ""

    def event(self, payload: bytes) -> None:
        now = self.now()
        kind, t = parse(payload, now)
        with self._lock:
            what = self.board.apply(kind, t, now)
        if what == "start":
            self._log("voice", "timer finished")                     # never the timer's name
            self._ring()
        elif what == "stop":
            self._log("voice", "ringing timer cancelled")

    def dismiss(self, why: str) -> bool:
        with self._lock:
            was = self.board.dismiss()
        if was:
            self._log("voice", f"timer ring stopped ({why})")
        return was

    def _ring(self) -> None:
        if self._ringer is not None and self._ringer.is_alive():
            return
        sound = beep_wav()

        def run() -> None:
            try:
                while True:
                    with self._lock:
                        go = self.board.keep_ringing(self.now())
                    if not go:
                        return
                    if not self._speaking():
                        self._play(sound)
                    time.sleep(2)
            except Exception as e:                                   # noqa: BLE001
                self.error = "timer ring failed (" + type(e).__name__ + ")"
                with self._lock:
                    self.board.dismiss()
        self._ringer = threading.Thread(target=run, name="voice-timer-ring", daemon=True)
        self._ringer.start()

    def json(self) -> dict[str, Any]:
        with self._lock:
            return self.board.json(self.now())


def _aplay(sound: bytes) -> None:
    subprocess.run(["aplay", "-q", "-"], input=sound, timeout=10, check=False)
