"""Sports scores for a mirror without Home Assistant (hub.py).

With Home Assistant the Sports widget reads Team Tracker sensors. Here the mirror reads the scores itself and shows each
followed team as `sensor.<team>` carrying the same state and attributes, so the widget and the builder work as they are.

The scores come from ESPN's public scoreboard pages (no account, no key). They are not a documented service: ESPN can change
or stop them, and then the sensors say unavailable and the widget shows nothing. Only the league is asked for, never anything
about the person. Nothing is fetched until a team is followed.

How often: every league with a followed team is read every half hour for the days around today, and once a minute (today's
games only) from ten minutes before a followed team's game until it has ended.
"""
from __future__ import annotations

import datetime as dt
import json
import re
import threading
import time
from pathlib import Path
from typing import Any, Callable

from .hub import Hub, HubError, JsonFile
from .hub_sources import SourceError, fetch_url

BASE = "https://site.api.espn.com/apis/site/v2/sports/"
# league id -> (what the person reads, ESPN's path)
LEAGUES: dict[str, tuple[str, str]] = {
    "nfl": ("NFL", "football/nfl"),
    "nba": ("NBA", "basketball/nba"),
    "wnba": ("WNBA", "basketball/wnba"),
    "mlb": ("MLB", "baseball/mlb"),
    "nhl": ("NHL", "hockey/nhl"),
    "mls": ("MLS", "soccer/usa.1"),
    "nwsl": ("NWSL", "soccer/usa.nwsl"),
    "epl": ("Premier League", "soccer/eng.1"),
    "laliga": ("La Liga", "soccer/esp.1"),
    "bundesliga": ("Bundesliga", "soccer/ger.1"),
    "seriea": ("Serie A", "soccer/ita.1"),
    "ligue1": ("Ligue 1", "soccer/fra.1"),
}
MAX_TEAMS = 8
WIDE_S = 30 * 60            # the days around today
LIVE_S = 60                 # today's games, while a followed game is on
RETRY_S = 2 * 60
STALE_S = 3 * 3600
BEFORE_S = 10 * 60
KEEP_FINAL_S = 18 * 3600
MAX_BYTES = 12_000_000
TEAMS_KEPT_S = 24 * 3600
_SLUG = re.compile(r"[^a-z0-9]+")
_STATES = {"pre": "PRE", "in": "IN", "post": "POST"}
Fetch = Callable[[str, int], bytes]


def _when(text: Any) -> float | None:
    """ESPN's time ("2026-12-20T18:00Z") as seconds, or None."""
    if not isinstance(text, str):
        return None
    try:
        value = dt.datetime.fromisoformat(text.replace("Z", "+00:00"))
    except ValueError:
        return None
    return (value if value.tzinfo else value.replace(tzinfo=dt.timezone.utc)).timestamp()


def _colour(value: Any) -> str | None:
    return "#" + value.lower() if isinstance(value, str) and re.fullmatch(r"[0-9a-fA-F]{6}", value) else None


def _text(value: Any, most: int = 120) -> str | None:
    return value.strip()[:most] if isinstance(value, str) and value.strip() else None


def _picture(value: Any) -> str | None:
    return value if isinstance(value, str) and value.startswith("https://") and len(value) < 400 else None


