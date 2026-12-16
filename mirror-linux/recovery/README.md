# Mirror 1.1 RAM recovery over Wi-Fi

By tonyvan222, from [tonyvan222/mirror11-tools](https://github.com/tonyvan222/mirror11-tools) (MIT, see [LICENSE](LICENSE)). Experimental: it isn't part of the kiosk install or the VPY image.

A small recovery system for the Lululemon Mirror 1.1 (NXP i.MX8M Mini, FCC ID VPYLBEE5HY1MW) running Linux
(LemonadeMirror / Lemon Glass Panes). It boots entirely from RAM, joins your Wi-Fi and gives you a root shell
over SSH on port 2222. It lives on its own eMMC partition (p13, `lgrecovery`) with its own copy of the kernel,
so kernel updates and image flashes don't break it, and a second partition (p14, `lgstage`, 1 GiB) holds an
image to flash. Because nothing on the eMMC is in use, you can rewrite the Linux root partition, restore
backups or reflash an image remotely, **without opening the mirror or using PROG1**.

Tested on one unit (Mirror 1.1 EVT A08, factory U-Boot 2020.04, kernel 6.18.60, Debian 13): this p13/p14
layout and boot script are what I used to flash the official Lemon Glass VPY image. The v0.4 scripts that set it
up (`make-partitions.sh`, `install.sh`) rebuild that same setup, but haven't been run as-is
yet. Treat it as experimental and keep your PROG1/UMS route and a full eMMC backup.

## How it works

- `build.sh` builds a small initramfs for the **running kernel**: busybox, the brcmfmac Wi-Fi driver and
  firmware, wpa_supplicant, Dropbear, xz, and `recovery-init` as PID 1.
- `make-partitions.sh` (once) adds p13 `lgrecovery` (128 MiB) and p14 `lgstage` (1 GiB) in the free space after
  the last stock partition (`vbmeta_b`) with `sfdisk --append`, and formats them vfat. Nothing existing moves.
- `install.sh` puts on p13: the running kernel and device tree (copied from the boot partition), the initramfs
  as `recovery.img`, `boot-recovery.scr`, and a spare copy of the scripts in `tools/`.
  It doesn't touch the boot partition, `boot.scr` or the U-Boot environment.
- `enter-recovery.sh` sets a **one-shot** `bootcmd` in the U-Boot environment and reboots. On that boot, U-Boot
  first puts the original `bootcmd` back and saves it, then loads the recovery from p13 (`2:d` to U-Boot, which numbers partitions in hex). So the next reboot, or any
  power cut, returns to normal Linux.
- If anything in the recovery fails (Wi-Fi, DHCP, SSH), it reboots after 30 seconds. `panic=10` makes a
  kernel panic reboot too. Either way you land back in Linux.

The factory bootloader is never changed.

## Requirements

- Linux already running from the eMMC with the standard boot setup: `bootcmd` must be exactly
  `mmc dev 2; fatload mmc 2:4 0x40800000 /boot.scr; source 0x40800000` (the scripts check and refuse otherwise).
- About 1.2 GiB of free space at the end of the eMMC (the stock Android layout has ~1.5 GiB after `vbmeta_b`).
- Packages: `apt install initramfs-tools dropbear-bin wpasupplicant iw rfkill xz-utils u-boot-tools busybox file libubootenv-tool dosfstools fdisk`
  (`fw_printenv`/`fw_setenv` may come from either `libubootenv-tool` or `u-boot-tools`).
  Use `dropbear-bin`, not `dropbear`, so nothing is added to the system's own initramfs.

## Install

On your PC, make a key for the recovery (once):

    ssh-keygen -t ed25519 -f ~/.ssh/mirror_recovery

Copy this folder to the mirror as `/root/mirror-recovery`, then on the mirror as root:

    cd /root/mirror-recovery
    cp authorized_keys.example authorized_keys
    nano authorized_keys          # paste the contents of mirror_recovery.pub
    ./make-partitions.sh          # once: adds p13 and p14 (asks you to type YES)
    ./build.sh                    # Wi-Fi is taken from the active NetworkManager connection
    ./install.sh

Wi-Fi options for `build.sh`: an existing `wifi.conf` (wpa_supplicant format) wins; otherwise
`WIFI_SSID=... WIFI_PSK=... ./build.sh`; otherwise `NM_CONNECTION=name ./build.sh`; otherwise the active
Wi-Fi connection on `wlan0`. Delete `wifi.conf` to pick up a changed Wi-Fi password.

## Use

    sudo /root/mirror-recovery/enter-recovery.sh

About two minutes later, from your PC:

    ssh -i ~/.ssh/mirror_recovery -p 2222 root@<mirror IP>

The IP is whatever DHCP gives the mirror's Wi-Fi MAC; on most routers it's the same address Linux uses.
A DHCP reservation makes it certain. In the recovery, `cat /run/recovery.log` shows what it did.
The Linux root filesystem is `/dev/mmcblk2p9` (`userdata`) and isn't mounted, so you can mount, repair or rewrite it.

Leave the recovery with:

    sync
    busybox reboot -f

## Flashing an image from lgstage

From normal Linux, copy a compressed root-filesystem image for `userdata` (p9) and its checksum to p14:

    mkdir -p /mnt/stage && mount /dev/mmcblk2p14 /mnt/stage
    cp rootfs.img.xz /mnt/stage/ && (cd /mnt/stage && sha256sum rootfs.img.xz > rootfs.sha256)
    umount /mnt/stage

Enter the recovery, then over SSH:

    mkdir -p /mnt/stage && mount -o ro /dev/mmcblk2p14 /mnt/stage
    cd /mnt/stage && sha256sum -c rootfs.sha256
    xz -dc rootfs.img.xz | dd of=/dev/mmcblk2p9 bs=4M conv=fsync
    sync; busybox reboot -f

Check that the image really is a `userdata` root filesystem for your setup before writing it; `dd` to the wrong
partition is not undoable. You can also stream an image over SSH instead of staging it.

## After a kernel update

p13 keeps its own kernel, so the recovery keeps working after a kernel update. To refresh it to the new kernel,
reboot into it, then run `build.sh` and `install.sh` again.

## Remove

    sudo /root/mirror-recovery/install.sh --remove

This empties p13. The partitions stay; `make-partitions.sh` saves the table it started from as
`mmcblk2-table-before.sfdisk` if you want to remove them too.

## Security

The built image (`recovery-crc32.img`) contains your Wi-Fi key, your public SSH key and the recovery's private
SSH host key, and it sits on the unencrypted p13 partition. Anyone with the eMMC can read them. Root login is
key-only (no password). Never share `wifi.conf`, `host_key`, `authorized_keys` or any built image; share
only this folder as it comes.

## Troubleshooting

- **SSH times out and Linux comes back on its own a minute or two later:** the recovery failed and rebooted.
  Check that `wifi.conf` matches your network, then re-run `build.sh` and `install.sh`.
- **Nothing answers and the mirror doesn't come back:** power cycle it. The environment was restored before the
  recovery started, so it boots Linux.
- **The kernel needs CRC32 xz:** an initramfs made with plain `xz` (CRC64 by default) can't be unpacked by the
  kernel, which then panics. `build.sh` always uses `xz --check=crc32`; keep that if you change it.

## Credits

Built for the Lemon Glass Panes / LemonadeMirror community. The way into U-Boot on this board was found by
gouda-percha (https://failedattempts.neocities.org/). LemonadeMirror by ikiiftekhar2.
