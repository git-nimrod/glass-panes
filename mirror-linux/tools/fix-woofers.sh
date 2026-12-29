#!/bin/sh
# Woofer fix for a Mirror 1.1 (LemonadeMirror or an older lemon glass VPY image). The mirror has two speaker amplifiers: the
# tweeters on the sound chip's data line 0 and the woofers on line 1. LemonadeMirror opens the speakers with 2 channels, and
# then only line 0 carries sound, so the woofers stay silent. Found by ril3y (lemonademirror #6). Run it on the mirror as root:
#
#   sudo sh fix-woofers.sh            open the speakers with 4 channels, left and right on both amplifiers
#   sudo sh fix-woofers.sh --check    play four quiet beeps and read which amplifier got each one. Changes nothing
#   sudo sh fix-woofers.sh --test     is the bass working? Two quiet low tones, left then right, and a plain answer. Changes nothing
#   sudo sh fix-woofers.sh --undo     put the saved original back
#
# It writes one file, /etc/asound.conf (the original is kept as /etc/asound.conf.before-woofers), and only over the exact file
# LemonadeMirror ships, so a hand-made one is left alone. The volume limits are not touched.
# The image build runs it too, with the image's folder in GP_ROOT.
set -eu

CONF="${GP_ROOT:-}/etc/asound.conf"
SAVE="$CONF.before-woofers"
STOCK=fa1de8d7cb2eb7935de5eeb48f06338d4295b61fa601906268ed23d3a2540ade     # LemonadeMirror's file at commit 900b4ca
MARK="# Lemon Glass Panes: tweeters and woofers"
BUS=3
TWEETERS=0x2c
WOOFERS=0x2f
MUTED=0x69                # the amplifier's auto-mute register: 0x03 = it hears only silence, 0x00 = it hears sound (on either side)

say() { echo "$*"; }
# What to do after a change: restart the kiosk's two services, or nothing on a LemonadeMirror without the kiosk.
next_step() {
  if [ -f /etc/systemd/system/gp-agent.service ]; then echo "Now run: sudo systemctl restart gp-agent gp-kiosk   (no reboot needed)"
  else echo "Restart anything that plays sound (no reboot needed)"; fi
}
die() { echo "fix-woofers: $*" >&2; exit 1; }

[ -n "${GP_ROOT:-}" ] || [ "$(id -u)" = 0 ] || die "run it as root (sudo sh $0)"

tools() { for t in i2cget aplay python3; do command -v "$t" >/dev/null || die "$t is missing (apt install i2c-tools alsa-utils python3)"; done
  [ -e "/dev/i2c-$BUS" ] || modprobe i2c-dev 2>/dev/null || true; }

# A quiet 1 kHz beep on one of the four channels, straight to the sound chip (past asound.conf).
beep() {
  python3 -c '
import math, struct, sys
ch = int(sys.argv[1])
for i in range(48000 * 2):
    s = [0, 0, 0, 0]
    s[ch] = int(2000 * math.sin(2 * math.pi * 1000 * i / 48000))
    sys.stdout.buffer.write(struct.pack("<4h", *s))
' "$1" 2>/dev/null | aplay -q -D hw:0,0 -t raw -f S16_LE -r 48000 -c 4 -
}

amp() { i2cget -f -y "$BUS" "$1" "$MUTED" 2>/dev/null || echo "??"; }

check() {
  tools
  if grep -q "$MARK" "$CONF" 2>/dev/null; then say "asound.conf: 4 channels (fixed)"; else say "asound.conf: not fixed"; fi
  say "Four quiet beeps, one per channel. 0x03 = that amplifier hears nothing."
  beep 0 || die "the speakers can't be opened with 4 channels, or something else is playing. Stop the sound and try again. Nothing changed."
  got=""
  for ch in 0 1 2 3; do
    beep "$ch" & playing=$!
    sleep 1.2
    t=$(amp "$TWEETERS"); w=$(amp "$WOOFERS")
    wait "$playing" || die "the beep on channel $ch failed. Nothing changed."
    say "  channel $ch: tweeters $t, woofers $w"
    if [ "$t" != 0x03 ] && [ "$t" != "??" ] && [ "$w" = 0x03 ]; then got="${got}T"
    elif [ "$t" = 0x03 ] && [ "$w" != 0x03 ] && [ "$w" != "??" ]; then got="${got}W"
    else got="${got}?"; fi
  done
  case "$got" in
    TWTW) say "Result: TWTW. The woofers work with 4 channels, in the order this fix uses." ;;
    TTWW) say "Result: TTWW. The woofers work with 4 channels, but in another order: please report this, the fix needs its channel table changed." ;;
    *)    say "Result: $got. Not a pattern this fix knows: please report the lines above." ;;
  esac
}

