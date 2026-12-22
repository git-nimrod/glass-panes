"""Panes: loading the shipped examples and checking any pane, whether shipped or saved from the builder.

No Home Assistant imports, so all of it is testable on its own. The structure of a pane is described by
schema/pane.schema.json (checked with schema_check.py); this adds what a schema cannot say: widget ids must be unique,
widgets must stay on the canvas, and flow references must point at real widgets and never loop.
"""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

from .schema_check import SchemaChecker

CANVAS_WIDTH = 1080            # a tall pane, the default: a mirror standing up
CANVAS_HEIGHT = 1920
# the two canvases a pane may have: tall (the panel stood up, as shipped) and wide (a mirror hung on its side)
ORIENTATIONS = {"tall": (1080, 1920), "wide": (1920, 1080)}
MAX_USER_PANES = 100
# A pane may hold up to MAX_WIDGETS widgets (the schema's maxItems), but at most MAX_BUILT of them may be built at once. A widget that can
# wait (deferrable_ids: its rule uses only entity, time and days conditions) is built only while its rule holds, so the alternatives that
# share one spot (a rain radar on wet days, a commute map otherwise) only count once each is showing. Issue #64; app 1.4.2 and the player.
MAX_WIDGETS = 128
MAX_BUILT = 64
_DEFER_KINDS = {"entity", "time", "days"}


def canvas_size(pane: Any) -> tuple[int, int]:
    """(width, height) of a pane's canvas: tall 1080 x 1920 unless it is a wide 1920 x 1080 pane."""
    canvas = pane.get("canvas") if isinstance(pane, dict) else None
    size = (canvas.get("width"), canvas.get("height")) if isinstance(canvas, dict) else None
    return size if size in ORIENTATIONS.values() else ORIENTATIONS["tall"]


def orientation_of(pane: Any) -> str:
    """"tall" or "wide"."""
    return "wide" if canvas_size(pane) == ORIENTATIONS["wide"] else "tall"


def canvas_for(orientation: Any) -> dict[str, int]:
    """The canvas object for "tall" or "wide" (anything else is tall)."""
    width, height = ORIENTATIONS.get(orientation, ORIENTATIONS["tall"])
    return {"width": width, "height": height}


# The sports widget's old "bug" layout and its bug_* options were taken out in 1.0.0. A pane or group saved with them would fail the
# schema and be set aside, so it is read back as the plain score rows instead.
REMOVED_SPORTS_OPTIONS = ("bug", "bug_by_league", "bug_marks", "bug_mark", "bug_mark_style", "bug_logos", "bug_tv", "bug_dress",
                          "bug_height", "bug_gap")


def upgrade_widgets(widgets: Any) -> bool:
    """Bring widgets saved by an older version up to this one, in place. True when something changed."""
    changed = False
    for w in widgets if isinstance(widgets, list) else ():
        if isinstance(w, dict) and w.get("type") == "radar" and isinstance(w.get("options"), dict):
            o = w["options"]
            if o.get("source") == "us_composite":           # the Iowa State composite was taken out in 1.0: the live map (NOAA) replaces it
                o["source"] = "live_map"
                changed = True
            for key in ("region", "layers"):
                changed = o.pop(key, None) is not None or changed
            continue
        if not isinstance(w, dict) or w.get("type") != "sports" or not isinstance(w.get("options"), dict):
            continue
        o = w["options"]
        if o.get("layout") == "bug":
            o["layout"] = "rows"
            changed = True
        for key in REMOVED_SPORTS_OPTIONS:
            if key in o:
                del o[key]
                changed = True
    return changed


def upgrade_pane(pane: Any) -> bool:
    """upgrade_widgets for a whole pane (anything that is not a pane is left for the check to refuse)."""
    return upgrade_widgets(pane.get("widgets")) if isinstance(pane, dict) else False


def load_json(path: Path) -> Any:
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


# An ha_card's card plus the templates it brings, as saved (the paste box takes 64 KB of YAML; JSON of the same card is about as big)
HA_CARD_MAX = 64 * 1024


