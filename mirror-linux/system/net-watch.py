#!/usr/bin/python3
"""The Glass Panes network watchdog (gp-netwatch.service): gets a mirror back on the network without anyone pulling the plug.

Runs as root, because only root may tell NetworkManager to reconnect or restart the board. It is installed root-owned in
/usr/lib/glass-panes and is NOT part of the kiosk's self-update, so nothing the kiosk's own user can write ever runs as root.

What it does, every 30 seconds:
  - "On the network" means there is a default route and the router answers (a ping, or the kernel has its hardware address).
  - Nothing happens until the mirror has been on the network once since it started. A mirror with no Wi-Fi set up, or a router
    that is still off after a power cut, is left alone, and a restart can never repeat in a loop.
  - Off the network for 2 minutes: ask NetworkManager to connect the Wi-Fi again. Still off 5 minutes later, and every 5 minutes
    after that: switch the Wi-Fi radio off and on.
  - Only if REBOOT_AFTER_MIN is set (10 or more): restart the board after that many minutes off the network. Off by default.

Settings, in /etc/default/glass-panes-netwatch (root-owned; then `sudo systemctl restart gp-netwatch`):
  WATCH=0               stop reconnecting (the service only watches)
  REBOOT_AFTER_MIN=15   restart the board after 15 minutes off the network (0 = never, the default)

What it did is in `journalctl -u gp-netwatch`, and its state is in /run/gp-netwatch/state.json (the agent shows it in /status).
It stores no network name and no password.
"""
from __future__ import annotations

import json
import os
import subprocess
import sys
import time

EVERY_S = 30
FIRST_TRY_S = 120          # off the network this long: connect again
TRY_EVERY_S = 300          # then one harder try every five minutes
MIN_REBOOT_MIN = 10        # a restart sooner than this would hit an ordinary router restart
STATE_FILE = "/run/gp-netwatch/state.json"


def reboot_after_s(value: object) -> int:
    """REBOOT_AFTER_MIN as seconds. 0 = never; anything unreadable or under MIN_REBOOT_MIN counts as never."""
    try:
        minutes = int(str(value).strip())
    except ValueError:
        return 0
    return minutes * 60 if MIN_REBOOT_MIN <= minutes <= 24 * 60 else 0


def decide(seen_online: bool, down_s: int, tries: int, since_try_s: int, reboot_s: int = 0, watch: bool = True) -> str:
    """What to do now: "nothing", "connect" (ask for the Wi-Fi again), "radio" (Wi-Fi off and on) or "reboot".

    down_s: how long the mirror has been off the network (0 = it is on). tries: how many times something was tried since it
    dropped off. since_try_s: how long ago the last try was."""
    if not seen_online or down_s <= 0:
        return "nothing"
    if reboot_s > 0 and down_s >= reboot_s:
        return "reboot"
    if not watch or down_s < FIRST_TRY_S:
        return "nothing"
    if tries == 0:
        return "connect"
    return "radio" if since_try_s >= TRY_EVERY_S else "nothing"


def gateway(routes: str) -> str | None:
    """The router's address from `ip route show default` ("default via 192.0.2.1 dev wlan0 ..."), or None when there is no route."""
    for line in routes.splitlines():
        words = line.split()
        if words[:1] == ["default"] and "via" in words[:-1]:
            return words[words.index("via") + 1]
    return None


def neighbour_known(neigh: str) -> bool:
    """True when `ip neigh show <router>` says the kernel has the router's hardware address (a router may not answer pings)."""
    return any(word in neigh.split() for word in ("REACHABLE", "STALE", "DELAY", "PROBE", "PERMANENT"))


def wifi_device(devices: str) -> str | None:
    """The Wi-Fi device from `nmcli -t -f DEVICE,TYPE device` ("wlan0:wifi")."""
    for line in devices.splitlines():
        name, _, kind = line.partition(":")
        if kind.strip() == "wifi" and name:
            return name
    return None


def run(*cmd: str, timeout: int = 20) -> tuple[bool, str]:
    try:
        done = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, check=False)
        return done.returncode == 0, done.stdout
    except (OSError, subprocess.TimeoutExpired):
        return False, ""


def online() -> bool:
    router = gateway(run("ip", "route", "show", "default")[1])
    if router is None:
        return False
    if run("ping", "-c", "1", "-W", "2", router, timeout=5)[0]:
        return True
    return neighbour_known(run("ip", "neigh", "show", router)[1])


def act(step: str) -> str:
    """Carries out one step. Returns a short note for the journal."""
    if step == "reboot":
        run("systemctl", "reboot")
        return "restarting the board"
    ok, devices = run("nmcli", "-t", "-f", "DEVICE,TYPE", "device")
    device = wifi_device(devices) if ok else None
    if device is None:
        return "no NetworkManager Wi-Fi device here: nothing to reconnect"
    if step == "connect":
        return "asked for the Wi-Fi again: " + ("accepted" if run("nmcli", "device", "connect", device, timeout=60)[0] else "not yet")
    run("nmcli", "radio", "wifi", "off")
    time.sleep(5)
    return "Wi-Fi off and on: " + ("done" if run("nmcli", "radio", "wifi", "on")[0] else "NetworkManager refused")


def write_state(state: dict) -> None:
    try:
        tmp = STATE_FILE + ".new"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(state, f)
        os.replace(tmp, STATE_FILE)
    except OSError:
        pass


def main() -> None:
    watch = os.environ.get("WATCH", "1").strip() != "0"
    reboot_s = reboot_after_s(os.environ.get("REBOOT_AFTER_MIN", "0"))
    print(f"watching the network: reconnect {'on' if watch else 'off'}, restart {'after %d min' % (reboot_s // 60) if reboot_s else 'never'}", flush=True)
    seen, down_since, tries, last_try, drops, last = False, 0.0, 0, 0.0, 0, ""
    while True:
        now = time.monotonic()
        if online():
            if down_since:
                print(f"back on the network after {int(now - down_since)} s", flush=True)
            seen, down_since, tries = True, 0.0, 0
        elif seen and not down_since:
            down_since, drops = now, drops + 1
            print("off the network", flush=True)
        down_s = int(now - down_since) if down_since else 0
        step = decide(seen, down_s, tries, int(now - last_try), reboot_s, watch)
        if step != "nothing":
            tries, last_try = tries + 1, now
            last = step
            print(f"off the network for {down_s} s: {act(step)}", flush=True)
        write_state({"online": not down_since and seen, "seen_online": seen, "down_s": down_s, "tries": tries, "drops": drops,
                     "last_step": last, "reconnect": watch, "reboot_after_min": reboot_s // 60})
        time.sleep(EVERY_S)


if __name__ == "__main__":
    sys.exit(main())
