"""
Lemon Glass Panes on a Mirror 1.1 (stock Android 10): install and undo.

What install does, in order (nothing is written before the backup is made and checked, and you type INSTALL):
  1. Serial: stops stock U-Boot, checks it is the tested Mirror 1.1, reads its settings (printenv), then `ums 0 mmc 2`
     so the mirror's storage shows up on this computer as a USB disk.
  2. Checks the partition table, backs up the whole storage to one file and checks the file.
  3. Makes the boot image: the mirror's own boot_a + the official Magisk v31.1 + our small overlay (adb key, module move).
     RAM test first, as Glassworks proved it: stock kernel + dtbo loaded into RAM by U-Boot, the patched ramdisk sent
     into RAM over fastboot, booted with /data on a RAM disk, and the app started. Nothing is written for this.
  4. Writes it to boot_b (unused on this board), then U-Boot's saved settings (4 KB at 4 MiB) with a start command that
     boots it with stock Android from slot A, then clears the start of userdata (a fresh /data is needed: the stock data
     is locked to the stock key store) and the recovery command in misc. Each write is read back.
  5. Gives the storage back, restarts the mirror, then over adb: pushes the Magisk module with the app, restarts twice,
     sends Wi-Fi and shows how to pair.
Never touched: boot0/boot1 (signed U-Boot), boot_a, dtbo_a, vbmeta_a, super. Undo writes the backup back
(only the parts that differ), which puts the mirror back exactly as it was.
"""
from __future__ import annotations

import importlib.util
import os
import re
import shutil
import sys
import tempfile
import time
import urllib.request
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO_MODULE = HERE.parents[1] / "mirror-app" / "android" / "mirror11-magisk"
MODULE_DIR = HERE / "mirror11-magisk" if (HERE / "mirror11-magisk").is_dir() else REPO_MODULE
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(MODULE_DIR))

import bootpatch  # noqa: E402
import build_module  # noqa: E402
import emmc  # noqa: E402
import mirror11  # noqa: E402


def _gen1():
    """The Gen 1 installer's download, adb and after-boot steps (one copy of them)."""
    for p in (HERE / "install-mirror.py", HERE.parent / "mirror-installer" / "install-mirror.py"):
        if p.exists():
            spec = importlib.util.spec_from_file_location("install_mirror", p)
            mod = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(mod)
            return mod
    raise SystemExit("install-mirror.py is missing next to this file.")


g1 = _gen1()
say, Stop = g1.say, g1.Stop
USERDATA_CLEAR = 16 * 1024 * 1024
RAM_DATA_KB = 393216          # /data on ram0 for the RAM test (Glassworks' verified size)
BCB = 1024
MODULE_DONE = "/data/local/tmp/lemonglass-module.done"


# ---- serial ----

def parse_printenv(text: str) -> dict:
    env = {}
    for line in text.splitlines():
        line = line.strip()
        if "=" in line and not line.startswith(("Environment size", mirror11.PROMPT, "printenv")):
            k, v = line.split("=", 1)
            env[k] = v
    return env


def board_check(ub: mirror11.UBoot, log_path: Path) -> dict:
    say("Plug the mirror's power in now. Waiting for U-Boot (60 s)...")
    try:
        ub.wait_prompt(60, poke=True)
        out = {c: ub.run(c) for c in ("version", "mmc dev 2", "mmc part", "lock_status", "hab_status", "printenv")}
    except TimeoutError:
        raise Stop("No u-boot=> prompt. Check the wiring (TX/RX crossed, 1.8 V) and try again.")
    finally:
        log_path.write_text(mirror11.redact("".join(ub.log)), encoding="utf-8")
    ok, notes = mirror11.judge(out)
    for n in notes:
        say(" - " + n, "yellow")
    if not ok:
        raise Stop(f"This board differs from the tested Mirror 1.1. Nothing was changed. Log: {log_path}")
    say("  ok  this is the Mirror 1.1 we know", "green")
    return parse_printenv(out["printenv"])


