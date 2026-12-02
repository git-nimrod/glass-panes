"""Casting to the mirror, as the Android app does it (CastLogic.kt, CastPlayer.kt, CastServer.kt): a video, a song or a picture full
screen over the pane, from Home Assistant's Screen media player (/cast/play) or from a phone app that speaks FCast.

FCast (FUTO's open casting protocol, docs.fcast.org, protocol v3) is how apps such as Grayjay send a video to a screen. It is not
Chromecast: the sender hands over a LINK, the mirror fetches and plays it and reports where it is, so the phone can pause, seek and
stop. Screen mirroring (FCast v4) is not offered.

Wire format (v3): TCP port 46899; every packet is a 4-byte little-endian length (the opcode byte plus the body), a 1-byte opcode and a
UTF-8 JSON body (none for a bare opcode: length 1). At most 32000 bytes. On connecting, each side sends Version, then Initial.

The player is a second mpv (its own control socket, not the speaker's), on the kiosk's Wayland screen like native video: cage shows it
full screen over the page until it ends or is stopped. It never runs youtube-dl and never opens a file on the mirror.

Casting from phones is OFF until switched on (setting "fcast", /cast/fcast?on=1, Home Assistant's "Casting from phones" switch): an
open casting port lets anyone on the Wi-Fi put a video on the mirror. Up to 4 senders at once; one that says nothing for 2 minutes
is dropped (senders ping to stay).
"""
from __future__ import annotations

import json
import os
import shutil
import socket
import struct
import subprocess
import threading
import time
from typing import Any, Callable
from urllib.parse import urlsplit

from .audio import Mpv, clean_text, gain, safe_label
from .video import wayland_socket

PORT = 46899
VERSION = 3
MAX_SIZE = 32_000
SERVICE_TYPE = "_fcast._tcp"
MAX_SENDERS = 4
IDLE_S = 120
START_TIMEOUT_S = 25          # how long a link may take to start before it counts as an error
GRACE_S = 1.5                 # mpv says "idle" for a moment right after loadfile

# opcodes (protocol v3)
PLAY, PAUSE, RESUME, STOP, SEEK = 1, 2, 3, 4, 5
PLAYBACK_UPDATE, VOLUME_UPDATE, SET_VOLUME, PLAYBACK_ERROR = 6, 7, 8, 9
SET_SPEED, VERSION_MSG, PING, PONG, INITIAL, PLAY_UPDATE = 10, 11, 12, 13, 14, 15

# playback states as FCast numbers them
IDLE, PLAYING, PAUSED = 0, 1, 2

KINDS = ("video", "audio", "image")
_VIDEO_EXT = (".mp4", ".m4v", ".mov", ".webm", ".mkv", ".ts", ".m3u8")
_AUDIO_EXT = (".mp3", ".m4a", ".aac", ".ogg", ".opus", ".flac", ".wav")
_IMAGE_EXT = (".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp")


# ---------------------------------------------------------------- the wire format (no sockets here, so it is unit-tested)
def encode(opcode: int, body: str | None = None) -> bytes:
    data = body.encode("utf-8") if body is not None else b""
    size = 1 + len(data)
    if size > MAX_SIZE:
        raise ValueError("packet too big")
    return struct.pack("<IB", size, opcode) + data


def read_packet(recv: Callable[[int], bytes]) -> tuple[int, str | None] | None:
    """The next (opcode, body) from recv (a socket's recv), or None at the end of the connection. ValueError on a broken packet."""
    head = _read_exactly(recv, 5)
    if head is None:
        return None
    size, opcode = struct.unpack("<IB", head)
    if size < 1 or size > MAX_SIZE:
        raise ValueError(f"bad packet size {size}")
    if size == 1:
        return opcode, None
    body = _read_exactly(recv, size - 1)
    return None if body is None else (opcode, body.decode("utf-8", "replace"))


def _read_exactly(recv: Callable[[int], bytes], n: int) -> bytes | None:
    buf = b""
    while len(buf) < n:
        chunk = recv(n - len(buf))
        if not chunk:
            return None
        buf += chunk
    return buf


