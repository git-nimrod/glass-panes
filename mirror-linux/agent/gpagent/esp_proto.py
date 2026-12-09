"""ESPHome's native API, the pieces Home Assistant speaks to an ESPHome device: messages, plaintext framing and the Noise encryption.

Ported line for line from the Android app's EspProto.kt and EspNoise.kt (message ids and fields from aioesphomeapi 46.30.1 `api_pb2`,
Noise from the specification, revision 34). The mirror is the server on port 6053; Home Assistant's ESPHome integration connects.

Encryption: `Noise_NNpsk0_25519_ChaChaPoly_SHA256` with the prologue "NoiseAPIInit\\0\\0", as ESPHome firmware and aioesphomeapi do it.
X25519 and ChaCha20-Poly1305 come from python3-cryptography (Debian package).
"""
from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import math
import socket
import struct
import threading
from dataclasses import dataclass, field
from typing import Any

# ---- message ids (api.proto `option (id)`) ----
HELLO_REQUEST, HELLO_RESPONSE = 1, 2
DISCONNECT_REQUEST, DISCONNECT_RESPONSE = 5, 6
PING_REQUEST, PING_RESPONSE = 7, 8
DEVICE_INFO_REQUEST, DEVICE_INFO_RESPONSE = 9, 10
LIST_ENTITIES_REQUEST, LIST_ENTITIES_DONE = 11, 19
SUBSCRIBE_STATES = 20
SUBSCRIBE_BLE_ADVERTISEMENTS = 66
UNSUBSCRIBE_BLE_ADVERTISEMENTS = 87
SUBSCRIBE_VOICE_ASSISTANT = 89
VOICE_ASSISTANT_REQUEST = 90
VOICE_ASSISTANT_RESPONSE = 91
VOICE_ASSISTANT_EVENT = 92
BLE_RAW_ADVERTISEMENTS = 93
VOICE_ASSISTANT_AUDIO = 106
VOICE_ASSISTANT_ANNOUNCE_REQUEST = 119
VOICE_ASSISTANT_ANNOUNCE_FINISHED = 120
VOICE_ASSISTANT_CONFIG_REQUEST = 121
VOICE_ASSISTANT_CONFIG_RESPONSE = 122
VOICE_ASSISTANT_SET_CONFIG = 123
VOICE_ASSISTANT_TIMER_EVENT = 115     # Home Assistant -> mirror: a voice timer started, changed, was cancelled or finished
NOISE_SET_KEY_REQUEST = 124
NOISE_SET_KEY_RESPONSE = 125

API_MAJOR, API_MINOR = 1, 14          # below 1.15 Home Assistant reads the feature flags from DeviceInfoResponse

BT_PASSIVE_SCAN, BT_RAW_ADVERTISEMENTS = 1, 32
BT_FLAGS = BT_PASSIVE_SCAN | BT_RAW_ADVERTISEMENTS
VA_VOICE_ASSISTANT, VA_API_AUDIO, VA_TIMERS, VA_ANNOUNCE, VA_START_CONVERSATION = 1, 4, 8, 16, 32
# 61: no SPEAKER (answers come as a URL); TIMERS so Home Assistant sends its voice timers (voice_timers.py), as the Android app
VA_FLAGS = VA_VOICE_ASSISTANT | VA_API_AUDIO | VA_TIMERS | VA_ANNOUNCE | VA_START_CONVERSATION

EV_ERROR, EV_RUN_START, EV_RUN_END, EV_STT_START, EV_STT_END, EV_TTS_END = 0, 1, 2, 3, 4, 8
EV_INTENT_END = 6                     # carries conversation_id and continue_conversation (a follow-up question, issue #14)
EV_STT_VAD_START, EV_STT_VAD_END = 11, 12

MAX_FRAME = 256 * 1024
ADV_BATCH = 16
ADV_MAX = 62


# ================= protobuf writing =================

def _varint(v: int) -> bytes:
    out = bytearray()
    v &= (1 << 64) - 1
    while True:
        if v < 0x80:
            out.append(v)
            return bytes(out)
        out.append((v & 0x7F) | 0x80)
        v >>= 7


