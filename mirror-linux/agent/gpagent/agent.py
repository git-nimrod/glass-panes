"""The agent's state and its watchdog: everything the control server reports and acts on.

The Android app watches its own browser engine. Here the browser (Chromium in cage) is a separate service, so the agent watches it
through the player's heartbeat: the page calls /alive every 30 s. No heartbeat = the page is not working, and the agent restarts the
kiosk service (the Linux version of the Android app restarting itself), with the same waits and limits as Recovery.kt.
"""
from __future__ import annotations

import json
import os
import shlex
import shutil
import signal
import subprocess
import threading
import time
from typing import Any, Callable

from . import APP, VERSION, ha, pageaddr, recovery, system
from .alive import AliveReport
from .audio import AudioPlayer
from .button import Button
from .cast import CastPlayer, CastServer
from .esphome import EspServer
from .events import Events
from .gestures import Gestures
from .hub_agent import HubSide
from .music import MusicPlayer
from .boot import BootTimeline, mono_ms
from .eventlog import EventLog
from .pairing import Pairing
from .paths import Paths
from .presence import Presence
from .settings import Settings
from .update import Updater
from .video import VideoPlayer, wayland_socket

QUIET_AFTER_S = 95              # three missed beats (the player beats every 30 s, player.js) = the page is not working

MEASURE_FRESH_MS = 3000         # one reading of memory, gpu and cpu is shared by the /status calls that come this close together
MEASURE_WAIT_S = 2.0            # how long a /status call waits for a reading another call is taking
LATE_TICK_MS = 15_000           # a watchdog round this late (it runs every 5 s) = the whole mirror was held up, not just the page

KIOSK_API = 1
# The kiosk API's required calls (custom_components/glass_panes/schema/kiosk_api.json). Optional ones are added in capabilities()
# only when this mirror really has what they need, so Home Assistant hides the rest.
REQUIRED = ["status", "reload", "log", "pair", "brightness"]

LIGHT_WAIT_MAX_S = 25           # the longest a waiting /light call is held
LIGHT_LOOK_S = 0.05             # how often a waiting /light call looks at the light (in memory, no file read)

RAMP_STEP_MS = 33               # the light rises in steps this far apart (about 30 a second) when someone walks up


def ramp_level(start: float, end: float, elapsed_ms: float, ms: float) -> float:
    """The light level part-way through a rise from start to end over ms. Same curve as the Android app (PresenceLight.rise).

    Even to the eye, not to the meter (Dec 11, 2026: "screen fade-in doesn't work" on a Mirror 1.1). The old ease-out reached half the
    light in a fifth of the time, and the eye sees half the light as most of the way there, so a 1 s fade looked like the screen
    snapping on. Now the rise is eased in and out along perceived lightness (about the cube root of the light), then turned back
    into light: half time is an eighth of the light, which looks half way."""
    if ms <= 0 or elapsed_ms >= ms:
        return end
    if elapsed_ms <= 0:
        return start
    t = elapsed_ms / ms
    e = t * t * (3 - 2 * t)                                        # smoothstep: gentle start and end
    a, b = (max(0.0, start) / 100) ** (1 / 3), (max(0.0, end) / 100) ** (1 / 3)
    return 100 * (a + (b - a) * e) ** 3


def snaps_on(rise: bool, ms: int, start: int | None, target: int) -> bool:
    """Someone walked up to a DARK screen with Fade in set: the light goes straight to the level asked for and the player fades the pane
    in from 0 to 100 % over the fade time instead (Discord, Dec 16, 2026: ramping the backlight up from 0 looked wrong on a Mirror 1.1).
    From a lit away level the pane is already showing, so the light still rises (ramp_level). Same rule as PresenceLight.snaps (Android)."""
    return rise and ms > 0 and start == 0 and target > 0


def has_tool(name: str) -> bool:
    return shutil.which(name) is not None


def camera_device() -> str:
    return os.environ.get("GP_CAMERA", "/dev/video10")


def default_restart() -> None:
    """Restart the browser: stop cage, and systemd starts gp-kiosk.service again (Restart=always). Runs as the same user, so it
    needs no extra rights. Set GP_RESTART_CMD to use something else."""
    cmd = os.environ.get("GP_RESTART_CMD")
    if cmd:
        subprocess.run(shlex.split(cmd), check=False, timeout=10)
        return
    pids = [int(p) for p in subprocess.run(["pgrep", "-x", "cage"], check=False, timeout=10, capture_output=True, text=True).stdout.split()]
    for pid in pids:
        _signal_cage(pid, signal.SIGTERM)
    if pids:            # a cage that hangs with its page may never act on a polite stop: after a while, take it down
        threading.Thread(target=_make_sure, args=(pids,), name="kiosk-stop", daemon=True).start()


