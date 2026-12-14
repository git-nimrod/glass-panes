"""
Magisk patch of the mirror's own boot_a image, on the computer.

Follows Glassworks' clean-room bootpatch spec (MIT, docs/research/kiln-cleanroom/bootpatch-spec.md in GlassworksHQ/glassworks),
which Glassworks ran on a real Mirror 1.1: Android boot header v1, gzip cpio ramdisk, Magisk v31.1 arm64-v8a binaries from the
official APK (downloaded and checked by SHA-256, never shipped by us). xz here is plain LZMA2 with a CRC32 check, which Magisk reads;
it is not byte-identical to magiskboot's output and doesn't need to be.
"""
from __future__ import annotations

import gzip
import hashlib
import lzma
import struct
import zipfile

MAGISK_URL = "https://github.com/topjohnwu/Magisk/releases/download/v31.1/Magisk-v31.1.apk"
MAGISK_SHA256 = "89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7"
S_IFDIR, S_IFREG = 0o040000, 0o100000


class PatchError(Exception):
    pass


# ---- boot image header v1 ----

def _pages(n: int, page: int) -> int:
    return -(-n // page) * page


def read_boot(img: bytes) -> dict:
    if img[:8] != b"ANDROID!":
        raise PatchError("not an Android boot image")
    ksize, _, rsize, _, ssize, _, _, page, version = struct.unpack_from("<9I", img, 8)
    if version != 1 or page not in (2048, 4096):
        raise PatchError(f"expected a header v1 boot image (got v{version}, page {page})")
    dsize = struct.unpack_from("<I", img, 1632)[0]
    blocks, at = [], page
    for size in (ksize, rsize, ssize, dsize):
        if at + size > len(img):
            raise PatchError("the boot image is cut short")
        blocks.append(img[at:at + size])
        at += _pages(size, page)
    return {"header": bytearray(img[:page]), "page": page, "kernel": blocks[0], "ramdisk": blocks[1],
            "second": blocks[2], "dtbo": blocks[3]}


def write_boot(b: dict) -> bytes:
    page, h = b["page"], bytearray(b["header"])
    layout = [b["kernel"], b["ramdisk"], b["second"], b["dtbo"]]
    struct.pack_into("<I", h, 8, len(layout[0]))
    struct.pack_into("<I", h, 16, len(layout[1]))
    struct.pack_into("<I", h, 24, len(layout[2]))
    struct.pack_into("<I", h, 1632, len(layout[3]))
    out = bytearray(h)
    offsets = []
    for blk in layout:
        offsets.append(len(out) if blk else 0)
        out += blk + b"\0" * (_pages(len(blk), page) - len(blk))
    struct.pack_into("<Q", h, 1636, offsets[3])
    sha = hashlib.sha1()
    for blk in layout:
        sha.update(blk)
        sha.update(struct.pack("<I", len(blk)))
    h[576:608] = sha.digest().ljust(32, b"\0")
    out[:page] = h
    return bytes(out)


def ramdisk_offset(b: dict) -> int:
    """Where the ramdisk starts in the written image (bytes)."""
    return b["page"] + _pages(len(b["kernel"]), b["page"])


# ---- cpio newc ----

def read_cpio(data: bytes) -> dict:
    entries, at = {}, 0
    while at + 110 <= len(data):
        if data[at:at + 6] != b"070701":
            raise PatchError("damaged ramdisk (cpio)")
        f = [int(data[at + 6 + i * 8: at + 14 + i * 8], 16) for i in range(13)]
        mode, uid, gid, fsize, rmaj, rmin, nsize = f[1], f[2], f[3], f[6], f[9], f[10], f[11]
        name_at = at + 110
        name = data[name_at:name_at + nsize - 1].decode("utf-8")
        data_at = (name_at + nsize + 3) & ~3
        body = data[data_at:data_at + fsize]
        at = (data_at + fsize + 3) & ~3
        if name == "TRAILER!!!":
            break
        entries[name] = {"mode": mode, "uid": uid, "gid": gid, "rdev": (rmaj, rmin), "data": body}
    return entries


def write_cpio(entries: dict) -> bytes:
    out, ino = bytearray(), 300000

    def one(name, mode, uid, gid, rdev, body, nlink=1):
        nonlocal out
        n = name.encode("utf-8") + b"\0"
        fields = [ino, mode, uid, gid, nlink, 0, len(body), 0, 0, rdev[0], rdev[1], len(n), 0]
        out += b"070701" + "".join(f"{x:08x}" for x in fields).encode() + n
        out += b"\0" * (-len(out) % 4) + body
        out += b"\0" * (-len(out) % 4)

    for name in sorted(entries, key=lambda s: s.encode("utf-8")):
        e = entries[name]
        one(name, e["mode"], e["uid"], e["gid"], e["rdev"], e["data"])
        ino += 1
    one("TRAILER!!!", 0o755, 0, 0, (0, 0), b"")
    return bytes(out)


def _entry(kind: int, perm: int, data: bytes = b"") -> dict:
    return {"mode": kind | (perm & 0o7777), "uid": 0, "gid": 0, "rdev": (0, 0), "data": data}


def _xz(data: bytes) -> bytes:
    return lzma.compress(data, format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC32)


def elf_machine(d: bytes):
    if len(d) < 20 or d[:4] != b"\x7fELF" or d[5] not in (1, 2):
        return None
    return int.from_bytes(d[18:20], "little" if d[5] == 1 else "big")


# ---- Magisk ----

def magisk_binaries(apk: bytes) -> dict:
    if hashlib.sha256(apk).hexdigest() != MAGISK_SHA256:
        raise PatchError("the Magisk APK is not the official v31.1 (SHA-256 differs)")
    import io
    with zipfile.ZipFile(io.BytesIO(apk)) as z:
        get = lambda n: z.read(f"lib/arm64-v8a/{n}")
        return {"magiskinit": get("libmagiskinit.so"), "magisk": get("libmagisk.so"), "initld": get("libinit-ld.so")}


def patch(boot_img: bytes, bins: dict, overlay: dict, preinit: str = "metadata") -> bytes:
    """boot_a with Magisk added and `overlay` ({path under overlay.d: (mode, bytes)}) placed. Stock images only."""
    b = read_boot(boot_img)
    if b["ramdisk"][:2] != b"\x1f\x8b":
        raise PatchError("expected a gzip ramdisk")
    rd = read_cpio(gzip.decompress(b["ramdisk"]))
    if any(n in rd for n in (".backup/.magisk", "init.magisk.rc", "overlay/init.magisk.rc")):
        raise PatchError("this boot image already has Magisk: use the stock boot_a")
    if any(n in rd for n in ("sbin/su", "sbin/launch_daemonsu.sh", "init.xposed.rc")):
        raise PatchError("this boot image was rooted by another tool: use the stock boot_a")
    init = rd.get("init")
    if init and init["mode"] & 0o170000 == S_IFREG and elf_machine(init["data"]) not in (None, elf_machine(bins["magiskinit"])):
        raise PatchError("Magisk ABI mismatch: the boot image is not arm64")
    original = dict(rd)
    rd["init"] = _entry(S_IFREG, 0o750, bins["magiskinit"])
    rd["overlay.d"] = _entry(S_IFDIR, 0o750)
    rd["overlay.d/sbin"] = _entry(S_IFDIR, 0o750)
    rd["overlay.d/sbin/magisk.xz"] = _entry(S_IFREG, 0o644, _xz(bins["magisk"]))
    rd["overlay.d/sbin/init-ld.xz"] = _entry(S_IFREG, 0o644, _xz(bins["initld"]))
    for path, (mode, data) in overlay.items():
        rd["overlay.d/" + path.strip("/")] = _entry(S_IFREG, mode, data)
    # back up what changed, so Magisk can restore stock
    rd[".backup"] = _entry(S_IFDIR, 0)
    for name in sorted(original, key=lambda s: s.encode()):
        was, now = original[name], rd.get(name)
        if now is not None and now["data"] == was["data"]:
            continue
        if was["mode"] & 0o170000 == S_IFREG:
            rd[f".backup/{name}.xz"] = dict(was, data=_xz(was["data"]))
        else:
            rd[f".backup/{name}"] = was
    added = sorted((n for n in rd if n not in original and not n.startswith(".backup")), key=lambda s: s.encode())
    if added:
        rd[".backup/.rmlist"] = _entry(S_IFREG, 0, b"".join(n.encode() + b"\0" for n in added))
    config = ["KEEPVERITY=true", "KEEPFORCEENCRYPT=true", "RECOVERYMODE=false", "VENDORBOOT=false",
              f"PREINITDEVICE={preinit}", f"SHA1={hashlib.sha1(boot_img).hexdigest()}"]
    rd[".backup/.magisk"] = _entry(S_IFREG, 0, "".join(l + "\n" for l in config).encode())
    b["ramdisk"] = gzip.compress(write_cpio(rd), compresslevel=9, mtime=0)
    return write_boot(b)