class Writer:
    def __init__(self) -> None:
        self.buf = bytearray()

    def _tag(self, f: int, wire: int) -> None:
        self.buf += _varint((f << 3) | wire)

    def uint(self, f: int, v: int) -> "Writer":
        if v:
            self._tag(f, 0)
            self.buf += _varint(v)
        return self

    def bool(self, f: int, v: bool) -> "Writer":
        return self.uint(f, 1 if v else 0)

    def sint32(self, f: int, v: int, force: bool = False) -> "Writer":
        z = ((v << 1) ^ (v >> 31)) & 0xFFFFFFFF
        if z or force:
            self._tag(f, 0)
            self.buf += _varint(z)
        return self

    def uint64_forced(self, f: int, v: int) -> "Writer":
        self._tag(f, 0)
        self.buf += _varint(v)
        return self

    def bytes(self, f: int, v: bytes, force: bool = False) -> "Writer":
        if v or force:
            self._tag(f, 2)
            self.buf += _varint(len(v)) + v
        return self

    def string(self, f: int, v: str) -> "Writer":
        return self.bytes(f, v.encode())

    def float(self, f: int, v: float) -> "Writer":
        if v:
            self._tag(f, 5)
            self.buf += struct.pack("<f", v)
        return self

    def message(self, f: int, v: bytes) -> "Writer":
        self._tag(f, 2)
        self.buf += _varint(len(v)) + v
        return self

    def out(self) -> bytes:
        return bytes(self.buf)


# ================= protobuf reading =================

class Fields:
    def __init__(self, m: dict[int, list[Any]]):
        self.m = m

    def int(self, f: int) -> int:
        v = (self.m.get(f) or [0])[-1]
        return v if isinstance(v, int) else 0

    def bool(self, f: int) -> bool:
        return self.int(f) != 0

    def bytes(self, f: int) -> bytes:
        v = (self.m.get(f) or [b""])[-1]
        return v if isinstance(v, (bytes, bytearray)) else b""

    def string(self, f: int) -> str:
        return self.bytes(f).decode(errors="replace")

    def all(self, f: int) -> list[Any]:
        return self.m.get(f, [])


def parse(data: bytes) -> Fields:
    m: dict[int, list[Any]] = {}
    i, n = 0, len(data)

    def varint() -> int:
        nonlocal i
        result = shift = 0
        while True:
            if i >= n:
                raise ValueError("truncated varint")
            b = data[i]
            i += 1
            result |= (b & 0x7F) << shift
            if not b & 0x80:
                return result
            shift += 7
            if shift > 63:
                raise ValueError("varint too long")

    while i < n:
        key = varint()
        f, wire = key >> 3, key & 7
        if wire == 0:
            v: Any = varint()
        elif wire == 1:
            if i + 8 > n:
                raise ValueError("truncated")
            v = int.from_bytes(data[i:i + 8], "little")
            i += 8
        elif wire == 2:
            ln = varint()
            if i + ln > n:
                raise ValueError("truncated")
            v = bytes(data[i:i + ln])
            i += ln
        elif wire == 5:
            if i + 4 > n:
                raise ValueError("truncated")
            v = int.from_bytes(data[i:i + 4], "little")
            i += 4
        else:
            raise ValueError("unsupported wire type")
        m.setdefault(f, []).append(v)
    return Fields(m)


# ================= plaintext framing =================

def frame(msg_type: int, payload: bytes) -> bytes:
    return b"\x00" + _varint(len(payload)) + _varint(msg_type) + payload


