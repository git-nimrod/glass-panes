#!/system/bin/sh
# After every start: lets the computer that ran the installer use adb (the mirror has no screen tap to allow it), then
# moves a Magisk module the installer pushed into place (it takes effect on the next restart).
TMP="$1"
KEY="$TMP/lemonglass-adbkey.pub"
KEYS=/data/misc/adb/adb_keys
if [ -s "$KEY" ] && [ -d /data/misc/adb ] && ! grep -qxF "$(cat "$KEY")" "$KEYS" 2>/dev/null; then
  cat "$KEY" >> "$KEYS"
  chown system:shell "$KEYS"
  chmod 0640 "$KEYS"
  chcon u:object_r:adb_keys_file:s0 "$KEYS"
fi

SRC=/data/local/tmp/lemonglass-module
DST=/data/adb/modules/lemonglass_panes
grep -qx "id=lemonglass_panes" "$SRC/module.prop" 2>/dev/null || exit 0
rm -rf "$DST" /data/local/tmp/lemonglass-module.done
mkdir -p /data/adb/modules
cp -r "$SRC" "$DST" || exit 1
chown -R root:root "$DST"
find "$DST" -type d -exec chmod 0755 {} +
find "$DST" -type f -exec chmod 0644 {} +
chmod 0755 "$DST/service.sh"
chcon -R u:object_r:system_file:s0 "$DST/system"
rm -rf "$SRC"
echo ok > /data/local/tmp/lemonglass-module.done
chown shell:shell /data/local/tmp/lemonglass-module.done
