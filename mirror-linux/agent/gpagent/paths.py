"""Where the agent keeps and finds things.

Every path hangs off `root` (normally "/"). Tests point `root` at a temporary folder, so they never touch a real system and run on any
computer. Set GP_ROOT to do the same by hand.
"""
from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Paths:
    root: Path

    @classmethod
    def from_env(cls) -> "Paths":
        return cls(Path(os.environ.get("GP_ROOT", "/")))

    def _p(self, *parts: str) -> Path:
        return self.root.joinpath(*parts)

    @property
    def settings(self) -> Path:          # page address, login, key, webhook ids (secret: mode 600)
        return self._p("etc", "glass-panes", "kiosk.json")

    @property
    def kiosk_defaults(self) -> Path:    # the GP_OUTPUT / GP_TRANSFORM set by hand for kiosk-session.sh (optional, sourced by the shell)
        return self._p("etc", "default", "glass-panes-kiosk")

    @property
    def net_watch_state(self) -> Path:   # written by the root-owned network watchdog (system/net-watch.py); the agent only reads it
        return self._p("run", "gp-netwatch", "state.json")

    @property
    def state_dir(self) -> Path:         # the diary and the boot counter
        return self._p("var", "lib", "glass-panes")

    @property
    def diary(self) -> Path:
        return self.state_dir / "events.log"

    @property
    def boot_counter(self) -> Path:
        return self.state_dir / "boot_id"

    @property
    def button_socket(self) -> Path:     # LemonadeMirror's mirror-buttond (the bottom button's events); missing on other boards
        return self._p("run", "mirror-button", "events.sock")

    @property
    def browser_policy(self) -> Path:    # Chromium's managed policy; the installer makes it writable by the agent's user
        return self._p("etc", "chromium", "policies", "managed", "glass-panes.json")

    @property
    def app_dir(self) -> Path:           # every installed version in its own folder, `current` -> the one in use
        return self.state_dir / "app"

    @property
    def release_key(self) -> Path:       # the project's Linux release public key, pinned root-owned by the installer
        return self._p("usr", "lib", "glass-panes", "release-key.pub")

    @property
    def backlight(self) -> Path:         # LemonadeMirror: 0-100, 0 = off
        return self._p("sys", "class", "backlight", "backlight")

    @property
    def sendspin(self) -> Path:          # the Music Assistant player (music.py), in its own venv; missing until the image or installer adds it
        return self._p("opt", "sendspin", "bin", "sendspin")

    @property
    def meminfo(self) -> Path:
        return self._p("proc", "meminfo")

    @property
    def proc(self) -> Path:
        return self._p("proc")

    @property
    def devcoredump(self) -> Path:       # crash reports a driver left (the GPU's, when it hangs)
        return self._p("sys", "class", "devcoredump")

    @property
    def device_model(self) -> Path:      # "lululemon Mirror V1.1" on the NXP board
        return self._p("proc", "device-tree", "model")
