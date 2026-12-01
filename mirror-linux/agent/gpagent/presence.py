"""Presence from the mirror's camera, ported from the Android app's Presence.kt. Changes in light only: no faces, no recognition.

NOTHING LEAVES THE MIRROR EXCEPT A FEW NUMBERS. Each look squashes the camera picture into a 16 x 12 grid of brightness, compares it
with the previous grid, and throws both away. No picture is ever kept, written to disk or sent (Glass Panes' hard rule).

Where the pictures come from (LemonadeMirror's "camera hub" shares /dev/video10 between programs, 1920x1080 UYVY at 30 fps):
- OpenCV (python3-opencv) when it is installed: grab() every frame (cheap, about 1% of a core) so nothing goes stale, and only turn
  a frame into pixels at look time (by default 2 a second).
- otherwise ffmpeg, asked to hand over only tiny 16 x 12 grey pictures at the look rate.
Both are untested on a real mirror (plan spike S5: measure the CPU cost).

Since Nov 29, 2026 (parity with the Android app) the camera hands over a 32 x 24 grid: swipes between panes (gestures.py) look at
every frame, about 15 a second while they are on, and presence averages it to 16 x 12 at its own look rate. A dim room lowers the
bar with the picture's brightness (needing two changed looks in a row), and Home Assistant's own presence sensor can count too
(/presence/external), as on the Android mirror.

Results go to Home Assistant through the presence webhook whenever "someone there" flips, plus a heartbeat, in exactly the Android
app's JSON, so the same automations work for both mirrors.
"""
from __future__ import annotations

import json
import os
import shutil
import subprocess
import threading
import urllib.error
import urllib.request
from typing import Any, Callable

GRID_W, GRID_H = 16, 12
CELLS = GRID_W * GRID_H
FINE_W, FINE_H = 32, 24       # what the camera hands over: the swipe grid (gestures.py); presence averages it 2 x 2 into 16 x 12
FINE_CELLS = FINE_W * FINE_H
MOVED_SHARE = 0.03            # this share of squares changing = someone moved (Presence.kt)
STALL_MS = 30_000             # no picture for this long while running = the camera went quiet
EXTERNAL_MS = 15 * 60_000     # Home Assistant's own presence sensor counts for this long unless it says so again (Presence.kt)
SWIPE_FRAME_MS = 66           # while swipes are on, a frame about 15 times a second (the Android app's camera rate)

# /presence/tune names -> (setting name, low, high). Same ranges as the Android app.
TUNE = {
    "scans": ("scans_per_min", 1, 240),
    "vscans": ("video_scans_per_min", 1, 240),
    "hold": ("presence_hold_s", 5, 600),
    "thr": ("motion_thr", 2, 60),
    "fps": ("preview_fps", 0, 30),
    "report": ("report_interval_s", 10, 3600),
    "screen": ("presence_screen", 0, 1),          # Linux only: the screen follows presence on the mirror itself
    "away": ("away_brightness", 0, 100),
    "fade": ("presence_fade_ms", 0, 3000),       # how long the light takes to rise when someone walks up (0 = at once)
    "swipes": ("swipes", 0, 1),                  # swipe between panes (gestures.py), as the Android app
    "rot": ("gesture_rot", 0, 270),              # Linux: how the camera picture is turned (0, 90, 180, 270), for swipe directions
    "mirrored": ("gesture_mirror", 0, 1),        # Linux: 1 = the camera picture already looks like a mirror
}
TUNE_ERROR = ("hold 5-600 seconds, thr 2-60, scans and vscans 1-240 per minute, fps 0-30, report 10-3600 seconds, "
              "screen 0 or 1, away 0-100, fade 0-3000 milliseconds, swipes 0 or 1, rot 0/90/180/270, mirrored 0 or 1")


