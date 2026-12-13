"""Widgets people add themselves, without changing the integration (public issue #43).

Each one is a folder in Home Assistant's config folder:

    config/glass_panes/widgets/<name>/widget.json   what the builder and agents need: label, slots, options, looks, starting size
    config/glass_panes/widgets/<name>/widget.js     an ES module whose `render(ctx)` draws it (the same ctx a built-in widget gets)

The widget's type in a pane is `custom:<name>`. This module reads the folders (scan) and adds what it finds to the widget registry and
to a copy of the pane schema's `$defs` (merge), so the builder's Add drawer, its "More options" form and the agent tools treat a custom
widget like a built-in one. The player loads widget.js only when a pane uses it (player/widgets.js `customWidget`).

What a custom widget can NOT do to the rest of the integration:
- A pane that uses one stays valid whatever happens to the folder: the pane schema accepts any `custom:<name>` type and does not check
  its options (like a Lovelace custom card's config), so editing or removing a folder never sets a saved pane aside.
- A broken widget.json is skipped and reported (log + the builder), never raised: the integration still starts.
- Its files are served without a login from /glass_panes/widgets/ (assets.py), exactly like config/www is served from /local/, so only
  code and pictures belong there, never tokens.

No Home Assistant imports, so tests can run it on a plain folder.
"""

from __future__ import annotations

import copy
import hashlib
import json
import re
from pathlib import Path
from typing import Any

from .schema_check import SchemaChecker, unsupported_keywords

PREFIX = "custom:"
NAME = re.compile(r"^[a-z][a-z0-9_]{0,39}$")
SLOT = re.compile(r"^[a-z][a-z0-9_]{0,39}$")
GROUPS = ("words", "home", "media", "fun", "sky", "decorations")     # the Add drawer's chips (panel WIDGET_GROUPS)
SLOT_KINDS = ("entity", "entities")                                   # the other kinds (checks, feeds) need builder editors of their own
MAX_WIDGETS = 50
MAX_JSON = 64 * 1024
MAX_JS = 1024 * 1024
MAX_LOOKS = 24
DEFAULT_BOX = {"w": 480, "h": 240}
FILES = ("widget.json", "widget.js")


def type_of(name: str) -> str:
    return PREFIX + name


def is_custom(widget_type: Any) -> bool:
    return isinstance(widget_type, str) and widget_type.startswith(PREFIX)


def _text(spec: dict[str, Any], key: str, limit: int, problems: list[str], required: bool = False) -> str | None:
    value = spec.get(key)
    if value is None and not required:
        return None
    if not isinstance(value, str) or not value.strip() or len(value) > limit:
        problems.append(f"'{key}' must be text of 1 to {limit} characters")
        return None
    return value.strip()


def _slots(raw: Any, problems: list[str]) -> dict[str, Any]:
    if raw is None:
        return {}
    if not isinstance(raw, dict) or len(raw) > 8:
        problems.append("'slots' must be an object with at most 8 slots")
        return {}
    out: dict[str, Any] = {}
    for name, slot in raw.items():
        if not isinstance(name, str) or not SLOT.match(name) or name.startswith("when_"):
            problems.append(f"slot '{name}': a slot name is lowercase letters, digits and _ (and does not start with when_)")
            continue
        if not isinstance(slot, dict):
            problems.append(f"slot '{name}' must be an object")
            continue
        kind = slot.get("kind", "entity")
        if kind not in SLOT_KINDS:
            problems.append(f"slot '{name}': kind must be entity (one) or entities (a list)")
            continue
        domains = slot.get("domains", [])
        if not isinstance(domains, list) or not all(isinstance(d, str) and re.match(r"^[a-z0-9_]+$", d) for d in domains):
            problems.append(f"slot '{name}': domains must be a list like [\"weather\"] or [\"sensor\", \"input_number\"]")
            continue
        label = slot.get("label", name.replace("_", " ").capitalize())
        if not isinstance(label, str) or not label.strip() or len(label) > 60:
            problems.append(f"slot '{name}': label must be text of 1 to 60 characters")
            continue
        out[name] = {"kind": kind, "domains": list(domains), "required": slot.get("required") is True, "label": label.strip()}
    return out


