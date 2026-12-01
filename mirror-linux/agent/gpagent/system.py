"""What the agent reads from Linux itself: memory, the browser's memory, the board, the backlight, the network address.

Everything goes through `Paths`, so tests can hand it fake /proc and /sys files.
"""
from __future__ import annotations

import socket
from pathlib import Path
from typing import Any

from .paths import Paths

BROWSER_NAMES = ("chromium", "chrome", "cage", "cog", "WPEWebProcess", "firefox")


def _meminfo(paths: Paths) -> dict[str, int]:
    out: dict[str, int] = {}
    try:
        for line in paths.meminfo.read_text().splitlines():
            name, _, rest = line.partition(":")
            parts = rest.split()
            if parts and parts[0].isdigit():
                out[name.strip()] = int(parts[0])            # kB
    except OSError:
        pass
    return out


def _pss_kb(proc_dir: Path) -> int | None:
    """A process's real memory share (Pss), from smaps_rollup. None if it can't be read."""
    try:
        for line in (proc_dir / "smaps_rollup").read_text().splitlines():
            if line.startswith("Pss:"):
                return int(line.split()[1])
    except (OSError, ValueError, IndexError):
        return None
    return None


def browser_processes(paths: Paths, limit: int = 12) -> list[dict[str, Any]]:
    found = []
    try:
        entries = [p for p in paths.proc.iterdir() if p.name.isdigit()]
    except OSError:
        return []
    for p in entries:
        try:
            name = (p / "comm").read_text().strip()
        except OSError:
            continue
        if not any(name.startswith(b) for b in BROWSER_NAMES):
            continue
        kb = _pss_kb(p)
        if kb is not None:
            found.append({"name": name, "pss_mb": round(kb / 1024)})
    found.sort(key=lambda x: -x["pss_mb"])
    return found[:limit]


def memory(paths: Paths, own_pss_kb: int | None, presence_enabled: bool) -> dict[str, Any]:
    """The same fields as the Android app's memory block, so Home Assistant's memory readout works unchanged.
    "app" = this agent, "engine" = the browser's processes."""
    mi = _meminfo(paths)
    procs = browser_processes(paths)
    engine_mb = sum(p["pss_mb"] for p in procs)
    app_mb = round((own_pss_kb or 0) / 1024)
    total, avail = mi.get("MemTotal", 0) // 1024, mi.get("MemAvailable", 0) // 1024
    threshold = max(64, total // 20)           # Linux has no Android "low memory" line: call it low under 5% (at least 64 MB)
    return {
        "total_mb": total,
        "available_mb": avail,
        "low_memory": bool(total) and avail < threshold,
        "threshold_mb": threshold,
        "free_mb": mi.get("MemFree", 0) // 1024,
        "cached_mb": mi.get("Cached", 0) // 1024,
        "app_pss_mb": app_mb,
        "engine_pss_mb": engine_mb,
        "app_total_pss_mb": app_mb + engine_mb,
        "processes": [{"name": "glass-panes-agent", "pss_mb": app_mb}] + procs,
        "presence_enabled": presence_enabled,
    }


def own_pss_kb(paths: Paths) -> int | None:
    return _pss_kb(paths.proc / "self")


def board(paths: Paths) -> str:
    """The chip family, like the Android app's "msm8916": 'imx8mm' on the NXP Lululemon board, 'unknown' when it can't tell."""
    try:
        compatible = (paths.device_model.parent / "compatible").read_bytes().decode(errors="replace")
    except OSError:
        compatible = ""
    if "imx8mm" in compatible:
        return "imx8mm"
    try:
        model = paths.device_model.read_bytes().rstrip(b"\x00").decode(errors="replace")
    except OSError:
        return "unknown"
    return "imx8mm" if "lululemon Mirror V1.1" in model else "unknown"


def local_address() -> str:
    """The mirror's address on the home network, for the pairing screen. '' when it can't tell. Sends nothing."""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.0.2.1", 9))              # a reserved documentation address: picks the outgoing interface only
            addr = s.getsockname()[0]
        return "" if addr.startswith("127.") else addr
    except OSError:
        return ""


class Backlight:
    """The screen light, 0-100 (LemonadeMirror's own scale; 0 = off). Needs write access: the installer adds a udev rule."""

    def __init__(self, paths: Paths):
        self.dir = paths.backlight

    def available(self) -> bool:
        return (self.dir / "brightness").exists()

    def max(self) -> int:
        try:
            return int((self.dir / "max_brightness").read_text().strip())
        except (OSError, ValueError):
            return 100

    def get_percent(self) -> int:
        try:
            raw = int((self.dir / "brightness").read_text().strip())
        except (OSError, ValueError):
            return -1
        return round(raw * 100 / max(1, self.max()))

    def set_percent(self, pct: float) -> bool:
        pct = max(0, min(100, pct))
        try:
            (self.dir / "brightness").write_text(str(round(pct * self.max() / 100)))
            return True
        except OSError:
            return False
