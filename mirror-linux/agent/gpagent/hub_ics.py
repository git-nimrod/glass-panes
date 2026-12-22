"""Reading a calendar file (iCalendar, .ics): the events between two moments, repeats included. No network, no clock of its own.

For a mirror that runs without Home Assistant (hub_sources.py): a calendar is a link to an .ics file, the kind Google Calendar,
iCloud, Outlook and Nextcloud all give out. Only what a wall display shows is read: when, the title, where, the note.

Repeats (RRULE) that are understood: every day, week, month or year, every N of them, a number of times or until a date, on
chosen weekdays, on a day of the month, on "the second Tuesday" or "the last Friday". Left-out dates (EXDATE) and single
changed or cancelled instances (RECURRENCE-ID) are honoured. A repeat rule with a part this file does not know (BYSETPOS,
BYWEEKNO, BYYEARDAY, hourly and faster) shows only its first date rather than wrong ones.
"""
from __future__ import annotations

import calendar
import datetime as dt
import re
from typing import Any

MAX_BYTES = 5 * 1024 * 1024
MAX_EVENTS = 5000                  # events read from one file
MAX_STEPS = 20000                  # repeats walked for one event (a daily event since 1990 is about 13000)
MAX_OUT = 500                      # events answered for one question
_DAYS = {"MO": 0, "TU": 1, "WE": 2, "TH": 3, "FR": 4, "SA": 5, "SU": 6}
_BYDAY = re.compile(r"^([+-]?\d{1,2})?(MO|TU|WE|TH|FR|SA|SU)$")
_DURATION = re.compile(r"^([+-])?P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$")
_KNOWN_RULE_PARTS = {"FREQ", "INTERVAL", "COUNT", "UNTIL", "BYDAY", "BYMONTHDAY", "BYMONTH", "WKST"}


class CalendarError(Exception):
    """A file that is not a calendar, with a plain reason (never the file's own text)."""


def _zone(name: str | None, fallback: dt.tzinfo) -> dt.tzinfo:
    if not name:
        return fallback
    try:
        from zoneinfo import ZoneInfo
        return ZoneInfo(name)
    except Exception:                # noqa: BLE001 - an unknown or made-up zone name (Outlook's "Customized Time Zone")
        return fallback


def _unfold(text: str) -> list[str]:
    lines: list[str] = []
    for raw in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        if raw[:1] in (" ", "\t") and lines:
            lines[-1] += raw[1:]
        elif raw:
            lines.append(raw)
    return lines


def _split(line: str) -> tuple[str, dict[str, str], str]:
    """'DTSTART;TZID=Europe/Paris:20260101T090000' -> ('DTSTART', {'TZID': 'Europe/Paris'}, '20260101T090000')."""
    head, quoted, at = "", False, -1
    for i, c in enumerate(line):
        if c == '"':
            quoted = not quoted
        elif c == ":" and not quoted:
            at = i
            break
    if at < 0:
        return "", {}, ""
    head, value = line[:at], line[at + 1:]
    parts = head.split(";")
    params = {}
    for p in parts[1:]:
        k, _, v = p.partition("=")
        params[k.upper()] = v.strip('"')
    return parts[0].upper(), params, value


def _text(value: str, limit: int) -> str:
    out = value.replace("\\n", "\n").replace("\\N", "\n").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\")
    return "".join(c for c in out if c == "\n" or c >= " ")[:limit].strip()


def _when(value: str, params: dict[str, str], local: dt.tzinfo) -> dt.date | dt.datetime | None:
    """A DATE or DATE-TIME value. An all-day value comes back as a date; a time comes back with its zone."""
    value = value.strip()
    try:
        if len(value) == 8 and value.isdigit():
            return dt.date(int(value[:4]), int(value[4:6]), int(value[6:8]))
        utc = value.endswith("Z")
        core = value[:-1] if utc else value
        if len(core) != 15 or core[8] != "T":
            return None
        moment = dt.datetime(int(core[:4]), int(core[4:6]), int(core[6:8]), int(core[9:11]), int(core[11:13]), int(core[13:15]))
    except ValueError:
        return None
    return moment.replace(tzinfo=dt.timezone.utc if utc else _zone(params.get("TZID"), local))


def _duration(value: str) -> dt.timedelta | None:
    m = _DURATION.match(value.strip())
    if not m:
        return None
    sign, w, d, h, mi, s = m.groups()
    total = dt.timedelta(weeks=int(w or 0), days=int(d or 0), hours=int(h or 0), minutes=int(mi or 0), seconds=int(s or 0))
    return -total if sign == "-" else total


