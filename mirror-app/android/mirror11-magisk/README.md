# Mirror 1.1 Magisk module

Turns a Mirror 1.1 running stock Android 10 + Magisk into a Lemon Glass Panes mirror.

- `system/priv-app/MirrorKiosk/MirrorKiosk.apk`: the app, added by `build_module.py` (privileged, so it can update itself).
- `system/etc/permissions/`: the privileged permissions Android 10 must allow.
- `system/vendor/priv-app/co.mirror.elevator/.replace`: an empty file that hides the stock `co.mirror.elevator` (Magisk whiteout). It is a persistent app, so turning it off makes it crash-loop.
- `service.sh`: after each boot, turns off the other 7 stock Mirror apps, grants camera/mic/location, sets the screen-off admin and makes the app the home screen.

Build: `python mirror-app/android/mirror11-magisk/build_module.py --apk mirror-kiosk.apk --out lemonglass-panes-mirror11.zip`