# ---------------------------------------------------------------- what the mirror agrees to play
def kind_of(container: str | None, url: str) -> str | None:
    """video, audio or image for a link with this MIME type; None for what the mirror does not play (DASH, playlists, JSON)."""
    c = (container or "").lower().split(";")[0].strip()
    path = url.split("?")[0].split("#")[0].lower()
    if c.startswith("video/") or c in ("application/vnd.apple.mpegurl", "application/x-mpegurl"):
        return None if "dash" in c else "video"
    if c.startswith("audio/"):
        return "audio"
    if c.startswith("image/"):
        return "image"
    if c in ("", "application/octet-stream"):
        if path.endswith(_AUDIO_EXT):
            return "audio"
        if path.endswith(_IMAGE_EXT):
            return "image"
        return "video"
    return None


def url_problem(url: str | None) -> str | None:
    """None when the link may be opened: http or https only, nothing that reaches into the mirror itself."""
    if not url or not url.strip():
        return "no address to play"
    if len(url) > 4000:
        return "that address is too long"
    if any(ord(c) < 32 or ord(c) == 127 for c in url):
        return "the address has characters that are not allowed"
    lower = url.lower()
    if not lower.startswith(("http://", "https://")):
        return "only http and https addresses can be played"
    try:
        host = (urlsplit(url).hostname or "").lower()
    except ValueError:
        return "that address could not be read"
    if host in ("127.0.0.1", "localhost", "0.0.0.0", "::1"):
        return "the mirror does not play its own addresses"
    return None


def _num(m: dict[str, Any], key: str) -> float | None:
    v = m.get(key)
    return float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) else None


def _obj(body: str | None) -> dict[str, Any]:
    m = json.loads(body or "{}")
    if not isinstance(m, dict):
        raise ValueError("not an object")
    return m


def parse_play(body: str | None) -> tuple[dict[str, Any] | None, str | None]:
    """FCast's PlayMessage { container, url?, content?, time?, volume?, speed?, metadata?: { title? } } -> (play, problem)."""
    try:
        m = _obj(body)
    except ValueError:
        return None, "that play message is not JSON"
    url = m.get("url") if isinstance(m.get("url"), str) else None
    if url is None and m.get("content") is not None:
        return None, "the mirror plays links, not sent content (DASH or playlists)"
    problem = url_problem(url)
    if problem:
        return None, problem
    container = m.get("container") if isinstance(m.get("container"), str) else None
    kind = kind_of(container, url or "")
    if kind is None:
        return None, f"the mirror can't play {container or 'that'}"
    meta = m.get("metadata") if isinstance(m.get("metadata"), dict) else {}
    title = clean_text(meta.get("title") if isinstance(meta.get("title"), str) else None) or None
    volume = _num(m, "volume")
    speed = _num(m, "speed")
    return {"url": url, "kind": kind, "title": title, "start_s": max(0.0, _num(m, "time") or 0.0),
            "volume": None if volume is None else min(max(volume, 0.0), 1.0),
            "speed": None if speed is None else min(max(speed, 0.25), 4.0)}, None


def _field(body: str | None, key: str, low: float, high: float) -> float | None:
    try:
        v = _num(_obj(body), key)
    except ValueError:
        return None
    return None if v is None else min(max(v, low), high)


def parse_seek(body: str | None) -> float | None:
    return _field(body, "time", 0.0, float("inf"))


def parse_volume(body: str | None) -> float | None:
    return _field(body, "volume", 0.0, 1.0)


def parse_speed(body: str | None) -> float | None:
    return _field(body, "speed", 0.25, 4.0)


def _n(v: float) -> float:
    return 0.0 if v != v or v in (float("inf"), float("-inf")) else round(v, 3)


def version_body() -> str:
    return json.dumps({"version": VERSION})


def initial_body(name: str, app_version: str) -> str:
    return json.dumps({"displayName": name, "appName": "Lemon Glass Panes", "appVersion": app_version})


def playback_update(now_ms: int, state: int, time_s: float, duration_s: float, speed: float) -> str:
    return json.dumps({"generationTime": now_ms, "state": state, "time": _n(time_s), "duration": _n(duration_s), "speed": _n(speed)})


def volume_update(now_ms: int, volume: float) -> str:
    return json.dumps({"generationTime": now_ms, "volume": _n(volume)})


def error_body(message: str) -> str:
    return json.dumps({"message": message})


def state_number(state: str) -> int:
    return PLAYING if state in ("playing", "buffering") else PAUSED if state == "paused" else IDLE


# ---------------------------------------------------------------- the player
def _screen_env() -> dict[str, str] | None:
    screen = wayland_socket()
    return None if screen is None else dict(os.environ, XDG_RUNTIME_DIR=screen[0], WAYLAND_DISPLAY=screen[1])


