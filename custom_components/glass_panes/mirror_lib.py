"""Rules for talking to a mirror's control server. No Home Assistant imports, so it is easy to test.

The Mirror Kiosk app (see docs/mirror-app/api.md) runs a small web server on the mirror (port 8099). Home Assistant calls it on
the user's behalf; the browser never does. This file holds the parts that need no network:

- what counts as a safe address to call (a plain host and port, nothing else),
- what counts as a safe key,
- the allowed ranges for the presence settings (the same numbers the app enforces),
- cutting the mirror's /status answer down to the fields we know, and a plain-language verdict about its memory,
- working out what presence costs from two readings.

Nothing here invents a number: every figure it reports was read from the mirror.
"""

from __future__ import annotations

import ipaddress
import re
from typing import Any

DEFAULT_PORT = 8099

# The presence settings the app accepts on /presence/tune, with the same ranges it enforces (docs/mirror-app/api.md).
TUNE_RANGES: dict[str, tuple[int, int]] = {
    "scans": (1, 240),     # looks per minute
    "vscans": (1, 240),    # looks per minute while a video plays
    "hold": (5, 600),      # seconds to stay "present" after the last movement
    "thr": (2, 60),        # how big a change counts as movement (lower is more sensitive)
    "fps": (0, 30),        # camera frame rate, 0 = slowest the camera offers
    "report": (10, 3600),  # seconds between "still here" reports
    "screen": (0, 1),      # 1 = the screen follows presence on the mirror itself (needs the kiosk's presence_screen capability)
    "away": (0, 100),      # the light level while nobody is there, when the screen follows presence
    "fade": (0, 3000),     # ms the light takes to rise when someone walks up (the display's Fade in, sent by Home Assistant)
    "swipes": (0, 1),      # 1 = swipe between panes (needs the kiosk's swipes capability)
    # the zone (kiosk capability presence_zone): margins left out of the camera's view, per cent of the upright picture
    "zone_floor": (0, 45), "zone_top": (0, 45), "zone_left": (0, 45), "zone_right": (0, 45),
    "tall": (0, 1),        # 1 = presence turns on only for movement that reaches the head line gesture setup measured
}
SWIPE_PANES_MAX = 30
_PANE_ID = re.compile(r"^[a-z0-9_]{1,64}\Z")


def swipe_panes(value: Any) -> list[str] | None:
    """The panes a swipe steps through, as a list of pane ids (at most 30, no repeats), or None when it is not one. Empty = all panes."""
    if not isinstance(value, list) or len(value) > SWIPE_PANES_MAX:
        return None
    out: list[str] = []
    for item in value:
        if not isinstance(item, str) or not _PANE_ID.match(item):
            return None
        if item not in out:
            out.append(item)
    return out


def step_pane(panes: list[str], current: str | None, forward: bool) -> str | None:
    """The pane after (or before) `current` in `panes`, wrapping around; the first (or last) when `current` is not in the list. The same
    rule as the kiosks' own step (gestures.py step, Gestures.kt), so a press in Home Assistant and a swipe on the mirror agree."""
    if not panes:
        return None
    if current not in panes:
        return panes[0] if forward else panes[-1]
    return panes[(panes.index(current) + (1 if forward else -1)) % len(panes)]


def stale_swipe_lists(status: Any, known: Any) -> dict[str, list[str]]:
    """The swipe lists a mirror keeps that name panes Home Assistant no longer has (one deleted after it went into a list), each
    without those panes: {"panes": [...]} for sideways, {"up_down_panes": [...]} for up and down. A list left empty is not offered:
    an empty sideways list means "every pane", which is not what the person chose. {} when nothing needs fixing."""
    if not isinstance(status, dict) or not status.get("ok"):
        return {}
    known = set(known or ())
    sideways = ((status.get("presence") or {}).get("settings") or {}).get("swipe_panes")
    up_down = (((status.get("gesture") or {}).get("tuning")) or {}).get("up_down_panes")
    out: dict[str, list[str]] = {}
    for name, current in (("panes", sideways), ("up_down_panes", up_down)):
        if isinstance(current, list):
            kept = [p for p in current if p in known]
            if kept and len(kept) < len(current):
                out[name] = kept
    return out


BRIGHTNESS_RANGE = (0, 100)

# The Settings page and the device page offer named choices instead of the raw numbers above (which stay under Advanced and in the
# tune_mirror_presence service). Each choice is a set of raw values; the current choice is the one closest to what the mirror has.
PRESENCE_SENSITIVITY: dict[str, dict[str, int]] = {      # a slider, from "only someone right in front" to "anything it sees"
    "up_close": {"thr": 30, "scans": 60},   # only a big change in light: someone standing right at the glass
    "near": {"thr": 18, "scans": 90},
    "normal": {"thr": 10, "scans": 120},    # the app's own defaults
    "wide": {"thr": 6, "scans": 120},
    "anything": {"thr": 3, "scans": 120},   # small changes too: someone across the room (and more false alarms)
}
PRESENCE_HOLD: dict[str, int] = {"s30": 30, "s60": 60, "s120": 120, "s300": 300, "s600": 600}     # how long "someone there" lasts after the last movement
UPDATE_STYLES = ("live", "calm", "still")   # how often a display redraws what changed (the player, engine.js setUpdateStyle)
# how long the pane takes to fade in when the screen light comes on (player/fadein.js has the same choices in milliseconds)
FADE_INS = ("off", "half", "s1", "s2", "s3")
FADE_MS = {"off": 0, "half": 500, "s1": 1000, "s2": 2000, "s3": 3000}
# which way up the picture is (/rotation/<value>, capability `rotation`): the Android app's names, which the Linux kiosk takes too.
# "auto" lets Android follow the sensor; the Linux kiosk treats it as portrait. The panel is landscape-native, so "portrait" stands it up.
ORIENTATIONS = ("auto", "portrait", "portrait_reverse", "landscape", "landscape_reverse")


def fade_to_send(status: dict[str, Any] | None, fade_in: str | None) -> int | None:
    """The fade length (ms) to send a mirror whose screen follows presence by itself, or None when nothing needs sending.

    While the mirror dims itself, Home Assistant's Brightness never reaches 0, so the player's fade-in cannot see the light come on;
    the kiosk raises its own light over this time instead. Sent only to a kiosk that reports `fade_ms` (it knows the setting) and
    only when it differs, so a mirror that was reinstalled or missed a change catches up at the next status read."""
    if not can(status, "presence_screen"):
        return None
    have = ((status or {}).get("presence") or {}).get("settings", {}).get("fade_ms")
    want = FADE_MS.get(fade_in or "off", 0)
    if not isinstance(have, int) or isinstance(have, bool) or have == want:
        return None
    return want


def nearest_sensitivity(settings: dict[str, Any]) -> str | None:
    thr = settings.get("threshold")
    if not isinstance(thr, (int, float)) or isinstance(thr, bool):
        return None
    return min(PRESENCE_SENSITIVITY, key=lambda name: abs(PRESENCE_SENSITIVITY[name]["thr"] - thr))


def nearest_hold(settings: dict[str, Any]) -> str | None:
    hold = settings.get("hold_s")
    if not isinstance(hold, (int, float)) or isinstance(hold, bool):
        return None
    return min(PRESENCE_HOLD, key=lambda name: abs(PRESENCE_HOLD[name] - hold))

_HOSTNAME = re.compile(r"^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$")
KEY_MIN = 8
KEY_MAX = 128


# ---------------------------------------------------------------- the address

