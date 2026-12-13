"""Gesture setup on the Linux kiosk, one sweep at a time: a port of the Android app's GestureSetup.kt (Recorder, Manual, fitManual,
encode/decode) without the body-outline model (the Linux kiosk has no pose check and no gesture zone, so no stick figure, no "where
to stand" and no hand raised to the head: Home Assistant's setup screen does pick, keep, redo and finish).

GET /gesture/setup?start=1 opens it; the person picks a gesture in Home Assistant (step=<id>), stands still, makes ONE sweep, sees
what was caught on the mirror and in Home Assistant, and keeps it (keep=1) or does it again (redo=1). finish=1 fits what was kept
and saves it. Up and down sweeps are optional; the Linux kiosk does not act on them, but they tell which way the camera is turned.

NUMBERS ONLY, like everything the camera does here: each stroke becomes a few numbers (kind, direction, travel, time, looks, peak
squares, height). No picture is kept or sent. Every setup ADDS its sweeps to the mirror's pool (up to POOL_MAX), so a second setup,
or another person in the house, makes the fit better rather than replacing it.
"""
from __future__ import annotations

import json
import threading
import time
from typing import Any, Callable, NamedTuple

POOL_MAX = 400                # samples kept on the mirror, newest last
MIN_PER_DIR = 6               # kept arm sweeps each way before a setup changes anything
TARGET = 10                   # sweeps of one gesture a setup asks for
ARM_MS_MAX = 1500             # the longest a fitted sweep may take, whatever setup saw
UP_MS_MAX = 1200
IDLE_MS = 10 * 60_000         # a setup nobody touches for this long ends by itself, nothing saved
FIT_KEYS = ("swipe_arm_travel", "swipe_arm_ms", "swipe_up_travel", "swipe_up_ms")


class Stroke(NamedTuple):
    """One stroke along one of the camera's own axes ('x' or 'y'), before we know which way the person faces."""
    axis: str
    dir: int
    travel: int
    ms: int
    looks: int
    peak: int
    up: int


class Sample(NamedTuple):
    """One kept sweep: kind "arm", "hand" or "up" (a sweep up or down); dir -1 = towards the person's left (or upwards)."""
    kind: str
    dir: int
    travel: int
    ms: int
    looks: int
    peak: int
    up: int


