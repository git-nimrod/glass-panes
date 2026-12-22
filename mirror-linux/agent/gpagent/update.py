"""Self-update (kiosk API capability `app_update`): Home Assistant sends a newer kiosk, the mirror checks it and switches to it.

Same idea as the Android app's AppUpdate/UpdateLogic: the mirror never fetches anything itself. Home Assistant downloads the release from
GitHub, checks it, and POSTs the file to /update/install?sha256=<hex>. The mirror then checks everything again by itself and installs
only when ALL of these hold:
  - the bytes that arrived have exactly the SHA-256 Home Assistant announced;
  - the file is a bundle (a plain tar) holding exactly `payload.tar.gz` and `payload.sig`, and `payload.sig` is an Ed25519 signature
    of `payload.tar.gz` by the project's release key, whose public half is pinned on the mirror (release-key.pub, put there by the
    installer). So someone on the network who somehow had the control key still cannot install anything else. Android checks the
    APK's signing key the same way;
  - the payload unpacks safely (only plain files and folders under agent/gpagent/ and system/, nothing absolute, no '..', no links,
    sizes within limits) and its VERSION is newer than the one running.
Where it goes: every version lives in its own folder /var/lib/glass-panes/app/<version>, and `current` points at the one in use (the
services run whatever `current` points at). Switching is one atomic rename. `previous` keeps the old one; the root-owned start guard
(update-guard.sh) switches back by itself if the new version fails to start three times.
Without a pinned key (before the project has a Linux release key) the capability is simply not offered.
"""
from __future__ import annotations

import hashlib
import io
import os
import re
import shutil
import tarfile
import threading
from pathlib import Path, PurePosixPath
from typing import Any, Callable

MAX_BYTES = 50 * 1024 * 1024        # a kiosk bundle is well under 1 MB; anything far bigger is not ours
MIN_BYTES = 256
MAX_FILES = 400
MAX_FILES_FULL = 3000              # a full bundle also carries the player, the builder and their fonts and icons
MAX_FILE_BYTES = 5 * 1024 * 1024
_HEX64 = re.compile(r"^[0-9a-f]{64}\Z")
_VERSION = re.compile(r"^(\d{1,4})\.(\d{1,4})\.(\d{1,4})\Z")
_ALLOWED_TOP = ("agent/gpagent/", "system/")
# A FULL bundle (a mirror without Home Assistant fetches it itself: hub_update.py) also carries what Home Assistant would serve.
_ALLOWED_TOP_FULL = _ALLOWED_TOP + ("shared/glass_panes/", "hub/")
_ALLOWED_FILES = ("VERSION",)


def version_tuple(v: str) -> tuple[int, ...] | None:
    m = _VERSION.match((v or "").strip())
    return tuple(int(x) for x in m.groups()) if m else None


def request_problem(sha256: str | None, length: int | None, free_bytes: int) -> str | None:
    if not sha256 or not _HEX64.match(sha256):
        return "send ?sha256= with the file's SHA-256 (64 lower-case hex characters)"
    if length is None or length < 0:
        return "the upload has no Content-Length"
    if length < MIN_BYTES:
        return "that file is far too small to be the kiosk"
    if length > MAX_BYTES:
        return "that file is far too big to be the kiosk"
    if 0 <= free_bytes < length * 4:
        return "not enough free storage on the mirror for the update"
    return None


def verify_signature(public_pem: bytes, payload: bytes, signature: bytes) -> bool:
    """Ed25519 check with python3-cryptography. False for anything wrong, never an exception."""
    try:
        from cryptography.exceptions import InvalidSignature
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey
        from cryptography.hazmat.primitives.serialization import load_pem_public_key
    except ImportError:
        return False
    try:
        key = load_pem_public_key(public_pem)
        if not isinstance(key, Ed25519PublicKey):
            return False
        key.verify(signature, payload)
        return True
    except (InvalidSignature, ValueError, TypeError):
        return False


def read_bundle(bundle: bytes) -> tuple[bytes, bytes] | str:
    """(payload, signature) from the outer tar, or a reason it is not a bundle."""
    try:
        with tarfile.open(fileobj=io.BytesIO(bundle), mode="r:") as tar:
            members = tar.getmembers()
            names = sorted(m.name for m in members)
            if names != ["payload.sig", "payload.tar.gz"] or not all(m.isfile() for m in members):
                return "that file is not a Lemon Glass Panes kiosk bundle"
            payload = tar.extractfile("payload.tar.gz").read()          # type: ignore[union-attr]
            sig = tar.extractfile("payload.sig").read()                 # type: ignore[union-attr]
    except (tarfile.TarError, OSError, KeyError):
        return "that file is not a Lemon Glass Panes kiosk bundle"
    if len(sig) != 64:
        return "the bundle's signature is not an Ed25519 signature"
    return payload, sig