def parse(body: bytes, local: dt.tzinfo) -> list[dict[str, Any]]:
    """The events of one file. `local` is the zone used for times that name none. Raises CalendarError when it is no calendar."""
    if len(body) > MAX_BYTES:
        raise CalendarError("the calendar file is too big")
    text = body.decode("utf-8", "replace")
    if "BEGIN:VCALENDAR" not in text[:2000].upper():
        raise CalendarError("that address did not give a calendar file")
    events: list[dict[str, Any]] = []
    now: dict[str, Any] | None = None
    depth = 0
    for line in _unfold(text):
        name, params, value = _split(line)
        if name == "BEGIN":
            if value.upper() == "VEVENT" and now is None:
                now = {"exdates": [], "depth": depth}
            depth += 1
            continue
        if name == "END":
            depth -= 1
            if value.upper() == "VEVENT" and now is not None and depth == now["depth"]:
                if "start" in now and len(events) < MAX_EVENTS:
                    events.append(now)
                now = None
            continue
        if now is None or depth != now["depth"] + 1:          # inside an alarm, or outside any event
            continue
        if name == "SUMMARY":
            now["summary"] = _text(value, 300)
        elif name == "LOCATION":
            now["location"] = _text(value, 300)
        elif name == "DESCRIPTION":
            now["description"] = _text(value, 1000)
        elif name == "UID":
            now["uid"] = value.strip()[:300]
        elif name == "STATUS":
            now["cancelled"] = value.strip().upper() == "CANCELLED"
        elif name == "DTSTART":
            start = _when(value, params, local)
            if start is not None:
                now["start"] = start
        elif name == "DTEND":
            end = _when(value, params, local)
            if end is not None:
                now["end"] = end
        elif name == "DURATION":
            now["duration"] = _duration(value)
        elif name == "RRULE":
            now["rrule"] = {k.upper(): v for k, _, v in (p.partition("=") for p in value.strip().split(";")) if k}
        elif name == "EXDATE":
            for one in value.split(","):
                gone = _when(one, params, local)
                if gone is not None:
                    now["exdates"].append(gone)
        elif name == "RECURRENCE-ID":
            now["instance_of"] = _when(value, params, local)
    return events


def _length(event: dict[str, Any]) -> dt.timedelta:
    start, end = event["start"], event.get("end")
    all_day = not isinstance(start, dt.datetime)
    if end is not None and isinstance(end, dt.datetime) == isinstance(start, dt.datetime):
        length = (end - start) if all_day else (end.astimezone(dt.timezone.utc) - start.astimezone(dt.timezone.utc))
        if length > dt.timedelta(0):
            return length
    if isinstance(event.get("duration"), dt.timedelta) and event["duration"] > dt.timedelta(0):
        return event["duration"]
    return dt.timedelta(days=1) if all_day else dt.timedelta(0)


def _key(value: dt.date | dt.datetime) -> tuple[Any, ...]:
    """One moment, comparable whatever zone it was written in (an all-day date compares as itself)."""
    if isinstance(value, dt.datetime):
        return ("t", value.astimezone(dt.timezone.utc).replace(tzinfo=None))
    return ("d", value)


def _month_days(year: int, month: int, rule: dict[str, Any]) -> list[int]:
    """The days of one month a monthly or yearly rule falls on, sorted. Empty when the rule names none in this month."""
    last = calendar.monthrange(year, month)[1]
    days: set[int] = set()
    for n in rule["monthdays"]:
        day = n if n > 0 else last + 1 + n
        if 1 <= day <= last:
            days.add(day)
    for nth, weekday in rule["weekdays"]:
        matching = [d for d in range(1, last + 1) if dt.date(year, month, d).weekday() == weekday]
        if nth == 0:
            days.update(matching)
        elif 1 <= abs(nth) <= len(matching):
            days.add(matching[nth - 1] if nth > 0 else matching[nth])
    return sorted(days)


def _rule(raw: dict[str, str], start: dt.date | dt.datetime, local: dt.tzinfo) -> dict[str, Any] | None:
    """A repeat rule made ready to walk, or None for one this file does not understand."""
    if set(raw) - _KNOWN_RULE_PARTS or raw.get("FREQ") not in ("DAILY", "WEEKLY", "MONTHLY", "YEARLY"):
        return None
    try:
        rule: dict[str, Any] = {"freq": raw["FREQ"], "interval": max(1, int(raw.get("INTERVAL", "1"))),
                                "count": int(raw["COUNT"]) if "COUNT" in raw else None, "until": None, "weekdays": [], "monthdays": [], "months": []}
        if "UNTIL" in raw:
            until = _when(raw["UNTIL"], {}, local)
            if until is None:
                return None
            if isinstance(start, dt.datetime) and not isinstance(until, dt.datetime):         # a date for a timed event: through that day
                until = dt.datetime.combine(until, dt.time(23, 59, 59), tzinfo=start.tzinfo)
            elif not isinstance(start, dt.datetime) and isinstance(until, dt.datetime):
                until = until.date()
            rule["until"] = until
        for part in filter(None, raw.get("BYDAY", "").split(",")):
            m = _BYDAY.match(part.strip().upper())
            if not m:
                return None
            rule["weekdays"].append((int(m.group(1) or 0), _DAYS[m.group(2)]))
        rule["monthdays"] = [int(x) for x in filter(None, raw.get("BYMONTHDAY", "").split(","))]
        rule["months"] = [int(x) for x in filter(None, raw.get("BYMONTH", "").split(","))]
    except ValueError:
        return None
    if any(not 1 <= m <= 12 for m in rule["months"]) or any(not -31 <= d <= 31 or d == 0 for d in rule["monthdays"]):
        return None
    if rule["freq"] in ("DAILY", "WEEKLY") and (rule["monthdays"] or any(n for n, _ in rule["weekdays"])):
        return None                                           # "the second Tuesday" only means something by the month or year
    return rule


