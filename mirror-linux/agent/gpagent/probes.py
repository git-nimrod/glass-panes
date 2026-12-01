"""The two hardware checks, with the Android app's rules and answers (MicLevel.kt, BtLogic.kt).

/mic/test listens a few seconds and reports only HOW LOUD it was. The sound is measured chunk by chunk and thrown away: never stored,
sent or logged. /bluetooth/test listens a few seconds and reports only COUNTS. The addresses and names of nearby devices (other people's
phones, watches, earbuds) are counted in memory and forgotten when the test ends: never stored, logged or sent.
"""
from __future__ import annotations

import math
import re
import shutil
import subprocess
from array import array
from typing import Any, Callable, Iterable

SAMPLE_RATE = 16000
SILENT_DB = -60.0
MIC_SECONDS = range(1, 11)
BT_SECONDS = range(1, 16)


# ------------------------------------------------------------------ microphone
class Meter:
    def __init__(self) -> None:
        self.count = 0
        self.sum_squares = 0.0
        self.peak = 0
        self.zeros = 0

    def add(self, samples: Iterable[int]) -> None:
        for v in samples:
            self.sum_squares += v * v
            a = abs(v)
            if a > self.peak:
                self.peak = a
            if v == 0:
                self.zeros += 1
            self.count += 1

    def result(self) -> dict[str, Any]:
        if self.count == 0:
            return {"samples": 0, "rms_db": SILENT_DB, "peak_db": SILENT_DB, "zero_share": 0.0}
        return {"samples": self.count, "rms_db": to_db(math.sqrt(self.sum_squares / self.count)),
                "peak_db": to_db(float(self.peak)), "zero_share": self.zeros / self.count}


def to_db(amplitude: float) -> float:
    if amplitude <= 0:
        return SILENT_DB
    return max(SILENT_DB, min(0.0, 20 * math.log10(amplitude / 32768.0)))


def mic_verdict(r: dict[str, Any], seconds: int) -> str:
    if r["samples"] < SAMPLE_RATE * seconds // 2:
        return "the microphone gave far less sound than expected (it may be busy or blocked)"
    if r["zero_share"] > 0.999:
        return "the microphone is silent: every sample was zero (no working microphone, or it is muted)"
    if r["peak_db"] < -50.0:
        return "almost silent: the microphone works but hears nearly nothing (very quiet room, or a weak microphone)"
    if r["peak_db"] < -20.0:
        return "the microphone hears sound at a normal level"
    return "the microphone hears loud sound (or is clipping)"


def mic_test(seconds: int, run: Callable[..., Any] = subprocess.Popen) -> dict[str, Any]:
    if seconds not in MIC_SECONDS:
        return {"ok": False, "error": "use seconds from 1 to 10"}
    if not shutil.which("arecord") and run is subprocess.Popen:
        return {"ok": False, "error": "arecord is not installed (package alsa-utils)"}
    meter = Meter()
    proc = run(["arecord", "-q", "-D", "default", "-f", "S16_LE", "-r", str(SAMPLE_RATE), "-c", "1", "-d", str(seconds), "-t", "raw"],
               stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    try:
        while True:
            chunk = proc.stdout.read(3200)                       # 0.1 s
            if not chunk:
                break
            samples = array("h")
            samples.frombytes(chunk[: len(chunk) // 2 * 2])
            meter.add(samples)                                   # measured, then dropped
    finally:
        proc.wait(timeout=seconds + 5)
    r = meter.result()
    return {"ok": True, "seconds": seconds, "sample_rate": SAMPLE_RATE, "samples": r["samples"],
            "rms_db": round(r["rms_db"], 1), "peak_db": round(r["peak_db"], 1), "zero_share": round(r["zero_share"], 3),
            "verdict": mic_verdict(r, seconds)}


# ------------------------------------------------------------------ Bluetooth
_DEVICE = re.compile(r"Device ([0-9A-F]{2}(?::[0-9A-F]{2}){5})", re.IGNORECASE)
_RSSI = re.compile(r"RSSI: (?:0x[0-9a-f]+ )?\(?(-?\d+)\)?", re.IGNORECASE)


def count_scan(lines: Iterable[str]) -> tuple[int, int, int | None]:
    """(advertisements, devices heard, strongest RSSI) from `bluetoothctl` scan output. Addresses live only in this function."""
    seen: set[str] = set()
    ads, strongest = 0, None
    for line in lines:
        m = _DEVICE.search(line)
        if not m or not ("[NEW]" in line or "[CHG]" in line):
            continue
        ads += 1
        seen.add(m.group(1).upper())
        r = _RSSI.search(line)
        if r:
            v = int(r.group(1))
            strongest = v if strongest is None else max(strongest, v)
    return ads, len(seen), strongest


def bt_verdict(has_adapter: bool, became_on: bool, ads: int) -> str:
    if not has_adapter:
        return "this device has no Bluetooth adapter (or BlueZ is not running)"
    if not became_on:
        return "the adapter exists but would not turn on (check that the kiosk user may use Bluetooth: group bluetooth)"
    if ads == 0:
        return "Bluetooth turns on and scanning ran, but nothing was heard. Normal if no Bluetooth devices are within range"
    return "Bluetooth works and scanning hears nearby devices"


def _ctl(*args: str, timeout: float = 10) -> str:
    out = subprocess.run(["bluetoothctl", *args], capture_output=True, text=True, timeout=timeout, check=False)
    return out.stdout


def bluetooth_test(seconds: int, ctl: Callable[..., str] = _ctl) -> dict[str, Any]:
    if seconds not in BT_SECONDS:
        return {"ok": False, "error": "use seconds from 1 to 15"}
    if ctl is _ctl and not shutil.which("bluetoothctl"):
        return {"ok": False, "error": "bluetoothctl is not installed (package bluez)"}
    show = ctl("show")
    has_adapter = "Controller" in show
    was_on = "Powered: yes" in show
    became_on, turned_on = was_on, False
    if has_adapter and not was_on:
        ctl("power", "on")
        became_on = "Powered: yes" in ctl("show")
        turned_on = became_on
    ads = devices = 0
    strongest = None
    if became_on:
        out = ctl("--timeout", str(seconds), "scan", "on", timeout=seconds + 10)
        ads, devices, strongest = count_scan(out.splitlines())
    restored = False
    if turned_on:
        ctl("power", "off")                      # leave Bluetooth the way the test found it
        restored = True
    return {"ok": True, "adapter": has_adapter, "le_supported": has_adapter, "state_before": "on" if was_on else "off",
            "turned_on": turned_on, "scan_allowed": True, "scan_seconds": seconds, "advertisements": ads, "devices_heard": devices,
            "strongest_rssi": strongest, "restored_off": restored, "verdict": bt_verdict(has_adapter, became_on, ads)}
