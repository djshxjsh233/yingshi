#!/bin/bash
# TV (leanback) smoke: install the x86_64 leanback debug APK on the
# emulator (landscape), launch Home, play a sample, go back, screenshot
# each step. Mirrors how the TV package is used on a phone/TV box.
set -u
mkdir -p smoke-tv-shots
APK=$(ls smoke-tv-apk/*.apk | head -1)
echo "install $APK"
adb install -r "$APK" || exit 1
adb shell appops set --uid com.xlz.android.tv MANAGE_EXTERNAL_STORAGE allow || true
adb shell pm grant com.xlz.android.tv android.permission.READ_EXTERNAL_STORAGE || true
adb push samples /sdcard/Download/tv-samples || true
adb logcat -c
echo "=== launch leanback Home (landscape)"
adb shell am start -n com.xlz.android.tv/.ui.activity.HomeActivity
sleep 20
adb exec-out screencap -p > smoke-tv-shots/home.png || true
adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|ResumedActivity" || true
echo "=== play sample"
adb logcat -c
adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/h264_aac.flv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
LOG=""
for i in $(seq 1 15); do
  sleep 2
  LOG=$(adb logcat -d | grep -E "MpvEngine|SystemEngine" || true)
  echo "$LOG" | grep -q "firstFrame" && break
done
adb exec-out screencap -p > smoke-tv-shots/play.png || true
echo "$LOG" | tail -5
if echo "$LOG" | grep -q "firstFrame"; then
  echo "PASS tv play firstFrame"
else
  echo "FAIL tv play (no firstFrame)"
  adb logcat -d | tail -50
  exit 1
fi
echo "=== back"
adb shell input keyevent KEYCODE_BACK
sleep 3
adb exec-out screencap -p > smoke-tv-shots/back.png || true
adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|ResumedActivity" || true
echo "TV SMOKE PASS"