def parse_endpoint(value: Any) -> tuple[str | None, str | None]:
    """Turn what the owner typed into 'http(s)://host:port', or explain why not. Returns (address, problem).

    Accepted: `host`, `host:port`, `http://host:port`, `https://host:port`, with one optional trailing slash. The port defaults to
    8099. Refused: anything with a login in it (`user:pass@`), a path, a query, a fragment, spaces, or a scheme other than http(s).
    Only a name or an IP address is allowed as the host, and addresses that can never be a mirror (0.0.0.0, link-local such as
    169.254.x.x, multicast) are refused."""
    if not isinstance(value, str) or not value.strip():
        return None, "the address is empty"
    text = value.strip()
    if len(text) > 255 or any(ord(c) < 33 or ord(c) > 126 for c in text) or "\\" in text:
        return None, "the address must be plain text such as mirror.local:8099 (no spaces)"
    scheme = "http"
    lowered = text.lower()
    if lowered.startswith("http://"):
        text = text[7:]
    elif lowered.startswith("https://"):
        scheme, text = "https", text[8:]
    elif "://" in text:
        return None, "only http:// or https:// addresses are allowed"
    if text.endswith("/"):
        text = text[:-1]
    if "@" in text:
        return None, "the address must not contain a user name or password; the key is entered separately"
    if any(c in text for c in "/?#"):
        return None, "give just the host and port, such as mirror.local:8099 (no path, query or #)"
    port_text = ""
    if text.startswith("["):                                   # an IPv6 address in brackets
        end = text.find("]")
        if end < 0:
            return None, "that address is not valid"
        host, rest = text[1:end], text[end + 1:]
        if rest and not rest.startswith(":"):
            return None, "that address is not valid"
        port_text = rest[1:]
        try:
            literal = ipaddress.IPv6Address(host)
        except ValueError:
            return None, "that IPv6 address is not valid"
        host_out = f"[{literal.compressed}]"
        ip = literal
    else:
        host, _, port_text = text.partition(":")
        if ":" in port_text:
            return None, "put an IPv6 address in square brackets, such as [fd00::5]:8099"
        ip = None
        try:
            ip = ipaddress.ip_address(host)
        except ValueError:
            if not host or len(host) > 253 or not _HOSTNAME.match(host):
                return None, "that is not a valid host name or IP address"
        host_out = host.lower() if ip is None else str(ip)
    if ip is not None and (ip.is_unspecified or ip.is_link_local or ip.is_multicast):
        return None, "that address cannot be a mirror"
    if text.rpartition(":")[2] == "" and text.endswith(":"):
        return None, "the port is missing after the colon"
    if port_text:
        if not port_text.isdigit() or not 1 <= int(port_text) <= 65535:
            return None, "the port must be a number from 1 to 65535"
        port = int(port_text)
    else:
        port = DEFAULT_PORT
    return f"{scheme}://{host_out}:{port}", None


def key_problem(value: Any, new: bool = False) -> str | None:
    """Check a key without ever repeating it. The key travels as a URL query value, so it must be plain visible characters.
    A NEW key must be at least KEY_MIN long; a key already stored is only held to the old rule, so an existing record never turns invalid."""
    shortest = KEY_MIN if new else 1
    if not isinstance(value, str) or not shortest <= len(value) <= KEY_MAX:
        return f"the key must be text of {shortest} to {KEY_MAX} characters (a long random one is best)"
    if any(ord(c) < 33 or ord(c) > 126 for c in value):
        return "the key may only use visible characters with no spaces"
    return None


# ---------------------------------------------------------------- values to send

def _whole_number(value: Any) -> int | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return None


def validate_tune(values: Any) -> tuple[dict[str, int], list[str]]:
    """Check presence settings against the app's own ranges. Returns (clean values, problems); give at least one setting."""
    if not isinstance(values, dict):
        return {}, ["settings must be an object"]
    clean: dict[str, int] = {}
    problems: list[str] = []
    for name, value in values.items():
        if name not in TUNE_RANGES:
            problems.append(f"unknown setting '{name}'")
            continue
        low, high = TUNE_RANGES[name]
        number = _whole_number(value)
        if number is None or not low <= number <= high:
            problems.append(f"{name} must be a whole number from {low} to {high}")
        else:
            clean[name] = number
    if not values:
        problems.append("give at least one setting to change")
    return clean, problems


# The browser engine's memory settings (app EngineConfig.kt): switches, and numbers where 0 puts Firefox's own value back.
ENGINE_SWITCHES = ("gpu_process", "crash_helper", "back_cache", "keep_process")
ENGINE_NUMBERS = {"image_cache": (4, 32), "image_expire_s": (5, 60), "frame_rate": (15, 60)}


def validate_engine_tune(values: Any) -> tuple[dict[str, int], list[str]]:
    """Check engine settings against the app's own ranges. Returns (clean values as 0/1 or numbers, problems).
    `restart` (true/false) is passed through: the settings apply only when the app starts again."""
    if not isinstance(values, dict):
        return {}, ["settings must be an object"]
    clean: dict[str, int] = {}
    problems: list[str] = []
    for name, value in values.items():
        if name in ENGINE_SWITCHES or name == "restart":
            if isinstance(value, bool):
                clean[name] = 1 if value else 0
            elif value in (0, 1, "0", "1"):
                clean[name] = int(value)
            else:
                problems.append(f"{name} must be true or false")
        elif name in ENGINE_NUMBERS:
            low, high = ENGINE_NUMBERS[name]
            number = _whole_number(value)
            if number is None or not (number == 0 or low <= number <= high):
                problems.append(f"{name} must be 0 (Firefox's own value) or a whole number from {low} to {high}")
            else:
                clean[name] = number
        else:
            problems.append(f"unknown setting '{name}'")
    if not [k for k in clean if k != "restart"] and not problems:
        problems.append("give at least one setting to change")
    return clean, problems


def update_done(after: dict[str, Any], version: str) -> bool:
    """True once the mirror runs `version`: its reported version matches and, when it says which code is running (app 1.0.0 and later),
    that code is the installed one. Older apps report only the installed version, which was all they could say."""
    if after.get("version") != version:
        return False
    update = after.get("update") or {}
    running, installed = update.get("running_version_code"), update.get("version_code")
    if isinstance(running, (int, float)) and running > 0 and isinstance(installed, (int, float)) and installed > 0:
        return running >= installed
    return True


def validate_brightness(value: Any) -> tuple[int | None, str | None]:
    number = _whole_number(value)
    low, high = BRIGHTNESS_RANGE
    if number is None or not low <= number <= high:
        return None, f"brightness must be a whole number from {low} to {high}"
    return number, None


# ---------------------------------------------------------------- reading what the mirror says

def clean_text(value: Any, limit: int = 200) -> str | None:
    """Text from the mirror, made safe to show: plain visible characters only, cut short."""
    if not isinstance(value, str):
        return None
    return "".join(c if 32 <= ord(c) < 127 or ord(c) > 160 else " " for c in value)[:limit]


def _num(value: Any) -> float | int | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    return value


def _bool(value: Any) -> bool | None:
    return value if isinstance(value, bool) else None


_MEMORY_NUMBERS = ("total_mb", "available_mb", "threshold_mb", "free_mb", "cached_mb", "app_pss_mb", "engine_pss_mb", "app_total_pss_mb",
                   "trim_level", "browser_boxes",      # app 1.2.1 and later; older apps send none
                   "boxes_paused")                     # the app 1.3.0: widgets shown as paused instead of in a browser box
_SETTINGS_NUMBERS = ("scans_per_min", "video_scans_per_min", "hold_s", "threshold", "preview_w", "preview_fps", "report_interval_s",
                     "away_brightness", "fade_ms",      # kiosks with presence_screen
                     "zone_floor", "zone_top", "zone_left", "zone_right", "head_line", "low_ignored")      # kiosks with presence_zone


# ------------------------------------------------------------------ the kiosk API contract (schema/kiosk_api.json, docs/mirror-app/api.md)
# Every kiosk (this project's Android app, or a Linux kiosk on another board) says in /status which kiosk API it speaks, its platform and
# board, and which calls it has. Home Assistant reads that instead of assuming the Android app. Names must match kiosk_api.json (a test checks).

KIOSK_API = 1
REQUIRED_CAPABILITIES = frozenset({"status", "reload", "log", "pair", "brightness"})
KNOWN_CAPABILITIES = REQUIRED_CAPABILITIES | frozenset({
    "screen", "presence", "presence_screen", "presence_external", "presence_zone", "swipes", "video", "camera", "audio", "recovery", "display_fix", "rotation", "mic_test", "bluetooth_test",
    "engine", "app_update", "esphome", "bluetooth_proxy", "voice", "wake_word", "custom_wake_word", "wake_chime", "front", "screen_capture", "cast", "gesture_tuning", "gesture_setup", "gesture_zone", "boot_screen", "button",
    "music_player", "page_address", "pair_again", "key_header", "events", "pane_fade"})
