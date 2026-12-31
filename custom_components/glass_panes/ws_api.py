"""The websocket API the sidebar builder will talk to: glass_panes/<thing>/<action>.

Reading is open to any logged-in user; changing anything needs an administrator (require_admin). Every change is checked by
the manager, so the builder, the services and the web endpoints all follow the same rules.

Home Assistant 2026.10 builds these message schemas with `probatio`; older versions used `voluptuous`. Both have the same
Required / Optional markers, so whichever is installed is used.
"""

from __future__ import annotations

from typing import Any

try:
    import probatio as schema_lib
except ImportError:  # an older Home Assistant
    import voluptuous as schema_lib

from homeassistant.components import websocket_api
from homeassistant.core import HomeAssistant, callback

from . import bindings as bindings_lib
from . import custom_widgets
from . import photos as photos_lib
from .const import DOMAIN
from .manager import Manager

Required = schema_lib.Required


def _manager(hass: HomeAssistant) -> Manager:
    return hass.data[DOMAIN]["manager"]


def _fail(connection, msg: dict[str, Any], code: str, problems: list[str] | str) -> None:
    text = problems if isinstance(problems, str) else "; ".join(problems[:10])
    connection.send_error(msg["id"], code, text)


# ---------------------------------------------------------------- panes

@callback
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/panes/list"})
def ws_panes_list(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    connection.send_result(msg["id"], {"panes": _manager(hass).list_panes()})


@callback
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/panes/get", Required("pane_id"): str})
def ws_panes_get(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    found = _manager(hass).get_pane(msg["pane_id"])
    if found is None:
        _fail(connection, msg, websocket_api.ERR_NOT_FOUND, f"there is no pane '{msg['pane_id']}'")
        return
    pane, source = found
    connection.send_result(msg["id"], {"pane": pane, "source": source})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/panes/save", Required("pane"): dict})
@websocket_api.async_response
async def ws_panes_save(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    problems = await _manager(hass).save_pane(msg["pane"])
    if problems:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problems)
        return
    connection.send_result(msg["id"], {"panes": _manager(hass).list_panes()})


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/panes/create", Required("name"): str,
    schema_lib.Optional("description"): str, schema_lib.Optional("copy_from"): str,
    schema_lib.Optional("dashboard"): str, schema_lib.Optional("dashboard_options"): dict,
    schema_lib.Optional("orientation"): str,                # tall or wide; the manager checks it
})
@websocket_api.async_response
async def ws_panes_create(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """A new blank pane, a copy of one (`copy_from`), or one showing a Home Assistant dashboard view (`dashboard`, `dashboard_options`).
    `orientation` is tall (1080 x 1920, the default) or wide (1920 x 1080). Its id is made from the name and is permanent."""
    problems, pane = await _manager(hass).create_pane(msg["name"], msg.get("description", ""), msg.get("copy_from"),
                                                      msg.get("dashboard"), msg.get("dashboard_options"), msg.get("orientation"))
    if problems:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problems)
        return
    connection.send_result(msg["id"], {"pane": pane, "panes": _manager(hass).list_panes()})


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/panes/update", Required("pane_id"): str,
    schema_lib.Optional("name"): str, schema_lib.Optional("description"): str,
})
@websocket_api.async_response
async def ws_panes_update(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Rename a pane or change its description; the id never changes."""
    problems = await _manager(hass).update_pane_details(msg["pane_id"], msg.get("name"), msg.get("description"))
    if problems:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problems)
        return
    connection.send_result(msg["id"], {"panes": _manager(hass).list_panes()})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/panes/delete", Required("pane_id"): str})
@websocket_api.async_response
async def ws_panes_delete(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    problem = await _manager(hass).delete_pane(msg["pane_id"])
    if problem:
        _fail(connection, msg, websocket_api.ERR_NOT_ALLOWED, problem)
        return
    connection.send_result(msg["id"], {"panes": _manager(hass).list_panes()})


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/preview_pane", Required("display_id"): str, Required("pane"): dict,
    schema_lib.Optional("bindings"): dict, schema_lib.Optional("seconds"): int,
})
@websocket_api.async_response
async def ws_preview_pane(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Show an unsaved draft on a display for a short while (default 120 s), then put the display's own pane back."""
    seconds = msg.get("seconds", 120)
    problem = await _manager(hass).start_preview(msg["display_id"], msg["pane"], msg.get("bindings"), seconds)
    if problem:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problem)
        return
    try:
        seconds = max(10, min(600, int(seconds)))
    except (TypeError, ValueError):
        seconds = 120
    connection.send_result(msg["id"], {"ok": True, "seconds": seconds})