def _options(raw: Any, problems: list[str]) -> dict[str, Any]:
    """The options' JSON Schema properties, limited to the keywords the integration's own checker knows (and no $ref)."""
    if raw is None:
        return {}
    if not isinstance(raw, dict) or len(raw) > 60:
        problems.append("'options' must be an object of at most 60 options, each a JSON Schema like {\"type\": \"boolean\", \"default\": true}")
        return {}
    out: dict[str, Any] = {}
    for name, prop in raw.items():
        if not isinstance(name, str) or not SLOT.match(name):
            problems.append(f"option '{name}': an option name is lowercase letters, digits and _")
            continue
        if not isinstance(prop, dict):
            problems.append(f"option '{name}' must be a JSON Schema object")
            continue
        bad = unsupported_keywords(prop) | ({"$ref"} if "$ref" in json.dumps(prop) else set())
        if bad:
            problems.append(f"option '{name}' uses {', '.join(sorted(bad))}, which Lemon Glass Panes does not read")
            continue
        out[name] = prop
    return out


def _defaults(raw: Any, style_def: dict[str, Any] | None, options: dict[str, Any], problems: list[str]) -> dict[str, Any]:
    """What a new widget starts with: its box, and optionally a style and options (as ops.DEFAULTS has for built-ins)."""
    raw = {} if raw is None else raw
    if not isinstance(raw, dict):
        problems.append("'defaults' must be an object like {\"w\": 480, \"h\": 240}")
        raw = {}
    out: dict[str, Any] = dict(DEFAULT_BOX)
    for key, top in (("w", 1080), ("h", 1920)):
        if key in raw:
            value = raw[key]
            if isinstance(value, int) and not isinstance(value, bool) and 40 <= value <= top:
                out[key] = value
            else:
                problems.append(f"defaults.{key} must be a whole number from 40 to {top}")
    if raw.get("auto_height") is True:
        out["auto_height"] = True
    if "style" in raw:
        errors = _check(raw["style"], style_def)
        if errors:
            problems.append("defaults.style: " + errors[0])
        else:
            out["style"] = copy.deepcopy(raw["style"])
    if "options" in raw:
        errors = _check(raw["options"], {"type": "object", "properties": options})
        if errors:
            problems.append("defaults.options: " + errors[0])
        else:
            out["options"] = copy.deepcopy(raw["options"])
    return out


def _check(value: Any, schema: dict[str, Any] | None) -> list[str]:
    if schema is None:
        return [] if isinstance(value, dict) else ["must be an object"]
    try:
        return SchemaChecker(schema).check(value)
    except ValueError as err:          # a $ref in the schema handed in (style's own refs are resolved by the caller)
        return [str(err)]


def _looks(raw: Any, problems: list[str]) -> list[dict[str, Any]]:
    if raw is None:
        return []
    if not isinstance(raw, list) or len(raw) > MAX_LOOKS:
        problems.append(f"'looks' must be a list of at most {MAX_LOOKS} looks")
        return []
    out = []
    for look in raw:
        if not (isinstance(look, dict) and isinstance(look.get("id"), str) and SLOT.match(look["id"]) and isinstance(look.get("label"), str)
                and isinstance(look.get("options", {}), dict) and isinstance(look.get("style", {}), dict)):
            problems.append("each look needs an id (lowercase letters, digits, _), a label, and optional options and style objects")
            continue
        out.append({"id": look["id"], "label": look["label"][:40], "options": look.get("options", {}), "style": look.get("style", {})})
    return out


def read_spec(name: str, spec: Any, style_def: dict[str, Any] | None = None) -> tuple[dict[str, Any] | None, dict[str, Any] | None, list[str]]:
    """One widget.json. Returns (registry entry, options schema, problems); the first two are None when it can't be used."""
    if not isinstance(spec, dict):
        return None, None, ["widget.json must hold one JSON object"]
    problems: list[str] = []
    label = _text(spec, "label", 40, problems, required=True)
    description = _text(spec, "description", 300, problems, required=True)
    group = spec.get("group", "home")
    if group not in GROUPS:
        problems.append(f"'group' must be one of {', '.join(GROUPS)}")
    slots = _slots(spec.get("slots"), problems)
    needs = _text(spec, "needs", 80, problems)
    options = _options(spec.get("options"), problems)
    defaults = _defaults(spec.get("defaults"), style_def, options, problems)
    looks = _looks(spec.get("looks"), problems)
    basics = spec.get("basics", [])
    if not isinstance(basics, list) or not all(isinstance(b, str) and b in options for b in basics):
        problems.append("'basics' must list option names from 'options'")
        basics = []
    if problems or label is None or description is None:
        return None, None, problems
    required = [s for s in slots.values() if s["required"]]
    if required and not needs:
        needs = required[0]["label"][0].lower() + required[0]["label"][1:]     # the Add drawer's "Needs ..." line
    entry: dict[str, Any] = {"label": label, "description": description, "slots": slots, "group": group, "defaults": defaults,
                             "custom": {"name": name}}
    if required:
        entry["needs"] = needs
    if looks:
        entry["looks"] = looks
    if basics:
        entry["basics"] = basics
    schema = {"type": "object", "description": f"Options of the custom widget '{label}' (config/glass_panes/widgets/{name}/widget.json).",
              "properties": options}
    return entry, schema, []


