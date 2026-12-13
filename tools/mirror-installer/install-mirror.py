#!/usr/bin/env python3
"""
Lemon Glass Panes mirror installer for Mac and Linux (Gen 1, the Qualcomm MSM8916 board). Same steps as install-mirror.ps1:

  1. uses adb/fastboot from PATH, else downloads Google's platform-tools into ~/.cache/lemonglass,
  2. downloads the lemon glass panes 2AO release (or uses --image-dir) and checks every SHA-256,
  3. writes userdata-yours.sparse with YOUR adb key in place of the shared project key (and Wi-Fi, network adb if asked),
  4. after you type FLASH, flashes system + your userdata in fastboot and reboots,
  5. finishes over USB: app, permissions, launcher, Wi-Fi, pairing code.
With --from-stock (an image with venus slots): first keeps this mirror's own video firmware (venus_from_stock.py), and
flashes nothing past the probe until the backup is done and the files pass.

Run it with: sh install-mirror.sh   (or python3 install-mirror.py --help)
Flashing userdata ERASES the mirror. Keep install-mirror.ps1 and this file in step (a test compares their constants).
"""
from __future__ import annotations

import argparse
import getpass
import hashlib
import io
import json
import os
import platform
import re
import shlex
import shutil
import subprocess
import sys
import time
import urllib.request
import zipfile
from pathlib import Path


SHIPPED_KEY = "QAAAAMGY8dO/CDkPk+Dk9GVzVzjw0JoAZ1gDRyFkwt973iK9T02t1kIv+roncxy7+xgMct7jmTojr1/almR0OMvLJgeeVoO5vbgIvBkIMwgkGqQmYG2FBpNT9K0pgEA7eZZVutIloL/521OHWAQWT1TrvExGV6pQUvcjM7ncvvwzqcUC3KBQL6LaWXyeR6mVko3pT6G/nh4pHmRTtv7gCx3+tW5XRP/5+jJ8Ho1hQSMn6LHXsdeuoIeg5AIq9Nyy4yv3kcmLjVEY4myH6RzLZnKU7QvWOQ9VWNM/Ss2cegTWDOC/Dhr6V+BPFJJpKG9uAqbKcVxApQNl0vzIL3X5l2zBvQt3ybO+IQTWWbscpdnpORVrygTeYr0W4qv0j6aI5vv/3Pqfl7ARVqrVtZ/prRvsLmtsBx59igEZIoV2V2BSduHuKTdLw5LcXbfgMHqM09+BOUO7RCfRKL5MfxfvN3aSnib9XMoa7VGnzAE6B13mBXqQWt4JW1HxnNRtaag5j+Hmja7cIjGxwvR722rOXNdjofVo7c/c/Hu2EMVda9SfqAaR8vcNGDJGpHrAiUH8Q28RXcUmb3z23mmJ8BvT7wKVtVxWxf7UlFTBM6qbs7IsMk+CE8trL+deDp4kujbMXAuhX/ItffnXkcNezhv9DMn5rJP4dLfMZbUf8UGlGAWXuq0xJJEohQEAAQA="
KEY_CHARS = 700
NET_ADB_OFF = b"0000 glass-panes-network-adb"
NET_ADB_ON = b"5555 glass-panes-network-adb"
WIFI_HEAD = b"# glass-panes-wifi: the installer writes your network here\n"
WIFI_SIZE = 512
RELEASE_TAG = "lemonglass-panes-2ao-v1.2.1209"
IMAGE_RELEASE_API = f"https://api.github.com/repos/git-nimrod/glass-panes/releases/tags/{RELEASE_TAG}"
RELEASES_API = "https://api.github.com/repos/git-nimrod/glass-panes/releases?per_page=30"
PLATFORM_TOOLS_URL = "https://dl.google.com/android/repository/platform-tools-latest-{os}.zip"
KIOSK = "com.nimrod.mirrorkiosk"
UA = {"User-Agent": "glass-panes-installer"}


class Stop(Exception):
    """A plain-words reason to stop."""


def say(msg="", color=None):
    codes = {"green": "32", "red": "31", "yellow": "33", "cyan": "36"}
    print(f"\033[{codes[color]}m{msg}\033[0m" if color and sys.stdout.isatty() else msg, flush=True)


# ---- pure parts (tested) ----

