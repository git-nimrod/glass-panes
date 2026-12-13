"""The Music Assistant player (kiosk API capability `music_player`): Music Assistant plays to the mirror as one of its own speakers.

The player is the Open Home Foundation's `sendspin` command (Apache-2.0, https://github.com/Sendspin/sendspin-cli), run as
`sendspin daemon`. It lives in its own folder (/opt/sendspin, a Python venv the image or the installer makes), so nothing of it
is mixed into the agent, which stays standard-library Python. The agent only starts it, stops it and reads the lines it logs.

How it reaches Music Assistant: the daemon announces itself on the network (mDNS) and Music Assistant connects to it. It answers
only a server it has paired with (`--unpaired-access false`). The first time, it logs a pairing code; the agent passes that code to
Home Assistant (the `pairing_code` in /music), the mirror's page shows it, and the person types it into Music Assistant. Whether it
is paired is read from the daemon's own pairing store (only how many servers it holds, never the keys in it). The
Android app pairs by itself through Home Assistant's ESPHome integration; the daemon has no way to hand its pairing token to the
agent, so on Linux the code is the way.

The words of `state` are the Android app's (MusicLogic.kt) and Home Assistant's (mirror_lib.MUSIC_STATES).
Off until switched on from Home Assistant.
"""
from __future__ import annotations

import json
import os
import re
import shlex
import subprocess
import threading
from pathlib import Path
from typing import Any, Callable

STATES = ("off", "starting", "connecting", "looking_for_music_assistant", "waiting_for_pairing", "ready", "ready_guest", "playing",
          "failed")
MAX_NAME = 40
GIVE_UP_AFTER = 3                 # quick exits in a row before it counts as failed (until switched off and on again)
QUICK_EXIT_MS = 60_000            # an exit sooner than this after starting is a "quick" one
RETRY_MS = (5_000, 30_000)        # waits before the 2nd and 3rd start
STOP_WAIT_S = 5

# What sendspin 9.x logs (sendspin/daemon/daemon.py). The agent only reads these lines; nothing else of the log is kept.
_PAIRING = re.compile(r"Pairing required: enter pairing code ([0-9A-Za-z][0-9A-Za-z -]{2,30}) on the server")
_PAIR_FAILED = re.compile(r"Pairing failed: ([a-z_]{1,40})")
_STARTED = re.compile(r"Starting Sendspin daemon")
_ADMITTED = re.compile(r"(?:Admitted|Switching to) server '([^']{0,120})'")
_CONNECTED = re.compile(r"\bServer connected\b|\bConnected to ")
_GONE = re.compile(r"Server '[^']{0,120}' disconnected|Disconnected from server")
_VOLUME = re.compile(r"Server set player volume: (\d{1,3})%")
# Why it stopped: its own "Error: ..." lines (no sound card, no PortAudio) and the last line of a Python traceback
# ("OSError: [Errno 98] ... address already in use" when port 8928 is taken). Shown in Home Assistant, so cut short.
_ERROR = re.compile(r"^(?:Error: |[A-Za-z]*(?:Error|Exception): )(.{1,200})")


def clean_name(raw: str | None, fallback: str = "Mirror") -> str:
    """The name Music Assistant shows: no control characters, quotes or backslashes, spaces squeezed, at most 40 characters."""
    s = "".join(c for c in (raw or "") if ord(c) >= 32 and ord(c) != 127 and c not in '"\\')
    s = " ".join(s.split())[:MAX_NAME].strip()
    return s or fallback


def _text(s: str, limit: int) -> str:
    return "".join(c for c in s if ord(c) >= 32 and ord(c) != 127).strip()[:limit]


class Phase:
    """What the daemon's log lines say, read one line at a time. Pure, so it is tested without the daemon."""

    def __init__(self) -> None:
        self.state = "starting"
        self.server = ""
        self.code = ""
        self.volume: int | None = None
        self.note = ""
        self.error = ""                 # the last error line it printed, for the status when it stops

    def read(self, line: str) -> None:
        if _ERROR.match(line.strip()):
            self.error = _text(line.strip(), 120)
            return
        if _STARTED.search(line):
            self.state = "looking_for_music_assistant"
        elif m := _PAIRING.search(line):
            self.state, self.code, self.note = "waiting_for_pairing", _text(m.group(1), 32), ""
        elif m := _PAIR_FAILED.search(line):
            self.note = "pairing failed (" + m.group(1) + "); Music Assistant asks for the code again"
        elif m := _ADMITTED.search(line):
            self.state, self.server, self.code, self.note = "ready", _text(m.group(1), 80), "", ""
        elif _GONE.search(line):
            self.state, self.server = "looking_for_music_assistant", ""
        elif _CONNECTED.search(line) and self.state in ("starting", "looking_for_music_assistant"):
            self.state = "connecting"
        elif m := _VOLUME.search(line):
            v = int(m.group(1))
            self.volume = v if 0 <= v <= 100 else self.volume


