"""Swipe between panes, ported from the Android app (SwipeLogic.kt, Gestures.kt, MotionFeatures.compare). Same rules, same settings,
same calls (/gesture, /gesture/swipes, /presence/tune?swipes=), so Home Assistant treats both mirrors the same.

NUMBERS ONLY. The camera picture is squashed into a 32 x 24 brightness grid (presence.py), compared with the one before, and only
these come out: how many squares changed, where they sit and how far they spread. The grid is thrown away; nothing is kept or sent.

A sweep of a hand to the person's left shows the next pane, to their right the one before, from the chosen list ("swipe_panes") or,
with none, Home Assistant's own order. Only once someone has been in front of the mirror for 1.5 s (walking in is not a swipe) and
not while a video plays. The mirror tells Glass Panes the new pane, and the display's pane selector (select.glass_panes_<display>) follows, with its
own login, like the Android app.
"""
from __future__ import annotations

import json
import re
import threading
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Callable, NamedTuple

GW, GH = 32, 24               # the swipe grid (presence's own 16 x 12 grid is this, averaged 2 x 2)
TALL = 800                    # changes over this much of the person's height (of 1000) are a whole body, when there are many


# ------------------------------------------------------------------ one look's motion numbers (MotionFeatures.compare)
def compare(prev: list[int], cur: list[int], thr: int, gw: int = GW, gh: int = GH) -> dict[str, int]:
    """Two grids: how many squares changed by more than `thr` after taking out a change of the whole room, their centre (0-1000, -1 =
    nothing moved) and their extents in grid squares."""
    shift = sum(c - p for c, p in zip(cur, prev)) // max(1, len(cur))
    changed = sx = sy = 0
    min_x, max_x, min_y, max_y = gw, -1, gh, -1
    for gy in range(gh):
        for gx in range(gw):
            i = gy * gw + gx
            if abs(cur[i] - prev[i] - shift) <= thr:
                continue
            changed += 1
            sx += gx
            sy += gy
            min_x, max_x, min_y, max_y = min(min_x, gx), max(max_x, gx), min(min_y, gy), max(max_y, gy)
    if changed == 0:
        return {"changed": 0, "cx": -1, "cy": -1, "min_x": -1, "max_x": -1, "min_y": -1, "max_y": -1}
    cx = (sx * 2 + changed) * 1000 // (2 * changed * gw)
    cy = (sy * 2 + changed) * 1000 // (2 * changed * gh)
    return {"changed": changed, "cx": cx, "cy": cy, "min_x": min_x, "max_x": max_x, "min_y": min_y, "max_y": max_y}


# ------------------------------------------------------------------ SwipeLogic
def sideways(cx: int, cy: int, rot: int) -> int:
    """Where the changes sit along the person's sideways line, 0-1000 across the upright picture, from how the camera is turned."""
    if cx < 0 or cy < 0:
        return -1
    return {90: 1000 - cy, 180: 1000 - cx, 270: cy}.get(rot, cx)


def spread(min_x: int, max_x: int, min_y: int, max_y: int, rot: int, gw: int = GW, gh: int = GH) -> tuple[int, int, bool] | None:
    """The changes' spread along the sideways line (low, high, 0-1000) and whether they span nearly the person's whole height."""
    if max_x < 0 or max_y < 0:
        return None
    x_lo, x_hi = min_x * 1000 // gw, (max_x + 1) * 1000 // gw
    y_lo, y_hi = min_y * 1000 // gh, (max_y + 1) * 1000 // gh
    if rot == 90:
        return 1000 - y_hi, 1000 - y_lo, x_hi - x_lo >= TALL
    if rot == 270:
        return y_lo, y_hi, x_hi - x_lo >= TALL
    if rot == 180:
        return 1000 - x_hi, 1000 - x_lo, y_hi - y_lo >= TALL
    return x_lo, x_hi, y_hi - y_lo >= TALL


def vertical(cx: int, cy: int, rot: int) -> int:
    """Where the changes sit up and down the upright picture, 0 (top) to 1000 (floor); -1 when nothing changed (SwipeLogic.vertical)."""
    if cx < 0 or cy < 0:
        return -1
    return {90: cx, 180: 1000 - cy, 270: 1000 - cx}.get(rot, cy)


