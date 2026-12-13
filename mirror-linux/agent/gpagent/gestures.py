"""Swipe between panes, ported from the Android app (SwipeLogic.kt, Gestures.kt, MotionFeatures.compare). Same rules, same settings,
same calls (/gesture, /gesture/swipes, /presence/tune?swipes=), so Home Assistant treats both mirrors the same.

NUMBERS ONLY. The camera picture is squashed into a 32 x 24 brightness grid (presence.py), compared with the one before, and only
these come out: how many squares changed, where they sit and how far they spread. The grid is thrown away; nothing is kept or sent.

A sweep of a hand to the person's left shows the next pane, to their right the one before, from the chosen list ("swipe_panes") or,
with none, Home Assistant's own order. Not while a video plays. Since Dec 11, 2026 the detector is the Android app's Dec 2-3 one
(a swipe is answered once the sweep is over, walkers are told apart by how a stroke begins and ends, quick repeat sweeps count),
and it no longer waits for presence. The mirror tells Glass Panes the new pane, and the display's pane selector (select.glass_panes_<display>) follows, with its
own login, like the Android app.
"""
from __future__ import annotations

import json
import re
import threading
from collections import deque
from typing import Any, Callable, NamedTuple

from . import ha
from .gesture_setup import ARM_MS_MAX, Setup

GW, GH = 32, 24               # the swipe grid (presence's own 16 x 12 grid is this, averaged 2 x 2)
STROKES_KEPT = 50              # the last strokes that went half way, for /status and tuning (numbers only)
FPS_WINDOW = 30               # camera looks the swipe frame rate is measured over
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
    """The last swipe, shared by the arm and hand detectors: a sweep both see counts once (SwipeLogic.Gate). `end` is where the last
    swipe ended along the picture (0-1000), -1 once the arm is known to be back: a stroke the other way that BEGINS there is the arm
    coming home, however long it was held out first."""

    def __init__(self) -> None:
        self.dir = 0
        self.ms = -(10 ** 12)
        self.end = -1


MISSES = ("short", "slow", "few_looks", "arm_back", "same_sweep", "body", "moving", "kept_going", "came_in", "walked_out", "still_moving")


