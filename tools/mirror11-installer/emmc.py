"""The Mirror 1.1's eMMC as a USB disk (U-Boot `ums 0 mmc 2`): find it, check it, back it up, write and read back."""
from __future__ import annotations

import binascii
import hashlib
import json
import os
import platform
import plistlib
import struct
import subprocess
import uuid

from mirror11 import PARTITIONS

SECTOR = 512
CHUNK = 4 * 1024 * 1024
ENV_OFFSET, ENV_SIZE = 4 * 1024 * 1024, 4096          # U-Boot's saved settings on this board (jmurzy, LemonadeMirror)
KERNEL_ADDR, DTBO_ADDR, RAMDISK_ADDR = 0x40480000, 0x43000000, 0x44800000


class DiskError(Exception):
    pass


# ---- finding the disk ----

def candidates() -> list[tuple[str, int, str]]:
    """(path, bytes, description) for USB disks of 12 to 17 GB."""
    out = []
    system = platform.system()
    if system == "Windows":
        ps = "Get-Disk | Where-Object BusType -eq USB | Select-Object Number,Size,FriendlyName | ConvertTo-Json"
        raw = subprocess.run(["powershell", "-NoProfile", "-Command", ps], capture_output=True, text=True).stdout.strip()
        disks = json.loads(raw) if raw else []
        for d in disks if isinstance(disks, list) else [disks]:
            out.append((rf"\\.\PhysicalDrive{d['Number']}", int(d["Size"]), d.get("FriendlyName") or ""))
    elif system == "Darwin":
        info = plistlib.loads(subprocess.run(["diskutil", "list", "-plist", "external", "physical"], capture_output=True).stdout)
        for disk in info.get("WholeDisks", []):
            d = plistlib.loads(subprocess.run(["diskutil", "info", "-plist", disk], capture_output=True).stdout)
            out.append((f"/dev/r{disk}", int(d.get("TotalSize", 0)), d.get("MediaName", "")))
    else:
        for name in sorted(os.listdir("/sys/block")):
            if not name.startswith("sd"):
                continue
            with open(f"/sys/block/{name}/size") as f:
                size = int(f.read()) * SECTOR
            model = ""
            try:
                with open(f"/sys/block/{name}/device/model") as f:
                    model = f.read().strip()
            except OSError:
                pass
            out.append((f"/dev/{name}", size, model))
    return [c for c in out if 12e9 <= c[1] <= 17e9]


def release(path: str) -> None:
    """Keep the computer's own system off the disk while we use it."""
    system = platform.system()
    if system == "Windows":
        n = path.rsplit("PhysicalDrive", 1)[1]
        subprocess.run(["powershell", "-NoProfile", "-Command", f"Set-Disk -Number {n} -IsOffline $true"], capture_output=True)
    elif system == "Darwin":
        subprocess.run(["diskutil", "unmountDisk", path.replace("/dev/rdisk", "/dev/disk")], capture_output=True)
    else:
        with open("/proc/mounts") as f:
            mounted = [line.split()[0] for line in f if line.startswith(path)]
        for dev in mounted:
            subprocess.run(["umount", dev], capture_output=True)
        with open("/proc/mounts") as f:
            if any(line.startswith(path) for line in f):
                raise DiskError(f"{path} has partitions this computer won't let go of. Unmount them and run again.")


def give_back(path: str) -> None:
    if platform.system() == "Windows":
        n = path.rsplit("PhysicalDrive", 1)[1]
        subprocess.run(["powershell", "-NoProfile", "-Command", f"Set-Disk -Number {n} -IsOffline $false"], capture_output=True)


# ---- reading ----

