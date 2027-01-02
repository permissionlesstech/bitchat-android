#!/bin/bash
# Captures the raw screens for the Google Play graphics. See README.md in this folder.
# usage: capture.sh phone|wear EMULATOR_SERIAL RAW_DIR [FORMATS]
# FORMATS: some of p f s t m (phone, foldable, 7-inch, 10-inch, Matrix), such as pm; all without it
set -u
MODE=$1 DEVICE=$2 RAW=$3 FORMATS=${4:-pfstm}
HERE=$(cd "$(dirname "$0")" && pwd)
ADB=${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb
PKG=com.bitchat.droid
case $DEVICE in emulator-*) ;; *) echo "emulators only"; exit 1 ;; esac
mkdir -p "$RAW"

a() { "$ADB" -s "$DEVICE" "$@"; }
shot() { a exec-out screencap -p > "$RAW/$1.png"; echo "$1"; }
back() { a shell input keyevent BACK; sleep 1; }

# hook COMMAND [extras]: runs a demo command of the debug build and waits for its result.
hook() {
  local cmd=$1 id=h$RANDOM action=com.bitchat.droid.TEST_HOOK
  local receiver=com.bitchat.android.testhook.TestHookReceiver
  [ "$MODE" = wear ] && action=com.bitchat.watch.TEST_HOOK receiver=com.bitchat.watch.testhook.WearTestHookReceiver
  shift
  a shell "am broadcast -a $action -n $PKG/$receiver --es cmd $cmd --es id $id $*" > /dev/null
  for _ in {1..20}; do
    sleep .4
    a shell run-as $PKG cat "cache/testhook/results/$id.json" 2>/dev/null | grep -q '"ok"' && return
  done
  echo "failed: $cmd"
}

# tap REGEX [SECONDS]: taps the first element whose "x y text" line matches, then waits.
tap() {
  local at=
  for _ in {1..5}; do
    a shell uiautomator dump /sdcard/u.xml > /dev/null 2>&1
    at=$(a exec-out cat /sdcard/u.xml | python3 -c '
import re, sys
for node in re.findall(r"<node [^>]*>", sys.stdin.read()):
    get = lambda key: (re.search(key + "=\"([^\"]*)\"", node) or [0, ""])[1]
    text = get("text") or get("content-desc")
    if text:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2, text)' | grep -iE -m1 -- "$1" | cut -d' ' -f1,2)
    [ -n "$at" ] && break
    sleep .5
  done
  [ -z "$at" ] && { echo "not found: $1"; return 1; }
  # shellcheck disable=SC2086
  a shell input tap $at
  sleep "${2:-1.5}"
}

grant() {
  for p in $(a shell dumpsys package $PKG | grep -oE 'android.permission.[A-Z_]+: granted=false' | cut -d: -f1 | sort -u); do
    a shell pm grant $PKG "$p" 2>/dev/null
  done
}

media() {
  a push "$HERE/media" /data/local/tmp/ > /dev/null
  a shell "chmod -R a+rX /data/local/tmp/media; run-as $PKG mkdir -p files/store_demo
    for f in stage.jpg cat.jpg camp.jpg ramen.jpg voice.m4a clip.mp4; do run-as $PKG cp /data/local/tmp/media/\$f files/store_demo/; done"
}

# MARK: phone

launch() {
  sleep 1
  a shell am force-stop $PKG
  a shell "date 123018242026.00 > /dev/null; am start -n $PKG/com.bitchat.android.MainActivity > /dev/null"
  sleep 4
  hook demo_seed
  for x in exit enter 'clock -e hhmm 1824' 'battery -e level 86 -e plugged false' 'notifications -e visible false'; do
    a shell am broadcast -a com.android.systemui.demo -e command "$x" > /dev/null
  done
  sleep 1
}

