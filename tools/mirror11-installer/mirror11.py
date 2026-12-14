#!/usr/bin/env python3
"""
Lemon Glass Panes on Mirror 1.1 (NXP, stock Android 10): installer, step 1.

  check     Read-only board check over the 1.8 V A53_UART serial console: stops U-Boot, runs only read commands,
            says PASS or STOP, saves a log with the serial number and GUIDs removed.
  bootargs  Prints the kernel command line for a stock-Android boot with a fresh /data (software keymaster),
            from your own vbmeta_a.img. Opens nothing.

  install   Backs up the eMMC, tests in RAM, then installs (asks you to type INSTALL first). See install11.py.
  undo      Writes a backup back (asks you to type UNDO first).

EXPERIMENTAL: not yet tried on a real Mirror 1.1. Guide: docs/mirror-app/install-android-mirror-1.1.md.
Boot values from Glassworks PR 2120 (MIT), checked on a real Mirror 1.1.
"""
from __future__ import annotations

import argparse
import hashlib
import os
import re
import struct
import sys
import time
from pathlib import Path

PROMPT = "u-boot=>"
UBOOT_VERSION = "2020.04-00004-gfbe316d"
PARTITIONS = ["dtbo_a", "dtbo_b", "boot_a", "boot_b", "misc", "metadata", "presistdata", "super",
              "userdata", "fbmisc", "vbmeta_a", "vbmeta_b"]
READ_ONLY = ("version", "printenv", "mmc part", "mmc dev 2", "lock_status", "hab_status")
RAM_ONLY = (r"mmc dev 2", r"mmc read 0x[0-9a-f]+ 0x[0-9a-f]+ 0x[0-9a-f]+", r"fdt addr 0x[0-9a-f]+", r"fdt header",
            r"fdt resize 0x[0-9a-f]+", r"setenv gp_a[1-4] '[^';$&|]*'", r'setenv bootargs "\$\{gp_a1\} \$\{gp_a2\} \$\{gp_a3\} \$\{gp_a4\}"',
            r"printenv bootargs")


# Keep PROMPT, UBOOT_VERSION, PARTITIONS and READ_ONLY in step with install-mirror11.ps1 (a test compares them).

# ---- boot values ----

def vbmeta_digest(data: bytes) -> tuple[int, str]:
    """Size and SHA-256 of the AVB0 structure at the start of vbmeta_a, as androidboot.vbmeta.* wants them."""
    if len(data) < 256 or data[:4] != b"AVB0":
        raise ValueError("not a vbmeta image (no AVB0 at the start)")
    auth, aux = struct.unpack_from(">QQ", data, 12)
    total = 256 + auth + aux
    if total > len(data):
        raise ValueError("vbmeta image is cut short")
    return total, hashlib.sha256(data[:total]).hexdigest()


def bootargs(*, serialno: str | None, vbmeta_partuuid: str, vbmeta_size: int, vbmeta_sha256: str, cma: str = "800M@0x400M-0xb80M") -> str:
    """Stock Android 10 from slot _a, unlocked (orange), software keymaster so a fresh /data opens."""
    return " ".join([
        "console=ttymxc1,115200 earlycon=ec_imx6q,0x30890000,115200",
        "init=/init androidboot.console=ttymxc1 androidboot.hardware=freescale",
        "firmware_class.path=/vendor/firmware loop.max_part=7 transparent_hugepage=never",
        "androidboot.lcd_density=240 androidboot.primary_display=imx-drm androidboot.wificountrycode=US",
        f"cma={cma} buildvariant=user androidboot.soc_type=imx8mm androidboot.boot_device_root=mmcblk2",
        "androidboot.bootreason=cold,powerkey",
        *([f"androidboot.serialno={serialno}"] if serialno else []),
        "androidboot.verifiedbootstate=orange androidboot.flash.locked=0 androidboot.slot_suffix=_a",
        "androidboot.force_normal_boot=1 androidboot.keystore=software",
        f"androidboot.vbmeta.device=PARTUUID={vbmeta_partuuid} androidboot.vbmeta.avb_version=1.1",
        "androidboot.vbmeta.device_state=unlocked androidboot.vbmeta.hash_alg=sha256",
        f"androidboot.vbmeta.size={vbmeta_size} androidboot.vbmeta.digest={vbmeta_sha256}",
    ])