class Detector:
    """SwipeLogic.Detector as the Android app has it since Dec 2-3, 2026 (the Nov 29 port felt spotty on a Mirror 1.1). Line for line
    with the app, with no gesture zone (the Linux kiosk has no swipe area yet: a sweep may begin anywhere, at any size):
    - a stroke that went far enough is answered when it is OVER (nothing usable for quiet_ms, the changes staying put for stall_ms,
      or the arm turning round), so someone walking through the room (comes in at the edge, keeps going, leaves by the far edge) is
      not a swipe;
    - min_looks looks, OR two looks at least min_span_ms apart: a dim room or a busy board gives the camera fewer frames a second,
      and a quick sweep is then only two or three of them;
    - within again_ms of a swipe that counted, the next one needs only quick_settle_ms of stillness, so flicking through panes
      works (the tested Android mirror turned away 19 of 27 such sweeps as "moving" before this);
    - the arm brought back after being held out (it starts where the swipe ended) is not a swipe the other way.
    Strokes that went half way and did not count are tallied by reason (`misses`) and told to `on_record`, numbers only."""

    def __init__(self, min_looks: int = 3, min_changed: int = 5, max_changed: int = 100, hard_max: int = 320, min_travel: int = 350,
                 max_ms: int = 1500, return_ms: int = 900, repeat_ms: int = 600, gap_ms: int = 300, turn_back: int = 80,
                 gate: Gate | None = None, settle_ms: int = 700, busy_min: int = 5, quick_settle_ms: int = 250, again_ms: int = 3500,
                 home_ms: int = 4000, home_near: int = 150, quiet_ms: int = 200, stall_ms: int = 330, edge: int = 50,
                 still_max: int = 3, stir_ms: int = 700, min_span_ms: int = 200, name: str = ""):
        self.min_looks, self.min_changed, self.max_changed, self.hard_max = min_looks, min_changed, max_changed, hard_max
        self.min_travel, self.max_ms, self.return_ms, self.repeat_ms = min_travel, max_ms, return_ms, repeat_ms
        self.gap_ms, self.turn_back, self.settle_ms, self.busy_min = gap_ms, turn_back, settle_ms, busy_min
        self.quick_settle_ms, self.again_ms, self.home_ms, self.home_near = quick_settle_ms, again_ms, home_ms, home_near
        self.quiet_ms, self.stall_ms, self.edge, self.still_max, self.stir_ms = quiet_ms, stall_ms, edge, still_max, stir_ms
        self.min_span_ms, self.name = min_span_ms, name
        self.gate = gate or Gate()
        self.on_record: Callable[[dict[str, Any]], None] | None = None
        self.misses = {k: 0 for k in MISSES}
        self.active = self.fired = self.ready = False
        self.looks = self.start_ms = self.last_ms = self.progress_ms = self.stir_ms_last = 0
        self.start_pos = self.pos = self.far = 0.0
        self.start_lo = self.start_hi = self.last_lo = self.last_hi = self.lead = 0
        self.dir = self.best = self.peak = 0
        self.last_busy_ms = self.busy_before_start = -(1 << 62)

    def _record(self, ms: int, result: str) -> None:
        if self.on_record is not None:
            self.on_record({"ms": ms, "detector": self.name, "result": result, "dir": self.dir, "travel": self.best,
                            "dur_ms": self.last_ms - self.start_ms, "looks": self.looks, "peak": self.peak, "start": int(self.start_pos)})

    def miss(self, why: str) -> None:
        self.misses[why] = self.misses.get(why, 0) + 1
        self._record(self.last_ms, why)

    @property
    def reach(self) -> int:
        return self.best if self.active else 0

    def _begin(self, ms: int, p: float, lo: int, hi: int) -> None:
        self.active, self.looks, self.start_ms, self.last_ms = True, 1, ms, ms
        self.start_pos = self.pos = self.far = p
        self.busy_before_start = self.last_busy_ms
        self.start_lo, self.start_hi, self.last_lo, self.last_hi = lo, hi, lo, hi
        self.lead = self.dir = self.best = self.peak = 0
        self.fired = self.ready = False
        self.progress_ms = self.stir_ms_last = ms

    def _end(self) -> None:
        if self.active and not self.fired and self.dir != 0 and self.best >= self.min_travel // 2:
            self.miss("short" if self.best < self.min_travel else ("slow" if self.last_ms - self.start_ms > self.max_ms else "few_looks"))
        self.active = False

    def _at_far_edge(self) -> bool:
        return self.last_hi >= 1000 - self.edge if self.dir > 0 else self.last_lo <= self.edge

    def _decide(self, ms: int) -> int:
        """A stroke that went far enough is over: is it a swipe? Decided once a stroke."""
        self.fired = True
        g = self.gate
        if self.dir == -g.dir and self.start_ms - g.ms <= self.return_ms:
            g.end = -1
            self.miss("arm_back")
            return 0
        if self.dir == -g.dir and g.end >= 0 and self.start_ms - g.ms <= self.home_ms and abs(self.start_pos - g.end) <= self.home_near:
            g.end = -1
            self.miss("arm_back")
            return 0
        if self.dir == g.dir and ms - g.ms <= self.repeat_ms:
            self.miss("same_sweep")
            return 0
        settle = self.quick_settle_ms if ms - g.ms <= self.again_ms else self.settle_ms
        if self.start_ms - self.busy_before_start < settle:
            self.miss("moving")
            return 0
        if (self.start_lo <= self.edge) if self.dir > 0 else (self.start_hi >= 1000 - self.edge):
            self.miss("came_in")
            return 0
        g.dir, g.ms = self.dir, ms
        g.end = max(0, min(1000, int(self.start_pos + self.dir * self.best)))
        self._record(ms, "swipe")
        return self.dir

    def update(self, ms: int, changed: int, p: int, lo: int | None = None, hi: int | None = None, tall: bool = False) -> int:
        """Feed one look: `changed` squares, their centre `p` and spread `lo`..`hi` along the sideways line (0-1000), `tall` when they
        span nearly the person's height. +1 / -1 = a swipe along the picture, 0 = none. The answer comes once the sweep is over."""
        out = self._look(ms, changed, p, p if lo is None else lo, p if hi is None else hi, tall)
        if changed >= self.busy_min:
            self.last_busy_ms = ms
        return out

    def _look(self, ms: int, changed: int, p: int, lo: int, hi: int, tall: bool) -> int:
        if changed > self.hard_max or (changed > self.max_changed and tall):      # a body walking past, or the whole room changing
            if self.active and not self.fired and self.best >= self.min_travel // 2:
                self.miss("body")
            self.active = False
            return 0
        waiting = self.active and self.ready and not self.fired                   # went far enough; is it over?
        if p < 0 or changed < self.min_changed:                                   # a weak look: the stroke goes on, unless it gaps
            if changed >= self.still_max:
                self.stir_ms_last = ms                                            # not usable, but something is still stirring
            if waiting:
                if not self._at_far_edge() and ms - max(self.last_ms, self.stir_ms_last) >= self.quiet_ms:
                    return self._decide(ms)                                       # the hand stopped: a swipe
                if ms - self.last_ms <= self.gap_ms:
                    return 0
                if self._at_far_edge():
                    self.miss("walked_out")                                       # ran out of the picture and never came back
                elif ms - self.last_ms > self.stir_ms:
                    self.miss("still_moving")                                     # never went still
                else:
                    return 0                                                      # stirring: give it until stir_ms to go still
                self.fired = True
            if self.active and ms - self.last_ms > self.gap_ms:
                self._end()
            return 0
        out = 0
        if self.active and ms - self.last_ms > self.gap_ms:
            if waiting:
                self.miss("walked_out" if self._at_far_edge() else "still_moving")
                self.fired = True
            self._end()
        if not self.active:
            self._begin(ms, float(p), lo, hi)
            return out
        self.pos = self.pos * 0.4 + p * 0.6                                       # smoothed: one jumpy look moves it only partly
        if self.dir == 0:
            if abs(self.pos - self.start_pos) >= 30:
                self.dir = 1 if self.pos > self.start_pos else -1
                self.far = self.pos
        else:
            if (self.pos - self.far) * self.dir > 0:
                self.far = self.pos
            if (self.pos - self.far) * self.dir < -self.turn_back:                # turned round: a new stroke starts where this got to
                far_now, ms0 = self.far, self.last_ms
                if self.ready and not self.fired:
                    out = self._decide(ms)                                        # the arm coming back ends the sweep
                self._end()
                self._begin(ms0, far_now, lo, hi)
                self.far = self.pos                                               # direction found afresh (as the app)
        self.looks += 1
        self.last_ms, self.last_lo, self.last_hi = ms, lo, hi
        self.peak = max(self.peak, changed)
        if self.dir == 0:
            return out
        self.lead = max(self.lead, hi - self.start_hi if self.dir > 0 else self.start_lo - lo)
        travel = max(int((self.far - self.start_pos) * self.dir), self.lead)
        if travel > self.best:
            self.best, self.progress_ms = travel, ms
        if self.fired:
            return out
        enough_looks = self.looks >= self.min_looks or (self.looks >= 2 and ms - self.start_ms >= self.min_span_ms)
        if not self.ready and enough_looks and ms - self.start_ms <= self.max_ms and travel >= self.min_travel:
            self.ready = True
        if self.ready:
            if self.progress_ms - self.start_ms > self.max_ms:
                self.miss("kept_going")                                           # still going the same way: walking
                self.fired = True
            elif ms - self.progress_ms >= self.stall_ms:
                return self._decide(ms)                                           # moving on the spot: the arm dropping
        return out