# ---------------------------------------------------------------- displays

@callback
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/displays/list"})
def ws_displays_list(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    connection.send_result(msg["id"], {"displays": _manager(hass).list_displays()})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/displays/save", Required("display"): dict})
@websocket_api.async_response
async def ws_displays_save(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    problems, display = await _manager(hass).save_display(msg["display"])
    if problems:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problems)
        return
    connection.send_result(msg["id"], {"display": display})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/displays/delete", Required("display_id"): str})
@websocket_api.async_response
async def ws_displays_delete(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    if not await _manager(hass).delete_display(msg["display_id"]):
        _fail(connection, msg, websocket_api.ERR_NOT_FOUND, f"there is no display '{msg['display_id']}'")
        return
    connection.send_result(msg["id"], {"displays": _manager(hass).list_displays()})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/displays/login/create", Required("display_id"): str})
@websocket_api.async_response
async def ws_login_create(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Make a login for a display and return its token ONCE. Websocket only: no service hands out tokens."""
    problem, result = await _manager(hass).create_display_login(msg["display_id"])
    if problem:
        _fail(connection, msg, websocket_api.ERR_NOT_FOUND, problem)
        return
    connection.send_result(msg["id"], {**result, "display": _manager(hass).get_display(msg["display_id"])})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/displays/login/revoke", Required("display_id"): str})
@websocket_api.async_response
async def ws_login_revoke(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    problem = await _manager(hass).revoke_display_login(msg["display_id"])
    if problem:
        _fail(connection, msg, websocket_api.ERR_NOT_FOUND, problem)
        return
    connection.send_result(msg["id"], {"display": _manager(hass).get_display(msg["display_id"])})


# ---------------------------------------------------------------- a display's mirror (all administrators only)
# Home Assistant calls the mirror's control server for the builder (the browser never does, and never sees the key). A request that
# cannot be done (no such display, no mirror set up, a value out of range) is an error; a mirror that cannot be reached or says no is
# a normal result with ok false and a plain-language `error`, so the builder can show it on the card.

def _send_mirror(connection, msg: dict[str, Any], problem: str | None, result: dict[str, Any] | None) -> None:
    if problem:
        code = websocket_api.ERR_NOT_FOUND if problem.startswith("there is no display") else websocket_api.ERR_INVALID_FORMAT
        _fail(connection, msg, code, problem)
        return
    connection.send_result(msg["id"], result)


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/mirror/connect", Required("display_id"): str, Required("endpoint"): str,
    schema_lib.Optional("key"): str, schema_lib.Optional("clear_key"): bool,
})
@websocket_api.async_response
async def ws_mirror_connect(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Set the mirror's address (empty = disconnect) and optionally its key. The key is write-only: the reply says only `key_set`."""
    problem = await _manager(hass).mirror_connect(msg["display_id"], msg["endpoint"], msg.get("key"), bool(msg.get("clear_key")))
    if problem:
        _send_mirror(connection, msg, problem, None)
        return
    connection.send_result(msg["id"], {"display": _manager(hass).get_display(msg["display_id"])})


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/mirror/pair", Required("display_id"): str, Required("endpoint"): str, Required("code"): str, Required("base_url"): str,
})
@websocket_api.async_response
async def ws_mirror_pair(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Pair a mirror from the code on its screen. The login token goes from Home Assistant to the mirror and nowhere else."""
    problem = await _manager(hass).pair_mirror(msg["display_id"], msg["endpoint"], msg["code"], msg["base_url"])
    if problem:
        _send_mirror(connection, msg, problem, None)
        return
    connection.send_result(msg["id"], {"display": _manager(hass).get_display(msg["display_id"])})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/mirror/show_code", Required("display_id"): str})
@websocket_api.async_response
async def ws_mirror_show_code(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Pair again without a cable: the mirror shows a new pairing code (its pair_again capability, app 1.3.1 / Linux kiosk 0.1.5)."""
    _send_mirror(connection, msg, *await _manager(hass).mirror_show_code(msg["display_id"]))


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/mirror/status", Required("display_id"): str})
@websocket_api.async_response
async def ws_mirror_status(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    _send_mirror(connection, msg, *await _manager(hass).mirror_status(msg["display_id"]))


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/mirror/presence", Required("display_id"): str, Required("enabled"): bool})
@websocket_api.async_response
async def ws_mirror_presence(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    _send_mirror(connection, msg, *await _manager(hass).mirror_set_presence(msg["display_id"], msg["enabled"]))


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/mirror/tune", Required("display_id"): str,
    schema_lib.Optional("scans"): int, schema_lib.Optional("vscans"): int, schema_lib.Optional("hold"): int,
    schema_lib.Optional("thr"): int, schema_lib.Optional("fps"): int, schema_lib.Optional("report"): int,
    schema_lib.Optional("zone_floor"): int, schema_lib.Optional("zone_top"): int, schema_lib.Optional("zone_left"): int,
    schema_lib.Optional("zone_right"): int, schema_lib.Optional("tall"): int,
})
@websocket_api.async_response
async def ws_mirror_tune(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    values = {k: msg[k] for k in ("scans", "vscans", "hold", "thr", "fps", "report", "zone_floor", "zone_top", "zone_left", "zone_right", "tall") if k in msg}
    _send_mirror(connection, msg, *await _manager(hass).mirror_tune(msg["display_id"], values))


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/mirror/swipe_panes", Required("display_id"): str, Required("panes"): list})
@websocket_api.async_response
async def ws_mirror_swipe_panes(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """The panes a swipe on the mirror steps through, in order (an empty list: all of them)."""
    _send_mirror(connection, msg, *await _manager(hass).mirror_swipe_panes(msg["display_id"], msg["panes"]))


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/mirror/gesture_tune", Required("display_id"): str, schema_lib.Optional("arms"): bool,
    schema_lib.Optional("hands"): bool, schema_lib.Optional("sensitivity"): str, schema_lib.Optional("rotation"): int,
    schema_lib.Optional("mirrored"): bool, schema_lib.Optional("band"): int, schema_lib.Optional("close_only"): bool,
    schema_lib.Optional("up_down"): str, schema_lib.Optional("up_down_panes"): list, schema_lib.Optional("transition"): str,
    schema_lib.Optional("arrows"): bool, schema_lib.Optional("pose_check"): bool,
})
@websocket_api.async_response
async def ws_mirror_gesture_tune(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Swipe tuning: arm and hand swipes on or off, sensitivity, how the mirror's camera picture is turned."""
    values = {k: msg[k] for k in ("arms", "hands", "sensitivity", "rotation", "mirrored", "band", "close_only", "up_down", "up_down_panes", "transition", "arrows", "pose_check") if k in msg}
    _send_mirror(connection, msg, *await _manager(hass).mirror_gesture_tune(msg["display_id"], values))


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/mirror/gesture_setup", Required("display_id"): str, Required("action"): str,
})
@websocket_api.async_response
async def ws_mirror_gesture_setup(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Start, stop or forget the gesture setup that the mirror's own screen leads."""
    _send_mirror(connection, msg, *await _manager(hass).mirror_gesture_setup(msg["display_id"], msg["action"]))


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/mirror/custom_wake_word", Required("display_id"): str, Required("action"): str,
    schema_lib.Optional("file_id"): str, schema_lib.Optional("phrase"): str, schema_lib.Optional("cutoff"): float,
    schema_lib.Optional("window"): int, schema_lib.Optional("language"): str,
})
@websocket_api.async_response
async def ws_mirror_custom_wake_word(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """The mirror's custom wake word: read it (status), send one (upload: a .tflite uploaded through /api/file_upload, with the phrase,
    cutoff and window from the model's JSON) or remove it (forget)."""
    values = {k: msg[k] for k in ("file_id", "phrase", "cutoff", "window", "language") if k in msg}
    _send_mirror(connection, msg, *await _manager(hass).mirror_custom_wake(msg["display_id"], msg["action"], values))


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/mirror/brightness", Required("display_id"): str, Required("level"): int})
@websocket_api.async_response
async def ws_mirror_brightness(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    _send_mirror(connection, msg, *await _manager(hass).mirror_set_brightness(msg["display_id"], msg["level"]))


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/mirror/measure", Required("display_id"): str, Required("confirm"): bool})
@websocket_api.async_response
async def ws_mirror_measure(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Switch presence off for about 20 seconds, compare memory before and after, and always switch it back on. Needs confirm true."""
    _send_mirror(connection, msg, *await _manager(hass).mirror_measure(msg["display_id"], msg["confirm"]))


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/mirror/audio", Required("display_id"): str,
    Required("action"): str, schema_lib.Optional("level"): int,
})
@websocket_api.async_response
async def ws_mirror_audio(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """The mirror's speaker from the Settings page: read what it is doing, pause, resume, stop, or set the volume (level 0 to 100)."""
    if msg["action"] not in ("status", "pause", "resume", "stop", "volume"):
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, "action must be status, pause, resume, stop or volume")
        return
    params = None
    if msg["action"] == "volume":
        level = msg.get("level")
        if level is None or not 0 <= level <= 100:
            _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, "use a volume level from 0 to 100")
            return
        params = {"v": level}
    _send_mirror(connection, msg, *await _manager(hass).mirror_audio(msg["display_id"], msg["action"], params))


# ---------------------------------------------------------------- bindings and widgets

@callback
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/bindings/get"})
def ws_bindings_get(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    connection.send_result(msg["id"], _manager(hass).bindings_data())


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/bindings/set", Required("bindings"): dict})
@websocket_api.async_response
async def ws_bindings_set(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    problems = await _manager(hass).bindings.async_set(bindings_lib.wrap(msg["bindings"]))
    if problems:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problems)
        return
    connection.send_result(msg["id"], _manager(hass).bindings_data())


@callback
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/widgets/list"})
def ws_widgets_list(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """The widget types and the entity slots each takes: what the builder's palette and entity picker are made from."""
    manager = _manager(hass)
    connection.send_result(msg["id"], {"widgets": manager.registry, "custom": custom_widgets.public_status(manager.custom_found)})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/widgets/reload"})
@websocket_api.async_response
async def ws_widgets_reload(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Read config/glass_panes/widgets/ again (the builder's "Look again" after someone adds or edits a custom widget)."""
    manager = _manager(hass)
    status = await manager.reload_custom_widgets()
    connection.send_result(msg["id"], {"widgets": manager.registry, "custom": status})


# ---------------------------------------------------------------- media

@callback
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/media/list"})
def ws_media_list(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    connection.send_result(msg["id"], {"media": _manager(hass).list_media()})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/media/add", Required("file_id"): str, schema_lib.Optional("name"): str})
@websocket_api.async_response
async def ws_media_add(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Take a file uploaded through /api/file_upload (the browser sends it there first) into the media library."""
    problem, record = await _manager(hass).add_media(msg["file_id"], msg.get("name"))
    if problem:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problem)
        return
    connection.send_result(msg["id"], {"media": record, "all": _manager(hass).list_media()})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/media/delete", Required("media_id"): str})
@websocket_api.async_response
async def ws_media_delete(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    problem = await _manager(hass).delete_media(msg["media_id"])
    if problem:
        _fail(connection, msg, websocket_api.ERR_NOT_ALLOWED, problem)
        return
    connection.send_result(msg["id"], {"all": _manager(hass).list_media()})


@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/slideshow/list", Required("folder"): str, schema_lib.Optional("w"): int, schema_lib.Optional("h"): int,
                                   schema_lib.Optional("name"): str})
@websocket_api.async_response
async def ws_slideshow_list(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    connection.send_result(msg["id"], await _manager(hass).list_slideshow(msg["folder"], msg.get("w"), msg.get("h"), msg.get("name") or None))


@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/picture/url", Required("entity"): str, schema_lib.Optional("w"): int, schema_lib.Optional("h"): int})
@callback
def ws_picture_url(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    if not photos_lib.is_picture_entity(msg["entity"]):
        connection.send_error(msg["id"], "bad_entity", "Only image, camera and media player entities have a picture")
        return
    connection.send_result(msg["id"], {"url": _manager(hass).picture_url(msg["entity"], msg.get("w"), msg.get("h"))})


# ---------------------------------------------------------------- reusable widget groups

@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/groups/list"})
@websocket_api.async_response
async def ws_groups_list(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    connection.send_result(msg["id"], {"groups": await _manager(hass).list_groups()})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/groups/save", Required("name"): str, Required("widgets"): list, Required("bindings"): dict})
@websocket_api.async_response
async def ws_groups_save(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Save a set of widgets, with their bindings, as a group to drop into any pane."""
    problems, group = await _manager(hass).save_group(msg["name"], msg["widgets"], msg["bindings"])
    if problems:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problems)
        return
    connection.send_result(msg["id"], {"group": group, "groups": await _manager(hass).list_groups()})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/shared_sets/list", schema_lib.Optional("refresh"): bool})
@websocket_api.async_response
async def ws_shared_sets_list(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """The shared catalogue of widget sets (fetched from the public repository, kept 6 hours)."""
    connection.send_result(msg["id"], await _manager(hass).list_shared_sets(bool(msg.get("refresh"))))


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/shared_sets/add", Required("set_id"): str})
@websocket_api.async_response
async def ws_shared_sets_add(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Copy a shared set into the saved sets, unbound."""
    problems, group = await _manager(hass).add_shared_set(msg["set_id"])
    if problems:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problems)
        return
    connection.send_result(msg["id"], {"group": group, "groups": await _manager(hass).list_groups()})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/cards/status"})
@websocket_api.async_response
async def ws_cards_status(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Whether the dashboard that holds the ha_card widgets' cards exists yet (cards_dashboard.py)."""
    connection.send_result(msg["id"], _manager(hass).cards_status())


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/cards/sync", schema_lib.Optional("force"): bool})
@websocket_api.async_response
async def ws_cards_sync(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """Write the saved panes' cards into that dashboard now (the builder asks right after it made the dashboard). `force` also replaces
    a dashboard somebody edited; the builder sends it only after the person confirmed."""
    result = await _manager(hass).sync_cards(msg.get("force", False))
    connection.send_result(msg["id"], {**_manager(hass).cards_status(), "result": result})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/cards/parse", Required("text"): str})
@websocket_api.async_response
async def ws_cards_parse(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """A pasted card (YAML or JSON) as a card object, read with PyYAML's safe reader (no tags, no anchors); see cards_dashboard.parse_card."""
    from . import cards_dashboard

    card, problem = cards_dashboard.parse_card(msg["text"])
    if problem:
        _fail(connection, msg, websocket_api.ERR_INVALID_FORMAT, problem)
        return
    connection.send_result(msg["id"], {"card": card})


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/groups/delete", Required("group_id"): str})
@websocket_api.async_response
async def ws_groups_delete(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    if not await _manager(hass).delete_group(msg["group_id"]):
        _fail(connection, msg, websocket_api.ERR_NOT_FOUND, f"there is no group '{msg['group_id']}'")
        return
    connection.send_result(msg["id"], {"groups": await _manager(hass).list_groups()})


@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/feed/get", Required("pane"): str, Required("widget"): str, schema_lib.Optional("url"): str})
@websocket_api.async_response
async def ws_feed_get(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """A news feed widget's stories. `url` (the builder, for an address not saved yet) is for administrators only."""
    if msg.get("url") and not connection.user.is_admin:
        _fail(connection, msg, websocket_api.ERR_UNAUTHORIZED, "only an administrator can try a feed address that is not saved in a pane")
        return
    problem, result = await _manager(hass).widget_feed(msg["pane"], msg["widget"], msg.get("url"), may_use_url=True)
    if problem:
        _fail(connection, msg, websocket_api.ERR_NOT_FOUND, problem)
        return
    connection.send_result(msg["id"], result)


@websocket_api.require_admin
@websocket_api.websocket_command({Required("type"): f"{DOMAIN}/mirror/log", Required("display_id"): str, schema_lib.Optional("boot"): str})
@websocket_api.async_response
async def ws_mirror_log(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """The mirror's diary ({ok, events}): one run ("current", "previous" or a run number), the last 200 lines."""
    _send_mirror(connection, msg, *await _manager(hass).mirror_log(msg["display_id"], msg.get("boot", "current")))


@websocket_api.require_admin
@websocket_api.websocket_command({
    Required("type"): f"{DOMAIN}/mirror/screen_capture", Required("display_id"): str, schema_lib.Optional("percent"): int,
})
@websocket_api.async_response
async def ws_mirror_screen_capture(hass: HomeAssistant, connection, msg: dict[str, Any]) -> None:
    """A picture of what the mirror shows now ({ok, image: PNG data address, bytes}); never stored. Websocket only: the picture can
    show calendars and names, so it goes only to an administrator who asked for it, not into a service response or a file. percent: the
    picture's size, 25 to 100 (default 50, half size)."""
    _send_mirror(connection, msg, *await _manager(hass).mirror_screen_capture(msg["display_id"], msg.get("percent", 50) / 100))


COMMANDS = (
    ws_feed_get, ws_media_list, ws_media_add, ws_media_delete, ws_slideshow_list, ws_picture_url,
    ws_panes_list, ws_panes_get, ws_panes_save, ws_panes_create, ws_panes_update, ws_panes_delete, ws_preview_pane,
    ws_displays_list, ws_displays_save, ws_displays_delete, ws_login_create, ws_login_revoke,
    ws_bindings_get, ws_bindings_set, ws_widgets_list, ws_widgets_reload, ws_groups_list, ws_groups_save, ws_groups_delete, ws_shared_sets_list, ws_shared_sets_add, ws_cards_status, ws_cards_sync, ws_cards_parse,
    ws_mirror_connect, ws_mirror_pair, ws_mirror_show_code, ws_mirror_status, ws_mirror_presence, ws_mirror_tune, ws_mirror_swipe_panes, ws_mirror_gesture_tune, ws_mirror_gesture_setup, ws_mirror_custom_wake_word, ws_mirror_brightness, ws_mirror_measure, ws_mirror_audio,
    ws_mirror_screen_capture, ws_mirror_log,
)


def async_register_commands(hass: HomeAssistant) -> None:
    for command in COMMANDS:
        websocket_api.async_register_command(hass, command)