def _dates(rule: dict[str, Any], first: dt.date):
    """Every date the rule falls on, from the first one, in order, for ever (the caller stops)."""
    interval = rule["interval"]
    if rule["freq"] == "DAILY":
        day = first
        wanted = {w for _, w in rule["weekdays"]}
        while True:
            if (not wanted or day.weekday() in wanted) and (not rule["months"] or day.month in rule["months"]):
                yield day
            day += dt.timedelta(days=interval)
    elif rule["freq"] == "WEEKLY":
        wanted = sorted({w for _, w in rule["weekdays"]}) or [first.weekday()]
        week = first - dt.timedelta(days=first.weekday())
        while True:
            for w in wanted:
                day = week + dt.timedelta(days=w)
                if day >= first and (not rule["months"] or day.month in rule["months"]):
                    yield day
            week += dt.timedelta(weeks=interval)
    else:
        yearly = rule["freq"] == "YEARLY"
        plain = not rule["monthdays"] and not rule["weekdays"]
        year, month = first.year, first.month
        while True:
            months = (rule["months"] or [first.month]) if yearly else [month]
            for m in sorted(months):
                if not yearly and rule["months"] and m not in rule["months"]:
                    continue
                if plain:
                    days = [first.day] if first.day <= calendar.monthrange(year, m)[1] else []     # the 31st skips short months
                else:
                    days = _month_days(year, m, rule)
                for d in days:
                    day = dt.date(year, m, d)
                    if day >= first:
                        yield day
            if yearly:
                year += interval
            else:
                month += interval
                year, month = year + (month - 1) // 12, (month - 1) % 12 + 1
            if year > 9000:
                return


def _starts(event: dict[str, Any], until: dt.datetime, local: dt.tzinfo):
    """Each start of one event, repeats included, in order, stopping once past `until`."""
    start = event["start"]
    yield start
    rule = _rule(event["rrule"], start, local) if event.get("rrule") else None
    if rule is None:
        return
    timed = isinstance(start, dt.datetime)
    count, steps = 1, 0
    for day in _dates(rule, start.date() if timed else start):
        steps += 1
        if steps > MAX_STEPS:
            return
        if timed:
            moment: dt.date | dt.datetime = dt.datetime.combine(day, start.timetz())     # the same wall-clock time in the event's own zone
        else:
            moment = day
        if _key(moment) <= _key(start):
            continue                                                                   # the first date was given already
        if rule["until"] is not None and _key(moment) > _key(rule["until"]):
            return
        if rule["count"] is not None and count >= rule["count"]:
            return
        count += 1
        if (moment if timed else dt.datetime.combine(day, dt.time(0), tzinfo=local)) > until:
            return
        yield moment


def between(events: list[dict[str, Any]], start: dt.datetime, end: dt.datetime, local: dt.tzinfo) -> list[dict[str, Any]]:
    """The events that touch [start, end), as Home Assistant's calendar answer gives them, sorted by start.

    A timed event's start and end are {"dateTime": ISO with offset}; an all-day one's are {"date": "YYYY-MM-DD"} (end exclusive)."""
    changed: dict[tuple[str, tuple[Any, ...]], bool] = {}
    for e in events:
        if e.get("instance_of") is not None and e.get("uid"):
            changed[(e["uid"], _key(e["instance_of"]))] = True
    found: list[tuple[dt.datetime, dict[str, Any]]] = []
    for e in events:
        length = _length(e)
        gone = {_key(x) for x in e["exdates"]}
        single = e.get("instance_of") is not None
        for begin in ([e["start"]] if single else _starts(e, end, local)):
            if _key(begin) in gone or (not single and e.get("uid") and (e["uid"], _key(begin)) in changed):
                continue
            if e.get("cancelled"):
                continue
            if isinstance(begin, dt.datetime):
                finish = (begin.astimezone(dt.timezone.utc) + length).astimezone(begin.tzinfo)     # real time, across a clock change too
                b, f = begin, finish
                shape = lambda v: {"dateTime": v.astimezone(local).isoformat()}          # noqa: E731
            else:
                finish = begin + length
                b, f = dt.datetime.combine(begin, dt.time(0), tzinfo=local), dt.datetime.combine(finish, dt.time(0), tzinfo=local)
                shape = lambda v: {"date": v.isoformat()}                                 # noqa: E731
            if b >= end or (f <= start and not (f == b and b >= start)):
                continue
            found.append((b, {"start": shape(begin), "end": shape(finish), "summary": e.get("summary") or "", "description": e.get("description") or None,
                              "location": e.get("location") or None, "uid": e.get("uid"), "recurrence_id": None, "rrule": None}))
    found.sort(key=lambda pair: pair[0])
    return [item for _, item in found[:MAX_OUT]]
