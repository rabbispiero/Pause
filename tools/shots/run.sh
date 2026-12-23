#!/usr/bin/env bash
# usage: run.sh <api> <avd device>
set -x
API=$1; DEV=$2; NAME=api$API-$DEV; OUT=$PWD/shots/$NAME; mkdir -p "$OUT"
export PATH=$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
IMG="system-images;android-$API;google_apis;x86_64"
yes | sdkmanager --install "$IMG" emulator platform-tools >/dev/null
echo no | avdmanager create avd -n t -k "$IMG" -d "$DEV" --force
emulator -avd t -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot > "$OUT/emu.log" 2>&1 &
timeout 400 adb wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'
sleep 25
adb shell settings put global window_animation_scale 0
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
pin() { # name
  adb shell input keyevent HOME; sleep 2
  adb shell am instrument -w -e mode pin app.pauseamoment.test/app.pausebreak.WidgetShots > "$OUT/$1-pin.txt" 2>&1 &
  sleep 11; shot $1-dialog
  for i in 1 2 3; do
    adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml "$OUT/$1-ui.xml" >/dev/null 2>&1
    XY=$(python3 - "$OUT/$1-ui.xml" <<'P'
import re,sys
s=open(sys.argv[1],encoding='utf8').read()
for n in re.findall(r'<node [^>]*>',s):
    if re.search(r'text="(Add to home screen|Add automatically|ADD AUTOMATICALLY|Add)"',n,re.I):
        a=list(map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
P
)
    [ -n "$XY" ] && { adb shell input tap $XY; break; }; sleep 2
  done
  wait %2 2>/dev/null || wait $!
  adb shell input keyevent HOME; sleep 4; shot $1-home
  adb shell input swipe 900 1000 100 1000 200; sleep 3; shot $1-home2
  adb shell dumpsys appwidget > "$OUT/$1-dumpsys.txt"
}
for v in old new; do
  adb install -r -t apks/$v-app.apk; adb install -r -t apks/$v-test.apk
  pin $v
  if [ $v = new ]; then
    adb shell am instrument -w -e mode render app.pauseamoment.test/app.pausebreak.WidgetShots | tee "$OUT/render.txt"
    adb pull /sdcard/Android/data/app.pauseamoment/files "$OUT/render"
  fi
  adb uninstall app.pauseamoment; adb uninstall app.pauseamoment.test
done
adb emu kill || true