PLATFORMS = ("android", "linux")
_BOARD = re.compile(r"^[a-z0-9_.-]{1,40}\Z")


def _version_at_least(version: Any, major: int, minor: int) -> bool:
    parts = re.findall(r"\d+", str(version or ""))[:2]
    return len(parts) == 2 and (int(parts[0]), int(parts[1])) >= (major, minor)


def kiosk_info(raw: dict[str, Any]) -> dict[str, Any]:
    """{platform, board, kiosk_api, capabilities} from a /status document. A kiosk that does not say (the Android app before 0.13)
    is the Android app, and gets the calls that app version had: the contract was written from it."""
    caps = raw.get("capabilities")
    if isinstance(caps, list):
        known = {c for c in caps if isinstance(c, str) and c in KNOWN_CAPABILITIES}
        api = raw.get("kiosk_api")
        return {
            "platform": raw.get("platform") if raw.get("platform") in PLATFORMS else None,
            "board": raw["board"] if isinstance(raw.get("board"), str) and _BOARD.match(raw["board"]) else None,
            "kiosk_api": api if isinstance(api, int) and not isinstance(api, bool) and 0 < api < 1000 else None,
            "capabilities": sorted(known | REQUIRED_CAPABILITIES),          # required calls are there whatever the list says
        }
    version = raw.get("version")
    legacy = {"status", "reload", "brightness", "presence", "video", "display_fix", "rotation"}
    if _version_at_least(version, 0, 11):
        legacy |= {"log", "audio", "recovery"}
    if _version_at_least(version, 0, 12):
        legacy.add("pair")
    if isinstance(raw.get("screen"), dict) and isinstance(raw["screen"].get("on"), bool):
        legacy.add("screen")
    return {"platform": "android", "board": None, "kiosk_api": 0, "capabilities": sorted(legacy)}


def can(status: dict[str, Any] | None, capability: str) -> bool:
    """Does the kiosk behind this (shaped) status have this call? False when there is no status yet."""
    return bool(status) and capability in ((status.get("kiosk") or {}).get("capabilities") or ())


def contract_problems(raw: Any) -> list[str]:
    """What a /status document is missing to meet kiosk API 1 (empty when it meets it). For contract tests and kiosk authors."""
    if not isinstance(raw, dict):
        return ["/status is not a JSON object"]
    problems = []
    for field in ("ok", "app", "version", "platform", "board", "kiosk_api", "capabilities", "page_ok", "uptime_s"):
        if field not in raw:
            problems.append(f"/status has no `{field}`")
    if raw.get("ok") is not True:
        problems.append("/status `ok` is not true")
    if "platform" in raw and raw["platform"] not in PLATFORMS:
        problems.append(f"`platform` must be one of {', '.join(PLATFORMS)}")
    if "board" in raw and not (isinstance(raw["board"], str) and _BOARD.match(raw["board"])):
        problems.append("`board` must be 1 to 40 lowercase letters, digits, _ . or -")
    if "kiosk_api" in raw and raw["kiosk_api"] != KIOSK_API:
        problems.append(f"`kiosk_api` must be {KIOSK_API}")
    caps = raw.get("capabilities")
    if "capabilities" in raw:
        if not isinstance(caps, list) or not all(isinstance(c, str) for c in caps):
            problems.append("`capabilities` must be a list of names")
        else:
            problems += [f"`capabilities` lacks the required `{c}`" for c in sorted(REQUIRED_CAPABILITIES - set(caps))]
            problems += [f"`capabilities` names `{c}`, which is not in kiosk API {KIOSK_API}" for c in sorted(set(caps) - KNOWN_CAPABILITIES)]
    for field in ("page_ok",):
        if field in raw and not isinstance(raw[field], bool):
            problems.append(f"`{field}` must be true or false")
    if "uptime_s" in raw and (_num(raw["uptime_s"]) is None):
        problems.append("`uptime_s` must be a number")
    return problems


def shape_status(raw: Any) -> dict[str, Any] | None:
    """Keep only the fields of the mirror's /status that we know, with the right types. None if it does not look like the app.

    Anything else the mirror sent is dropped, so a changed or odd answer can never smuggle unexpected text through Home Assistant."""
    if not isinstance(raw, dict) or not any(k in raw for k in ("memory", "presence", "page_ok", "kiosk_api")):
        return None
    memory_raw = raw.get("memory") if isinstance(raw.get("memory"), dict) else {}
    presence_raw = raw.get("presence") if isinstance(raw.get("presence"), dict) else {}
    settings_raw = presence_raw.get("settings") if isinstance(presence_raw.get("settings"), dict) else {}
    processes = []
    for item in (memory_raw.get("processes") if isinstance(memory_raw.get("processes"), list) else [])[:12]:
        if isinstance(item, dict) and _num(item.get("pss_mb")) is not None:
            processes.append({"name": clean_text(item.get("name"), 80) or "?", "pss_mb": item["pss_mb"]})
    memory = {k: _num(memory_raw.get(k)) for k in _MEMORY_NUMBERS}
    memory.update({"low_memory": _bool(memory_raw.get("low_memory")), "presence_enabled": _bool(memory_raw.get("presence_enabled")), "processes": processes})
    settings = {k: _num(settings_raw.get(k)) for k in _SETTINGS_NUMBERS}
    settings.update({"enabled": _bool(settings_raw.get("enabled")), "webhook_set": _bool(settings_raw.get("webhook_set")),
                     "screen_follows": _bool(settings_raw.get("screen_follows")),      # presence_screen kiosks; others send none
                     "swipes": _bool(settings_raw.get("swipes")),                        # swipes kiosks
                     "tall_only": _bool(settings_raw.get("tall_only")),                  # presence_zone kiosks
                     "swipe_panes": swipe_panes(settings_raw.get("swipe_panes"))})
    screen_raw = raw.get("screen") if isinstance(raw.get("screen"), dict) else {}          # app 0.13.0 and later; older apps send none
    update_raw = raw.get("update") if isinstance(raw.get("update"), dict) else {}          # app 0.13.0 and later (the self-updater)
    return {
        "kiosk": kiosk_info(raw),
        "screen": {"on": _bool(screen_raw.get("on")), "off_ready": _bool(screen_raw.get("off_ready"))},
        "update": {
            "can_install": _bool(update_raw.get("can_install")),
            "state": clean_text(update_raw.get("state"), 20),
            "detail": clean_text(update_raw.get("detail"), 200),
            "received_bytes": _num(update_raw.get("received_bytes")),
            "total_bytes": _num(update_raw.get("total_bytes")),
            "version_code": _num(update_raw.get("version_code")),
            # app 1.0.0 and later: the code actually running. After an update it stays older than version_code until the mirror restarts.
            "running_version_code": _num(update_raw.get("running_version_code")),
            # app 1.0.0: going back. The last version that ran well, starts of this one without settling, the version last given up.
            "good_version_code": _num(update_raw.get("good_version_code")),
            "probation_starts": _num(update_raw.get("probation_starts")),
            "rolled_back_from": _num(update_raw.get("rolled_back_from")),
            "can_roll_back": _bool(update_raw.get("can_roll_back")),
        },
        "version": clean_text(raw.get("version"), 40),
        "page_ok": _bool(raw.get("page_ok")),
        "seconds_since_page_load": _num(raw.get("seconds_since_page_load")),
        "brightness": _num(raw.get("brightness")),                 # the level asked for
        "brightness_now": _num(raw.get("brightness_now")),         # presence_screen kiosks: what the screen shows right now
        # which way up the picture is (one of ORIENTATIONS). The Linux kiosk before 0.1.4 always says "portrait", whatever it shows.
        "orientation": raw["orientation"] if raw.get("orientation") in ORIENTATIONS else None,
        "uptime_s": _num(raw.get("uptime_s")),
        # app 1.4.1: how far Android's clock is behind Home Assistant's while the pane draws Home Assistant's time (#62). None from older ones.
        "clock": {"offset_s": int(raw["clock"]["offset_s"])} if isinstance(raw.get("clock"), dict) and _num(raw["clock"].get("offset_s")) is not None else None,
        "presence": {
            "present": _bool(presence_raw.get("present")),
            "state": clean_text(presence_raw.get("state"), 80),
            "last_report": clean_text(presence_raw.get("last_report"), 120),
            "picture_brightness": _num(presence_raw.get("picture_brightness")),   # how bright the camera's picture is, 0-255 (-1 = no look yet)
            "settings": settings,
        },
        "memory": memory,
        "esphome": shape_esphome(raw.get("esphome")),
        "cast": shape_cast(raw.get("cast")),
        "gesture": shape_gesture(raw.get("gesture")),
        # app 1.2.0: the start-up screen ({logo}). None from an older app.
        "button": shape_button(raw.get("button")),          # Linux kiosk (Gen 2) with the bottom button; None elsewhere
        "music": shape_music(raw.get("music")),             # the Music Assistant player (music_player kiosks); None from older ones
        "page_address": shape_page_address(raw.get("page_address")),     # page_address kiosks (app 1.3.1, Linux kiosk 0.1.5); None from older ones
        "boot_screen": {"logo": raw["boot_screen"]["logo"]} if isinstance(raw.get("boot_screen"), dict) and isinstance(raw["boot_screen"].get("logo"), bool) else None,
        "network_watch": shape_network_watch(raw.get("network_watch")),   # both kiosks with the network watchdog; None from older ones
        "gpu": shape_gpu(raw.get("gpu")),                                  # Linux kiosk: the browser's drawing set-up
        "cpu": shape_cpu(raw.get("cpu")),                                  # Linux kiosk: CPU seconds used per part
        "requests": shape_requests(raw.get("requests")),                   # Gen 1 app: kiosk API requests per minute, per path
    }