def games(raw: Any, team_id: str) -> list[dict[str, Any]]:
    """Every game of one team in a scoreboard answer, shaped the way the Sports widget reads it, oldest first."""
    found = []
    for event in raw.get("events") if isinstance(raw, dict) and isinstance(raw.get("events"), list) else []:
        try:
            match = event["competitions"][0]
            sides = match["competitors"]
            us = next(s for s in sides if str(s["team"]["id"]) == team_id)
            them = next(s for s in sides if s is not us)
            status = match.get("status") or event.get("status") or {}
            state = _STATES.get(str((status.get("type") or {}).get("state")))
            start = _when(match.get("date") or event.get("date"))
            if state is None or start is None:
                continue
            played = state != "PRE"

            def side(one: dict[str, Any], word: str) -> dict[str, Any]:
                team = one["team"]
                colours = [c for c in (_colour(team.get("color")), _colour(team.get("alternateColor"))) if c]
                return {word + "_name": _text(team.get("displayName")), word + "_abbr": _text(team.get("abbreviation"), 8),
                        word + "_logo": _picture(team.get("logo")), word + "_colors": colours or None,
                        word + "_score": _text(str(one.get("score")), 8) if played and one.get("score") is not None else None,
                        word + "_winner": one.get("winner") if isinstance(one.get("winner"), bool) else None,
                        word + "_homeaway": one.get("homeAway") if one.get("homeAway") in ("home", "away") else None}

            shown = [n for b in match.get("broadcasts") or [] if isinstance(b, dict) for n in b.get("names") or [] if isinstance(n, str)]
            series = match.get("series") if isinstance(match.get("series"), dict) else {}
            found.append({"state": state, "start": start, "attributes": {
                "date": dt.datetime.fromtimestamp(start, dt.timezone.utc).isoformat().replace("+00:00", "Z"),
                **side(us, "team"), **side(them, "opponent"),
                "tv_network": _text("/".join(shown[:3]), 60),
                "clock": _text((status.get("type") or {}).get("shortDetail"), 40),
                "quarter": status.get("period") if played and isinstance(status.get("period"), int) else None,
                "venue": _text((match.get("venue") or {}).get("fullName")),
                "series_summary": _text(series.get("summary")),
                "event_name": _text(event.get("shortName"), 40)}})
        except (KeyError, IndexError, TypeError, StopIteration, AttributeError):
            continue            # one game we can't read never hides the others
    return sorted(found, key=lambda g: g["start"])


def pick(found: list[dict[str, Any]], now: float) -> dict[str, Any] | None:
    """The one game a team's sensor is about: the one being played, else last night's for 18 hours, else the next one."""
    live = [g for g in found if g["state"] == "IN"]
    if live:
        return live[-1]
    done = [g for g in found if g["state"] == "POST"]
    ahead = [g for g in found if g["state"] == "PRE"]
    if done and (now - done[-1]["start"] < KEEP_FINAL_S or not ahead):
        return done[-1]
    return ahead[0] if ahead else None


def team_list(raw: Any) -> list[dict[str, Any]]:
    out = []
    try:
        rows = raw["sports"][0]["leagues"][0]["teams"]
    except (KeyError, IndexError, TypeError):
        return out
    for row in rows if isinstance(rows, list) else []:
        team = row.get("team") if isinstance(row, dict) else None
        if isinstance(team, dict) and team.get("id") is not None and _text(team.get("displayName")):
            out.append({"team_id": str(team["id"])[:12], "name": _text(team["displayName"], 60), "abbr": _text(team.get("abbreviation"), 8) or ""})
    return sorted(out, key=lambda t: t["name"].lower())


