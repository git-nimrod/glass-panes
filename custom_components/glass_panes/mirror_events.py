"""One waiting call per mirror instead of asking every few seconds (the kiosk's `events` capability: GET /events).

A mirror that lists `events` gets one request that it answers when something changed (someone walked up, the speaker or the Screen
started or stopped, the page or the screen went on or off), or after 25 seconds. Each answer is passed on as a dispatcher signal
with the subjects that changed, and the entities that follow them read the mirror then. While that request keeps being answered
the entities' own timers ask only once a minute; when it stops (an older app, the mirror off) they go back to their usual pace by
themselves. Nothing but the subjects' names comes from the mirror here.
"""
from __future__ import annotations

import asyncio
import time
from collections.abc import Callable
from typing import Any

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect, async_dispatcher_send

from . import mirror
from .const import LOGGER

TOPICS = frozenset({"presence", "audio", "screen", "page", "sign"})
WAIT_S = 25                 # how long the mirror may hold one request (its own limit)
LIVE_FOR_S = 70             # an answer within this long = the waiting call works, so the timers can ask slowly
SLOW_POLL_S = 60            # how often an entity still asks by itself while the waiting call works
RETRY_S = (5, 15, 30, 60)   # waits after a failed call


def signal(display_id: str) -> str:
    return f"glass_panes_mirror_event_{display_id}"


def shape(data: Any) -> tuple[int, frozenset[str]] | None:
    """(seq, changed subjects) from a /events answer, or None when it is not one."""
    if not isinstance(data, dict) or isinstance(data.get("seq"), bool) or not isinstance(data.get("seq"), int) or data["seq"] < 0:
        return None
    changed = data.get("changed")
    return data["seq"], frozenset(t for t in changed if isinstance(t, str) and t in TOPICS) if isinstance(changed, list) else frozenset()


class MirrorEvents:
    def __init__(self, hass: HomeAssistant, target: Callable[[Any], tuple[str | None, str | None, str | None]],
                 clock: Callable[[], float] = time.monotonic, before: Callable[[str], None] | None = None) -> None:
        self.hass = hass
        self._before = before              # called once per change, before anyone hears of it (Manager.forget_status_read)
        self._target = target              # display id -> (problem, endpoint, key), as Manager._mirror_target
        self._clock = clock
        self._tasks: dict[str, asyncio.Task] = {}
        self._live_at: dict[str, float] = {}
        self.retry_s = RETRY_S             # tests shorten these

    @callback
    def note_status(self, display_id: str, status: dict[str, Any] | None) -> None:
        """Called with every /status read: start the waiting call for a mirror that lists `events` (once)."""
        task = self._tasks.get(display_id)
        if task is not None and not task.done():
            return
        if "events" not in (((status or {}).get("kiosk") or {}).get("capabilities") or ()):
            return
        self._tasks[display_id] = self.hass.async_create_background_task(self._run(display_id), f"glass_panes events {display_id}")

    def live(self, display_id: str) -> bool:
        at = self._live_at.get(display_id)
        return at is not None and self._clock() - at < LIVE_FOR_S

    def slow(self, display_id: str, last_read: float | None) -> bool:
        """True when an entity's own timer may skip this turn: the waiting call works and the entity read less than a minute ago."""
        return last_read is not None and self.live(display_id) and self._clock() - last_read < SLOW_POLL_S

    def now(self) -> float:
        return self._clock()

    @callback
    def listen(self, display_id: str, topics: set[str] | frozenset[str], changed: Callable[[], Any]) -> Callable[[], None]:
        """Call `changed()` (it may be a coroutine function) when the mirror says one of `topics` changed."""
        @callback
        def heard(names: frozenset[str]) -> None:
            if names & topics:
                result = changed()
                if asyncio.iscoroutine(result):
                    self.hass.async_create_task(result)
        return async_dispatcher_connect(self.hass, signal(display_id), heard)

    @callback
    def stop(self, display_id: str) -> None:
        task = self._tasks.pop(display_id, None)
        if task is not None:
            task.cancel()
        self._live_at.pop(display_id, None)

    @callback
    def stop_all(self) -> None:
        for display_id in list(self._tasks):
            self.stop(display_id)

    async def _run(self, display_id: str) -> None:
        seq, fails = 0, 0
        while True:
            problem, endpoint, key = self._target(display_id)
            if problem or not endpoint:
                break                                      # the mirror was removed; a new one starts its own with its first status
            started = self._clock()
            try:
                data = await mirror.call(self.hass, endpoint, key, "/events", {"since": seq, "wait": WAIT_S}, timeout=WAIT_S + 10)
            except mirror.MirrorError as err:
                self._live_at.pop(display_id, None)
                if "code 404" in str(err):
                    break                                  # an app rolled back to one without /events: the timers carry on alone
                await asyncio.sleep(self.retry_s[min(fails, len(self.retry_s) - 1)])
                fails += 1
                continue
            except Exception as err:  # noqa: BLE001 - never let the watcher die loudly; the timers still ask
                LOGGER.debug("Waiting on the mirror of display %s failed (%s)", display_id, type(err).__name__)
                self._live_at.pop(display_id, None)
                await asyncio.sleep(self.retry_s[-1])
                continue
            shaped = shape(data)
            if shaped is None:
                break
            fails = 0
            new_seq, changed = shaped
            self._live_at[display_id] = self._clock()
            if changed and seq != 0:                       # the first answer names everything: the entities have just read it all
                if self._before is not None:
                    self._before(display_id)
                async_dispatcher_send(self.hass, signal(display_id), changed)
            if new_seq == seq and self._clock() - started < 1:
                await asyncio.sleep(1)                     # a mirror that answers at once with nothing new must not be asked in a loop
            seq = new_seq
        self._tasks.pop(display_id, None)
        self._live_at.pop(display_id, None)
