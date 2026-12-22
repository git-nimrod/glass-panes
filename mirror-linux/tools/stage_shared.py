"""Copy the files the hub shares with the Home Assistant integration into mirror-linux/shared/glass_panes, so the installer folder
carries them:   python mirror-linux/tools/stage_shared.py

The hub (agent/gpagent/hub.py: a mirror without Home Assistant) uses the integration's own player, builder, shipped panes, schema and
pane checks. They live in custom_components/glass_panes and are not copied into mirror-linux in git (one source, no drift): the
release workflow and the image build run this first, and install.sh then puts mirror-linux/shared on the mirror at
/usr/lib/glass-panes/shared. Only what the hub needs is copied: nothing that imports Home Assistant.
"""
from __future__ import annotations

import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parents[1]                      # mirror-linux/
SOURCE = HERE.parent / "custom_components" / "glass_panes"
FOLDERS = ("player", "panel", "panes", "schema")
MODULES = ("panes.py", "bindings.py", "displays.py", "groups.py", "schema_check.py", "mirror_lib.py", "screen_lib.py", "feeds.py", "media.py", "app_update_lib.py", "icons.py", "const.py")
FORBIDDEN = ("import homeassistant", "from homeassistant", "import aiohttp", "from aiohttp")


def stage(target: Path = HERE / "shared" / "glass_panes") -> int:
    if not SOURCE.is_dir():
        print(f"can't find {SOURCE}", file=sys.stderr)
        return 1
    for name in MODULES:
        text = (SOURCE / name).read_text(encoding="utf-8")
        if any(word in text for word in FORBIDDEN):
            print(f"{name} imports Home Assistant now: the hub can't share it", file=sys.stderr)
            return 1
    shutil.rmtree(target, ignore_errors=True)
    target.mkdir(parents=True)
    for name in MODULES:
        shutil.copy2(SOURCE / name, target / name)
    for folder in FOLDERS:
        shutil.copytree(SOURCE / folder, target / folder, ignore=shutil.ignore_patterns("__pycache__"))
    files = sum(1 for p in target.rglob("*") if p.is_file())
    print(f"staged {files} files in {target}")
    return 0


if __name__ == "__main__":
    sys.exit(stage())