def semantic_errors(pane: dict[str, Any]) -> list[str]:
    """What is wrong with a pane beyond its structure. Assumes the structure already passed the schema."""
    errors: list[str] = []
    widgets = {}
    width, height = canvas_size(pane)
    for widget in pane.get("widgets", []):
        wid = widget.get("id")
        if wid in widgets:
            errors.append(f"duplicate widget id '{wid}'")
        widgets[wid] = widget
        if widget.get("type") == "ha_card":
            opts = widget.get("options") or {}
            size = len(json.dumps([opts.get("card"), opts.get("templates")], separators=(",", ":")))
            if size > HA_CARD_MAX:
                errors.append(f"widget '{wid}': its card and templates are {size // 1024} KB, more than {HA_CARD_MAX // 1024} KB")
        try:
            if widget["x"] + widget["w"] > width or widget["y"] + widget["h"] > height:
                errors.append(f"widget '{wid}' runs off the {width}x{height} canvas")
        except (KeyError, TypeError):
            pass

    edges: dict[str, list[str]] = {}
    for wid, widget in widgets.items():
        flow = widget.get("flow")
        if not isinstance(flow, dict):
            continue
        after = flow.get("after", [])
        after = [after] if isinstance(after, str) else list(after)
        refs = after + ([flow["show_if"]] if flow.get("show_if") else [])
        for ref in refs:
            if ref == wid:
                errors.append(f"widget '{wid}' refers to itself in flow")
            elif ref not in widgets:
                errors.append(f"widget '{wid}' flows after '{ref}', which is not in the pane")
        edges[wid] = [r for r in after if r in widgets and r != wid]

    state: dict[str, int] = {}

    def visit(node: str, trail: list[str]) -> None:
        if state.get(node) == 2:
            return
        if state.get(node) == 1:
            errors.append("flow loop: " + " -> ".join(trail + [node]))
            return
        state[node] = 1
        for nxt in edges.get(node, []):
            visit(nxt, trail + [node])
        state[node] = 2

    for wid in edges:
        visit(wid, [])
    errors.extend(rule_errors(widgets))
    widget_list = [w for w in pane.get("widgets", []) if isinstance(w, dict)]
    built = len(widget_list) - len(deferrable_ids(pane))
    if built > MAX_BUILT:
        errors.append(
            f"{built} widgets are always built, more than {MAX_BUILT}. Only a widget whose show-when rule uses just entity, time and days "
            f"conditions (fixed height, no flow, no other widget looking at it, and a pane that doesn't fade widgets) can wait to be built"
        )
    return errors


def deferrable_ids(pane: dict[str, Any]) -> set[str]:
    """The widgets that wait to be built until their show-when rule holds (#64). Kept in step with the player's deferrableIds
    (player/conditions.js) and the mirror app's PaneDefer.kt; a test runs the same cases through all three.

    A widget can wait only when nothing needs it while it is off: its rule uses only entity, time and days conditions (presence fades
    widgets in and out, and a fade needs the widget there); it has a fixed height and no flow; no other widget looks at it (has_content
    and empty conditions, flow.after, flow.show_if); it isn't a whole-screen decoration; and the pane doesn't fade widgets."""
    motion = pane.get("motion")
    if isinstance(motion, dict) and motion.get("widgets") == "fade":
        return set()
    widgets = [w for w in pane.get("widgets", []) if isinstance(w, dict)]
    watched: set[str] = set()
    for widget in widgets:
        flow = widget.get("flow") if isinstance(widget.get("flow"), dict) else {}
        after = flow.get("after", [])
        watched.update([after] if isinstance(after, str) else [a for a in after if isinstance(a, str)])
        if isinstance(flow.get("show_if"), str):
            watched.add(flow["show_if"])
        for cond in _conditions(widget):
            if cond.get("kind") in ("has_content", "empty") and isinstance(cond.get("widget"), str):
                watched.add(cond["widget"])
    out: set[str] = set()
    for widget in widgets:
        wid = widget.get("id")
        if not isinstance(wid, str) or wid in watched or widget.get("auto_height") or widget.get("flow") is not None:
            continue
        if isinstance(widget.get("options"), dict) and widget["options"].get("whole_screen"):
            continue
        conds = _conditions(widget)
        if conds and all(c.get("kind") in _DEFER_KINDS for c in conds):
            out.add(wid)
    return out


def _conditions(widget: dict[str, Any]) -> list[dict[str, Any]]:
    rule = widget.get("show_when")
    conds = rule.get("conditions") if isinstance(rule, dict) else None
    return [c for c in conds if isinstance(c, dict)] if isinstance(conds, list) else []


# ------------------------------------------------------------------ "show when" rules

# which fields each kind of condition uses; anything else on it is a mistake worth naming
_CONDITION_FIELDS = {
    "has_content": {"kind", "widget"},
    "empty": {"kind", "widget"},
    "entity": {"kind", "slot", "test", "value"},
    "time": {"kind", "from", "to"},
    "days": {"kind", "days"},
    "presence": {"kind", "test"},
}