class Sports:
    def __init__(self, hub: Hub, folder: Path, fetch: Fetch = fetch_url, clock: Callable[[], float] = time.time):
        self.hub, self._fetch, self.clock = hub, fetch, clock
        self._file = JsonFile(folder / "sports.json")
        self.lock = threading.RLock()
        self.teams: list[dict[str, str]] = []                 # {id, league, team_id, name, abbr}
        self._leagues: dict[str, dict[str, Any]] = {}         # league -> {games: {team_id: [...]}, at, wide, tried, problem}
        self._lists: dict[str, tuple[float, list[dict[str, Any]]]] = {}
        self._worker: threading.Thread | None = None
        stored = self._file.read()
        for item in stored.get("teams") if isinstance(stored, dict) and isinstance(stored.get("teams"), list) else []:
            if (isinstance(item, dict) and all(isinstance(item.get(k), str) and item[k] for k in ("id", "league", "team_id", "name"))
                    and item["league"] in LEAGUES and len(self.teams) < MAX_TEAMS):
                self.teams.append({k: item.get(k) or "" for k in ("id", "league", "team_id", "name", "abbr")})
        for team in self.teams:
            self._show(team)

    # ------------------------------------------------------------------ what the builder asks

    def public(self) -> dict[str, Any]:
        with self.lock:
            teams = []
            for t in self.teams:
                copy = self._leagues.get(t["league"]) or {}
                teams.append({"id": t["id"], "entity_id": "sensor." + t["id"], "name": t["name"], "league": LEAGUES[t["league"]][0],
                              "problem": copy.get("problem")})
            return {"teams": teams, "max_teams": MAX_TEAMS, "leagues": [{"id": k, "name": v[0]} for k, v in LEAGUES.items()],
                    "source": "Scores from ESPN's public scoreboard"}

    def league_teams(self, league: Any) -> list[dict[str, Any]]:
        """The teams of one league, for the person to pick from (read now, kept for a day)."""
        if league not in LEAGUES:
            raise HubError("invalid", "pick a league from the list")
        now = self.clock()
        with self.lock:
            kept = self._lists.get(league)
        if kept and now - kept[0] < TEAMS_KEPT_S:
            return kept[1]
        try:
            found = team_list(json.loads(self._fetch(BASE + LEAGUES[league][1] + "/teams?limit=400", MAX_BYTES).decode("utf-8", "replace")))
        except SourceError as e:
            raise HubError("unreachable", f"The team list could not be read: {e}.") from None
        except ValueError:
            found = []
        if not found:
            raise HubError("unreachable", "The team list could not be read: the answer made no sense.")
        with self.lock:
            self._lists[league] = (now, found)
        return found

    def add_team(self, league: Any, team_id: Any) -> dict[str, Any]:
        chosen = next((t for t in self.league_teams(league) if t["team_id"] == team_id), None)
        if chosen is None:
            raise HubError("invalid", "pick a team from the list")
        with self.lock:
            if any(t["league"] == league and t["team_id"] == team_id for t in self.teams):
                raise HubError("invalid", "that team is already followed")
            if len(self.teams) >= MAX_TEAMS:
                raise HubError("invalid", f"up to {MAX_TEAMS} teams: remove one first")
            taken = {t["id"] for t in self.teams}
            base = _SLUG.sub("_", chosen["name"].lower()).strip("_")[:40] or "team"
            ident = base if base not in taken else next(f"{base}_{n}" for n in range(2, 99) if f"{base}_{n}" not in taken)
            team = {"id": ident, "league": league, "team_id": team_id, "name": chosen["name"], "abbr": chosen["abbr"]}
            self.teams.append(team)
            self._save()
            copy = self._leagues.get(league)
            if copy is not None:
                copy["wide"] = float("-inf")              # this team's games were not kept: read the league again
        self._show(team)
        self.tick()
        return {"id": ident, "entity_id": "sensor." + ident}

    def remove_team(self, ident: Any) -> None:
        with self.lock:
            if not any(t["id"] == ident for t in self.teams):
                raise HubError("not_found", "There is no such team")
            self.teams = [t for t in self.teams if t["id"] != ident]
            self._save()
            for league in [k for k in self._leagues if not any(t["league"] == k for t in self.teams)]:
                del self._leagues[league]
            self.hub.remove_state("sensor." + ident)

    def _save(self) -> None:
        self._file.write({"schema_version": 1, "teams": self.teams})

    # ------------------------------------------------------------------ reading, in the background

    def _game_on(self, league: str, now: float) -> bool:
        copy = self._leagues.get(league) or {}
        for found in (copy.get("games") or {}).values():
            for g in found:
                if g["state"] == "IN" or (g["state"] == "PRE" and g["start"] - BEFORE_S <= now < g["start"] + 6 * 3600):
                    return True
        return False

    def _due(self, league: str, now: float) -> str | None:
        """"wide" (the days around today), "today", or None."""
        copy = self._leagues.get(league)
        if copy is None:
            return "wide"
        if copy.get("problem") is not None and now - copy["tried"] < RETRY_S:
            return None
        if now - copy.get("wide", float("-inf")) >= WIDE_S:
            return "wide"
        if self._game_on(league, now) and now - copy["tried"] >= LIVE_S:
            return "today"
        return "wide" if copy.get("problem") is not None else None

    def tick(self) -> None:
        """About once a second. Starts a read when one is due, never two at once."""
        now = self.clock()
        with self.lock:
            if self._worker is not None and self._worker.is_alive():
                return
            if any(self._due(league, now) for league in {t["league"] for t in self.teams}):
                self._worker = threading.Thread(target=self.refresh, name="hub-sports", daemon=True)
                self._worker.start()

    def refresh(self) -> None:
        """Read every league that is due, now. Never raises."""
        now = self.clock()
        with self.lock:
            due = {league: kind for league in {t["league"] for t in self.teams} if (kind := self._due(league, now))}
        for league, kind in due.items():
            address = BASE + LEAGUES[league][1] + "/scoreboard"
            if kind == "wide":
                day = dt.datetime.fromtimestamp(now, dt.timezone.utc)
                address += "?limit=400&dates=" + (day - dt.timedelta(days=2)).strftime("%Y%m%d") + "-" + (day + dt.timedelta(days=8)).strftime("%Y%m%d")
            raw, problem = None, None
            try:
                raw = json.loads(self._fetch(address, MAX_BYTES).decode("utf-8", "replace"))
                if not isinstance(raw, dict) or not isinstance(raw.get("events"), list):
                    raw, problem = None, "The scores could not be read: the answer made no sense."
            except SourceError as e:
                problem = f"The scores could not be read: {e}."
            except Exception:              # noqa: BLE001 - never into the agent's clock
                problem = "The scores could not be read: the answer made no sense."
            with self.lock:
                teams = [t for t in self.teams if t["league"] == league]
                if not teams:
                    continue
                copy = self._leagues.setdefault(league, {"games": {}, "at": 0.0, "wide": float("-inf")})
                copy["tried"], copy["problem"] = now, problem
                if raw is not None:
                    copy["at"] = now
                    for t in teams:
                        fresh = games(raw, t["team_id"])
                        if kind == "wide":
                            copy["games"][t["team_id"]] = fresh
                        else:                       # today's games replace the copies of the same games, the rest stay
                            starts = {g["start"] for g in fresh}
                            kept = [g for g in copy["games"].get(t["team_id"], []) if g["start"] not in starts]
                            copy["games"][t["team_id"]] = sorted(kept + fresh, key=lambda g: g["start"])
                    if kind == "wide":
                        copy["wide"] = now
            for t in teams:
                self._show(t)

    def _show(self, team: dict[str, str]) -> None:
        now = self.clock()
        with self.lock:
            copy = self._leagues.get(team["league"])
            found = list((copy or {}).get("games", {}).get(team["team_id"], []))
            at = (copy or {}).get("at", 0.0)
        base = {"friendly_name": team["name"], "league": LEAGUES[team["league"]][0], "team_name": team["name"], "team_abbr": team["abbr"],
                "icon": "mdi:scoreboard-outline"}
        if copy is None or not at:
            self.hub.set_state("sensor." + team["id"], "unavailable" if copy and copy.get("problem") else "unknown", base)
            return
        if now - at > STALE_S:
            self.hub.set_state("sensor." + team["id"], "unavailable", base)
            return
        game = pick(found, now)
        if game is None:
            self.hub.set_state("sensor." + team["id"], "NOT_FOUND", base)
            return
        self.hub.set_state("sensor." + team["id"], game["state"], {**base, **{k: v for k, v in game["attributes"].items() if v is not None}})
