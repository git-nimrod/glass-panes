"""What a mirror without Home Assistant can show from the internet by itself: weather, calendars and news feeds (hub.py).

Each becomes what the widgets already read, under an id shaped like Home Assistant's, so panes, bindings and the builder's
entity pickers work as they are:

- Weather: one place, from Open-Meteo (no account, no key; free for non-commercial use, data under CC BY 4.0, which is why the
  builder names it). It is `weather.home`, with a daily and an hourly forecast. Only the place's coordinates are sent, rounded
  to about a kilometre.
- Calendars: links to .ics files (hub_ics.py), each a `calendar.<name>`. A link is a secret (anyone holding it can read the
  calendar), so the file they are kept in is readable by the kiosk alone and no answer ever gives one back.
- News feeds: the integration's own reader (feeds.py), asked for by a pane's feed widget.

Nothing is fetched until the person sets it up. Everything is read again every quarter of an hour by one background thread;
when a source can't be reached the last copy stays, and after three hours without one the entity says unavailable.
"""
from __future__ import annotations

import datetime as dt
import json
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Callable

from . import hub_ics
from .hub import Hub, HubError, JsonFile

WEATHER_ID = "weather.home"
FORECAST_URL = "https://api.open-meteo.com/v1/forecast"
PLACES_URL = "https://geocoding-api.open-meteo.com/v1/search"
ATTRIBUTION = "Weather data by Open-Meteo.com"
USER_AGENT = "LemonGlassPanes-Mirror (+https://github.com/git-nimrod/glass-panes)"
REFRESH_S = 15 * 60
RETRY_S = 2 * 60
STALE_S = 3 * 3600
TIMEOUT_S = 20
MAX_CALENDARS = 10
MAX_FEEDS = 20
MAX_NEWS = 8
UNITS = ("metric", "imperial")
FORECAST_FEATURES = {"daily": 1, "hourly": 2, "twice_daily": 4}          # weather.WeatherEntityFeature
_SLUG = re.compile(r"[^a-z0-9]+")

# Open-Meteo's weather codes (WMO) -> Home Assistant's condition words (the ones the widgets know)
CONDITIONS = {0: "sunny", 1: "sunny", 2: "partlycloudy", 3: "cloudy", 45: "fog", 48: "fog", 51: "rainy", 53: "rainy", 55: "rainy",
              56: "snowy-rainy", 57: "snowy-rainy", 61: "rainy", 63: "rainy", 65: "pouring", 66: "snowy-rainy", 67: "snowy-rainy",
              71: "snowy", 73: "snowy", 75: "snowy", 77: "snowy", 80: "rainy", 81: "rainy", 82: "pouring", 85: "snowy", 86: "snowy",
              95: "lightning", 96: "lightning-rainy", 97: "lightning-rainy", 99: "lightning-rainy"}

Fetch = Callable[[str, int], bytes]          # (address, most bytes) -> body; raises SourceError


class SourceError(Exception):
    """A source that could not be read, with a plain reason (never the source's own text)."""


def fetch_url(url: str, limit: int) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "*/*"})
    try:
        with urllib.request.urlopen(request, timeout=TIMEOUT_S) as answer:      # noqa: S310 - http(s) only: every caller checks the address first
            if answer.status != 200:
                raise SourceError(f"it answered with error {answer.status}")
            body = answer.read(limit + 1)
    except urllib.error.HTTPError as e:
        raise SourceError(f"it answered with error {e.code}") from None
    except (OSError, ValueError):
        raise SourceError("it could not be reached") from None
    if len(body) > limit:
        raise SourceError("it sent too much")
    return body


def condition(code: Any, is_day: Any = True) -> str | None:
    word = CONDITIONS.get(code) if isinstance(code, int) and not isinstance(code, bool) else None
    return "clear-night" if word == "sunny" and not is_day else word


def _num(value: Any) -> float | int | None:
    return value if isinstance(value, (int, float)) and not isinstance(value, bool) else None


def weather_address(place: dict[str, Any]) -> str:
    imperial = place.get("units") == "imperial"
    query = {
        "latitude": f"{place['latitude']:.2f}", "longitude": f"{place['longitude']:.2f}",
        "current": "temperature_2m,relative_humidity_2m,apparent_temperature,is_day,weather_code,wind_speed_10m,wind_direction_10m,pressure_msl",
        "hourly": "temperature_2m,weather_code,precipitation_probability,precipitation,wind_speed_10m,is_day",
        "daily": "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum,wind_speed_10m_max",
        "temperature_unit": "fahrenheit" if imperial else "celsius", "wind_speed_unit": "mph" if imperial else "kmh",
        "precipitation_unit": "inch" if imperial else "mm", "timezone": "auto", "forecast_days": "7",
    }
    return FORECAST_URL + "?" + urllib.parse.urlencode(query)