def shape_requests(raw: Any) -> dict[str, Any] | None:
    """How many requests the kiosk answered in the last full minute and the last five, and per path (paths only, checked)."""
    if not isinstance(raw, dict):
        return None
    by = raw.get("by_path_5_min") if isinstance(raw.get("by_path_5_min"), dict) else {}
    paths = {k: int(v) for k, v in list(by.items())[:10]
             if isinstance(k, str) and re.fullmatch(r"[A-Za-z0-9/_]{1,30}", k) and isinstance(v, int) and not isinstance(v, bool) and v >= 0}
    out = {k: (int(raw[k]) if isinstance(raw.get(k), int) and not isinstance(raw.get(k), bool) and raw[k] >= 0 else None) for k in ("last_min", "last_5_min")}
    return {**out, "by_path_5_min": paths}


def shape_network_watch(raw: Any) -> dict[str, Any] | None:
    """The kiosk's network watchdog: online now, seconds down, reconnect tries, drops and the last step it took. None when absent."""
    if not isinstance(raw, dict):
        return None
    out: dict[str, Any] = {k: raw[k] if isinstance(raw.get(k), bool) else None for k in ("online", "seen_online", "reconnect")}
    for k in ("down_s", "tries", "drops", "reboot_after_min"):
        n = _num(raw.get(k))
        out[k] = int(n) if n is not None and n >= 0 else None
    step = raw.get("last_step")
    out["last_step"] = step if isinstance(step, str) and re.fullmatch(r"[a-z_]{0,20}", step) else None
    return out


def shape_gpu(raw: Any) -> dict[str, Any] | None:
    """Linux kiosk: does the browser run a GPU process, and its drawing flags (plain flag text only)."""
    if not isinstance(raw, dict) or not isinstance(raw.get("process"), bool):
        return None
    flags = raw.get("flags") if isinstance(raw.get("flags"), list) else []
    return {"process": raw["process"], "flags": [f for f in flags[:10] if isinstance(f, str) and re.fullmatch(r"[A-Za-z0-9=_,.\-]{1,60}", f)]}


def shape_cpu(raw: Any) -> dict[str, Any] | None:
    """Linux kiosk: CPU seconds used by the agent, the browser and the camera since they started, and the number of cores."""
    if not isinstance(raw, dict):
        return None
    out = {k: _num(raw.get(k)) for k in ("agent_s", "browser_s", "camera_s", "cores")}
    return out if any(v is not None for v in out.values()) else None


def shape_page_address(raw: Any) -> dict[str, Any] | None:
    """The kiosk's `page_address` block: the Home Assistant address its page loads from (`http(s)://host[:port]`, nothing more) and
    for how many seconds it has failed to reach it (0 while the page shows). None when the kiosk sent none or it is not that shape."""
    if not isinstance(raw, dict):
        return None
    origin = raw.get("origin")
    origin = origin if isinstance(origin, str) and _ORIGIN.fullmatch(origin) else None
    seconds = _num(raw.get("cant_reach_s"))
    return {"origin": origin, "cant_reach_s": int(seconds) if seconds is not None and seconds >= 0 else 0}


_ORIGIN = re.compile(r"https?://(?:[A-Za-z0-9.\-]{1,253}|\[[0-9A-Fa-f:.]{2,45}\])(?::\d{1,5})?", re.IGNORECASE)
MOVE_PAGE_AFTER_S = 120          # the page has failed this long before Home Assistant sends its own address
MOVE_PAGE_EVERY_S = 600          # and tries again at most this often per mirror


def same_origin(a: Any, b: Any) -> bool:
    """`http://Host:80` and `http://host` are the same place; anything that is not an origin is never the same."""
    def norm(value: Any) -> tuple[str, str, int] | None:
        if not isinstance(value, str) or not _ORIGIN.fullmatch(value.strip().rstrip("/")):
            return None
        scheme, rest = value.strip().rstrip("/").split("://", 1)
        scheme = scheme.lower()
        if rest.startswith("["):
            host, _, port = rest[1:].partition("]")
            port = port.lstrip(":")
        else:
            host, _, port = rest.partition(":")
        return scheme, host.lower().rstrip("."), int(port) if port else (443 if scheme == "https" else 80)
    na, nb = norm(a), norm(b)
    return na is not None and na == nb


def page_move_due(status: dict[str, Any] | None, last_try_s: float | None, now_s: float) -> bool:
    """Should Home Assistant send this mirror its own current address? Only a kiosk that can take one (`page_address`), whose page
    is NOT showing and has failed to reach Home Assistant for MOVE_PAGE_AFTER_S, and not more often than MOVE_PAGE_EVERY_S.
    A page that loads is never touched, whatever address it uses (a reverse proxy, a name, https)."""
    if not can(status, "page_address") or (status or {}).get("page_ok"):
        return False
    block = (status or {}).get("page_address") or {}
    if not block.get("origin") or (block.get("cant_reach_s") or 0) < MOVE_PAGE_AFTER_S:
        return False
    return last_try_s is None or now_s - last_try_s >= MOVE_PAGE_EVERY_S


def home_assistant_origins(internal_url: Any, source_ip: Any, port: Any, ssl: bool, current: Any) -> list[str]:
    """Where a mirror could reach Home Assistant now, best first, without the address it already fails on: Home Assistant's own
    internal URL (Settings > System > Network) when one is set, then this machine's IP on the network it reaches the mirror over.
    Each is just `http(s)://host:port`, and never an address that means "this computer"."""
    found: list[str] = []
    if isinstance(internal_url, str) and internal_url.strip():
        text = internal_url.strip().rstrip("/")
        if "://" in text:
            scheme, rest = text.split("://", 1)
            found.append(scheme.lower() + "://" + rest.split("/", 1)[0])
    if isinstance(source_ip, str) and source_ip and isinstance(port, int) and not isinstance(port, bool) and 0 < port < 65536:
        try:
            ip = ipaddress.ip_address(source_ip)
        except ValueError:
            ip = None
        if ip is not None and not ip.is_loopback and not ip.is_unspecified and not ip.is_link_local:
            host = f"[{ip}]" if ip.version == 6 else str(ip)
            found.append(f"{'https' if ssl else 'http'}://{host}:{port}")
    out: list[str] = []
    for origin in found:
        if not _ORIGIN.fullmatch(origin) or origin.split("://", 1)[1].lower().startswith(_LOCAL_HOSTS):
            continue
        if same_origin(origin, current) or any(same_origin(origin, o) for o in out):
            continue
        out.append(origin)
    return out