def swap_once(buf: bytearray, old: bytes, new: bytes, what="the project key") -> int:
    if len(old) != len(new):
        raise Stop(f"internal: the old and new {what} differ in length.")
    n = buf.count(old)
    if n == 0:
        raise Stop(f"{what} was not found in userdata.sparse. Is this a lemon glass panes 2AO (or mirror-android) image?")
    if n > 1:
        raise Stop(f"{what} appears {n} times in userdata.sparse; the file is not as expected.")
    at = buf.find(old)
    buf[at:at + len(old)] = new
    return at


def pad_block(text: bytes, size: int = WIFI_SIZE) -> bytes:
    """Same bytes as pad_block in add-wifi-placeholder.py and Pad-Block in install-mirror.ps1."""
    if len(text) > size:
        raise Stop(f"the Wi-Fi entry is too long for the space in userdata ({len(text)} of {size} bytes).")
    out = bytearray(text)
    while len(out) < size:
        n = min(64, size - len(out))
        out += b"\n" if n == 1 else b"#" + b"." * (n - 2) + b"\n"
    return bytes(out)


def wpa_psk(passphrase: str, ssid: bytes) -> bytes:
    return hashlib.pbkdf2_hmac("sha1", passphrase.encode("ascii"), ssid, 4096, 32)


def wifi_block(ssid: str, password: str, hidden: bool) -> bytes:
    s = ssid.encode("utf-8")
    if not 1 <= len(s) <= 32:
        raise Stop(f"a Wi-Fi network name is 1 to 32 bytes; '{ssid}' is {len(s)}.")
    lines = ["network={", "\tssid=" + s.hex()]
    if hidden:
        lines.append("\tscan_ssid=1")
    if password:
        if re.fullmatch(r"[0-9a-fA-F]{64}", password):
            psk = password.lower()
        elif 8 <= len(password) <= 63 and re.fullmatch(r"[\x20-\x7e]+", password):
            psk = wpa_psk(password, s).hex()
        else:
            raise Stop("a WPA password is 8 to 63 plain characters (letters, digits, symbols, spaces), or 64 hex digits.")
        lines += [f"\tpsk={psk}", "\tkey_mgmt=WPA-PSK"]
    else:
        lines.append("\tkey_mgmt=NONE")
    lines += ["\tpriority=1", "}"]
    return pad_block(("\n".join(lines) + "\n").encode("ascii"))


def read_key(path: Path) -> str:
    lines = [l for l in path.read_text().splitlines() if l.strip()]
    if len(lines) != 1:
        raise Stop(f"expected exactly one key in {path}.")
    key = lines[0].split()[0]
    import base64
    try:
        raw = base64.b64decode(key, validate=True)
    except Exception:
        raise Stop(f"{path} is not an adb public key.")
    if len(key) != KEY_CHARS or len(raw) != 524:
        raise Stop(f"{path} is not an Android adb RSA public key (wrong size).")
    if key == SHIPPED_KEY:
        raise Stop(f"{path} IS the shared project key. Use your own key.")
    return key


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def verify_sha(folder: Path, required: list[str]) -> None:
    sums = folder / "SHA256SUMS"
    if not sums.exists():
        raise Stop(f"SHA256SUMS not found in {folder}. Download it from the release.")
    seen = set()
    for line in sums.read_text().splitlines():
        m = re.match(r"^\s*([0-9a-fA-F]{64})\s+\*?(.+?)\s*$", line)
        if not m or not (folder / m.group(2)).exists():
            continue
        if sha256(folder / m.group(2)) != m.group(1).lower():
            raise Stop(f"{m.group(2)} does not match its published SHA-256. Do not flash it. Download it again.")
        say(f"  ok  {m.group(2)}", "green")
        seen.add(m.group(2))
    for r in required:
        if r not in seen:
            raise Stop(f"{r} is missing, or not listed in SHA256SUMS.")


def newest_app(releases: list) -> dict | None:
    best = None
    for r in releases:
        m = re.fullmatch(r"app-v(\d+)\.(\d+)\.(\d+)", r.get("tag_name", ""))
        if r.get("draft") or not m:
            continue
        v = tuple(int(x) for x in m.groups())
        name = "mirror-kiosk-v{}.{}.{}.apk".format(*v)
        asset = next((a for a in r.get("assets", []) if a.get("name") == name), None)
        d = re.fullmatch(r"sha256:([0-9a-f]{64})", (asset or {}).get("digest") or "")
        if asset and d and (best is None or v > best["v"]):
            best = {"v": v, "url": asset["browser_download_url"], "name": name, "sha": d.group(1)}
    return best


