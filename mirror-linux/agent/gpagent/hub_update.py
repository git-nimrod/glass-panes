"""Updates for a mirror without Home Assistant: the mirror looks for a newer kiosk itself and installs it when asked (hub.py).

With Home Assistant, the integration finds the release on GitHub, checks it and sends it to the mirror (update.py). Here nothing else
can, so the mirror asks GitHub's release list every six hours, using the integration's own rules for which release counts
(app_update_lib.pick_release, shared). It only ever looks; installing is a person pressing Install in the builder.

What is installed is the release's FULL bundle (glass-panes-kiosk-linux-full-vX.Y.Z.tar): the kiosk plus the player and builder that
Home Assistant would otherwise serve, so the two always match. It goes through the same door as an update Home Assistant sends
(update.Updater.install): the SHA-256 GitHub publishes for the file, then the project's Ed25519 signature against the key pinned on
this mirror, then the unpacking rules. A file from anywhere else, or one changed on the way, is refused there.

The builder sees it as the update entity Home Assistant gives a mirror (same id, same attributes), so its row needs no second copy.
"""
from __future__ import annotations

import hashlib
import io
import json
import threading
import time
from typing import Any, Callable

from .hub import Hub
from .hub_mirror import entity_id
from .hub_sources import SourceError, fetch_url

ENTITY_ID = entity_id("update", "app_update")
PLATFORM = "linux_full"
CHECK_EVERY_S = 6 * 3600
FIRST_CHECK_S = 120                # after starting: the network is up by then, and a mirror that restarts in a loop asks nobody
FAILED_RETRY_S = 30 * 60
LIST_LIMIT = 4 * 1024 * 1024

Fetch = Callable[[str, int], bytes]


class SelfUpdate:
    def __init__(self, hub: Hub, updater: Any, fetch: Fetch = fetch_url, clock: Callable[[], float] = time.time):
        self.hub, self.updater, self._fetch, self.clock = hub, updater, fetch, clock
        self.lib = hub.shared.app_update_lib
        self.latest: dict[str, Any] | None = None
        self.problem: str | None = None
        self.installing = False
        self._next = clock() + FIRST_CHECK_S
        self._shown = False
        self._worker: threading.Thread | None = None
        self._lock = threading.Lock()

    # ---------------------------------------------------------------- looking

    def tick(self) -> None:
        """Once a second: look for a release when it is time (in the background), and keep the entity in step."""
        if not self._shown:
            self._shown = True
            self.publish()
        if self.clock() >= self._next and not self.installing and (self._worker is None or not self._worker.is_alive()):
            self._worker = threading.Thread(target=self.check, name="hub-update-check", daemon=True)
            self._worker.start()

    def check(self) -> None:
        try:
            releases = json.loads(self._fetch(self.lib.RELEASES_API, LIST_LIMIT).decode("utf-8", "replace"))
            self.latest, self.problem = self.lib.pick_release(releases, PLATFORM), None
            self._next = self.clock() + CHECK_EVERY_S
        except (SourceError, ValueError):
            self.problem = "The mirror could not look for updates (no answer from GitHub). It tries again in half an hour."
            self._next = self.clock() + FAILED_RETRY_S
        self.publish()

    def newer(self) -> bool:
        return self.latest is not None and self.lib.is_newer(self.latest["version"], self.updater.running)

    def publish(self) -> None:
        can = bool(self.updater.can_install())
        newer = self.newer()
        if self.problem and not self.latest:
            summary: str | None = self.problem
        elif self.updater.state == "failed" and self.updater.detail:
            summary = ("The last update was not installed: " + self.updater.detail)[:255]
        elif newer and not can:
            summary = self.lib.release_summary(False, self.updater.running, self.latest, "linux")
        elif newer:
            summary = f"The mirror downloads {self.latest['tag']}, checks that it is signed by the project, installs it and restarts (about a minute)."  # type: ignore[index]
        else:
            summary = None
        name = self.hub.public_display()["name"]
        self.hub.set_state(ENTITY_ID, "on" if newer else "off", {
            "friendly_name": f"Glass Panes {name} Mirror app", "title": "Lemon Glass Panes kiosk",
            "installed_version": self.updater.running, "latest_version": self.latest["version"] if self.latest else self.updater.running,
            "release_url": self.latest.get("notes_url") if self.latest else None, "release_summary": summary,
            "in_progress": self.installing, "supported_features": 1 if can else 0})

    # ---------------------------------------------------------------- installing

    def install(self) -> str | None:
        """Start installing the newest release. None = started (the result shows on the entity), else why not."""
        with self._lock:
            if self.installing:
                return "An update is already being installed"
            if not self.newer():
                return "This mirror is already up to date"
            if not self.updater.can_install():
                return "This mirror cannot install updates by itself: it has no release key pinned"
            self.installing = True
        self.publish()
        threading.Thread(target=self._install, args=(dict(self.latest or {}),), name="hub-update-install", daemon=True).start()
        return None

    def _install(self, release: dict[str, Any]) -> None:
        try:
            try:
                data = self._fetch(release["url"], release["size"])
            except SourceError:
                self.updater.state, self.updater.detail = "failed", "the download from GitHub did not finish"
                return
            if len(data) != release["size"] or hashlib.sha256(data).hexdigest() != release["sha256"]:
                self.updater.state, self.updater.detail = "failed", "the file that arrived is not the one GitHub published (cut off or changed on the way)"
                return
            # the updater checks the hash again, then the project's signature, then unpacks; on success the kiosk restarts a moment later
            self.updater.install(release["sha256"], len(data), io.BytesIO(data).read, full=True)
        finally:
            self.installing = False
            self.publish()
