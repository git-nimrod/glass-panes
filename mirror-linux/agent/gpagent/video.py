"""Native video: a looping, silent video played full screen above the page by mpv, like the Android app's VideoView.

mpv joins the kiosk's screen as a second window inside cage (same user, same Wayland screen, already turned to portrait), so it
covers the page until /video/stop. Off by default: the player then plays videos in the page itself, which needs nothing from us.
Switch it on only if it plays more smoothly than the page on this board (plan spike S3):
    sudo glass-panes set native_video on
Only web addresses are played (same rule as the Android app), never files on the mirror.
"""
from __future__ import annotations

import glob
import os
import shutil
import subprocess
import threading
import time
from typing import Any, Callable

from .audio import check_url, safe_label


def wayland_socket() -> tuple[str, str] | None:
    """(XDG_RUNTIME_DIR, WAYLAND_DISPLAY) of the kiosk's screen, found in this user's runtime folder. None when cage isn't running."""
    runtime = os.environ.get("XDG_RUNTIME_DIR") or f"/run/user/{os.getuid()}" if hasattr(os, "getuid") else ""
    if not runtime:
        return None
    sockets = sorted(p for p in glob.glob(os.path.join(runtime, "wayland-*")) if not p.endswith(".lock"))
    return (runtime, os.path.basename(sockets[0])) if sockets else None


class VideoPlayer:
    def __init__(self, settings: Any, log: Callable[[str, str], None], on_playing: Callable[[bool], None] = lambda playing: None,
                 spawn: Callable[..., Any] = subprocess.Popen, screen: Callable[[], tuple[str, str] | None] = wayland_socket):
        self.settings = settings
        self._log = log
        self._on_playing = on_playing          # presence looks less often while a video plays
        self._spawn = spawn
        self._screen = screen
        self.state = "stopped"                 # stopped | starting | playing | error <reason>   (the Android app's words)
        self.url = ""
        self.proc: Any = None
        self._lock = threading.Lock()

    def available(self) -> bool:
        return bool(self.settings.get("native_video")) and shutil.which("mpv") is not None and self._screen() is not None

    def start(self, url: str) -> str | None:
        problem = check_url(url)
        if problem:
            return problem
        with self._lock:
            if self.proc is not None and self.proc.poll() is None and url == self.url and not self.state.startswith("error"):
                return None                    # already playing this one (the player asks again every few seconds)
            self._stop_locked()
            screen = self._screen()
            if screen is None:
                self.state = "error no screen"
                return None
            env = dict(os.environ, XDG_RUNTIME_DIR=screen[0], WAYLAND_DISPLAY=screen[1])
            self.proc = self._spawn(
                ["mpv", "--fs", "--loop-file=inf", "--no-audio", "--no-osc", "--no-input-default-bindings", "--no-terminal",
                 "--really-quiet", "--hwdec=auto-safe", "--gpu-context=wayland", "--keep-open=no", url],
                env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            self.url, self.state, self._started = url, "starting", time.monotonic()
        self._log("video", "start " + safe_label(url))
        self._on_playing(True)
        return None

    def stop(self) -> None:
        with self._lock:
            was = self._stop_locked()
        if was:
            self._log("video", "stop")
        self._on_playing(False)

    def _stop_locked(self) -> bool:
        proc, self.proc = self.proc, None
        self.state, self.url = "stopped", ""
        if proc is None:
            return False
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=3)
            except Exception:                  # noqa: BLE001
                proc.kill()
        return True

    def refresh(self) -> str:
        """What /status `video` says. mpv that is still running after a moment is taken as playing; one that quit is an error."""
        with self._lock:
            if self.proc is None:
                return self.state
            code = self.proc.poll()
            if code is not None:
                self.state = f"error mpv exited {code}"
                self.proc = None
            elif self.state == "starting" and time.monotonic() - self._started > 2:
                self.state = "playing"
            return self.state
