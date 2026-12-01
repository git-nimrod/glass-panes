"""The mirror's own speaker, with the Android app's rules (AudioLogic.kt) and the same /audio answers.

The player is mpv, started once with no window and driven over its JSON control socket (mpv's "IPC"). It plays one web stream at a
time, never a file on the mirror. Volume is mpv's own level on a squared curve (the lower half of the slider stays usable); the
board's amplifier level is left where the installer set it, because above index 98 the left amplifier trips (LemonadeMirror's notes).
The first sound after boot loses about 1.3 s on this board, so the player is warmed up with a little silence when it starts.
"""
from __future__ import annotations

import json
import os
import shutil
import socket
import subprocess
import threading
import time
from typing import Any, Callable
from urllib.parse import urlsplit

MAX_URL = 2000
DEFAULT_VOLUME = 50
START_TIMEOUT_S = 25          # how long a stream may take to start before it counts as an error


def check_url(url: str | None) -> str | None:
    """None when the address may be played, otherwise the reason. Only web addresses: never files on the mirror."""
    if not url or not url.strip():
        return "need ?url="
    if len(url) > MAX_URL:
        return "the address is too long"
    if any(ord(c) < 32 or ord(c) == 127 for c in url):
        return "the address has characters that are not allowed"
    if url.split(":", 1)[0].lower() not in ("http", "https"):
        return "only http and https addresses can be played"
    return None


def check_volume(v: int | None) -> str | None:
    return None if v is not None and 0 <= v <= 100 else "use a volume from 0 to 100"


def gain(pct: int) -> float:
    """Loudness for a volume percentage. Squared, so the lower half of the slider is usable (hearing is not linear)."""
    x = max(0, min(100, pct)) / 100
    return x * x


def safe_label(url: str) -> str:
    """The address without user, password, query (tokens live there) or fragment, for the diary."""
    try:
        u = urlsplit(url)
        return f"{u.scheme}://{u.hostname}" + (f":{u.port}" if u.port else "") + (u.path or "") if u.hostname else "(address)"
    except ValueError:
        return "(address)"


def clean_text(s: str | None, limit: int = 120) -> str:
    return "".join(c for c in (s or "") if ord(c) >= 32 and ord(c) != 127).strip()[:limit]


