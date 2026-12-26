#!/bin/bash
# TV (leanback) smoke: install the x86_64 leanback debug APK on the
# emulator (landscape), launch Home, play a sample (mpv engine), go
# back, then force the system MediaPlayer engine (the Android 4.x
# fallback) and play again. Screenshot each step.
set -u
mkdir -p smoke-tv-shots
APK=$(ls smoke-tv-apk/*.apk | head -1)
echo "install $APK"
adb install -r "$APK" || exit 1
adb shell appops set --uid com.xlz.android.tv MANAGE_EXTERNAL_STORAGE allow || true
adb shell pm grant com.xlz.android.tv android.permission.POST_NOTIFICATIONS || true
adb shell pm grant com.xlz.android.tv android.permission.RECORD_AUDIO || true
adb push samples /sdcard/Download/tv-samples || true
adb logcat -c
echo "=== launch leanback Home (landscape)"
adb shell am start -n com.xlz.android.tv/.ui.activity.HomeActivity
sleep 20
adb exec-out screencap -p > smoke-tv-shots/home.png || true
TOP=$(adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|ResumedActivity" || true)
echo "$TOP"
if echo "$TOP" | grep -q CrashActivity; then
  echo "FAIL tv home crashed"
  adb logcat -d | grep -A 40 -E "FATAL EXCEPTION|AndroidRuntime" | head -80
  adb logcat -d | grep -iE "DLNARenderer|upnp|jetty" | head -20
  exit 1
fi
play_sample() {
  local tag="$1" expect="$2" file="${3:-h264_aac.flv}"
  echo "=== play sample ($tag)"
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/$file" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
  local LOG=""
  for i in $(seq 1 15); do
    sleep 2
    LOG=$(adb logcat -d | grep -E "MpvEngine|SystemEngine" || true)
    echo "$LOG" | grep -q "firstFrame" && break
  done
  adb exec-out screencap -p > "smoke-tv-shots/play-$tag.png" || true
  echo "$LOG" | tail -5
  if echo "$LOG" | grep -q "firstFrame"; then
    echo "PASS tv play firstFrame ($tag)"
  else
    echo "FAIL tv play (no firstFrame, $tag)"
    adb logcat -d | grep -A 40 -E "FATAL EXCEPTION|AndroidRuntime" | head -80
    adb logcat -d | tail -50
    exit 1
  fi
  echo "=== back ($tag)"
  adb shell input keyevent KEYCODE_BACK
  sleep 3
  adb exec-out screencap -p > "smoke-tv-shots/back-$tag.png" || true
  adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|ResumedActivity" || true
}
play_sample mpv MpvEngine
echo "=== force system engine (Android 4.x fallback path)"
adb shell settings put global tv_force_system_engine 1
adb shell am force-stop com.xlz.android.tv
sleep 2
adb shell am start -n com.xlz.android.tv/.ui.activity.HomeActivity
sleep 15
adb exec-out screencap -p > smoke-tv-shots/home-system.png || true
play_sample system SystemEngine h264_aac.mp4
adb shell settings put global tv_force_system_engine 0
echo "TV SMOKE PASS"