def _read_exact(sock: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise EOFError
        buf += chunk
    return bytes(buf)


def _read_varint(sock: socket.socket) -> int:
    result = shift = 0
    while True:
        b = _read_exact(sock, 1)[0]
        result |= (b & 0x7F) << shift
        if not b & 0x80:
            return result
        shift += 7
        if shift > 35:
            raise ValueError("varint too long")


def read_plain_frame(sock: socket.socket, first: int | None = None) -> tuple[int, bytes] | None:
    if first is None:
        b = sock.recv(1)
        if not b:
            return None
        first = b[0]
    if first != 0:
        raise ValueError("not an ESPHome plaintext frame")
    ln = _read_varint(sock)
    if ln > MAX_FRAME:
        raise ValueError("frame too large")
    t = _read_varint(sock)
    return t, _read_exact(sock, ln)


# ================= message bodies =================

def hello_response(name: str) -> bytes:
    return Writer().uint(1, API_MAJOR).uint(2, API_MINOR).string(3, "Glass Panes mirror").string(4, name).out()


@dataclass
class DeviceInfo:
    name: str
    friendly_name: str
    mac: str
    bt_mac: str
    version: str
    bt_flags: int
    voice_flags: int
    encryption_supported: bool = True
    provisionable: bool = False
    model: str = "Lululemon Studio Mirror (Linux)"


def device_info_response(d: DeviceInfo) -> bytes:
    w = (Writer().string(2, d.name).string(3, d.mac).string(4, d.version).string(6, d.model).string(12, "Lemon Glass Panes")
         .string(13, d.friendly_name).uint(15, d.bt_flags).uint(17, d.voice_flags))
    if d.bt_flags:
        w.string(18, d.bt_mac)
    return w.bool(19, d.encryption_supported).bool(26, d.provisionable).out()


@dataclass
class Adv:
    address: int
    rssi: int
    data: bytes


def raw_advertisements(batch: list[Adv]) -> bytes:
    w = Writer()
    for a in batch:
        w.message(1, Writer().uint64_forced(1, a.address).sint32(2, a.rssi, force=True).bytes(4, a.data, force=True).out())
    return w.out()


def audio_settings(noise_suppression: int = 0, auto_gain: int = 0, volume: float = 1.0) -> bytes:
    """VoiceAssistantAudioSettings. Always sent with a start: without it Home Assistant reads volume_multiplier 0.0 and, since
    HA 2026.12 (core PR #190096), multiplies every sample by it, so it hears silence (issue #35)."""
    return Writer().uint(1, noise_suppression).uint(2, auto_gain).float(3, volume).out()


def voice_assistant_request(start: bool, conversation_id: str = "", flags: int = 0, wake_word_phrase: str = "") -> bytes:
    w = Writer().bool(1, start).string(2, conversation_id).uint(3, flags)
    if start:
        w.message(4, audio_settings())
    return w.string(5, wake_word_phrase).out()


def voice_audio(pcm: bytes, end: bool = False) -> bytes:
    return Writer().bytes(1, pcm).bool(2, end).out()


def announce_finished(success: bool) -> bytes:
    return Writer().bool(1, success).out()


@dataclass
class WakeWordInfo:
    id: str
    phrase: str
    languages: list[str] = field(default_factory=list)


def configuration_response(available: list[WakeWordInfo], active: list[str], max_active: int) -> bytes:
    w = Writer()
    for ww in available:
        inner = Writer().string(1, ww.id).string(2, ww.phrase)
        for lang in ww.languages:
            inner.string(3, lang)
        w.message(1, inner.out())
    for a in active:
        w.string(2, a)
    return w.uint(3, max_active).out()


def parse_set_configuration(payload: bytes) -> list[str]:
    return [b.decode(errors="replace") for b in parse(payload).all(1) if isinstance(b, bytes)]


def parse_set_key(payload: bytes) -> bytes:
    return parse(payload).bytes(1)


def set_key_response(success: bool) -> bytes:
    return Writer().bool(1, success).out()


def parse_event(payload: bytes) -> tuple[int, dict[str, str]]:
    f = parse(payload)
    data = {}
    for raw in f.all(2):
        d = parse(raw)
        data[d.string(1)] = d.string(2)
    return f.int(1), data


# ================= helpers =================

def mac_to_int(mac: str | None) -> int:
    parts = (mac or "").split(":")
    if len(parts) != 6 or any(len(p) != 2 for p in parts):
        return -1
    try:
        return int("".join(parts), 16)
    except ValueError:
        return -1


def int_to_mac(v: int) -> str:
    return ":".join(f"{(v >> (8 * i)) & 0xFF:02X}" for i in range(5, -1, -1))


def local_mac(random6: bytes) -> str:
    b = bytearray(random6[:6])
    b[0] = (b[0] & 0xFC) | 0x02                       # locally administered, unicast
    return ":".join(f"{x:02X}" for x in b)


def device_name(mac: str) -> str:
    return "glass-panes-" + mac.replace(":", "")[-6:].lower()


def plain_mac(mac: str) -> str:
    return mac.replace(":", "").lower()


def bluetooth_mac(mac: str) -> str:
    """The Bluetooth MAC Home Assistant expects: the device MAC + 1 (HA's wifi_mac_to_bluetooth_mac)."""
    return int_to_mac((mac_to_int(mac) + 1) & 0xFFFFFFFFFFFF)


def unbase64(text: str) -> bytes | None:
    try:
        return base64.b64decode(text.strip(), validate=True) if text.strip() else None
    except (binascii.Error, ValueError):
        return None


def rms_db(pcm: bytes) -> float:
    n = len(pcm) // 2
    if n == 0:
        return -120.0
    samples = struct.unpack(f"<{n}h", pcm[: n * 2])
    rms = math.sqrt(sum(s * s for s in samples) / n) / 32768.0
    return -120.0 if rms <= 0 else 20 * math.log10(rms)


# ================= Noise (EspNoise.kt) =================

PROTOCOL = b"Noise_NNpsk0_25519_ChaChaPoly_SHA256"
PROLOGUE = b"NoiseAPIInit\x00\x00"
ZERO_KEY = bytes(32)
TAG = 16


class HandshakeFailed(Exception):
    pass


def noise_frame(payload: bytes) -> bytes:
    if len(payload) > 0xFFFF:
        raise ValueError("noise frame too big")
    return b"\x01" + len(payload).to_bytes(2, "big") + payload


def read_noise_frame(sock: socket.socket, marker_read: bool = False) -> bytes | None:
    if not marker_read:
        b = sock.recv(1)
        if not b:
            return None
        if b[0] != 1:
            raise HandshakeFailed("Bad indicator byte")
    ln = int.from_bytes(_read_exact(sock, 2), "big")
    return _read_exact(sock, ln)


def server_hello(name: str, mac: str) -> bytes:
    return b"\x01" + name.encode() + b"\x00" + mac.encode() + b"\x00"


def rejection(reason: str) -> bytes:
    return noise_frame(b"\x01" + reason.encode())


def _hmac(key: bytes, data: bytes) -> bytes:
    return hmac.new(key, data, hashlib.sha256).digest()


def _hkdf(ck: bytes, ikm: bytes, outputs: int) -> list[bytes]:
    temp = _hmac(ck, ikm)
    o1 = _hmac(temp, b"\x01")
    o2 = _hmac(temp, o1 + b"\x02")
    return [o1, o2] if outputs == 2 else [o1, o2, _hmac(temp, o2 + b"\x03")]


class CipherState:
    """ChaCha20-Poly1305 with Noise's nonce: 4 zero bytes and a 64-bit little-endian counter that goes up by one per message."""

    def __init__(self, key: bytes):
        from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305
        self.aead = ChaCha20Poly1305(key)
        self.n = 0

    def _nonce(self) -> bytes:
        return b"\x00" * 4 + self.n.to_bytes(8, "little")

    def encrypt(self, ad: bytes | None, plain: bytes) -> bytes:
        c = self.aead.encrypt(self._nonce(), plain, ad)
        self.n += 1
        return c

    def decrypt(self, ad: bytes | None, c: bytes) -> bytes:
        from cryptography.exceptions import InvalidTag
        try:
            p = self.aead.decrypt(self._nonce(), c, ad)
        except InvalidTag as e:
            raise HandshakeFailed("Handshake MAC failure") from e
        self.n += 1
        return p


class Symmetric:
    def __init__(self) -> None:
        self.h = PROTOCOL.ljust(32, b"\x00") if len(PROTOCOL) <= 32 else hashlib.sha256(PROTOCOL).digest()
        self.ck = self.h
        self.cipher: CipherState | None = None
        self.mix_hash(PROLOGUE)

    def mix_hash(self, data: bytes) -> None:
        self.h = hashlib.sha256(self.h + data).digest()

    def mix_key(self, ikm: bytes) -> None:
        self.ck, k = _hkdf(self.ck, ikm, 2)
        self.cipher = CipherState(k)

    def mix_key_and_hash(self, ikm: bytes) -> None:
        self.ck, th, k = _hkdf(self.ck, ikm, 3)
        self.mix_hash(th)
        self.cipher = CipherState(k)

    def encrypt_and_hash(self, plain: bytes) -> bytes:
        assert self.cipher is not None
        c = self.cipher.encrypt(self.h, plain)
        self.mix_hash(c)
        return c

    def decrypt_and_hash(self, c: bytes) -> bytes:
        assert self.cipher is not None
        p = self.cipher.decrypt(self.h, c)
        self.mix_hash(c)
        return p

    def split(self) -> tuple[bytes, bytes]:
        a, b = _hkdf(self.ck, b"", 2)
        return a, b


class NoiseSession:
    """An encrypted connection after the handshake. send() is thread-safe (Bluetooth, mic and Home Assistant all send)."""

    def __init__(self, sock: socket.socket, send_key: bytes, recv_key: bytes):
        self.sock = sock
        self.tx = CipherState(send_key)
        self.rx = CipherState(recv_key)
        self._lock = threading.Lock()

    def send(self, msg_type: int, payload: bytes) -> None:
        plain = msg_type.to_bytes(2, "big") + len(payload).to_bytes(2, "big") + payload
        with self._lock:
            self.sock.sendall(noise_frame(self.tx.encrypt(None, plain)))

    def read(self) -> tuple[int, bytes] | None:
        c = read_noise_frame(self.sock)
        if c is None:
            return None
        p = self.rx.decrypt(None, c)
        if len(p) < 4:
            raise HandshakeFailed("message too short")
        t, ln = int.from_bytes(p[0:2], "big"), int.from_bytes(p[2:4], "big")
        if ln > len(p) - 4:
            raise HandshakeFailed("bad message length")
        return t, p[4:4 + ln]


def _x25519():
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
    return X25519PrivateKey, X25519PublicKey, serialization


def accept(sock: socket.socket, key: bytes, name: str, mac: str) -> NoiseSession:
    """The device side of the handshake, on a connection whose first byte (0x01) was already read. Wrong key: the client is told
    "Handshake MAC failure" and HandshakeFailed is raised."""
    priv_cls, pub_cls, ser = _x25519()
    read_noise_frame(sock, marker_read=True)                     # client hello: its content is not used
    sock.sendall(noise_frame(server_hello(name, mac)))
    msg = read_noise_frame(sock)
    if msg is None:
        raise EOFError
    try:
        if not msg or msg[0] != 0:
            raise HandshakeFailed("Bad handshake frame")
        if len(msg) != 1 + 32 + TAG:
            raise HandshakeFailed("Bad handshake message length")
        s = Symmetric()
        s.mix_key_and_hash(key)                                   # <- psk, e
        re = msg[1:33]
        s.mix_hash(re)
        s.mix_key(re)
        s.decrypt_and_hash(msg[33:])                              # proves the client has the key
        e = priv_cls.generate()                                   # -> e, ee
        epub = e.public_key().public_bytes(ser.Encoding.Raw, ser.PublicFormat.Raw)
        s.mix_hash(epub)
        s.mix_key(epub)
        s.mix_key(e.exchange(pub_cls.from_public_bytes(re)))
        tag = s.encrypt_and_hash(b"")
        sock.sendall(noise_frame(b"\x00" + epub + tag))
        c2s, s2c = s.split()
        return NoiseSession(sock, send_key=s2c, recv_key=c2s)
    except HandshakeFailed as err:
        try:
            sock.sendall(rejection(str(err) or "Handshake failed"))
        except OSError:
            pass
        raise


def connect(sock: socket.socket, key: bytes) -> tuple[NoiseSession, tuple[str, str]]:
    """The client side, for the tests only (Home Assistant uses aioesphomeapi's own)."""
    priv_cls, pub_cls, ser = _x25519()
    s = Symmetric()
    e = priv_cls.generate()
    epub = e.public_key().public_bytes(ser.Encoding.Raw, ser.PublicFormat.Raw)
    s.mix_key_and_hash(key)
    s.mix_hash(epub)
    s.mix_key(epub)
    tag = s.encrypt_and_hash(b"")
    sock.sendall(noise_frame(b"") + noise_frame(b"\x00" + epub + tag))
    hello = read_noise_frame(sock)
    parts = (hello or b"").split(b"\x00")
    name = parts[0][1:].decode() if parts and parts[0] else ""
    mac = parts[1].decode() if len(parts) > 1 else ""
    reply = read_noise_frame(sock)
    if not reply or reply[0] != 0:
        raise HandshakeFailed((reply or b"  ")[1:].decode(errors="replace"))
    re = reply[1:33]
    s.mix_hash(re)
    s.mix_key(re)
    s.mix_key(e.exchange(pub_cls.from_public_bytes(re)))
    s.decrypt_and_hash(reply[33:])
    c2s, s2c = s.split()
    return NoiseSession(sock, send_key=c2s, recv_key=s2c), (name, mac)