def _is_number(value: Any) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def _style_rule_errors(where: str, rule: dict[str, Any]) -> list[str]:
    """One conditional-formatting rule: the test needs the right kind of value."""
    test, value = rule.get("test"), rule.get("value")
    if test in ("above", "below"):
        return [] if _is_number(value) and "to" not in rule else [f"{where}: '{test}' needs a number as the value (and no 'to')"]
    if test == "between":
        return [] if _is_number(value) and _is_number(rule.get("to")) else [f"{where}: 'between' needs a number value and a number 'to'"]
    texts = value if isinstance(value, list) else [value]
    if "to" in rule or not texts or not all(isinstance(t, str) and t != "" for t in texts):
        return [f"{where}: '{test}' needs the state to compare with, as text or a list of texts (and no 'to')"]
    return []


def rule_errors(widgets: dict[str, dict[str, Any]]) -> list[str]:
    """Check every widget's `show_when` rule (and the older `flow.show_if`) in plain language. Assumes the structure already passed
    the schema. Widget references must exist, each kind must carry the right fields, and rules must not wait on each other in a circle
    (A shown while B has content, B shown while A has content), because such a pane can never settle on an answer."""
    errors: list[str] = []
    waits_on: dict[str, list[str]] = {}
    for wid, widget in widgets.items():
        rule = widget.get("show_when")
        refs: list[str] = []
        flow = widget.get("flow")
        if isinstance(flow, dict) and flow.get("show_if") in widgets and flow["show_if"] != wid:
            refs.append(flow["show_if"])                         # the older show_if is the same thing as a "has content" condition
        if isinstance(rule, dict):
            if widget.get("type") == "video":
                errors.append(f"widget '{wid}' is a looping video, which the display app plays by itself, so a show_when rule cannot switch it off; put the video on its own pane")
            for number, cond in enumerate(rule.get("conditions", []), start=1):
                where = f"widget '{wid}', condition {number}"
                kind = cond.get("kind")
                for extra in sorted(set(cond) - _CONDITION_FIELDS.get(kind, set())):
                    errors.append(f"{where} ({kind}): '{extra}' is not used by this kind of condition")
                if kind in ("has_content", "empty"):
                    target = cond.get("widget")
                    if target == wid:
                        errors.append(f"{where}: a widget cannot wait on itself")
                    elif target not in widgets:
                        errors.append(f"{where}: refers to widget '{target}', which is not in the pane")
                    else:
                        refs.append(target)
                elif kind == "entity":
                    test, value = cond.get("test"), cond.get("value")
                    if test in ("is", "is_not"):
                        texts = value if isinstance(value, list) else [value]
                        if not texts or not all(isinstance(t, str) and t != "" for t in texts):
                            errors.append(f"{where}: '{test}' needs the state to compare with, as text or a list of texts (for example \"on\")")
                    elif test in ("above", "below"):
                        if not _is_number(value):
                            errors.append(f"{where}: '{test}' needs a number as the value")
                    elif "value" in cond:                         # unavailable
                        errors.append(f"{where}: 'unavailable' does not take a value")
                elif kind == "time" and cond.get("from") == cond.get("to"):
                    errors.append(f"{where}: the time window starts and ends at {cond.get('from')}, so it is empty or all day; use two different times, or remove the condition")
        waits_on[wid] = refs
        if widget.get("type") == "table":
            for number, column in enumerate((widget.get("options") or {}).get("columns", []), start=1):
                where = f"widget '{wid}', column {number}"
                source = column.get("source")
                if source == "attribute" and not column.get("attribute"):
                    errors.append(f"{where}: an 'attribute' column needs the attribute's name")
                if source == "text" and not column.get("text"):
                    errors.append(f"{where}: a 'text' column needs the words to show")
                if source != "attribute" and "attribute" in column:
                    errors.append(f"{where}: 'attribute' is only used by an 'attribute' column")
                if source != "text" and "text" in column:
                    errors.append(f"{where}: 'text' is only used by a 'text' column")
                for rule_number, column_rule in enumerate(column.get("style_rules", []) or [], start=1):
                    errors.extend(_style_rule_errors(f"{where}, style rule {rule_number}", column_rule))
        for number, style_rule in enumerate(widget.get("style_rules", []) or [], start=1):
            errors.extend(_style_rule_errors(f"widget '{wid}', style rule {number}", style_rule))

    # circles: report each once, as a path that ends where it began
    state: dict[str, int] = {}
    reported: set[frozenset[str]] = set()

    def walk(node: str, trail: list[str]) -> None:
        if state.get(node) == 2:
            return
        if state.get(node) == 1:
            loop = trail[trail.index(node):]
            key = frozenset(loop)
            if key not in reported:
                reported.add(key)
                errors.append("these rules wait on each other and can never settle: " + " -> ".join(loop + [node]) + "; change one of them")
            return
        state[node] = 1
        for nxt in waits_on.get(node, []):
            walk(nxt, trail + [node])
        state[node] = 2

    for wid in waits_on:
        walk(wid, [])
    return errors


