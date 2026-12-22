"""Start the agent: python3 -m gpagent [--host 0.0.0.0] [--port 8099]

systemd runs this as gp-agent.service. It serves the control server and runs the watchdog every 5 seconds.

Change a setting by hand on the mirror (the Linux version of the Android app's `adb ... --es webhook <id>`), then restart the agent:
    sudo glass-panes set presence_webhook <id>
    sudo systemctl restart gp-agent
Names: presence_webhook, alive_webhook, key, pairing (on/off: accept /pair again), native_video (on/off),
default_brightness (0-100), button_tap / button_double / button_hold (none, screen, reload, next or back; also on the mirror's
device page in Home Assistant),
presence_screen (on/off: the screen lights when someone is there and dims after the hold time), away_brightness (0-100).
The value is never printed back.

Call the control server on the mirror with the mirror's own key (a paired mirror asks for it on most calls, even from itself):
    sudo glass-panes call "/log?boot=current"
"""
from __future__ import annotations

import argparse
import sys
import threading
import time

from . import pageaddr
from .agent import Agent
from .button import ACTIONS
from .gestures import ROTATIONS
from .paths import Paths
from .server import make_server
from .settings import Settings

SETTABLE = {"presence_webhook": str, "alive_webhook": str, "key": str, "pairing": "bool",
            "native_video": "bool", "default_brightness": int, "presence_screen": "bool", "away_brightness": int,
            "button_tap": ACTIONS, "button_double": ACTIONS, "button_hold": ACTIONS,
            "gesture_rot": tuple(str(r) for r in ROTATIONS), "gesture_mirror": "bool"}      # which way swipes go (see the install guide)


def set_setting(name: str, value: str) -> int:
    kind = SETTABLE.get(name)
    if kind is None:
        print("unknown name; use one of: " + ", ".join(SETTABLE), file=sys.stderr)
        return 2
    if isinstance(kind, tuple):
        if value not in kind:
            print("use one of: " + ", ".join(kind), file=sys.stderr)
            return 2
        parsed: object = value
    elif kind == "bool":
        if value not in ("on", "off"):
            print("use on or off", file=sys.stderr)
            return 2
        parsed = value == "on"
    elif kind is int:
        try:
            parsed = int(value)
        except ValueError:
            parsed = -1
        if not 0 <= parsed <= 100:
            print("use a number from 0 to 100", file=sys.stderr)
            return 2
    else:
        parsed = value.strip()
    Settings(Paths.from_env().settings).update(**{name: parsed})
    print(f"{name} saved. Restart the agent to use it: sudo systemctl restart gp-agent")
    return 0

def call(path: str, port: int = 8099) -> int:
    """GET one path on this mirror's control server with the saved key and print the answer. The key never goes on the command line."""
    import urllib.error
    import urllib.request

    if not path.startswith("/"):
        print("give a path that starts with /, for example /log?boot=current", file=sys.stderr)
        return 2
    key = Settings(Paths.from_env().settings).get("key") or ""
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", headers={"X-Glass-Panes-Key": key} if key else {})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            sys.stdout.write(r.read().decode("utf-8", "replace") + "\n")
            return 0
    except urllib.error.HTTPError as e:
        sys.stdout.write(e.read().decode("utf-8", "replace") + "\n")
        return 1
    except OSError as e:
        print(f"could not reach the agent: {type(e).__name__}", file=sys.stderr)
        return 1


TICK_S = 5


# seconds between the extra brightness settings after start (at about 10 s, 30 s and 60 s)
BOOT_LIGHT_AGAIN_S = (10, 20, 30)


def main() -> None:
    if len(sys.argv) >= 2 and sys.argv[1] == "set":
        if len(sys.argv) != 4:
            print("usage: glass-panes set <name> <value>", file=sys.stderr)
            sys.exit(2)
        sys.exit(set_setting(sys.argv[2], sys.argv[3]))
    if len(sys.argv) >= 2 and sys.argv[1] == "call":
        if len(sys.argv) != 3:
            print('usage: glass-panes call "/path?args"', file=sys.stderr)
            sys.exit(2)
        sys.exit(call(sys.argv[2]))
    ap = argparse.ArgumentParser(prog="gpagent")
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=8099)
    args = ap.parse_args()

    agent = Agent(Paths.from_env(), probe=pageaddr.probe)
    server = make_server(agent, args.host, args.port)
    agent.boot.reach("server")
    agent.log("server_up", f"port {args.port}")
    agent.write_browser_policy()
    if agent.screen_on():
        agent.apply_light()      # LemonadeMirror boots dark; the pairing screen or the pane must be visible

    def light_again() -> None:              # LemonadeMirror's screen-off.service can set the light to 0 after we start
        for wait in BOOT_LIGHT_AGAIN_S:
            time.sleep(wait)
            try:
                if agent.screen_on():
                    agent.apply_light()
            except Exception as e:          # noqa: BLE001
                agent.log("brightness_error", type(e).__name__)

    threading.Thread(target=light_again, name="boot-light", daemon=True).start()

    def watchdog() -> None:
        while True:
            try:
                agent.tick()
            except Exception as e:          # noqa: BLE001 - the watchdog must never die
                agent.log("watchdog_error", type(e).__name__)
            time.sleep(TICK_S)

    threading.Thread(target=watchdog, name="watchdog", daemon=True).start()

    if "presence" in agent.capabilities() and agent.presence.enabled():
        agent.presence.start()

    def presence_clock() -> None:              # "someone there" and the reports to Home Assistant, once a second
        while True:
            try:
                agent.presence.tick()
            except Exception as e:             # noqa: BLE001
                agent.log("presence_error", type(e).__name__)
            try:
                agent.hub_tick()               # without Home Assistant: the screen schedule, the walk-up pane, the builder's controls
            except Exception as e:             # noqa: BLE001
                agent.log("hub_error", type(e).__name__)
            time.sleep(1)

    threading.Thread(target=presence_clock, name="presence", daemon=True).start()
    threading.Thread(target=agent.button.run_forever, name="button", daemon=True).start()
    agent.cast_server.apply()               # casting from phones: nothing unless Home Assistant switched it on
    agent.esp.apply()                       # starts port 6053 only if Home Assistant switched the proxy or voice on
    try:
        server.serve_forever()
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
