"""Makes the mirror look like an ESPHome device to Home Assistant (port 6053), so HA's own ESPHome integration adds it as a Bluetooth
proxy and/or an Assist satellite (voice). Ported from the Android app's EspServer/EspConnection/EspLogic, with the same rules:

- Three switches, all OFF by default, set from Home Assistant (/esphome/<bt|voice|wake>/<on|off>): nothing runs unless switched on.
  Port 6053 is open only while Bluetooth or voice is on.
- Encryption: the mirror starts with no key and says so; Home Assistant hands one over on a zero-key Noise connection and keeps it.
  From then on only encrypted connections with that key are accepted. Voice is offered only on such a connection, so mic audio never
  crosses the network in clear.
- Privacy: nearby Bluetooth addresses go only to the connected Home Assistant; mic audio goes only there and only during a turn; the
  wake word is heard on the mirror and nothing of it leaves it. None of these are logged. A sign shows on screen whenever the mic is
  open (the player asks /sign).

Linux pieces (each optional; the matching capability is listed only when it is there):
- Bluetooth: `bleak` (Debian python3-bleak) scanning through BlueZ. bleak hands over parsed advertisements, so the raw form ESPHome
  sends is rebuilt from them (name, manufacturer data, service data, service UUIDs).
- Mic: `arecord` at 16 kHz mono. Answers play through the agent's speaker (mpv).
- Wake word: `pymicro_wakeword` (what Home Assistant's own microWakeWord add-on uses; pip), the same three models as the Android app.
- Finding the mirror: `avahi-publish-service` announces `_esphomelib._tcp` so HA shows it under Discovered.
"""
from __future__ import annotations

import asyncio
import base64
import os
import secrets
import shutil
import socket
import subprocess
import threading
import time
from dataclasses import dataclass
from typing import Any, Callable
from urllib.parse import urlsplit

from . import esp_proto as P
from .voice_timers import Timers, follow_up

PORT = 6053
MAX_TURN_MS = 15_000
MAX_ANSWER_MS = 30_000
IDLE_TIMEOUT_S = 90
# Ping a quiet Home Assistant after a third of that (issue #35): aioesphomeapi only pings while it hears nothing, so while we stream
# (Bluetooth advertisements, mic audio) HA sent nothing and the read timeout dropped the link every 90 s. ESPHome firmware pings too.
PING_AFTER_S = IDLE_TIMEOUT_S / 3
PENDING_AUDIO_MAX = 32_000 * 2
ESPHOME_VERSION = "2025.9.0"

PLAIN, ENCRYPTED, PROVISIONING = "plain", "encrypted", "provisioning"


@dataclass
class WakeModel:
    id: str
    phrase: str
    languages: list[str]


WAKE_MODELS = [WakeModel("okay_nabu", "Okay Nabu", ["en", "nl", "fr", "de", "it", "es", "sv"]),
               WakeModel("hey_jarvis", "Hey Jarvis", ["en"]),
               WakeModel("hey_mycroft", "Hey Mycroft", ["en"])]
DEFAULT_WAKE = "okay_nabu"


# ------------------------------------------------------------------ the rules (EspLogic.kt)
@dataclass
class Switches:
    bluetooth: bool
    voice: bool
    wake: bool
    has_key: bool


def server_runs(s: Switches) -> bool:
    return s.bluetooth or s.voice


def accepts_plaintext(s: Switches) -> bool:
    return not s.has_key


def bluetooth_flags(s: Switches, link: str) -> int:
    return P.BT_FLAGS if s.bluetooth and link != PROVISIONING else 0


def voice_flags(s: Switches, link: str) -> int:
    return P.VA_FLAGS if s.voice and s.has_key and link == ENCRYPTED else 0


def wake_allowed(s: Switches) -> bool:
    return s.wake and s.voice and s.has_key


def voice_state(s: Switches, connected: bool, subscribed: bool) -> str:
    if not s.voice:
        return "off"
    if not s.has_key:
        return "waiting_for_key"
    if not connected:
        return "waiting_for_home_assistant"
    if not subscribed:
        return "waiting_for_assist"
    return "ready"


def decode_key(sent: bytes) -> bytes | None:
    """NoiseEncryptionSetKeyRequest.key (base64 text of 32 bytes) -> the 32 bytes. The all-zero key is never a real one."""
    if not sent or len(sent) > 64:
        return None
    try:
        raw = P.unbase64(sent.decode("ascii"))
    except UnicodeDecodeError:
        return None
    return raw if raw is not None and len(raw) == 32 and any(raw) else None


def may_set_key(link: str, s: Switches) -> bool:
    if link == PROVISIONING:
        return not s.has_key
    return link == ENCRYPTED                      # never over plaintext: anyone on the network could read it


def turn_timer(my_turn: bool, thinking: bool, elapsed_ms: int) -> str:
    if not my_turn:
        return "leave"
    if thinking:
        return "give_up" if elapsed_ms >= MAX_TURN_MS + MAX_ANSWER_MS else "wait"
    return "give_up" if elapsed_ms >= MAX_TURN_MS else "wait"