def read_at(f, offset: int, length: int) -> bytes:
    """Whole sectors only (Windows and macOS raw disks refuse less)."""
    start = offset - offset % SECTOR
    f.seek(start)
    want = -(-(offset + length - start) // SECTOR) * SECTOR
    data = f.read(want)
    return data[offset - start: offset - start + length]


def read_gpt(f) -> dict:
    header = read_at(f, SECTOR, SECTOR)
    if header[:8] != b"EFI PART":
        raise DiskError("no partition table: this isn't the mirror's storage")
    hsize = struct.unpack_from("<I", header, 12)[0]
    check = bytearray(header[:hsize])
    check[16:20] = b"\0\0\0\0"
    if binascii.crc32(bytes(check)) != struct.unpack_from("<I", header, 16)[0]:
        raise DiskError("the partition table's checksum is wrong")
    lba, count, size = struct.unpack_from("<QII", header, 72)
    table = read_at(f, lba * SECTOR, count * size)
    if binascii.crc32(table) != struct.unpack_from("<I", header, 88)[0]:
        raise DiskError("the partition table's checksum is wrong")
    parts = {}
    for i in range(count):
        e = table[i * size:(i + 1) * size]
        if e[:16] == b"\0" * 16:
            continue
        first, last = struct.unpack_from("<QQ", e, 32)
        name = e[56:128].decode("utf-16-le").split("\0")[0]
        parts[name] = {"first": first, "sectors": last - first + 1, "guid": str(uuid.UUID(bytes_le=e[16:32]))}
    parts["_disk_bytes"] = (struct.unpack_from("<Q", header, 32)[0] + 1) * SECTOR
    return parts


def check_board(f) -> dict:
    parts = read_gpt(f)
    names = [n for n in parts if not n.startswith("_")]
    if names != PARTITIONS:
        raise DiskError("the partitions differ from the tested Mirror 1.1: " + ", ".join(names))
    if min(p["first"] for n, p in parts.items() if not n.startswith("_")) * SECTOR < ENV_OFFSET + ENV_SIZE:
        raise DiskError("a partition overlaps U-Boot's saved settings at 4 MiB")
    if read_at(f, parts["boot_a"]["first"] * SECTOR, 8) != b"ANDROID!":
        raise DiskError("boot_a doesn't hold an Android boot image")
    if read_at(f, parts["vbmeta_a"]["first"] * SECTOR, 4) != b"AVB0":
        raise DiskError("vbmeta_a doesn't hold vbmeta")
    return parts


def read_part(f, parts: dict, name: str) -> bytes:
    p = parts[name]
    return read_at(f, p["first"] * SECTOR, p["sectors"] * SECTOR)


def boot_image_length(img: bytes) -> int:
    """A boot image's real length (the partition is bigger)."""
    page = struct.unpack_from("<I", img, 36)[0]
    sizes = struct.unpack_from("<I", img, 8)[0], struct.unpack_from("<I", img, 16)[0], struct.unpack_from("<I", img, 24)[0], \
        struct.unpack_from("<I", img, 1632)[0]
    return page + sum(-(-s // page) * page for s in sizes)


def dtbo_fdt(dtbo: bytes) -> tuple[int, int]:
    """(offset, size) of the one device tree in dtbo_a (Android DT table)."""
    magic, _total, _hsize, esize, count, eoff = struct.unpack_from(">6I", dtbo, 0)
    if magic != 0xD7B7AB1E or count != 1:
        raise DiskError("dtbo_a isn't the single-tree table the tested Mirror 1.1 has")
    size, offset = struct.unpack_from(">II", dtbo, eoff)
    if dtbo[offset:offset + 4] != b"\xd0\x0d\xfe\xed":
        raise DiskError("dtbo_a's device tree is damaged")
    return offset, size


# ---- backup and writing ----

def backup_whole(f, out_path: str, disk_bytes: int, progress=print) -> str:
    digest = hashlib.sha256()
    f.seek(0)
    left = disk_bytes - disk_bytes % SECTOR
    with open(out_path, "wb") as out:
        while left:
            chunk = f.read(min(CHUNK, left))
            if not chunk:
                raise DiskError("the disk ended early")
            out.write(chunk)
            digest.update(chunk)
            left -= len(chunk)
            progress(f"\r  {left >> 20} MiB left   ", end="", flush=True)
    progress("\n  checking the backup file...")
    check = hashlib.sha256()
    with open(out_path, "rb") as fh:
        for chunk in iter(lambda: fh.read(CHUNK), b""):
            check.update(chunk)
    if check.hexdigest() != digest.hexdigest():
        raise DiskError("the backup file doesn't match the disk. Check there's enough free space and try again.")
    with open(out_path + ".sha256", "w", encoding="utf-8") as fh:
        fh.write(f"{digest.hexdigest()}  {os.path.basename(out_path)}\n")
    return digest.hexdigest()


def restore_whole(f, image_path: str, progress=print) -> int:
    """Writes the backup back, only the 4 MiB pieces that differ, each read back. Returns bytes written."""
    written, at = 0, 0
    with open(image_path, "rb") as src:
        for chunk in iter(lambda: src.read(CHUNK), b""):
            f.seek(at)
            if f.read(len(chunk)) != chunk:
                write_verify(f, at, chunk, f"piece at {at >> 20} MiB")
                written += len(chunk)
            at += len(chunk)
            progress(f"\r  {at >> 20} MiB checked   ", end="", flush=True)
    progress("")
    return written


def write_verify(f, offset: int, data: bytes, label: str) -> None:
    if offset % SECTOR:
        raise DiskError(f"internal: {label} isn't sector-aligned")
    padded = data + b"\0" * (-len(data) % SECTOR)
    f.seek(offset)
    f.write(padded)
    f.flush()
    try:
        os.fsync(f.fileno())
    except OSError:
        pass
    if read_at(f, offset, len(padded)) != padded:
        raise DiskError(f"{label} didn't read back as written. Don't restart the mirror; run the installer again.")


# ---- U-Boot settings ----

def parse_env(block: bytes):
    if len(block) != ENV_SIZE or struct.unpack("<I", block[:4])[0] != binascii.crc32(block[4:]) & 0xFFFFFFFF:
        return None
    end = block.find(b"\0\0", 4)
    env = {}
    for line in block[4:end].split(b"\0"):
        if b"=" in line:
            k, v = line.split(b"=", 1)
            env[k.decode()] = v.decode()
    return env


def make_env(env: dict) -> bytes:
    data = b"".join(f"{k}={v}".encode() + b"\0" for k, v in env.items()) + b"\0"
    if len(data) > ENV_SIZE - 4:
        raise DiskError("U-Boot's settings don't fit in 4 KB")
    data = data.ljust(ENV_SIZE - 4, b"\0")
    return struct.pack("<I", binascii.crc32(data) & 0xFFFFFFFF) + data


def boot_env(defaults: dict, *, boot_b_lba: int, page: int, kernel_size: int, ramdisk_offset: int, ramdisk_size: int,
             dtbo_lba: int, fdt_offset: int, fdt_size: int, args: str) -> dict:
    """U-Boot's own settings (from printenv) plus a start command that boots Magisk from boot_b with stock Android."""
    sec = lambda n: -(-n // SECTOR)
    fdt = DTBO_ADDR + fdt_offset
    if fdt_offset % 4 or ramdisk_offset % SECTOR or page % SECTOR:
        raise DiskError("internal: unaligned boot pieces")
    env = {k: v for k, v in defaults.items() if k not in ("bootcmd", "bootargs", "gp_args")}
    env["gp_args"] = args
    env["bootcmd"] = "; ".join([
        "mmc dev 2",
        f"mmc read 0x{KERNEL_ADDR:x} 0x{boot_b_lba + page // SECTOR:x} 0x{sec(kernel_size):x}",
        f"mmc read 0x{DTBO_ADDR:x} 0x{dtbo_lba:x} 0x{sec(fdt_offset + fdt_size):x}",
        f"mmc read 0x{RAMDISK_ADDR:x} 0x{boot_b_lba + ramdisk_offset // SECTOR:x} 0x{sec(ramdisk_size):x}",
        f"fdt addr 0x{fdt:x}",
        "fdt resize 0x4000",
        "setenv bootargs ${gp_args} androidboot.serialno=${serial#}",
        f"booti 0x{KERNEL_ADDR:x} 0x{RAMDISK_ADDR:x}:0x{ramdisk_size:x} 0x{fdt:x}",
    ])
    return env
