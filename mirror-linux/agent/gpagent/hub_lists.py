"""To-do lists kept on a mirror without Home Assistant (hub.py).

Home Assistant has to-do entities; here the mirror keeps a few lists itself, each shown as `todo.<name>` with its items answered in
Home Assistant's own words (`todo/item/list`, /api/glass_panes/todo), so the To-do widget and the sticky notes need no second copy.
A list's state is how many items are still to do, as in Home Assistant, which is also what makes the widget read it again.
People edit a list in the builder (the mirror's Settings page).
"""
from __future__ import annotations

import re
import secrets
import threading
from pathlib import Path
from typing import Any

from .hub import Hub, HubError, JsonFile

MAX_LISTS = 8
MAX_ITEMS = 100
NAME_MAX = 60
ITEM_MAX = 200
STATUSES = ("needs_action", "completed")
_SLUG = re.compile(r"[^a-z0-9]+")


class Lists:
    def __init__(self, hub: Hub, folder: Path):
        self.hub = hub
        self._file = JsonFile(folder / "lists.json")
        self.lock = threading.RLock()
        self.lists: list[dict[str, Any]] = []
        stored = self._file.read()
        for one in stored.get("lists", []) if isinstance(stored, dict) and isinstance(stored.get("lists"), list) else []:
            if not isinstance(one, dict) or not isinstance(one.get("id"), str) or not isinstance(one.get("name"), str) or len(self.lists) >= MAX_LISTS:
                continue
            items = [{"uid": i["uid"], "summary": i["summary"], "status": i["status"]} for i in one.get("items", [])
                     if isinstance(i, dict) and isinstance(i.get("uid"), str) and isinstance(i.get("summary"), str) and i.get("status") in STATUSES]
            self.lists.append({"id": one["id"], "name": one["name"], "items": items[:MAX_ITEMS]})
        for one in self.lists:
            self._show(one)

    def _save(self) -> None:
        self._file.write({"schema_version": 1, "lists": self.lists})

    def _show(self, one: dict[str, Any]) -> None:
        todo = sum(1 for i in one["items"] if i["status"] == "needs_action")
        self.hub.set_state("todo." + one["id"], str(todo), {"friendly_name": one["name"], "supported_features": 0})

    def _find(self, list_id: Any) -> dict[str, Any]:
        one = next((x for x in self.lists if x["id"] == list_id), None)
        if one is None:
            raise HubError("not_found", "There is no such list")
        return one

    def public(self) -> dict[str, Any]:
        with self.lock:
            return {"lists": [{"id": x["id"], "entity_id": "todo." + x["id"], "name": x["name"], "items": [dict(i) for i in x["items"]]} for x in self.lists],
                    "max_lists": MAX_LISTS, "max_items": MAX_ITEMS}

    def items(self, entity_id: Any, status: Any = None) -> list[dict[str, Any]] | None:
        """A list's items as Home Assistant gives them, or None when there is no such list."""
        with self.lock:
            ident = entity_id[len("todo."):] if isinstance(entity_id, str) and entity_id.startswith("todo.") else None
            one = next((x for x in self.lists if x["id"] == ident), None)
            if one is None:
                return None
            return [dict(i) for i in one["items"] if status is None or i["status"] == status]

    def add_list(self, name: Any) -> dict[str, Any]:
        text = " ".join(name.split()) if isinstance(name, str) else ""
        if not text or len(text) > NAME_MAX:
            raise HubError("invalid", f"give the list a name (up to {NAME_MAX} letters)")
        with self.lock:
            if len(self.lists) >= MAX_LISTS:
                raise HubError("invalid", f"up to {MAX_LISTS} lists: remove one first")
            taken = {x["id"] for x in self.lists}
            base = _SLUG.sub("_", text.lower()).strip("_")[:40] or "list"
            ident = base if base not in taken else next(f"{base}_{n}" for n in range(2, 99) if f"{base}_{n}" not in taken)
            one = {"id": ident, "name": text, "items": []}
            self.lists.append(one)
            self._save()
            self._show(one)
        return {"id": ident, "entity_id": "todo." + ident}

    def remove_list(self, list_id: Any) -> None:
        with self.lock:
            one = self._find(list_id)
            self.lists.remove(one)
            self._save()
            self.hub.remove_state("todo." + one["id"])

    def add_item(self, list_id: Any, summary: Any) -> None:
        text = " ".join(summary.split()) if isinstance(summary, str) else ""
        if not text or len(text) > ITEM_MAX:
            raise HubError("invalid", f"write what there is to do (up to {ITEM_MAX} letters)")
        with self.lock:
            one = self._find(list_id)
            if len(one["items"]) >= MAX_ITEMS:
                raise HubError("invalid", f"up to {MAX_ITEMS} items on a list: clear the done ones first")
            one["items"].append({"uid": secrets.token_hex(8), "summary": text, "status": "needs_action"})
            self._save()
            self._show(one)

    def set_item(self, list_id: Any, uid: Any, done: Any) -> None:
        with self.lock:
            one = self._find(list_id)
            item = next((i for i in one["items"] if i["uid"] == uid), None)
            if item is None:
                raise HubError("not_found", "That item is not on the list any more")
            item["status"] = "completed" if done else "needs_action"
            self._save()
            self._show(one)

    def remove_item(self, list_id: Any, uid: Any) -> None:
        with self.lock:
            one = self._find(list_id)
            if not any(i["uid"] == uid for i in one["items"]):
                raise HubError("not_found", "That item is not on the list any more")
            one["items"] = [i for i in one["items"] if i["uid"] != uid]
            self._save()
            self._show(one)

    def clear_done(self, list_id: Any) -> None:
        with self.lock:
            one = self._find(list_id)
            one["items"] = [i for i in one["items"] if i["status"] != "completed"]
            self._save()
            self._show(one)
