"""The wake chime: played when a turn starts from the wake word, kept out of the speech audio, and never able to break a turn."""
from __future__ import annotations

import io
import sys
import threading
import time
import unittest
import wave
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from gpagent import esphome  # noqa: E402

PCM = b"\x00" * 3200


class FakeConnection:
    link = esphome.ENCRYPTED
    voice_subscribed = True

    def __init__(self) -> None:
        self.sent: list[int] = []

    def send(self, kind: int, payload: bytes) -> None:
        self.sent.append(kind)


def make_turn() -> esphome.Turn:
    server = SimpleNamespace(
        switches=lambda: esphome.Switches(bluetooth=False, voice=True, wake=True, has_key=True),
        client=FakeConnection(),
        timers=SimpleNamespace(dismiss=lambda why: False),
        counts={"turns": 0},
        agent=SimpleNamespace(log=lambda kind, detail: None),
        mic=SimpleNamespace(update=lambda: None),
        last_turn="",
    )
    return esphome.Turn(server)


class WakeChimeTest(unittest.TestCase):
    def setUp(self) -> None:
        self.played = threading.Event()
        patcher = mock.patch.object(esphome, "_wake_chime", side_effect=self.played.set)
        self.chime = patcher.start()
        self.addCleanup(patcher.stop)

    def test_a_turn_started_by_the_wake_word_plays_the_chime(self) -> None:
        turn = make_turn()
        self.assertIsNone(turn.start("wake word", "Okay Nabu"))
        self.assertTrue(self.played.wait(2), "the chime was not played")
        self.assertEqual(self.chime.call_count, 1)
        turn.stop("test")

    def test_a_follow_up_turn_does_not_play_the_chime(self) -> None:
        turn = make_turn()
        self.assertIsNone(turn.start("follow-up", "Okay Nabu", "conversation-1"))
        time.sleep(0.1)
        self.assertEqual(self.chime.call_count, 0)
        turn.stop("test")

    def test_mic_audio_is_dropped_while_the_chime_plays_and_kept_after(self) -> None:
        turn = make_turn()
        turn.start("wake word", "Okay Nabu")
        turn.audio(PCM)
        self.assertEqual(len(turn._pending), 0, "the chime would have been sent to speech-to-text")
        turn._mute_until = 0.0                                 # the chime has finished
        turn.audio(PCM)
        self.assertEqual(len(turn._pending), len(PCM))
        turn.stop("test")

    def test_a_follow_up_turn_keeps_the_first_audio(self) -> None:
        turn = make_turn()
        turn.start("follow-up", "Okay Nabu", "conversation-1")
        turn.audio(PCM)
        self.assertEqual(len(turn._pending), len(PCM))
        turn.stop("test")


class ChimeSoundTest(unittest.TestCase):
    def test_the_chime_is_a_valid_wav_as_long_as_the_mute_window_says(self) -> None:
        with wave.open(io.BytesIO(esphome._chime_wav())) as w:
            self.assertEqual((w.getnchannels(), w.getsampwidth(), w.getframerate()), (1, 2, 16000))
            ms = 1000 * w.getnframes() / w.getframerate()
        self.assertAlmostEqual(ms, esphome.CHIME_MS, delta=5)

    def test_a_chime_that_cannot_play_does_not_raise(self) -> None:
        with mock.patch.object(esphome.subprocess, "run", side_effect=FileNotFoundError("aplay")):
            esphome._wake_chime()                              # must not raise: a missing speaker tool must never break a turn


if __name__ == "__main__":
    unittest.main()
