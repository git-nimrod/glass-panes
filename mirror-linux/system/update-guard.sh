#!/bin/sh
# Runs before every start of gp-agent.service. Installed root-owned in /usr/lib/glass-panes, so a kiosk update can never change it.
# After an update the agent writes app/trial = 0. Each start here counts one more try; once the new version has run for two minutes
# the agent deletes the file. If it never gets that far three times in a row, this switches `current` back to `previous`.
APP=/var/lib/glass-panes/app
TRIAL="$APP/trial"
[ -f "$TRIAL" ] || exit 0
n=$(cat "$TRIAL" 2>/dev/null || echo 0)
case "$n" in *[!0-9]*|'') n=0 ;; esac
n=$((n + 1))
if [ "$n" -gt 3 ] && [ -L "$APP/previous" ]; then
  ln -sfn "$(readlink "$APP/previous")" "$APP/.current.back" && mv -Tf "$APP/.current.back" "$APP/current"
  rm -f "$TRIAL"
  echo "glass-panes: the new version failed to start 3 times; switched back to $(readlink "$APP/current")" >&2
  exit 0
fi
echo "$n" > "$TRIAL"
exit 0