class MusicPlayer:
    def __init__(self, settings, state_dir: Path, binary: Path, log: Callable[[str, str], None], now: Callable[[], int],
                 popen: Callable[..., Any] = subprocess.Popen):
        self.settings = settings
        self.dir = state_dir / "sendspin"           # the daemon's settings and pairing records (its own keys: mode 700)
        self.flag = self.dir / "playing"            # made by the start hook, removed by the stop hook
        self.store = self.dir / "pairing-store-daemon.json"     # the daemon's paired servers (sendspin/settings.py)
        self.binary = binary
        self.log = log
        self.now = now
        self._popen = popen
        self._lock = threading.Lock()
        self.proc: Any = None
        self.phase = Phase()
        self.started_ms = 0
        self.quick_exits = 0
        self.next_start_ms = 0
        self.failed = False
        self.last_exit = ""

    # ---- what Home Assistant asks for ----
    def available(self) -> bool:
        return self.binary.is_file() and os.access(self.binary, os.X_OK)

    @property
    def on(self) -> bool:
        return bool(self.settings.get("music_on"))

    def set(self, on: bool, name: str | None) -> None:
        """Switch the player on or off. A new name restarts a running player (the name is sent when it connects)."""
        new_name = clean_name(name) if name else str(self.settings.get("music_name") or "")
        renamed = new_name != (self.settings.get("music_name") or "")
        self.settings.update(music_on=on, music_name=new_name)
        self.log("music", ("on" if on else "off") + (" (renamed)" if renamed else ""))
        with self._lock:
            self.failed, self.quick_exits, self.next_start_ms = False, 0, 0
        if not on or renamed:
            self.stop("switched off" if not on else "renamed")
        if on:
            self.tick()

    # ---- the daemon ----
    def argv(self) -> list[str]:
        """The daemon's command line. Hardware volume stays off: the board's amplifier level is the installer's (audio.py)."""
        flag = shlex.quote(str(self.flag))
        return [str(self.binary), "daemon",
                "--name", clean_name(self.settings.get("music_name")),
                "--settings-dir", str(self.dir),
                "--manufacturer", "Lemon Glass Panes",
                "--product-name", "Lululemon Studio mirror",
                "--unpaired-access", "false",
                "--hardware-volume", "false",
                "--disable-mpris",
                "--hook-start", "touch " + flag,
                "--hook-stop", "rm -f " + flag]

    def tick(self) -> None:
        """Called by the watchdog: start the daemon when it should run and doesn't, with a wait after each quick exit."""
        with self._lock:
            if not self.on or self.failed or not self.available():
                return
            if self.proc is not None and self.proc.poll() is None:
                return
            if self.proc is not None:
                self._exited_locked()
                if self.failed:
                    return
            if self.now() < self.next_start_ms:
                return
            self._start_locked()

    def _start_locked(self) -> None:
        try:
            self.dir.mkdir(parents=True, exist_ok=True)
            os.chmod(self.dir, 0o700)
            self.flag.unlink(missing_ok=True)
            # not the agent's PYTHONPATH (the daemon has its own venv); unbuffered, so its lines arrive as they are logged
            env = {k: v for k, v in os.environ.items() if k != "PYTHONPATH"}
            env["PYTHONUNBUFFERED"] = "1"
            proc = self._popen(self.argv(), stdout=subprocess.PIPE, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                               text=True, errors="replace", env=env)
        except OSError as e:
            self.proc, self.failed = None, True
            self.last_exit = "could not start sendspin (" + type(e).__name__ + ")"
            self.log("music_error", self.last_exit)
            return
        self.proc, self.phase, self.started_ms = proc, Phase(), self.now()
        threading.Thread(target=self._read, args=(proc,), name="sendspin-log", daemon=True).start()
        self.log("music", "sendspin started")

    def _read(self, proc: Any) -> None:
        with proc.stdout:                           # ends when the daemon does; closes the pipe
            for line in proc.stdout:
                with self._lock:
                    if self.proc is proc:
                        before = self.phase.state
                        self.phase.read(line)
                        if self.phase.state != before:
                            self.log("music", self.phase.state)

    def _exited_locked(self) -> None:
        code = self.proc.returncode
        ran_ms = self.now() - self.started_ms
        self.proc = None
        self.flag.unlink(missing_ok=True)
        self.last_exit = f"sendspin stopped (code {code})"
        self.log("music_error", self.last_exit)
        self.quick_exits = self.quick_exits + 1 if ran_ms < QUICK_EXIT_MS else 1
        if self.quick_exits >= GIVE_UP_AFTER:
            self.failed = True
            return
        self.next_start_ms = self.now() + RETRY_MS[min(self.quick_exits, len(RETRY_MS)) - 1]

    def stop(self, why: str) -> None:
        with self._lock:
            proc, self.proc = self.proc, None
        if proc is None:
            return
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=STOP_WAIT_S)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=STOP_WAIT_S)
        self.flag.unlink(missing_ok=True)
        self.log("music", "sendspin stopped: " + why)

    # ---- what it reports ----
    def paired(self) -> bool:
        """True once the daemon holds a paired server. Reads only how many there are; the file's keys never leave it."""
        try:
            records = json.loads(self.store.read_text(encoding="utf-8")).get("records")
        except (OSError, ValueError, AttributeError):
            return False
        return isinstance(records, (list, dict)) and len(records) > 0

    def state(self) -> str:
        with self._lock:
            if not self.on:
                return "off"
            if self.failed:
                return "failed"
            running = self.proc is not None and self.proc.poll() is None
            if not running:
                return "starting"
            phase = self.phase.state
        if phase in ("ready", "waiting_for_pairing") and self.phase.server:
            # a server is connected: it plays only once paired (--unpaired-access false)
            if not self.paired():
                return "waiting_for_pairing"
            return "playing" if self.flag.exists() else "ready"
        return phase

    def json(self) -> dict[str, Any]:
        state = self.state()
        paired = self.paired()
        with self._lock:
            p = self.phase
            if state == "failed":
                # the reason is read here, not at the exit: the daemon's last lines may still be on their way in
                status = (self.last_exit or "sendspin stopped") + (": " + p.error if p.error else "")
            elif state == "waiting_for_pairing":
                status = p.note or ("enter the pairing code in Music Assistant" if p.code else
                                    "Music Assistant found the mirror; pick it as a player there to pair")
            else:
                status = p.note
            return {"on": self.on, "state": state, "paired": paired, "server": p.server or None,
                    "volume": p.volume, "status": status,
                    "pairing_code": p.code if state == "waiting_for_pairing" and p.code else None}