STOP_WAIT_S = 8         # how long cage gets to close by itself


def _is_cage(pid: int) -> bool:
    try:
        with open(f"/proc/{pid}/stat") as f:
            stat = f.read()
        return "(cage)" in stat and stat.rpartition(")")[2].split()[0] != "Z"      # gone, or a dead entry nobody collected yet
    except (OSError, IndexError):
        return False


def _signal_cage(pid: int, sig: int) -> None:
    if _is_cage(pid):
        try:
            os.kill(pid, sig)
        except OSError:
            pass


def _make_sure(pids: list[int], wait_s: float = STOP_WAIT_S) -> None:
    until = time.monotonic() + wait_s
    while time.monotonic() < until:
        if not any(_is_cage(p) for p in pids):
            return
        time.sleep(0.25)
    for pid in pids:
        _signal_cage(pid, signal.SIGKILL)


PNG_MAGIC = bytes([0x89]) + b"PNG"         # how every PNG file starts


class Agent(HubSide):
    def __init__(self, paths: Paths, now: Callable[[], int] = mono_ms, restart: Callable[[], None] = default_restart,
                 address: Callable[[], str] = system.local_address, tool: Callable[[str], bool] = has_tool,
                 camera: Callable[[], bool] = lambda: os.path.exists(camera_device()),
                 probe: Callable[[str], str | None] | None = None):
        self.paths = paths
        self.now = now
        self._restart_browser = restart
        self._address = address
        self._tool = tool
        self._camera = camera
        self.settings = Settings(paths.settings)
        self.log_book = EventLog(paths.diary)
        self.pairing = Pairing()
        self.boot = BootTimeline(now)
        self.backlight = system.Backlight(paths)
        self._shown: int | None = None          # the level last put on the screen (None = not yet), for the walk-up rise
        self._ramp_gen = 0                       # a newer change of light stops a rise that is still going
        self.lit_count = 0                       # walk-ups that snapped the light on from dark (/light `lit`), for the player's pane fade
        self.ramp_thread: threading.Thread | None = None
        self._light_lock = threading.Lock()      # a rise step and a change of light never write over each other
        self.boot_id = self._next_boot_id()
        self.lock = threading.Lock()
        self.last_alive_ms = 0
        self.page_started_ms = 0          # when Chromium last asked for /start with a page set
        self.shown_pane = ""
        self.restarts = 0                 # kiosk restarts by the watchdog or /reload this run
        self.stall_attempt = 0
        self.last_restart_ms = 0
        self.browser_seen_ms = 0          # when the browser last asked this agent for a screen (/start, /boot/state)
        self._last_tick_ms = 0
        self._late: tuple[int, int] = (0, 0)      # the last late watchdog round: (when, how many ms late)
        self._measured: dict[str, Any] | None = None
        self._measured_ms = 0
        self._measure_lock = threading.Lock()
        self._facts: Callable[[], list[str]] = lambda: system.freeze_facts(paths)
        self.next_try_ms = 0
        self.last_reload_ms = now()
        # Can Chromium reach Home Assistant at the saved address? Asked (probe: load the player page once) only while the page is
        # not showing. None = not asked / not known. __main__ passes pageaddr.probe; tests pass a fake, or none to skip it.
        self._probe = probe
        self.reach_ok: bool | None = None
        self.cant_reach_since_ms = 0
        self.next_probe_ms = 0
        self.presence = Presence(self.settings, now, self.page_origin, log=self.log)
        self.presence.on_change = self._someone_there
        self.gestures = Gestures(self.settings, now, log=self.log)
        self.presence.gestures = self.gestures
        self.gestures.setup.on_running = self.camera_rate_changed     # a setup wants every frame while it runs
        self.audio = AudioPlayer(self.settings, self.log)
        self.video = VideoPlayer(self.settings, self.log, on_playing=self._video_playing)
        self.cast = CastPlayer(self.log, before_play=self._before_cast)
        self.cast_server = CastServer(self.settings, self.cast, self.log, self.display_name, VERSION)
        self.alive_report = AliveReport(self, ha.post_webhook)
        self.button = Button(self, paths.button_socket)
        self.updater = Updater(paths.app_dir, paths.release_key, VERSION, self.log, self.restart_everything)
        self.esp = EspServer(self)
        self.music = MusicPlayer(self.settings, paths.state_dir, paths.sendspin, self.log, now)
        self._hub_init()                         # the hub (hub.py): this mirror without Home Assistant; None when its files are not installed
        self.events = Events(self.event_marks)
        self.log("started", f"{APP} {VERSION}")

    def capabilities(self) -> list[str]:
        caps = list(REQUIRED) + ["recovery", "boot_screen", "page_address", "pair_again", "key_header", "events"]
        if self.backlight.available():
            caps.append("screen")
            caps.append("pane_fade")                # /light: the player hides the pane while dark and fades it in when lit
        if self._camera() and (self._tool("ffmpeg") or _has_opencv()):
            caps.append("presence")
            if self.backlight.available():
                caps.append("presence_screen")      # the screen can follow presence on the mirror itself (?screen=1 on /presence/tune)
            caps.append("presence_external")        # Home Assistant's own presence sensor counts too (a room too dark for the camera)
            caps.append("swipes")                   # swipe between panes, from the same camera numbers (gestures.py)
            caps.append("gesture_tuning")           # arm/hand swipes on or off, sensitivity, how the camera is turned (/gesture/tune)
            caps.append("gesture_setup")            # one sweep at a time, led by Home Assistant's setup screen (gesture_setup.py)
        if self.button.available():
            caps.append("button")                   # the bottom button's actions (/button) and its Gesture events
        if self._tool("mpv"):
            caps.append("audio")
            caps.append("cast")                     # a video, song or picture full screen (/cast/play), and FCast from phones
        if self._tool("arecord"):
            caps.append("mic_test")
        if self._tool("bluetoothctl"):
            caps.append("bluetooth_test")
        if self.video.available():
            caps.append("video")
        if self._tool("wlr-randr"):
            caps.append("rotation")                 # turn the kiosk's picture (/rotation/<value>), as the Android app
        if self._tool("grim"):
            caps.append("screen_capture")           # a picture of the screen (grim on the kiosk's Wayland screen), never the camera
        if self.updater.can_install():
            caps.append("app_update")
        if self.music.available():
            caps.append("music_player")             # Music Assistant's own speaker protocol, Sendspin (music.py)
        caps += self.esp.capabilities()
        return caps

    # /rotation/<value>: the Android app's names -> wlr-randr transforms. "portrait" is the panel turned to stand up (the kiosk's 90).
    ROTATIONS = {"auto": "90", "portrait": "90", "portrait_reverse": "270", "landscape": "normal", "landscape_reverse": "180"}

    def set_rotation(self, value: str) -> tuple[bool, str]:
        """Turn the kiosk's picture now and keep it for the next start (kiosk-session.sh reads the file). Returns (ok, error)."""
        transform = self.ROTATIONS.get(value)
        if transform is None:
            return False, "use auto, portrait, portrait_reverse, landscape or landscape_reverse"
        was_wide = self.orientation().startswith("landscape")
        try:
            (self.paths.state_dir / "transform").write_text(transform + "\n", encoding="utf-8")
        except OSError as e:
            return False, "could not save it (" + type(e).__name__ + ")"
        screen = wayland_socket()
        output = os.environ.get("GP_OUTPUT", "LVDS-1")
        turned = False
        if screen is not None and self._tool("wlr-randr"):
            env = dict(os.environ, XDG_RUNTIME_DIR=screen[0], WAYLAND_DISPLAY=screen[1])
            done = subprocess.run(["wlr-randr", "--output", output, "--transform", transform], env=env, capture_output=True, timeout=10, check=False)
            turned = done.returncode == 0
        self.log("settings", "rotation " + value)
        if not turned:
            # No way onto cage's screen from here: gp-agent.service before ProtectHome=read-only hides /run/user, where its socket
            # is. Start the kiosk again instead, so kiosk-session.sh turns it from the file saved above (a few seconds of black).
            self.restart_browser("rotation " + value + " applied by starting the kiosk again")
        elif was_wide != value.startswith("landscape"):
            # Turned between tall and wide: cage turns the screen, but Chromium keeps the window size it started with, so the page
            # would stay cropped to the middle. Starting the kiosk again gives it a window the new shape (a few seconds of black).
            # Flipping upside down keeps the shape and needs none of this.
            self.restart_browser("rotation " + value + ": the kiosk starts again for the new screen shape")
        return True, ""

    def orientation(self) -> str:
        """Which way up the picture is, worked out as kiosk-session.sh does it: the transform Home Assistant chose wins, then
        GP_TRANSFORM in /etc/default/glass-panes-kiosk, then the kiosk's own 90 (portrait). For /status."""
        transform = ""
        try:
            transform = (self.paths.state_dir / "transform").read_text(encoding="utf-8").strip()
        except OSError:
            pass
        if not transform:
            try:
                for line in self.paths.kiosk_defaults.read_text(encoding="utf-8").splitlines():
                    name, _, value = line.strip().partition("=")
                    if name == "GP_TRANSFORM":
                        transform = value.strip().strip("\"'")
            except OSError:
                pass
        names = {"90": "portrait", "270": "portrait_reverse", "normal": "landscape", "0": "landscape", "180": "landscape_reverse"}
        return names.get(transform, "portrait")

    def camera_rate_changed(self) -> None:
        """Swipes went on or off: the ffmpeg camera reader picks its frame rate when it starts, so it starts again (OpenCV needs nothing)."""
        src = self.presence.source
        if src is not None and src.name == "ffmpeg":
            src.restart()

    def capture_screen(self, scale: float) -> tuple[bytes | None, str]:
        """A PNG of what the kiosk shows right now, from grim on cage's Wayland screen. Never the camera; nothing is kept."""
        screen = wayland_socket()
        if screen is None:
            return None, "the kiosk's screen isn't running"
        env = dict(os.environ, XDG_RUNTIME_DIR=screen[0], WAYLAND_DISPLAY=screen[1])
        try:
            out = subprocess.run(["grim", "-s", f"{scale:.2f}", "-t", "png", "-"], env=env, capture_output=True, timeout=15)
        except (OSError, subprocess.TimeoutExpired) as e:
            return None, "grim failed: " + type(e).__name__
        if out.returncode != 0 or not out.stdout.startswith(PNG_MAGIC):
            return None, "grim failed (code " + str(out.returncode) + ")"
        self.log("screen_capture", f"{len(out.stdout)} bytes")
        return out.stdout, ""

    def display_name(self) -> str:
        """"Lemon Glass Panes <display>" from the page address (?display=), else "Lemon Glass Panes mirror": what phones list when casting."""
        d = ha.display_of(self.settings.get("url") or "") or ""
        d = "".join(c for c in d.replace("_", " ") if c.isalnum() or c in " -").strip()
        return ("Lemon Glass Panes " + (d or "mirror"))[:60]

    def _before_cast(self) -> None:
        """Something is cast: the speaker and a native video stop first (one sound card, one video decoder)."""
        self.audio.stop()
        self.video.stop()

    def _video_playing(self, playing: bool) -> None:
        self.presence.slow = playing             # look at the camera less often while a video plays, like the Android app

    def restart_everything(self) -> None:
        """After an update: restart the browser (its start script may have changed), then end this process so systemd starts the
        new agent (Restart=always)."""
        self.restart_browser("update installed")
        os._exit(0)

    def screen_on(self) -> bool:
        return bool(self.settings.get("screen_on"))

    def set_screen(self, on: bool) -> None:
        """Off = the light at 0 while the network, the agent and the page keep running (the board has no deeper panel sleep yet)."""
        self.settings.update(screen_on=on)
        self.apply_light()
        self.log("screen", "on" if on else "off")

    # ---- small helpers ----
    def log(self, kind: str, detail: str = "") -> None:
        self.log_book.add(self.boot_id, (self.now() - self.boot.started_ms) // 1000, int(time.time() * 1000), kind, detail)

    def _next_boot_id(self) -> int:
        try:
            n = int(self.paths.boot_counter.read_text().strip()) + 1
        except (OSError, ValueError):
            n = self.log_book.last_boot() + 1
        try:
            self.paths.boot_counter.parent.mkdir(parents=True, exist_ok=True)
            self.paths.boot_counter.write_text(str(n))
        except OSError:
            pass
        return n

    def paired(self) -> bool:
        return bool(self.settings.get("url"))

    def pairing_open(self) -> bool:
        """The pairing screen is up: nothing paired yet, or `pairing` set on the mirror to pair it again (the Android app's rule,
        MainActivity: url empty or pairing). Without the second half, `glass-panes set pairing on` let /pair in but kept showing the
        old Home Assistant's page, so a mirror whose Home Assistant was lost could never show a code again (Discord, Dec 13)."""
        return not self.paired() or bool(self.settings.get("pairing"))

    def page_origin(self) -> str:
        """scheme://host:port of the saved page address ('' when none). Only this origin may call us from a browser."""
        return ha.origin_of(self.settings.get("url") or "")

    def start_url(self) -> str | None:
        """Where Chromium should go: the player with the login after '#t=' (the page reads it once and strips it). None = not paired."""
        url, token = self.settings.get("url"), self.settings.get("token")
        if not url:
            return None
        with self.lock:
            self.page_started_ms = self.now()
        return f"{url}#t={token}" if token else url

    def cant_reach_s(self) -> int:
        """Seconds the saved Home Assistant address has failed to answer (0 while the page shows, or nothing has failed)."""
        if self.page_ok():
            self.cant_reach_since_ms, self.reach_ok = 0, None
            return 0
        since = self.cant_reach_since_ms
        return 0 if since == 0 else (self.now() - since) // 1000

    def page_address_json(self) -> dict[str, Any]:
        return {"origin": pageaddr.origin(self.settings.get("url")), "cant_reach_s": self.cant_reach_s()}

    def check_reach(self, now: int) -> None:
        """While the page is not showing, ask every 15 s whether Home Assistant answers at the saved address, so the start-up screen
        can say so (instead of Chromium's error page) and Home Assistant can see for how long (page_address in /status)."""
        if self._probe is None or not self.paired() or self.pairing_open() or self.page_ok() or now < self.next_probe_ms:
            return
        if self.boot.seconds_to("network") < 0:
            return                                 # no network yet: that is the slow step, not Home Assistant
        self.next_probe_ms = now + 15_000
        failed = self._probe(self.settings.get("url") or "")
        if failed is None:
            self.reach_ok, self.cant_reach_since_ms = True, 0
            return
        if self.reach_ok is not False:
            self.log("cant_reach", pageaddr.host_port(self.settings.get("url")) + ": " + failed)
        self.reach_ok = False
        if self.cant_reach_since_ms == 0:
            self.cant_reach_since_ms = now

    def move_page(self, new_origin: str) -> tuple[int, dict[str, Any]]:
        """GET /page/address?origin=: Home Assistant's new address. Taken only while the page is not showing, and only after loading
        the page from it worked. Answers (HTTP status, JSON)."""
        if self.page_ok():
            return 409, {"ok": False, "error": "the page loads at its address now: nothing to move"}
        saved = self.settings.get("url") or ""
        nxt, problem = pageaddr.with_origin(saved, new_origin)
        if nxt is None:
            return 400, {"ok": False, "error": problem}
        tried = pageaddr.host_port(nxt)
        failed = (self._probe or pageaddr.probe)(nxt)
        if failed is not None:
            self.log("page_address", f"not moved to {tried}: {failed}")
            return 409, {"ok": False, "error": f"the mirror could not load the page from {tried}: {failed}"}
        self.settings.update(url=nxt)
        self.reach_ok, self.cant_reach_since_ms = None, 0
        self.write_browser_policy()                 # Chromium may now open the new address (and only it)
        self.log("page_address", f"moved from {pageaddr.host_port(saved)} to {tried} (asked for by Home Assistant)")
        self.restart_browser("Home Assistant moved to " + tried)
        return 200, {"ok": True, "origin": pageaddr.origin(nxt), "note": "the kiosk restarts on the new address"}

    def pair_again(self) -> None:
        """GET /pair/open: show a new pairing code, as `glass-panes set pairing on` does. The code still pairs it."""
        self.settings.update(pairing=True)
        self.log("pairing_again", "asked for by Home Assistant")
        self.restart_browser("pairing again: show the code")

    def boot_screen_json(self) -> dict[str, Any]:
        return {"logo": bool(self.settings.get("boot_logo"))}

    def boot_state(self) -> dict[str, Any]:
        """What the start-up screen (bootpage.py) shows now, and `go`: the player's address once the network is up (the page then
        moves on). Only for the page on the mirror itself: `go` carries the display's login."""
        self.browser_seen_ms = self.now()
        b = self.boot
        # Home Assistant did not answer at the saved address: stay here and say so, rather than send Chromium to its error page
        cant = self.reach_ok is False
        go = self.start_url() if not self.pairing_open() and b.seconds_to("network") >= 0 and not cant else None
        s = self.cant_reach_s() if cant else 0
        line = pageaddr.cant_reach_line(pageaddr.host_port(self.settings.get("url")), s) if s >= pageaddr.CANT_REACH_AFTER_S else ""
        slow = b.stuck() or bool(line)
        return {"ok": True, "logo": bool(self.settings.get("boot_logo")), "percent": b.percent(), "slow": slow,
                "line": line or (b.problem_line() if slow else ""), "go": go}

    def write_browser_policy(self) -> None:
        """Chromium may open only the agent's own pages and the paired Home Assistant (the Android app's Origins.kt rule: the browser
        engine gets no more security fixes there; here it does, but a kiosk still has no business anywhere else). Autoplay is allowed
        for the same two. Chromium reads this when it starts, and pairing restarts it."""
        allowed = ["http://127.0.0.1:8099"] + ([self.page_origin()] if self.page_origin() else [])
        # The player (on Home Assistant's address) calls this agent on 127.0.0.1, and Home Assistant itself is on the home network.
        # Chromium's Local Network Access rules block that unless allowed: allow it for these two only. The rules were renamed over
        # time, so every name is written (Chromium ignores names it doesn't know): the old Private Network Access one, the first Local
        # Network Access one, and the current split into local network and loopback (public issue #51: an HTTPS Home Assistant was
        # blocked until the last two were set). The agent also answers the matching preflight (server.py do_OPTIONS).
        policy = {"URLBlocklist": ["*"], "URLAllowlist": allowed, "AutoplayAllowlist": allowed,
                  "InsecurePrivateNetworkRequestsAllowedForUrls": allowed, "LocalNetworkAccessAllowedForUrls": allowed,
                  "LocalNetworkAllowedForUrls": allowed, "LoopbackNetworkAllowedForUrls": allowed,
                  "DefaultNotificationsSetting": 2, "PasswordManagerEnabled": False, "TranslateEnabled": False}
        try:
            self.paths.browser_policy.parent.mkdir(parents=True, exist_ok=True)
            self.paths.browser_policy.write_text(json.dumps(policy, indent=1), encoding="utf-8")
        except OSError as e:
            self.log("policy_write_failed", type(e).__name__)

    def status_version(self) -> str:
        return VERSION

    def address_now(self) -> str:
        return self._address()

    def seconds_since(self, ms: int) -> int:
        return -1 if ms == 0 else (self.now() - ms) // 1000

    def page_ok(self) -> bool:
        return self.last_alive_ms > 0 and self.seconds_since(self.last_alive_ms) <= QUIET_AFTER_S

    # ---- things the server asks for ----
    def alive(self, pane: str | None, want: str | None) -> None:
        with self.lock:
            self.last_alive_ms = self.now()
            self.stall_attempt = 0
        if self.boot.reach("page"):
            self.log("page_alive", "first heartbeat from the player")
        if pane is not None:
            self.boot.pane_tracked = True
            if pane != self.shown_pane:
                self.shown_pane = pane
                self.log("pane", f"showing={pane} selected={want or ''}")
            if pane and pane == want and self.boot.reach("pane"):
                self.log("fully_booted", f"{self.boot.seconds_to_ready()} s after the agent started")

    def restart_browser(self, why: str) -> None:
        with self.lock:
            self.restarts += 1
            self.last_restart_ms = self.now()
            self.page_started_ms = 0
            self.last_alive_ms = 0
        self.log("kiosk_restart", why)
        try:
            self._restart_browser()
        except Exception as e:            # noqa: BLE001 - a failed restart is logged, never fatal
            self.log("kiosk_restart_failed", type(e).__name__)

    def set_brightness(self, value: str) -> tuple[bool, int | str]:
        if value == "default":
            pct, saved = int(self.settings.get("default_brightness")), -1
        else:
            try:
                pct = int(value)
            except ValueError:
                return False, "use 0-100 or default"
            if not 0 <= pct <= 100:
                return False, "use 0-100 or default"
            saved = pct
        self.settings.update(brightness=saved)     # the level asked for; while the screen is off or nobody is there it waits
        if not self.apply_light():
            return False, "the screen light could not be changed (check the installer's backlight rule)"
        return True, saved

    # ---- the light: the level asked for (Home Assistant's brightness) vs the level shown right now ----
    def set_level(self) -> int:
        saved = int(self.settings.get("brightness"))
        return saved if saved >= 0 else int(self.settings.get("default_brightness"))

    def dimmed_for_nobody(self) -> bool:
        """True while the screen follows presence and the camera is working and sees nobody. A camera that is off, missing or
        broken never darkens the screen: it falls back to the level asked for."""
        p = self.presence
        return bool(self.settings.get("presence_screen")) and p.enabled() and p.state == "running" and p._told is False

    def light_now(self) -> int:
        if not self.screen_on():
            return 0
        if self.dimmed_for_nobody():
            return min(self.set_level(), int(self.settings.get("away_brightness")))
        return self.set_level()

    def apply_light(self, rise: bool = False) -> bool:
        """Put the right level on the screen. rise=True (someone just walked up): go up gently over presence_fade_ms (Home Assistant's
        Fade in setting, sent as /presence/tune?fade=) instead of at once; from a dark screen the light goes on at once and the player
        fades the pane in (snaps_on, /light). Anything else changes the light at once."""
        with self._light_lock:
            target = self.light_now()
            self._ramp_gen += 1
            start, ms = self._shown, int(self.settings.get("presence_fade_ms"))
            if snaps_on(rise, ms, start, target):
                self.lit_count += 1               # the player sees the light come on (/light) and fades the pane in over ms
                self._shown = target
                return self.backlight.set_percent(target)
            if rise and ms > 0 and start is not None and target > start and self.backlight.available():
                gen = self._ramp_gen
                self.ramp_thread = threading.Thread(target=self._rise, args=(gen, start, target, ms), name="gp-light-rise", daemon=True)
                self.ramp_thread.start()
                return True
            self._shown = target
            return self.backlight.set_percent(target)

    def light_json(self, wait_s: float = 0, dark: bool | None = None, lit: int | None = None) -> dict[str, Any]:
        """/light (capability pane_fade), asked by the player on the mirror: whether the screen is dark now, the fade time, and how many
        walk-ups lit it from dark. While dark the player keeps the pane hidden; when the light comes back it fades the pane in over
        fade_ms, so the pane rises out of the glass with the backlight already at its level. A waiting call (wait=S, up to 25, with the
        dark and lit it last got) answers as soon as either differs, else when the wait is over: about one call per 25 s while
        nothing changes, and a walk-up is heard within LIGHT_LOOK_S."""
        end = time.monotonic() + max(0.0, min(LIGHT_WAIT_MAX_S, wait_s))
        while True:
            now = {"ok": True, "dark": self.light_now() == 0, "fade_ms": int(self.settings.get("presence_fade_ms")), "lit": self.lit_count}
            if dark is None or now["dark"] != dark or (lit is not None and now["lit"] != lit) or time.monotonic() >= end:
                return now
            time.sleep(LIGHT_LOOK_S)

    def _rise(self, gen: int, start: int, target: int, ms: int) -> None:
        began = time.monotonic()
        while True:
            with self._light_lock:
                if gen != self._ramp_gen:
                    return                               # a newer change of light took over
                elapsed = (time.monotonic() - began) * 1000
                self.backlight.set_percent(ramp_level(start, target, elapsed, ms))
                if elapsed >= ms:
                    self._shown = target
                    return
            time.sleep(RAMP_STEP_MS / 1000)

    def _someone_there(self, present: bool) -> None:
        if not self.settings.get("presence_screen"):
            return
        self.apply_light(rise=present)
        self.log("presence_screen", "someone there: light up" if present else "nobody: dim")

    def recovery_json(self) -> dict[str, int]:
        g = self.settings.get
        return {"load_timeout_s": g("load_timeout_s"), "restart_after_min": g("restart_after_min"),
                "reload_hours": g("reload_hours"), "alive_report_s": g("alive_report_s")}

    def event_marks(self) -> dict[str, Any]:
        """What GET /events watches (events.py): values already in memory, compared four times a second while someone waits. The
        two players are asked what they are really doing only while they play (a track that ended must show)."""
        for player in (self.audio, self.cast):
            if player.state in ("buffering", "playing"):
                player.refresh()
        a, c, g = self.audio, self.cast, self.gestures
        return {
            "presence": (self.presence.present, self.presence.state),
            "audio": (a.state, a.volume, a.title, a.artist, a.error),
            "screen": (c.state, c.kind, c.title, c.error, self.screen_on()),
            "page": (self.page_ok(), self.shown_pane),
            "sign": (self.esp.sign(), g.swipes, g.last, repr(g.setup.screen()), self.hub_code_on_screen()),
        }

    def measured(self) -> dict[str, Any]:
        """Memory, gpu and cpu for /status. Reading them walks every process and adds up the browser's memory, which costs far more than
        the rest of /status together, and Home Assistant can ask many times at once. So one call reads and the others share it.
        A reading that gets stuck on a hung browser holds up nobody else: they get the last one."""
        fresh = lambda: self._measured is not None and 0 <= self.now() - self._measured_ms < MEASURE_FRESH_MS      # noqa: E731
        if fresh():
            return self._measured
        if not self._measure_lock.acquire(timeout=MEASURE_WAIT_S):
            return self._measured or self._measure([])
        try:
            if not fresh():
                self._measured = self._measure(system.processes(self.paths))
                self._measured_ms = self.now()
            return self._measured
        finally:
            self._measure_lock.release()

    def _measure(self, procs: system.Procs) -> dict[str, Any]:
        return {"memory": system.memory(self.paths, system.own_pss_kb(self.paths), presence_enabled=self.presence.enabled(), procs=procs),
                "gpu": system.browser_gpu(self.paths, procs), "cpu": system.cpu(self.paths, os.getpid(), procs)}

    def status(self) -> dict[str, Any]:
        now = self.now()
        measured = self.measured()
        return {
            "ok": True, "app": APP, "version": VERSION,
            "platform": "linux", "board": system.board(self.paths), "kiosk_api": KIOSK_API, "capabilities": self.capabilities(),
            "paired": self.paired(),
            "hub": self.hub_mode() if self.hub is not None else None,     # new | standalone | home_assistant (hub_agent.py)
            "page_ok": self.page_ok(),
            "page_address": self.page_address_json(),
            "seconds_since_page_load": self.seconds_since(self.page_started_ms),
            "seconds_since_heartbeat": self.seconds_since(self.last_alive_ms),
            "engine_restarts": self.restarts,
            "blocked_loads": 0,
            "brightness": int(self.settings.get("brightness")),        # the level asked for (-1 = default)
            "brightness_now": self.light_now() if self.backlight.available() else -1,   # what the screen shows right now
            "orientation": self.orientation(),
            "video": self.video.refresh() if self.video.available() else "unsupported",
            "update": self.updater.json(),
            "button": self.button.json(),
            "esphome": self.esp.json(),
            "music": self.music.json() if self.music.available() else None,
            "screen": {"on": self.screen_on(), "off_ready": self.backlight.available(),
                       "follows_presence": bool(self.settings.get("presence_screen")), "dimmed": self.dimmed_for_nobody()},
            "pane": self.shown_pane,
            "boot": self.boot.json(self.boot_id),
            "boot_screen": self.boot_screen_json(),
            "recovery": self.recovery_json(),
            "alive_report": self.alive_report.last,
            "presence": self.presence.json(),
            "audio": self.audio.json() if self._tool("mpv") else {"state": "idle", "volume": self.audio.volume},
            "cast": self.cast.json() if self._tool("mpv") else None,
            "gesture": self.gestures.json(),
            "memory": {**measured["memory"], "presence_enabled": self.presence.enabled()},
            "gpu": measured["gpu"],                                 # how the browser draws (for measuring; see docs)
            "cpu": measured["cpu"],                                 # CPU seconds so far: agent, browser, presence camera
            "network_watch": system.network_watch(self.paths),      # None = no watchdog on this install (run the installer again)
            "uptime_s": (now - self.boot.started_ms) // 1000,
        }

    # ---- the watchdog: called every few seconds ----
    def tick(self) -> None:
        now = self.now()
        if self._last_tick_ms and now - self._last_tick_ms > LATE_TICK_MS:
            self._late = (now, now - self._last_tick_ms)
        self._last_tick_ms = now
        try:
            self.alive_report.maybe_send()
        except Exception as e:                # noqa: BLE001
            self.log("alive_error", type(e).__name__)
        self.music.tick()                     # the Music Assistant player runs whether or not a page is paired
        if (now - self.boot.started_ms) > 120_000:
            self.updater.mark_good()          # this version has run for two minutes: it is no longer on trial
        if self.boot.seconds_to("network") < 0 and self._address():
            self.boot.reach("network")
            self.log("network_up")
        self.check_reach(now)
        if self.pairing_open() or now < self.next_try_ms:
            return                            # the pairing screen sends no heartbeat: nothing to watch
        timeout = int(self.settings.get("load_timeout_s"))
        with self.lock:
            started, alive = self.page_started_ms, self.last_alive_ms
        # 1. a page that was asked for but never sent a heartbeat
        if recovery.load_stalled(started, alive, now, timeout):
            self._retry(now, f"no heartbeat {timeout} s after the page was asked for")
            return
        # 2. a page that was working and went quiet (frozen or crashed tab)
        if alive and (now - alive) // 1000 > QUIET_AFTER_S:
            self._retry(now, f"heartbeat stopped {(now - alive) // 1000} s ago")
            return
        # 3. a restarted browser that never asked for its first screen: it hangs before it can say anything, so 1 and 2 never see it
        if self.last_restart_ms and self.browser_seen_ms < self.last_restart_ms and now - self.last_restart_ms > timeout * 1000:
            self._retry(now, f"the browser did not open its start page {timeout} s after a restart")
            return
        # 4. the start as a whole is stuck too long
        stuck_for = self.boot.waited_s() if self.boot.stuck() else 0
        if recovery.should_restart(stuck_for, int(self.settings.get("restart_after_min")), self.last_restart_ms, now):
            self.restart_browser(f"start stuck at '{(self.boot.waiting_for() or ('?',))[0]}' for {stuck_for} s")
            return
        # 5. the optional reload timer
        hours = int(self.settings.get("reload_hours"))
        if hours > 0 and now - self.last_reload_ms > hours * 3_600_000:
            self.last_reload_ms = now
            self.restart_browser(f"timed reload every {hours} h")

    def _retry(self, now: int, why: str) -> None:
        wait = recovery.wait_ms(self.stall_attempt)
        self.stall_attempt += 1
        self.next_try_ms = now + wait
        if self.stall_attempt == 1:       # the first time only: a night of retries must not push the reason out of the diary
            self._log_facts(now)
        self.restart_browser(f"{why}; next check in {wait // 1000} s")

    def _log_facts(self, now: int) -> None:
        """Why did the page stop? Two diary lines about the mirror, written before the restart wipes the evidence."""
        try:
            facts = self._facts()
        except Exception as e:                # noqa: BLE001 - never in the way of the restart itself
            self.log("kiosk_facts", type(e).__name__)
            return
        at, late = self._late
        if at and now - at < 180_000:
            facts[0] += f"; this watchdog ran {late // 1000 - 5} s late {(now - at) // 1000} s ago"
        for line in facts:
            self.log("kiosk_facts", line)


def _has_opencv() -> bool:
    try:
        import cv2  # noqa: F401
        return True
    except ImportError:
        return False