def _version(files: list[Path]) -> str:
    """Changes whenever a file changes, so the player and builder load the new widget.js instead of a kept copy."""
    digest = hashlib.sha256()
    for path in files:
        info = path.stat()
        digest.update(f"{path.name}:{info.st_size}:{info.st_mtime_ns};".encode())
    return digest.hexdigest()[:10]


def scan(folder: Path, style_def: dict[str, Any] | None = None) -> dict[str, Any]:
    """Read every widget folder (blocking: call from an executor).

    Returns {"folder", "widgets": {type: registry entry}, "options": {type: options schema}, "problems": ["<name>: what is wrong"]}.
    A missing folder is not a problem: most people have no custom widgets.
    """
    found: dict[str, Any] = {"folder": str(folder), "widgets": {}, "options": {}, "problems": []}
    if not folder.is_dir():
        return found
    for sub in sorted(folder.iterdir()):
        if not sub.is_dir() or sub.name.startswith((".", "_")):     # hidden folders, and _old/ style parking spots, are left alone
            continue
        name = sub.name
        if not NAME.match(name):
            found["problems"].append(f"{name}: a widget folder's name is lowercase letters, digits and _ (up to 40), starting with a letter")
            continue
        if len(found["widgets"]) >= MAX_WIDGETS:
            found["problems"].append(f"{name}: at most {MAX_WIDGETS} custom widgets are read")
            continue
        missing = [f for f in FILES if not (sub / f).is_file()]
        if missing:
            found["problems"].append(f"{name}: {' and '.join(missing)} missing")
            continue
        if (sub / "widget.json").stat().st_size > MAX_JSON or (sub / "widget.js").stat().st_size > MAX_JS:
            found["problems"].append(f"{name}: widget.json may be at most 64 KB and widget.js at most 1 MB")
            continue
        try:
            spec = json.loads((sub / "widget.json").read_text(encoding="utf-8"))
        except (ValueError, OSError) as err:
            found["problems"].append(f"{name}: widget.json is not valid JSON ({err})")
            continue
        entry, options, problems = read_spec(name, spec, style_def)
        if entry is None:
            found["problems"].extend(f"{name}: {p}" for p in problems[:5])
            continue
        entry["custom"]["version"] = _version([sub / f for f in FILES])
        found["widgets"][type_of(name)] = entry
        found["options"][type_of(name)] = options
    return found


def style_schema(pane_schema: dict[str, Any]) -> dict[str, Any] | None:
    """The pane schema's widget style, with its $defs alongside so its references resolve on their own."""
    defs = pane_schema.get("$defs") or {}
    if "style" not in defs:
        return None
    return {**defs["style"], "$defs": defs}


def merge(pane_schema: dict[str, Any], registry: dict[str, Any], found: dict[str, Any]) -> tuple[dict[str, Any], dict[str, Any]]:
    """The schema and registry with the custom widgets added (copies; the shipped ones are not changed). Built-ins come first."""
    schema = copy.deepcopy(pane_schema)
    for widget_type, options in found.get("options", {}).items():
        schema.setdefault("$defs", {})[f"opt_{widget_type}"] = copy.deepcopy(options)
    merged = dict(registry)
    for widget_type, entry in found.get("widgets", {}).items():
        merged[widget_type] = copy.deepcopy(entry)
    return schema, merged


def public_status(found: dict[str, Any]) -> dict[str, Any]:
    """What the builder shows: where the folder is, what was found and what was skipped."""
    return {"folder": found.get("folder", ""), "widgets": sorted(found.get("widgets", {})), "problems": list(found.get("problems", []))}
