"""Make and sign a Linux kiosk update bundle (what Home Assistant sends to /update/install).

    python mirror-linux/tools/kiosk_bundle.py new-key  <private.pem>             # once: make the release key pair
    python mirror-linux/tools/kiosk_bundle.py build    <private.pem> <out dir>    # every release: build + sign the bundle

new-key writes the PRIVATE key to <private.pem> (keep it secret, never commit it; CI gets it as a secret) and the PUBLIC key to
mirror-linux/release-key.pub (commit that: the installer pins it on each mirror, and only bundles it signed will install).

build writes two files. glass-panes-kiosk-linux-full-v<version>.tar is the same plus shared/glass_panes/ and hub/ (the player, the
builder and the hub page, gathered by stage_shared.py): a mirror with no Home Assistant fetches that one itself (gpagent/hub_update.py).
glass-panes-kiosk-linux-v<version>.tar: a plain tar of payload.tar.gz (agent/gpagent/*.py, system/kiosk-session.sh,
VERSION) and payload.sig (Ed25519 signature of payload.tar.gz). The version is gpagent.VERSION. It also prints the bundle's SHA-256.
Needs: pip/apt `cryptography`.
"""
from __future__ import annotations

import gzip
import hashlib
import io
import sys
import tarfile
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parents[1]          # mirror-linux/
sys.path.insert(0, str(HERE / "agent"))


def _add(tar: tarfile.TarFile, name: str, data: bytes, mode: int = 0o644) -> None:
    info = tarfile.TarInfo(name)
    info.size, info.mode, info.mtime = len(data), mode, 0       # fixed times: the same source gives the same bytes
    tar.addfile(info, io.BytesIO(data))


def payload_bytes(root: Path = HERE, full: bool = False) -> tuple[str, bytes]:
    """`full`: also the player, builder and hub page (gathered by stage_shared.py), for a mirror with no Home Assistant."""
    from gpagent import VERSION
    raw = io.BytesIO()
    with tarfile.open(fileobj=raw, mode="w:") as tar:
        _add(tar, "VERSION", (VERSION + "\n").encode())
        for f in sorted((root / "agent" / "gpagent").glob("*.py")):
            _add(tar, f"agent/gpagent/{f.name}", f.read_bytes().replace(b"\r\n", b"\n"))
        _add(tar, "system/kiosk-session.sh", (root / "system" / "kiosk-session.sh").read_bytes().replace(b"\r\n", b"\n"), 0o755)
        if full:
            sys.path.insert(0, str(Path(__file__).resolve().parent))
            import stage_shared
            with tempfile.TemporaryDirectory() as tmp:
                shared = Path(tmp) / "glass_panes"
                if stage_shared.stage(shared) != 0:
                    sys.exit("the shared files could not be gathered")
                for folder, prefix in ((shared, "shared/glass_panes"), (root / "hub", "hub")):
                    for f in sorted(p for p in folder.rglob("*") if p.is_file() and "__pycache__" not in p.parts):
                        _add(tar, f"{prefix}/{f.relative_to(folder).as_posix()}", f.read_bytes())
    return VERSION, gzip.compress(raw.getvalue(), mtime=0)


def build(private_pem: Path, out_dir: Path) -> Path:
    from cryptography.hazmat.primitives.serialization import load_pem_private_key
    key = load_pem_private_key(private_pem.read_bytes(), password=None)
    out_dir.mkdir(parents=True, exist_ok=True)
    made = []
    for full in (False, True):
        version, payload = payload_bytes(full=full)
        sig = key.sign(payload)                                 # type: ignore[call-arg]
        out = out_dir / f"glass-panes-kiosk-linux-{'full-' if full else ''}v{version}.tar"
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w:") as tar:
            _add(tar, "payload.tar.gz", payload)
            _add(tar, "payload.sig", sig)
        out.write_bytes(buf.getvalue())
        print(f"{out.name}  sha256 {hashlib.sha256(buf.getvalue()).hexdigest()}")
        made.append(out)
    return made[0]


def new_key(private_pem: Path) -> None:
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
    if private_pem.exists():
        sys.exit(f"{private_pem} already exists; not overwriting a key")
    key = Ed25519PrivateKey.generate()
    private_pem.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                              serialization.NoEncryption()))
    (HERE / "release-key.pub").write_bytes(key.public_key().public_bytes(serialization.Encoding.PEM,
                                                                         serialization.PublicFormat.SubjectPublicKeyInfo))
    print(f"private key: {private_pem} (secret)\npublic key: {HERE / 'release-key.pub'} (commit this)")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "new-key":
        new_key(Path(sys.argv[2]))
    elif len(sys.argv) == 4 and sys.argv[1] == "build":
        build(Path(sys.argv[2]), Path(sys.argv[3]))
    else:
        sys.exit(__doc__)