VOICE_STATES = ("off", "waiting_for_key", "waiting_for_home_assistant", "waiting_for_assist", "ready")
ESPHOME_LINKS = ("none", "plain", "encrypted", "provisioning")
_ESPHOME_BOOLS = ("bluetooth", "voice", "wake_word", "encrypted", "running", "ha_connected", "mdns", "ble_scanning", "voice_subscribed",
                  "mic_open", "turn_active", "lock_to_ha", "wake_chime")
_ESPHOME_NUMBERS = ("connections", "refused", "wrong_key", "plaintext_refused", "advertisements_sent", "turns", "java_heap_kb", "native_heap_kb")


def shape_esphome(raw: Any) -> dict[str, Any] | None:
    """The Bluetooth proxy / voice / wake-word block of the mirror's /status (app 0.13.0), keeping only known fields with the right
    types. None when the mirror sent none (an older app). It never carries a key, a Bluetooth address or audio: the app sends counts."""
    if not isinstance(raw, dict):
        return None
    wake_raw = raw.get("wake") if isinstance(raw.get("wake"), dict) else {}
    shaped: dict[str, Any] = {k: _bool(raw.get(k)) for k in _ESPHOME_BOOLS}
    shaped.update({k: _num(raw.get(k)) for k in _ESPHOME_NUMBERS})
    shaped["voice_state"] = raw.get("voice_state") if raw.get("voice_state") in VOICE_STATES else None
    shaped["link"] = raw.get("link") if raw.get("link") in ESPHOME_LINKS else None
    shaped["name"] = raw["name"] if isinstance(raw.get("name"), str) and re.match(r"^[a-z0-9-]{1,40}\Z", raw["name"]) else None
    shaped["last_turn"] = clean_text(raw.get("last_turn"), 120)
    shaped["error"] = clean_text(raw.get("error"), 200)
    shaped["wake"] = {
        "model": clean_text(wake_raw.get("model"), 40),
        "phrase": clean_text(wake_raw.get("phrase"), 40),
        "listening": _bool(wake_raw.get("listening")),
        "loaded": _bool(wake_raw.get("loaded")),
        "wakes": _num(wake_raw.get("wakes")),
        "model_ms_per_s": _num(wake_raw.get("model_ms_per_s")),
    }
    return shaped


AUDIO_STATES = ("idle", "buffering", "playing", "paused", "error")
SWIPE_SENSITIVITIES = ("low", "normal", "high")
SWIPE_ROTATIONS = (0, 90, 180, 270)
SWIPE_MISS_REASONS = ("short", "slow", "few_looks", "arm_back", "same_sweep", "body", "moving",
                      # app 1.1: walking is told from sweeping, and the gesture zone
                      "kept_going", "came_in", "walked_out", "still_moving", "outside", "far", "diagonal")
POSE_COUNTS = ("passed", "no_person", "too_far", "off_centre", "not_armed", "torso_moved", "dim", "not_ready", "look_ms")
SWIPE_UP_DOWN = ("off", "event", "panes", "both")          # what a swipe up or down does
PANE_TRANSITIONS = ("none", "fade", "slide")               # how a pane change looks on the mirror
SWIPE_BAND = (50, 100)                                     # the gesture zone: per cent of the picture's width, centred
# what a mirror may report (the display's Gesture event): swipes, and presses of a Gen 2 mirror's bottom button
BUTTON_PRESSES = ("tap", "double", "hold")
GESTURES = ("swipe_left", "swipe_right", "swipe_up", "swipe_down") + tuple(f"button_{p}" for p in BUTTON_PRESSES)
BUTTON_ACTIONS = ("none", "screen", "reload", "next", "back")      # what a press does on the mirror itself (/button)


def shape_button(raw: Any) -> dict[str, Any] | None:
    """The bottom button block of a Linux kiosk's /status: connected, the last press and each press's action. None without one."""
    if not isinstance(raw, dict):
        return None
    return {"connected": _bool(raw.get("connected")),
            "last_event": raw.get("last_event") if raw.get("last_event") in BUTTON_PRESSES else None,
            **{p: raw.get(p) if raw.get(p) in BUTTON_ACTIONS else None for p in BUTTON_PRESSES}}


# the Music Assistant player (Sendspin) on the mirror: what /status `music` may say its state is
MUSIC_STATES = ("off", "starting", "connecting", "looking_for_music_assistant", "waiting_for_pairing", "ready", "ready_guest", "playing",
                "failed")


def shape_music(raw: Any) -> dict[str, Any] | None:
    """The Music Assistant player block of the mirror's /status (`music`): on, state, paired, the server's name, its volume and a one-line
    status, and on a Linux kiosk the pairing code to type into Music Assistant while it waits for one. None without one (a kiosk without the
    music_player capability). It never carries a key or a pairing token (the code is what a person types, not the stored key)."""
    if not isinstance(raw, dict) or not isinstance(raw.get("on"), bool):
        return None
    volume = _whole_number(raw.get("volume"))
    return {"on": raw["on"],
            "state": raw.get("state") if raw.get("state") in MUSIC_STATES else None,
            "paired": _bool(raw.get("paired")),
            "server": clean_text(raw.get("server"), 80),
            "volume": volume if volume is not None and 0 <= volume <= 100 else None,
            "status": clean_text(raw.get("status"), 255),
            "pairing_code": (clean_text(raw.get("pairing_code"), 32) or "").strip() or None}


def shape_gesture(raw: Any) -> dict[str, Any] | None:
    """The mirror's swipe counts and tuning (GET /gesture, and the `gesture` block of /status): known fields only, numbers only."""
    if not isinstance(raw, dict) or not isinstance(raw.get("swipes_on"), bool):
        return None

    def count(value: Any) -> int | None:
        n = _whole_number(value)
        return n if n is not None and n >= 0 else None

    def misses(m: Any) -> dict[str, int]:
        m = m if isinstance(m, dict) else {}
        return {k: c for k in SWIPE_MISS_REASONS if (c := count(m.get(k))) is not None}

    near = raw.get("near_misses") if isinstance(raw.get("near_misses"), dict) else {}
    tuning_raw = raw.get("tuning") if isinstance(raw.get("tuning"), dict) else None
    tuning = None
    if tuning_raw is not None:
        rot = _whole_number(tuning_raw.get("rotation"))
        band = _whole_number(tuning_raw.get("band"))
        tuning = {
            "arms": _bool(tuning_raw.get("arms")),
            "hands": _bool(tuning_raw.get("hands")),
            "sensitivity": tuning_raw.get("sensitivity") if tuning_raw.get("sensitivity") in SWIPE_SENSITIVITIES else None,
            "rotation": rot if rot in SWIPE_ROTATIONS else None,
            "mirrored": _bool(tuning_raw.get("mirrored")),
            # the gesture zone, up and down, and the look of a pane change (app 1.1, capability gesture_zone; None on an older app)
            "band": band if band is not None and SWIPE_BAND[0] <= band <= SWIPE_BAND[1] else None,
            "close_only": _bool(tuning_raw.get("close_only")),
            "up_down": tuning_raw.get("up_down") if tuning_raw.get("up_down") in SWIPE_UP_DOWN else None,
            "up_down_panes": swipe_panes(tuning_raw.get("up_down_panes")),
            "transition": tuning_raw.get("transition") if tuning_raw.get("transition") in PANE_TRANSITIONS else None,
            "arrows": _bool(tuning_raw.get("arrows")),
            # the pose check: on or off, and how wide gesture setup measured the shoulders (thousandths of the picture; 0 = never)
            "pose_check": _bool(tuning_raw.get("pose_check")),
            "pose_shoulders": count(tuning_raw.get("pose_shoulders")),
            # the swipe area the person marked in gesture setup (None = the Gesture zone width): where a sweep may begin, and its back edge
            "band_lo": count(tuning_raw.get("band_lo")), "band_hi": count(tuning_raw.get("band_hi")), "pose_far": count(tuning_raw.get("pose_far")),
            # fitted by gesture setup on this mirror (None = the built-in numbers)
            **{k: _fitted(tuning_raw.get(k), lo, hi) for k, (lo, hi) in GESTURE_FIT_RANGES.items()},
        }
    since = _whole_number(raw.get("seconds_since_swipe"))
    return {
        "swipes_on": raw["swipes_on"],
        "swipes": count(raw.get("swipes")),
        "hand_swipes": count(raw.get("hand_swipes")),
        "up_down_swipes": count(raw.get("up_down_swipes")),
        "last": raw.get("last") if raw.get("last") in ("next", "previous", "up", "down") else None,
        "seconds_since_swipe": since if since is not None and since >= 0 else None,
        # too_early: older apps send it (swipes once waited for presence; always 0 since Dec 2, 2026); newer kiosks leave it out
        "near_misses": {**misses(near), "too_early": count(near.get("too_early")), "hand": misses(near.get("hand")),
                        **({"up_down": misses(near.get("up_down"))} if isinstance(near.get("up_down"), dict) else {})},
        "tuning": tuning,
        # what the pose check made of the swipes (counts only): passed, no_person, too_far, off_centre, dim (stepped aside), not_ready
        "pose": ({k: c for k in POSE_COUNTS if (c := count(raw["pose"].get(k))) is not None} if isinstance(raw.get("pose"), dict) else None),
        "setup": shape_gesture_setup(raw.get("setup")),
    }