def person_dir(picture_dir: int, mirrored: bool) -> int:
    """A stroke along the picture (+1 = towards its right edge) as the person sees it: +1 = to their right."""
    return picture_dir if mirrored else -picture_dir


class Gate:
    """The last swipe, shared by the arm and hand detectors: a sweep both see counts once (SwipeLogic.Gate)."""

    def __init__(self) -> None:
        self.dir = 0
        self.ms = -(10 ** 12)


class Detector:
    """SwipeLogic.Detector, line for line: strokes survive weak looks, count the hand's leading edge, ignore jitter, accept a close
    arm (a body is many squares AND head to feet), and tally near misses by reason."""

    def __init__(self, min_looks: int = 3, min_changed: int = 5, max_changed: int = 100, hard_max: int = 320, min_travel: int = 350,
                 max_ms: int = 1500, return_ms: int = 900, repeat_ms: int = 600, gap_ms: int = 300, turn_back: int = 80,
                 gate: Gate | None = None, settle_ms: int = 700, busy_min: int = 5):
        # a sweep counts only after the picture was quiet for settle_ms before it began: someone stands, then sweeps; a person
        # walking past moves the whole time and never settles (SwipeLogic.Detector, Nov 29)
        self.settle_ms, self.busy_min = settle_ms, busy_min
        self.last_busy_ms = self.busy_before_start = -(1 << 62)
        self.min_looks, self.min_changed, self.max_changed, self.hard_max = min_looks, min_changed, max_changed, hard_max
        self.min_travel, self.max_ms, self.return_ms, self.repeat_ms = min_travel, max_ms, return_ms, repeat_ms
        self.gap_ms, self.turn_back = gap_ms, turn_back
        self.active = False
        self.looks = self.start_ms = self.last_ms = 0
        self.start_pos = self.pos = self.far = 0.0
        self.start_lo = self.start_hi = self.lead = 0
        self.dir = 0
        self.fired = False
        self.best = 0
        self.gate = gate or Gate()
        self.misses = {"short": 0, "slow": 0, "few_looks": 0, "arm_back": 0, "same_sweep": 0, "body": 0, "moving": 0}

    def _begin(self, ms: int, p: float, lo: int, hi: int) -> None:
        self.active, self.looks, self.start_ms, self.last_ms = True, 1, ms, ms
        self.busy_before_start = self.last_busy_ms
        self.start_pos = self.pos = self.far = p
        self.start_lo, self.start_hi, self.lead, self.dir, self.fired, self.best = lo, hi, 0, 0, False, 0

    def _end(self) -> None:
        if self.active and not self.fired and self.dir != 0 and self.best >= self.min_travel // 2:
            why = "short" if self.best < self.min_travel else ("slow" if self.last_ms - self.start_ms > self.max_ms else "few_looks")
            self.misses[why] += 1
        self.active = False

    def update(self, ms: int, changed: int, p: int, lo: int | None = None, hi: int | None = None, tall: bool = False) -> int:
        """Feed one look. +1 / -1 = a swipe along the picture, 0 = none."""
        out = self._look(ms, changed, p, lo, hi, tall)
        if changed >= self.busy_min:
            self.last_busy_ms = ms
        return out

    def _look(self, ms: int, changed: int, p: int, lo: int | None, hi: int | None, tall: bool) -> int:
        lo = p if lo is None else lo
        hi = p if hi is None else hi
        if self.active and ms - self.last_ms > self.gap_ms:
            self._end()
        if changed > self.hard_max or (changed > self.max_changed and tall):
            if self.active and self.best >= self.min_travel // 2:
                self.misses["body"] += 1
            self.active = False
            return 0
        if p < 0 or changed < self.min_changed:
            return 0                                          # a weak look: the stroke goes on, unless it gaps
        if not self.active:
            self._begin(ms, float(p), lo, hi)
            return 0
        self.pos = self.pos * 0.4 + p * 0.6
        if self.dir == 0:
            if abs(self.pos - self.start_pos) >= 30:
                self.dir = 1 if self.pos > self.start_pos else -1
                self.far = self.pos
        else:
            if (self.pos - self.far) * self.dir > 0:
                self.far = self.pos
            if (self.pos - self.far) * self.dir < -self.turn_back:
                far_now, ms0, new_dir = self.far, self.last_ms, -self.dir
                self._end()
                self._begin(ms0, far_now, lo, hi)
                self.dir, self.far = new_dir, self.pos
        self.looks += 1
        self.last_ms = ms
        if self.dir == 0:
            return 0
        self.lead = max(self.lead, hi - self.start_hi if self.dir > 0 else self.start_lo - lo)
        travel = max(int((self.far - self.start_pos) * self.dir), self.lead)
        self.best = max(self.best, travel)
        if self.fired or self.looks < self.min_looks or ms - self.start_ms > self.max_ms or travel < self.min_travel:
            return 0
        self.fired = True
        if self.dir == -self.gate.dir and self.start_ms - self.gate.ms <= self.return_ms:
            self.misses["arm_back"] += 1
            return 0
        if self.dir == self.gate.dir and ms - self.gate.ms <= self.repeat_ms:
            self.misses["same_sweep"] += 1
            return 0
        if self.start_ms - self.busy_before_start < self.settle_ms:
            self.misses["moving"] += 1
            return 0
        self.gate.dir, self.gate.ms = self.dir, ms
        return self.dir


