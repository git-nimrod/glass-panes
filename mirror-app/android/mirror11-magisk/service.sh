#!/system/bin/sh
# Runs after every boot (Magisk late_start service): Mirror Kiosk becomes the home screen, the stock Mirror apps stay off.
PKG=com.nimrod.mirrorkiosk
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done
# co.mirror.elevator is not in this list: it is a persistent app, so Android starts it even when disabled, and a disabled copy
# crash-loops (~13 a second, logd near a full core; Glassworks, verified on a Mirror 1.1 Dec 14, 2026). The module hides it
# instead: system/vendor/priv-app/co.mirror.elevator/.replace masks its folder (Magisk whiteout), so Android never sees it.
for p in com.mirror.launcher com.mirror.services com.mirror.watchdog \
         co.mirror.mirrorAp com.mirror.mirrorupdater co.mirror.datacap co.mirror.otaupdater; do
  pm list packages -e "$p" | grep -qx "package:$p" && pm disable-user --user 0 "$p"
done
# What the Gen 1 image sets by default, so a fresh mirror needs no taps: never sleeps, no lock screen, Wi-Fi on,
# set up (the stock setup screens are off), rotation fixed (the Mirror 1.1 panel is portrait and has no sensors).
settings put system screen_off_timeout 2147483647
settings put system accelerometer_rotation 0
settings put global device_provisioned 1
settings put secure user_setup_complete 1
locksettings set-disabled true 2>/dev/null
svc wifi enable
for perm in CAMERA RECORD_AUDIO ACCESS_COARSE_LOCATION; do
  pm grant "$PKG" "android.permission.$perm" 2>/dev/null
done
dpm set-active-admin --user 0 "$PKG/.ScreenAdmin" 2>/dev/null
cmd package set-home-activity --user 0 "$PKG/.MainActivity"
am start -n "$PKG/.MainActivity"
