"""The authenticated web endpoints under /api/glass_panes/.

Unlike the static player files, these ask for a login (requires_auth). Reading is open to any logged-in user, so a display
can run under a plain non-admin user and still fetch what it needs. Changing bindings needs an administrator; panes and
displays are changed through the websocket API and the services, not here.

    GET  /api/glass_panes/bindings            which entity feeds which widget
    PUT  /api/glass_panes/bindings            replace them (administrators only)
    GET  /api/glass_panes/panes/<pane id>     one pane (a saved one wins over the shipped one of the same id)
    GET  /api/glass_panes/displays            the displays
    GET  /api/glass_panes/displays/<id>       one display, with the entity that switches its pane
    POST /api/glass_panes/displays/<id>/pane  {"pane": id}: the mirror switched panes itself (a swipe); its own login or an admin
    GET  /api/glass_panes/slideshow           the photos in a media folder (signed, shrunk addresses); /photo serves one
    GET  /api/glass_panes/feed                the stories of a saved pane's news feed widget (Home Assistant fetches the feed, with a cache)
    GET  /api/glass_panes/picture_url         a signed address for an image or camera entity's picture; /picture serves it, shrunk
    GET  /api/glass_panes/forecast            ?entity_id=&type=: weather.get_forecasts, for a login that may not call services (a display's)
    GET  /api/glass_panes/todo                ?entity_id=&status=: todo.get_items, the same way
"""

from __future__ import annotations

from http import HTTPStatus

from aiohttp import web

from homeassistant.auth.permissions.const import POLICY_READ
from homeassistant.components.http import KEY_HASS_USER, HomeAssistantView
from homeassistant.exceptions import HomeAssistantError

from . import media as media_lib
from . import photos as photos_lib
from .const import DOMAIN
from .manager import Manager

NO_STORE = {"Cache-Control": "no-store"}


class BindingsView(HomeAssistantView):
    """GET returns the bindings document; PUT replaces it (administrators only)."""

    url = f"/api/{DOMAIN}/bindings"
    name = f"api:{DOMAIN}:bindings"
    requires_auth = True

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request):
        return self.json(self._manager.bindings_data(), headers=NO_STORE)

    async def put(self, request):
        user = request.get(KEY_HASS_USER)
        if user is None or not user.is_admin:
            return self.json_message("Only an administrator can change bindings", HTTPStatus.FORBIDDEN, "forbidden")
        try:
            document = await request.json()
        except ValueError:
            return self.json_message("The body must be JSON", HTTPStatus.BAD_REQUEST, "bad_json")
        problems = await self._manager.bindings.async_set(document)
        if problems:
            return self.json({"message": "The bindings are not valid", "errors": problems}, HTTPStatus.BAD_REQUEST)
        return self.json(self._manager.bindings.data, headers=NO_STORE)


class PaneView(HomeAssistantView):
    """GET returns one pane's layout (never any entities: those are bindings)."""

    url = f"/api/{DOMAIN}/panes/{{pane_id}}"
    name = f"api:{DOMAIN}:pane"
    requires_auth = True

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request, pane_id: str):
        found = self._manager.get_pane(pane_id)
        if found is None:
            return self.json_message("There is no such pane", HTTPStatus.NOT_FOUND, "not_found")
        return self.json(found[0], headers=NO_STORE)


class DisplaysView(HomeAssistantView):
    url = f"/api/{DOMAIN}/displays"
    name = f"api:{DOMAIN}:displays"
    requires_auth = True

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request):
        return self.json({"displays": self._manager.list_displays()}, headers=NO_STORE)


class DisplayView(HomeAssistantView):
    url = f"/api/{DOMAIN}/displays/{{display_id}}"
    name = f"api:{DOMAIN}:display"
    requires_auth = True

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request, display_id: str):
        display = self._manager.get_display(display_id)
        if display is None:
            return self.json_message("There is no such display", HTTPStatus.NOT_FOUND, "not_found")
        return self.json(display, headers=NO_STORE)


class DisplayPaneView(HomeAssistantView):
    """POST {"pane": id}: the pane a display shows now. The mirror calls it after switching panes itself (a swipe), so its pane selector
    follows; it is the one change a display's own login may make, and only to its own display. Administrators may use it for any display."""

    url = f"/api/{DOMAIN}/displays/{{display_id}}/pane"
    name = f"api:{DOMAIN}:display_pane"
    requires_auth = True

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def post(self, request, display_id: str):
        user = request.get(KEY_HASS_USER)
        own = user is not None and user.id == self._manager.display_login_user(display_id)
        if user is None or not (user.is_admin or own):
            return self.json_message("Only this display's own login or an administrator can change its pane", HTTPStatus.FORBIDDEN, "forbidden")
        try:
            body = await request.json()
        except ValueError:
            return self.json_message("The body must be JSON", HTTPStatus.BAD_REQUEST, "bad_json")
        pane = body.get("pane") if isinstance(body, dict) else None
        if not isinstance(pane, str):
            return self.json_message("Send {\"pane\": \"<pane id>\"}", HTTPStatus.BAD_REQUEST, "bad_pane")
        problem = await self._manager.set_display_pane(display_id, pane)
        if problem:
            return self.json_message(problem, HTTPStatus.NOT_FOUND, "not_found")
        return self.json({"display": display_id, "pane": pane}, headers=NO_STORE)


