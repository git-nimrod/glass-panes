"""The parts of Lemon Glass Panes the hub shares with the Home Assistant integration.

The pane checks, the bindings checks and the shipped panes are the integration's own files (the ones with no Home Assistant import),
so a pane made on a mirror without Home Assistant is the same pane Home Assistant would accept. Where the files are:

- GP_HUB_FILES (a folder, for tests and for trying things by hand), else
- /usr/lib/glass-panes/shared/glass_panes  on a mirror: install.sh puts it there, outside the kiosk's versioned folder, so an
  update of the kiosk keeps it (tools/stage_shared.py gathers it for the installer), else
- <checkout>/custom_components/glass_panes  when run from the source tree.

The integration's __init__.py needs Home Assistant, so the files are loaded as a package of their own that never runs it.
"""
from __future__ import annotations

import importlib
import os
import sys
import types
from pathlib import Path
from typing import Any

PACKAGE = "gp_shared"
NEEDED = ("panes.py", "bindings.py", "displays.py", "groups.py", "schema_check.py", "mirror_lib.py", "screen_lib.py", "feeds.py", "media.py", "app_update_lib.py", "icons.py", "schema/pane.schema.json", "schema/widgets.json")


INSTALLED = ("usr", "lib", "glass-panes", "shared")


def _installed(root: Path | None) -> Path:
    return (root or Path(os.environ.get("GP_ROOT", "/"))).joinpath(*INSTALLED)


def _beside(*parts: str) -> list[Path]:
    """Files that came in the same update as this code (a full bundle: update.py), in this version's own folder. They win over the
    installer's copy, so the agent and what it serves always match, and going back a version takes them back too."""
    version_dir = Path(__file__).resolve().parents[2]
    return [version_dir.joinpath(*parts)] if (version_dir / "VERSION").is_file() else []


def files_dir(root: Path | None = None) -> Path | None:
    """The folder with the shared files, or None when this kiosk was installed without them (then it has no hub)."""
    given = os.environ.get("GP_HUB_FILES")
    checkout = Path(__file__).resolve().parents[3] / "custom_components" / "glass_panes"
    for folder in ([Path(given)] if given else []) + _beside("shared", "glass_panes") + [_installed(root) / "glass_panes", checkout]:
        if all((folder / name).is_file() for name in NEEDED):
            return folder
    return None


def page_dir(root: Path | None = None) -> Path | None:
    """The hub's own pages (the sign-in page and the builder's frame): mirror-linux/hub in the source tree."""
    given = os.environ.get("GP_HUB_PAGES")
    for folder in ([Path(given)] if given else []) + _beside("hub") + [_installed(root) / "hub", Path(__file__).resolve().parents[2] / "hub"]:
        if (folder / "index.html").is_file():
            return folder
    return None


class Shared:
    """The integration's Home Assistant-free modules, by name: shared.panes, shared.bindings, shared.displays, shared.groups."""

    def __init__(self, folder: Path):
        self.folder = folder
        pkg = sys.modules.get(PACKAGE)
        if pkg is None or list(getattr(pkg, "__path__", [])) != [str(folder)]:
            for name in [n for n in sys.modules if n == PACKAGE or n.startswith(PACKAGE + ".")]:
                del sys.modules[name]
            pkg = types.ModuleType(PACKAGE)
            pkg.__path__ = [str(folder)]          # a package with no __init__: the integration's own needs Home Assistant
            sys.modules[PACKAGE] = pkg

    def __getattr__(self, name: str) -> Any:
        if name.startswith("_"):
            raise AttributeError(name)
        module = importlib.import_module(f"{PACKAGE}.{name}")
        setattr(self, name, module)
        return module