def adv_from_parsed(name: str | None, manufacturer: dict[int, bytes], service_data: dict[str, bytes], uuids: list[str]) -> bytes:
    """Rebuild advertisement data (AD structures) from what bleak parsed, at most 62 bytes, so Home Assistant can read it."""
    out = bytearray()

    def add(ad_type: int, data: bytes) -> None:
        if len(out) + 2 + len(data) <= P.ADV_MAX and len(data) <= 253:
            out.extend(bytes([len(data) + 1, ad_type]) + data)

    def short_uuid(u: str) -> bytes | None:
        u = u.lower()
        if u.endswith("-0000-1000-8000-00805f9b34fb") and u.startswith("0000"):
            return int(u[4:8], 16).to_bytes(2, "little")
        return None

    for cid, data in manufacturer.items():
        add(0xFF, cid.to_bytes(2, "little") + bytes(data))
    for u, data in service_data.items():
        s16 = short_uuid(u)
        if s16 is not None:
            add(0x16, s16 + bytes(data))
        else:
            add(0x21, bytes.fromhex(u.replace("-", ""))[::-1] + bytes(data))
    shorts = [s for s in (short_uuid(u) for u in uuids) if s is not None]
    if shorts:
        add(0x03, b"".join(shorts))
    if name:
        add(0x09, name.encode()[:29])
    return bytes(out)


# ------------------------------------------------------------------ one Home Assistant connection (EspConnection.kt)
class Connection:
    def __init__(self, sock: socket.socket, server: "EspServer"):
        self.sock = sock
        self.server = server
        self.link = PLAIN
        self._session: P.NoiseSession | None = None
        self._send_lock = threading.Lock()
        self.hello = False
        self.voice_subscribed = False
        self.closed = False
        self._last_rx = time.monotonic()

    def send(self, msg_type: int, payload: bytes) -> None:
        if self._session is not None:
            self._session.send(msg_type, payload)
        else:
            with self._send_lock:
                self.sock.sendall(P.frame(msg_type, payload))

    def close(self) -> None:
        if self.closed:
            return
        self.closed = True
        try:
            self.sock.close()
        except OSError:
            pass
        self.server.closed(self)

    def _read(self) -> tuple[int, bytes] | None:
        return self._session.read() if self._session else P.read_plain_frame(self.sock)

    def run(self) -> None:
        srv = self.server
        try:
            self.sock.settimeout(IDLE_TIMEOUT_S)
            self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            first = self.sock.recv(1)
            if not first:
                return
            if first[0] == 0:
                if not accepts_plaintext(srv.switches()):
                    srv.note("plaintext_refused")
                    self.sock.sendall(P.rejection("Bad indicator byte"))
                    return
                f = P.read_plain_frame(self.sock, first=0)
                pending = [f] if f else []
            elif first[0] == 1:
                k = srv.key
                try:
                    self._session = P.accept(self.sock, k or P.ZERO_KEY, srv.device_name(), P.plain_mac(srv.mac()))
                except P.HandshakeFailed:
                    srv.note("wrong_key", "a client used an encryption key, but the mirror has none yet" if k is None
                             else "a client used the wrong encryption key")
                    return
                self.link = PROVISIONING if k is None else ENCRYPTED
                pending = []
            else:
                return
            if self.link != PROVISIONING:
                srv.opened(self)
                threading.Thread(target=self._keep_alive, name="esphome-ping", daemon=True).start()
            for f in pending:
                self._handle(*f)
            while not self.closed:
                f = self._read()
                if f is None:
                    break
                self._last_rx = time.monotonic()
                self._handle(*f)
        except (OSError, EOFError, ValueError, P.HandshakeFailed):
            pass
        finally:
            self.close()

    def _keep_alive(self) -> None:
        """Send a PingRequest when Home Assistant has been quiet for PING_AFTER_S; its PingResponse resets _last_rx."""
        last_ping = 0.0
        while not self.closed:
            time.sleep(1)
            now = time.monotonic()
            if now - self._last_rx >= PING_AFTER_S and now - last_ping >= PING_AFTER_S:
                last_ping = now
                try:
                    self.send(P.PING_REQUEST, b"")
                except (OSError, ValueError):
                    self.close()
                    return

    def _handle(self, t: int, payload: bytes) -> None:
        srv = self.server
        if t == P.HELLO_REQUEST:
            self.hello = True
            self.send(P.HELLO_RESPONSE, P.hello_response(srv.device_name()))
        elif t == P.DEVICE_INFO_REQUEST:
            self.send(P.DEVICE_INFO_RESPONSE, P.device_info_response(srv.device_info(self.link)))
        elif t == P.PING_REQUEST:
            self.send(P.PING_RESPONSE, b"")
        elif t == P.DISCONNECT_REQUEST:
            try:
                self.send(P.DISCONNECT_RESPONSE, b"")
            except OSError:
                pass
            self.close()
        elif t == P.DISCONNECT_RESPONSE:
            self.close()
        elif t == P.NOISE_SET_KEY_REQUEST:
            self._set_key(payload)
        elif t == P.LIST_ENTITIES_REQUEST:
            if self.link != PROVISIONING:
                self.send(P.LIST_ENTITIES_DONE, b"")
        elif self.link != PROVISIONING:               # the handover connection may only hand over the key
            srv.message(self, t, payload)

    def _set_key(self, payload: bytes) -> None:
        srv = self.server
        s = srv.switches()
        new = decode_key(P.parse_set_key(payload)) if may_set_key(self.link, s) else None
        if new is None:
            srv.note("key_refused", "refused a key change over this connection" if not may_set_key(self.link, s)
                     else "Home Assistant sent a key that is not 32 bytes")
            self.send(P.NOISE_SET_KEY_RESPONSE, P.set_key_response(False))
            return
        srv.store_key(new)
        srv.note("key_received")                              # never the key itself
        self.send(P.NOISE_SET_KEY_RESPONSE, P.set_key_response(True))


