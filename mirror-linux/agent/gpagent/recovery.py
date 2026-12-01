"""The rules for getting unstuck, ported from the Android app's Recovery.kt (same numbers and ranges).

On Linux the "restart" is a restart of the kiosk service (Chromium), which is what the Android app's "restart the app" does.
Times are monotonic milliseconds (they start again from 0 at power-on and never jump with the wall clock).
"""
from __future__ import annotations

DEFAULT_LOAD_TIMEOUT_S = 90
DEFAULT_RESTART_AFTER_MIN = 15
RESTART_COOLDOWN_MIN = 30
DEFAULT_RELOAD_HOURS = 0
DEFAULT_ALIVE_REPORT_S = 60

LOAD_TIMEOUT_S = range(30, 601)
RESTART_AFTER_MIN = range(0, 241)
RELOAD_HOURS = range(0, 169)
ALIVE_REPORT_S = range(0, 3601)

_WAITS_MS = (10_000, 30_000, 60_000, 120_000, 300_000)


def wait_ms(attempt: int) -> int:
    """Waits between tries after a stalled load: 10 s, 30 s, 1 min, 2 min, then 5 min. `attempt` counts from 0."""
    return _WAITS_MS[max(0, min(attempt, len(_WAITS_MS) - 1))]


def load_stalled(started_ms: int, last_finished_ms: int, now_ms: int, timeout_s: int) -> bool:
    return started_ms > 0 and last_finished_ms < started_ms and now_ms - started_ms > timeout_s * 1000


def should_restart(boot_stuck_for_s: int, restart_after_min: int, last_restart_ms: int, now_ms: int) -> bool:
    if restart_after_min <= 0 or boot_stuck_for_s < restart_after_min * 60:
        return False
    return last_restart_ms <= 0 or last_restart_ms > now_ms or now_ms - last_restart_ms >= RESTART_COOLDOWN_MIN * 60_000


def check(load_timeout_s: int | None, restart_after_min: int | None, reload_hours: int | None, alive_report_s: int | None) -> str | None:
    if load_timeout_s is not None and load_timeout_s not in LOAD_TIMEOUT_S:
        return "load_timeout 30-600 seconds"
    if restart_after_min is not None and restart_after_min not in RESTART_AFTER_MIN:
        return "restart_after 0-240 minutes (0 = never)"
    if reload_hours is not None and reload_hours not in RELOAD_HOURS:
        return "reload_hours 0-168 (0 = never)"
    if alive_report_s is not None and alive_report_s not in ALIVE_REPORT_S:
        return "alive_report 0-3600 seconds (0 = off)"
    return None