def open_storage(ub: mirror11.UBoot):
    before = {c[0] for c in emmc.candidates()}
    ub.ums()
    say("Waiting for the mirror's storage to show up as a USB disk...")
    for _ in range(60):
        new = [c for c in emmc.candidates() if c[0] not in before]
        if len(new) == 1:
            path, size, name = new[0]
            say(f"  ok  {path}  {size / 1e9:.1f} GB  {name}", "green")
            emmc.release(path)
            f = open(path, "r+b", buffering=0)
            try:
                return path, f, emmc.check_board(f)
            except emmc.DiskError:
                f.close()
                raise
        if len(new) > 1:
            raise Stop("More than one new disk showed up. Unplug other USB drives and run again.")
        time.sleep(1)
    raise Stop("The mirror's storage didn't show up. Check the USB cable to the mirror's micro-USB port (a data cable).")


def close_storage(ub: mirror11.UBoot, path: str, f) -> None:
    f.close()
    emmc.give_back(path)
    ub.stop_ums()


# ---- install ----

def adb_key() -> bytes:
    pub = Path.home() / ".android" / "adbkey.pub"
    if not pub.exists():
        g1.run("adb", "start-server", check=False)
    if not pub.exists():
        raise Stop(f"No adb key at {pub}. Run 'adb devices' once and try again.")
    return pub.read_bytes().strip() + b"\n"


def magisk_bins(folder: Path, apk_arg: str | None) -> dict:
    apk = Path(apk_arg) if apk_arg else folder / "Magisk-v31.1.apk"
    if not apk.exists():
        say("Downloading the official Magisk v31.1 from GitHub...")
        g1.download(bootpatch.MAGISK_URL, apk, bootpatch.MAGISK_SHA256)
    return bootpatch.magisk_binaries(apk.read_bytes())


def overlay(key: bytes) -> dict:
    o = MODULE_DIR / "overlay"
    lf = lambda p: p.read_bytes().replace(b"\r\n", b"\n")
    return {"lemonglass.rc": (0o644, lf(o / "lemonglass.rc")),
            "sbin/lemonglass-setup.sh": (0o755, lf(o / "lemonglass-setup.sh")),
            "sbin/lemonglass-adbkey.pub": (0o644, key)}


def overlay_ramtest(key: bytes) -> dict:
    o = MODULE_DIR / "overlay"
    lf = lambda p: p.read_bytes().replace(b"\r\n", b"\n")
    return dict(overlay(key), **{"ramtest.rc": (0o644, lf(o / "ramtest.rc")),
                                 "sbin/ramtest-prep.sh": (0o755, lf(o / "ramtest-prep.sh"))})


def chunks(args: str, size: int = 400) -> list[str]:
    """The kernel command line in four pieces short enough for U-Boot's console line."""
    out, cur = [], ""
    for word in args.split():
        if cur and len(cur) + 1 + len(word) > size:
            out.append(cur)
            cur = word
        else:
            cur = f"{cur} {word}".strip()
    out.append(cur)
    if len(out) > 4:
        raise Stop("internal: kernel command line too long")
    return out + [""] * (4 - len(out))