def shrink(fine: list[int]) -> list[int]:
    """The 32 x 24 swipe grid averaged 2 x 2 into presence's 16 x 12 grid."""
    out = []
    for gy in range(GRID_H):
        for gx in range(GRID_W):
            i = (gy * 2) * FINE_W + gx * 2
            out.append((fine[i] + fine[i + 1] + fine[i + FINE_W] + fine[i + FINE_W + 1]) // 4)
    return out


# ------------------------------------------------------------------ a dark room (PresenceDark.kt)
def mean(grid: list[int]) -> int:
    """The average brightness of a grid, 0 to 255 (-1 for an empty one)."""
    return sum(grid) // len(grid) if grid else -1


def dark_threshold(avg: int, saved: int, dark_room: bool = False) -> int:
    """The change a square must make to count: the saved threshold in a lit room, 12 % of the picture's brightness in a dim one
    (at least 3, or 2 in dark mode), never above the saved one."""
    return saved if avg < 0 else min(saved, max(2 if dark_room else 3, round(avg * 0.12)))


def share_needed(saved: int, dark_room: bool) -> float:
    """The share of squares that must change: 3 % normally, 1.5 % for "Across the room" (6 or less), 1 % for "Anything" (3 or
    less); at most 1.5 % in a dark room."""
    base = 0.01 if saved <= 3 else (0.015 if saved <= 6 else 0.03)
    return min(base, 0.015) if dark_room else base


def looks_needed(thr: int, saved: int) -> int:
    """Changed looks in a row that count as someone there: 2 when the bar was lowered for a dim picture (noisier), else 1."""
    return 2 if thr < saved else 1


class DarkMode:
    """Dark or not, with a gap and a delay so it doesn't flip back and forth (PresenceDark.Mode)."""

    def __init__(self, dark_below: int = 35, light_above: int = 110, hold_ms: int = 10_000):
        self.dark_below, self.light_above, self.hold_ms = dark_below, light_above, hold_ms
        self.dark = False
        self._since = -1

    def update(self, avg: int, ms: int) -> bool:
        if avg < 0:
            self._since = -1
            return False
        other = avg > self.light_above if self.dark else avg < self.dark_below
        if not other:
            self._since = -1
            return False
        if self._since < 0:
            self._since = ms
        if ms - self._since < self.hold_ms:
            return False
        self.dark = not self.dark
        self._since = -1
        return True


def grid_from_gray(pixels: bytes | bytearray | memoryview, w: int, h: int) -> list[int]:
    """Average a grey picture (one byte per pixel, row by row) into 16 x 12 squares, looking at every second pixel like Presence.kt."""
    sx, sy = max(1, w // GRID_W), max(1, h // GRID_H)
    grid = []
    for gy in range(GRID_H):
        for gx in range(GRID_W):
            total = n = 0
            for y in range(gy * sy, min(h, (gy + 1) * sy), 2):
                row = y * w
                for x in range(gx * sx, min(w, (gx + 1) * sx), 2):
                    total += pixels[row + x]
                    n += 1
            grid.append(total // n if n else 0)
    return grid


def motion_share(prev: list[int], grid: list[int], threshold: int) -> float:
    """The share of squares that changed by more than `threshold`, after taking out a change of the whole room (a lamp, a cloud)."""
    shift = sum(g - p for g, p in zip(grid, prev)) // len(grid)
    changed = sum(1 for g, p in zip(grid, prev) if abs(g - p - shift) > threshold)
    return changed / len(grid)


CAMERA_LOOK_AGAIN_MS = 30_000     # how often to look for a camera that was not there


class Presence:
    def __init__(self, settings: Any, now: Callable[[], int], page_origin: Callable[[], str],
                 post: Callable[[str, bytes], str] | None = None, log: Callable[[str, str], None] = lambda k, d: None):
        self.settings = settings
        self.now = now
        self.page_origin = page_origin
        self._post = post or http_post
        self._log = log
        self.lock = threading.Lock()
        self.state = "off"                # off | starting | running | stalled | no camera | error: ...
        self.source_name = ""
        self.motion = 0.0
        self.present = False
        self.last_motion_ms = 0
        self.last_frame_ms = 0
        self.camera_restarts = 0
        self.last_report = ""
        self.slow = False                 # a video is playing: look less often
        self._prev: list[int] | None = None
        self._last_look_ms = 0
        self._last_report_ms = 0
        self._sent_present = False
        self.source: CameraSource | None = None
        self._source_factory: Callable[["Presence"], "CameraSource | None"] | None = None
        self._next_camera_look_ms = 0     # when "no camera": when to look for the camera again
        # called with True/False the moment "someone there" flips (the screen follows it on the mirror itself, no Home Assistant
        # round trip). Arrival is decided on the look that saw the movement, not on the next once-a-second tick.
        self.on_change: Callable[[bool], None] | None = None
        self._told: bool | None = None
        self.gestures: Any = None         # gestures.Gestures, fed every frame while swipes are on (agent.py sets it)
        self.dark_mode = DarkMode()
        self.brightness = -1              # the picture's average brightness at the last look (0-255)
        self.threshold_now = 0
        self._streak = 0                  # changed looks in a row
        self.present_since_ms = 0         # when "someone there" last turned on (0 = nobody)
        self.external_until_ms = 0        # Home Assistant's own presence sensor says someone is there until then
        self._last_fine_ms = 0

    # ---- settings ----
    def enabled(self) -> bool:
        return bool(self.settings.get("presence"))

    def look_every_ms(self) -> int:
        per_min = max(1, min(240, int(self.settings.get("scans_per_min"))))
        if self.slow:
            per_min = min(per_min, max(1, min(240, int(self.settings.get("video_scans_per_min")))))
        return 60_000 // per_min

    def tune(self, args: dict[str, str]) -> str | None:
        """Apply /presence/tune. Returns the error sentence, or None. Nothing changes unless every given value is fine."""
        changes = {}
        for arg, (name, low, high) in TUNE.items():
            if arg in args:
                try:
                    v = int(args[arg])
                except ValueError:
                    return TUNE_ERROR
                if not low <= v <= high or (arg == "rot" and v % 90):
                    return TUNE_ERROR
                changes[name] = v
        if changes:
            self.settings.update(**changes)
        return None

    # ---- Home Assistant's own presence sensor (capability presence_external) ----
    def external_on(self) -> bool:
        return self.now() < self.external_until_ms

    def set_external(self, on: bool) -> None:
        """On counts exactly as the camera seeing someone (for 15 minutes unless repeated); off starts the usual hold, as if they had
        just left."""
        now = self.now()
        was = self.external_on()
        arrived = False
        with self.lock:
            if on:
                self.external_until_ms = now + EXTERNAL_MS
                self.last_motion_ms = max(self.last_motion_ms, now)
                if not self.present:
                    self.present, self.present_since_ms, arrived = True, now, True
            elif was:
                self.external_until_ms = 0
                self.last_motion_ms = max(self.last_motion_ms, now)
        if on and not was:
            self._log("presence", "someone there (Home Assistant's sensor)")
        elif not on and was:
            self._log("presence", "Home Assistant's sensor: nobody")
        if arrived:
            self._tell(True)

    # ---- the camera hands over a grid ----
    def wants_look(self) -> bool:
        return self.now() - self._last_look_ms >= self.look_every_ms() - 20

    def swipes_on(self) -> bool:
        return self.gestures is not None and self.gestures.enabled() and not self.slow

    def wants_frame(self) -> bool:
        """Should the camera turn this frame into a grid? At look time, and about 15 times a second while swipes are on."""
        return self.wants_look() or (self.swipes_on() and self.now() - self._last_fine_ms >= SWIPE_FRAME_MS - 10)

    def on_fine(self, fine: list[int]) -> None:
        """One frame's 32 x 24 grid: swipes see every one, presence takes its look from it, averaged to 16 x 12."""
        if len(fine) != FINE_CELLS:
            return
        now = self.now()
        self._last_fine_ms = now
        if self.gestures is not None:
            try:
                saved = int(self.settings.get("motion_thr"))
                thr = dark_threshold(mean(fine), saved, self.dark_mode.dark)
                someone_for = now - self.present_since_ms if self.present and self.present_since_ms else 0
                self.gestures.on_frame(fine, thr, someone_for, self.slow)
            except Exception as e:                                     # noqa: BLE001 - swipes must never stop presence
                self._log("presence_error", "swipes: " + type(e).__name__)
        self.on_grid(shrink(fine))

    def on_grid(self, grid: list[int]) -> None:
        now = self.now()
        with self.lock:
            self.last_frame_ms = now
            if self.state in ("starting", "stalled"):
                self.state = "running"
            if now - self._last_look_ms < self.look_every_ms() - 20:      # -20 ms so a frame landing a hair early still counts
                return
            self._last_look_ms = now
            arrived = False
            # a dim room: the bar follows the picture's brightness; lowered, it needs two changed looks in a row (PresenceDark.kt)
            saved = int(self.settings.get("motion_thr"))
            self.brightness = mean(grid)
            if self.dark_mode.update(self.brightness, now):
                self._log("presence", ("dark room" if self.dark_mode.dark else "lit room") + f", brightness {self.brightness}")
            thr = dark_threshold(self.brightness, saved, self.dark_mode.dark)
            self.threshold_now = thr
            if self._prev is not None and len(self._prev) == len(grid) == CELLS:
                self.motion = motion_share(self._prev, grid, thr)
                if self.motion > share_needed(saved, self.dark_mode.dark):
                    self._streak += 1
                else:
                    self._streak = 0
                if self._streak >= looks_needed(thr, saved):
                    self.last_motion_ms = now
                    arrived = not self.present
                    if arrived:
                        self.present_since_ms = now
                    self.present = True
            self._prev = grid                                              # the only thing kept: 192 numbers
        if arrived:
            self._tell(True)

    def _tell(self, present: bool) -> None:
        if present == self._told:
            return
        self._told = present
        if self.on_change is not None:
            try:
                self.on_change(present)
            except Exception as e:                                         # noqa: BLE001 - the screen must never stop presence
                self._log("presence_error", "screen: " + type(e).__name__)

    # ---- once a second: decide "someone there", report to Home Assistant ----
    def tick(self) -> None:
        if not self.enabled():
            return
        now = self.now()
        if self.source is None and self.state == "no camera" and now >= self._next_camera_look_ms:
            self.start()
            if self.source is not None:
                self._log("presence", "camera found")
        if self.state == "running" and self.last_frame_ms and now - self.last_frame_ms > STALL_MS:
            self.state = "stalled"
            self.camera_restarts += 1
            self._log("presence", "camera went quiet; reopening")
            if self.source:
                self.source.restart()
        hold_ms = int(self.settings.get("presence_hold_s")) * 1000
        self.present = (self.last_motion_ms > 0 and now - self.last_motion_ms < hold_ms) or self.external_on()
        if not self.present:
            self.present_since_ms = 0
        self._tell(self.present)
        beat_ms = max(10, min(3600, int(self.settings.get("report_interval_s")))) * 1000
        changed = self.present != self._sent_present
        if (changed and now - self._last_report_ms >= 2000) or now - self._last_report_ms >= beat_ms:
            self._last_report_ms = now
            self._sent_present = self.present
            self.report()

    def report(self) -> None:
        hook = self.settings.get("presence_webhook") or ""
        if not hook:
            self.last_report = "no webhook set"
            return
        base = self.page_origin()
        if not base:
            self.last_report = "no page address set"
            return
        body = json.dumps(self.json()).encode()
        url = f"{base}/api/webhook/{hook}"

        def send() -> None:
            self.last_report = self._post(url, body)
        threading.Thread(target=send, daemon=True).start()

    # ---- on / off ----
    def start(self, source_factory: Callable[["Presence"], "CameraSource | None"] | None = None) -> None:
        if self.source is not None:
            return
        if source_factory is not None:
            self._source_factory = source_factory
        factory = self._source_factory or default_source
        src = factory(self)
        if src is None:
            # the camera can show up after the agent (first start right after install): tick() looks again
            if self.state != "no camera":
                self._log("presence", "no camera yet; looking again every 30 s")
            self.state = "no camera"
            self._next_camera_look_ms = self.now() + CAMERA_LOOK_AGAIN_MS
            return
        self.source = src
        self.source_name = src.name
        self.state = "starting"
        self._prev = None
        src.start()

    def stop(self) -> None:
        src, self.source = self.source, None
        if src:
            src.stop()
        self.state = "off"
        self.present = False
        self._prev = None
        self._told = None

    def settings_json(self) -> dict[str, Any]:
        g = self.settings.get
        return {"enabled": bool(g("presence")), "scans_per_min": g("scans_per_min"), "video_scans_per_min": g("video_scans_per_min"),
                "hold_s": g("presence_hold_s"), "threshold": g("motion_thr"), "preview_w": g("preview_w"),
                "preview_fps": g("preview_fps"), "report_interval_s": g("report_interval_s"),
                "webhook_set": bool(g("presence_webhook")),
                "screen_follows": bool(g("presence_screen")), "away_brightness": g("away_brightness"),
                "fade_ms": g("presence_fade_ms"), "swipes": bool(g("swipes")),
                "swipe_panes": [x for x in str(g("swipe_panes") or "").split(",") if x]}

    def json(self) -> dict[str, Any]:
        now = self.now()

        def ago(t: int) -> int:
            return -1 if t == 0 else (now - t) // 1000
        # faces / distance / hardware_faces stay (always empty) so automations written for the Android app keep working
        return {"present": self.present, "distance_m": -1.0, "faces": 0, "motion": round(self.motion, 2),
                "seconds_since_face": -1, "seconds_since_motion": ago(self.last_motion_ms), "state": self.state,
                "cameras": 1 if self.source_name else 0, "hardware_faces": 0, "preview": f"{GRID_W}x{GRID_H} grid",
                "fps": self.source_name or "", "rotation": 0, "seconds_since_frame": ago(self.last_frame_ms),
                "camera_restarts": self.camera_restarts, "last_report": self.last_report, "settings": self.settings_json(),
                "external": self.external_on(), "picture_brightness": self.brightness, "dark_room": self.dark_mode.dark,
                "threshold_now": self.threshold_now, "gestures": self.gestures.json() if self.gestures is not None else None}


def http_post(url: str, body: bytes) -> str:
    req = urllib.request.Request(url, data=body, method="POST", headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=4) as r:            # noqa: S310 - Home Assistant's own address
            return f"HTTP {r.status}"
    except urllib.error.HTTPError as e:
        return f"HTTP {e.code}"
    except Exception as e:                                             # noqa: BLE001
        return "failed: " + type(e).__name__


# ------------------------------------------------------------------ where pictures come from
class CameraSource:
    name = "camera"

    def __init__(self, presence: Presence, device: str = "/dev/video10"):
        self.presence = presence
        self.device = device
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None

    def start(self) -> None:
        self._stop.clear()
        self._thread = threading.Thread(target=self._run_forever, name="presence-camera", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()

    def restart(self) -> None:
        self.stop()
        if self._thread:
            self._thread.join(timeout=5)
        self.start()

    def _run_forever(self) -> None:
        wait = 5.0
        while not self._stop.is_set():
            try:
                self.run()
            except Exception as e:                                     # noqa: BLE001
                self.presence.state = "error: " + type(e).__name__
            if self._stop.wait(wait):
                return
            wait = min(300.0, wait * 3)                                # 5 s, 15 s, 45 s ... up to 5 min, like Presence.kt

    def run(self) -> None:
        raise NotImplementedError


class OpenCvSource(CameraSource):
    name = "opencv"

    def run(self) -> None:
        import cv2                                                     # python3-opencv
        cap = cv2.VideoCapture(self.device, cv2.CAP_V4L2)
        if not cap.isOpened():
            self.presence.state = "no camera"
            return
        try:
            while not self._stop.is_set():
                if not cap.grab():                                     # keep the queue fresh without decoding
                    self.presence.state = "camera error"
                    return
                if not self.presence.wants_frame():
                    continue
                ok, frame = cap.retrieve()
                if not ok:
                    continue
                grey = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
                small = cv2.resize(grey, (FINE_W, FINE_H), interpolation=cv2.INTER_AREA)
                del frame, grey                                        # the picture is gone; only 768 numbers go on
                self.presence.on_fine([int(v) for v in small.flatten()])
        finally:
            cap.release()


class FfmpegSource(CameraSource):
    name = "ffmpeg"

    def run(self) -> None:
        looks_per_s = max(0.0167, 1000 / self.presence.look_every_ms())
        if self.presence.swipes_on():
            looks_per_s = max(looks_per_s, 1000 / SWIPE_FRAME_MS)     # swipes need about 15 a second (restarted when they switch)
        # LemonadeMirror's notes say UYVY; jmurzy's presence service reads the same feed as YUYV. Which is right decides which bytes
        # are brightness, so it is a setting (GP_CAMERA_FORMAT) until spike S5 settles it on a real mirror.
        fmt = os.environ.get("GP_CAMERA_FORMAT", "uyvy422")
        cmd = ["ffmpeg", "-nostdin", "-loglevel", "error", "-f", "v4l2", "-input_format", fmt, "-video_size", "1920x1080",
               "-i", self.device, "-vf", f"fps={looks_per_s:.3f},scale={FINE_W}:{FINE_H}:flags=area,format=gray",
               "-f", "rawvideo", "-"]
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        try:
            while not self._stop.is_set():
                chunk = proc.stdout.read(FINE_CELLS) if proc.stdout else b""
                if len(chunk) < FINE_CELLS:
                    self.presence.state = "camera error"
                    return
                self.presence.on_fine(list(chunk))
        finally:
            proc.kill()
            proc.wait(timeout=5)


def default_source(presence: Presence) -> CameraSource | None:
    import os
    device = os.environ.get("GP_CAMERA", "/dev/video10")
    if not os.path.exists(device):
        return None
    try:
        import cv2  # noqa: F401
        return OpenCvSource(presence, device)
    except ImportError:
        pass
    return FfmpegSource(presence, device) if shutil.which("ffmpeg") else None
