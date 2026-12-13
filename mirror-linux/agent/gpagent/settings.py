"""The agent's saved settings: one JSON file, readable only by its owner (it holds the display's login and the control key).

Replaces the Android app's preferences (what `adb ... --es url/token/key/webhook` set there). Pairing fills it in.
Writes go to a temporary file first and are then moved into place, so a power cut mid-write never leaves half a file.
"""
from __future__ import annotations

import json
import os
import threading
from pathlib import Path
from typing import Any

from . import recovery

DEFAULTS: dict[str, Any] = {
    "url": "",                # the player page address (from pairing)
    "token": "",              # the display's login (from pairing); never logged, never sent back out
    "key": "",                # the control key other devices must give
    "pairing": False,         # True = accept /pair again even though a page address is set
    "brightness": -1,         # last brightness asked for, -1 = the default level
    "default_brightness": 80,
    "load_timeout_s": recovery.DEFAULT_LOAD_TIMEOUT_S,
    "restart_after_min": recovery.DEFAULT_RESTART_AFTER_MIN,
    "reload_hours": recovery.DEFAULT_RELOAD_HOURS,
    "alive_report_s": recovery.DEFAULT_ALIVE_REPORT_S,
    "boot_logo": True,        # the tree on the start-up screen (/boot/screen?logo=0|1); the loading bar shows either way
    "screen_on": True,        # /screen/off keeps the network up and turns only the light off
    # presence (camera numbers only), same names and defaults as the Android app
    "presence": True,
    "scans_per_min": 120,
    "video_scans_per_min": 12,
    "presence_hold_s": 30,
    "motion_thr": 10,
    "preview_w": 320,
    "preview_fps": 0,
    "report_interval_s": 60,
    "presence_screen": 0,     # 1 = the mirror itself lights the screen when someone is there and dims it after presence_hold_s
    "away_brightness": 0,     # the light level while nobody is there (0 = dark), when presence_screen is on
    "presence_fade_ms": 0,    # how long the light takes to rise when someone walks up (Home Assistant's Fade in; 0 = at once)
    "swipes": 0,              # 1 = swipe between panes (gestures.py), off until switched on from Home Assistant
    "swipe_panes": "",        # the panes a swipe steps through, comma separated (empty = all, in Home Assistant's order)
    "gesture_rot": 270,       # how the camera picture is turned (0/90/180/270): 270 on the tested Android mirror; check on a Mirror 1.1
    "gesture_mirror": 0,      # 1 = the camera picture already looks like a mirror
    "swipe_arms": True,       # arm sweeps count as swipes (/gesture/tune?arms=)
    "swipe_hands": True,      # small hand flicks at chest height count too (/gesture/tune?hands=)
    "swipe_sensitivity": "normal",   # low | normal | high: how far and fast a sweep must be
    # gesture setup (gesture_setup.py): what it learned, numbers only. 0 = not fitted, the built-in numbers
    "swipe_arm_travel": 0,
    "swipe_arm_ms": 0,
    "swipe_up_travel": 0,     # up and down sweeps: kept for parity with the Android app, not acted on by this kiosk yet
    "swipe_up_ms": 0,
    "gesture_samples": "",    # every kept sweep (encode()), so the next setup adds to it
    "gesture_setup_sessions": 0,
    "gesture_setup_last": "",  # the last setup's result (JSON)
    "presence_webhook": "",   # set on the mirror: sudo glass-panes set presence_webhook <id>
    "alive_webhook": "",
    "volume": 50,             # the speaker's own level 0-100 (squared curve)
    "fcast": False,           # casting from phones (FCast on port 46899): anyone on the Wi-Fi could put a video up, so off until asked
    "native_video": False,    # play videos with mpv above the page instead of in the page (switch on only if smoother)
    "button_tap": "none",     # none | screen | reload | next | back (button.ACTIONS); each press also fires the Gesture event in HA
    "button_double": "none",
    "button_hold": "none",
    # the ESPHome server on 6053 (Bluetooth proxy, voice, wake word): all off until switched on from Home Assistant
    "esp_bt": False,
    "esp_voice": False,
    "esp_wake": False,
    "esp_chime": True,        # the short sound when the wake word is heard (public #49)
    "esp_lock": True,         # accept 6053 only from the paired Home Assistant's address
    "esp_psk": "",            # the encryption key Home Assistant handed over (base64); never shown
    "esp_mac": "",            # a made-up, stable MAC: Home Assistant keys the device on it
    "esp_wake_model": "okay_nabu",
    # the Music Assistant player (music.py): off until switched on from Home Assistant
    "music_on": False,
    "music_name": "",         # the name Music Assistant shows (Home Assistant sends the mirror's name)
}


class Settings:
    def __init__(self, path: Path):
        self.path = path
        self._lock = threading.Lock()
        self._data = dict(DEFAULTS)
        try:
            saved = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(saved, dict):
                self._data.update({k: v for k, v in saved.items() if k in DEFAULTS})
        except (OSError, ValueError):
            pass                     # missing or damaged: start from the defaults

    def get(self, name: str) -> Any:
        with self._lock:
            return self._data.get(name, DEFAULTS.get(name))

    def update(self, **values: Any) -> None:
        with self._lock:
            self._data.update({k: v for k, v in values.items() if k in DEFAULTS})
            self._write()

    def _write(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(self._data, f, indent=1)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, self.path)
