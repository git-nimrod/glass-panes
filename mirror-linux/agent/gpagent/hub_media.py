"""Pictures and videos a person uploads to a mirror without Home Assistant (hub.py).

The rules are the integration's own (media.py, shared): what a file is comes from its first bytes, never its name; the same size
limits; the same ids. The files live in the hub's folder on the mirror and are served only with a login or through an expiring
signed address (an <img> or <video> cannot send a login), signed with a secret that never leaves the mirror.

The builder uploads exactly as it does with Home Assistant: the file goes to /api/file_upload, which answers a one-time file id, and
`media/add` then takes that file into the library. A slideshow here shows the uploaded pictures (there are no media folders).
"""
from __future__ import annotations

import hashlib
import hmac
import os
import secrets
import shutil
import threading
import time
from pathlib import Path
from typing import Any, BinaryIO, Callable

from .hub import Hub, HubError, JsonFile, _iso

LINK_DAYS = 7
KEEP_FREE = 200 * 1024 * 1024          # never fill the mirror's storage: this much stays free after an upload
WAITING_S = 600                        # an uploaded file not taken into the library within ten minutes is deleted
MAX_WAITING = 3
CHUNK = 256 * 1024
NAME_MAX = 80


class Media:
    def __init__(self, hub: Hub, folder: Path, clock: Callable[[], float] = time.time, free: Callable[[Path], int] | None = None):
        self.hub, self.clock = hub, clock
        self.lib = hub.shared.media
        self.folder = folder / "media"
        self.incoming = self.folder / "incoming"
        self._free = free or (lambda path: shutil.disk_usage(path).free)
        self._file = JsonFile(folder / "media.json", private=True)
        self.lock = threading.RLock()
        self.records: dict[str, dict[str, Any]] = {}
        self._waiting: dict[str, tuple[Path, float]] = {}
        stored = self._file.read()
        if isinstance(stored, dict) and isinstance(stored.get("secret"), str) and len(stored["secret"]) >= 32:
            self._secret = stored["secret"]
            doc = {"schema_version": 1, "media": stored.get("media")}
            if not self.lib.validate_document(doc):
                self.records = {k: v for k, v in stored["media"].items() if (self.folder / f"{k}.{v['ext']}").is_file()}
        else:
            self._secret = secrets.token_hex(32)
            self._save()
        shutil.rmtree(self.incoming, ignore_errors=True)          # nothing half-uploaded survives a restart

    def _save(self) -> None:
        self._file.write({"schema_version": 1, "secret": self._secret, "media": self.records})

    # ---------------------------------------------------------------- signed addresses

    def _sign(self, media_id: str, expires: int) -> str:
        return hmac.new(self._secret.encode(), f"{media_id}:{expires}".encode(), hashlib.sha256).hexdigest()

    def url(self, media_id: str) -> str:
        expires = int(self.clock()) + LINK_DAYS * 86400
        return f"/api/glass_panes/media/{media_id}?expires={expires}&sig={self._sign(media_id, expires)}"

    def signed(self, media_id: Any, expires: Any, sig: Any) -> bool:
        """Whether this is an address the mirror made itself and it has not run out."""
        try:
            until = int(expires)
        except (TypeError, ValueError):
            return False
        if not self.lib.is_valid_id(media_id) or not isinstance(sig, str) or until < self.clock():
            return False
        return hmac.compare_digest(self._sign(media_id, until), sig)

    # ---------------------------------------------------------------- the library

    def public(self, record: dict[str, Any]) -> dict[str, Any]:
        return {"id": record["id"], "name": record["name"], "kind": record["kind"], "size": record["size"], "created": record["created"], "url": self.url(record["id"])}

    def list(self) -> list[dict[str, Any]]:
        with self.lock:
            return [self.public(r) for r in sorted(self.records.values(), key=lambda r: r["created"], reverse=True)]

    def path(self, media_id: Any) -> tuple[Path, str] | None:
        """(file, content type) of one upload, or None."""
        with self.lock:
            record = self.records.get(media_id) if self.lib.is_valid_id(media_id) else None
        if record is None:
            return None
        target = self.folder / f"{record['id']}.{record['ext']}"
        return (target, self.lib.MIME[record["ext"]]) if target.is_file() else None

    def receive(self, stream: BinaryIO, length: int, boundary: bytes) -> str:
        """Take one uploaded file (a browser's multipart form with a single file in it) and keep it until `add` asks for it.
        Returns its one-time file id. Written straight to storage: a video never sits in memory."""
        if length <= 0:
            raise HubError("invalid", "the upload is empty")
        if length > self.lib.VIDEO_MAX + 4096:
            raise HubError("too_big", "That file is too big (the limit is 100 MB)")
        self._tidy()
        self.incoming.mkdir(parents=True, exist_ok=True)
        if self._free(self.incoming) < length + KEEP_FREE:
            raise HubError("too_big", "The mirror does not have enough storage left for that file")
        with self.lock:
            if len(self._waiting) >= MAX_WAITING:
                raise HubError("busy", "Other uploads are still being taken in. Try again in a moment")
        file_id = secrets.token_hex(16)
        target = self.incoming / file_id
        head = b""
        try:
            # the form's opening lines: --boundary, the part's own headers, an empty line
            while b"\r\n\r\n" not in head:
                if len(head) > 4096 or length <= 0:
                    raise HubError("invalid", "that is not a file upload")
                piece = stream.read(min(1024, length))
                if not piece:
                    raise HubError("invalid", "the upload stopped early")
                head += piece
                length -= len(piece)
            opening, _, first = head.partition(b"\r\n\r\n")
            if not opening.startswith(b"--" + boundary) or b"filename=" not in opening:
                raise HubError("invalid", "that is not a file upload")
            closing = b"\r\n--" + boundary + b"--"
            with target.open("wb") as out:
                out.write(first)
                while length > 0:
                    piece = stream.read(min(CHUNK, length))
                    if not piece:
                        raise HubError("invalid", "the upload stopped early")
                    out.write(piece)
                    length -= len(piece)
            # the form's closing line sits after the file: cut it off
            size = target.stat().st_size
            with target.open("r+b") as out:
                out.seek(max(0, size - len(closing) - 2))
                tail = out.read()
                at = tail.rfind(closing)
                if at < 0:
                    raise HubError("invalid", "that is not a file upload")
                out.truncate(max(0, size - len(closing) - 2) + at)
        except BaseException:
            target.unlink(missing_ok=True)
            raise
        with self.lock:
            self._waiting[file_id] = (target, self.clock())
        return file_id

    def _tidy(self) -> None:
        with self.lock:
            for file_id, (target, at) in list(self._waiting.items()):
                if self.clock() - at > WAITING_S:
                    target.unlink(missing_ok=True)
                    del self._waiting[file_id]

    def add(self, file_id: Any, name: Any = None) -> dict[str, Any]:
        """Take an uploaded file into the library. The file's own first bytes decide what it is."""
        with self.lock:
            waiting = self._waiting.pop(file_id, None) if isinstance(file_id, str) else None
            if waiting is None:
                raise HubError("upload_failed", "that upload is not here any more: send the file again")
            source = waiting[0]
            try:
                if len(self.records) >= self.lib.MAX_MEDIA:
                    raise HubError("upload_failed", f"too many uploads (the limit is {self.lib.MAX_MEDIA}): delete some first")
                media_id = self.lib.new_id(set(self.records))
                try:
                    made = self.lib.ingest(source, self.folder, media_id)
                except ValueError as e:
                    raise HubError("upload_failed", str(e)) from None
                except OSError:
                    raise HubError("upload_failed", "the mirror could not keep that file") from None
            finally:
                source.unlink(missing_ok=True)
            text = " ".join(str(name or "").split())[:NAME_MAX] or ("Picture" if made["kind"] == "image" else "Video")
            record = {**made, "name": text, "created": _iso(self.clock())}
            self.records[media_id] = record
            self._save()
            return self.public(record)

    def users(self, media_id: str) -> list[str]:
        """Names of the saved panes that use this file (a picture or video widget, or an art pond's cut-outs)."""
        found = []
        with self.hub.lock:
            for pane in self.hub.panes.values():
                for w in pane.get("widgets", []):
                    options = w.get("options") or {}
                    pieces = options.get("pieces") if isinstance(options.get("pieces"), list) else []
                    if options.get("media") == media_id or any(isinstance(p, dict) and p.get("media") == media_id for p in pieces):
                        found.append(pane.get("name", pane.get("id", "")))
                        break
        return found

    def delete(self, media_id: Any) -> None:
        with self.lock:
            record = self.records.get(media_id) if self.lib.is_valid_id(media_id) else None
            if record is None:
                raise HubError("not_found", "there is no such upload")
            users = self.users(media_id)
            if users:
                raise HubError("in_use", "it is used on " + ", ".join(f'"{n}"' for n in users[:5]) + ": choose something else there first")
            del self.records[media_id]
            self._save()
            try:
                os.unlink(self.folder / f"{record['id']}.{record['ext']}")
            except OSError:
                pass

    def slideshow(self, name: Any = None) -> dict[str, Any]:
        """A slideshow's photos: here, the uploaded pictures, newest first (with `name`, only that one)."""
        with self.lock:
            pictures = [r for r in sorted(self.records.values(), key=lambda r: r["created"], reverse=True) if r["kind"] == "image"]
            if name:
                pictures = [r for r in pictures if r["name"] == name or r["id"] == name]
                if not pictures:
                    return {"items": [], "count": 0, "problem": "photo_not_found"}
            return {"items": [self.url(r["id"]) for r in pictures], "names": [r["name"] for r in pictures], "count": len(pictures)}