# ------------------------------------------------------------------ gesture setup (the kiosk's gesture_setup capability)
# The mirror's own screen leads it; Home Assistant only starts, stops or forgets it, and reads the `setup` block of /gesture.

# app 1.1: setup is one sweep at a time. "status" only reads; "step:<gesture>" picks the gesture to teach; keep / redo answer
# the sweep just caught; finish fits what was kept and saves it.
# "place:<spot>" starts a place step (where to stand, or an edge of the swipe or presence area); mark / skip answer it.
GESTURE_SETUP_ACTIONS = ("start", "stop", "forget", "status", "keep", "redo", "finish", "mark", "skip")
GESTURE_SETUP_SPOTS = ("spot", "swipe_left", "swipe_right", "swipe_far", "presence_left", "presence_right")
GESTURE_PLACE_HINTS = ("not_seen", "step_back", "step_closer", "towards_picture_left", "towards_picture_right", "good")
GESTURE_SETUP_GESTURES = ("arm_left", "arm_right", "up", "down", "hand_left", "hand_right")
GESTURE_SETUP_PHASES = ("pick", "settle", "go", "caught")
GESTURE_SETUP_STATES = ("idle", "running", "done", "failed", "stopped")
GESTURE_SETUP_STEPS = ("ready", "still", "arm_left", "arm_right", "up", "down", "hand_left", "hand_right")
# the clamps GestureSetup.fit keeps fitted numbers in (of 1000 for travel, ms for time); anything outside is not a fitted number
GESTURE_FIT_RANGES = {"arm_travel": (200, 500), "arm_ms": (600, 2500), "hand_travel": (120, 350), "hand_ms": (400, 1500),
                      "up_travel": (200, 500), "up_ms": (400, 1500)}


def _fitted(value: Any, lo: int, hi: int) -> int | None:
    n = _whole_number(value)
    return n if n is not None and lo <= n <= hi else None


def shape_gesture_setup(raw: Any) -> dict[str, Any] | None:
    """The `setup` block of the mirror's /gesture answer: what runs now and how the last setup went. Known fields only, numbers only."""
    if not isinstance(raw, dict) or raw.get("state") not in GESTURE_SETUP_STATES:
        return None

    def count(value: Any) -> int | None:
        n = _whole_number(value)
        return n if n is not None and 0 <= n <= 100000 else None

    out: dict[str, Any] = {
        "state": raw["state"],
        "sessions": count(raw.get("sessions")) or 0,
        "samples": count(raw.get("samples")) or 0,
        "fitted": raw.get("fitted") is True,
    }
    if raw["state"] == "running":
        out.update({
            "step": raw.get("step") if raw.get("step") in GESTURE_SETUP_STEPS else None,
            "step_index": count(raw.get("step_index")),
            "steps": count(raw.get("steps")),
            "count": count(raw.get("count")),
            "target": count(raw.get("target")),
            "seconds_left": count(raw.get("seconds_left")),
        })
        if raw.get("manual") is True:              # app 1.1: one sweep at a time
            caught = raw.get("caught") if isinstance(raw.get("caught"), dict) else None
            kept = raw.get("counts") if isinstance(raw.get("counts"), dict) else {}
            out.update({
                "manual": True,
                "phase": raw.get("phase") if raw.get("phase") in GESTURE_SETUP_PHASES else None,
                "counts": {g: count(kept.get(g)) or 0 for g in GESTURE_SETUP_GESTURES},
                "caught": {"travel": count(caught.get("travel")), "ms": count(caught.get("ms"))} if caught else None,
                "redone": count(raw.get("redone")), "missed": count(raw.get("missed")),
                "person_seen": _bool(raw.get("person_seen")),
                # where to stand and the edges the person marks: the step, the hint the mirror shows, and what is marked
                "place": raw.get("place") if raw.get("place") in GESTURE_SETUP_SPOTS else None,
                "place_hint": raw.get("place_hint") if raw.get("place_hint") in GESTURE_PLACE_HINTS else None,
                "marked": [m for m in (raw.get("marked") if isinstance(raw.get("marked"), list) else []) if m in GESTURE_SETUP_SPOTS],
            })
    last = raw.get("last") if isinstance(raw.get("last"), dict) else None
    if last is not None and isinstance(last.get("ok"), bool):
        rot = _whole_number(last.get("rotation"))
        out["last"] = {
            "ok": last["ok"],
            "problem": None if last["ok"] else clean_text(last.get("problem"), 200),
            **{k: count(last.get(k)) for k in ("caught_arm", "arms", "caught_hand", "hands", "still_max", "samples", "sessions")},
            # app 1.1: kept sweeps per gesture, how many of them were learned from, and what the person measured
            **{k: {g: count(last[k].get(g)) or 0 for g in GESTURE_SETUP_GESTURES} for k in ("kept", "used") if isinstance(last.get(k), dict)},
            **{k: count(last.get(k)) for k in ("redone", "missed", "shoulders", "head_line") if k in last},
            "at": at if (at := _whole_number(last.get("at"))) is not None and at > 0 else None,      # when it finished (Unix seconds)
            "rotation": rot if rot in SWIPE_ROTATIONS else None,
            "mirrored": _bool(last.get("mirrored")),
            **{k: _fitted(last.get(k), lo, hi) for k, (lo, hi) in GESTURE_FIT_RANGES.items()},
            "skipped": [st for st in (last.get("skipped") if isinstance(last.get("skipped"), list) else []) if st in GESTURE_SETUP_STEPS],
        }
    else:
        out["last"] = None
    return out


# ------------------------------------------------------------------ a custom wake word (kiosk capability custom_wake_word)
# One microWakeWord .tflite model next to the kiosk's bundled ones (such as one trained for "Hey Mirror"), with the values from its JSON.
# The kiosk checks the same rules (WakeLogic.customProblem) and that the model runs; these give a plain reason before anything is sent.

CUSTOM_WAKE_MAX_BYTES = 1024 * 1024
_LANGUAGE = re.compile(r"^[a-z]{2,3}\Z")


