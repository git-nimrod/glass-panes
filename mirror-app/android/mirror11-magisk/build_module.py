#!/usr/bin/env python3
"""Packs this folder and a Mirror Kiosk APK into a Magisk module zip for Mirror 1.1."""
import argparse
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
FILES = [
    "module.prop",
    "service.sh",
    "system/etc/permissions/privapp-permissions-com.nimrod.mirrorkiosk.xml",
    "system/vendor/priv-app/co.mirror.elevator/.replace",   # empty: Magisk hides the stock co.mirror.elevator (see service.sh)
    "META-INF/com/google/android/update-binary",
    "META-INF/com/google/android/updater-script",
]
APK_PATH = "system/priv-app/MirrorKiosk/MirrorKiosk.apk"


def build(apk: Path, out: Path) -> None:
    data = apk.read_bytes()
    if data[:4] != b"PK\x03\x04":
        raise SystemExit(f"{apk} is not an APK")
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for name in FILES:
            info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            info.external_attr = (0o755 if name.endswith((".sh", "update-binary")) else 0o644) << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, (HERE / name).read_bytes().replace(b"\r\n", b"\n"))
        info = zipfile.ZipInfo(APK_PATH, date_time=(2026, 1, 1, 0, 0, 0))
        info.external_attr = 0o644 << 16
        z.writestr(info, data, compress_type=zipfile.ZIP_STORED)


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--apk", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    a = ap.parse_args(argv)
    build(a.apk, a.out)
    print(f"wrote {a.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
