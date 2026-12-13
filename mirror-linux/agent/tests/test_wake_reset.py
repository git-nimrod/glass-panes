"""The wake word detector must be reset after a voice turn, or it fires again at once and the mirror loops.

While a turn runs, the mic loop sends audio to Home Assistant and does not feed the detector, so the detector still remembers the wake
word that started the turn. Without a reset it answers "wake word" on the first chunk after the turn: wake, turn, wake, turn, forever.
"""
from __future__ import annotations

import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from gpagent import esphome  # noqa: E402


class FakeModel:
    """Like MicroWakeWord: the first chunk carries the wake word, and once heard it keeps answering True until it is reset."""

    def __init__(self) -> None:
        self.fed = 0
        self.heard = False
        self.resets = 0

    def process_streaming(self, feature: bytes) -> bool:
        self.fed += 1
        if self.fed == 1:
            self.heard = True
        return self.heard

    def reset(self) -> None:
        self.heard = False
        self.resets += 1


class FakeFeatures:
    def __init__(self) -> None:
        self.resets = 0

    def process_streaming(self, pcm: bytes) -> list[bytes]:
        return [pcm]

    def reset(self) -> None:
        self.resets += 1


class FakeTurn:
    """A turn that lasts three chunks of audio, then ends by itself."""

    def __init__(self, state: SimpleNamespace) -> None:
        self.state = state
        self.starts = 0
        self.left = 0

    @property
    def active(self) -> bool:
        return self.left > 0

    def start(self, source: str, phrase: str = "") -> None:
        self.starts += 1
        self.left = 3
        return None

    def audio(self, pcm: bytes) -> None:
        self.left -= 1

    def speaking(self) -> bool:
        return False

    def stop(self, why: str) -> None:
        self.state.done = True                  # the scripted audio ran out: stop the loop from restarting itself


class FakeProc:
    def __init__(self, chunks: int) -> None:
        self.left = chunks
        self.stdout = self

    def read(self, n: int) -> bytes:
        if self.left <= 0:
            return b""
        self.left -= 1
        return b"\x00" * n

    def kill(self) -> None:
        pass

    def wait(self, timeout: float | None = None) -> int:
        return 0


def run_mic(chunks: int) -> tuple[FakeTurn, FakeModel, FakeFeatures, list[tuple[str, str]]]:
    state = SimpleNamespace(done=False)
    turn = FakeTurn(state)
    logs: list[tuple[str, str]] = []
    server = SimpleNamespace(
        turn=turn,
        switches=lambda: SimpleNamespace(wake=not state.done, voice=True, has_key=True),
        client=SimpleNamespace(voice_subscribed=True),
        timers=SimpleNamespace(dismiss=lambda why: False),
        agent=SimpleNamespace(log=lambda kind, detail: logs.append((kind, detail))),
        settings=SimpleNamespace(get=lambda key: None),
        last_error="",
        last_turn="",
    )
    mic = esphome.Mic(server)
    model, features = FakeModel(), FakeFeatures()
    mic._detector = (model, features)
    with mock.patch.object(esphome.subprocess, "Popen", return_value=FakeProc(chunks)):
        mic._loop()
    return turn, model, features, logs


class WakeResetTest(unittest.TestCase):
    def test_one_wake_word_starts_one_turn(self) -> None:
        # chunk 0 carries the wake word, chunks 1-3 are the turn, chunks 4-7 are quiet afterwards
        turn, _model, _features, logs = run_mic(8)
        self.assertEqual(turn.starts, 1, "the detector re-fired after the turn ended")
        self.assertEqual(sum(1 for _kind, detail in logs if detail == "wake word heard"), 1)

    def test_detector_is_reset_when_a_turn_ends(self) -> None:
        _turn, model, features, _logs = run_mic(8)
        self.assertGreaterEqual(model.resets, 2, "reset at the start of the mic session and again after the turn")
        self.assertEqual(model.resets, features.resets)


if __name__ == "__main__":
    unittest.main()
