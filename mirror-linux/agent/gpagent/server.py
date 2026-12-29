"""The control server on port 8099: the same calls, answers and rules as the Android app's ControlService.kt.

Rules kept from the Android app (who may call is decided in access.py):
- Every call is a GET and answers JSON.
- The Host name must be an IP address or a home-network name (no DNS rebinding). A request with an Origin header must come from the
  player's own site (or this agent's own screens on the mirror). Only the player's site gets `Access-Control-Allow-Origin` (its own).
- A call this mirror does not have (not in /status `capabilities`) answers 404 {"ok":false,"error":"not found"}.
- Not paired yet: other devices may only call /pair, /status and /. With a control key set, calls from other devices need ?key=...,
  compared in constant time (the X-Glass-Panes-Key header from integration 1.4 on; ?key= still accepted); /pair is the exception (its credential is the code on the screen). On the mirror itself only the player's
  own page and a few harmless calls (/alive, /status, /sign, /video/stop, /brightness/N and the agent's own screens) skip the key.
Linux-only additions, answered to the mirror itself only: /start (where Chromium goes: the pairing screen, or the start-up screen),
/setup/state (the pairing screen's poll) and /boot/state (the start-up screen's poll). /boot/tree.png is the start-up screen's tree.
"""
from __future__ import annotations

import hmac
import json
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlsplit

from . import access, events, hub_web, probes, recovery
from .agent import Agent
from .audio import clean_text
from .bootpage import TREE_PNG, boot_page
from .hub_agent import OWN_ORIGIN
from .cast import KINDS as CAST_KINDS, kind_of as cast_kind_of, url_problem as cast_url_problem
from .pairing import LOCKED, OK, payload_problem, pretty
from .system import local_address