def shape_weather(raw: Any, place: dict[str, Any]) -> dict[str, Any]:
    """Open-Meteo's answer -> {state, attributes, daily, hourly} in Home Assistant's words. Raises SourceError when it is not one."""
    if not isinstance(raw, dict) or not isinstance(raw.get("current"), dict):
        raise SourceError("it did not answer like a weather service")
    imperial = place.get("units") == "imperial"
    offset = dt.timezone(dt.timedelta(seconds=int(_num(raw.get("utc_offset_seconds")) or 0)))

    def moment(text: Any, hour: int | None = None) -> str | None:
        try:
            when = dt.datetime.fromisoformat(str(text))
        except ValueError:
            return None
        if hour is not None:
            when = when.replace(hour=hour)
        return when.replace(tzinfo=offset).isoformat()

    def rows(block: Any, build: Callable[[dict[str, Any], int], dict[str, Any] | None], most: int) -> list[dict[str, Any]]:
        if not isinstance(block, dict) or not isinstance(block.get("time"), list):
            return []
        out = []
        for i in range(min(len(block["time"]), most)):
            one = {k: (v[i] if isinstance(v, list) and i < len(v) else None) for k, v in block.items()}
            item = build(one, i)
            if item is not None:
                out.append(item)
        return out

    def day(one: dict[str, Any], _i: int) -> dict[str, Any] | None:
        when = moment(one.get("time"), 12)             # midday, so the day is right in every zone the mirror might show it in
        if when is None or _num(one.get("temperature_2m_max")) is None:
            return None
        return {"datetime": when, "condition": condition(one.get("weather_code")), "temperature": one["temperature_2m_max"],
                "templow": _num(one.get("temperature_2m_min")), "precipitation_probability": _num(one.get("precipitation_probability_max")),
                "precipitation": _num(one.get("precipitation_sum")), "wind_speed": _num(one.get("wind_speed_10m_max"))}

    def hour(one: dict[str, Any], _i: int) -> dict[str, Any] | None:
        when = moment(one.get("time"))
        if when is None or _num(one.get("temperature_2m")) is None:
            return None
        return {"datetime": when, "condition": condition(one.get("weather_code"), one.get("is_day") != 0), "temperature": one["temperature_2m"],
                "precipitation_probability": _num(one.get("precipitation_probability")), "precipitation": _num(one.get("precipitation")),
                "wind_speed": _num(one.get("wind_speed_10m"))}

    now = raw["current"]
    state = condition(now.get("weather_code"), now.get("is_day") != 0)
    if state is None or _num(now.get("temperature_2m")) is None:
        raise SourceError("it did not answer like a weather service")
    attributes = {
        "temperature": now["temperature_2m"], "temperature_unit": "°F" if imperial else "°C", "apparent_temperature": _num(now.get("apparent_temperature")),
        "humidity": _num(now.get("relative_humidity_2m")), "pressure": _num(now.get("pressure_msl")), "pressure_unit": "hPa",
        "wind_speed": _num(now.get("wind_speed_10m")), "wind_speed_unit": "mph" if imperial else "km/h", "wind_bearing": _num(now.get("wind_direction_10m")),
        "precipitation_unit": "in" if imperial else "mm", "attribution": ATTRIBUTION, "supported_features": FORECAST_FEATURES["daily"] | FORECAST_FEATURES["hourly"],
    }
    current_hour = moment(now.get("time")) or ""
    hourly = [h for h in rows(raw.get("hourly"), hour, 24 * 7) if h["datetime"][:13] >= current_hour[:13]][:48]
    return {"state": state, "attributes": attributes, "daily": rows(raw.get("daily"), day, 7), "hourly": hourly}


def clean_place(value: Any) -> tuple[dict[str, Any] | None, str | None]:
    if not isinstance(value, dict):
        return None, "a place needs a name and where it is"
    name = value.get("name")
    lat, lon = _num(value.get("latitude")), _num(value.get("longitude"))
    if not isinstance(name, str) or not name.strip() or len(name) > 80:
        return None, "give the place a name (up to 80 letters)"
    if lat is None or lon is None or not -90 <= lat <= 90 or not -180 <= lon <= 180:
        return None, "the place's position is not a real one"
    units = value.get("units", "metric")
    if units not in UNITS:
        return None, "units are metric or imperial"
    return {"name": name.strip(), "latitude": round(float(lat), 4), "longitude": round(float(lon), 4), "units": units}, None