screens() {
  local p=$1
  shot "${p}_chat"
  tap 'Messages, unread'; shot "${p}_messages"
  tap ' lena, ' 5; shot "${p}_dm"; back
  tap ' Festival crew, ' 2; shot "${p}_group"
  # The sheet clears who is talking when it opens, so maya talks after that.
  tap 'Open walkie'; hook demo_talk --es name maya --es group "'Festival crew'"; sleep 9; shot "${p}_walkie"
  hook demo_talk; back
  tap 'Open crew radar' 3
  # On the phone the gesture bar would lie on the SOS button.
  [ "$p" = p ] && a shell input swipe 640 2300 640 2080 900 && sleep 1.5
  shot "${p}_radar"; back; back; back
  hook demo_places
  tap 'Mesh$'; tap 'Place Feed$'; tap '[0-9] geohash$'; a shell input text xn76fv; sleep 1; tap ' Open$' 2
  hook demo_feed; sleep 2; shot "${p}_feed"; back; back
  # The globe glows most at night. The small drag hides the gesture hints.
  hook demo_theme --es theme Dark --es mode Paper; launch; hook demo_places; hook demo_globe
  tap 'Mesh$'; tap 'Teleport$' 5; tap 'Show the whole globe' 2
  a shell input swipe 600 900 600 960 800; sleep 2; shot "${p}_globe"; back
  hook demo_theme --es theme Light --es mode Paper
}

phone() {
  a root > /dev/null; sleep 2
  a shell "settings put global sysui_demo_allowed 1; settings put system time_12_24 24; cmd alarm set-timezone UTC
    settings put secure icon_blacklist satellite,location,mobile,wifi,airplane,vpn
    svc wifi disable; svc data disable; cmd connectivity airplane-mode enable; sleep 2; svc bluetooth enable" > /dev/null
  a emu geo fix 139.6949 35.6717 > /dev/null
  a shell pm clear $PKG > /dev/null; grant; media
  a shell dumpsys deviceidle whitelist +$PKG > /dev/null
  a shell am start -n $PKG/com.bitchat.android.MainActivity > /dev/null; sleep 4
  tap Skip 2 > /dev/null || true  # the welcome only shows while permissions are missing
  hook demo_seed
  # name, pixels, density: phone, foldable, 7-inch, 10-inch
  for format in 'p 1280x2560 480' 'f 2076x2152 390' 's 1500x2400 400' 't 2560x1600 340'; do
    read -r name pixels density <<< "$format"
    [[ $FORMATS == *$name* ]] || continue
    a shell "wm size $pixels; wm density $density" < /dev/null; sleep 3
    launch; screens "$name"
  done
  if [[ $FORMATS == *m* ]]; then
    a shell "wm size 1280x2560; wm density 480"; sleep 3
    hook demo_theme --es theme Dark --es mode Matrix; launch; shot m_chat
    hook demo_theme --es theme Light --es mode Paper
  fi
  a shell "wm size reset; wm density reset"
}

# MARK: watch

watch_time() { a shell cmd alarm set-time "$(python3 -c 'print(1798655045000)')" > /dev/null; }

watch_launch() {
  a shell am force-stop $PKG; watch_time
  a shell am start -n $PKG/com.bitchat.watch.MainActivity > /dev/null; sleep 5; hook demo_seed; sleep 1
}

wear() {
  a shell "cmd time_detector set_auto_detection_enabled false; cmd alarm set-timezone UTC
    settings put system time_12_24 24; svc power stayon true" > /dev/null
  a emu geo fix 139.6949 35.6717 > /dev/null
  a shell pm clear $PKG > /dev/null; grant; media
  watch_launch; tap Join; watch_launch
  shot w_chat
  tap People; for _ in 1 2; do a shell input swipe 454 750 454 100 250; sleep 1.2; done
  tap ' maya' 2; shot w_dm; back
  tap People; tap ' Festival'; tap Members
  a emu geo fix 139.6949 35.6717 > /dev/null; watch_time; tap 'Crew radar' 3; shot w_radar; back
  watch_time; sleep 1; shot w_info
  tap Walkie; hook demo_talk --es name maya --es group Festival; watch_time; sleep 2; shot w_walkie; back; back
  shot w_group
}

"$MODE"
