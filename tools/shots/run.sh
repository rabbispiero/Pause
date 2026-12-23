#!/usr/bin/env bash
# usage: run.sh <api> <avd device>
set +x
API=$1; DEV=$2; NAME=api$API-$DEV; OUT=$PWD/shots/$NAME; mkdir -p "$OUT"
export PATH=$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p "$ANDROID_AVD_HOME"
IMG="system-images;android-$API;google_apis;x86_64"
yes | sdkmanager --install "$IMG" emulator platform-tools >/dev/null
echo no | avdmanager create avd -n t -k "$IMG" -d "$DEV" --force > "$OUT/avd.log" 2>&1
emulator -avd t -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot > "$OUT/emu.log" 2>&1 &
timeout 180 adb wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'
B=$(adb shell getprop sys.boot_completed 2>&1 | tr -d '\r')
if [ "$B" != 1 ]; then echo "::notice title=boot::boot=$B%0A$(tail -5 "$OUT/avd.log" | tr '\n' '~')%0A$(tail -25 "$OUT/emu.log" | cut -c1-200 | tr '\n' '~')%0A$(ls -la /dev/kvm "$ANDROID_AVD_HOME" 2>&1 | tr '\n' '~')"; exit 1; fi
sleep 20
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
  D=$(adb shell wm density | grep -o '[0-9]*' | tail -1)
  python3 - "$OUT" "$1" "$D" <<'P'
import re,sys,subprocess
out,n,d=sys.argv[1],sys.argv[2],int(sys.argv[3])/160
L=["pin: "+open(f"{out}/{n}-pin.txt",errors="replace").read()[:900]]
u=open(f"{out}/{n}-ui.xml",encoding="utf8",errors="replace").read()
L.append("dialog texts: "+" | ".join(t for t in re.findall(r' text="([^"]+)"',u))[:400])
for k in range(3):
    subprocess.run("adb shell uiautomator dump /sdcard/h.xml; adb pull /sdcard/h.xml /tmp/h.xml",shell=True,capture_output=True)
    h=open("/tmp/h.xml",encoding="utf8").read()
    f=[x for x in re.findall(r"<node [^>]*>",h) if "pauseamoment" in x]
    if f: break
    subprocess.run("adb shell input swipe "+("900 1000 100 1000 200" if k==0 else "100 1000 900 1000 200")+"; sleep 2",shell=True)
for x in f:
    a=list(map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x).groups()))
    L.append(f'{re.search(r"""resource-id="([^"]*)""",x).group(1).split("/")[-1]} "{re.search(r"""text="([^"]*)""",x).group(1)}" {(a[2]-a[0])/d:.0f}x{(a[3]-a[1])/d:.0f}dp at {a[0]/d:.0f},{a[1]/d:.0f}')
if not f: L.append("widget not on screen; home shows: "+" | ".join(t for t in re.findall(r' (?:text|content-desc)="([^"]+)"',h))[:500])
L.append("screen dp "+subprocess.run("adb shell wm size",shell=True,capture_output=True,text=True).stdout.strip()+f" density {d}")
print(f"::notice title={n}::"+"%0A".join(L).replace("\n","%0A"))
P
}
for v in old new; do
  adb install -r -t apks/$v-app.apk; adb install -r -t apks/$v-test.apk
  pin $v
  if [ $v = new ]; then
    adb shell am instrument -w -e mode render app.pauseamoment.test/app.pausebreak.WidgetShots | tee "$OUT/render.txt"
    python3 - "$OUT/render.txt" <<'P'
import sys
t=[l.strip() for l in open(sys.argv[1],errors="replace") if l.strip()]
for i in range(0,len(t),6): print("::notice title=render::"+"%0A".join(x[:900] for x in t[i:i+6]))
P
    adb pull /sdcard/Android/data/app.pauseamoment/files "$OUT/render"
  fi
  adb uninstall app.pauseamoment; adb uninstall app.pauseamoment.test
done
adb emu kill || true