def calendar_address(value: Any, url_problem: Callable[[Any], str | None]) -> tuple[str | None, str | None]:
    """A calendar link as typed -> (address to fetch, problem). webcal:// is what Apple and others write for https://."""
    text = value.strip() if isinstance(value, str) else ""
    if text.lower().startswith("webcal://"):
        text = "https://" + text[len("webcal://"):]
    problem = url_problem(text)
    if problem:
        return None, problem.replace("feed", "calendar")
    return text, None


class Sources:
    def __init__(self, hub: Hub, folder: Path, zone: Callable[[], dt.tzinfo], fetch: Fetch = fetch_url, clock: Callable[[], float] = time.time):
        self.hub, self._zone, self._fetch, self.clock = hub, zone, fetch, clock
        self.feeds = hub.shared.feeds
        self._file = JsonFile(folder / "sources.json", private=True)
        self.lock = threading.RLock()
        self.place: dict[str, Any] | None = None
        self.calendars: list[dict[str, Any]] = []          # {id, name, url}
        self._weather: dict[str, Any] | None = None        # the last good answer, shaped
        self._weather_at = 0.0
        self._weather_tried = float("-inf")
        self._weather_problem: str | None = None
        self._events: dict[str, dict[str, Any]] = {}       # calendar id -> {events, at, tried, problem}
        self._feed_copies: dict[str, dict[str, Any]] = {}
        self._worker: threading.Thread | None = None
        self._shown_minute = -1
        self.news: list[dict[str, str]] = []          # feeds for the News headlines widget: {id, name, url}, each shown as event.<id>
        self._news_tried: dict[str, float] = {}
        self._load()

    # ------------------------------------------------------------------ kept settings

    def _load(self) -> None:
        stored = self._file.read()
        if not isinstance(stored, dict):
            return
        place, _ = clean_place(stored.get("weather"))
        self.place = place
        for item in stored.get("calendars") if isinstance(stored.get("calendars"), list) else []:
            if isinstance(item, dict) and all(isinstance(item.get(k), str) and item[k] for k in ("id", "name", "url")) and len(self.calendars) < MAX_CALENDARS:
                self.calendars.append({"id": item["id"], "name": item["name"], "url": item["url"]})
        for item in stored.get("news") if isinstance(stored.get("news"), list) else []:
            if isinstance(item, dict) and all(isinstance(item.get(k), str) and item[k] for k in ("id", "name", "url")) and len(self.news) < MAX_NEWS:
                self.news.append({"id": item["id"], "name": item["name"], "url": item["url"]})

    def _save(self) -> None:
        self._file.write({"schema_version": 1, "weather": self.place, "calendars": self.calendars, "news": self.news})

    def public(self) -> dict[str, Any]:
        """What the builder shows. A calendar's link is never given back: only the site it is on."""
        with self.lock:
            now = self.clock()
            calendars = []
            for c in self.calendars:
                copy = self._events.get(c["id"]) or {}
                calendars.append({"id": c["id"], "entity_id": "calendar." + c["id"], "name": c["name"], "site": urllib.parse.urlsplit(c["url"]).hostname or "",
                                  "problem": copy.get("problem"), "read": "at" in copy, "events": len(copy.get("events") or [])})
            weather = None
            if self.place:
                weather = {**self.place, "entity_id": WEATHER_ID, "problem": self._weather_problem, "read": self._weather is not None,
                           "minutes_ago": int((now - self._weather_at) // 60) if self._weather is not None else None}
            news = []
            for n in self.news:
                copy = self._feed_copies.get(n["url"]) or {}
                news.append({"id": n["id"], "entity_id": "event." + n["id"], "name": n["name"], "site": urllib.parse.urlsplit(n["url"]).hostname or "",
                             "problem": copy.get("problem"), "read": "tried" in copy, "stories": len(copy.get("items") or [])})
            return {"weather": weather, "calendars": calendars, "news": news, "attribution": ATTRIBUTION, "max_calendars": MAX_CALENDARS, "max_news": MAX_NEWS}

    def set_place(self, value: Any) -> None:
        """Choose the weather's place, or None for no weather. Read at once (in the background)."""
        with self.lock:
            if value is None:
                self.place, self._weather, self._weather_problem = None, None, None
                self.hub.remove_state(WEATHER_ID)
            else:
                place, problem = clean_place(value)
                if problem:
                    raise HubError("invalid", problem)
                self.place, self._weather, self._weather_problem = place, None, None
            self._weather_tried = float("-inf")
            self._save()
        self.tick()

    def find_places(self, text: Any) -> list[dict[str, Any]]:
        """Places called this (a town, a postcode), for the person to pick from. Asked of Open-Meteo's place search."""
        if not isinstance(text, str) or not 2 <= len(text.strip()) <= 80:
            raise HubError("invalid", "type at least two letters of a town")
        url = PLACES_URL + "?" + urllib.parse.urlencode({"name": text.strip(), "count": "6", "language": "en", "format": "json"})
        try:
            raw = json.loads(self._fetch(url, 200_000).decode("utf-8", "replace"))
        except SourceError as e:
            raise HubError("unreachable", f"The place search could not be used: {e}.") from None
        except ValueError:
            raise HubError("unreachable", "The place search gave an answer that could not be read.") from None
        found = []
        for item in raw.get("results") if isinstance(raw, dict) and isinstance(raw.get("results"), list) else []:
            if not isinstance(item, dict) or _num(item.get("latitude")) is None or _num(item.get("longitude")) is None or not isinstance(item.get("name"), str):
                continue
            where = ", ".join(str(item[k])[:60] for k in ("admin1", "country") if isinstance(item.get(k), str) and item[k])
            found.append({"name": item["name"][:80], "where": where, "latitude": item["latitude"], "longitude": item["longitude"]})
        return found[:6]

    def add_calendar(self, name: Any, url: Any) -> dict[str, Any]:
        address, problem = calendar_address(url, self.feeds.url_problem)
        if problem or address is None:
            raise HubError("invalid", problem or "a calendar address is needed")
        if not isinstance(name, str) or not name.strip() or len(name) > 60:
            raise HubError("invalid", "give the calendar a name (up to 60 letters)")
        with self.lock:
            if len(self.calendars) >= MAX_CALENDARS:
                raise HubError("invalid", f"up to {MAX_CALENDARS} calendars: remove one first")
            taken = {c["id"] for c in self.calendars}
            base = _SLUG.sub("_", name.strip().lower()).strip("_")[:40] or "calendar"
            ident = base if base not in taken else next(f"{base}_{n}" for n in range(2, 99) if f"{base}_{n}" not in taken)
            self.calendars.append({"id": ident, "name": name.strip(), "url": address})
            self._save()
        self.tick()
        return {"id": ident, "entity_id": "calendar." + ident}

    def remove_calendar(self, ident: Any) -> None:
        with self.lock:
            if not any(c["id"] == ident for c in self.calendars):
                raise HubError("not_found", "There is no such calendar")
            self.calendars = [c for c in self.calendars if c["id"] != ident]
            self._events.pop(ident, None)
            self._save()
            self.hub.remove_state("calendar." + ident)

    def add_news(self, name: Any, url: Any) -> dict[str, Any]:
        """A feed for the News headlines widget. It shows as event.<id>, carrying its newest story the way Home Assistant's
        Feedreader does (the widget keeps its own pile of them)."""
        problem = self.feeds.url_problem(url)
        if problem:
            raise HubError("invalid", problem)
        if not isinstance(name, str) or not name.strip() or len(name) > 60:
            raise HubError("invalid", "give the feed a name (up to 60 letters)")
        with self.lock:
            if len(self.news) >= MAX_NEWS:
                raise HubError("invalid", f"up to {MAX_NEWS} news feeds: remove one first")
            taken = {n["id"] for n in self.news}
            base = _SLUG.sub("_", name.strip().lower()).strip("_")[:40] or "news"
            ident = base if base not in taken else next(f"{base}_{n}" for n in range(2, 99) if f"{base}_{n}" not in taken)
            self.news.append({"id": ident, "name": name.strip(), "url": url.strip()})
            self._save()
        self.tick()
        return {"id": ident, "entity_id": "event." + ident}

    def remove_news(self, ident: Any) -> None:
        with self.lock:
            if not any(n["id"] == ident for n in self.news):
                raise HubError("not_found", "There is no such news feed")
            self.news = [n for n in self.news if n["id"] != ident]
            self._news_tried.pop(ident, None)
            self._save()
            self.hub.remove_state("event." + ident)

    def _show_news(self, feed: dict[str, str], got: dict[str, Any]) -> None:
        story = next((i for i in got.get("items") or [] if i.get("title") and i.get("link")), None)
        attrs: dict[str, Any] = {"friendly_name": feed["name"], "event_types": ["feedreader"]}
        if story is None:
            self.hub.set_state("event." + feed["id"], "unavailable" if got.get("problem") else "unknown", attrs)
            return
        when = story.get("time") or got.get("fetched") or self.clock()
        self.hub.set_state("event." + feed["id"], dt.datetime.fromtimestamp(when, dt.timezone.utc).isoformat(timespec="milliseconds"),
                           {**attrs, "event_type": "feedreader", "title": story["title"], "link": story["link"], "description": story.get("summary") or ""})

    # ------------------------------------------------------------------ reading, in the background

    def _due(self, now: float) -> bool:
        if self.place and now - self._weather_tried >= (REFRESH_S if self._weather_problem is None else RETRY_S):
            return True
        for c in self.calendars:
            copy = self._events.get(c["id"])
            if copy is None or now - copy["tried"] >= (REFRESH_S if copy.get("problem") is None else RETRY_S):
                return True
        return any(now - self._news_tried.get(n["id"], float("-inf")) >= REFRESH_S for n in self.news)

    def tick(self) -> None:
        """About once a second. Starts a read when one is due (never two at once) and keeps the calendars' on/off state right."""
        now = self.clock()
        with self.lock:
            if self._due(now) and (self._worker is None or not self._worker.is_alive()):
                self._worker = threading.Thread(target=self.refresh, name="hub-sources", daemon=True)
                self._worker.start()
        minute = int(now // 60)
        if minute != self._shown_minute:
            self._shown_minute = minute
            self._show_calendars()
            self._show_weather()

    def refresh(self) -> None:
        """Read everything that is due, now. Never raises."""
        now = self.clock()
        with self.lock:
            place = dict(self.place) if self.place and now - self._weather_tried >= (REFRESH_S if self._weather_problem is None else RETRY_S) else None
            calendars = [dict(c) for c in self.calendars
                         if (copy := self._events.get(c["id"])) is None or now - copy["tried"] >= (REFRESH_S if copy.get("problem") is None else RETRY_S)]
        if place:
            shaped, problem = None, None
            try:
                shaped = shape_weather(json.loads(self._fetch(weather_address(place), 2_000_000).decode("utf-8", "replace")), place)
            except SourceError as e:
                problem = f"The weather could not be read: {e}."
            except Exception:              # noqa: BLE001 - never into the agent's clock
                problem = "The weather could not be read: the answer made no sense."
            with self.lock:
                if self.place == place:                    # not changed while this read ran
                    self._weather_tried, self._weather_problem = now, problem
                    if shaped is not None:
                        self._weather, self._weather_at = shaped, now
            self._show_weather()
        for c in calendars:
            events, problem = None, None
            try:
                events = hub_ics.parse(self._fetch(c["url"], hub_ics.MAX_BYTES), self._zone())
            except (SourceError, hub_ics.CalendarError) as e:
                problem = f"This calendar could not be read: {e}."
            except Exception:              # noqa: BLE001
                problem = "This calendar could not be read: the file made no sense."
            with self.lock:
                if any(x["id"] == c["id"] and x["url"] == c["url"] for x in self.calendars):
                    copy = self._events.setdefault(c["id"], {"events": []})
                    copy["tried"], copy["problem"] = now, problem
                    if events is not None:
                        copy["events"], copy["at"] = events, now
        self._show_calendars()
        with self.lock:
            news = [dict(n) for n in self.news if now - self._news_tried.get(n["id"], float("-inf")) >= REFRESH_S]
        for n in news:
            got = self.feed(n["url"], 15)
            with self.lock:
                if not any(x["id"] == n["id"] and x["url"] == n["url"] for x in self.news):
                    continue
                self._news_tried[n["id"]] = now
            self._show_news(n, got)

    # ------------------------------------------------------------------ what the widgets read

    def _show_weather(self) -> None:
        with self.lock:
            if not self.place:
                return
            name = {"friendly_name": self.place["name"]}
            if self._weather is None or self.clock() - self._weather_at > STALE_S:
                self.hub.set_state(WEATHER_ID, "unavailable", name)
            else:
                self.hub.set_state(WEATHER_ID, self._weather["state"], {**self._weather["attributes"], **name})

    def _show_calendars(self) -> None:
        zone = self._zone()
        now = dt.datetime.fromtimestamp(self.clock(), zone)
        with self.lock:
            for c in self.calendars:
                copy = self._events.get(c["id"])
                attrs: dict[str, Any] = {"friendly_name": c["name"]}
                if copy is None or "at" not in copy or self.clock() - copy["at"] > STALE_S:
                    self.hub.set_state("calendar." + c["id"], "unavailable", attrs)
                    continue
                coming = hub_ics.between(copy["events"], now, now + dt.timedelta(days=30), zone)
                state = "off"
                if coming:
                    first = coming[0]
                    all_day = "date" in first["start"]

                    def stamp(value: dict[str, str]) -> str:
                        return value["date"] + " 00:00:00" if "date" in value else dt.datetime.fromisoformat(value["dateTime"]).strftime("%Y-%m-%d %H:%M:%S")
                    attrs.update(message=first["summary"], all_day=all_day, start_time=stamp(first["start"]), end_time=stamp(first["end"]),
                                 location=first["location"] or "", description=first["description"] or "")
                    began = dt.datetime.fromisoformat(first["start"]["date"] + "T00:00:00").replace(tzinfo=zone) if all_day else dt.datetime.fromisoformat(first["start"]["dateTime"])
                    state = "on" if began <= now else "off"
                self.hub.set_state("calendar." + c["id"], state, attrs)

    def forecast(self, entity_id: Any, kind: Any) -> list[dict[str, Any]] | None:
        """A forecast list for the weather entity (empty for a kind it has none of), or None when there is no such entity."""
        if kind not in FORECAST_FEATURES:
            raise HubError("invalid_format", "type must be daily, hourly or twice_daily")
        with self.lock:
            if entity_id != WEATHER_ID or not self.place:
                return None
            if self._weather is None or kind == "twice_daily":
                return []
            return list(self._weather[kind])

    def events(self, entity_id: Any, start: Any, end: Any) -> list[dict[str, Any]] | None:
        """A calendar's events between two ISO moments, as Home Assistant's /api/calendars answers; None for no such calendar."""
        try:
            a, b = dt.datetime.fromisoformat(str(start).replace("Z", "+00:00")), dt.datetime.fromisoformat(str(end).replace("Z", "+00:00"))
        except ValueError:
            raise HubError("invalid_format", "start and end must be times") from None
        zone = self._zone()
        a, b = (x if x.tzinfo else x.replace(tzinfo=zone) for x in (a, b))
        if b <= a or b - a > dt.timedelta(days=400):
            raise HubError("invalid_format", "end must be after start, and within 400 days of it")
        with self.lock:
            ident = entity_id[len("calendar."):] if isinstance(entity_id, str) and entity_id.startswith("calendar.") else None
            if ident is None or not any(c["id"] == ident for c in self.calendars):
                return None
            copy = self._events.get(ident)
            return hub_ics.between(copy["events"], a, b, zone) if copy else []

    def feed(self, url: Any, refresh_minutes: Any = None) -> dict[str, Any]:
        """A news feed's stories, read now only when the copy is old (the same answer as the integration's feed cache). Never raises."""
        problem = self.feeds.url_problem(url)
        if problem:
            return {"items": [], "hash": "", "problem": problem}
        url = url.strip()
        try:
            minutes = min(max(int(refresh_minutes), 10), 1440)
        except (TypeError, ValueError):
            minutes = 30
        now = self.clock()
        with self.lock:
            copy = self._feed_copies.get(url)
            fresh = copy is not None and now - copy["tried"] < minutes * 60
        if not fresh:
            result = dict(copy) if copy else {"title": "", "items": [], "hash": "", "fetched": None}
            result["tried"] = now
            try:
                parsed = self.feeds.parse(self._fetch(url, self.feeds.MAX_BYTES))
                result.update(title=parsed["title"], items=parsed["items"], hash=self.feeds.fingerprint(parsed["items"]), fetched=int(now), problem=None)
            except self.feeds.FeedError as e:
                result["problem"] = str(e)
            except SourceError as e:
                result["problem"] = f"the feed could not be read: {e}"
            except Exception:              # noqa: BLE001
                result["problem"] = "something unexpected went wrong reading the feed"
            with self.lock:
                self._feed_copies[url] = copy = result
                if len(self._feed_copies) > MAX_FEEDS:
                    self._feed_copies.pop(min(self._feed_copies, key=lambda u: self._feed_copies[u].get("used", 0)), None)
        copy["used"] = now
        return {"title": copy["title"], "items": copy["items"], "hash": copy["hash"], "fetched": copy["fetched"], "problem": copy.get("problem")}