CAST_MPV_ARGS = ["--idle=yes", "--fs", "--force-window=no", "--keep-open=no", "--no-osc", "--no-input-default-bindings",
                 "--no-terminal", "--hwdec=auto-safe", "--gpu-context=wayland", "--ao=alsa", "--audio-device=alsa/default",
                 "--volume-max=100", "--image-display-duration=inf", "--ytdl=no", "--cache=yes", "--network-timeout=20",
                 "--osd-font-size=64"]


class CastPlayer:
    """What is cast to the mirror, full screen over the pane. One thing at a time: a new one replaces the old."""

    def __init__(self, log: Callable[[str, str], None], before_play: Callable[[], None] = lambda: None, mpv: Mpv | None = None,
                 screen: Callable[[], dict[str, str] | None] = _screen_env):
        self._log = log
        self._before_play = before_play                 # stop the speaker and native video first (one decoder, one sound card)
        self._screen = screen
        self.mpv = mpv or Mpv(os.environ.get("GP_CAST_SOCKET", "/run/glass-panes/cast.sock"), CAST_MPV_ARGS, screen)
        self.state = "idle"                             # idle | buffering | playing | paused | error  (the Android app's words)
        self.kind = ""
        self.title: str | None = None
        self.source = ""                                # fcast | home_assistant
        self.error: str | None = None
        self.volume = 1.0                               # 0..1
        self.speed = 1.0
        self.position_s = 0.0
        self.duration_s = 0.0
        self._started = 0.0
        self._seen_time = False
        self._lock = threading.RLock()
        self._gen = 0
        self.on_change: Callable[[], None] = lambda: None
        self.on_error: Callable[[str], None] = lambda why: None
        self.fcast_on: Callable[[], bool] = lambda: False
        self.senders: Callable[[], int] = lambda: 0

    def available(self) -> bool:
        return shutil.which("mpv") is not None and hasattr(socket, "AF_UNIX")

    def json(self) -> dict[str, Any]:
        self.refresh()
        return {"state": self.state, "kind": self.kind, "title": self.title, "source": self.source,
                "position_s": int(self.position_s), "duration_s": int(self.duration_s), "volume": round(self.volume * 100),
                "error": self.error, "fcast": self.fcast_on(), "senders": self.senders()}

    def play(self, play: dict[str, Any], source: str) -> str | None:
        """Show play (from parse_play or /cast/play) full screen. None, or why it could not start."""
        if self._screen() is None:
            return self._fail("the mirror's screen isn't running")
        try:
            self._before_play()
        except Exception:                               # noqa: BLE001 - the cast goes ahead anyway
            pass
        with self._lock:
            self.kind, self.title, self.source, self.error = play["kind"], play.get("title"), source, None
            if play.get("volume") is not None:
                self.volume = play["volume"]
            if play.get("speed") is not None:
                self.speed = play["speed"]
            self.position_s = self.duration_s = 0.0
            self._seen_time = False
            try:
                audio = play["kind"] == "audio"
                self.mpv.command("set_property", "force-window", "yes" if audio else "no")   # a black screen with the title for a song
                self.mpv.command("set_property", "volume", round(gain(round(self.volume * 100)) * 100, 1))
                self.mpv.command("set_property", "speed", self.speed)
                self.mpv.command("set_property", "start", str(play["start_s"]) if play.get("start_s") else "none")
                self.mpv.command("loadfile", play["url"], "replace")
                self.mpv.command("set_property", "pause", False)
                if audio:
                    self.mpv.command("show-text", play.get("title") or "Playing", 86_400_000)
            except OSError as e:
                return self._fail(f"the player could not start ({e})")
            self.state, self._started = "buffering", time.monotonic()
            self._gen += 1
            gen = self._gen
        threading.Thread(target=self._clock, args=(gen,), name="cast-clock", daemon=True).start()
        self._log("cast", f"playing a {play['kind']} from {source} ({safe_label(play['url'])})")
        self.on_change()
        return None

    def pause(self) -> None:
        with self._lock:
            if self.state in ("playing", "buffering"):
                self._safe("set_property", "pause", True)
                self.state = "paused"
        self.on_change()

    def resume(self) -> None:
        with self._lock:
            if self.state == "paused":
                self._safe("set_property", "pause", False)
                self.state = "playing"
        self.on_change()

    def seek(self, seconds: float) -> None:
        with self._lock:
            if self.state in ("playing", "paused", "buffering"):
                target = max(0.0, seconds)
                if self.duration_s > 0:
                    target = min(target, self.duration_s)
                self._safe("set_property", "time-pos", target)
                self.position_s = target
        self.on_change()

    def change_volume(self, v: float) -> None:
        with self._lock:
            self.volume = min(max(v, 0.0), 1.0)
            if self.state != "idle":
                self._safe("set_property", "volume", round(gain(round(self.volume * 100)) * 100, 1))
        self.on_change()

    def change_speed(self, s: float) -> None:
        with self._lock:
            self.speed = min(max(s, 0.25), 4.0)
            if self.state != "idle":
                self._safe("set_property", "speed", self.speed)
        self.on_change()

    def stop(self) -> None:
        with self._lock:
            was = self.state != "idle"
            self._stop_locked()
            self.error = None
        if was:
            self._log("cast", "stop")
        self.on_change()

    def _stop_locked(self) -> None:
        self._gen += 1
        if self.mpv.proc is not None:
            self._safe("stop")
            self._safe("set_property", "force-window", "no")        # the window goes and the pane shows again
        self.state, self.kind, self.title, self.source = "idle", "", None, ""
        self.position_s = self.duration_s = 0.0

    def _clock(self, gen: int) -> None:
        """Once a second while this cast lasts: follow mpv (so a finished song or video gives the pane back even when nobody asks),
        and tell the senders where it is."""
        while True:
            time.sleep(1)
            if gen != self._gen or self.state in ("idle", "error"):
                return
            try:
                self.refresh()
                self.on_change()
            except Exception:                            # noqa: BLE001 - the clock must not die
                pass

    def _safe(self, *cmd: Any) -> None:
        try:
            self.mpv.command(*cmd)
        except OSError:
            pass

    def _fail(self, why: str) -> str:
        with self._lock:
            self._stop_locked()
            self.state, self.error = "error", why
        self._log("cast_error", why)
        self.on_change()
        self.on_error(why)
        return why

    def refresh(self) -> None:
        """Follow what mpv is really doing (before every answer, and once a second while something is cast)."""
        with self._lock:
            if self.state in ("idle", "error") or self.mpv.proc is None:
                return
            if self.mpv.proc.poll() is not None:
                self.mpv.proc = None
                fail = "the player stopped"
            else:
                fail, ended = None, False
                since = time.monotonic() - self._started
                pos = self.mpv.get("time-pos")
                if isinstance(pos, (int, float)):
                    self._seen_time = True
                    self.position_s = float(pos)
                elif self.kind == "image" and self.mpv.get("vo-configured", False):
                    self._seen_time = True                   # a picture on the screen has no clock
                dur = self.mpv.get("duration")
                self.duration_s = float(dur) if isinstance(dur, (int, float)) and dur > 0 else 0.0
                idle = self.mpv.get("idle-active", False)
                if idle and since > GRACE_S:
                    if self._seen_time:
                        self._stop_locked()                  # it ended: the pane comes back
                        ended = True
                    else:
                        fail = "it would not play"
                elif self.state == "buffering":
                    if self._seen_time and not self.mpv.get("paused-for-cache", False):
                        self.state = "playing"
                    elif since > START_TIMEOUT_S:
                        fail = "it took too long to start"
        if fail:
            self._fail(fail)
        elif ended:
            self._log("cast", "ended")
            self.on_change()


