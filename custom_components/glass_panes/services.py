"""Services: glass_panes.show_pane, step_pane, show_camera, hide_camera, set_pane_bindings, get_schema, reload_widgets, list_panes, get_pane, create_pane, save_pane, delete_pane, set_bindings, get_bindings,
save_display, delete_display,
get_mirror_status, get_mirror_log, set_mirror_presence, tune_mirror_presence, set_mirror_swipes, set_up_mirror_gestures, set_mirror_brightness, measure_presence_cost.

show_pane is the friendly way to switch a display from an automation; it does the same as select.select_option on the
display's select entity. The rest manage panes, bindings and displays and need an administrator (reading panes does not).
The pane services return data, so an automation, a script or an AI agent (for example through an MCP server for Home Assistant)
can build and edit panes the same way the sidebar builder does, with the same checks.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

from homeassistant.core import HomeAssistant, ServiceCall, SupportsResponse
from homeassistant.exceptions import HomeAssistantError, ServiceValidationError, Unauthorized, UnknownUser
from homeassistant.helpers import entity_registry as er

from . import bindings as bindings_lib
from . import draft_tools
from .const import DOMAIN
from .manager import Manager

SERVICE_SHOW_PANE = "show_pane"
SERVICE_STEP_PANE = "step_pane"
SERVICE_SHOW_CAMERA = "show_camera"
SERVICE_HIDE_CAMERA = "hide_camera"
SERVICE_REFRESH_PICTURE = "refresh_picture"
SERVICE_SET_BINDINGS = "set_bindings"
SERVICE_GET_BINDINGS = "get_bindings"
SERVICE_SAVE_DISPLAY = "save_display"
SERVICE_DELETE_DISPLAY = "delete_display"
SERVICE_SET_PANE_BINDINGS = "set_pane_bindings"
SERVICE_LIST_MEDIA = "list_media"
SERVICE_GET_SCHEMA = "get_schema"
SERVICE_RELOAD_WIDGETS = "reload_widgets"
SERVICE_LIST_PANES = "list_panes"
SERVICE_GET_PANE = "get_pane"
SERVICE_CREATE_PANE = "create_pane"
SERVICE_SAVE_PANE = "save_pane"
SERVICE_DELETE_PANE = "delete_pane"
SERVICE_GET_MIRROR_STATUS = "get_mirror_status"
SERVICE_GET_MIRROR_LOG = "get_mirror_log"
SERVICE_SET_MIRROR_PRESENCE = "set_mirror_presence"
SERVICE_SET_MIRROR_SWIPES = "set_mirror_swipes"
SERVICE_SET_UP_MIRROR_GESTURES = "set_up_mirror_gestures"
SERVICE_TUNE_MIRROR_PRESENCE = "tune_mirror_presence"
SERVICE_TUNE_MIRROR_ENGINE = "tune_mirror_engine"
SERVICE_FREE_MIRROR_MEMORY = "free_mirror_memory"
SERVICE_SET_MIRROR_RENDERER = "set_mirror_renderer"
SERVICE_ROLLBACK_MIRROR_APP = "rollback_mirror_app"
SERVICE_SET_MIRROR_BRIGHTNESS = "set_mirror_brightness"
SERVICE_MEASURE_PRESENCE_COST = "measure_presence_cost"
MIRROR_SERVICES = (SERVICE_GET_MIRROR_STATUS, SERVICE_GET_MIRROR_LOG, SERVICE_SET_MIRROR_PRESENCE, SERVICE_TUNE_MIRROR_PRESENCE, SERVICE_SET_MIRROR_SWIPES, SERVICE_SET_MIRROR_BRIGHTNESS, SERVICE_MEASURE_PRESENCE_COST)
ALL = MIRROR_SERVICES + tuple(t.name for t in draft_tools.TOOLS) + (SERVICE_SET_PANE_BINDINGS, SERVICE_LIST_MEDIA, SERVICE_GET_SCHEMA, SERVICE_RELOAD_WIDGETS, SERVICE_LIST_PANES, SERVICE_GET_PANE, SERVICE_CREATE_PANE, SERVICE_SAVE_PANE, SERVICE_DELETE_PANE, SERVICE_SHOW_PANE, SERVICE_SHOW_CAMERA, SERVICE_HIDE_CAMERA, SERVICE_REFRESH_PICTURE, SERVICE_SET_BINDINGS, SERVICE_GET_BINDINGS, SERVICE_SAVE_DISPLAY, SERVICE_DELETE_DISPLAY)


def _load_fonts() -> list[dict]:
    """The lookalike fonts (schema/fonts.json): id, name, group and what each looks like, for style.font."""
    try:
        data = json.loads((Path(__file__).parent / "schema" / "fonts.json").read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return []
    return [{k: f.get(k) for k in ("id", "label", "group", "looks_like")} for f in data.get("fonts", [])]


LOOK_FONTS = _load_fonts()


def schema_for_agents(manager: Manager) -> dict:
    """Everything an agent needs to write a valid pane: the schema, the widget catalogue and the layout rules."""
    return {
        "canvas": {"width": 1080, "height": 1920},
        "canvas_wide": {"width": 1920, "height": 1080},    # a wide pane, for a mirror hung on its side; a pane keeps the shape it was made with
        "grid": 40,
        "safe_zone": 40,
        "pane_schema": manager.pane_schema,
        "widgets": manager.registry,
        "fonts": LOOK_FONTS,
        "notes": [
            "To build a pane widget by widget, use a draft: start_draft, then add_widget, place_widget, bind_widget, update_widget, align_widgets, set_pane and remove_widget as needed, then finish_draft. A draft is private (not shown on any display, not in the pane list) and every step is checked, so a refused step changes nothing and says why. finish_draft saves a normal pane that a person can open in the builder and edit by hand, and never overwrites an existing pane unless you ask with replace. save_pane remains for sending a whole finished pane in one go.",
            "Positions and sizes are pixels on a 1080x1920 canvas. The builder snaps to a 40 px grid, but any whole number inside the canvas is valid.",
            "Keep important things 40 px or more from the edge (the safe zone): a mirror's frame can hide the outer strip.",
            "A pane holds layout only. Entities are bound separately: in a draft with bind_widget (or `entities` on add_widget), and on a saved pane with set_pane_bindings {widget id: {slot: entity id or list}}, using the slot names in `widgets`. Find real entity ids with find_entities first. (set_bindings replaces EVERY pane's bindings at once: only for restoring a backup.)",
            "A widget with auto_height sizes itself; flow {after: widget id} places it below another widget instead of at a fixed y.",
            "Never put entity ids inside a pane.",
            "An entity_value can be drawn as a tile (`options.look: tile`: a rounded card with the entity's icon in a tinted circle, the name over the value) or a chip (`look: chip`: a small pill with the icon and value); a style rule's colour tints the icon. A plain entity_value shows its value on one line; `options.keep_line_breaks: true` makes each line break in the value a new line (use with auto_height).",
            "Icons: the `icon` widget (or `options.icon` on an entity_value) shows a Material Design Icons name such as thermometer or door-open (no mdi: prefix); `auto` means the bound entity's own icon.",
            "A `table` widget binds several entities to its `rows` slot (one row each); `options.columns` (up to 8) say what each column shows: {source: name|state|attribute|text, attribute, text, header, format: auto|time|date|datetime|relative|duration|number|raw, decimals, unit, duration_unit, align, style_rules}.",
            "style_rules (conditional formatting) on a widget with an `entity` slot, or on a table column: [{test: above|below|between|is|is_not, value, to, attribute, style: {color, size, weight, opacity, icon}}]; the first rule that holds wins, and a number test never matches a state that is not a number.",
            "A divider is a line (`options.style`: solid, dashed, dotted, double, fade) or, with `options.look: box`, a rounded outline (`radius`, `fill`, `fill_opacity`) that frames a group of widgets and is always shown.",
            "A status_summary's `checks` slot takes entity ids or rules {entity, name, text, bad: [states] | ok: [states] | below | above}: bad warns when the state is one of those, ok warns when it is anything else, below/above warn on a number. Add from and to (HH:MM, the display's timezone) to warn only in that part of the day, e.g. {entity: 'light.porch', bad: ['on'], from: '01:00', to: '04:00'}; a from later than to runs through midnight.",
            "Some widget types in `widgets` list `looks` (named presets such as a clock's Digital, Thin, Clock face and Alarm clock): to use one, set its `options` and `style` with update_widget, and remove style keys another look set. `basics` names the options the builder shows first; every other option is still yours to set.",
            "Decorations need no entity: `sparkles` (twinkles and stars, a new scatter each day; options count, palette, stars, twinkle, whole_screen to cover the whole pane behind everything, keep_middle to leave the face area clear). A widget type's `group` in `widgets` is where the builder files it (decorations).",
            "A weather radar is the `radar` widget (not image): source live_map (NOAA's live radar over a street map centred on Home Assistant's home; zoom 3-10, default 7; map dark or light; show_home, show_scale; animate presence (default: loops the last hour only while someone is at the mirror), on or off; US only), source url (any https radar picture), or bind a radar camera.* or image.* entity to its entity slot. Options frame, dim, grayscale, anchor, show_updated, label, refresh_s.",
            "countdown: days until options.target (MM-DD every year, or YYYY-MM-DD once) with a label, or bind slots.calendar to count down to its next event (match narrows it by name); style big|line; hide_when_done, done_text. Clock extras: style words (the time in words), second_timezone and second_label (a small second-zone line under any clock look). Date: show_week iso|us, and 19 formats including day-first (weekday_day_month, dmy, dmy_dots) and iso. Calendar grids: week_numbers.",
            "ascii_art: show art (art: one of the library names in the schema, or custom with your own text), clock or weather (bind its optional weather slot); look green, amber or plain; scanlines, cursor. The text sizes itself to the box.",
            "Anime-inspired looks (our own drawings): petals (falling cherry-blossom petals; palette, motion fall|still, speed), sparkles shape kira, message look bubble|thought (tail, bubble_color), weather icon chibi.",
            "Motion: the mirror lags when a lot moves at once. Keep a pane's moving widgets under 5: sparkles 2 (3 with whole_screen), petals 2 (still petals 0), weather_particles 2, clock style flip 1 (2 with show_seconds), date cards, art_pond, radar animating, slideshow with fade, now_playing vinyl and a photo_background 1 each. The builder warns at 5 or more.",
            "Camera popping up over a pane (doorbell, motion): do not edit the pane. Call glass_panes.show_camera (display, entity camera.*, seconds, corner top_left|top_right|bottom_left|bottom_right, size small|medium|large); it goes away by itself, or glass_panes.hide_camera. To fill the screen with a camera instead, switch to a pane that has a camera widget.",
            "A picture a script redraws (a Local File camera, a generated chart) keeps its entity's state, so an image widget showing it only fetches it again every refresh_s. Call glass_panes.refresh_picture (entity_id: one id or a list, optional display) right after redrawing it and the mirrors fetch it at once (app 1.4.2 or later); refresh_s can then stay long.",
            "Widgets that share one spot (a rain radar on wet days, a commute map otherwise): give each a show_when of entity, time and days conditions only, a fixed height and no flow, and nothing else looking at it (has_content, empty, flow.after), on a pane without motion.widgets fade. Such a widget is built only while its rule holds, so it doesn't count toward the 64 widgets a pane may have built at once (a pane holds up to 128). Needs app 1.4.2; an older app builds them all.",
            "Sticky notes: todo_list with look sticky (note_color mixed|yellow|pink|blue|green|orange, max_items). The notes are the bound Home Assistant to-do list, so add or tick off notes with HA's own todo.add_item / todo.update_item (status completed), never by editing the pane. An empty list shows nothing.",
            "flights (Planes overhead) shows planes near home from a flight-tracking integration the person installed from HACS: bind slots.entities to FlightRadar24's sensor.flightradar24_current_in_area, or to Flights Above's Flights overhead sensor plus its Flight 1..n sensors; options look overhead|radar|board, units km|mi, max_flights, labels, radius_km, empty_text.",
            "ha_card shows ONE Lovelace card the person already uses (built-in or HACS: Mushroom, mini-graph-card, button-card...): options.card is the card config object with a type, exactly as in their dashboard; copy the button_card_templates / decluttering_templates it uses into options.templates. Prefer it over composing a look from scratch when they already have a card. It shows once a person has pressed Set up cards in the builder (the glass-panes-cards dashboard).",
            "ha_dashboard (Home Assistant dashboard) shows a Lovelace view with all its cards inside the pane: options.path is the view address after the host (lovelace/0, dashboard-mirror/kitchen); make it 1080x1920 for a dashboard-only pane, then switching panes switches between Glass Panes and Lovelace; zoom 0.5-2, hide_header, transparent, dark. It loads the whole Home Assistant frontend on the display, so use at most one per pane.",
            "camera shows a camera live (video only; the Android mirror plays its HLS stream, other displays and WebRTC-only cameras use WebRTC) and nothing otherwise, never stills: bind slots.entity to a camera.* entity; options look plain|rounded (name and Live dot), fit cover|contain, live presence (only while someone is at the mirror, the default)|always (whenever on screen), when_off card|hide (a camera switched off or unreachable), label, radius. One camera plays at a time on the Android mirror (one video decoder); 640x360 is a good start.",
            "moon (Moon phase) draws tonight's moon with its real shadow, worked out from the date (no entity needed); options look realistic|line|glow, layout stacked|side|moon, show_name, show_percent, show_next, hemisphere north|south; bind slots.entity to the Moon integration's sensor to use its phase names.",
            "art_pond (Lily pond) arranges cut-outs from Monet's Water Lilies (built in, set monet_lilies, the default) like a pond strip, anew each day; set own uses the person's uploads instead: options.pieces [{media id from list_media, role: base|accent|edge}]. Also clusters, per_cluster, accents, edge, size, depth.",
            "weather_particles (Weather particles) is rain, a downpour, a storm with soft lightning flashes, lightning alone, snow, sleet or hail falling through its box, usually the whole pane behind everything (1080 x 1920 at x 0, y 0). effect auto (the default) follows the weather entity bound to its optional weather slot and slants the rain with its wind; fog drifts as mist and windy blows leaves; nothing shows in clear or cloudy weather or while no entity is bound. Also amount light|medium|heavy, speed, slant (-30 to 30 degrees), lightning, color, opacity, ground (snow piles and puddles along the bottom, true by default; an optional snow_depth slot takes a snow depth sensor), blowing seasonal|leaves|petals|snow|off (what wind of 13 mph or more blows across), hemisphere, sway (the pane's other widgets rock gently in wind, true by default) and frost (true by default). Effects also include fog and wind.",
            "news: rotate_minutes shows the next group of max_stories headlines every that many minutes; same_size draws every headline at the widget's size.",
            "A digital clock can stand up: options.orientation stacked (hours over minutes) or sideways (reads top to bottom along a narrow strip); the box sizes the digits, so give it a tall, narrow box. style.font galactic is an alien alphabet for fun looks; a clock in it can add options.plain_line (a small line in ordinary digits).",
            "A display's time zone is empty to follow Home Assistant's own. `add_group` drops a widget group the person saved in the builder into a draft.",
            "A pane may set `theme` (moss, cream, creamnight, midnight, paper or slate) to restyle its colours and background in one go; leave it out for the original look. Set `own_background: true` with a dark theme to keep the pane's own background (true black, see-through on a mirror) behind the theme's colours; a light theme needs its own background. When a theme is set it replaces `background`.",
            "show_when switches a widget on and off: {match: all|any, conditions: [...]}, up to 8 conditions. Kinds: {kind: has_content, widget: id} (that widget is showing something), {kind: empty, widget: id} (that widget is showing nothing: use it for a fallback that takes the place of another widget), {kind: entity, slot: when_x, test: is|is_not|above|below|unavailable, value: ...}, {kind: time, from: 'HH:MM', to: 'HH:MM'} (display timezone; from later than to runs through midnight), {kind: days, days: [mon..sun]}.",
            "An entity condition names a slot (when_ plus a name), never an entity id. Bind the entity with set_pane_bindings: {widget id: {when_x: 'binary_sensor.xyz'}}. A slot with no entity bound never holds, so the widget stays off.",
            "when_hidden: collapse (default) makes an off or empty widget take no space so widgets flowing below it move up; keep makes it hold its box height (h) so they stay put. Rules that wait on each other (A shown while B has content, B shown while A has content) are refused, as are references to widgets that are not in the pane.",
        ],
        "show_when_example": {
            "sports": {"id": "sports", "type": "sports", "x": 40, "y": 800, "w": 1000, "h": 300, "auto_height": True},
            "photo": {"id": "photo", "type": "image", "x": 40, "y": 800, "w": 1000, "h": 300, "show_when": {"conditions": [{"kind": "empty", "widget": "sports"}]}},
        },
    }


def schema_summary(manager: Manager) -> dict:
    """The short version of the rules for agents (the MCP get_schema tool): every widget in a line or two, the pane's own fields and the
    notes. About a quarter of the full document; get_widget gives one widget's options in full when they are needed."""
    full = schema_for_agents(manager)
    defs = (manager.pane_schema or {}).get("$defs") or {}
    widgets = {}
    for widget_type, spec in sorted((manager.registry or {}).items()):
        options = (defs.get(f"opt_{widget_type}") or {}).get("properties") or {}
        widgets[widget_type] = {
            "label": spec.get("label"), "description": spec.get("description"),
            "slots": {slot: {"domains": s.get("domains") or "any", "required": bool(s.get("required"))} for slot, s in (spec.get("slots") or {}).items()},
            "options": sorted(options),
            **({"looks": [look.get("label") or look.get("id") for look in spec["looks"]]} if spec.get("looks") else {}),
        }
    pane_fields = {k: (v.get("description") or "")[:160] for k, v in ((manager.pane_schema or {}).get("properties") or {}).items() if k != "widgets"}
    return {"canvas": full["canvas"], "grid": full["grid"], "safe_zone": full["safe_zone"], "pane_fields": pane_fields, "widgets": widgets,
            "notes": full["notes"], "next": "get_widget(type) for one widget's full options; find_entities before binding anything"}