# ---- downloads and tools ----

def get_json(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60) as r:
        return json.load(r)


def download(url: str, dest: Path, sha: str | None = None) -> None:
    part = dest.with_name(dest.name + ".part")
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=120) as r, open(part, "wb") as f:
        shutil.copyfileobj(r, f, 1 << 20)
    if sha and sha256(part) != sha:
        part.unlink()
        raise Stop(f"{dest.name} did not match its published SHA-256 after downloading. Run the installer again.")
    part.replace(dest)


def need_tools(tools_dir: Path) -> None:
    """adb and fastboot from PATH, else Google's platform-tools (from dl.google.com over HTTPS) in tools_dir."""
    if shutil.which("adb") and shutil.which("fastboot"):
        return
    pt = tools_dir / "platform-tools"
    if not (pt / "adb").exists():
        osname = {"Darwin": "darwin", "Linux": "linux"}.get(platform.system())
        if not osname:
            raise Stop("On Windows use 'Install Glass Panes mirror.cmd'.")
        say(f"\nadb/fastboot are not on this computer. Downloading Google's platform-tools into {tools_dir}...")
        tools_dir.mkdir(parents=True, exist_ok=True)
        with urllib.request.urlopen(urllib.request.Request(PLATFORM_TOOLS_URL.format(os=osname), headers=UA), timeout=120) as r:
            data = r.read()
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            z.extractall(tools_dir)
        for t in ("adb", "fastboot"):
            (pt / t).chmod(0o755)
    os.environ["PATH"] = f"{pt}{os.pathsep}{os.environ['PATH']}"
    say(f"  ok  using Google's platform-tools from {pt}", "green")


def sum_of(folder: Path, name: str) -> str:
    """The SHA-256 SHA256SUMS lists for `name` ("" when it isn't listed). verify_sha has already checked the file against it."""
    for line in (folder / "SHA256SUMS").read_text().splitlines():
        m = re.match(r"^\s*([0-9a-fA-F]{64})\s+\*?(.+?)\s*$", line)
        if m and m.group(2) == name:
            return m.group(1).lower()
    return ""


def read_system_check(path: Path, image_sha: str) -> dict | None:
    """system-check.md5 (scripts/system_check.py): first line names the system.img it was made from, then md5 + path per file.
    None when it is missing or for another image. Paths are case-sensitive (Arcturus.ogg and arcturus.ogg both exist)."""
    if not path.exists():
        return None
    lines = path.read_text().splitlines()
    m = re.search(r"sha256 ([0-9a-f]{64})\s*$", lines[0]) if lines else None
    if len(lines) < 2 or not m or m.group(1) != image_sha:
        return None
    out = {}
    for line in lines[1:]:
        m = re.match(r"^([0-9a-f]{32})\s+(/system/\S+)\s*$", line)
        if m:
            out[m.group(2)] = m.group(1)
    return out


def batches(paths: list[str], limit: int = 3000) -> list[str]:
    """Paths joined into commands under `limit` characters: Android 6's adbd takes a command of up to 4 KB."""
    out, cur = [], ""
    for p in paths:
        if cur and len(cur) + len(p) > limit:
            out.append(cur)
            cur = ""
        cur += " " + p
    if cur:
        out.append(cur)
    return out


def compare_md5(expect: dict, output: str) -> tuple[int, list[str]]:
    """How many files md5sum read, and which of them differ from the list."""
    read, bad = 0, []
    for line in output.splitlines():
        m = re.match(r"^([0-9a-f]{32})\s+(/system/\S+?)\s*$", line)
        if m:
            read += 1
            if expect.get(m.group(2)) != m.group(1):
                bad.append(m.group(2))
    return read, bad


