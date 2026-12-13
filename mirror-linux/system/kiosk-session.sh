#!/bin/sh
# Runs inside cage. Turns the sideways panel to portrait, then starts Chromium on the agent's /start page
# (the pairing screen until Home Assistant pairs the mirror, then the player).
# GP_OUTPUT / GP_TRANSFORM can be changed in /etc/default/glass-panes-kiosk (wrong way up? use 270 instead of 90).
[ -r /etc/default/glass-panes-kiosk ] && . /etc/default/glass-panes-kiosk
OUTPUT="${GP_OUTPUT:-LVDS-1}"
TRANSFORM="${GP_TRANSFORM:-90}"
# a rotation chosen from Home Assistant (/rotation/<value>, saved by the agent) wins over the default
[ -r /var/lib/glass-panes/transform ] && TRANSFORM="$(head -c 16 /var/lib/glass-panes/transform | tr -cd 'a-z0-9')"
[ -n "$TRANSFORM" ] || TRANSFORM=90

# rotate once cage's output exists (rotating from outside the session lost the display in community tests), and before Chromium
# starts: Chromium keeps the window size it starts with, so a page started before the turn stays cropped to the middle. At most 5 s.
for i in 1 2 3 4 5 6 7 8 9 10; do wlr-randr --output "$OUTPUT" --transform "$TRANSFORM" && break; sleep 0.5; done

exec chromium \
  --ozone-platform=wayland \
  --kiosk \
  --no-first-run \
  --noerrdialogs \
  --disable-session-crashed-bubble \
  --disable-infobars \
  --disable-features=Translate,MediaRouter \
  --check-for-update-interval=31536000 \
  --user-data-dir=/var/lib/glass-panes/chromium \
  http://127.0.0.1:8099/start