# ---------------------------------------------------------------- the FCast receiver
class CastServer:
    """FCast senders on port 46899, announced on the home network as `_fcast._tcp` (avahi), only while the setting is on."""

    def __init__(self, settings: Any, player: CastPlayer, log: Callable[[str, str], None], name: Callable[[], str], version: str,
                 tool: Callable[[str], bool] = lambda t: shutil.which(t) is not None):
        self.settings = settings
        self.player = player
        self._log = log
        self._name = name
        self._version = version
        self._tool = tool
        self.listener: socket.socket | None = None
        self.mdns: subprocess.Popen | None = None
        self.conns: list[_Conn] = []
        self._lock = threading.Lock()
        self._last_sent = ""
        player.on_change = self.send_update
        player.on_error = self.error
        player.fcast_on = self.enabled
        player.senders = lambda: len(self.conns)

    def enabled(self) -> bool:
        return bool(self.settings.get("fcast"))

    def set(self, on: bool) -> None:
        """Casting from phones on or off (remembered), and the receiver started or stopped to match."""
        self.settings.update(fcast=on)
        self._log("settings", "casting from phones " + ("on" if on else "off"))
        self.apply()

    def apply(self) -> None:
        if self.enabled():
            self.start()
        else:
            self.stop()

    def start(self) -> None:
        with self._lock:
            if self.listener is not None:
                return
            try:
                s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                s.bind(("0.0.0.0", PORT))
                s.listen(4)
            except OSError as e:
                self._log("cast_error", f"could not open port {PORT} ({type(e).__name__})")
                return
            self.listener = s
        threading.Thread(target=self._accept, args=(s,), name="fcast-accept", daemon=True).start()
        self._announce()
        self._log("cast", f"casting from phones is on (FCast, port {PORT})")

    def stop(self) -> None:
        with self._lock:
            listener, self.listener = self.listener, None
            conns, self.conns = list(self.conns), []
        if listener is not None:
            try:
                listener.close()
            except OSError:
                pass
        for c in conns:
            c.close()
        if self.mdns is not None:
            self.mdns.terminate()
            self.mdns = None

    def _announce(self) -> None:
        if not self._tool("avahi-publish-service"):
            return
        try:
            self.mdns = subprocess.Popen(["avahi-publish-service", self._name(), SERVICE_TYPE, str(PORT)],
                                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except OSError as e:
            self._log("cast_error", "could not announce on the network (" + type(e).__name__ + ")")

    def _accept(self, s: socket.socket) -> None:
        while self.listener is s:
            try:
                sock, _addr = s.accept()
            except OSError:
                break
            with self._lock:
                full = len(self.conns) >= MAX_SENDERS
                c = None if full else _Conn(self, sock)
                if c is not None:
                    self.conns.append(c)
            if c is None:
                sock.close()
                continue
            threading.Thread(target=c.run, name="fcast-sender", daemon=True).start()

    def drop(self, c: "_Conn") -> None:
        with self._lock:
            if c in self.conns:
                self.conns.remove(c)

    def send_update(self) -> None:
        p = self.player
        body = playback_update(int(time.time() * 1000), state_number(p.state), p.position_s, p.duration_s, p.speed)
        key = body.split(",", 1)[1]
        if key == self._last_sent and p.state != "playing":
            return
        self._last_sent = key
        for c in list(self.conns):
            c.send(PLAYBACK_UPDATE, body)

    def error(self, why: str) -> None:
        for c in list(self.conns):
            c.send(PLAYBACK_ERROR, error_body(why))

    def json(self) -> dict[str, Any]:
        return {"on": self.enabled(), "listening": self.listener is not None, "announced": self.mdns is not None,
                "senders": len(self.conns)}

    def handle(self, c: "_Conn", opcode: int, body: str | None) -> None:
        p = self.player
        if opcode == VERSION_MSG:
            c.send(INITIAL, initial_body(self._name(), self._version))        # v3 and above exchange Initial after Version
        elif opcode == PING:
            c.send(PONG)
        elif opcode == PLAY:
            play, problem = parse_play(body)
            if play is None:
                c.send(PLAYBACK_ERROR, error_body(problem or "can't play that"))
            else:
                p.play(play, "fcast")
        elif opcode == PAUSE:
            p.pause()
        elif opcode == RESUME:
            p.resume()
        elif opcode == STOP:
            p.stop()
        elif opcode == SEEK:
            s = parse_seek(body)
            if s is not None:
                p.seek(s)
        elif opcode == SET_VOLUME:
            v = parse_volume(body)
            if v is not None:
                p.change_volume(v)
                c.send(VOLUME_UPDATE, volume_update(int(time.time() * 1000), v))
        elif opcode == SET_SPEED:
            s = parse_speed(body)
            if s is not None:
                p.change_speed(s)
        # Initial, Pong, playlists, events: nothing to do


class _Conn:
    def __init__(self, server: CastServer, sock: socket.socket):
        self.server = server
        self.sock = sock
        self._lock = threading.Lock()

    def send(self, opcode: int, body: str | None = None) -> None:
        try:
            with self._lock:
                self.sock.sendall(encode(opcode, body))
        except OSError:
            self.close()

    def close(self) -> None:
        try:
            self.sock.close()
        except OSError:
            pass
        self.server.drop(self)

    def run(self) -> None:
        try:
            self.sock.settimeout(IDLE_S)
            self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            self.send(VERSION_MSG, version_body())
            self.server._log("cast", "a sender connected")                     # never its address
            while True:
                packet = read_packet(self.sock.recv)
                if packet is None:
                    break
                self.server.handle(self, *packet)
        except (OSError, ValueError):
            pass                                        # a broken packet, a timeout, or the sender went away: just drop it
        finally:
            self.close()