class PaneChecker:
    """Checks a whole pane: structure first, then the rules a schema cannot express."""

    def __init__(self, pane_schema: dict[str, Any]) -> None:
        self._schema = SchemaChecker(pane_schema)

    def check(self, pane: Any) -> list[str]:
        # every way in (save, create, drafts, groups, agents, an old builder tab) passes here, so a pane still using the removed
        # sports options is brought up to date in place first (upgrade_pane) instead of refused
        upgrade_pane(pane)
        errors = self._schema.check(pane)
        if not errors:
            errors = semantic_errors(pane)
        return errors


def load_shipped(base: Path) -> tuple[dict[str, dict[str, Any]], dict[str, Any], dict[str, Any], list[str]]:
    """Read the shipped panes, the pane schema and the widget registry from disk (blocking: call from an executor).

    Returns (panes by id, pane schema, widget registry, problems). A shipped pane that fails its own checks is left out and
    reported rather than served.
    """
    schema = load_json(base / "schema" / "pane.schema.json")
    registry = load_json(base / "schema" / "widgets.json")["widgets"]
    checker = PaneChecker(schema)
    panes: dict[str, dict[str, Any]] = {}
    problems: list[str] = []
    for path in sorted((base / "panes").glob("*.json")):
        pane = load_json(path)
        errors = checker.check(pane)
        if errors:
            problems.append(f"{path.name}: {'; '.join(errors[:3])}")
        elif pane["id"] != path.stem:
            problems.append(f"{path.name}: pane id '{pane['id']}' does not match the file name")
        else:
            panes[pane["id"]] = pane
    return panes, schema, registry, problems


def summarize(pane: dict[str, Any], source: str, customized: bool) -> dict[str, Any]:
    """The short form used in lists. `source` is 'shipped' or 'user'; `customized` means a saved pane replaces a shipped one."""
    return {
        "id": pane["id"],
        "name": pane["name"],
        "description": pane.get("description", ""),
        "source": source,
        "customized": customized,
        "widgets": len(pane.get("widgets", [])),
        "wide": orientation_of(pane) == "wide",
    }


# A dashboard address as the dashboard widget takes it (opt_ha_dashboard.path): lovelace/0, ang-day/today, dashboard-mirror.
DASHBOARD_PATH = re.compile(r"^[a-z0-9][a-z0-9_-]*(/[A-Za-z0-9_-]+)?$")
DASHBOARD_LOOK = {"hide_header", "transparent", "dark", "zoom", "fit"}


def dashboard_pane(path: Any, options: Any = None, orientation: Any = "tall") -> tuple[list[str], dict[str, Any] | None]:
    """A new pane showing a Home Assistant dashboard view: one dashboard widget filling the whole canvas (New pane, From a dashboard).
    The pane's schema check runs on it afterwards like any other, so the look options are checked there too."""
    clean = path.strip().strip("/") if isinstance(path, str) else None
    if not clean or not DASHBOARD_PATH.match(clean):
        return ["dashboard must be a dashboard address like lovelace/0 or ang-day/today"], None
    if options is not None and not isinstance(options, dict):
        return ["dashboard_options must be an object"], None
    extra = sorted(set(options or {}) - DASHBOARD_LOOK)
    if extra:
        return [f"dashboard_options: unknown setting '{extra[0]}'"], None
    # fit: the biggest size (up to 2x) at which the whole view fits the pane (tall 1080 x 1920 or wide 1920 x 1080), cards laid out again for that size and
    # drawn sharp, so a dashboard made for a desktop or a phone fills the mirror in big readable cards and nothing is cut off
    look = {"hide_header": True, "transparent": True, "dark": True, "fit": True, **(options or {})}
    canvas = canvas_for(orientation)
    widget = {"id": "dashboard", "type": "ha_dashboard", "x": 0, "y": 0, "w": canvas["width"], "h": canvas["height"],
              "options": {"path": clean, **look}}
    return [], {"schema_version": 1, "id": "", "name": "", "canvas": canvas,
                "background": "#000000", "widgets": [widget]}