class Swipes:
    """Arm swipes and hand swipes together (SwipeLogic.Swipes, with no gesture zone and no pose check): the hand detector takes a
    small quick flick (2 to 40 squares, a fifth of the picture within 0.8 s) only at chest or shoulder height, never down by the floor
    where a pet walks by. Both share one Gate, so a sweep they both see counts once."""

    def __init__(self, hand_top: int = 120, hand_bottom: int = 650, tuning: "Tuning | None" = None):
        self.hand_top, self.hand_bottom = hand_top, hand_bottom
        self.tuning = tuning or Tuning()
        travel = SENSITIVITY.get(self.tuning.sensitivity, 1.0)
        time_ = 1.0 / travel
        self.gate = Gate()
        # low: only a quick sweep (a deliberate arm crosses its distance in about 0.3 s; someone walking past takes 0.8 s or more).
        # Gesture setup's fitted numbers replace the built-in 350 and 1500 (a fitted time already matches this person, so "low" then
        # takes off a quarter instead of the fixed 600 ms), as SwipeLogic.Swipes does
        t = self.tuning
        arm_ms = int(t.arm_ms * time_) if t.arm_ms else 600 if t.sensitivity == "low" else int(1500 * time_)
        self.arm = Detector(name="arm", min_travel=int((t.arm_travel or 350) * travel), max_ms=arm_ms, gate=self.gate)
        self.hand = Detector(name="hand", min_looks=3, min_changed=2, max_changed=40, hard_max=60, min_travel=int(200 * travel),
                             max_ms=int(800 * time_), repeat_ms=900, turn_back=60, gate=self.gate if self.tuning.hands else Gate())
        self.hands = 0

    def record(self, to: Callable[[dict[str, Any]], None]) -> None:
        self.arm.on_record = to
        self.hand.on_record = to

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
    arm_travel: int | None = None     # fitted by gesture setup on this mirror (None = the built-in 350 of 1000)
    arm_ms: int | None = None         # the same for the time a sweep may take (None = 1500 ms)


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