class Mpv:
    """A tiny client for mpv's JSON control socket. Any failure is an OSError for the caller."""

    def __init__(self, sock_path: str, argv: list[str] | None = None, env: Callable[[], dict[str, str] | None] | None = None):
        self.sock_path = sock_path
        # how mpv is started: the speaker's (no window) unless a caller gives its own; env() may add the kiosk's screen
        self.argv = argv or ["--idle=yes", "--no-video", "--no-terminal", "--ao=alsa", "--audio-device=alsa/default", "--volume-max=100",
                             "--cache=yes", "--network-timeout=20"]
        self.env = env
        self.proc: subprocess.Popen | None = None
        self._lock = threading.Lock()
        self._req = 0

    def available(self) -> bool:
        return shutil.which("mpv") is not None and hasattr(socket, "AF_UNIX")

    def ensure(self) -> None:
        if self.proc and self.proc.poll() is None:
            return
        try:
            os.unlink(self.sock_path)
        except OSError:
            pass
        env = self.env() if self.env else None
        self.proc = subprocess.Popen(["mpv", *self.argv, f"--input-ipc-server={self.sock_path}"], env=env,
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(50):
            if os.path.exists(self.sock_path):
                return
            time.sleep(0.1)
        raise OSError("mpv did not start")

    def command(self, *args: Any) -> Any:
        with self._lock:
            self.ensure()
            self._req += 1
            msg = json.dumps({"command": list(args), "request_id": self._req}).encode() + b"\n"
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:      # type: ignore[attr-defined]
                s.settimeout(3)
                s.connect(self.sock_path)
                s.sendall(msg)
                buf = b""
                while True:
                    chunk = s.recv(65536)
                    if not chunk:
                        raise OSError("mpv closed the socket")
                    buf += chunk
                    while b"\n" in buf:
                        line, buf = buf.split(b"\n", 1)
                        reply = json.loads(line or b"{}")
                        if reply.get("request_id") == self._req:
                            if reply.get("error") not in (None, "success"):
                                raise OSError(str(reply.get("error")))
                            return reply.get("data")

    def get(self, prop: str, default: Any = None) -> Any:
        try:
            return self.command("get_property", prop)
        except (OSError, ValueError):
            return default


class AudioPlayer:
    def __init__(self, settings: Any, log: Callable[[str, str], None], mpv: Mpv | None = None):
        self.settings = settings
        self._log = log
        self.mpv = mpv or Mpv(os.environ.get("GP_MPV_SOCKET", "/run/glass-panes/mpv.sock"))
        self.state = "idle"
        self.title = ""
        self.artist = ""
        self.source = ""
        self.error = ""
        self._started = 0.0

    def available(self) -> bool:
        return self.mpv.available()

    @property
    def volume(self) -> int:
        return int(self.settings.get("volume"))

    def _apply_volume(self) -> None:
        self.mpv.command("set_property", "volume", round(gain(self.volume) * 100, 1))

    def play(self, url: str, title: str | None, artist: str | None, volume: int | None, start: float | None) -> str | None:
        problem = check_url(url) or (check_volume(volume) if volume is not None else None)
        if problem:
            return problem
        if volume is not None:
            self.settings.update(volume=volume)
        self.title, self.artist, self.error = clean_text(title), clean_text(artist), ""
        self.source = safe_label(url)
        try:
            self._apply_volume()
            # "start" is set as a property (the loadfile argument order changed between mpv versions)
            self.mpv.command("set_property", "start", str(max(0.0, start)) if start else "none")
            self.mpv.command("loadfile", url, "replace")
            self.mpv.command("set_property", "pause", False)
        except OSError as e:
            return self._fail(f"the player could not start ({e})")
        self.state, self._started = "buffering", time.monotonic()
        self._log("audio", "play " + self.source)
        return None

    def pause(self) -> None:
        if self.state in ("playing", "buffering"):
            self._safe("set_property", "pause", True)
            self.state = "paused"

    def resume(self) -> None:
        if self.state == "paused":
            self._safe("set_property", "pause", False)
            self.state = "playing"

    def stop(self) -> None:
        if self.state != "idle":
            self._log("audio", "stop")
        self._safe("stop")
        self.state, self.title, self.artist, self.source, self.error = "idle", "", "", "", ""

    def seek(self, seconds: float) -> None:
        if self.state in ("playing", "paused"):
            dur = self.mpv.get("duration")
            target = max(0.0, seconds)
            if isinstance(dur, (int, float)) and dur > 0:
                target = min(target, float(dur))
            self._safe("set_property", "time-pos", target)

    def set_volume(self, v: int) -> str | None:
        problem = check_volume(v)
        if problem:
            return problem
        self.settings.update(volume=v)
        if self.state != "idle":
            self._safe_volume()
        return None

    def _safe_volume(self) -> None:
        try:
            self._apply_volume()
        except OSError:
            pass

    def _safe(self, *cmd: Any) -> None:
        try:
            self.mpv.command(*cmd)
        except OSError:
            pass

    def _fail(self, why: str) -> str:
        self.state, self.error = "error", why
        self._log("audio_error", why)
        return why

    def refresh(self) -> None:
        """Follow what mpv is really doing (called before every answer)."""
        if self.state in ("idle", "error") or not self.mpv.proc:
            return
        idle = self.mpv.get("idle-active", False)
        if idle and self.state != "paused":
            if self.state == "buffering" and time.monotonic() - self._started < START_TIMEOUT_S:
                return
            if self.state == "buffering":
                self._fail("the stream took too long to start")
            else:
                self.state = "idle"                          # the track ended
            return
        if self.state == "buffering" and self.mpv.get("time-pos") is not None and not self.mpv.get("paused-for-cache", False):
            self.state = "playing"

    def json(self) -> dict[str, Any]:
        self.refresh()
        pos = self.mpv.get("time-pos") if self.state in ("playing", "paused") else None
        dur = self.mpv.get("duration") if self.state != "idle" else None
        return {"state": self.state, "volume": self.volume, "title": self.title, "artist": self.artist,
                "position_s": int(pos) if isinstance(pos, (int, float)) else -1,
                "duration_s": int(dur) if isinstance(dur, (int, float)) and dur > 0 else -1,
                "source": self.source, "error": self.error}