# ------------------------------------------------------------------ the server and its parts (EspServer.kt)
class EspServer:
    def __init__(self, agent: Any, bind: str = "0.0.0.0", port: int = PORT):
        self.agent = agent
        self.settings = agent.settings
        self.bind, self.port = bind, port
        self._tool = agent._tool
        self.lock = threading.RLock()
        self.listener: socket.socket | None = None
        self.client: Connection | None = None
        self.key: bytes | None = None
        raw = self.settings.get("esp_psk") or ""
        k = P.unbase64(raw) if raw else None
        self.key = k if k and len(k) == 32 else None
        self.counts = {"connections": 0, "refused": 0, "wrong_key": 0, "plaintext_refused": 0, "advertisements_sent": 0, "turns": 0}
        self.last_error = ""
        self.last_turn = ""
        self.mdns: subprocess.Popen | None = None
        self.ble = Ble(self)
        self.mic = Mic(self)
        self.turn = Turn(self)
        self.timers = Timers(lambda: int(time.monotonic() * 1000), self.agent.log, self.turn.speaking)

    # ---- what this mirror can offer ----
    def can_bluetooth(self) -> bool:
        return _importable("bleak")

    def can_voice(self) -> bool:
        return self._tool("arecord") and self._tool("mpv")           # the mic, and the speaker for Home Assistant's answers

    def can_wake(self) -> bool:
        return self.can_voice() and _importable("pymicro_wakeword")

    def capabilities(self) -> list[str]:
        caps = []
        if self.can_bluetooth() or self.can_voice():
            caps.append("esphome")
        if self.can_bluetooth():
            caps.append("bluetooth_proxy")
        if self.can_voice():
            caps.append("voice")
        if self.can_wake():
            caps.append("wake_word")
            caps.append("wake_chime")
        return caps

    # ---- switches ----
    def switches(self) -> Switches:
        g = self.settings.get
        return Switches(bool(g("esp_bt")) and self.can_bluetooth(), bool(g("esp_voice")) and self.can_voice(),
                        bool(g("esp_wake")) and self.can_wake(), self.key is not None)

    def set(self, what: str, on: bool) -> None:
        name = {"bt": "esp_bt", "voice": "esp_voice", "wake": "esp_wake", "lock": "esp_lock", "chime": "esp_chime"}[what]
        before = self.switches()
        self.settings.update(**{name: on})
        self.apply(before)

    def apply(self, before: Switches | None = None) -> None:
        with self.lock:
            s = self.switches()
            if before is not None and (before.bluetooth, before.voice, before.wake) != (s.bluetooth, s.voice, s.wake):
                self.agent.log("esphome", f"bluetooth={s.bluetooth} voice={s.voice} wake_word={s.wake}")
                if self.client:                                    # HA reconnects and re-reads the feature flags
                    self.client.close()
            if not s.bluetooth:
                self.ble.stop()
            if not s.voice:
                self.turn.stop("voice switched off")
            if server_runs(s):
                self.start()
            else:
                self.stop()
            self.mic.update()

    def forget_key(self) -> None:
        with self.lock:
            if self.key is None:
                return
            self.key = None
            self.settings.update(esp_psk="")
            self.agent.log("esphome", "encryption key forgotten")
            if self.client:
                self.client.close()
            self.announce()
            self.mic.update()

    def store_key(self, key: bytes) -> None:
        with self.lock:
            self.key = key
            self.settings.update(esp_psk=base64.b64encode(key).decode())
        self.announce()
        main = self.client
        if main is not None and main.link == PLAIN:          # ask the plaintext connection to come back encrypted
            def later() -> None:
                time.sleep(0.5)
                try:
                    main.send(P.DISCONNECT_REQUEST, b"")
                except OSError:
                    pass
                time.sleep(1)
                main.close()
            threading.Thread(target=later, daemon=True).start()

    # ---- identity ----
    def mac(self) -> str:
        m = self.settings.get("esp_mac") or ""
        if P.mac_to_int(m) < 0:
            m = P.local_mac(secrets.token_bytes(6))
            self.settings.update(esp_mac=m)
        return m

    def device_name(self) -> str:
        return P.device_name(self.mac())

    def device_info(self, link: str) -> P.DeviceInfo:
        m, s = self.mac(), self.switches()
        return P.DeviceInfo(name=P.device_name(m), friendly_name="Glass Panes mirror", mac=m, bt_mac=P.bluetooth_mac(m),
                            version=ESPHOME_VERSION, bt_flags=bluetooth_flags(s, link), voice_flags=voice_flags(s, link),
                            provisionable=not s.has_key)

    # ---- the listening socket ----
    def start(self) -> None:
        if self.listener is not None:
            return
        try:
            ls = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            ls.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            ls.bind((self.bind, self.port))
            ls.listen(4)
        except OSError as e:
            self.last_error = f"port {self.port} busy ({type(e).__name__})"
            return
        self.listener = ls
        self.agent.log("esphome", f"listening on {self.port}")
        self.announce()
        threading.Thread(target=self._accept_loop, args=(ls,), name="esphome-accept", daemon=True).start()

    def stop(self) -> None:
        ls, self.listener = self.listener, None
        if ls is None:
            return
        try:
            ls.close()
        except OSError:
            pass
        if self.client:
            self.client.close()
        self.ble.stop()
        self.announce()
        self.agent.log("esphome", "stopped")

    def _accept_loop(self, ls: socket.socket) -> None:
        while self.listener is ls:
            try:
                sock, addr = ls.accept()
            except OSError:
                return
            if not self.allowed(addr[0]):
                self.counts["refused"] += 1
                sock.close()
                continue
            threading.Thread(target=Connection(sock, self).run, name="esphome-conn", daemon=True).start()

    def allowed(self, ip: str) -> bool:
        """With the lock on (default), only the paired Home Assistant's address may connect (on top of the encryption)."""
        if ip in ("127.0.0.1", "::1") or not self.settings.get("esp_lock"):
            return True
        host = urlsplit(self.settings.get("url") or "").hostname
        if not host:
            return True                                        # not paired: nothing to compare with
        try:
            return ip in {a[4][0] for a in socket.getaddrinfo(host, None)}
        except OSError:
            return False

    # ---- called by connections ----
    def opened(self, c: Connection) -> None:
        old, self.client = self.client, c                      # ESPHome allows one client; a new HA connection replaces the old one
        self.counts["connections"] += 1
        if old is not None and old is not c:
            old.close()

    def closed(self, c: Connection) -> None:
        if self.turn.owner is c:
            self.turn.stop("connection closed")
        if self.ble.owner is c:
            self.ble.stop()
        if self.client is c:
            self.client = None
            self.mic.update()

    def note(self, event: str, detail: str = "") -> None:
        if event in ("plaintext_refused", "wrong_key"):
            self.counts[event] += 1
        if event == "key_received":
            self.agent.log("esphome", "encryption key received from Home Assistant")
        elif detail:
            self.last_error = detail

    def message(self, c: Connection, t: int, payload: bytes) -> None:
        s = self.switches()
        if t == P.SUBSCRIBE_BLE_ADVERTISEMENTS:
            if s.bluetooth:
                self.ble.start(c)
        elif t == P.UNSUBSCRIBE_BLE_ADVERTISEMENTS:
            if self.ble.owner is c:
                self.ble.stop()
        elif t == P.SUBSCRIBE_VOICE_ASSISTANT:
            c.voice_subscribed = P.parse(payload).bool(1) and voice_flags(s, c.link) != 0
            self.mic.update()
        elif t == P.VOICE_ASSISTANT_RESPONSE:
            if P.parse(payload).bool(2):
                self.turn.stop("Home Assistant refused the turn")
            else:
                self.turn.stream_now(c)
        elif t == P.VOICE_ASSISTANT_EVENT:
            ev, data = P.parse_event(payload)
            self.turn.on_event(c, ev, data)
        elif t == P.VOICE_ASSISTANT_TIMER_EVENT:
            self.timers.event(payload)
        elif t == P.VOICE_ASSISTANT_ANNOUNCE_REQUEST:
            r = P.parse(payload)
            threading.Thread(target=self.turn.announce, args=(c, r.string(1), r.bool(4)), daemon=True).start()
        elif t == P.VOICE_ASSISTANT_CONFIG_REQUEST:
            ok = wake_allowed(s) and voice_flags(s, c.link) != 0
            avail = [P.WakeWordInfo(m.id, m.phrase, m.languages) for m in WAKE_MODELS] if ok else []
            c.send(P.VOICE_ASSISTANT_CONFIG_RESPONSE, P.configuration_response(avail, [self.mic.model] if ok else [], 1 if ok else 0))
        elif t == P.VOICE_ASSISTANT_SET_CONFIG:
            ids = [i for i in P.parse_set_configuration(payload) if any(m.id == i for m in WAKE_MODELS)]
            if ids:
                self.mic.set_model(ids[0])
        # SubscribeStates, logs, HA services/states, time...: accepted and ignored

    # ---- mDNS ----
    def announce(self) -> None:
        if self.mdns is not None:
            self.mdns.terminate()
            self.mdns = None
        if self.listener is None or not self._tool("avahi-publish-service"):
            return
        enc = ["api_encryption=" + P.PROTOCOL.decode()] if self.key else ["api_encryption_supported=" + P.PROTOCOL.decode()]
        txt = [f"mac={P.plain_mac(self.mac())}", "friendly_name=Glass Panes mirror", f"version={ESPHOME_VERSION}",
               "platform=linux", "network=wifi", *enc]
        try:
            self.mdns = subprocess.Popen(["avahi-publish-service", self.device_name(), "_esphomelib._tcp", str(self.port), *txt],
                                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except OSError as e:
            self.last_error = "mDNS: " + type(e).__name__

    def wake_selftest(self) -> dict[str, Any]:
        """Load each wake-word model (no mic, nothing recorded) and say whether it works on this mirror."""
        out = []
        for m in WAKE_MODELS:
            try:
                from pymicro_wakeword import MicroWakeWord, Model
                MicroWakeWord.from_builtin(Model[m.id.upper()])
                out.append({"id": m.id, "phrase": m.phrase, "loaded": True, "error": ""})
            except Exception as e:                                       # noqa: BLE001
                out.append({"id": m.id, "phrase": m.phrase, "loaded": False, "error": type(e).__name__})
        return {"ok": all(x["loaded"] for x in out), "models": out}

    def sign(self) -> str:
        """What the on-screen sign shows: off, mic_open (listening for the wake word), listening (a turn), thinking (HA answers)."""
        if self.turn.active:
            return "thinking" if self.turn.thinking else "listening"
        return "mic_open" if self.mic.open else "off"

    def json(self) -> dict[str, Any]:
        s, c = self.switches(), self.client
        return {"bluetooth": s.bluetooth, "voice": s.voice, "wake_word": s.wake, "encrypted": s.has_key,
                "voice_state": voice_state(s, bool(c and c.hello), bool(c and c.voice_subscribed)),
                "running": self.listener is not None, "port": self.port, "name": self.device_name(),
                "ha_connected": bool(c and c.hello), "link": c.link if c else "none", **self.counts,
                "lock_to_ha": bool(self.settings.get("esp_lock")), "wake_chime": bool(self.settings.get("esp_chime")), "mdns": self.mdns is not None,
                "ble_subscribed": self.ble.owner is not None, "ble_scanning": self.ble.scanning,
                "voice_subscribed": bool(c and c.voice_subscribed), "mic_open": self.mic.open, "turn_active": self.turn.active,
                "last_turn": self.last_turn, "wake": self.mic.json(), "sign": self.sign(), "error": self.last_error or self.timers.error,
                "voice_timers": self.timers.json()}


def _importable(name: str) -> bool:
    import importlib.util
    return importlib.util.find_spec(name) is not None


# ------------------------------------------------------------------ Bluetooth proxy
class Ble:
    def __init__(self, server: EspServer):
        self.server = server
        self.owner: Connection | None = None
        self.scanning = False
        self._stop: threading.Event | None = None
        self._batch: list[P.Adv] = []
        self._lock = threading.Lock()

    def start(self, c: Connection) -> None:
        self.owner = c
        if self.scanning:
            return
        self._stop = threading.Event()
        threading.Thread(target=self._run, args=(self._stop,), name="esphome-ble", daemon=True).start()

    def stop(self) -> None:
        self.owner = None
        if self._stop is not None:
            self._stop.set()
        with self._lock:
            self._batch.clear()

    def heard(self, address: str, rssi: int, data: bytes) -> None:
        a = P.mac_to_int(address)
        if a < 0:
            return
        with self._lock:
            if len(self._batch) < 256:
                self._batch.append(P.Adv(a, rssi, data))

    def flush(self) -> int:
        with self._lock:
            items, self._batch = self._batch, []
        c, sent = self.owner, 0
        if c is None:
            return 0
        for i in range(0, len(items), P.ADV_BATCH):
            chunk = items[i:i + P.ADV_BATCH]
            try:
                c.send(P.BLE_RAW_ADVERTISEMENTS, P.raw_advertisements(chunk))
            except OSError:
                break
            sent += len(chunk)
        self.server.counts["advertisements_sent"] += sent
        return sent

    def _run(self, stop: threading.Event) -> None:
        try:
            from bleak import BleakScanner
        except ImportError:
            self.server.last_error = "bleak is not installed (Debian package python3-bleak)"
            return

        def callback(device: Any, adv: Any) -> None:
            data = adv_from_parsed(adv.local_name, dict(adv.manufacturer_data), dict(adv.service_data), list(adv.service_uuids))
            self.heard(device.address, adv.rssi, data)               # addresses go only to Home Assistant, never to the log

        async def main() -> None:
            async with BleakScanner(detection_callback=callback):
                self.scanning = True
                self.server.agent.log("esphome", "bluetooth scan started")
                while not stop.is_set():
                    await asyncio.sleep(0.1)
                    self.flush()

        try:
            asyncio.run(main())
        except Exception as e:                                       # noqa: BLE001
            self.server.last_error = f"Bluetooth scan failed ({type(e).__name__})"
        finally:
            if self.scanning:
                self.server.agent.log("esphome", "bluetooth scan stopped")
            self.scanning = False


# ------------------------------------------------------------------ the microphone (the wake word and voice turns share it)
class Mic:
    CHUNK = 960                                   # 30 ms of 16 kHz 16-bit mono

    def __init__(self, server: EspServer):
        self.server = server
        self.open = False
        self.model = server.settings.get("esp_wake_model") or DEFAULT_WAKE
        self.wakes = 0
        self.error = ""
        self._worker: threading.Thread | None = None
        self._lock = threading.Lock()
        self._detector: Any = None
        self._turn_was_on = False

    def set_model(self, model_id: str) -> None:
        if model_id != self.model:
            self.model = model_id
            self.server.settings.update(esp_wake_model=model_id)
            self.server.agent.log("voice", f"wake word set to {model_id}")
            self._detector = None

    def wants_wake(self) -> bool:
        s, c = self.server.switches(), self.server.client
        return wake_allowed(s) and bool(c and c.voice_subscribed) and not self.server.turn.active

    def wanted(self) -> bool:
        return self.server.turn.active or self.wants_wake()

    def update(self) -> None:
        if not wake_allowed(self.server.switches()):
            self._detector = None                  # switched off: the model's memory is freed
        with self._lock:
            if self.wanted() and self._worker is None:
                self._worker = threading.Thread(target=self._loop, name="esphome-mic", daemon=True)
                self._worker.start()

    def _wake_detector(self) -> Any:
        if self._detector is None:
            try:
                from pymicro_wakeword import MicroWakeWord, MicroWakeWordFeatures, Model
                self._detector = (MicroWakeWord.from_builtin(Model[self.model.upper()]), MicroWakeWordFeatures())
                self.error = ""
            except Exception as e:                 # noqa: BLE001
                self.error = f"the wake-word model did not load ({type(e).__name__})"
                return None
        return self._detector

    def _reset_wake(self) -> None:
        """Clear the detector's streaming memory (its audio buffer and recent scores).

        Without this the detector still holds the "wake word just heard" scores from before a turn, and the first
        chunk after the turn ends fires again: an endless chain of turns with nobody talking (public issue #40).
        """
        self._turn_was_on = False
        det = self._detector
        if det is not None:
            model, features = det
            model.reset()
            features.reset()

    def _hear(self, pcm: bytes) -> None:
        """Handle one chunk from the mic: feed it to the running turn, or to the wake word detector."""
        if self.server.turn.active:
            self.server.turn.audio(pcm)
            self._turn_was_on = True
            return
        if self._turn_was_on:                      # a turn has just ended
            self._reset_wake()
        if not self.wants_wake() or self.server.turn.speaking():
            return
        det = self._wake_detector()
        if det is None:
            return
        model, features = det
        if any(model.process_streaming(f) for f in features.process_streaming(pcm)):
            self.wakes += 1
            self.server.agent.log("voice", "wake word heard")
            self._reset_wake()                     # one phrase is one wake, whatever happens next
            phrase = next((m.phrase for m in WAKE_MODELS if m.id == self.model), "")
            if self.server.timers.dismiss("wake word"):          # while a timer rings, the wake word only stops it
                return
            why = self.server.turn.start("wake word", phrase)
            if why:
                self.server.last_turn = "not started: " + why

    def _loop(self) -> None:
        proc = None
        try:
            proc = subprocess.Popen(["arecord", "-q", "-D", "default", "-f", "S16_LE", "-r", "16000", "-c", "1", "-t", "raw"],
                                    stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
            self.open = True
            self.server.agent.log("voice", "mic opened")
            self._reset_wake()                     # a new mic session starts with a clean detector
            while self.wanted():
                pcm = proc.stdout.read(self.CHUNK) if proc.stdout else b""
                if not pcm:
                    self.server.last_error = "reading the microphone failed"
                    self.server.turn.stop("microphone error")
                    break
                self._hear(pcm)
        except OSError as e:
            self.server.last_error = f"microphone error ({type(e).__name__})"
        finally:
            if proc is not None:
                proc.kill()
                proc.wait(timeout=5)
            self.open = False
            with self._lock:
                self._worker = None
            self.server.agent.log("voice", "mic closed")
            if self.wanted():
                self.update()

    def json(self) -> dict[str, Any]:
        phrase = next((m.phrase for m in WAKE_MODELS if m.id == self.model), "")
        return {"model": self.model, "phrase": phrase, "listening": self.open and self.wants_wake(),
                "loaded": self._detector is not None, "wakes": self.wakes, "error": self.error}


# A short two-tone chime, played on the mirror the moment the wake word is heard, so you know it is listening before Home Assistant has
# even been told. It is made here (no sound file to ship), like the timer beeps, and goes straight to the speaker through aplay.
CHIME_MS = 260
_WAKE_CHIME: bytes | None = None


def _chime_wav() -> bytes:
    import io
    import math
    import struct
    import wave
    rate, frames = 16000, bytearray()
    for freq, ms in ((660, 110), (990, 150)):
        n = rate * ms // 1000
        for i in range(n):
            env = min(1.0, i / 160, (n - i) / 400)                      # short fade in and out, so no clicks
            frames += struct.pack("<h", int(7000 * env * math.sin(2 * math.pi * freq * i / rate)))
    out = io.BytesIO()
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(bytes(frames))
    return out.getvalue()


def _wake_chime() -> None:
    global _WAKE_CHIME
    try:
        if _WAKE_CHIME is None:
            _WAKE_CHIME = _chime_wav()
        subprocess.run(["aplay", "-q", "-"], input=_WAKE_CHIME, timeout=5, check=False)
    except Exception:                                                   # noqa: BLE001  a missing chime must never break a turn
        pass


# ------------------------------------------------------------------ one voice turn
class Turn:
    def __init__(self, server: EspServer):
        self.server = server
        self.active = False
        self.owner: Connection | None = None
        self.thinking = False
        self._streaming = False
        self._number = 0
        self._pending = bytearray()
        self._chunk = bytearray()
        self._chunks = 0
        self._peak = -120.0
        self._tts_until = 0.0
        self._mute_until = 0.0                                          # mic audio is dropped until then, so the chime is not heard
        self._lock = threading.Lock()

    def speaking(self) -> bool:
        if self._tts_until == 0:
            return False
        if self.server.agent.audio.state in ("buffering", "playing"):
            return True
        if time.monotonic() > self._tts_until:
            self._tts_until = 0
            return False
        return True

    def start(self, source: str, wake_phrase: str = "", conversation_id: str = "") -> str | None:
        srv = self.server
        s, c = srv.switches(), srv.client
        if not s.voice:
            return "voice is switched off"
        if c is None:
            return "Home Assistant is not connected"
        if voice_flags(s, c.link) == 0:
            return "voice needs the encrypted connection (add the mirror in Home Assistant's ESPHome integration)"
        if not c.voice_subscribed:
            return "Home Assistant has not set up the voice assistant on this connection yet"
        with self._lock:
            if self.active:
                return "a turn is already running"
            self.active, self.owner, self.thinking, self._streaming = True, c, False, False
            self._number += 1
            mine = self._number
            self._pending.clear()
            self._chunk.clear()
            self._chunks, self._peak = 0, -120.0
            self._follow_up: str | None = None
            self._wake_phrase = wake_phrase
        srv.timers.dismiss("voice turn")
        srv.counts["turns"] += 1
        srv.last_turn = f"started ({source})"
        srv.agent.log("voice", f"turn started ({source})")             # never what was said
        srv.mic.update()
        if source == "wake word" and srv.settings.get("esp_chime"):    # not for a follow-up, which has no wake word to confirm
            self._mute_until = time.monotonic() + CHIME_MS / 1000 + 0.25
            srv.agent.log("voice", "wake chime")
            threading.Thread(target=_wake_chime, name="esphome-chime", daemon=True).start()
        try:
            c.send(P.VOICE_ASSISTANT_REQUEST, P.voice_assistant_request(True, conversation_id=conversation_id, wake_word_phrase=wake_phrase))
        except OSError:
            self.stop("send failed")
            return "send failed"
        t0 = time.monotonic()

        def timer() -> None:                                          # only ever acts on its own turn
            while True:
                time.sleep(0.5)
                mine_now = self.active and self.owner is c and self._number == mine
                verdict = turn_timer(mine_now, self.thinking, int((time.monotonic() - t0) * 1000))
                if verdict == "leave":
                    return
                if verdict == "give_up":
                    try:
                        c.send(P.VOICE_ASSISTANT_REQUEST, P.voice_assistant_request(False))
                    except OSError:
                        pass
                    self.stop("no answer from Home Assistant" if self.thinking else f"timed out after {MAX_TURN_MS // 1000} s")
                    return
        threading.Thread(target=timer, daemon=True).start()
        return None

    def stream_now(self, c: Connection) -> None:
        if not self.active or self.owner is not c or self._streaming:
            return
        with self._lock:
            early, self._pending = bytes(self._pending), bytearray()
        for i in range(0, len(early), 3200):
            self._send(c, early[i:i + 3200])
        self._streaming = True

    def audio(self, pcm: bytes) -> None:
        c = self.owner
        if c is None or not self.active or self.thinking:
            return
        if time.monotonic() < self._mute_until:                         # the chime is playing: do not send it to speech-to-text
            return
        self._peak = max(self._peak, P.rms_db(pcm))
        if not self._streaming:
            with self._lock:
                if len(self._pending) + len(pcm) <= PENDING_AUDIO_MAX:
                    self._pending += pcm
            return
        self._chunk += pcm
        if len(self._chunk) >= 3200:
            self._send(c, bytes(self._chunk))
            self._chunk.clear()

    def _send(self, c: Connection, pcm: bytes) -> None:
        try:
            c.send(P.VOICE_ASSISTANT_AUDIO, P.voice_audio(pcm))
            self._chunks += 1
        except OSError:
            self.stop("send failed")

    def on_event(self, c: Connection, ev: int, data: dict[str, str]) -> None:
        if self.owner is not c and ev != P.EV_TTS_END:
            return
        if ev in (P.EV_STT_VAD_END, P.EV_STT_END):
            self._streaming, self.thinking = False, True
        elif ev == P.EV_TTS_END:
            url = data.get("url", "")
            playing = bool(url) and self.server.agent.audio.play(url, "Assist", "", None, None) is None
            if playing:
                self._tts_until = time.monotonic() + 60
            # Issue #37: HA keeps the satellite at "responding" after a spoken answer until it hears VoiceAssistantAnnounceFinished
            # (an ESPHome satellite sends it after a pipeline answer too). Say so once the answer has played, or at once if nothing played.
            threading.Thread(target=self._answer_finished, args=(c, playing), name="esphome-answer-finished", daemon=True).start()
        elif ev == P.EV_INTENT_END:
            self._follow_up = follow_up(data)
        elif ev == P.EV_ERROR:
            self.stop("Home Assistant: " + (data.get("code") or "error"))
        elif ev == P.EV_RUN_END and self.active:
            again, phrase = getattr(self, "_follow_up", None), getattr(self, "_wake_phrase", "")
            self.stop("done")
            if again is not None:
                threading.Thread(target=self._follow_up_turn, args=(c, again, phrase), name="esphome-follow-up", daemon=True).start()

    def _follow_up_turn(self, c: Connection, conversation_id: str, phrase: str) -> None:
        """Continued conversation: once the answer has played, listen again with no wake word, in the same conversation, the way an
        ESPHome voice satellite does (the Android app's followUpTurn). The usual turn timer still ends it if nobody speaks."""
        self._await_playback()                                        # the answer starts playing after TTS_END
        time.sleep(0.3)                                               # let the speaker fall quiet before the mic listens
        if self.server.client is not c or self.active:
            return                                                    # reconnected, or a turn already started meanwhile
        self._tts_until = 0
        why = self.start("follow-up", phrase, conversation_id)
        if why:
            self.server.last_turn = "follow-up not started: " + why

    def stop(self, why: str) -> None:
        self._streaming = False
        with self._lock:
            if not self.active:
                return
            self.active, self.owner, self.thinking = False, None, False
            self._pending.clear()
            self._chunk.clear()
        if self._tts_until:
            self._tts_until = time.monotonic() + 1.5
        self.server.last_turn = f"{why} (audio chunks {self._chunks}, loudest {self._peak:.1f} dBFS)"
        self.server.agent.log("voice", f"turn ended: {why}")
        self.server.mic.update()

    def _await_playback(self) -> bool:
        """Wait (up to a minute) for what was just handed to the player to stop playing. True unless it ended in an error."""
        audio = self.server.agent.audio
        t0 = time.monotonic()
        time.sleep(0.5)                                               # give the player a moment to start buffering
        while time.monotonic() - t0 < 60 and audio.json()["state"] in ("buffering", "playing"):
            time.sleep(0.1)
        return audio.state != "error"

    def _answer_finished(self, c: Connection, playing: bool) -> None:
        ok = playing and self._await_playback()
        try:
            c.send(P.VOICE_ASSISTANT_ANNOUNCE_FINISHED, P.announce_finished(ok))
        except OSError:
            pass

    def announce(self, c: Connection, media: str, start_conversation: bool) -> None:
        audio, ok = self.server.agent.audio, False
        if self.server.switches().voice and audio.play(media, "Assist", "", None, None) is None:
            self._tts_until = time.monotonic() + 60
            ok = self._await_playback()
            self._tts_until = time.monotonic() + 1.5
        try:
            c.send(P.VOICE_ASSISTANT_ANNOUNCE_FINISHED, P.announce_finished(ok))
        except OSError:
            pass
        if start_conversation and ok:
            why = self.start("start_conversation")
            if why:
                self.server.last_turn = "not started: " + why