def validate_custom_wake(phrase: Any, cutoff: Any, window: Any, language: Any = None) -> tuple[dict[str, Any], list[str]]:
    """A custom wake word's values as /wakeword/custom takes them: (query, problems). cutoff is the model's probability_cutoff and
    window its sliding_window_size (both in the JSON a microWakeWord trainer writes next to the model)."""
    problems = []
    text = phrase.strip() if isinstance(phrase, str) else ""
    if not text or len(text) > 40 or not all(c.isalnum() or c in " '-" for c in text):
        problems.append("the phrase must be 1 to 40 letters, digits, spaces, ' or -")
    if isinstance(cutoff, bool) or not isinstance(cutoff, (int, float)) or cutoff != cutoff or not 0.5 <= cutoff < 1:
        problems.append("the cutoff must be from 0.5 to below 1 (the model's probability_cutoff)")
    if isinstance(window, bool) or not isinstance(window, int) or not 1 <= window <= 20:
        problems.append("the window must be a whole number from 1 to 20 (the model's sliding_window_size)")
    lang = language if language not in (None, "") else "en"
    if not isinstance(lang, str) or not _LANGUAGE.match(lang):
        problems.append("the language must be a code like en")
    if problems:
        return {}, problems
    return {"phrase": text, "cutoff": f"{float(cutoff):g}", "window": window, "language": lang}, []


def custom_wake_file_problem(data: bytes) -> str | None:
    """Why a file cannot be a microWakeWord model, or None. Only what can be told without running it: its size and that it is a
    TensorFlow Lite file (the "TFL3" mark at byte 4). The kiosk runs it before it keeps it."""
    if not data:
        return "the model file is empty"
    if len(data) > CUSTOM_WAKE_MAX_BYTES:
        return f"the model is too big ({len(data) // 1024} KB; at most {CUSTOM_WAKE_MAX_BYTES // 1024} KB)"
    if data[4:8] != b"TFL3":
        return "that is not a TensorFlow Lite model; choose the .tflite file the trainer made"
    return None


def shape_custom_wake(raw: Any) -> dict[str, Any] | None:
    """The kiosk's answer about its custom wake word (GET /wakeword): {"custom": None} or the phrase and values. None when it is not that."""
    if not isinstance(raw, dict) or "custom" not in raw:
        return None
    c = raw.get("custom")
    if not isinstance(c, dict):
        return {"custom": None}
    cutoff = c.get("cutoff")
    return {"custom": {
        "phrase": clean_text(c.get("phrase"), 40) or None,
        "cutoff": float(cutoff) if isinstance(cutoff, (int, float)) and not isinstance(cutoff, bool) else None,
        "window": _whole_number(c.get("window")),
        "language": clean_text(c.get("language"), 3) or None,
        "kb": _whole_number(c.get("kb")),
    }}


def validate_gesture_setup(action: Any) -> tuple[dict[str, Any], list[str]]:
    """A gesture setup action as /gesture/setup takes it: (query, problems)."""
    if isinstance(action, str) and action.startswith("step:"):
        gesture = action[5:]
        if gesture not in GESTURE_SETUP_GESTURES:
            return {}, ["step must be one of " + ", ".join(GESTURE_SETUP_GESTURES)]
        return {"step": gesture}, []
    if isinstance(action, str) and action.startswith("place:"):
        spot = action[6:]
        if spot not in GESTURE_SETUP_SPOTS:
            return {}, ["place must be one of " + ", ".join(GESTURE_SETUP_SPOTS)]
        return {"place": spot}, []
    if action == "status":
        return {}, []                      # no question asked: the mirror answers how the setup stands
    if action not in GESTURE_SETUP_ACTIONS:
        return {}, ["action must be start, stop, forget, status, keep, redo, finish or step:<gesture>"]
    return {action: 1}, []


def validate_gesture_tune(values: Any) -> tuple[dict[str, Any], list[str]]:
    """Swipe tuning as /gesture/tune takes it, from {arms, hands, sensitivity, rotation, mirrored} and, for app 1.1 (capability
    gesture_zone), {band, close_only, up_down, up_down_panes, transition, arrows}: (query, problems)."""
    if not isinstance(values, dict):
        return {}, ["give arms, hands, sensitivity, rotation or mirrored"]
    out: dict[str, Any] = {}
    problems: list[str] = []
    for key, arg in (("arms", "arms"), ("hands", "hands"), ("mirrored", "mirror"), ("close_only", "close"), ("arrows", "arrows"), ("pose_check", "pose")):
        if key in values:
            if isinstance(values[key], bool):
                out[arg] = 1 if values[key] else 0
            else:
                problems.append(f"{key} must be true or false")
    if "sensitivity" in values:
        if values["sensitivity"] in SWIPE_SENSITIVITIES:
            out["sensitivity"] = values["sensitivity"]
        else:
            problems.append("sensitivity must be low, normal or high")
    if "rotation" in values:
        rot = values["rotation"]
        if isinstance(rot, str) and rot.strip().isdigit():
            rot = int(rot.strip())                  # the service's picker sends "90"
        if not isinstance(rot, bool) and rot in SWIPE_ROTATIONS:
            out["rot"] = int(rot)
        else:
            problems.append("rotation must be 0, 90, 180 or 270")
    if "band" in values:
        band = values["band"]
        if isinstance(band, (int, float)) and not isinstance(band, bool) and SWIPE_BAND[0] <= band <= SWIPE_BAND[1]:
            out["band"] = int(band)
        else:
            problems.append(f"band must be {SWIPE_BAND[0]} to {SWIPE_BAND[1]}")
    if "up_down" in values:
        if values["up_down"] in SWIPE_UP_DOWN:
            out["updown"] = values["up_down"]
        else:
            problems.append("up_down must be off, event, panes or both")
    if "up_down_panes" in values:
        ids = swipe_panes(values["up_down_panes"])
        if ids is None:
            problems.append(f"up_down_panes must be a list of up to {SWIPE_PANES_MAX} pane ids")
        else:
            out["updown_panes"] = ",".join(ids)
    if "transition" in values:
        if values["transition"] in PANE_TRANSITIONS:
            out["transition"] = values["transition"]
        else:
            problems.append("transition must be none, fade or slide")
    if out.get("arms") == 0 and out.get("hands") == 0:
        problems.append("keep arm or hand swipes on (switch swipes off instead)")
    if not out and not problems:
        problems.append("give arms, hands, sensitivity, rotation or mirrored")
    return out, problems


CAST_KINDS = ("video", "audio", "image")
CAST_SOURCES = ("fcast", "home_assistant")


def shape_cast(raw: Any) -> dict[str, Any] | None:
    """What is cast to the mirror's screen (GET /cast, and the `cast` block of /status): known fields only. None when it is not that.
    Never the address being played."""
    if not isinstance(raw, dict) or raw.get("state") not in AUDIO_STATES:
        return None
    volume = _whole_number(raw.get("volume"))

    def seconds(value: Any) -> int | None:
        n = _whole_number(value)
        return n if n is not None and n >= 0 else None

    return {
        "state": raw["state"],
        "kind": raw.get("kind") if raw.get("kind") in CAST_KINDS else None,
        "title": clean_text(raw.get("title"), 120) or None,
        "source": raw.get("source") if raw.get("source") in CAST_SOURCES else None,
        "position_s": seconds(raw.get("position_s")),
        "duration_s": seconds(raw.get("duration_s")),
        "volume": min(max(volume, 0), 100) if volume is not None else None,
        "error": clean_text(raw.get("error"), 160) or None,
        "fcast": _bool(raw.get("fcast")),
        "senders": seconds(raw.get("senders")),
    }


def shape_audio(raw: Any) -> dict[str, Any] | None:
    """The audio player's answer from the mirror (GET /audio), keeping only the fields we know. None when it is not that."""
    if not isinstance(raw, dict) or raw.get("state") not in AUDIO_STATES:
        return None
    volume = _whole_number(raw.get("volume"))

    def seconds(value: Any) -> int | None:
        n = _whole_number(value)
        return n if n is not None and n >= 0 else None

    return {
        "state": raw["state"],
        "volume": min(max(volume, 0), 100) if volume is not None else None,
        "title": clean_text(raw.get("title"), 120) or None,
        "artist": clean_text(raw.get("artist"), 120) or None,
        "position_s": seconds(raw.get("position_s")),
        "duration_s": seconds(raw.get("duration_s")),
        "error": clean_text(raw.get("error"), 160) or None,
    }