class DisplayGestureView(HomeAssistantView):
    """POST {"gesture": "swipe_up"}: a gesture made in front of a display's mirror (mirror_lib.GESTURES: swipes and button presses).
    The display's Gesture event entity fires, so automations can act on it. Like the pane address, a display's own login may call
    it for its own display only, and administrators for any."""

    url = f"/api/{DOMAIN}/displays/{{display_id}}/gesture"
    name = f"api:{DOMAIN}:display_gesture"
    requires_auth = True

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def post(self, request, display_id: str):
        user = request.get(KEY_HASS_USER)
        own = user is not None and user.id == self._manager.display_login_user(display_id)
        if user is None or not (user.is_admin or own):
            return self.json_message("Only this display's own login or an administrator can report its gestures", HTTPStatus.FORBIDDEN, "forbidden")
        try:
            body = await request.json()
        except ValueError:
            return self.json_message("The body must be JSON", HTTPStatus.BAD_REQUEST, "bad_json")
        gesture = body.get("gesture") if isinstance(body, dict) else None
        if self._manager.get_display(display_id) is None:
            return self.json_message("There is no such display", HTTPStatus.NOT_FOUND, "not_found")
        problem = self._manager.display_gesture(display_id, gesture)
        if problem:
            return self.json_message(problem, HTTPStatus.BAD_REQUEST, "bad_gesture")
        return self.json({"display": display_id, "gesture": gesture}, headers=NO_STORE)


class MediaListView(HomeAssistantView):
    """GET returns the uploaded images and videos, each with an expiring signed address a display can load without a login."""

    url = f"/api/{DOMAIN}/media"
    name = f"api:{DOMAIN}:media"

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request: web.Request) -> web.Response:
        return self.json({"media": self._manager.list_media()}, headers=NO_STORE)


class MediaFileView(HomeAssistantView):
    """GET one uploaded file. Needs a login or a signed address from the list above; supports range requests for video."""

    url = f"/api/{DOMAIN}/media/{{media_id}}"
    name = f"api:{DOMAIN}:media_file"

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request: web.Request, media_id: str) -> web.StreamResponse:
        path = self._manager.media_path(media_id)
        if path is None or not await self._manager.hass.async_add_executor_job(path.is_file):
            raise web.HTTPNotFound()
        record = self._manager.get_media(media_id)
        return web.FileResponse(path, headers={"Content-Type": media_lib.MIME[record["ext"]], "Cache-Control": "private, max-age=3600"})


class SlideshowListView(HomeAssistantView):
    """GET ?folder=&w=&h=[&name=] returns the photos in a media folder as expiring signed addresses of copies shrunk to w by h."""

    url = f"/api/{DOMAIN}/slideshow"
    name = f"api:{DOMAIN}:slideshow"

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request: web.Request) -> web.Response:
        q = request.query
        return self.json(await self._manager.list_slideshow(q.get("folder", ""), q.get("w"), q.get("h"), q.get("name") or None), headers=NO_STORE)


class PhotoView(HomeAssistantView):
    """GET one photo, shrunk and cached. Needs a login or a signed address from the list above."""

    url = f"/api/{DOMAIN}/photo"
    name = f"api:{DOMAIN}:photo"

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request: web.Request) -> web.StreamResponse:
        q = request.query
        try:
            path = await self._manager.photo_file(q.get("folder", ""), q.get("name", ""), q.get("w"), q.get("h"))
        except ValueError:
            raise web.HTTPUnsupportedMediaType() from None
        if path is None:
            raise web.HTTPNotFound()
        return web.FileResponse(path, headers={"Content-Type": "image/jpeg", "Cache-Control": "private, max-age=86400"})


class PictureUrlView(HomeAssistantView):
    """GET ?entity=&w=&h= returns an expiring signed address for the current picture of an image or camera entity, or the cover art of a media player."""

    url = f"/api/{DOMAIN}/picture_url"
    name = f"api:{DOMAIN}:picture_url"

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request: web.Request) -> web.Response:
        q = request.query
        if not photos_lib.is_picture_entity(q.get("entity")):
            return self.json_message("Only image, camera and media player entities have a picture", HTTPStatus.BAD_REQUEST, "bad_entity")
        return self.json({"url": self._manager.picture_url(q["entity"], q.get("w"), q.get("h"))}, headers=NO_STORE)


class PictureView(HomeAssistantView):
    """GET the current picture of an image or camera entity, shrunk to fit. Never cached, because it changes."""

    url = f"/api/{DOMAIN}/picture"
    name = f"api:{DOMAIN}:picture"

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request: web.Request) -> web.StreamResponse:
        q = request.query
        try:
            data = await self._manager.entity_picture(q.get("entity", ""), q.get("w"), q.get("h"))
        except ValueError:
            raise web.HTTPUnsupportedMediaType() from None
        if data is None:
            raise web.HTTPNotFound()
        return web.Response(body=data, headers={"Content-Type": "image/jpeg", "Cache-Control": "no-store"})


