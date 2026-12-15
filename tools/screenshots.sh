#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Store screenshots of Distillery, run on an emulator by .github/workflows/screenshots.yml:
#   bash tools/screenshots.sh path/to/app.apk
# Opens each tab, downloads the Tiny speech model (from Moonshine's site, as the app always
# does) and one voice (from Distillery's releases), makes Distillery the phone's voice input and
# text-to-speech engine, opens Read aloud with some text and the Transcribe screen, and saves each screen as a
# PNG in $RUNNER_TEMP/shots. Steps that don't work are skipped with a warning.
set -u
APK=$1
OUT=${RUNNER_TEMP:-/tmp}/shots
mkdir -p "$OUT"
DUMP=/sdcard/ui.xml
N=0

# Prints the centre of an on-screen element as "x y". Ways to name it:
#   find_node TEXT                    text or description is exactly TEXT (the first one)
#   find_node containing TEXT         text contains TEXT
#   find_node last TEXT               the last element that is exactly TEXT
#   find_node below ANCHOR TEXT       the first TEXT lower on screen than ANCHOR
# A screen that is still animating can make the dump fail, so it tries three times.
find_node() {
  local try
  for try in 1 2 3; do
    if adb shell uiautomator dump "$DUMP" > /dev/null 2>&1 && adb exec-out cat "$DUMP" > "$OUT/ui.xml" 2> /dev/null; then
      python3 - "$OUT/ui.xml" "$@" <<'PY' && return 0
import re, sys, xml.etree.ElementTree as ET
args = sys.argv[2:]
mode = args[0] if args[0] in ("containing", "last", "below") and len(args) > 1 else "exact"
if mode != "exact":
    args = args[1:]
try:
    nodes = list(ET.parse(sys.argv[1]).iter("node"))
except ET.ParseError:
    sys.exit(1)
def box(n):
    m = re.findall(r"\d+", n.get("bounds", ""))
    return tuple(map(int, m)) if len(m) == 4 else None
def named(n, t):
    return t in (n.get("text"), n.get("content-desc"))
hits = []
floor = -1
if mode == "below":
    anchor = next((box(n) for n in nodes if named(n, args[0]) and box(n)), None)
    if anchor is None:
        sys.exit(1)
    floor, args = anchor[3], args[1:]
for n in nodes:
    b = box(n)
    if not b or b[1] < floor:
        continue
    if (args[0] in (n.get("text") or "")) if mode == "containing" else named(n, args[0]):
        hits.append(b)
if not hits:
    sys.exit(1)
x1, y1, x2, y2 = hits[-1] if mode == "last" else hits[0]
print((x1 + x2) // 2, (y1 + y2) // 2)
PY
    fi
    sleep 1
  done
  return 1
}

# Scrolls down until find_node's arguments are on screen (up to eight swipes).
scroll_to() {
  local i
  for i in 1 2 3 4 5 6 7 8; do
    find_node "$@" > /dev/null && return 0
    adb shell input swipe 540 1700 540 900 400
    sleep 1
  done
  echo "::warning title=Screenshots::Couldn't find \"$*\" after scrolling."
  return 1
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

# As a person would in Settings: Distillery as the voice input and the text-to-speech engine.
adb shell settings put secure voice_recognition_service "$PKG/.service.DistilleryRecognitionService"
adb shell settings put secure tts_default_synth "$PKG"

if tap Downloads; then
  sleep 3
  shot downloads
  # Tiny's card is taller than what scrolling to its name shows: nudge it up to its button.
  if scroll_to Tiny && adb shell input swipe 540 1500 540 1000 400 && sleep 1 && tap below Tiny Download; then
    for i in $(seq 1 60); do find_node "Use this model" > /dev/null && break; sleep 5; done
    tap "Use this model" && sleep 2
    shot model-ready
  fi
  # The first voice, Heart, then wait for it to be ready (its Listen button turns up).
  if scroll_to Heart && tap below Heart Download; then
    for i in $(seq 1 90); do find_node below Heart Listen > /dev/null && break; sleep 5; done
    tap below Heart "Make default" && sleep 2
    shot voice-ready
  fi
fi

adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/.ui.MainActivity" > /dev/null
sleep 5
shot speech-to-text
if tap "Text to speech"; then
  sleep 3
  shot text-to-speech
fi

adb shell am start -W -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT "'The quiet hours before dawn are the best time to write. The house is still, the coffee is hot, and the ideas come one at a time.'" \
  -n "$PKG/.tts.read.ReadAloudActivity" > /dev/null
sleep 5
shot read-aloud
# The button is the last "Read aloud" on screen; the first is the title.
if tap last "Read aloud"; then
  sleep 6
  shot reading
fi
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