def presence_is_on(status: dict[str, Any]) -> bool | None:
    """Whether the mirror says presence is on (the memory block and the settings block both say; either will do)."""
    for value in (status["memory"].get("presence_enabled"), status["presence"]["settings"].get("enabled")):
        if value is not None:
            return value
    return None


def verdict(memory: dict[str, Any]) -> dict[str, str]:
    """A plain-language reading of ONE memory reading. Uses only what the mirror reported.

    The rule: Android itself says when memory is low (low_memory) and at what level (threshold_mb). We call it 'tight' when the
    room above that level is smaller than the level itself, and 'ok' otherwise. This is a reading of right now, not a promise."""
    available, threshold, total = memory.get("available_mb"), memory.get("threshold_mb"), memory.get("total_mb")
    if memory.get("low_memory") is None and available is None:
        return {"level": "unknown", "text": "The mirror did not report its memory. Update the mirror app to a version that does (see mirror-app/README.md)."}
    shown = f"{available:g} MB of {total:g} MB" if available is not None and total is not None else "an unknown amount"
    result = _verdict(memory, available, threshold, shown)
    paused = memory.get("boxes_paused")
    if paused:    # memory stayed critical, so the mirror skipped the browser boxes of the pane on screen
        many = "a widget" if paused == 1 else f"{paused:g} widgets"
        lead = "" if result["level"] == "ok" else result["text"] + " "
        return {"level": "low" if result["level"] == "low" else "tight", "text": lead +
                f"Memory stayed critical, so {many} on the pane on screen that need a browser box show as paused ({shown} available)."
                " They come back once memory recovers (on mirror apps before 1.4.0, at the next pane change). Taking heavy widgets (maps, radar, news, dashboards)"
                " off the pane gives it room."}
    boxes, trim = memory.get("browser_boxes"), memory.get("trim_level")
    if boxes and trim is not None and trim >= 15:    # 15 = TRIM_MEMORY_RUNNING_CRITICAL (issue #32)
        many = "a browser box" if boxes == 1 else f"{boxes:g} browser boxes"
        lead = f"Android has asked the mirror app to free memory ({shown} available), and the pane on screen has {many}." if result["level"] == "ok" \
            else result["text"] + f" Android has also asked the mirror app to free memory, and the pane on screen has {many}."
        return {"level": "low" if result["level"] == "low" else "tight", "text": lead +
                " A Home Assistant dashboard card in a browser box can stay blank at times like this, with no error. Moving that dashboard"
                " to a pane of its own, or taking heavy widgets (maps, radar, news) off the pane, gives it room."}
    return result


def _verdict(memory: dict[str, Any], available: Any, threshold: Any, shown: str) -> dict[str, str]:
    if memory.get("low_memory"):
        return {"level": "low", "text": f"Android says this mirror is low on memory right now ({shown} available). Anything extra, such as presence or a large video, risks the page being restarted."}
    if available is not None and threshold is not None:
        room = available - threshold
        if room < threshold:
            return {"level": "tight", "text": f"Memory is tight: {shown} available, only {room:g} MB above the level where Android calls it low ({threshold:g} MB)."}
        return {"level": "ok", "text": f"Memory looks comfortable right now: {shown} available, {room:g} MB above the level where Android calls it low ({threshold:g} MB)."}
    return {"level": "ok", "text": f"Android does not report low memory right now ({shown} available)."}


def presence_cost(before: dict[str, Any], after: dict[str, Any], wait_s: int) -> dict[str, Any]:
    """Compare a reading taken with presence ON (before) and one taken with it OFF (after). Both are shape_status() results
    with a `measured_at` added. Returns the figures and a sentence; None where the mirror did not report a number."""
    b, a = before["memory"], after["memory"]

    def diff(x: Any, y: Any) -> float | None:
        return None if x is None or y is None else round(x - y, 1)

    app_cost = diff(b.get("app_total_pss_mb"), a.get("app_total_pss_mb"))        # app memory held with presence on minus off
    free_gain = diff(a.get("available_mb"), b.get("available_mb"))               # memory Android had available off minus on
    if app_cost is None and free_gain is None:
        text = "The mirror did not report the numbers needed to compare. Update the mirror app (see mirror-app/README.md)."
    else:
        parts = []
        if app_cost is not None:
            parts.append(f"the app held {b['app_total_pss_mb']:g} MB with presence on and {a['app_total_pss_mb']:g} MB with it off, so presence accounted for about {app_cost:g} MB")
        if free_gain is not None:
            parts.append(f"Android had {b['available_mb']:g} MB available with presence on and {a['available_mb']:g} MB with it off ({free_gain:+g} MB)")
        text = "Measured on this mirror: " + "; ".join(parts) + f". Two readings {wait_s} seconds apart; memory moves around, so repeat it to see how steady the answer is."
    return {"app_total_mb": app_cost, "available_mb": free_gain, "wait_s": wait_s, "text": text}


def scrub(value: Any, secret: str | None) -> Any:
    """Replace the secret with *** wherever it appears in text anywhere inside `value` (a last line of defence: the key should
    never be in a result in the first place)."""
    if not secret:
        return value
    if isinstance(value, str):
        return value.replace(secret, "***")
    if isinstance(value, dict):
        return {(scrub(k, secret) if isinstance(k, str) else k): scrub(v, secret) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [scrub(v, secret) for v in value]
    return value


# ---------------------------------------------------------------- pairing (a new mirror shows a code; the builder enters it)

def code_problem(value: Any) -> str | None:
    """The pairing code is the six digits the mirror shows on its screen (spaces and a dash between the halves are fine)."""
    if not isinstance(value, str) or not re.fullmatch(r"\d{3}[ -]?\d{3}", value.strip()):
        return "the pairing code is the six digits shown on the mirror's screen"
    return None


def clean_code(value: str) -> str:
    return re.sub(r"\D", "", value)


_LOCAL_HOSTS = ("localhost", "127.", "0.0.0.0", "[::1]", "::1")  # nosec B104  # addresses to refuse, nothing binds to them


def player_url(base: Any, display_id: str) -> tuple[str | None, str | None]:
    """The page address a mirror is given: `<base>/glass_panes/player/index.html?display=<id>&kiosk=1&tokenkey=glass_panes_token`.
    `base` is how the MIRROR reaches Home Assistant (`http://homeassistant.local:8123`): http or https, a host and an optional port, nothing else.
    An address that means "this computer" is refused, because on the mirror it would mean the mirror. Returns (address, problem)."""
    if not isinstance(base, str) or not base.strip():
        return None, "give the address the mirror uses to reach Home Assistant, such as http://homeassistant.local:8123"
    text = base.strip().rstrip("/")
    if len(text) > 200 or any(ord(c) < 33 or ord(c) > 126 for c in text) or "\\" in text:
        return None, "the Home Assistant address must be plain text such as http://homeassistant.local:8123 (no spaces)"
    lowered = text.lower()
    if not (lowered.startswith("http://") or lowered.startswith("https://")):
        return None, "the Home Assistant address must start with http:// or https://"
    host = text.split("://", 1)[1]
    if not host or any(c in host for c in "/?#@"):
        return None, "give just the host and port, such as http://homeassistant.local:8123 (no path, query or login)"
    if host.lower().startswith(_LOCAL_HOSTS):
        return None, "that address means the computer you are on; the mirror needs your Home Assistant's address on the home network"
    if not re.fullmatch(r"[A-Za-z0-9.\-\[\]:]+", host):
        return None, "the Home Assistant address has characters a host name cannot have"
    # a dot after the host ("10.0.0.5.:8123", or "10.0.0.5." with no port) makes an IP a name to Android, which DNS can't find:
    # the mirror then never loads its page (Discord, Dec 11). Take it off.
    if not host.startswith("["):
        name, colon, port = host.partition(":")
        name = name.rstrip(".")
        if not name:
            return None, "give the address the mirror uses to reach Home Assistant, such as http://192.168.x.x:8123"
        text = text.split("://", 1)[0] + "://" + name + colon + port
    return f"{text}/glass_panes/player/index.html?display={display_id}&kiosk=1&tokenkey=glass_panes_token", None
