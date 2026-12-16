"""What the agent reads from Linux itself: memory, the browser's memory, the board, the backlight, the network address.

Everything goes through `Paths`, so tests can hand it fake /proc and /sys files.
"""
from __future__ import annotations

import json
import os
import re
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


NET_WATCH_FIELDS = {"online": bool, "seen_online": bool, "down_s": int, "tries": int, "drops": int, "last_step": str,
                    "reconnect": bool, "reboot_after_min": int}


def network_watch(paths: Paths) -> dict[str, Any] | None:
    """What the network watchdog (gp-netwatch.service) last wrote: whether the mirror is on the network, how often it dropped off
    since it started and what was tried. None when the watchdog is not installed (an install from before it existed) or not running.
    Only the known fields with the right types are passed on."""
    try:
        raw = json.loads(paths.net_watch_state.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if not isinstance(raw, dict):
        return None
    return {k: (raw[k][:40] if kind is str else raw[k]) for k, kind in NET_WATCH_FIELDS.items() if type(raw.get(k)) is kind}


GPU_FLAGS = ("--use-gl=", "--use-angle=", "--disable-gpu", "--in-process-gpu", "--ozone-platform=")


def _cmdline(proc_dir: Path) -> list[str]:
    try:
        return [a for a in (proc_dir / "cmdline").read_bytes().decode("utf-8", "replace").split("\0") if a]
    except OSError:
        return []


def _browser_dirs(paths: Paths) -> list[tuple[Path, str]]:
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
        found.append((p, name))
    return found


def browser_gpu(paths: Paths) -> dict[str, Any]:
    """How the browser draws, read from its own processes (no guess about what the flags mean is made here):
    `process` = it runs a separate GPU process; `flags` = that process's drawing flags (--use-gl, --use-angle, --disable-gpu...).
    A GPU process whose flags name swiftshader draws in software."""
    for proc_dir, name in _browser_dirs(paths):
        if not name.startswith(("chromium", "chrome")):
            continue
        args = _cmdline(proc_dir)
        if "--type=gpu-process" in args:
            flags = sorted({re.sub(r"[^A-Za-z0-9=_,.-]", "", a.lstrip("-"))[:60] for a in args if a.startswith(GPU_FLAGS)})
            return {"process": True, "flags": flags}
    return {"process": False, "flags": []}


def _cpu_ticks(proc_dir: Path) -> int:
    """User + system CPU time of one process, in clock ticks (fields 14 and 15 of /proc/<pid>/stat)."""
    try:
        after = (proc_dir / "stat").read_text().rpartition(")")[2].split()      # the name in brackets may hold spaces
        return int(after[11]) + int(after[12])
    except (OSError, ValueError, IndexError):
        return 0


def cpu(paths: Paths, own_pid: int | None = None) -> dict[str, Any]:
    """CPU seconds used so far by the agent, the browser and the presence camera's reader (ffmpeg), for measuring: read /status
    twice and divide the difference by the seconds between the reads (and by `cores` for a share of the whole board)."""
    try:
        hz = os.sysconf("SC_CLK_TCK") or 100
    except (ValueError, OSError):
        hz = 100
    totals = {"agent_s": 0, "browser_s": 0, "camera_s": 0}
    for proc_dir, name in _browser_dirs(paths):
        if own_pid is not None and proc_dir.name == str(own_pid):
            totals["agent_s"] += _cpu_ticks(proc_dir)
        elif any(name.startswith(b) for b in BROWSER_NAMES):
            totals["browser_s"] += _cpu_ticks(proc_dir)
        elif name.startswith("ffmpeg"):
            totals["camera_s"] += _cpu_ticks(proc_dir)
    return {**{k: round(v / hz, 1) for k, v in totals.items()}, "cores": os.cpu_count() or 1}