def payload_problem(tar: tarfile.TarFile, full: bool = False) -> str | None:
    """Only plain files and folders, only where the kiosk's files belong, within the size limits."""
    members = tar.getmembers()
    allowed = _ALLOWED_TOP_FULL if full else _ALLOWED_TOP
    if len(members) > (MAX_FILES_FULL if full else MAX_FILES):
        return "the update has too many files"
    for m in members:
        name = m.name[2:] if m.name.startswith("./") else m.name
        path = PurePosixPath(name)
        if path.is_absolute() or ".." in path.parts or "\\" in name:
            return "the update has a file outside its own folder"
        if not (m.isfile() or m.isdir()):
            return "the update has a link or special file"
        if m.isfile() and m.size > MAX_FILE_BYTES:
            return "the update has a file that is far too big"
        if m.isfile() and not (name in _ALLOWED_FILES or name.startswith(allowed)):
            return f"the update has a file where none belongs ({name[:60]})"
    if "VERSION" not in {m.name.lstrip("./") for m in members}:
        return "the update has no VERSION"
    return None


class Updater:
    def __init__(self, app_dir: Path, key_file: Path, running_version: str, log: Callable[[str, str], None],
                 restart_all: Callable[[], None]):
        self.app_dir = app_dir                 # /var/lib/glass-panes/app
        self.key_file = key_file               # release-key.pub (pinned by the installer)
        self.running = running_version
        self._log = log
        self._restart_all = restart_all
        self.state = "idle"                    # idle | receiving | checking | installed | failed
        self.detail = ""
        self.received = 0
        self.total = 0
        self._lock = threading.Lock()

    def can_install(self) -> bool:
        if not self.key_file.exists() or not (self.app_dir / "current").exists():
            return False
        try:
            import cryptography  # noqa: F401
        except ImportError:
            return False
        return True

    def key_fingerprint(self) -> str:
        try:
            return hashlib.sha256(self.key_file.read_bytes()).hexdigest()[:16]
        except OSError:
            return ""

    def json(self) -> dict[str, Any]:
        prev = self.app_dir / "previous"
        good = None if (self.app_dir / "trial").exists() else self.running
        return {"can_install": self.can_install(), "state": self.state, "detail": self.detail[:200], "received_bytes": self.received,
                "total_bytes": self.total, "version": self.running, "key": self.key_fingerprint(),
                # going back, as the Android app reports it: the version that ran well, and whether there is one to go back to
                "good_version": good, "can_roll_back": prev.is_symlink() and (self.app_dir / os.readlink(prev)).is_dir()}

    def rollback(self, why: str) -> str | None:
        """Go back to the previous version now (Home Assistant's "Roll back mirror app"; the start guard does it by itself when a new
        version fails to start three times). None when switched (the caller restarts everything), else why not."""
        prev = self.app_dir / "previous"
        if not prev.is_symlink() or not (self.app_dir / os.readlink(prev)).is_dir():
            return "there is no earlier version on this mirror to go back to"
        target = os.readlink(prev)
        try:
            self._switch_to(target)
            (self.app_dir / "trial").unlink(missing_ok=True)       # the old one ran well before: it is not on trial
        except OSError as e:
            return "could not switch back (" + type(e).__name__ + ")"
        self.state, self.detail = "rolled_back", why
        self._log("update_rollback", f"from {self.running} to {target}: {why}")
        return None

    def _fail(self, why: str) -> str:
        self.state, self.detail = "failed", why
        self._log("update_failed", why)
        return why

    def install(self, sha256: str, length: int, read: Callable[[int], bytes], full: bool = False) -> str | None:
        """Receive, check and switch. None on success (the agent and kiosk restart a moment later), otherwise the reason.
        `full`: a bundle the mirror fetched itself, which may also carry the shared files (never set for a file sent over the network)."""
        if not self._lock.acquire(blocking=False):
            return "an update is already being installed"
        try:
            free = shutil.disk_usage(self.app_dir.parent if self.app_dir.parent.exists() else Path(".")).free
            problem = request_problem(sha256, length, free)
            if problem:
                return self._fail(problem)
            if not self.can_install():
                return self._fail("this mirror has no release key pinned, so it cannot check an update")
            self.state, self.detail, self.received, self.total = "receiving", "", 0, length
            digest, chunks = hashlib.sha256(), []
            while self.received < length:
                chunk = read(min(1 << 16, length - self.received))
                if not chunk:
                    return self._fail("the upload stopped before the end")
                digest.update(chunk)
                chunks.append(chunk)
                self.received += len(chunk)
            self.state = "checking"
            if digest.hexdigest() != sha256:
                return self._fail("the file that arrived does not match its SHA-256 (cut off or changed on the way)")
            bundle = read_bundle(b"".join(chunks))
            if isinstance(bundle, str):
                return self._fail(bundle)
            payload, sig = bundle
            if not verify_signature(self.key_file.read_bytes(), payload, sig):
                return self._fail("the update is not signed with the Lemon Glass Panes release key")
            return self._unpack_and_switch(payload, full)
        finally:
            self._lock.release()

    def _unpack_and_switch(self, payload: bytes, full: bool = False) -> str | None:
        try:
            with tarfile.open(fileobj=io.BytesIO(payload), mode="r:gz") as tar:
                problem = payload_problem(tar, full)
                if problem:
                    return self._fail(problem)
                version = tar.extractfile(next(m for m in tar.getmembers() if m.name.lstrip("./") == "VERSION"))  # type: ignore[arg-type]
                new = (version.read().decode(errors="replace").strip() if version else "")
                if version_tuple(new) is None:
                    return self._fail("the update's VERSION is not a version number")
                if version_tuple(self.running) is not None and version_tuple(new) <= version_tuple(self.running):  # type: ignore[operator]
                    return self._fail(f"that version is not newer than the one running ({new} is not above {self.running})")
                target = self.app_dir / new
                staging = self.app_dir / f".{new}.incoming"
                shutil.rmtree(staging, ignore_errors=True)
                staging.mkdir(parents=True)
                for m in tar.getmembers():
                    name = m.name[2:] if m.name.startswith("./") else m.name
                    dest = staging / name
                    if m.isdir():
                        dest.mkdir(parents=True, exist_ok=True)
                        continue
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    src = tar.extractfile(m)
                    dest.write_bytes(src.read() if src else b"")
                    os.chmod(dest, 0o755 if name.endswith(".sh") else 0o644)
        except (tarfile.TarError, OSError, StopIteration) as e:
            return self._fail(f"the update could not be unpacked ({type(e).__name__})")
        shutil.rmtree(target, ignore_errors=True)
        try:
            os.replace(staging, target)
            self._switch_to(new)
        except OSError as e:
            return self._fail(f"the update could not be switched in ({type(e).__name__}); the old version stays")
        self.state, self.detail = "installed", f"{new}; restarting"
        self._log("update_installed", f"{self.running} -> {new}")
        threading.Timer(1.0, self._restart_all).start()          # answer Home Assistant first, then restart
        return None

    def _switch_to(self, version: str) -> None:
        """current -> <version> in one rename; previous -> the old one; mark the new one as on trial for the start guard."""
        current = self.app_dir / "current"
        old = os.readlink(current) if current.is_symlink() else None
        tmp = self.app_dir / ".current.new"
        if tmp.is_symlink() or tmp.exists():
            tmp.unlink()
        os.symlink(version, tmp)
        os.replace(tmp, current)
        if old:
            prev_tmp = self.app_dir / ".previous.new"
            if prev_tmp.is_symlink() or prev_tmp.exists():
                prev_tmp.unlink()
            os.symlink(old, prev_tmp)
            os.replace(prev_tmp, self.app_dir / "previous")
        (self.app_dir / "trial").write_text("0")                 # the start guard counts failed starts here
        keep = {version, os.path.basename(old) if old else ""}
        for d in self.app_dir.iterdir():                         # keep only the new version and the one before it
            if d.is_dir() and not d.is_symlink() and version_tuple(d.name) and d.name not in keep:
                shutil.rmtree(d, ignore_errors=True)

    def mark_good(self) -> None:
        """Called once the new version has run for a while: it is no longer on trial."""
        try:
            (self.app_dir / "trial").unlink()
        except OSError:
            pass