class Gestures:
    """Swipes on the Linux mirror: fed by presence's camera thread, one 32 x 24 grid per frame."""

    def __init__(self, settings: Any, now: Callable[[], int], log: Callable[[str, str], None] = lambda k, d: None,
                 http: Callable[[str, str, bytes | None, str], tuple[int, bytes]] | None = None,
                 flash: Callable[[bool], None] | None = None):
        self.settings = settings
        self.now = now
        self._log = log
        self._http = http or ha.call
        self._flash = flash
        self.swipes = 0
        self.last = ""
        self.last_ms = 0
        self._prev: list[int] | None = None
        self.strokes: deque[dict[str, Any]] = deque(maxlen=STROKES_KEPT)
        self._frames: deque[int] = deque(maxlen=FPS_WINDOW)
        self.setup = Setup(settings, now, log, on_saved=self._new_detector)
        self._new_detector()

    def enabled(self) -> bool:
        return bool(self.settings.get("swipes"))

    def tuning(self) -> Tuning:
        g = self.settings.get
        sens = str(g("swipe_sensitivity") or "normal")
        travel, ms = int(g("swipe_arm_travel") or 0), int(g("swipe_arm_ms") or 0)
        return Tuning(bool(g("swipe_arms")), bool(g("swipe_hands")), sens if sens in SENSITIVITY else "normal",
                      travel or None, min(ms, ARM_MS_MAX) or None)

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
        self._new_detector()
        t = self.tuning()
        self._log("settings", f"swipe tuning: arms {t.arms}, hands {t.hands}, {t.sensitivity}, camera turned {self.settings.get('gesture_rot')}")
        return None

    def _new_detector(self) -> None:
        """Start the detectors over with the saved tuning (changed, or gesture setup saved or forgot its numbers)."""
        self.detector = Swipes(tuning=self.tuning())
        self.detector.record(self._stroke)
        self._prev = None

    def wants_frames(self, video_playing: bool) -> bool:
        """The camera should hand over about 15 grids a second: swipes are on (not while a video plays), or a setup runs."""
        return self.setup.running() or (self.enabled() and not video_playing)

    def _stroke(self, rec: dict[str, Any]) -> None:
        """A stroke that went half way, and what became of it (numbers only): kept for /status and written to the diary, so a mirror
        whose swipes feel spotty says which rule turned them away."""
        self.strokes.append(rec)
        if rec["result"] == "swipe":
            return                                             # on_frame writes the swipe itself
        self._log("gesture_stroke", f"{rec['detector']} {rec['result']}: dir {rec['dir']}, travel {rec['travel']}, "
                                    f"{rec['dur_ms']} ms, {rec['looks']} looks, peak {rec['peak']}, from {rec['start']}")

    def fps(self) -> float:
        """Camera looks a second the swipes got lately (0 when none): fewer than about 7 and quick sweeps are only two looks."""
        f = list(self._frames)
        if len(f) < 2 or self.now() - f[-1] > 2000:
            return 0.0
        return round((len(f) - 1) * 1000 / max(1, f[-1] - f[0]), 1)

    def panes(self) -> list[str]:
        return [p for p in str(self.settings.get("swipe_panes") or "").split(",") if p]

    def on_frame(self, grid: list[int], thr: int, video_playing: bool) -> None:
        """One camera frame's 32 x 24 grid. Called on presence's camera thread. A running gesture setup takes every look and swipes
        wait, so a sweep made for the setup never changes the pane."""
        if self.setup.running() and len(grid) == GW * GH:
            prev, self._prev = self._prev, grid
            self.setup.on_look(compare(prev, grid, thr) if prev is not None else None)
            if not self.setup.running():
                self._new_detector()
            return
        if not self.enabled() or video_playing or len(grid) != GW * GH:
            self._prev = None
            return
        prev, self._prev = self._prev, grid
        now = self.now()
        self._frames.append(now)
        if prev is None:
            return
        look = compare(prev, grid, thr)
        rot = int(self.settings.get("gesture_rot"))
        pos = sideways(look["cx"], look["cy"], rot)
        sp = spread(look["min_x"], look["max_x"], look["min_y"], look["max_y"], rot) or (pos, pos, False)
        # no presence gate (Dec 11, 2026): "someone there" is any movement in the last half minute, so walking in opened it by
        # itself, and it turned away the first sweep of someone who had just stepped up. The detector tells walkers from sweepers.
        d = self.detector.update(now, look["changed"], pos, sp[0], sp[1], sp[2], vertical(look["cx"], look["cy"], rot))
        if d == 0:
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
        display = ha.display_of(url)
        base = ha.origin_of(url)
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
                "hand_swipes": self.detector.hands, "fps": self.fps(), "strokes": list(self.strokes)[-10:],
                "near_misses": {**self.detector.arm.misses, "hand": dict(self.detector.hand.misses)},
                "rotation": int(self.settings.get("gesture_rot")), "mirrored": bool(self.settings.get("gesture_mirror")),
                "tuning": {**self.tuning()._asdict(), "rotation": int(self.settings.get("gesture_rot")),
                           "mirrored": bool(self.settings.get("gesture_mirror")),
                           "up_travel": int(self.settings.get("swipe_up_travel") or 0) or None,
                           "up_ms": int(self.settings.get("swipe_up_ms") or 0) or None},
                "setup": self.setup.json()}
