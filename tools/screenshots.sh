#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Store screenshots of Distillery, run on an emulator by .github/workflows/screenshots.yml:
#   bash tools/screenshots.sh path/to/app.apk
# Opens each tab, downloads the Tiny speech model (from Moonshine's site, as the app always
# does), opens Read aloud with some text and the Transcribe screen, and saves each screen as a
# PNG in $RUNNER_TEMP/shots. Steps that don't work are skipped with a warning.
set -u
APK=$1
OUT=${RUNNER_TEMP:-/tmp}/shots
mkdir -p "$OUT"
DUMP=/sdcard/ui.xml
N=0

# Prints the centre of the first on-screen element whose text or description is exactly $1 (or,
# with "containing TEXT", whose text contains TEXT), as "x y".
find_node() {
  adb shell uiautomator dump "$DUMP" > /dev/null 2>&1 || return 1
  adb exec-out cat "$DUMP" > "$OUT/ui.xml" 2> /dev/null || return 1
  python3 - "$OUT/ui.xml" "$@" <<'PY'
import re, sys, xml.etree.ElementTree as ET
path, mode = sys.argv[1], sys.argv[2]
try:
    nodes = list(ET.parse(path).iter("node"))
except ET.ParseError:
    sys.exit(1)
for n in nodes:
    m = re.findall(r"\d+", n.get("bounds", ""))
    if len(m) != 4:
        continue
    x1, y1, x2, y2 = map(int, m)
    hit = (sys.argv[3] in (n.get("text") or "")) if mode == "containing" else mode in (n.get("text"), n.get("content-desc"))
    if hit:
        print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
}

# Taps what find_node finds; says so either way.
tap() {
  local at
  if at=$(find_node "$@"); then
    adb shell input tap $at
    echo "Tapped: $*"
    return 0
  fi
  echo "::warning title=Screenshots::Couldn't find \"$*\" on screen; skipped that step."
  return 1
}

# Saves the screen as the next numbered picture, named after what it shows.
shot() {
  N=$((N + 1))
  local file
  file=$(printf '%s/%02d-%s.png' "$OUT" "$N" "$1")
  adb exec-out screencap -p > "$file"
  echo "Saved $(basename "$file")"
}

# A tidy status bar, as in store pictures: full battery and signal, no notification icons. The
# clock is left real, so it agrees with any time the app shows.
demo_mode() {
  adb shell settings put global sysui_demo_allowed 1
  adb shell am broadcast -a com.android.systemui.demo -e command enter > /dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false > /dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 > /dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command network -e mobile show -e datatype none -e level 4 > /dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false > /dev/null
}

# Grants every runtime permission the app asks for, so no permission prompts get in the way.
grant_all() {
  for p in $(adb shell dumpsys package "$1" | sed -n '/requested permissions:/,/install permissions:/p' | grep -o 'android\.permission\.[A-Z_]*\|com\.android\.voicemail\.permission\.[A-Z_]*' | sort -u); do
    adb shell pm grant "$1" "$p" > /dev/null 2>&1 || true
  done
}
PKG=app.distillery.stt

adb install "$APK" || { echo "::error::Couldn't install the APK."; exit 1; }
grant_all "$PKG"

demo_mode
adb shell am start -W -n "$PKG/.ui.MainActivity" > /dev/null
sleep 6
shot speech-to-text-empty

if tap Downloads; then
  sleep 3
  shot downloads
  # The first Download button is the Tiny model's. Wait for it to finish, then use it.
  if tap Download; then
    for i in $(seq 1 60); do find_node "Use this model" > /dev/null && break; sleep 5; done
    tap "Use this model" && sleep 2
    shot downloads-ready
  fi
fi

if tap "Speech to text"; then
  sleep 3
  shot speech-to-text
fi
if tap "Text to speech"; then
  sleep 3
  shot text-to-speech
fi

adb shell am start -W -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT "'The quiet hours before dawn are the best time to write. The house is still, the coffee is hot, and the ideas come one at a time.'" \
  -n "$PKG/.tts.read.ReadAloudActivity" > /dev/null
sleep 5
shot read-aloud
adb shell input keyevent KEYCODE_BACK
sleep 2

adb shell am start -W -n "$PKG/.transcribe.TranscribeActivity" > /dev/null
sleep 4
shot transcribe
adb shell input keyevent KEYCODE_BACK
sleep 2

adb shell cmd uimode night yes
sleep 2
adb shell am start -W -n "$PKG/.ui.MainActivity" > /dev/null
sleep 3
tap Downloads && sleep 3
shot downloads-dark
adb shell cmd uimode night no

ls -la "$OUT"/*.png