def system_written(image_sha: str, skip_venus: bool = False) -> str:
    """Public issue #38 (same check as install-mirror.ps1): md5 of every file adb's shell can read against system-check.md5, as
    soon as adb answers, before waiting for a boot that would never finish. Returns "ok", "skipped" or "bad"."""
    expect = read_system_check(Path(__file__).resolve().parent / "system-check.md5", image_sha)
    if expect is not None and skip_venus:          # the slots hold this mirror's own venus now, not the image's placeholders
        expect = {p: m for p, m in expect.items() if not p.startswith("/system/etc/firmware/venus.")}
    if expect is None:
        say("  (no system-check.md5 for this system.img next to the installer, so system isn't checked)")
        return "skipped"
    for _ in range(12):                                   # adb can answer before /system is mounted
        if adb("shell", "test -f /system/build.prop && echo yes") == "yes":
            break
        time.sleep(5)
    say(f"Checking that system was written in full ({len(expect)} files, about a minute)...")
    paths = sorted(expect)
    read, bad = 0, []
    for b in batches(paths):
        r, x = compare_md5(expect, adb("shell", "md5sum" + b))
        read += r
        bad += x
    if read < int(len(paths) * 0.9):
        say(f"  Could not read enough of system to check it ({read} of {len(paths)} files), so it isn't checked.", "yellow")
        return "skipped"
    if not bad:
        say(f"  ok  system matches the image ({read} files)", "green")
        return "ok"
    say(f"  {len(bad)} of {read} system files did not come out as written, for example:", "yellow")
    for p in bad[:5]:
        say(f"      {p}", "yellow")
    return "bad"


def stop_system_bad() -> None:
    raise Stop("System still doesn't match the image after writing it again (see public issue #38 for a case like this).\n"
               "Android won't start properly like this, so the installer stops here. Nothing is broken for good: the mirror still goes\n"
               "into fastboot (VOL- at power-on, or adb reboot bootloader) and can be flashed again. Please open an issue at\n"
               "https://github.com/git-nimrod/glass-panes/issues with how you flashed, the stock software build the mirror had and the\n"
               "output of: adb shell getprop ro.bootimage.build.fingerprint  and  adb shell uname -a")


def get_image(folder: Path) -> None:
    say(f"\nGetting the lemon glass panes 2AO image from GitHub into {folder}...")
    folder.mkdir(parents=True, exist_ok=True)
    rel = get_json(IMAGE_RELEASE_API)
    for name in ("SHA256SUMS", "userdata.sparse", "system.img"):
        asset = next((a for a in rel.get("assets", []) if a.get("name") == name), None)
        m = re.fullmatch(r"sha256:([0-9a-f]{64})", (asset or {}).get("digest") or "")
        if not m:
            raise Stop(f"The release has no {name} with a published SHA-256.")
        f = folder / name
        if f.exists() and sha256(f) == m.group(1):
            say(f"  ok  {name} (already here)", "green")
            continue
        mb = round(asset["size"] / 1048576)
        say(f"  downloading {name} ({mb} MB){'; this can take a while' if mb > 500 else ''}...")
        download(asset["browser_download_url"], f, m.group(1))
        say(f"  ok  {name}", "green")


# ---- the mirror ----

def run(*args, check=True) -> str:
    p = subprocess.run(list(args), capture_output=True, text=True)
    if check and p.returncode != 0:
        raise Stop(f"{' '.join(args)} failed: {(p.stderr or p.stdout).strip()}")
    return (p.stdout or "") + (p.stderr or "")


def adb(*args, check=False) -> str:
    return run("adb", *args, check=check).strip()


def wait_fastboot() -> None:
    for i in range(180):
        listed = [l for l in run("fastboot", "devices", check=False).splitlines() if re.search(r"\sfastboot\s*$", l)]
        if len(listed) == 1:
            say("  ok  the mirror is in fastboot", "green")
            return
        if len(listed) > 1:
            raise Stop("more than one device is in fastboot. Unplug the others and run the installer again.")
        if i == 0:
            say("  waiting for the mirror in fastboot (hold VOL- while switching the mirror on, about 5 seconds)...")
            if platform.system() == "Linux":
                say("  (Linux: if it never shows up, your user may not be allowed to use it. On Debian/Ubuntu run")
                say("   'sudo apt install android-sdk-platform-tools-common', unplug and replug the cable.)")
        time.sleep(5)
    raise Stop("the mirror did not show up in fastboot within 15 minutes. Check that it is a data cable (many only charge) and try another USB port.")


def fastboot_step(*args) -> None:
    if subprocess.run(["fastboot", *args]).returncode != 0:
        raise Stop(f"fastboot {' '.join(args)} failed. Nothing after it was done; fix the cause and run the installer again (it is safe to repeat).")


def use_one_mirror(state) -> None:
    for _ in range(120):
        ready = [l.split()[0] for l in adb("devices").splitlines()[1:] if re.match(r"^\S+\s+device$", l)]
        usb = [d for d in ready if ":" not in d]
        if len(usb) > 1:
            raise Stop(f"more than one device is plugged in by USB ({', '.join(usb)}). Unplug the others and run again with --setup-only.")
        if usb or len(ready) == 1:
            os.environ["ANDROID_SERIAL"] = (usb or ready)[0]
            return
        time.sleep(5)
    if state["flashed"]:
        no_adb_after_flash(state)
    raise Stop("no mirror showed up in 'adb devices' within 10 minutes. Check the USB cable, then run again with --setup-only.")