class FeedView(HomeAssistantView):
    """GET ?pane=&widget= returns the stories of that pane's `rss` widget. The feed address comes from the saved pane, never the request,
    so a display's login cannot make Home Assistant fetch an address of its choosing."""

    url = f"/api/{DOMAIN}/feed"
    name = f"api:{DOMAIN}:feed"

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    async def get(self, request: web.Request) -> web.Response:
        q = request.query
        problem, result = await self._manager.widget_feed(q.get("pane", ""), q.get("widget", ""))
        if problem:
            return self.json_message(problem, HTTPStatus.NOT_FOUND)
        return self.json(result, headers=NO_STORE)


class _ReadServiceView(HomeAssistantView):
    """Runs one service that only reads (a weather forecast, a to-do list) for any signed-in login that may read the entity, and
    answers in the shape of /api/services/...?return_response ({"service_response": {entity: ...}}).

    A display signs in with a read-only login, and Home Assistant refuses a read-only login every service call with 401, which its
    ban component counts as a failed login (public issue #25). Home Assistant's own cards read forecasts and to-do items over the
    websocket instead; the player and the app do too, and come here when the websocket is not up yet or refuses a forecast type."""

    requires_auth = True
    domain = ""
    service = ""

    def __init__(self, manager: Manager) -> None:
        self._manager = manager

    def _data(self, entity: str, query, state) -> tuple[dict | None, dict | None]:
        """(service data, None), or (None, an empty answer to give without calling the service)."""
        raise NotImplementedError

    async def get(self, request: web.Request) -> web.Response:
        hass = self._manager.hass
        user = request.get(KEY_HASS_USER)
        entity = request.query.get("entity_id", "")
        if not entity.startswith(self.domain + "."):
            return self.json_message(f"Send ?entity_id=<a {self.domain} entity>", HTTPStatus.BAD_REQUEST, "bad_entity")
        if user is None or not user.permissions.check_entity(entity, POLICY_READ):
            return self.json_message("This login may not read that entity", HTTPStatus.FORBIDDEN, "forbidden")
        state = hass.states.get(entity)
        if state is None:
            return self.json_message("There is no such entity", HTTPStatus.NOT_FOUND, "not_found")
        try:
            data, empty = self._data(entity, request.query, state)
        except ValueError as err:
            return self.json_message(str(err), HTTPStatus.BAD_REQUEST, "bad_request")
        if empty is not None:
            return self.json({"service_response": {entity: empty}}, headers=NO_STORE)
        try:
            response = await hass.services.async_call(self.domain, self.service, data, blocking=True, return_response=True)
        except HomeAssistantError as err:
            return self.json_message(str(err) or type(err).__name__, HTTPStatus.BAD_REQUEST, "service_failed")
        return self.json({"service_response": response}, headers=NO_STORE)


# weather.WeatherEntityFeature: which forecast types an entity offers (Met.no has no twice-daily one, for example)
FORECAST_FEATURES = {"daily": 1, "hourly": 2, "twice_daily": 4}


class ForecastView(_ReadServiceView):
    """GET ?entity_id=weather.x&type=daily|hourly|twice_daily: weather.get_forecasts for one entity. A type the entity does not offer
    answers an empty list (no error), so a display can ask for twice_daily first and then daily, as the Weather widget does."""

    url = f"/api/{DOMAIN}/forecast"
    name = f"api:{DOMAIN}:forecast"
    domain = "weather"
    service = "get_forecasts"

    def _data(self, entity, query, state):
        kind = query.get("type", "daily")
        if kind not in FORECAST_FEATURES:
            raise ValueError("type must be daily, hourly or twice_daily")
        if not int(state.attributes.get("supported_features") or 0) & FORECAST_FEATURES[kind]:
            return None, {"forecast": []}
        return {"entity_id": entity, "type": kind}, None


class TodoItemsView(_ReadServiceView):
    """GET ?entity_id=todo.x[&status=needs_action|completed]: todo.get_items for one list (every item when no status is given)."""

    url = f"/api/{DOMAIN}/todo"
    name = f"api:{DOMAIN}:todo"
    domain = "todo"
    service = "get_items"

    def _data(self, entity, query, state):
        status = query.get("status")
        if status not in (None, "needs_action", "completed"):
            raise ValueError("status must be needs_action or completed")
        return {"entity_id": entity, **({"status": [status]} if status else {})}, None


def views(manager: Manager) -> list[HomeAssistantView]:
    return [BindingsView(manager), PaneView(manager), DisplaysView(manager), DisplayView(manager), DisplayPaneView(manager), DisplayGestureView(manager), MediaListView(manager), MediaFileView(manager),
            SlideshowListView(manager), PhotoView(manager), PictureUrlView(manager), PictureView(manager), FeedView(manager),
            ForecastView(manager), TodoItemsView(manager)]
