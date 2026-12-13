#!/usr/bin/env python3
"""Camera check for a Mirror 1.1: how the kiosk's camera does in your room, lit and dim. Numbers only.

Run it on the mirror (from the glass-panes folder), with Swipe between panes switched on in Home Assistant:

    python3 tools/camera_check.py

It walks you through four short steps (stand still and swipe, with the lights as usual and then dimmed) and reads the kiosk's own
status once a second: how bright the picture is, whether the kiosk counts the room as dark, how many camera looks a second swipes
get, the change a square must make to count, and what became of each sweep. It prints a summary to paste back. No picture is taken,
kept or sent: the kiosk itself never keeps one, and this only reads the numbers it already reports on /status.
"""
from __future__ import annotations

import argparse
import json
import statistics
import time
import urllib.request

STEPS = (
    ("lit_still", "Lights as usual. Stand in front of the mirror and keep still", 10),
    ("lit_swipes", "Lights as usual. Make 5 slow arm swipes to your left, a second apart", 15),
    ("dim_still", "Now dim the room (lamps off, curtains closed). Stand in front of the mirror and keep still", 10),
    ("dim_swipes", "Still dim. Make 5 slow arm swipes to your left, a second apart", 15),
)


def status(base: str) -> dict:
    with urllib.request.urlopen(base + "/status", timeout=5) as r:      # noqa: S310 - the kiosk on this mirror
        return json.loads(r.read())


def summary(rows: list[dict], swipes_before: int, swipes_after: int) -> dict:
    """One step's readings, boiled down."""
    def spread(vals: list[float]) -> list[float] | None:
        vals = [v for v in vals if v is not None and v >= 0]
        return [min(vals), round(statistics.median(vals), 1), max(vals)] if vals else None
    strokes = {}
    for r in rows:
        for s in r["gesture"].get("strokes") or []:
            strokes[(s.get("ms"), s.get("detector"))] = s.get("result")
    results: dict[str, int] = {}
    for res in strokes.values():
        results[res] = results.get(res, 0) + 1
    p = [r["presence"] for r in rows]
    return {"brightness_min_med_max": spread([x.get("picture_brightness") for x in p]),
            "dark_room_share": round(sum(1 for x in p if x.get("dark_room")) / max(1, len(p)), 2),
            "threshold_min_med_max": spread([x.get("threshold_now") for x in p]),
            "swipe_fps_min_med_max": spread([r["gesture"].get("fps") for r in rows]),
            "swipes_counted": swipes_after - swipes_before, "strokes": results,
            "camera_state": sorted({x.get("state") for x in p})}


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--kiosk", default="http://localhost:8099", help="the kiosk's address (default: this mirror)")
    args = ap.parse_args()
    first = status(args.kiosk)
    if not first["gesture"].get("swipes_on"):
        print("Switch on Swipe between panes in Home Assistant first (the mirror's page, Gestures), then run this again.")
        return
    out = {"version": first.get("version"), "board": first.get("board"), "camera": first["presence"].get("fps")}
    for key, what, seconds in STEPS:
        input(f"\n{what} for {seconds} seconds. Press Enter to start…")
        before = status(args.kiosk)["gesture"]["swipes"]
        rows = []
        for _ in range(seconds):
            time.sleep(1)
            rows.append(status(args.kiosk))
        out[key] = summary(rows, before, rows[-1]["gesture"]["swipes"])
        print("  done")
    print("\nPaste this back (numbers only, no pictures):\n")
    print(json.dumps(out, indent=1))


if __name__ == "__main__":
    main()