class Handler(BaseHTTPRequestHandler):
    agent: Agent                      # set by make_server
    server_version = "glass-panes-agent"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args: Any) -> None:     # no access log: addresses can carry the key
        pass

    # ---- replies ----
    def _send(self, code: int, body: bytes, ctype: str, extra: dict[str, str] | None = None) -> None:
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Cache-Control", "no-store")
        origin = self.headers.get("Origin", "") if self.headers else ""
        if origin and origin == self.agent.page_origin():             # only the paired player's page may read the answer
            self.send_header("Access-Control-Allow-Origin", origin)
            self.send_header("Vary", "Origin")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def _json(self, code: int, data: dict[str, Any]) -> None:
        self._send(code, json.dumps(data, separators=(",", ":")).encode(), "application/json")

    def _err(self, code: int, text: str) -> None:
        self._json(code, {"ok": False, "error": text})

    def _local(self) -> bool:
        return self.client_address[0] in ("127.0.0.1", "::1")

    # ---- the request ----
    def do_GET(self) -> None:  # noqa: N802 - the name http.server expects
        a = self.agent
        target = urlsplit(self.path)
        path = target.path
        args = {k: v[0] for k, v in parse_qs(target.query, keep_blank_values=True).items()}
        local = self._local()
        origin = self.headers.get("Origin", "")
        want_key = a.settings.get("key") or ""
        if hub_web.is_hub_path(path):                 # the mirror without Home Assistant: its own logins, not the control key
            no = access.refuse_hub(host=self.headers.get("Host", ""), origin=origin, local=local)
            return self._err(*no) if no else hub_web.handle(self, "GET", path, args)
        # A mirror without Home Assistant serves its own player, so the page's calls here are same-site and carry no Origin. The
        # browser marks them (Sec-Fetch-Site), and on the mirror itself that mark stands in for the page's Origin.
        if not origin and local and a.page_origin() == OWN_ORIGIN and self.headers.get("Sec-Fetch-Site") == "same-origin":
            origin = OWN_ORIGIN
        no = access.refuse(path, host=self.headers.get("Host", ""), origin=origin, page_origin=a.page_origin(), local=local,
                           want_key=want_key, key=access.given_key(args, self.headers))
        if no:
            return self._err(*no)

        if path in ("/", "/status"):
            return self._json(200, a.status())
        if path == "/alive":
            if not local:
                return self._err(403, "only the page on the mirror")
            a.alive(args.get("pane"), args.get("want"))
            return self._json(200, {"ok": True})
        if path == "/start":
            return self._start(local)
        if path == "/boot/state":
            if not local:
                return self._err(403, "only the mirror itself")
            return self._json(200, a.boot_state())
        if path == "/boot/tree.png":
            return self._send(200, TREE_PNG, "image/png")
        if path == "/boot/screen":
            logo = args.get("logo")
            if logo is not None and logo not in ("0", "1"):
                return self._err(400, "logo must be 0 or 1")
            if logo is not None:
                a.settings.update(boot_logo=logo == "1")
                a.log("settings", "start-up logo " + ("on" if logo == "1" else "off"))
            return self._json(200, a.boot_screen_json())
        if path == "/setup/state":
            if not local:
                return self._err(403, "only the mirror itself")
            return self._json(200, {"ok": True, "paired": not a.pairing_open(), "code": pretty(a.pairing.code),
                                    "address": local_address(), "locked": a.pairing.locked(a.now()),
                                    "hub": a.hub is not None and a.hub_pages() is not None})
        if path == "/pair":
            return self._pair(access.pair_args(args, self.headers))
        if path == "/page/address":
            if "origin" not in args:
                return self._json(200, {"ok": True, "page_address": a.page_address_json()})
            if not want_key or local or origin:              # only Home Assistant, with the key: never a page, never the mirror itself
                return self._err(403, "only Home Assistant may move the page")
            code, body = a.move_page(args["origin"])
            return self._json(code, body)
        if path == "/pair/open":
            if not want_key:
                return self._err(409, "this mirror is not set up yet: it already shows a code")
            if local or origin:
                return self._err(403, "only Home Assistant may ask for a new code")
            a.pair_again()
            return self._json(200, {"ok": True, "note": "the mirror shows a new code in a few seconds"})
        if path == "/reload":
            a.restart_browser("asked for by /reload")
            return self._json(200, {"ok": True})
        if path.startswith("/brightness/"):
            ok, value = a.set_brightness(path[len("/brightness/"):])
            return self._json(200, {"ok": True, "brightness": value}) if ok else self._err(400, str(value))
        if path == "/log":
            return self._log(args)
        if path == "/recovery":
            return self._json(200, a.recovery_json())
        if path == "/recovery/tune":
            return self._tune(args)
        caps = a.capabilities()
        if path == "/screen/capture" and "screen_capture" in caps:      # before /screen*, which would answer it 404
            if local or origin:
                return self._err(403, "only Home Assistant may ask for a picture of the screen")
            return self._capture(args)
        if path.startswith("/screen") and "screen" in caps:
            return self._screen(path)
        if path == "/presence/external" and "presence_external" in caps:
            on = args.get("on")
            if on not in ("0", "1"):
                return self._err(400, "on must be 0 or 1")
            a.presence.set_external(on == "1")
            return self._json(200, {"ok": True, "external": a.presence.external_on()})
        if path.startswith("/presence") and "presence" in caps:
            return self._presence(path, args)
        if path == "/button" and "button" in caps:
            why = a.button.set({k: v for k, v in args.items() if k != "key"})
            return self._err(400, why) if why else self._json(200, {"ok": True, "button": a.button.json()})
        if path == "/gesture" and "swipes" in caps:
            return self._json(200, a.gestures.json())
        if path == "/gesture/tune" and "gesture_tuning" in caps:
            return self._gesture_tune(args)
        if path == "/gesture/swipes" and "swipes" in caps:
            return self._swipes(args)
        if path == "/gesture/setup" and "gesture_setup" in caps:
            return self._gesture_setup(args)
        if path.startswith("/rotation/") and "rotation" in caps:
            value = path[len("/rotation/"):]
            ok, why = a.set_rotation(value)
            return self._json(200, {"ok": True, "orientation": value}) if ok else self._err(400, why)
        if path.startswith("/audio") and "audio" in caps:
            return self._audio(path, args)
        if path in ("/music", "/music/on", "/music/off") and "music_player" in caps:
            if path != "/music":
                a.music.set(path == "/music/on", args.get("name"))
            return self._json(200, {"ok": True, "music": a.music.json()})
        if path.startswith("/cast") and "cast" in caps:
            return self._cast(path, args)
        if path == "/mic/test" and "mic_test" in caps:
            seconds = _int(args.get("seconds", "3"))
            return self._result(probes.mic_test(seconds if seconds is not None else -1))
        if path.startswith("/video/") and "video" in caps:
            if path == "/video/start":
                problem = a.video.start(args.get("url", ""))
                return self._err(400, problem) if problem else self._json(200, {"ok": True})
            if path == "/video/stop":
                a.video.stop()
                return self._json(200, {"ok": True})
        if path == "/light" and "pane_fade" in caps:
            try:
                wait = float(args.get("wait") or 0)
                dark = None if "dark" not in args else args["dark"] == "1"
                lit = int(args["lit"]) if "lit" in args else None
            except ValueError:
                return self._err(400, "wait is seconds, dark 0 or 1, lit a number")
            return self._json(200, a.light_json(wait if wait == wait else 0, dark, lit))
        if path == "/events":                     # answers when something changed, so nobody has to ask every few seconds (events.py)
            since = _int(args.get("since", "0"))
            if since is None or since < 0:
                return self._err(400, "since must be a number, 0 or more")
            return self._json(200, a.events.wait(since, events.wait_seconds(args.get("wait"))))
        if path == "/sign":                       # the mic sign, the swipe arrow and gesture setup's words (Linux kiosks only)
            # ?since=N&wait=S (the kiosk 0.1.7): answer once /events' "sign" number is past N, so the page asks about twice a minute
            # instead of every second. An older page sends neither and gets its answer at once.
            since = _int(args.get("since", "")) if "since" in args else None
            seq = a.events.wait_topic("sign", since if since is not None and since >= 0 else None, events.wait_seconds(args.get("wait")))
            return self._json(200, {"ok": True, "sign": a.esp.sign(), "swipes": a.gestures.swipes, "last": a.gestures.last,
                                    "setup": a.gestures.setup.screen(), "code": a.hub_code_on_screen(), "seq": seq})
        if path == "/esphome" and "esphome" in caps:
            return self._json(200, {"ok": True, "esphome": a.esp.json()})
        if path.startswith("/esphome/") and "esphome" in caps:
            return self._esphome(path[len("/esphome/"):].split("/"), caps)
        if path == "/voice/test" and "voice" in caps:
            why = a.esp.turn.start("test")
            return self._err(400, why) if why else self._json(200, {"ok": True, "note": "speak now; check /esphome for the result"})
        if path == "/voice/timer/stop" and "voice" in caps:
            return self._json(200, {"ok": True, "was_ringing": a.esp.timers.dismiss("control server")})
        if path == "/wake/selftest" and "wake_word" in caps:
            return self._json(200, a.esp.wake_selftest())
        if path == "/update" and "app_update" in caps:
            return self._json(200, a.updater.json())
        if path == "/update/rollback" and "app_update" in caps:
            why = a.updater.rollback("asked for by Home Assistant")
            if why:
                return self._err(409, why)
            self._json(200, {"ok": True, "note": "going back; the kiosk restarts"})
            a.restart_everything()
            return None
        if path == "/bluetooth/test" and "bluetooth_test" in caps:
            seconds = _int(args.get("seconds", "5"))
            return self._result(probes.bluetooth_test(seconds if seconds is not None else -1))
        return self._err(404, "not found")

    def _esphome(self, parts: list[str], caps: list[str]) -> None:
        a = self.agent
        need = {"bt": "bluetooth_proxy", "voice": "voice", "wake": "wake_word", "lock": "esphome", "chime": "wake_chime"}
        if parts == ["key", "forget"]:
            a.esp.forget_key()
            return self._json(200, {"ok": True, "esphome": a.esp.json()})
        if len(parts) == 2 and parts[0] in need and parts[1] in ("on", "off"):
            if need[parts[0]] not in caps:
                return self._err(404, "not found")
            a.esp.set(parts[0], parts[1] == "on")
            return self._json(200, {"ok": True, "esphome": a.esp.json()})
        return self._err(400, "use /esphome/bt/on, /esphome/voice/off, /esphome/wake/on, /esphome/lock/on, /esphome/chime/off and so on")

    def _result(self, data: dict[str, Any]) -> None:
        return self._json(200 if data.get("ok") else 400, data)

    def _swipes(self, args: dict[str, str]) -> None:
        """on=1|0 switches swipe-between-panes; panes=a,b,c (or panes= to clear) sets the panes they step through (as the Android app)."""
        from .gestures import parse_panes
        a = self.agent
        on = args.get("on")
        if on is not None and on not in ("0", "1"):
            return self._err(400, "on must be 0 or 1")
        panes = parse_panes(args["panes"]) if "panes" in args else None
        if "panes" in args and panes is None:
            return self._err(400, "panes must be up to 30 pane ids (a-z, 0-9, _), comma separated")
        changes: dict[str, Any] = {}
        if on is not None:
            changes["swipes"] = int(on)
        if panes is not None:
            changes["swipe_panes"] = ",".join(panes)
        if changes:
            was = a.gestures.enabled()
            a.settings.update(**changes)
            if was != a.gestures.enabled():
                a.camera_rate_changed()
        return self._json(200, a.gestures.json())

    def _capture(self, args: dict[str, str]) -> None:
        """A PNG of what the screen shows (grim on the kiosk's Wayland screen), never the camera, kept nowhere (the Android app's call)."""
        raw = args.get("scale", "0.5")
        try:
            scale = float(raw)
        except ValueError:
            return self._err(400, "scale must be 0.25 to 1")
        if not 0.25 <= scale <= 1:
            return self._err(400, "scale must be 0.25 to 1")
        png, why = self.agent.capture_screen(scale)
        if png is None:
            return self._err(409, why or "could not take the picture")
        self.send_response(200)
        self.send_header("Content-Type", "image/png")
        self.send_header("Content-Length", str(len(png)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(png)
        return None

    def _screen(self, path: str) -> None:
        a = self.agent
        if path == "/screen":
            return self._json(200, {"ok": True, "screen": {"on": a.screen_on(), "off_ready": a.backlight.available()}})
        if path in ("/screen/on", "/screen/off"):
            a.set_screen(path.endswith("/on"))
            return self._json(200, {"ok": True, "screen": "on" if a.screen_on() else "off"})
        return self._err(404, "not found")

    def _presence(self, path: str, args: dict[str, str]) -> None:
        p = self.agent.presence
        if path == "/presence":
            return self._json(200, p.json())
        if path == "/presence/on":
            self.agent.settings.update(presence=True)
            p.start()
            self.agent.apply_light()
            return self._json(200, {"ok": True, "presence": "on"})
        if path == "/presence/off":
            self.agent.settings.update(presence=False)
            p.stop()
            self.agent.apply_light()                  # presence off: back to the level asked for
            return self._json(200, {"ok": True, "presence": "off"})
        if path == "/presence/tune":
            was = self.agent.gestures.enabled()
            bad = p.tune(args)
            if not bad:
                self.agent.apply_light()              # ?screen= or ?away= take effect straight away
                if was != self.agent.gestures.enabled():
                    self.agent.camera_rate_changed()
            return self._err(400, bad) if bad else self._json(200, {"ok": True})
        if path == "/presence/size":
            w = _int(args.get("w", ""))
            if w is None or not 160 <= w <= 1920:
                return self._err(400, "use ?w= between 160 and 1920")
            # kept for the contract; the grid is always 16 x 12, so the picture width changes nothing here
            self.agent.settings.update(preview_w=w)
            return self._json(200, {"ok": True, "preview_w": w})
        return self._err(404, "not found")

    def _audio(self, path: str, args: dict[str, str]) -> None:
        au = self.agent.audio
        if path == "/audio":
            return self._json(200, au.json())
        if path == "/audio/play":
            start = _float(args.get("start"))
            vol = _int(args["volume"]) if "volume" in args else None
            if "volume" in args and vol is None:
                return self._err(400, "use a volume from 0 to 100")
            problem = au.play(args.get("url", ""), args.get("title"), args.get("artist"), vol, start)
            return self._err(400, problem) if problem else self._json(200, {"ok": True})
        if path == "/audio/pause":
            au.pause()
        elif path == "/audio/resume":
            au.resume()
        elif path == "/audio/stop":
            au.stop()
        elif path == "/audio/seek":
            sec = _float(args.get("s"))
            if sec is None or sec < 0:
                return self._err(400, "use ?s= seconds from the start")
            au.seek(sec)
        elif path == "/audio/volume":
            v = _int(args.get("v", ""))
            problem = au.set_volume(v if v is not None else -1)
            if problem:
                return self._err(400, problem)
            return self._json(200, {"ok": True, "volume": au.volume})
        else:
            return self._err(404, "not found")
        return self._json(200, {"ok": True})

    def _gesture_tune(self, args: dict[str, str]) -> None:
        """arms=0|1, hands=0|1, sensitivity=low|normal|high, rot=0|90|180|270, mirror=0|1 (the Android app's /gesture/tune)."""
        from .gestures import ROTATIONS, SENSITIVITY
        keys = ("arms", "hands", "sensitivity", "rot", "mirror")
        if not any(k in args for k in keys):
            return self._err(400, "give arms, hands, sensitivity, rot or mirror")
        flags: dict[str, bool | None] = {}
        for k in ("arms", "hands", "mirror"):
            v = args.get(k)
            if v is not None and v not in ("0", "1"):
                return self._err(400, "arms, hands and mirror must be 0 or 1")
            flags[k] = None if v is None else v == "1"
        sens = args.get("sensitivity")
        if sens is not None and sens not in SENSITIVITY:
            return self._err(400, "sensitivity must be low, normal or high")
        rot = _int(args["rot"]) if "rot" in args else None
        if "rot" in args and rot not in ROTATIONS:
            return self._err(400, "rot must be 0, 90, 180 or 270")
        why = self.agent.gestures.tune(flags["arms"], flags["hands"], sens, rot, flags["mirror"])
        return self._err(400, why) if why else self._json(200, self.agent.gestures.json())

    def _gesture_setup(self, args: dict[str, str]) -> None:
        """One sweep at a time, as the Android app's /gesture/setup: start=1, stop=1, forget=1, step=<gesture>, keep=1, redo=1,
        finish=1 (one per call). None of them answers the /gesture JSON (its `setup` block). Refused: 409 with why."""
        a = self.agent
        setup = a.gestures.setup
        asked = [k for k in ("start", "stop", "forget", "keep", "redo", "finish") if args.get(k) == "1"] + (["step"] if "step" in args else [])
        if len(asked) > 1:
            return self._err(409, "give one of start, stop, forget, step, keep, redo or finish")
        if any(k in args for k in ("place", "mark", "skip")):
            return self._err(409, "this kiosk has no place steps (it has no body-outline model)")
        do = {"start": lambda: setup.start(a.presence.source is not None), "stop": setup.stop, "forget": setup.forget,
              "step": lambda: setup.pick(args["step"]), "keep": setup.keep, "redo": setup.redo, "finish": setup.finish}
        why = do[asked[0]]() if asked else None
        return self._err(409, why) if why else self._json(200, a.gestures.json())

    def _cast(self, path: str, args: dict[str, str]) -> None:
        """Home Assistant's Screen media player, with the Android app's answers (ControlService.kt /cast*)."""
        a = self.agent
        p = a.cast
        if path == "/cast":
            return self._json(200, p.json())
        if path == "/cast/fcast":
            on = args.get("on")
            if on not in ("0", "1"):
                return self._err(400, "on must be 0 or 1")
            a.cast_server.set(on == "1")
            return self._json(200, p.json())
        if path == "/cast/play":
            url = args.get("url")
            problem = cast_url_problem(url)
            kind = None
            if problem is None:
                kind = args.get("kind") if args.get("kind") in CAST_KINDS else cast_kind_of(args.get("container"), url or "")
            if problem or kind is None:
                return self._err(400, problem or "the mirror can't play that")
            start = _float(args.get("start"))
            vol = _int(args["volume"]) if "volume" in args else None
            play = {"url": url, "kind": kind, "title": clean_text(args.get("title")) or None, "start_s": max(0.0, start or 0.0),
                    "volume": None if vol is None else min(max(vol, 0), 100) / 100, "speed": None}
            why = p.play(play, "home_assistant")
            return self._err(409, why) if why else self._json(200, {"ok": True})
        if path == "/cast/pause":
            p.pause()
        elif path == "/cast/resume":
            p.resume()
        elif path == "/cast/stop":
            p.stop()
        elif path == "/cast/seek":
            sec = _float(args.get("s"))
            if sec is None or sec < 0:
                return self._err(400, "give ?s= in seconds")
            p.seek(sec)
        elif path == "/cast/volume":
            v = _int(args.get("v", ""))
            if v is None or not 0 <= v <= 100:
                return self._err(400, "give ?v= from 0 to 100")
            p.change_volume(v / 100)
        else:
            return self._err(404, "not found")
        return self._json(200, {"ok": True})

    def do_OPTIONS(self) -> None:  # noqa: N802 - the browser's preflight before the player calls the agent
        """Chromium asks first when a page on a home-network address calls 127.0.0.1 (Private Network Access). Say yes only to the
        paired Home Assistant's page; GET is all the player uses."""
        origin = self.headers.get("Origin", "")
        ok = bool(origin) and origin == self.agent.page_origin() and access.host_ok(self.headers.get("Host", ""))
        self.send_response(204 if ok else 403)
        if ok:
            self.send_header("Access-Control-Allow-Origin", origin)
            self.send_header("Vary", "Origin")
            self.send_header("Access-Control-Allow-Methods", "GET")
            self.send_header("Access-Control-Allow-Private-Network", "true")
            self.send_header("Access-Control-Max-Age", "600")
        self.send_header("Content-Length", "0")
        self.send_header("Connection", "close")
        self.end_headers()

    def do_POST(self) -> None:  # noqa: N802 - only /update/install is a POST (kiosk API 1)
        a = self.agent
        target = urlsplit(self.path)
        args = {k: v[0] for k, v in parse_qs(target.query, keep_blank_values=True).items()}
        if hub_web.is_hub_path(target.path):
            no = access.refuse_hub(host=self.headers.get("Host", ""), origin=self.headers.get("Origin", ""), local=self._local())
            return self._err(*no) if no else hub_web.handle(self, "POST", target.path, args)
        if not access.host_ok(self.headers.get("Host", "")):
            return self._err(403, "not allowed from this address name")
        if self.headers.get("Origin", "") or self._local():          # updates come only from Home Assistant
            return self._err(403, "not allowed from this web page")
        want_key = a.settings.get("key") or ""
        if not want_key or not hmac.compare_digest(want_key.encode(), access.given_key(args, self.headers).encode()):
            return self._err(403, "bad key")
        if target.path != "/update/install" or "app_update" not in a.capabilities():
            return self._err(404, "not found")
        try:
            length = int(self.headers.get("Content-Length", "-1"))
        except ValueError:
            length = -1
        problem = a.updater.install(args.get("sha256", ""), length, self.rfile.read)
        return self._err(400, problem) if problem else self._json(200, {"ok": True, "update": a.updater.json()})

    def _start(self, local: bool) -> None:
        if not local:
            return self._err(403, "only the mirror itself")
        self.agent.browser_seen_ms = self.agent.now()
        if self.agent.pairing_open():     # not paired yet, or `pairing` set on the mirror to pair it again
            return self._send(200, pairing_page().encode(), "text/html; charset=utf-8")
        return self._send(200, boot_page().encode(), "text/html; charset=utf-8")   # the start-up screen, then the player (bootpage.py)

    def _pair(self, args: dict[str, str]) -> None:
        a = self.agent
        if a.paired() and not a.settings.get("pairing"):
            return self._err(400, "this mirror is already set up; to pair it again, set pairing on the mirror")
        check = "check" in args
        url, token, key = args.get("url", ""), args.get("token", ""), args.get("key", "")
        if not check:
            bad = payload_problem(url, token, key)          # before the code is used up, so a bad request wastes nothing
            if bad:
                return self._err(400, bad)
        result = a.pairing.check(args.get("code", ""), a.now(), consume=not check)
        if result == LOCKED:
            return self._err(403, "too many wrong codes: wait a minute")
        if result != OK:
            a.log("pair_refused", "wrong code")
            return self._err(403, "wrong code")
        if check:
            return self._json(200, {"ok": True, "checked": True})
        a.settings.update(url=url, token=token, key=key, pairing=False)
        a.write_browser_policy()
        a.log("paired", urlsplit(url).netloc or "page address set")
        a.restart_browser("paired: opening the player")
        return self._json(200, {"ok": True})

    def _log(self, args: dict[str, str]) -> None:
        a = self.agent
        which = args.get("boot", "all")
        if which == "all":
            boot = None
        elif which == "current":
            boot = a.boot_id
        elif which == "previous":
            boot = a.boot_id - 1
        elif which.isdigit():
            boot = int(which)
        else:
            return self._err(400, "boot=all, current, previous or a number")
        since = args.get("since", "0")
        return self._json(200, a.log_book.json(boot, int(since) if since.isdigit() else 0))

    def _tune(self, args: dict[str, str]) -> None:
        a = self.agent
        names = {"load_timeout": "load_timeout_s", "restart_after": "restart_after_min",
                 "reload_hours": "reload_hours", "alive_report": "alive_report_s"}
        values: dict[str, int | None] = {}
        for arg in names:
            raw = args.get(arg)
            if raw is None:
                values[arg] = None
                continue
            try:
                values[arg] = int(raw)
            except ValueError:
                return self._err(400, f"{arg} must be a whole number")
        bad = recovery.check(values["load_timeout"], values["restart_after"], values["reload_hours"], values["alive_report"])
        if bad:
            return self._err(400, bad)
        a.settings.update(**{names[k]: v for k, v in values.items() if v is not None})
        return self._json(200, {"ok": True, "recovery": a.recovery_json()})


def _int(v: str | None) -> int | None:
    try:
        return int(v) if v is not None else None
    except ValueError:
        return None


def _float(v: str | None) -> float | None:
    try:
        return float(v) if v not in (None, "") else None
    except ValueError:
        return None


def pairing_page() -> str:
    """The screen a mirror shows until it is paired: the code and the address, big, portrait. It asks the agent every 3 s and moves on
    to the player by itself once Home Assistant has paired it (the code changes after too many wrong tries, so it is re-read)."""
    return """<!doctype html><html><head><meta charset="utf-8"><title>Lemon Glass Panes</title>
<style>
html,body{margin:0;height:100%;background:#000;color:#eee;font-family:system-ui,sans-serif}
main{height:100%;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:48px;text-align:center;padding:80px;box-sizing:border-box}
h1{font-weight:300;font-size:64px;margin:0;letter-spacing:.04em}
.code{font-size:180px;font-weight:200;letter-spacing:.08em;font-variant-numeric:tabular-nums}
p{font-size:40px;line-height:1.4;margin:0;color:#bbb;max-width:900px}
.addr{color:#fff;font-weight:500}
</style></head><body><main>
<h1>Lemon Glass Panes</h1>
<p>In Home Assistant, open <span class="addr">Lemon Glass Panes &rsaquo; Mirrors &rsaquo; Add mirror &rsaquo; Pair with a code</span> and enter:</p>
<div class="code" id="code">&middot;&middot;&middot; &middot;&middot;&middot;</div>
<p>Mirror address: <span class="addr" id="addr">finding Wi-Fi&hellip;</span></p>
<p id="nohub" hidden>No Home Assistant? On a phone on the same Wi-Fi, open <span class="addr" id="hubaddr"></span> and type the code there.</p>
<p id="note"></p>
</main><script>
async function poll(){
  try{
    const s = await (await fetch('/setup/state',{cache:'no-store'})).json();
    if(s.paired){ location.replace('/start'); return; }
    document.getElementById('code').textContent = s.code;
    document.getElementById('addr').textContent = s.address ? s.address + ':8099' : 'finding Wi-Fi\\u2026';
    document.getElementById('nohub').hidden = !(s.hub && s.address);
    document.getElementById('hubaddr').textContent = s.address + ':8099/hub';
    document.getElementById('note').textContent = s.locked ? 'Too many wrong codes. Wait a minute for a new one.' : '';
  }catch(e){}
  setTimeout(poll, 3000);
}
poll();
</script></body></html>"""


class Server(ThreadingHTTPServer):
    daemon_threads = True
    # Python's default lets 5 callers wait at the door; Home Assistant can ask for 30 things at once and the rest were turned away
    # (they try again a second or more later, which can be too late for its 6 s limit). The page's heartbeat uses the same door.
    request_queue_size = 64

    def handle_error(self, request: Any, client_address: Any) -> None:
        """A caller that hung up before its answer is ordinary (Home Assistant stops waiting, a page reloads): no traceback for it."""
        if isinstance(sys.exc_info()[1], (ConnectionError, TimeoutError)):
            return
        super().handle_error(request, client_address)


def make_server(agent: Agent, host: str = "0.0.0.0", port: int = 8099) -> ThreadingHTTPServer:
    handler = type("BoundHandler", (Handler,), {"agent": agent})
    server = Server((host, port), handler)
    agent.hub_port = server.server_address[1]
    return server