async def _require_admin(hass: HomeAssistant, call: ServiceCall) -> None:
    """Same rule Home Assistant's own admin services use: a call made by a known non-admin user is refused."""
    if call.context.user_id:
        user = await hass.auth.async_get_user(call.context.user_id)
        if user is None:
            raise UnknownUser(context=call.context)
        if not user.is_admin:
            raise Unauthorized(context=call.context)


def async_register_services(hass: HomeAssistant, manager: Manager) -> None:
    async def show_pane(call: ServiceCall) -> None:
        problem = await manager.set_display_pane(str(call.data.get("display", "")), str(call.data.get("pane", "")))
        if problem:
            raise ServiceValidationError(problem)

    async def step_pane(call: ServiceCall) -> dict[str, Any] | None:
        """The next or previous pane, through the mirror's Pane order (the same list its swipes and Gen 2 button step through)."""
        problem, shown = await manager.step_display_pane(display_id_of(call.data.get("display")),
                                                         str(call.data.get("direction", "next")) != "previous")
        if problem:
            raise ServiceValidationError(problem)
        return {"pane": shown} if call.return_response else None

    def display_id_of(value: Any) -> str:
        """A display's id, or its pane select (select.glass_panes_<display>, what a blueprint's entity picker gives) turned into the id."""
        value = str(value or "")
        if value.startswith("select."):
            entry = er.async_get(hass).async_get(value)
            prefix = f"{DOMAIN}_"
            if entry and entry.platform == DOMAIN and entry.unique_id.startswith(prefix):
                return entry.unique_id[len(prefix):]
        return value

    async def show_camera(call: ServiceCall) -> None:
        problem = await manager.show_camera(
            display_id_of(call.data.get("display")), call.data.get("entity"), call.data.get("seconds", 30),
            call.data.get("corner", "bottom_right"), call.data.get("size", "medium"),
        )
        if problem:
            raise ServiceValidationError(problem)

    async def hide_camera(call: ServiceCall) -> None:
        display = display_id_of(call.data.get("display"))
        if display not in manager.display_store.displays:
            raise ServiceValidationError(f"there is no display '{display}'")
        await manager.hide_camera(display)

    async def refresh_picture(call: ServiceCall) -> None:
        display = call.data.get("display")
        problem = manager.refresh_picture(call.data.get("entity_id"), display_id_of(display) if display else None)
        if problem:
            raise ServiceValidationError(problem)

    async def set_bindings(call: ServiceCall) -> None:
        await _require_admin(hass, call)
        problems = await manager.bindings.async_set(bindings_lib.wrap(call.data.get("bindings")))
        if problems:
            raise ServiceValidationError("The bindings are not valid: " + "; ".join(problems[:10]))

    async def get_bindings(call: ServiceCall) -> dict:
        return manager.bindings.data

    async def save_display(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        data = dict(call.data)
        if isinstance(data.get("walk_up_after"), str) and data["walk_up_after"].isdigit():
            data["walk_up_after"] = int(data["walk_up_after"])     # the action's select sends text
        problems, display = await manager.save_display(data)
        if problems:
            raise ServiceValidationError("The display is not valid: " + "; ".join(problems[:10]))
        return display or {}

    async def delete_display(call: ServiceCall) -> None:
        await _require_admin(hass, call)
        if not await manager.delete_display(str(call.data.get("display", ""))):
            raise ServiceValidationError("There is no such display")

    async def get_schema(call: ServiceCall) -> dict:
        return schema_for_agents(manager)

    async def reload_widgets(call: ServiceCall) -> dict:
        """Read config/glass_panes/widgets/ again (custom_widgets.py): what was found and what was skipped, with the reason."""
        await _require_admin(hass, call)
        return await manager.reload_custom_widgets()

    async def set_pane_bindings(call: ServiceCall) -> None:
        await _require_admin(hass, call)
        problems = await manager.set_pane_bindings(call.data.get("pane"), call.data.get("bindings"))
        if problems:
            raise ServiceValidationError("The bindings are not valid: " + "; ".join(problems[:10]))

    async def list_media(call: ServiceCall) -> dict:
        return {"media": [{k: v for k, v in m.items() if k != "url"} for m in manager.list_media()]}

    async def list_panes(call: ServiceCall) -> dict:
        return {"panes": manager.list_panes()}

    async def get_pane(call: ServiceCall) -> dict:
        found = manager.get_pane(str(call.data.get("pane", "")))
        if found is None:
            raise ServiceValidationError("There is no such pane")
        return {"pane": found[0], "source": found[1], "bindings": manager.bindings.data["bindings"].get(found[0]["id"], {})}

    async def create_pane(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        problems, pane = await manager.create_pane(call.data.get("name"), call.data.get("description", ""), call.data.get("copy_from"),
                                                   call.data.get("dashboard"), call.data.get("dashboard_options"),
                                                   call.data.get("orientation"))
        if problems:
            raise ServiceValidationError("The pane is not valid: " + "; ".join(problems[:10]))
        return {"pane": pane}

    async def save_pane(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        problems = await manager.save_pane(call.data.get("pane"))
        if problems:
            raise ServiceValidationError("The pane is not valid: " + "; ".join(problems[:10]))
        return {"panes": manager.list_panes()}

    async def delete_pane(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        problem = await manager.delete_pane(str(call.data.get("pane", "")))
        if problem:
            raise ServiceValidationError(problem)
        return {"panes": manager.list_panes()}

    def _mirror_outcome(problem, result) -> dict:
        """A request that cannot be done is a validation error; a mirror that cannot be reached or says no fails the call with its
        plain-language reason. A successful answer never holds the key."""
        if problem:
            raise ServiceValidationError(problem)
        if not result.get("ok"):
            raise HomeAssistantError(result.get("error") or "The mirror did not accept the request")
        return {k: v for k, v in result.items() if k != "endpoint"}      # the address stays out of automations' traces and agents' answers

    async def get_mirror_status(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_status(call.data.get("display")))

    async def get_mirror_log(call: ServiceCall) -> dict:
        """The mirror's diary for one run (issue #34): what it drew natively or in a browser box, low memory, blocked loads, crashes."""
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_log(call.data.get("display"), str(call.data.get("boot") or "current")))

    async def set_mirror_presence(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_set_presence(call.data.get("display"), call.data.get("enabled")))

    async def tune_mirror_presence(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        values = {k: v for k, v in call.data.items() if k != "display"}
        return _mirror_outcome(*await manager.mirror_tune(call.data.get("display"), values))

    async def set_mirror_swipes(call: ServiceCall) -> dict:
        """Swipe between panes on or off, the panes a swipe steps through (an empty list: all of them), and its tuning."""
        await _require_admin(hass, call)
        display = call.data.get("display")
        tuning = {k: call.data[k] for k in ("arms", "hands", "sensitivity", "rotation", "mirrored", "band", "close_only", "up_down", "up_down_panes", "transition", "arrows", "pose_check") if k in call.data}
        if "enabled" not in call.data and "panes" not in call.data and not tuning:
            raise ServiceValidationError("Give enabled, panes, or a tuning field (arms, hands, sensitivity, rotation, mirrored)")
        if "enabled" in call.data and not isinstance(call.data.get("enabled"), bool):
            raise ServiceValidationError("enabled must be true or false")
        result: dict = {"ok": True}
        if "panes" in call.data:
            result = _mirror_outcome(*await manager.mirror_swipe_panes(display, call.data.get("panes")))
        if tuning:
            result = {**result, **_mirror_outcome(*await manager.mirror_gesture_tune(display, tuning))}
        if "enabled" in call.data:
            result = {**result, **_mirror_outcome(*await manager.mirror_tune(display, {"swipes": 1 if call.data["enabled"] else 0}))}
        return result

    async def set_up_mirror_gestures(call: ServiceCall) -> dict:
        """Start (or stop, or forget) the gesture setup that the mirror's own screen leads. Numbers only; nothing to answer on the mirror."""
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_gesture_setup(call.data.get("display"), call.data.get("action", "start")))

    async def tune_mirror_engine(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        values = {k: v for k, v in call.data.items() if k != "display"}
        return _mirror_outcome(*await manager.mirror_engine_tune(call.data.get("display"), values))

    async def set_mirror_renderer(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_renderer(call.data.get("display"), call.data.get("mode"), call.data.get("restart", False)))

    async def rollback_mirror_app(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_rollback(call.data.get("display")))

    async def free_mirror_memory(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_free_memory(call.data.get("display")))

    async def set_mirror_brightness(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_set_brightness(call.data.get("display"), call.data.get("brightness")))

    async def measure_presence_cost(call: ServiceCall) -> dict:
        await _require_admin(hass, call)
        return _mirror_outcome(*await manager.mirror_measure(call.data.get("display"), call.data.get("confirm")))

    def _draft_service(tool: draft_tools.Tool):
        async def handler(call: ServiceCall) -> dict:
            await _require_admin(hass, call)
            try:
                return await draft_tools.call(manager, tool.name, dict(call.data))
            except draft_tools.ToolProblem as problem:
                raise ServiceValidationError("; ".join(problem.problems[:10])) from None

        return handler

    reg = hass.services.async_register
    for tool in draft_tools.TOOLS:
        reg(DOMAIN, tool.name, _draft_service(tool), supports_response=SupportsResponse.ONLY if tool.read_only else SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_GET_MIRROR_STATUS, get_mirror_status, supports_response=SupportsResponse.ONLY)
    reg(DOMAIN, SERVICE_GET_MIRROR_LOG, get_mirror_log, supports_response=SupportsResponse.ONLY)
    reg(DOMAIN, SERVICE_SET_MIRROR_PRESENCE, set_mirror_presence, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_SET_MIRROR_SWIPES, set_mirror_swipes, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_SET_UP_MIRROR_GESTURES, set_up_mirror_gestures, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_TUNE_MIRROR_PRESENCE, tune_mirror_presence, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_TUNE_MIRROR_ENGINE, tune_mirror_engine, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_FREE_MIRROR_MEMORY, free_mirror_memory, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_SET_MIRROR_RENDERER, set_mirror_renderer, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_ROLLBACK_MIRROR_APP, rollback_mirror_app, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_SET_MIRROR_BRIGHTNESS, set_mirror_brightness, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_MEASURE_PRESENCE_COST, measure_presence_cost, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_SET_PANE_BINDINGS, set_pane_bindings)
    reg(DOMAIN, SERVICE_LIST_MEDIA, list_media, supports_response=SupportsResponse.ONLY)
    reg(DOMAIN, SERVICE_GET_SCHEMA, get_schema, supports_response=SupportsResponse.ONLY)
    reg(DOMAIN, SERVICE_RELOAD_WIDGETS, reload_widgets, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_LIST_PANES, list_panes, supports_response=SupportsResponse.ONLY)
    reg(DOMAIN, SERVICE_GET_PANE, get_pane, supports_response=SupportsResponse.ONLY)
    reg(DOMAIN, SERVICE_CREATE_PANE, create_pane, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_SAVE_PANE, save_pane, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_DELETE_PANE, delete_pane, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_SHOW_PANE, show_pane)
    reg(DOMAIN, SERVICE_STEP_PANE, step_pane, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_SHOW_CAMERA, show_camera)
    reg(DOMAIN, SERVICE_HIDE_CAMERA, hide_camera)
    reg(DOMAIN, SERVICE_REFRESH_PICTURE, refresh_picture)
    reg(DOMAIN, SERVICE_SET_BINDINGS, set_bindings)
    reg(DOMAIN, SERVICE_GET_BINDINGS, get_bindings, supports_response=SupportsResponse.ONLY)
    reg(DOMAIN, SERVICE_SAVE_DISPLAY, save_display, supports_response=SupportsResponse.OPTIONAL)
    reg(DOMAIN, SERVICE_DELETE_DISPLAY, delete_display)


def async_remove_services(hass: HomeAssistant) -> None:
    for name in ALL:
        hass.services.async_remove(DOMAIN, name)