class Swipes:
    """Arm swipes and hand swipes together (SwipeLogic.Swipes): the hand detector takes a small quick flick (2 to 40 squares, a
    quarter of the picture within 0.8 s) only at chest or shoulder height, never down by the floor where a pet walks by. Both share
    one Gate, so a sweep they both see counts once."""

    def __init__(self, hand_top: int = 120, hand_bottom: int = 650, tuning: "Tuning | None" = None):
        self.hand_top, self.hand_bottom = hand_top, hand_bottom
        self.tuning = tuning or Tuning()
        travel = SENSITIVITY.get(self.tuning.sensitivity, 1.0)
        time_ = 1.0 / travel
        self.gate = Gate()
        # low: only a quick sweep (a deliberate arm crosses its distance in about 0.3 s; someone walking past takes 0.8 s or more)
        self.arm = Detector(min_travel=int(350 * travel), max_ms=600 if self.tuning.sensitivity == "low" else int(1500 * time_), gate=self.gate)
        self.hand = Detector(min_looks=3, min_changed=2, max_changed=40, hard_max=60, min_travel=int(200 * travel),
                             max_ms=int(800 * time_), repeat_ms=900, turn_back=60, gate=self.gate if self.tuning.hands else Gate())
        self.hands = 0

    def update(self, ms: int, changed: int, p: int, lo: int, hi: int, tall: bool, up: int) -> int:
        """A kind of swipe switched off in the tuning still watches (its near misses still count) but never fires."""
        a = self.arm.update(ms, changed, p, lo, hi, tall)
        if not self.tuning.arms:
            a = 0
        in_band = self.hand_top <= up <= self.hand_bottom
        h = self.hand.update(ms, changed, p, lo, hi, tall) if in_band else self.hand.update(ms, 0, -1, -1, -1, False)
        if a:
            return a
        if not h or not self.tuning.hands:
            return 0
        self.hands += 1
        return h


class Tuning(NamedTuple):
    """The owner's swipe settings (/gesture/tune), as SwipeLogic.Tuning: arm sweeps and hand flicks each on or off, and how far and
    fast a sweep must be. "high" counts a shorter, slower sweep (80 % of the distance, a quarter more time); "low" a longer, quicker one."""
    arms: bool = True
    hands: bool = True
    sensitivity: str = "normal"


SENSITIVITY = {"low": 1.25, "normal": 1.0, "high": 0.8}
ROTATIONS = (0, 90, 180, 270)


# ------------------------------------------------------------------ the panes a swipe steps through
PANE_ID = re.compile(r"^[a-z0-9_]{1,64}$")