def ram_plan(stock: bytes, parts: dict, dtbo: tuple, vb: tuple, serial: str, bins: dict, key: bytes) -> dict:
    """The U-Boot commands and ramdisk for the RAM test boot."""
    b = bootpatch.read_boot(stock)
    page, sec = b["page"], lambda n: -(-n // emmc.SECTOR)
    fdt_offset, fdt_size = dtbo
    ramdisk = bootpatch.read_boot(bootpatch.patch(stock, bins, overlay_ramtest(key)))["ramdisk"]
    args = mirror11.bootargs(serialno=serial, vbmeta_partuuid=parts["vbmeta_a"]["guid"], vbmeta_size=vb[0],
                             vbmeta_sha256=vb[1]) + f" ramdisk_size={RAM_DATA_KB}"
    fdt = emmc.DTBO_ADDR + fdt_offset
    loads = [(emmc.KERNEL_ADDR, parts["boot_a"]["first"] + page // emmc.SECTOR, sec(len(b["kernel"]))),
             (emmc.DTBO_ADDR, parts["dtbo_a"]["first"], sec(fdt_offset + fdt_size))]
    return {"loads": loads, "fdt": fdt, "args": args, "chunks": chunks(args), "ramdisk": ramdisk,
            "booti": f"booti 0x{emmc.KERNEL_ADDR:x} 0x{emmc.RAMDISK_ADDR:x}:0x{len(ramdisk):x} 0x{fdt:x}"}


def plan(f, parts: dict, defaults: dict, bins: dict, key: bytes) -> dict:
    """Everything install writes, made in memory first, and the RAM test that comes before it."""
    boot_a = emmc.read_part(f, parts, "boot_a")
    stock = boot_a[:emmc.boot_image_length(boot_a)]
    patched = bootpatch.patch(stock, bins, overlay(key))
    if len(patched) > parts["boot_b"]["sectors"] * emmc.SECTOR:
        raise Stop("The patched boot image doesn't fit in boot_b.")
    b = bootpatch.read_boot(patched)
    vb_size, vb_sha = mirror11.vbmeta_digest(emmc.read_part(f, parts, "vbmeta_a"))
    fdt_offset, fdt_size = emmc.dtbo_fdt(emmc.read_part(f, parts, "dtbo_a"))
    args = mirror11.bootargs(serialno=None, vbmeta_partuuid=parts["vbmeta_a"]["guid"], vbmeta_size=vb_size, vbmeta_sha256=vb_sha)
    env = emmc.boot_env(defaults, boot_b_lba=parts["boot_b"]["first"], page=b["page"], kernel_size=len(b["kernel"]),
                        ramdisk_offset=bootpatch.ramdisk_offset(b), ramdisk_size=len(b["ramdisk"]),
                        dtbo_lba=parts["dtbo_a"]["first"], fdt_offset=fdt_offset, fdt_size=fdt_size, args=args)
    serial = defaults.get("serial#")
    if not serial:
        raise Stop("U-Boot didn't show the mirror's serial number (serial#), which Android needs.")
    ram = ram_plan(stock, parts, (fdt_offset, fdt_size), (vb_size, vb_sha), serial, bins, key)
    return {"boot_b": patched, "env": emmc.make_env(env), "ram": ram}


def write_all(f, parts: dict, p: dict) -> None:
    """boot_b, then the start command, then a fresh userdata and misc. If anything stops before the start command
    is written, the mirror still starts stock Android as before."""
    emmc.write_verify(f, parts["boot_b"]["first"] * emmc.SECTOR, p["boot_b"], "boot_b")
    say("  ok  boot_b written and read back", "green")
    emmc.write_verify(f, emmc.ENV_OFFSET, p["env"], "U-Boot settings")
    say("  ok  U-Boot start command written and read back", "green")
    emmc.write_verify(f, parts["userdata"]["first"] * emmc.SECTOR, b"\0" * USERDATA_CLEAR, "userdata")
    emmc.write_verify(f, parts["misc"]["first"] * emmc.SECTOR, b"\0" * BCB, "misc")
    say("  ok  userdata cleared (Android makes a new one on the first start)", "green")


def wait_fastboot() -> None:
    for i in range(60):
        if "fastboot" in g1.run("fastboot", "devices", check=False):
            return
        if i == 10 and os.name == "nt":
            say("  Windows needs a driver for the mirror's fastboot once: Device Manager > 'USB download gadget' >", "yellow")
            say("  Update driver > Browse > Let me pick > Android Device > Android Bootloader Interface.", "yellow")
        time.sleep(2)
    raise Stop("The mirror didn't show up in fastboot. Check the micro-USB data cable. Nothing was written.")


def ram_test(ub: mirror11.UBoot, ram: dict, folder: Path, a, state) -> None:
    """Boots the patched ramdisk with stock Android entirely from RAM and starts the app. Writes nothing."""
    say("\nRAM test: starting Android with Magisk from memory only (nothing is written)...", "cyan")
    ub.ram("mmc dev 2")
    for addr, lba, count in ram["loads"]:
        if f"{count} blocks read: OK" not in ub.ram(f"mmc read 0x{addr:x} 0x{lba:x} 0x{count:x}"):
            raise Stop("U-Boot couldn't read the stock boot pieces. Nothing was written.")
    ub.ram(f"fdt addr 0x{ram['fdt']:x}")
    if "d00dfeed" not in ub.ram("fdt header").lower():
        raise Stop("The device tree in dtbo_a isn't where it should be. Nothing was written.")
    ub.ram("fdt resize 0x4000")
    for i, part in enumerate(ram["chunks"], 1):
        ub.ram(f"setenv gp_a{i} '{part}'")
    ub.ram('setenv bootargs "${gp_a1} ${gp_a2} ${gp_a3} ${gp_a4}"')
    got = re.search(r"bootargs=([^\r\n]*)", ub.ram("printenv bootargs"))
    if not got or got.group(1).strip() != ram["args"]:
        raise Stop("The kernel command line got garbled over serial. Run again. Nothing was written.")
    rd = folder / "ramtest-ramdisk.cpio.gz"
    rd.write_bytes(ram["ramdisk"])
    ub.fastboot()
    wait_fastboot()
    g1.run("fastboot", "stage", str(rd))
    ub.stop_ums()
    ub.booti(ram["booti"])
    say("  booting; the first start in RAM takes about a minute...")
    time.sleep(30)
    try:
        wait_authorized()
        g1.wait_booted(state)
    except Stop:
        raise Stop("The RAM test didn't reach Android with adb. Nothing was written. Unplug the mirror's power to go "
                   "back; if it then keeps starting Android recovery, run undo with the backup.")
    if g1.adb("shell", "getprop", "ro.product.device") != "mirror_v1_1":
        raise Stop("Android started but isn't the Mirror 1.1's. Unplug the mirror's power to go back. Nothing was written.")
    apk = Path(a.app_apk) if a.app_apk else g1.get_app()
    a.app_apk = str(apk)
    g1.run("adb", "install", "-r", "-g", str(apk))
    g1.adb("shell", "am", "start", "-n", f"{g1.KIOSK}/.MainActivity")
    say("  ok  RAM test: Android + Magisk started, adb works, the app is running from memory", "green")


def push_module(apk: Path) -> None:
    with tempfile.TemporaryDirectory() as d:
        root = Path(d) / "lemonglass-module"
        for name in build_module.FILES:
            dst = root / name
            dst.parent.mkdir(parents=True, exist_ok=True)
            dst.write_bytes((MODULE_DIR / name).read_bytes().replace(b"\r\n", b"\n"))
        dst = root / build_module.APK_PATH
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(apk, dst)
        g1.adb("shell", "rm", "-rf", "/data/local/tmp/lemonglass-module")
        g1.run("adb", "push", str(root), "/data/local/tmp/")


def restart_and_wait(state) -> None:
    g1.adb("reboot")
    time.sleep(20)
    wait_authorized()
    g1.wait_booted(state)


def wait_authorized() -> None:
    """The mirror trusts this computer's adb key only once Android has started; until then adb says unauthorized."""
    for i in range(120):
        out = g1.adb("devices")
        if "unauthorized" not in out and "\tdevice" in out:
            return
        if "unauthorized" in out and i % 6 == 5:
            g1.adb("reconnect", "offline")
            g1.run("adb", "kill-server", check=False)
        time.sleep(5)


def after_boot(a, state) -> None:
    wait_authorized()
    g1.wait_booted(state)
    if "/system/priv-app/" not in g1.adb("shell", "pm", "path", g1.KIOSK):
        apk = Path(a.app_apk) if a.app_apk else g1.get_app()
        say("Putting the Mirror Kiosk app on as a system app (Magisk module)...")
        push_module(apk)
        restart_and_wait(state)
        for _ in range(30):
            if g1.adb("shell", "cat", MODULE_DONE) == "ok":
                break
            time.sleep(2)
        else:
            raise Stop("The module wasn't moved into place. Run again with --setup-only.")
        restart_and_wait(state)
        if "/system/priv-app/" not in g1.adb("shell", "pm", "path", g1.KIOSK):
            raise Stop("The app isn't showing as a system app after the restart. Run again with --setup-only.")
        say("  ok  Mirror Kiosk is a system app; the stock Mirror apps are off", "green")
    a.app_apk = None
    g1.finish_setup(a, state)


def install(a) -> int:
    folder = Path(a.backup_dir) if a.backup_dir else Path.home() / f"Mirror11-backup-{datetime.now():%Y%m%d-%H%M}"
    folder.mkdir(parents=True, exist_ok=True)
    g1.need_tools(Path(a.tools_dir))
    key = adb_key()
    bins = magisk_bins(folder, a.magisk_apk)
    state = {"flashed": False, "wifi_in_image": False, "launcher_free": True, "ssid": a.wifi_ssid}
    with mirror11.open_port(a.port) as port:
        ub = mirror11.UBoot(port)
        defaults = board_check(ub, folder / "board-check.log")
        path, f, parts = open_storage(ub)
        try:
            disk = parts["_disk_bytes"]
            if shutil.disk_usage(folder).free < disk + (1 << 30):
                raise Stop(f"Not enough free space in {folder} for the backup ({disk / 1e9:.1f} GB plus 1 GB).")
            image = folder / "mirror11-emmc.img"
            say(f"Backing up the whole storage to {image} (about 15 minutes)...")
            emmc.backup_whole(f, str(image), disk)
            say("  ok  backup written and checked", "green")
            p = plan(f, parts, defaults, bins, key)
        finally:
            close_storage(ub, path, f)
        ram_test(ub, p["ram"], folder, a, state)
        say("\nLook at the mirror: it should show Lemon Glass Panes (the pairing screen).")
        say("Going on writes boot_b, U-Boot's saved settings, and clears userdata (your Mirror account and downloaded")
        say(f"classes on the mirror). Undo with this backup puts it all back: {folder}", "yellow")
        if input("Type INSTALL to write it for good (anything else stops; unplug the power to go back): ").strip() != "INSTALL":
            raise Stop("Stopped. Nothing was written. Unplug the mirror's power and plug it back in to go back to stock.")
        say("Restarting the mirror into U-Boot...")
        g1.adb("reboot")
        ub.wait_prompt(90, poke=True)
        path, f, again = open_storage(ub)
        try:
            if {k: v for k, v in again.items()} != parts:
                raise Stop("The storage looks different from before the RAM test. Nothing was written.")
            write_all(f, parts, p)
            state["flashed"] = True
        finally:
            close_storage(ub, path, f)
        ub.reset()
    say("\nThe mirror is restarting. The first start makes a new userdata and can take about 5 minutes.", "cyan")
    after_boot(a, state)
    return 0


def undo(a) -> int:
    image = Path(a.backup)
    sha_file = image.with_name(image.name + ".sha256")
    if not image.exists() or not sha_file.exists():
        raise Stop(f"Need the backup and its .sha256 next to it: {image}")
    say("Checking the backup file...")
    if g1.sha256(image) != sha_file.read_text().split()[0]:
        raise Stop("The backup file doesn't match its SHA-256. Don't use it.")
    with mirror11.open_port(a.port) as port:
        ub = mirror11.UBoot(port)
        board_check(ub, image.with_name("undo-check.log"))
        path, f, parts = open_storage(ub)
        try:
            if image.stat().st_size != parts["_disk_bytes"] - parts["_disk_bytes"] % emmc.SECTOR:
                raise Stop("The backup is a different size from this mirror's storage: it's from another mirror.")
            if input("Type UNDO to write the backup back: ").strip() != "UNDO":
                raise Stop("Stopped. Nothing was written.")
            written = emmc.restore_whole(f, str(image))
            say(f"  ok  restored ({written >> 20} MiB differed and was written back)", "green")
        finally:
            close_storage(ub, path, f)
        ub.reset()
    say("The mirror is restarting into stock Android, as it was before.", "cyan")
    return 0