# ---- U-Boot over serial ----

class UBoot:
    """A U-Boot console that refuses anything but read commands."""

    def __init__(self, port, char_delay: float = 0.004):
        self.port = port
        self.char_delay = char_delay
        self.log: list[str] = []

    def _read(self) -> str:
        data = self.port.read(self.port.in_waiting or 1)
        text = data.decode("utf-8", errors="replace") if data else ""
        if text:
            self.log.append(text)
        return text

    def wait_prompt(self, timeout: float, poke: bool = False) -> str:
        buf, end, last = "", time.monotonic() + timeout, 0.0
        while time.monotonic() < end:
            if poke and time.monotonic() - last >= 0.15:
                self.port.write(b"\r")
                last = time.monotonic()
            buf += self._read()
            if PROMPT in buf:
                return buf
        raise TimeoutError("no u-boot=> prompt")

    def _send(self, cmd: str) -> None:
        while self.port.in_waiting:
            self._read()
        for b in cmd.encode("ascii"):
            self.port.write(bytes([b]))
            time.sleep(self.char_delay)
        self.port.write(b"\r")

    def run(self, cmd: str, timeout: float = 15.0) -> str:
        if not any(cmd == r or cmd.startswith(r + " ") for r in READ_ONLY) or any(c in cmd for c in ";&|$"):
            raise PermissionError(f"refusing a command that is not on the read-only list: {cmd}")
        self._send(cmd)
        return self.wait_prompt(timeout)

    # The only other things it ever sends. The installer writes through the USB disk, never with saveenv or mmc write.
    def ums(self) -> None:
        """Shows the eMMC to the computer as a USB disk until stop_ums()."""
        self._send("ums 0 mmc 2")

    def stop_ums(self) -> str:
        self.port.write(b"\x03")
        return self.wait_prompt(15)

    def reset(self) -> None:
        self._send("reset")

    # RAM test boot (as Glassworks did it): loads stock pieces into RAM, sets bootargs in RAM only, stages a ramdisk
    # over fastboot and boots it. Nothing here can write the eMMC or save U-Boot's settings.
    def ram(self, cmd: str, timeout: float = 30.0) -> str:
        if not any(re.fullmatch(p, cmd) for p in RAM_ONLY):
            raise PermissionError(f"refusing a command that is not on the RAM-only list: {cmd}")
        self._send(cmd)
        return self.wait_prompt(timeout)

    def fastboot(self) -> None:
        """U-Boot's fastboot gadget, to receive the test ramdisk into RAM (0x44800000). Ctrl+C ends it."""
        self._send("fastboot usb 0")

    def booti(self, cmd: str) -> None:
        if not re.fullmatch(r"booti 0x[0-9a-f]+ 0x[0-9a-f]+:0x[0-9a-f]+ 0x[0-9a-f]+", cmd):
            raise PermissionError(f"refusing: {cmd}")
        self._send(cmd)


def judge(outputs: dict[str, str]) -> tuple[bool, list[str]]:
    """PASS only for the U-Boot and partition table seen on the tested Mirror 1.1."""
    notes, ok = [], True
    if UBOOT_VERSION not in outputs.get("version", ""):
        ok = False
        notes.append(f"U-Boot is not {UBOOT_VERSION}")
    found = re.findall(r'"([a-z_0-9]+)"', outputs.get("mmc part", ""))
    if found != PARTITIONS:
        ok = False
        notes.append("partition table differs: " + ", ".join(found or ["none read"]))
    if "Secure boot enabled" not in outputs.get("hab_status", ""):
        notes.append("hab_status did not say Secure boot enabled (expected on stock)")
    return ok, notes