def no_adb_after_flash(state) -> None:
    say("\nThe flash finished, but the mirror never showed up over USB after Android started.", "yellow")
    say("Some mirrors never do once Android is running, so the installer can't finish the setup over the cable. That's OK:")
    if state["wifi_in_image"]:
        say(f"  - Your Wi-Fi network is already in the image, so the mirror should join '{state['ssid']}' by itself.")
    else:
        say("  - Unplug the USB cable and plug an Ethernet cable into the mirror (Ethernet doesn't work while the USB cable is in).")
    if not state["launcher_free"]:
        say("  - This image still has Android's stock launcher, so the mirror can stay on 'Select a home app'. Flash a newer 2AO image.")
    say("  - Pair it in Home Assistant with the six-digit code on the mirror's screen (Lemon Glass Panes > Mirrors > Add mirror >")
    say("    Pair with a code). Your router's device list shows the mirror's address.")
    sys.exit(2)


def wait_booted(state) -> None:
    say("Waiting for Android to finish starting (the first boot can take about 5 minutes)...")
    use_one_mirror(state)
    for _ in range(120):
        if adb("shell", "getprop", "sys.boot_completed") == "1":
            time.sleep(10)
            return
        time.sleep(5)
    raise Stop("Android did not finish starting within 10 minutes. Unplug the mirror's power, plug it back in, then run again with --setup-only.")


def get_app() -> Path:
    say("Looking for the newest Mirror Kiosk app on GitHub...")
    best = newest_app(get_json(RELEASES_API))
    if not best:
        raise Stop("No Mirror Kiosk release with a published SHA-256 was found on GitHub. Download the APK yourself and run again with --app-apk <file>.")
    f = Path(os.environ.get("TMPDIR", "/tmp")) / best["name"]
    say(f"  downloading {best['name']} (about 90 MB)...")
    download(best["url"], f, best["sha"])
    say(f"  ok  {best['name']} matches its published SHA-256", "green")
    return f


def finish_setup(a, state) -> None:
    wait_booted(state)
    say("\nFinishing the setup on the mirror...", "cyan")
    where = adb("shell", "pm", "path", KIOSK)
    if not where or a.app_apk:
        apk = Path(a.app_apk) if a.app_apk else get_app()
        if not apk.exists():
            raise Stop(f"App file not found: {apk}")
        say(f"  installing {apk.name}...")
        run("adb", "install", "-r", str(apk))
        if not adb("shell", "pm", "path", KIOSK):
            raise Stop("The app did not install. Check the messages above.")
        say("  ok  the Mirror Kiosk app is installed", "green")
    else:
        say("  ok  the Mirror Kiosk app is " + ("built into this image" if "/system/priv-app/" in where else "installed"), "green")
    for perm in ("CAMERA", "RECORD_AUDIO", "ACCESS_COARSE_LOCATION"):
        adb("shell", "pm", "grant", KIOSK, f"android.permission.{perm}")
    adb("shell", "dpm", "set-active-admin", f"{KIOSK}/.ScreenAdmin")
    say("  ok  camera, microphone and location allowed; screen switch ready", "green")
    if adb("shell", "pm", "path", "com.android.launcher3"):
        hide = adb("shell", "pm", "hide", "com.android.launcher3")
        if "new hidden state: true" in hide:
            say("  ok  Android's stock launcher is hidden, so the mirror won't ask which home app to use", "green")
        else:
            say(f"  Could not hide Android's stock launcher, so the mirror may ask 'Select a home app'. Android said: {hide}", "yellow")
            say("  Try once more by hand: adb shell pm hide com.android.launcher3", "yellow")
    start = f"am start -n {KIOSK}/.MainActivity"
    if a.wifi_ssid and not state["wifi_in_image"]:
        pw = getpass.getpass(f"Wi-Fi password for '{a.wifi_ssid}' (leave empty for an open network): ")
        start += " --es wifi_ssid " + shlex.quote(a.wifi_ssid)
        if pw:
            start += " --es wifi_pass " + shlex.quote(pw)
        if a.wifi_hidden:
            start += " --es wifi_hidden 1"
        say("  sent the Wi-Fi network to the mirror; waiting for it to join...")
    adb("shell", start)
    ip = ""
    for _ in range(30):
        m = re.search(r"inet (\d+\.\d+\.\d+\.\d+)", adb("shell", "ip", "-f", "inet", "addr", "show", "wlan0"))
        if m:
            ip = m.group(1)
            break
        time.sleep(3)
    if ip:
        say(f"  ok  the mirror is on Wi-Fi at {ip}", "green")
    else:
        say("  The mirror is not on Wi-Fi yet. Run again with --setup-only --wifi-ssid \"<your network>\".", "yellow")
    say("\nNow pair it: the mirror shows a six-digit code.", "cyan")
    say("In Home Assistant: Lemon Glass Panes (sidebar) > Mirrors > Add mirror > Pair with a code. Type the code and "
        + (f"the address {ip}." if ip else "the mirror's address."))