def parse_panes(text: str) -> list[str] | None:
    """A pane list as /gesture/swipes takes it: up to 30 ids of a-z, 0-9 and _, comma separated; None if it is not one."""
    ids = [s.strip() for s in text.split(",") if s.strip()]
    if len(ids) > 30 or any(not PANE_ID.match(i) for i in ids):
        return None
    return ids


def step(panes: list[str], current: str | None, forward: bool) -> str | None:
    """The pane after (or before) `current`, going round; the first (or last) when `current` is not in the list."""
    if not panes:
        return None
    if current not in panes:
        return panes[0] if forward else panes[-1]
    return panes[(panes.index(current) + (1 if forward else -1)) % len(panes)]


def existing(panes: list[str], known: list[str] | None) -> list[str]:
    """`panes` without the ones Home Assistant no longer has (`known`: the display select's options). A pane deleted after it went into
    the swipe list stayed in the saved list, and a swipe that landed on it was refused, so the kiosk got stuck at that end of the
    list. Unknown `known` (Home Assistant not reached) keeps the list as it is. Same as Gestures.existing in the Android app."""
    return list(panes) if not known else [p for p in panes if p in known]


def display_of(url: str) -> str | None:
    """The display id in the page address (?display=...)."""
    try:
        q = urllib.parse.parse_qs(urllib.parse.urlparse(url).query)
        d = (q.get("display") or [""])[0].strip()
        return d or None
    except ValueError:
        return None


def origin_of(url: str) -> str:
    u = urllib.parse.urlparse(url)
    return f"{u.scheme}://{u.netloc}" if u.scheme and u.netloc else ""