def redact(text: str) -> str:
    text = re.sub(r"(serial#=)\S+", r"\1[removed]", text)
    text = re.sub(r"(androidboot\.serialno=)\S+", r"\1[removed]", text)
    text = re.sub(r"\b[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}\b", "[mac]", text)
    return re.sub(r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b", "[guid]", text)


def check(port, log_path: Path, wait: float = 60) -> bool:
    ub = UBoot(port)
    print("Plug the mirror's power in now. Waiting for U-Boot (60 s)...")
    try:
        ub.wait_prompt(wait, poke=True)
        outputs = {cmd: ub.run(cmd) for cmd in ("version", "mmc dev 2", "mmc part", "lock_status", "hab_status")}
    except TimeoutError:
        print("No u-boot=> prompt. Check the wiring (TX/RX crossed, 1.8 V) and try again.")
        return False
    finally:
        log_path.write_text(redact("".join(ub.log)), encoding="utf-8")
    ok, notes = judge(outputs)
    print("PASS: this is the Mirror 1.1 we know." if ok else "STOP: this board differs. Don't go on; send the log.")
    for n in notes:
        print(" -", n)
    print(f"Log: {log_path}")
    print("Unplug the mirror's power and plug it back in to go back to Android.")
    return ok


def pick_port() -> str:
    from serial.tools import list_ports  # type: ignore
    ports = list(list_ports.comports())
    if not ports:
        raise SystemExit("No serial adapter found. Plug it in and try again.")
    for i, p in enumerate(ports, 1):
        print(f"  {i}. {p.device}  {p.description}")
    if len(ports) == 1:
        return ports[0].device
    return ports[int(input("Which one? ")) - 1].device


def open_port(name: str | None):
    try:
        import serial  # type: ignore
    except ImportError:
        raise SystemExit("Needs pyserial: pip install pyserial")
    return serial.Serial(name or pick_port(), 115200, timeout=0.1, xonxoff=False, rtscts=False, dsrdtr=False)


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Lemon Glass Panes on Mirror 1.1")
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("check", help="read-only board check over the serial console")
    c.add_argument("--port")
    c.add_argument("--log", type=Path, default=Path.home() / "mirror11-check.log")
    b = sub.add_parser("bootargs", help="print the kernel command line")
    b.add_argument("--vbmeta", type=Path, required=True)
    b.add_argument("--partuuid", default="<vbmeta_a PARTUUID>")
    b.add_argument("--serialno", default="${serial#}")
    i = sub.add_parser("install", help="back up, then install (asks you to type INSTALL first)")
    i.add_argument("--port")
    i.add_argument("--backup-dir")
    i.add_argument("--magisk-apk")
    i.add_argument("--app-apk")
    i.add_argument("--wifi-ssid")
    i.add_argument("--wifi-hidden", action="store_true")
    i.add_argument("--setup-only", action="store_true", help="only the after-boot steps on a mirror that already started")
    i.add_argument("--tools-dir", default=str(Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "lemonglass"))
    u = sub.add_parser("undo", help="write a backup back (asks you to type UNDO first)")
    u.add_argument("--port")
    u.add_argument("--backup", required=True, help="the mirror11-emmc.img that install made")
    a = ap.parse_args(argv)
    if a.cmd == "bootargs":
        size, digest = vbmeta_digest(a.vbmeta.read_bytes())
        print(bootargs(serialno=a.serialno, vbmeta_partuuid=a.partuuid, vbmeta_size=size, vbmeta_sha256=digest))
        return 0
    if a.cmd in ("install", "undo"):
        import install11
        try:
            if a.cmd == "undo":
                return install11.undo(a)
            if a.setup_only:
                install11.g1.need_tools(Path(a.tools_dir))
                install11.after_boot(a, {"flashed": True, "wifi_in_image": False, "launcher_free": True, "ssid": a.wifi_ssid})
                return 0
            return install11.install(a)
        except (install11.Stop, install11.emmc.DiskError, install11.bootpatch.PatchError) as e:
            install11.say(f"\nSTOP: {e}", "red")
            return 1
    with open_port(a.port) as port:
        return 0 if check(port, a.log) else 1


if __name__ == "__main__":
    sys.exit(main())