_vfs = None


def venus_step(a, folder: Path, system: Path) -> Path:
    """This mirror's own venus into system-yours.img. Nothing past the probe is flashed before this returns."""
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    import venus_from_stock as vfs                 # only needed for this step
    global _vfs
    _vfs = vfs
    slots_file = folder / "venus-slots.json"
    if not slots_file.exists():
        raise Stop(f"venus-slots.json isn't in {folder}: --from-stock and --venus-from need an image with venus slots.")
    verify_sha(folder, ["venus-slots.json"])
    slots = vfs.load_slots(slots_file)
    venus_dir = Path(a.venus_from) if a.venus_from else None
    if not venus_dir:
        if a.no_flash:
            raise Stop("--from-stock flashes the probe, so it can't run with --no-flash. Use --venus-from <folder> --no-flash.")
        probe = folder / "probe-userdata.sparse"
        if not probe.exists():
            raise Stop(f"probe-userdata.sparse isn't in {folder}.")
        verify_sha(folder, ["probe-userdata.sparse"])
        dest = Path(a.stock_backup_dir) if a.stock_backup_dir else \
            Path.home() / "Downloads" / time.strftime("lululemon-mirror-stock-backup-%Y%m%d-%H%M")
        say("\n*** Step 1 of 2: keep this mirror's own video firmware ***", "cyan")
        say("This flashes ONLY userdata with a small read-only helper app (Glassworks' stock probe). lululemon's system stays for")
        say("now, but your Lululemon Studio sign-in and setup are erased. Then this computer joins the mirror's own Wi-Fi and copies")
        say(f"every readable file of lululemon's /system to {dest}")
        say("This computer needs Wi-Fi. Put the mirror in fastboot: power switch off, hold VOL-, switch on, keep holding ~5 s.")
        if input("Type PROBE to continue, anything else to stop: ").strip() != "PROBE":
            raise Stop("Stopped. Nothing was flashed.")
        wait_fastboot()
        fastboot_step("getvar", "product")
        fastboot_step("-S", "0", "flash", "userdata", str(probe))
        fastboot_step("reboot")
        try:
            vfs.join_wifi(say)
            venus_dir = vfs.backup(dest, say)
        except vfs.VenusError as e:
            raise Stop(f"{e}\nNothing past the probe was flashed; lululemon's system is still on the mirror.")
        if not vfs.backup_done(dest):
            raise Stop("The backup didn't finish, so nothing more is flashed.")
    say(f"\nChecking this mirror's video firmware in {venus_dir}...")
    try:
        own = vfs.read_own(venus_dir, slots)
        yours = folder / "system-yours.img"
        say("  ok  all 7 venus files, signed by lululemon. Copying system.img to system-yours.img (about 1 GB)...", "green")
        shutil.copyfile(system, yours)
        try:
            vfs.fill(yours, slots, own)
        except vfs.VenusError:
            yours.unlink(missing_ok=True)
            raise
    except vfs.VenusError as e:
        raise Stop(f"{e}\nNothing was flashed past the probe. Keep the backup folder and open an issue with its MANIFEST.tsv and props.txt.")
    say("  ok  system-yours.img has this mirror's own video firmware; the download is untouched.", "green")
    return yours


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Install Lemon Glass Panes on a Gen 1 mirror (Mac/Linux).")
    ap.add_argument("--image-dir")
    ap.add_argument("--key-pub", default=str(Path.home() / ".android" / "adbkey.pub"))
    ap.add_argument("--no-flash", action="store_true", help="only prepare userdata-yours.sparse")
    ap.add_argument("--network-adb", action="store_true")
    ap.add_argument("--wifi-ssid")
    ap.add_argument("--wifi-hidden", action="store_true")
    ap.add_argument("--app-apk")
    ap.add_argument("--setup-only", action="store_true", help="only the after-boot setup on a running mirror")
    ap.add_argument("--tools-dir", default=str(Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "lemonglass"))
    ap.add_argument("--guided", action="store_true")
    ap.add_argument("--from-stock", action="store_true",
                    help="keep this mirror's own video firmware: probe, back up lululemon's /system, put venus into system-yours.img")
    ap.add_argument("--venus-from", help="a folder that already holds this mirror's venus.* (from an earlier backup); no probe")
    ap.add_argument("--stock-backup-dir", help="where --from-stock keeps the copy of lululemon's /system")
    a = ap.parse_args(argv)
    here = Path(__file__).resolve().parent
    state = {"flashed": False, "wifi_in_image": False, "launcher_free": False, "ssid": a.wifi_ssid}
    if not a.app_apk:
        apks = sorted(here.glob("mirror-kiosk-v*.apk"), reverse=True)
        a.app_apk = str(apks[0]) if apks else None
    say("\nLemon Glass Panes mirror installer", "cyan")
    if a.guided and not a.wifi_ssid:
        a.wifi_ssid = input("Name of the Wi-Fi network the mirror should join (leave empty to skip): ").strip() or None
        if a.wifi_ssid and not a.wifi_hidden:
            a.wifi_hidden = input("Is it a hidden network? (y/N) ").strip().lower().startswith("y")
        state["ssid"] = a.wifi_ssid
    tools = Path(a.tools_dir)
    if a.setup_only:
        need_tools(tools)
        finish_setup(a, state)
        return 0
    folder = Path(a.image_dir) if a.image_dir else None
    if not folder and (here / "userdata.sparse").exists() and (here / "SHA256SUMS").exists():
        folder = here
    if not folder:
        folder = Path.home() / "Downloads" / RELEASE_TAG
        get_image(folder)
    if not a.no_flash:
        need_tools(tools)
    system, udata, out = folder / "system.img", folder / "userdata.sparse", folder / "userdata-yours.sparse"
    if not udata.exists():
        raise Stop(f"userdata.sparse not found in {folder}.")
    if not a.no_flash and not system.exists():
        raise Stop(f"system.img not found in {folder}.")
    say("\nChecking the downloads...")
    verify_sha(folder, ["userdata.sparse"] + ([] if a.no_flash else ["system.img"]))

    kp = Path(a.key_pub)
    if not kp.exists():
        say("\nNo adb key yet; creating one with 'adb start-server'...")
        need_tools(tools)
        adb("start-server")
    if not kp.exists():
        raise Stop(f"could not find or create your adb public key at {kp}.")
    key = read_key(kp)
    say(f"Using your adb key: {kp}", "green")

    say(f"\nWriting your key into a copy of userdata ({out.name})...")
    buf = bytearray(udata.read_bytes())
    at = swap_once(buf, SHIPPED_KEY.encode(), key.encode())
    if a.network_adb:
        n = buf.count(NET_ADB_OFF)
        if n != 1:
            raise Stop(f"this userdata.sparse has no network adb setting (found {n}). Run again without --network-adb.")
        swap_once(buf, NET_ADB_OFF, NET_ADB_ON, "the network adb setting")
        say("  ok  network adb will be on (port 5555), kept across restarts", "green")
    wifi_old = pad_block(WIFI_HEAD)
    state["launcher_free"] = buf.count(wifi_old) == 1
    wifi_new = None
    if a.wifi_ssid and not a.no_flash and state["launcher_free"]:
        pw = getpass.getpass(f"Wi-Fi password for '{a.wifi_ssid}' (leave empty for an open network): ")
        wifi_new = wifi_block(a.wifi_ssid, pw, a.wifi_hidden)
        swap_once(buf, wifi_old, wifi_new, "the Wi-Fi space")
        state["wifi_in_image"] = True
        say(f"  ok  your Wi-Fi network '{a.wifi_ssid}' goes into the image (the mirror joins it by itself after flashing)", "green")
    out.write_bytes(buf)
    del buf
    check = out.read_bytes()
    problems = [
        check.count(SHIPPED_KEY.encode()) != 0 and "the project key is still in the copy",
        check.count(key.encode()) != 1 and "your key is not in the copy exactly once",
        len(check) != udata.stat().st_size and "the copy changed size",
        a.network_adb and check.count(NET_ADB_ON) != 1 and "the network adb setting is not in the copy exactly once",
        wifi_new and (check.count(wifi_new) != 1 or check.count(wifi_old) != 0) and "the Wi-Fi network is not in the copy exactly once",
    ]
    del check
    if any(problems):
        out.unlink()
        raise Stop(next(p for p in problems if p) + ".")
    say(f"  ok  your key is in {out.name} (at byte {at}); the download is untouched.", "green")
    system_yours = None
    if a.from_stock or a.venus_from:
        system_yours = venus_step(a, folder, system)
        system = system_yours
    if a.no_flash:
        say("\n--no-flash: stopping here. Nothing was sent to the mirror.", "cyan")
        if system_yours:
            say(f"{system_yours.name} holds lululemon's video firmware: keep it to yourself and delete it when you're done.", "yellow")
        return 0

    say("\n*** This ERASES the mirror and installs Lemon Glass Panes. It cannot be undone. ***", "red")
    say("Lemon Glass Panes is a community project, not made by, affiliated with or endorsed by lululemon. Flashing ends", "yellow")
    say("Lululemon Studio on this mirror (their terms don't allow other software, so they can close your Studio account)", "yellow")
    say("and almost certainly voids any warranty. No lululemon apps are installed. Your hardware, your risk.", "yellow")
    say("Connect the USB cable and put the mirror in fastboot: with the power switch off, hold VOL- and switch it on, keep")
    say("holding about 5 seconds (the screen stays black). A mirror already running Lemon Glass Panes: adb reboot bootloader.")
    if input("Type FLASH to continue, anything else to stop: ").strip() != "FLASH":
        if state["wifi_in_image"]:
            out.unlink()
            say(f"Stopped. Nothing was flashed. {out.name} held your Wi-Fi key, so it was deleted.")
        else:
            say(f"Stopped. Nothing was flashed. {out.name} is ready whenever you are.")
        return 0
    try:
        wait_fastboot()
        fastboot_step("getvar", "product")
        fastboot_step("flash", "system", str(system))
        fastboot_step("-S", "0", "flash", "userdata", str(out))
        fastboot_step("reboot")
    finally:
        if state["wifi_in_image"] and out.exists():
            out.unlink()
            say(f"  (deleted {out.name}: it held your Wi-Fi key)")
    state["flashed"] = True
    say("\nRebooting. The first boot is slow (up to about 5 minutes).")
    use_one_mirror(state)
    image_sha = sum_of(folder, "system.img")
    if system_written(image_sha, skip_venus=bool(system_yours)) == "bad":
        say("\nThe installer can erase system and write it again (that fixed it on the one mirror where this was seen). Your userdata")
        say("(and your Wi-Fi network in it) stays as it is.")
        if input("Type AGAIN to write system again, anything else to stop: ").strip() != "AGAIN":
            stop_system_bad()
        adb("reboot", "bootloader")
        wait_fastboot()
        if subprocess.run(["fastboot", "erase", "system"]).returncode != 0:
            say("  (the mirror would not erase system; writing it again without that)", "yellow")
        fastboot_step("flash", "system", str(system))
        fastboot_step("reboot")
        say("\nRebooting again.")
        use_one_mirror(state)
        if system_written(image_sha, skip_venus=bool(system_yours)) == "bad":
            stop_system_bad()
    finish_setup(a, state)
    if system_yours:
        result = _vfs.check_on_mirror(adb)
        say({"pass": "  PASS  hardware video decoding is on",
             "fail": "  FAIL  the mirror refused the video firmware. Open an issue with: adb shell \"dmesg | grep -i -E 'venus|vidc'\"",
             "unknown": "  ??  couldn't tell yet. Play a video pane, then: adb shell \"dmesg | grep -i venus\""}[result],
            {"pass": "green", "fail": "red", "unknown": "yellow"}[result])
        system_yours.unlink(missing_ok=True)
        say(f"  (deleted {system_yours.name}: it held lululemon's files; your backup folder keeps them)")
    if a.network_adb:
        say("adb over the network is on and stays on after restarts: adb connect <mirror address>:5555", "yellow")
        say("Unplug the USB cable first: while USB is connected, Android 6 gives the approval to USB.", "yellow")
    say("\nDone. After pairing, app updates come from Home Assistant (Settings > Updates).", "cyan")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Stop as e:
        say(f"\n{e}", "red")
        sys.exit(1)
    except KeyboardInterrupt:
        say("\nStopped.")
        sys.exit(130)