# Two seconds of a quiet 120 Hz tone on the left (0) or right (1), the way music goes: through asound.conf. It fades in and out.
low_tone() {
  python3 -c '
import math, struct, sys
side, n = int(sys.argv[1]), 48000 * 2
for i in range(n):
    s = [0, 0]
    s[side] = int(3000 * min(1, i / 4800, (n - i) / 4800) * math.sin(2 * math.pi * 120 * i / 48000))
    sys.stdout.buffer.write(struct.pack("<2h", *s))
' "$1" 2>/dev/null | aplay -q -D default -t raw -f S16_LE -r 48000 -c 2 -
}

test_bass() {
  tools
  say "Two quiet low tones: left, then right."
  low_tone 0 || die "the tone could not be played. Stop any other sound and try again. $(next_step)"
  got=""
  for side in 0 1; do
    low_tone "$side" & playing=$!
    sleep 1.2
    t=$(amp "$TWEETERS"); w=$(amp "$WOOFERS")
    wait "$playing" || die "the tone stopped early. Try again."
    [ "$side" = 0 ] && name=left || name=right
    say "  $name: tweeters $t, woofers $w"
    case "$t$w" in *"??"*) got="$got?"; continue ;; esac
    [ "$t" = 0x03 ] && a=- || a=T
    [ "$w" = 0x03 ] && b=- || b=W
    got="$got$a$b"
  done
  case "$got" in
    TWTW) say "BASS TEST: PASS. The woofers get sound on both sides. You should have heard a low hum from each side." ;;
    T-T-) say "BASS TEST: FAIL. The woofers get no sound. Run: sudo sh $0" ;;
    T--W|-WT-) say "BASS TEST: MIXED UP. One side goes to the tweeters and the other to the woofers. Please report the lines above." ;;
    *"?"*) say "BASS TEST: UNKNOWN. An amplifier did not answer. Please report the lines above." ;;
    *) say "BASS TEST: UNKNOWN ($got). Please report the lines above." ;;
  esac
}

undo() {
  [ -f "$SAVE" ] || { say "Nothing to undo."; return 0; }
  mv -f "$SAVE" "$CONF"
  say "Put back $CONF. $(next_step)"
}

case "${1:-}" in
  --check) check; exit 0 ;;
  --test) test_bass; exit 0 ;;
  --undo) undo; exit 0 ;;
  "") ;;
  *) die "unknown option $1 (use --check, --test or --undo)" ;;
esac

[ -f "$CONF" ] || die "$CONF is not there: this is not a LemonadeMirror system. Nothing changed."
if grep -q "$MARK" "$CONF"; then say "Already fixed: $CONF"; exit 0; fi
[ "$(sha256sum "$CONF" | cut -d' ' -f1)" = "$STOCK" ] || die "$CONF is not the file LemonadeMirror ships, so it was left alone. Nothing changed."

cp -p "$CONF" "$SAVE"
# Only the playback half changes: the mixer opens 4 channels, and a new step in front of it copies left and right to both
# amplifiers. The sound chip (i.MX8M Mini SAI, "FIFO combine mode") deals the channels out to its two data lines in turn:
# 0 = tweeter left, 1 = woofer left, 2 = tweeter right, 3 = woofer right.
python3 - "$CONF" "$MARK" <<'EOF'
import sys
path, mark = sys.argv[1:]
text = open(path, encoding="utf-8").read()


def swap(old, new, count=1):
    global text
    if text.count(old) != count:
        sys.exit(f"fix-woofers: expected {count} of {old!r}")
    text = text.replace(old, new)


swap("48 kHz S16/S32 stereo only)", "48 kHz S16, 4 channels: see mirror_pairs)")
swap("\t\tformat S16_LE\n\t\tchannels 2\n", "\t\tformat S16_LE\n\t\tchannels 4\n")
swap('\tplayback.pcm "mirror_dmix"\n', '\tplayback.pcm "mirror_speakers"\n')
swap('pcm.speakers {\n\ttype plug\n\tslave.pcm "mirror_dmix"\n', 'pcm.speakers {\n\ttype plug\n\tslave.pcm "mirror_speakers"\n')
swap("pcm.mirror_dsnoop {\n", mark + """ (tools/fix-woofers.sh; lemonademirror #6, found by ril3y).
# Channels 0 and 2 reach the tweeters' amplifier (left, right), 1 and 3 the woofers'.
# mirror_speakers holds the input at 2 channels, so a mono sound (voice, chimes) still comes out of both sides.
pcm.mirror_speakers {
	type plug
	slave {
		pcm "mirror_pairs"
		channels 2
	}
}
pcm.mirror_pairs {
	type route
	slave.pcm "mirror_dmix"
	slave.channels 4
	ttable.0.0 1
	ttable.0.1 1
	ttable.1.2 1
	ttable.1.3 1
}
pcm.mirror_dsnoop {
""")
open(path, "w", encoding="utf-8").write(text)
EOF
say "Fixed $CONF (original kept as $SAVE)."
say "$(next_step), then check the bass: sudo sh $0 --test. To go back: sudo sh $0 --undo"