class Axes(NamedTuple):
    """A camera look as both recorders take it: centre and spread along x and along y, 0..1000 (-1 = nothing moved)."""
    changed: int
    x: int
    x_lo: int
    x_hi: int
    y: int
    y_lo: int
    y_hi: int

    @staticmethod
    def of(look: dict[str, int], gw: int = 32, gh: int = 24) -> "Axes":
        """From gestures.compare()'s answer."""
        if look["cx"] < 0 or look["cy"] < 0 or look["max_x"] < 0 or look["max_y"] < 0:
            return Axes(look["changed"], -1, -1, -1, -1, -1, -1)
        return Axes(look["changed"], look["cx"], look["min_x"] * 1000 // gw, (look["max_x"] + 1) * 1000 // gw,
                    look["cy"], look["min_y"] * 1000 // gh, (look["max_y"] + 1) * 1000 // gh)


class Recorder:
    """Records strokes along one axis, more leniently than the swipe detector (it must also see the sweeps the detector would miss,
    or the fit could never loosen it). A stroke ends after gap_ms with no usable look, or when it turns round by turn_back; it is
    kept when it went at least min_travel (of 1000) over at least min_looks looks within max_ms. Travel is measured the detector's
    way: the further of the smoothed centre and the leading edge."""

    def __init__(self, axis: str, min_changed: int = 5, hard_max: int = 320, min_travel: int = 150, min_looks: int = 3,
                 max_ms: int = 3000, gap_ms: int = 350, turn_back: int = 80):
        self.axis, self.min_changed, self.hard_max, self.min_travel = axis, min_changed, hard_max, min_travel
        self.min_looks, self.max_ms, self.gap_ms, self.turn_back = min_looks, max_ms, gap_ms, turn_back
        self.active = False
        self.start_ms = self.last_ms = self.far_ms = self.looks = 0
        self.start_pos = self.pos = self.far = 0.0
        self.start_lo = self.start_hi = self.lead = self.dir = self.peak = 0
        self.up_sum = self.up_n = 0

    def _begin(self, ms: int, p: float, lo: int, hi: int, changed: int, up: int) -> None:
        self.active = True
        self.start_ms = self.last_ms = self.far_ms = ms
        self.looks = 1
        self.start_pos = self.pos = self.far = p
        self.start_lo, self.start_hi, self.lead, self.dir, self.peak = lo, hi, 0, 0, changed
        self.up_sum, self.up_n = (up, 1) if up >= 0 else (0, 0)

    def _finish(self) -> Stroke | None:
        if not self.active:
            return None
        self.active = False
        if self.dir == 0:
            return None
        travel = max(int((self.far - self.start_pos) * self.dir), self.lead)
        ms = self.far_ms - self.start_ms              # to where it got furthest: the arm turning back is not part of the sweep
        if travel < self.min_travel or self.looks < self.min_looks or ms > self.max_ms:
            return None
        return Stroke(self.axis, self.dir, travel, ms, self.looks, self.peak, self.up_sum // self.up_n if self.up_n else -1)

    def flush(self) -> Stroke | None:
        """End whatever stroke is open (the step is over)."""
        return self._finish()

    def feed(self, ms: int, changed: int, p: int, lo: int, hi: int, up: int) -> Stroke | None:
        """One look along this axis. Returns a stroke when one just ended."""
        out = None
        if self.active and ms - self.last_ms > self.gap_ms:
            out = self._finish()
        if changed > self.hard_max:                   # the whole picture changed: a body, the light
            self.active = False
            return out
        if p < 0 or changed < self.min_changed:
            return out
        if not self.active:
            self._begin(ms, float(p), lo, hi, changed, up)
            return out
        self.pos = self.pos * 0.4 + p * 0.6
        if self.dir == 0:
            if abs(self.pos - self.start_pos) >= 30:
                self.dir = 1 if self.pos > self.start_pos else -1
                self.far, self.far_ms = self.pos, ms
        else:
            if (self.pos - self.far) * self.dir > 0:
                self.far, self.far_ms = self.pos, ms
            if (self.pos - self.far) * self.dir < -self.turn_back:      # turned round: keep what came before
                far_now, ms0, d = self.far, self.far_ms, self.dir
                out = self._finish() or out
                self._begin(ms0, far_now, lo, hi, changed, up)
                self.dir, self.far = -d, self.pos
        self.looks += 1
        self.last_ms = ms
        self.peak = max(self.peak, changed)
        if up >= 0:
            self.up_sum += up
            self.up_n += 1
        if self.dir != 0:
            self.lead = max(self.lead, hi - self.start_hi if self.dir > 0 else self.start_lo - lo)
        return out


class Gesture(NamedTuple):
    id: str
    kind: str          # "arm" or "up" (a sweep up or down)
    dir: int           # -1 = towards the person's left, or upwards; +1 = their right, or downwards


GESTURES = (Gesture("arm_left", "arm", -1), Gesture("arm_right", "arm", 1), Gesture("up", "up", -1), Gesture("down", "up", 1))


class Capture(NamedTuple):
    """What the camera caught of one sweep: along each axis, the first stroke that went most of the way of the longest one."""
    x: Stroke | None
    y: Stroke | None

    @property
    def best(self) -> Stroke | None:
        both = [s for s in (self.x, self.y) if s is not None]
        return max(both, key=lambda s: s.travel) if both else None

    def on(self, axis: str) -> Stroke | None:
        return self.x if axis == "x" else self.y


def sweep_of(strokes: list[Stroke]) -> Stroke | None:
    """The sweep among one axis's strokes: the first that went at least 70 % as far as the longest (not the arm being lifted
    before it, nor the arm coming back after)."""
    if not strokes:
        return None
    longest = max(s.travel for s in strokes)
    return next(s for s in strokes if s.travel * 10 >= longest * 7)


class Manual:
    """One setup, a sweep at a time (GestureSetup.Manual). Phases: pick (no gesture chosen, or every gesture has its TARGET), settle
    (wait until the picture has been still for settle_ms), go (the sweep: everything that moves is recorded until it has been still
    again for end_ms, at most max_ms), caught (waiting for keep or redo; what moves now is ignored)."""

    def __init__(self, settle_ms: int = 600, end_ms: int = 500, max_ms: int = 5000, busy_min: int = 5, caught_for_ms: int = 20_000):
        self.settle_ms, self.end_ms, self.max_ms, self.busy_min, self.caught_for_ms = settle_ms, end_ms, max_ms, busy_min, caught_for_ms
        self.phase = "pick"
        self.gesture: Gesture | None = None
        self.caught: Capture | None = None
        self.kept: dict[str, list[Capture]] = {}
        self.redone = 0
        self.missed = 0
        self.phase_ms = 0
        self._last_busy_ms = -(10 ** 12)
        self._first_move_ms = 0
        self._moved = False
        self._rec_x, self._rec_y = Recorder("x"), Recorder("y")
        self._seen_x: list[Stroke] = []
        self._seen_y: list[Stroke] = []

    def count(self, gid: str) -> int:
        return len(self.kept.get(gid, []))

    def _settle(self, ms: int) -> None:
        self.phase, self.phase_ms, self._last_busy_ms, self.caught = "settle", ms, ms, None

    def pick(self, gid: str, ms: int) -> bool:
        g = next((g for g in GESTURES if g.id == gid), None)
        if g is None:
            return False
        self.gesture = g
        self._settle(ms)
        return True

    def _arm(self, ms: int) -> None:
        self._rec_x, self._rec_y = Recorder("x"), Recorder("y")
        self._seen_x, self._seen_y, self._moved = [], [], False
        self.phase, self.phase_ms = "go", ms

    def keep(self, ms: int) -> bool:
        """Keep the sweep that was caught. Then the same gesture again, or the next one that still wants sweeps, or pick when all
        have theirs."""
        g, c = self.gesture, self.caught
        if g is None or c is None or self.phase != "caught":
            return False
        self.kept.setdefault(g.id, []).append(c)
        if self.count(g.id) >= TARGET:
            i = GESTURES.index(g)
            want = [x for x in GESTURES if self.count(x.id) < TARGET]
            nxt = next((x for x in want if GESTURES.index(x) > i), want[0] if want else None)
            if nxt is None:
                self.gesture, self.phase, self.phase_ms, self.caught = None, "pick", ms, None
                return True
            self.gesture = nxt
        self._settle(ms)
        return True

    def redo(self, ms: int) -> bool:
        """Throw the caught sweep away and try again."""
        if self.phase not in ("caught", "go"):
            return False
        if self.phase == "caught":
            self.redone += 1
        self._settle(ms)
        return True

    def look(self, ms: int, a: Axes) -> None:
        busy = a.changed >= self.busy_min
        if self.phase == "settle":
            if busy:
                self._last_busy_ms = ms
            elif ms - self._last_busy_ms >= self.settle_ms:
                self._arm(ms)
        elif self.phase == "go":
            if (s := self._rec_x.feed(ms, a.changed, a.x, a.x_lo, a.x_hi, a.y)) is not None:
                self._seen_x.append(s)
            if (s := self._rec_y.feed(ms, a.changed, a.y, a.y_lo, a.y_hi, a.x)) is not None:
                self._seen_y.append(s)
            if busy:
                if not self._moved:
                    self._moved, self._first_move_ms = True, ms
                self._last_busy_ms = ms
            if self._moved and (ms - self._last_busy_ms >= self.end_ms or ms - self._first_move_ms >= self.max_ms):
                for rec, seen in ((self._rec_x, self._seen_x), (self._rec_y, self._seen_y)):
                    if (s := rec.flush()) is not None:
                        seen.append(s)
                c = Capture(sweep_of(self._seen_x), sweep_of(self._seen_y))
                if c.best is None:                    # something moved, but nothing went far enough
                    self.missed += 1
                    self._settle(ms)
                else:
                    self.caught, self.phase, self.phase_ms = c, "caught", ms
        elif self.phase == "caught" and ms - self.phase_ms >= self.caught_for_ms:     # left unanswered: not kept
            self.redone += 1
            self._settle(ms)


# ------------------------------------------------------------------ fitting (GestureSetup.fitManual)
def axis_of(rot: int) -> str:
    """Which camera axis a turn reads sideways: 90 and 270 use y, 0 and 180 use x."""
    return "y" if rot in (90, 270) else "x"


def sideways_dir(raw_dir: int, rot: int) -> int:
    """A camera-axis direction as gestures.sideways gives it for `rot` (90 and 180 count the axis backwards)."""
    return -raw_dir if rot in (90, 180) else raw_dir


def vertical_dir(raw_dir: int, rot: int) -> int:
    """Which way a stroke along the camera's up-and-down axis goes in the upright picture: -1 = up."""
    return -raw_dir if rot in (270, 180) else raw_dir


def percentile(v: list[int], p: int) -> int:
    """The p-th percentile (0..100), nearest rank; 0 for none."""
    if not v:
        return 0
    s = sorted(v)
    return s[max(0, min(len(s) - 1, int((p / 100) * (len(s) - 1) + 0.5)))]


class Fit(NamedTuple):
    ok: bool
    problem: str | None
    rot: int
    mirrored: bool
    arm_travel: int | None
    arm_ms: int | None
    up_travel: int | None
    up_ms: int | None
    pool: list[Sample]
    kept: dict[str, int]
    used: dict[str, int]


def fit_manual(kept: dict[str, list[Capture]], rot: int, mirrored: bool, pool: list[Sample]) -> Fit:
    """Fit what a setup kept, given the mirror's current turn and mirroring and its sample pool. Pure.
    - The sideways axis is where the arm sweeps went furthest (and the up/down sweeps least).
    - With up/down sweeps kept, the camera's turn is the one of that axis's two in which "up" goes up; otherwise the current turn is
      kept when its axis matches (else 270 for y, 0 for x).
    - Mirrored is what makes most left/right sweeps go the way they were meant.
    - Limits from the pool: travel 60 % of the 20th percentile, time 1.5 x the 75th, clamped."""
    kept_count = {g.id: len(kept.get(g.id, [])) for g in GESTURES}
    side = [g for g in GESTURES if g.kind == "arm"]
    up_down = [g for g in GESTURES if g.kind == "up"]

    def travel_on(gs: list[Gesture], ax: str) -> int:
        return sum((c.on(ax).travel if c.on(ax) else 0) for g in gs for c in kept.get(g.id, []))
    score_y = travel_on(side, "y") + travel_on(up_down, "x")
    score_x = travel_on(side, "x") + travel_on(up_down, "y")
    axis = "y" if score_y >= score_x else "x"
    other = "x" if axis == "y" else "y"
    pair = (270, 90) if axis == "y" else (0, 180)

    def up_votes(r: int) -> int:
        return sum(1 for g in up_down for c in kept.get(g.id, []) if (s := c.on(other)) is not None and vertical_dir(s.dir, r) == g.dir)
    v0, v1 = up_votes(pair[0]), up_votes(pair[1])
    new_rot = pair[0] if v0 > v1 else pair[1] if v1 > v0 else rot if axis_of(rot) == axis else pair[0]
    mirror_votes = normal_votes = 0
    for g in side:
        for c in kept.get(g.id, []):
            s = c.on(axis)
            if s is None:
                continue
            if sideways_dir(s.dir, new_rot) == g.dir:
                mirror_votes += 1
            else:
                normal_votes += 1
    new_mirrored = mirrored if mirror_votes == normal_votes else mirror_votes > normal_votes
    # the sweeps as the person made them; one that went the other way from the rest is a slip and is left out
    fresh: list[Sample] = []
    used: dict[str, int] = {}
    for g in GESTURES:
        n = 0
        for c in kept.get(g.id, []):
            if g.kind == "up":
                s = c.on(other)
                if s is None or vertical_dir(s.dir, new_rot) != g.dir:
                    continue
            else:
                s = c.on(axis)
                if s is None:
                    continue
                d = sideways_dir(s.dir, new_rot)
                if (d if new_mirrored else -d) != g.dir:
                    continue
            fresh.append(Sample(g.kind, g.dir, s.travel, s.ms, s.looks, s.peak, s.up))
            n += 1
        used[g.id] = n
    arm_l, arm_r = used["arm_left"], used["arm_right"]
    if arm_l < MIN_PER_DIR or arm_r < MIN_PER_DIR:
        problem = (f"Kept {arm_l} swipes towards your left and {arm_r} towards your right; "
                   f"at least {MIN_PER_DIR} of each are needed")
        return Fit(False, problem, rot, mirrored, None, None, None, None, pool, kept_count, used)
    everything = (pool + fresh)[-POOL_MAX:]

    def limits(kind: str, t_lo: int, t_hi: int, m_lo: int, m_hi: int) -> tuple[int, int] | None:
        k = [s for s in everything if s.kind == kind]
        if sum(1 for s in k if s.dir < 0) < MIN_PER_DIR or sum(1 for s in k if s.dir > 0) < MIN_PER_DIR:
            return None
        # time: 1.5 x the 75th percentile, never more than the MAX: a time that long lets someone walking by pass for a sweep
        return (max(t_lo, min(t_hi, int(0.6 * percentile([s.travel for s in k], 20)))),
                max(m_lo, min(m_hi, int(1.5 * percentile([s.ms for s in k], 75)))))
    arm = limits("arm", 200, 500, 600, ARM_MS_MAX)
    up = limits("up", 200, 500, 400, UP_MS_MAX)
    return Fit(True, None, new_rot, new_mirrored, arm and arm[0], arm and arm[1], up and up[0], up and up[1],
               everything, kept_count, used)


# ------------------------------------------------------------------ the pool as one setting (same text as the Android app)
_LETTER = {"hand": "h", "up": "v", "arm": "a"}
_KIND = {v: k for k, v in _LETTER.items()}


def encode(pool: list[Sample]) -> str:
    """`a,-1,520,430,7,40,500;v,1,...` (kind letter, dir, travel, ms, looks, peak, up)."""
    return ";".join(f"{_LETTER.get(s.kind, 'a')},{s.dir},{s.travel},{s.ms},{s.looks},{s.peak},{s.up}" for s in pool[-POOL_MAX:])


def decode(text: str | None) -> list[Sample]:
    """encode() backwards; anything that does not parse is dropped."""
    out = []
    for row in (text or "").split(";"):
        p = row.split(",")
        if len(p) != 7 or p[0] not in _KIND:
            continue
        try:
            n = [int(x) for x in p[1:]]
        except ValueError:
            continue
        if n[0] in (-1, 1):
            out.append(Sample(_KIND[p[0]], *n))
    return out[-POOL_MAX:]


# ------------------------------------------------------------------ the setup on the mirror (GestureSetupScreen, without the screen)
class Setup:
    """Runs one setup at a time on the camera thread's looks (Gestures.on_frame hands them over first: while it runs, normal swipes
    are paused, so a sweep never changes the pane). The mirror's screen is the player page: it reads `screen()` through /sign."""

    def __init__(self, settings: Any, now: Callable[[], int], log: Callable[[str, str], None] = lambda k, d: None,
                 on_saved: Callable[[], None] = lambda: None, wall: Callable[[], float] = time.time):
        self.settings, self.now, self._log, self._on_saved, self._wall = settings, now, log, on_saved, wall
        self.lock = threading.Lock()
        self.state = "idle"               # idle | running | done | failed | stopped
        self.session: Manual | None = None
        self._touched_ms = 0
        # called when a setup starts or ends: the camera reader picks its frame rate when it starts (agent.camera_rate_changed)
        self.on_running: Callable[[], None] = lambda: None

    def running(self) -> bool:
        return self.state == "running"

    def start(self, camera_ok: bool) -> str | None:
        if not camera_ok:
            return "the mirror's camera isn't running (switch Presence on, or check the camera)"
        with self.lock:
            if self.running():
                return "a gesture setup is already running"
            self.session, self.state = Manual(), "running"
            self._touched_ms = self.now()
        self._log("gesture", "setup started (one sweep at a time)")
        self.on_running()
        return None

    def stop(self) -> str | None:
        with self.lock:
            if not self.running():
                return "no gesture setup is running"
            self.session, self.state = None, "stopped"
        self._log("gesture", "setup stopped, nothing saved")
        self.on_running()
        return None

    def forget(self) -> str | None:
        """Every sample and fitted number goes; the camera turn and mirroring stay as they are."""
        if self.running():
            return "a gesture setup is running; stop it first"
        self.settings.update(gesture_samples="", gesture_setup_sessions=0, gesture_setup_last="", **{k: 0 for k in FIT_KEYS})
        self.state = "idle"
        self._log("gesture", "setup forgotten: built-in swipe numbers again")
        self._on_saved()
        return None

    def _with(self, what: Callable[[Manual, int], bool], refused: str) -> str | None:
        with self.lock:
            if not self.running() or self.session is None:
                return "no gesture setup is running"
            now = self._touched_ms = self.now()
            return None if what(self.session, now) else refused

    def pick(self, gid: str) -> str | None:
        return self._with(lambda s, now: s.pick(gid, now), "step must be one of " + ", ".join(g.id for g in GESTURES))

    def keep(self) -> str | None:
        return self._with(lambda s, now: s.keep(now), "no sweep is waiting to be kept")

    def redo(self) -> str | None:
        return self._with(lambda s, now: s.redo(now), "there is no sweep to do again")

    def finish(self) -> str | None:
        """Fit what was kept and save it."""
        with self.lock:
            if not self.running() or self.session is None:
                return "no gesture setup is running"
            s, self.session = self.session, None
            g = self.settings.get
            pool = decode(g("gesture_samples"))
            f = fit_manual(s.kept, int(g("gesture_rot")), bool(g("gesture_mirror")), pool)
            sessions = int(g("gesture_setup_sessions") or 0) + (1 if f.ok else 0)
            last = self._result(f, s, sessions)
            values: dict[str, Any] = {"gesture_setup_last": json.dumps(last)}
            if f.ok:
                values.update(gesture_rot=f.rot, gesture_mirror=1 if f.mirrored else 0, gesture_samples=encode(f.pool),
                              gesture_setup_sessions=sessions, swipe_sensitivity="normal", swipes=1, swipe_arms=True,
                              swipe_arm_travel=f.arm_travel or 0, swipe_arm_ms=f.arm_ms or 0,
                              swipe_up_travel=f.up_travel or 0, swipe_up_ms=f.up_ms or 0)
            self.settings.update(**values)
            self.state = "done" if f.ok else "failed"
        self._log("gesture", f"setup {self.state}: " + json.dumps(last))
        self._on_saved()
        self.on_running()
        return None

    def _result(self, f: Fit, s: Manual, sessions: int) -> dict[str, Any]:
        arms = f.kept["arm_left"] + f.kept["arm_right"]
        return {"ok": f.ok, "problem": f.problem, "kept": f.kept, "used": f.used, "redone": s.redone, "missed": s.missed,
                # the old names, so an older Home Assistant still shows a result
                "caught_arm": f.used["arm_left"] + f.used["arm_right"], "arms": arms, "caught_hand": 0, "hands": 0,
                "rotation": f.rot, "mirrored": f.mirrored, "arm_travel": f.arm_travel, "arm_ms": f.arm_ms,
                "hand_travel": None, "hand_ms": None, "up_travel": f.up_travel, "up_ms": f.up_ms, "shoulders": None,
                "head_line": None, "skipped": [], "samples": len(f.pool), "sessions": sessions, "at": int(self._wall())}

    def on_look(self, look: dict[str, int] | None) -> bool:
        """One camera look (gestures.compare() of two frames; None for the first frame). True while a setup uses the camera, so
        normal swipes leave it alone."""
        if not self.running():
            return False
        with self.lock:
            s = self.session
            if s is None:
                return False
            now = self.now()
            if look is not None:
                s.look(now, Axes.of(look))
            idle = now - self._touched_ms > IDLE_MS
        if idle:
            self._log("gesture", "setup left alone for 10 minutes")
            self.stop()
        return True

    def _shown(self, c: Capture, g: Gesture | None) -> Stroke | None:
        """The stroke of a capture that is the gesture, going by how the camera is turned now (the longer one when that axis has none)."""
        side = axis_of(int(self.settings.get("gesture_rot")))
        axis = ("x" if side == "y" else "y") if g is not None and g.kind == "up" else side
        return c.on(axis) or c.best

    def json(self) -> dict[str, Any]:
        """The `setup` block of /gesture, the same shape as the Android app's (no body-outline fields). Numbers only."""
        g = self.settings.get
        out: dict[str, Any] = {"state": self.state}
        with self.lock:
            s = self.session
            if self.running() and s is not None:
                c = self._shown(s.caught, s.gesture) if s.caught else None
                out.update({"manual": True, "step": s.gesture.id if s.gesture else None, "phase": s.phase,
                            "counts": {x.id: s.count(x.id) for x in GESTURES}, "target": TARGET,
                            "count": s.count(s.gesture.id) if s.gesture else 0,
                            "caught": {"travel": c.travel, "ms": c.ms} if c else None, "redone": s.redone, "missed": s.missed})
        try:
            last = json.loads(g("gesture_setup_last") or "null")
        except ValueError:
            last = None
        out.update({"sessions": int(g("gesture_setup_sessions") or 0), "samples": len(decode(g("gesture_samples"))),
                    "fitted": int(g("swipe_arm_travel") or 0) > 0, "last": last})
        return out

    def screen(self) -> dict[str, Any] | None:
        """What the mirror's own screen shows while a setup runs (the player draws it from /sign), or None."""
        with self.lock:
            s = self.session
            if not self.running() or s is None:
                return None
            c = self._shown(s.caught, s.gesture) if s.caught else None
            return {"step": s.gesture.id if s.gesture else None, "phase": s.phase, "count": s.count(s.gesture.id) if s.gesture else 0,
                    "target": TARGET, "caught": {"travel": c.travel, "ms": c.ms, "dir": c.dir} if c else None}