class Gestures:
    """Swipes on the Linux mirror: fed by presence's camera thread, one 32 x 24 grid per frame."""

    def __init__(self, settings: Any, now: Callable[[], int], log: Callable[[str, str], None] = lambda k, d: None,
                 http: Callable[[str, str, bytes | None, str], tuple[int, bytes]] | None = None,
                 flash: Callable[[bool], None] | None = None):
        self.settings = settings
        self.now = now
        self._log = log
        self._http = http or _http
        self._flash = flash
        self.detector = Swipes(tuning=self.tuning())
        self.swipes = 0
        self.last = ""
        self.last_ms = 0
        self.early = 0
        self._prev: list[int] | None = None

    def enabled(self) -> bool:
        return bool(self.settings.get("swipes"))

    def tuning(self) -> Tuning:
        g = self.settings.get
        sens = str(g("swipe_sensitivity") or "normal")
        return Tuning(bool(g("swipe_arms")), bool(g("swipe_hands")), sens if sens in SENSITIVITY else "normal")

    def tune(self, arms: bool | None, hands: bool | None, sensitivity: str | None, rot: int | None, mirror: bool | None) -> str | None:
        """Change the tuning (values already checked) and start the detectors over with it. None, or why not: both kinds off is
        refused, since that is "Swipe between panes" off."""
        now = self.tuning()
        if not (now.arms if arms is None else arms) and not (now.hands if hands is None else hands):
            return "keep arm or hand swipes on (switch Swipe between panes off instead)"
        values: dict[str, Any] = {}
        if arms is not None:
            values["swipe_arms"] = arms
        if hands is not None:
            values["swipe_hands"] = hands
        if sensitivity is not None:
            values["swipe_sensitivity"] = sensitivity
        if rot is not None:
            values["gesture_rot"] = rot
        if mirror is not None:
            values["gesture_mirror"] = 1 if mirror else 0
        self.settings.update(**values)
        self.detector = Swipes(tuning=self.tuning())
        self._prev = None
        t = self.tuning()
        self._log("settings", f"swipe tuning: arms {t.arms}, hands {t.hands}, {t.sensitivity}, camera turned {self.settings.get('gesture_rot')}")
        return None

    def panes(self) -> list[str]:
        return [p for p in str(self.settings.get("swipe_panes") or "").split(",") if p]

    def on_frame(self, grid: list[int], thr: int, someone_for_ms: int, video_playing: bool) -> None:
        """One camera frame's 32 x 24 grid. Called on presence's camera thread."""
        if not self.enabled() or video_playing or len(grid) != GW * GH:
            self._prev = None
            return
        prev, self._prev = self._prev, grid
        if prev is None:
            return
        look = compare(prev, grid, thr)
        rot = int(self.settings.get("gesture_rot"))
        pos = sideways(look["cx"], look["cy"], rot)
        sp = spread(look["min_x"], look["max_x"], look["min_y"], look["max_y"], rot) or (pos, pos, False)
        now = self.now()
        d = self.detector.update(now, look["changed"], pos, sp[0], sp[1], sp[2], vertical(look["cx"], look["cy"], rot))
        if d == 0:
            return
        if someone_for_ms < 1500:
            self.early += 1
            return
        forward = person_dir(d, bool(self.settings.get("gesture_mirror"))) < 0
        self.swipes += 1
        self.last_ms = now
        self.last = "next" if forward else "previous"
        self._log("gesture", f"swipe: {self.last} pane")
        if self._flash:
            try:
                self._flash(forward)
            except Exception:                                  # noqa: BLE001 - a missing arrow never stops the swipe
                pass
        threading.Thread(target=self.switch_pane, args=(forward,), name="gesture-swipe", daemon=True).start()

    def switch_pane(self, forward: bool) -> None:
        """Tell Home Assistant which pane comes next (two-way: HA sets the pane too, through the select). The new pane is reported to
        Glass Panes (POST /api/glass_panes/displays/<id>/pane), which a display's own login may do for its own display only; an older
        integration without it gets the select service as before. The answer only goes to the diary."""
        url, token = str(self.settings.get("url") or ""), str(self.settings.get("token") or "")
        display = display_of(url)
        base = origin_of(url)
        if not token or not display or not base:
            self._log("gesture", "swipe: no address, login or display to switch panes with")
            return
        entity = f"select.glass_panes_{display}"
        try:
            code, raw = self._http("GET", f"{base}/api/states/{entity}", None, token)
            state = json.loads(raw.decode() or "{}") if 200 <= code < 300 else {}
            known = list((state.get("attributes") or {}).get("options") or [])
            chosen = self.panes()
            kept = existing(chosen, known)
            if len(kept) < len(chosen):
                self._log("gesture", "swipe: skipping panes Home Assistant no longer has: " + ", ".join(p for p in chosen if p not in kept))
            panes = kept if chosen else known
            target = step(panes, state.get("state"), forward)
            if target is None:
                return
            code, _ = self._http("POST", f"{base}/api/glass_panes/displays/{display}/pane", json.dumps({"pane": target}).encode(), token)
            if code in (403, 404):                              # older than 1.0, or a login made by hand: ask the select itself
                code, _ = self._http("POST", f"{base}/api/services/select/select_option",
                                     json.dumps({"entity_id": entity, "option": target}).encode(), token)
            self._log("gesture", f"swipe: {target} answered {code}")
        except Exception as e:                                  # noqa: BLE001
            self._log("gesture", "swipe: switching panes failed: " + type(e).__name__)

    def json(self) -> dict[str, Any]:
        now = self.now()
        return {"swipes_on": self.enabled(), "swipes": self.swipes, "last": self.last,
                "seconds_since_swipe": -1 if self.last_ms == 0 else (now - self.last_ms) // 1000, "panes": self.panes(),
                "hand_swipes": self.detector.hands,
                "near_misses": {**self.detector.arm.misses, "too_early": self.early, "hand": dict(self.detector.hand.misses)},
                "rotation": int(self.settings.get("gesture_rot")), "mirrored": bool(self.settings.get("gesture_mirror")),
                "tuning": {**self.tuning()._asdict(), "rotation": int(self.settings.get("gesture_rot")),
                           "mirrored": bool(self.settings.get("gesture_mirror"))}}


def _http(method: str, url: str, body: bytes | None, token: str) -> tuple[int, bytes]:
    req = urllib.request.Request(url, data=body, method=method,
                                 headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:            # noqa: S310 - the paired Home Assistant's own address
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, b""

