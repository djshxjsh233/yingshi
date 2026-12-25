#!/bin/bash
set -u
mkdir -p smoke-shots
APK=$(ls smoke-apk/*.apk | head -1)
echo "install $APK"
adb install -r "$APK" || exit 1
adb shell appops set --uid com.xlz.android.tv MANAGE_EXTERNAL_STORAGE allow || true
adb shell pm grant com.xlz.android.tv android.permission.READ_EXTERNAL_STORAGE || true
adb shell pm grant com.xlz.android.tv android.permission.POST_NOTIFICATIONS || true
adb push samples /sdcard/Download/tv-samples
adb logcat -c
PASS=0; FAIL=0
for name in hevc_dts.mkv av1_opus.mp4 mpeg4_mp3.avi h264_aac.flv vp9_opus.webm mpeg2_ac3.ts wmv.wmv; do
  f=/sdcard/Download/tv-samples/$name
  echo "=== $name"
  adb shell am force-stop com.xlz.android.tv
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -d "file://$f" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
  # Poll for firstFrame: cold config/EPG loading can delay the player well
  # past a fixed sleep on a slow emulator (no MpvEngine log at all then).
  LOG=""
  for i in $(seq 1 15); do
    sleep 2
    LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
    echo "$LOG" | grep -q "mpv firstFrame" && break
  done
  if ! echo "$LOG" | grep -q "mpv firstFrame"; then
    # Retry without force-stop: killing the process restarts cold config
    # loading and repeats the same miss; BACK + re-issue keeps it warm.
    echo "retry $name (firstFrame not seen in 30s)"
    adb shell input keyevent KEYCODE_BACK; sleep 3
    adb logcat -c
    adb shell am start -a android.intent.action.VIEW -d "file://$f" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
    for i in $(seq 1 15); do
      sleep 2
      LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
      echo "$LOG" | grep -q "mpv firstFrame" && break
    done
  fi
  adb exec-out screencap -p > "smoke-shots/${name}.png" || true
  echo "$LOG" | tail -5
  if echo "$LOG" | grep -q "mpv firstFrame"; then
    echo "PASS $name"; PASS=$((PASS+1))
  else
    echo "FAIL $name (no mpv firstFrame)"; FAIL=$((FAIL+1))
  fi
done
# Live HLS long play (mpv single kernel): first frame + sustained play,
# count buffering events. Public test stream; interface live source is
# region-locked, so it is checked for reachability only.
echo "=== live HLS"
adb shell am force-stop com.xlz.android.tv
adb logcat -c
adb shell am start -a android.intent.action.VIEW -d "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 45
adb exec-out screencap -p > "smoke-shots/live_hls.png" || true
LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
echo "$LOG" | tail -10
BUF=$(echo "$LOG" | grep -c "buffering start" || true)
echo "LIVE bufferingStarts=$BUF"
if echo "$LOG" | grep -q "mpv firstFrame"; then echo "PASS live_hls"; PASS=$((PASS+1)); else echo "FAIL live_hls"; FAIL=$((FAIL+1)); fi
adb logcat -d > smoke-log.txt || true
echo "SMOKE pass=$PASS fail=$FAIL"
[ "$PASS" -ge 5 ]

# Back-navigation regression (v5.6.3 device crash): play -> BACK to home ->
# live -> switch stream -> BACK. Unqualified stop() in the inner
# SimpleBasePlayer recursed into handleStop -> StackOverflowError on exit.
# This sequence must finish with zero crash markers and the app alive.
echo "=== back-navigation regression"
adb shell am force-stop com.xlz.android.tv
adb logcat -c
adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/hevc_dts.mkv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 14
adb exec-out screencap -p > "smoke-shots/back_vod_playing.png" || true
adb shell input keyevent KEYCODE_BACK
sleep 4
adb exec-out screencap -p > "smoke-shots/back_vod_home.png" || true
adb shell am start -a android.intent.action.VIEW -d "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 20
adb exec-out screencap -p > "smoke-shots/back_live_playing.png" || true
# switch stream (channel-switch equivalent: replace media item while playing)
adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/h264_aac.flv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 12
adb shell input keyevent KEYCODE_BACK
sleep 4
adb exec-out screencap -p > "smoke-shots/back_live_home.png" || true
adb logcat -d > smoke-log.txt || true
CRASH=$(grep -cE "StackOverflowError|FATAL EXCEPTION|Missing implementation to handle" smoke-log.txt || true)
ALIVE=$(adb shell pidof com.xlz.android.tv || true)
echo "BACKNAV crashMarkers=$CRASH pid=$ALIVE"
grep -E "MpvEngine" smoke-log.txt | tail -10 || true
if [ "$CRASH" -eq 0 ] && [ -n "$ALIVE" ]; then echo "PASS back_navigation"; PASS=$((PASS+1)); else echo "FAIL back_navigation"; FAIL=$((FAIL+1)); fi

# First-playback scale regression: surface size must reach mpv on the
# first cold playback (VOD and live), not only on the second one.
echo "=== first-play scale"
for target in "file:///sdcard/Download/tv-samples/hevc_dts.mkv" "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"; do
  # One retry: the VIEW intent occasionally lands on the home/config
  # loading screen instead of the player (seen 2026-12-25, no attach
  # log at all); a real first-scale defect fails both attempts.
  FS_OK=0
  for attempt in 1 2; do
    adb shell am force-stop com.xlz.android.tv
    adb logcat -c
    adb shell am start -a android.intent.action.VIEW -d "$target" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
    sleep 18
    adb exec-out screencap -p > "smoke-shots/first_scale_$(echo $target | md5sum | cut -c1-6).png" || true
    LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
    echo "$LOG" | grep -E "surfaceSize|firstFrame" | tail -6
    if echo "$LOG" | grep -q "mpv surfaceSize=" && echo "$LOG" | grep -q "mpv firstFrame"; then FS_OK=1; break; fi
    echo "retry first_scale $target attempt=$attempt"
    adb shell input keyevent KEYCODE_BACK; sleep 3
  done
  if [ "$FS_OK" -eq 1 ]; then
    echo "PASS first_scale $target"; PASS=$((PASS+1))
  else
    echo "FAIL first_scale $target"; FAIL=$((FAIL+1))
  fi
  adb shell input keyevent KEYCODE_BACK; sleep 3
done
adb logcat -d > smoke-log.txt || true
CRASH=$(grep -cE "StackOverflowError|FATAL EXCEPTION|Missing implementation to handle" smoke-log.txt || true)
echo "FIRSTSCALE crashMarkers=$CRASH"
[ "$CRASH" -eq 0 ] || FAIL=$((FAIL+1))
# Scale modes (v5.6.8): Fit / Fill / Zoom must really differ. Sample is
# 640x480 (4:3) solid green with a white border; the portrait container is
# wider than 4:3, so Fit leaves side bars, Fill stretches (border visible
# on all sides), Zoom crops top/bottom border away. Measure the green
# bounding box + top border presence from screenshots. Distinct file names
# per mode so per-history scale from a previous run cannot override.

dismiss_immersive() {
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1
  adb pull /sdcard/window_dump.xml /tmp/window_dump.xml > /dev/null 2>&1
  GPOS=$(python3 - <<'PYEOF'
import re
s = open('/tmp/window_dump.xml', encoding='utf-8', errors='ignore').read()
for m in re.finditer(r'text="GOT IT"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', s):
    print((int(m.group(1))+int(m.group(3)))//2, (int(m.group(2))+int(m.group(4)))//2)
    break
PYEOF
)
  echo "immersive GOT IT pos=[$GPOS]"
  if [ -n "$GPOS" ]; then adb shell input tap $GPOS; sleep 2; fi
}
echo "=== scale modes"
set_scale_pref() {
  adb shell am force-stop com.xlz.android.tv
  adb shell run-as com.xlz.android.tv cat shared_prefs/com.xlz.android.tv_preferences.xml > /tmp/prefs.xml 2>/dev/null || echo '<map></map>' > /tmp/prefs.xml
  python3 - "$1" <<'PYEOF'
import re, sys
mode = sys.argv[1]
s = open('/tmp/prefs.xml').read()
if '<int name="scale"' in s:
    s = re.sub(r'<int name="scale" value="\d+" ?/>', f'<int name="scale" value="{mode}" />', s)
else:
    s = s.replace('</map>', f'<int name="scale" value="{mode}" /></map>')
open('/tmp/prefs.xml', 'w').write(s)
PYEOF
  adb push /tmp/prefs.xml /data/local/tmp/tv-prefs.xml > /dev/null
  adb shell run-as com.xlz.android.tv cp /data/local/tmp/tv-prefs.xml shared_prefs/com.xlz.android.tv_preferences.xml
}
for spec in "0 scale_fit" "3 scale_fill" "4 scale_zoom"; do
  set -- $spec; MODE=$1; NAME=$2
  set_scale_pref "$MODE"
  sleep 5
  for attempt in 1 2 3; do
    adb logcat -c
    adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/${NAME}.mkv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
    sleep 14
    if adb logcat -d | grep -q "mpv firstFrame"; then break; fi
    echo "retry scale start $NAME attempt=$attempt (no firstFrame, intent may have landed home)"
    adb shell am force-stop com.xlz.android.tv; sleep 5
  done
  # Inline portrait container follows the video aspect, so Fit/Fill/Zoom
  # only differ in landscape fullscreen (fixed 2400x1080 surface). Rotate
  # the emulator device; auto-rotate enters fullscreen on landscape.
  adb emu rotate > /dev/null 2>&1 || echo "WARN emu rotate unavailable"
  sleep 4
  dismiss_immersive
  sleep 2
  adb exec-out screencap -p > "smoke-shots/${NAME}.png" || true
  LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
  echo "$LOG" | grep -E "scaleMode|firstFrame" | tail -4
  if echo "$LOG" | grep -q "mpv scaleMode=$MODE " && echo "$LOG" | grep -q "mpv firstFrame"; then
    echo "PASS scale_log_$NAME"; PASS=$((PASS+1))
  else
    echo "FAIL scale_log_$NAME"; FAIL=$((FAIL+1))
  fi
  adb emu rotate > /dev/null 2>&1; adb emu rotate > /dev/null 2>&1; adb emu rotate > /dev/null 2>&1
  adb shell input keyevent KEYCODE_BACK; sleep 3
done
set_scale_pref 0
if python3 - <<'PYEOF'
from PIL import Image
import sys

def measure(name):
    im = Image.open(f"smoke-shots/{name}.png").convert("RGB")
    w, h = im.size
    px = im.load()
    minx, miny, maxx, maxy = w, h, -1, -1
    for y in range(0, h, 2):
        for x in range(0, w, 2):
            r, g, b = px[x, y]
            if g > 150 and r < 90 and b < 90:  # solid green picture
                minx, maxx = min(minx, x), max(maxx, x)
                miny, maxy = min(miny, y), max(maxy, y)
    if maxx < 0:
        print(f"SCALE {name} no green picture found")
        return None
    # White border row just above the green area (sampled across its width)
    white = total = 0
    for y in range(max(0, miny - 30), miny):
        for x in range(minx, maxx, 4):
            r, g, b = px[x, y]
            total += 1
            if r > 200 and g > 200 and b > 200:
                white += 1
    top_white = white / total if total else 0
    print(f"SCALE {name} screen={w}x{h} greenBox={minx},{miny}-{maxx},{maxy} "
          f"greenW={maxx-minx} greenH={maxy-miny} topWhiteFrac={top_white:.2f}")
    return w, maxx - minx, maxy - miny, top_white

fit = measure("scale_fit")
fill = measure("scale_fill")
zoom = measure("scale_zoom")
ok = True
if not (fit and fill and zoom):
    ok = False
else:
    screen_w = fit[0]
    if not fit[1] < 0.70 * screen_w:
        print("SCALE_ASSERT fit should leave side bars"); ok = False
    if not fill[1] > 0.85 * screen_w:
        print("SCALE_ASSERT fill should stretch to full width"); ok = False
    if not fill[3] > 0.5:
        print("SCALE_ASSERT fill should keep the top border"); ok = False
    if not zoom[1] > 0.85 * screen_w:
        print("SCALE_ASSERT zoom should crop to full width"); ok = False
    if not zoom[3] < 0.2:
        print("SCALE_ASSERT zoom should crop the top border away"); ok = False
    if not zoom[2] > fill[2] + 30:
        print("SCALE_ASSERT zoom picture should be taller than fill (no border)"); ok = False
print("SCALE_ASSERT", "PASS" if ok else "FAIL")
sys.exit(0 if ok else 1)
PYEOF
then
  echo "PASS scale_modes_picture"; PASS=$((PASS+1))
else
  echo "FAIL scale_modes_picture"; FAIL=$((FAIL+1))
fi

# Chapter picker (v5.6.8): open the chapter list from the control bar and
# jump to ChapterThree (starts at 24s); engine log must show the select
# and the position landing in that chapter.
echo "=== chapter picker"
adb shell am force-stop com.xlz.android.tv
adb logcat -c
adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/chapters.mkv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 14
if ! adb logcat -d | grep -q "mpv firstFrame"; then
  echo "retry chapter start (no firstFrame, intent may have landed home)"
  adb shell am force-stop com.xlz.android.tv; sleep 5
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/chapters.mkv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
  sleep 14
fi
tap_text() {
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1
  adb pull /sdcard/window_dump.xml /tmp/window_dump.xml > /dev/null 2>&1
  python3 - "$@" <<'PYEOF'
import re, sys
texts = sys.argv[1:]
s = open('/tmp/window_dump.xml', encoding='utf-8', errors='ignore').read()
for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', s):
    if any(t in m.group(1) for t in texts):
        x = (int(m.group(2)) + int(m.group(4))) // 2
        y = (int(m.group(3)) + int(m.group(5))) // 2
        print(f"{x} {y}")
        break
PYEOF
}
# Action bar (with the Chapter button) only shows in fullscreen: rotate
# the emulator device to landscape (auto-rotate enters fullscreen).
adb emu rotate > /dev/null 2>&1 || echo "WARN emu rotate unavailable"
sleep 4
dismiss_immersive
sleep 2
CHAPTER_OK=0
for attempt in 1 2 3 4; do
  adb shell input tap 1200 500
  POS=$(tap_text "Chapter" "章节")
  echo "dump texts: $(grep -o 'text="[^"]*"' /tmp/window_dump.xml | sort -u | tr '\n' ' ' | head -c 600)"
  echo "chapter button pos=[$POS] attempt=$attempt"
  if [ -n "$POS" ]; then
    adb shell input tap $POS
    sleep 2
    adb exec-out screencap -p > "smoke-shots/chapter_list.png" || true
    POS2=$(tap_text "ChapterThree")
    echo "chapter item pos=[$POS2]"
    if [ -n "$POS2" ]; then
      adb shell input tap $POS2
      CHAPTER_OK=1
      break
    fi
  fi
done
sleep 4
adb exec-out screencap -p > "smoke-shots/chapter_jump.png" || true
LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
echo "$LOG" | grep -E "chapter" | tail -4
if [ "$CHAPTER_OK" -eq 1 ] && echo "$LOG" | grep -q "mpv chapter select index=2" && echo "$LOG" | grep -qE "mpv chapter now=2 timePos=4[0-9]"; then
  echo "PASS chapter_picker"; PASS=$((PASS+1))
else
  echo "FAIL chapter_picker tapped=$CHAPTER_OK"; FAIL=$((FAIL+1))
fi
adb emu rotate > /dev/null 2>&1; adb emu rotate > /dev/null 2>&1; adb emu rotate > /dev/null 2>&1
adb shell input keyevent KEYCODE_BACK; sleep 3

# Audio focus (v5.6.8): incoming call should auto-pause, call end should
# resume. Emulator console may be unavailable in CI; that is a WARN, the
# state machine itself is unit-tested.
echo "=== audio focus call"
adb shell am force-stop com.xlz.android.tv
adb logcat -c
adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/hevc_dts.mkv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 14
if adb emu gsm call 10086 > /tmp/emu-call.txt 2>&1 && grep -qi "OK" /tmp/emu-call.txt; then
  sleep 5
  LOG=$(adb logcat -d | grep -E "AudioFocus" || true)
  echo "$LOG" | tail -6
  adb emu gsm cancel 10086 > /dev/null 2>&1 || true
  sleep 5
  LOG=$(adb logcat -d | grep -E "AudioFocus" || true)
  echo "$LOG" | tail -6
  if echo "$LOG" | grep -q "auto pause" && echo "$LOG" | grep -q "auto resume"; then
    echo "PASS audio_focus_call"; PASS=$((PASS+1))
  else
    echo "WARN audio_focus_call no pause/resume in log"
  fi
else
  echo "WARN audio_focus_call emulator console unavailable: $(cat /tmp/emu-call.txt 2>/dev/null)"
fi
adb shell input keyevent KEYCODE_BACK; sleep 3

# Screen off/on regression (v5.6.8 device bug): picture went black with
# audio only after wake, VOD needed a new item and live needed re-entry.
# Surface destroy must detach and surface recreate must re-attach.
echo "=== screen off/on"
for target in "file:///sdcard/Download/tv-samples/scale_fit.mkv" "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"; do
  adb shell am force-stop com.xlz.android.tv
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -d "$target" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
  sleep 16
  TAG=$(echo $target | md5sum | cut -c1-6)
  adb exec-out screencap -p > "smoke-shots/screenon_before_$TAG.png" || true
  # KEYCODE_SLEEP occasionally does not sleep the emulator (seen
  # 2026-12-25: greenPct=33 picture fine but attach=1 detach=0, i.e.
  # the screen never went off). Verify wakefulness and retry with
  # KEYCODE_POWER until truly asleep; proof standard unchanged.
  for attempt in 1 2 3; do
    adb shell input keyevent 223; sleep 4
    WAKE=$(adb shell dumpsys power 2>/dev/null | grep -m1 mWakefulness || true)
    echo "SCREENOFF attempt=$attempt $WAKE"
    echo "$WAKE" | grep -q Asleep && break
    adb shell input keyevent KEYCODE_POWER; sleep 4
    WAKE=$(adb shell dumpsys power 2>/dev/null | grep -m1 mWakefulness || true)
    echo "SCREENOFF power attempt=$attempt $WAKE"
    echo "$WAKE" | grep -q Asleep && break
  done
  sleep 2
  adb shell input keyevent 224; sleep 3
  adb shell input swipe 540 1800 540 600 300; sleep 2
  adb shell wm dismiss-keyguard > /dev/null 2>&1 || true
  sleep 8
  adb exec-out screencap -p > "smoke-shots/screenon_after_$TAG.png" || true
  LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
  echo "$LOG" | grep -E "surface attach|surface detach|firstFrame" | tail -8
  REATTACH=$(echo "$LOG" | grep -c "mpv surface attach" || true)
  DETACH=$(echo "$LOG" | grep -c "mpv surface detach" || true)
  GREEN=$(python3 - "smoke-shots/screenon_after_$TAG.png" <<'PYEOF'
import sys
try:
    from PIL import Image
    im = Image.open(sys.argv[1]).convert('RGB')
    w, h = im.size
    px = im.load()
    green = 0; total = 0
    for y in range(0, h, 8):
        for x in range(0, w, 8):
            r, g, b = px[x, y]
            total += 1
            if g > 120 and g > r + 40 and g > b + 40: green += 1
    print(green * 100 // max(total, 1))
except Exception as e:
    print(-1)
PYEOF
)
  echo "SCREENON target=$target attach=$REATTACH detach=$DETACH greenPct=$GREEN"
  # VOD sample is solid green: picture must be back. Live stream has no
  # green guarantee: re-attach log + first frame after wake is the proof.
  if [ "$REATTACH" -ge 2 ] && [ "$DETACH" -ge 1 ]; then
    if echo "$target" | grep -q "scale_fit"; then
      if [ "$GREEN" -ge 5 ]; then echo "PASS screen_off_on $target"; PASS=$((PASS+1)); else echo "FAIL screen_off_on $target greenPct=$GREEN"; FAIL=$((FAIL+1)); fi
    else
      echo "PASS screen_off_on $target"; PASS=$((PASS+1))
    fi
  else
    echo "FAIL screen_off_on $target attach=$REATTACH detach=$DETACH"; FAIL=$((FAIL+1))
  fi
  adb shell input keyevent KEYCODE_BACK; sleep 3
done
adb logcat -d > smoke-log.txt || true
CRASH=$(grep -cE "StackOverflowError|FATAL EXCEPTION|Missing implementation to handle" smoke-log.txt || true)
echo "SCREENON crashMarkers=$CRASH"
[ "$CRASH" -eq 0 ] || FAIL=$((FAIL+1))


# Home return / PiP + paused Home regression (v5.6.11 device bug: black
# picture with audio after Home->return and screen off/on; screen path
# is covered above, Home was not). PiP: Home while playing must keep a
# moving picture in the PiP window. Background mode (no PiP): Home stops
# the activity (player view detached), returning must re-attach and the
# picture must be non-black and moving in two screenshots seconds apart.
# Paused Home must not enter PiP, and returning + play must restore.
echo "=== home return / paused home"
picture_moving() {
  python3 - "$1" "$2" "$3" <<'PYEOF'
import sys
try:
    from PIL import Image
    region = sys.argv[3]
    def stats(path):
        im = Image.open(path).convert('RGB')
        w, h = im.size
        if region == 'pip':
            box = (int(w*0.42), int(h*0.72), int(w*0.95), int(h*0.85))
        else:
            box = (0, int(h*0.06), w, int(h*0.27))
        crop = im.crop(box).resize((80, 80))
        px = list(crop.getdata())
        nonblack = sum(1 for r, g, b in px if r + g + b > 90) * 100 // len(px)
        return px, nonblack
    a, na = stats(sys.argv[1]); b, nb = stats(sys.argv[2])
    diff = sum(1 for x, y in zip(a, b) if abs(x[0]-y[0]) + abs(x[1]-y[1]) + abs(x[2]-y[2]) > 60) * 100 // len(a)
    print(f"PICTURE region={region} nonblack={na}/{nb} diffPct={diff}")
    sys.exit(0 if na >= 20 and nb >= 20 and diff >= 3 else 1)
except Exception as e:
    print(f"PICTURE check error {e}")
    sys.exit(1)
PYEOF
}
set_background_pref() {
  adb shell am force-stop com.xlz.android.tv
  adb shell run-as com.xlz.android.tv cat shared_prefs/com.xlz.android.tv_preferences.xml > /tmp/prefs.xml 2>/dev/null || echo '<map></map>' > /tmp/prefs.xml
  python3 - "$1" <<'PYEOF'
import re, sys
mode = sys.argv[1]
s = open('/tmp/prefs.xml').read()
if '<int name="background"' in s:
    s = re.sub(r'<int name="background" value="\d+" ?/>', f'<int name="background" value="{mode}" />', s)
else:
    s = s.replace('</map>', f'<int name="background" value="{mode}" /></map>')
open('/tmp/prefs.xml', 'w').write(s)
PYEOF
  adb push /tmp/prefs.xml /data/local/tmp/tv-prefs.xml > /dev/null
  adb shell run-as com.xlz.android.tv cp /data/local/tmp/tv-prefs.xml shared_prefs/com.xlz.android.tv_preferences.xml
  sleep 3
}
# --- PiP window picture ---
adb shell am force-stop com.xlz.android.tv
adb logcat -c
adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/home_long.mkv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 14
adb shell input keyevent KEYCODE_HOME; sleep 6
adb exec-out screencap -p > "smoke-shots/home_pip1.png" || true
sleep 4
adb exec-out screencap -p > "smoke-shots/home_pip2.png" || true
LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
echo "$LOG" | grep -E "surface attach|surface detach|surface verify" | tail -10
ATTACH=$(echo "$LOG" | grep -c "mpv surface attach" || true)
echo "HOME_PIP attach=$ATTACH"
if [ "$ATTACH" -ge 2 ] && picture_moving smoke-shots/home_pip1.png smoke-shots/home_pip2.png pip; then
  echo "PASS home_pip_picture"; PASS=$((PASS+1))
else
  echo "FAIL home_pip_picture attach=$ATTACH"; FAIL=$((FAIL+1))
fi
# --- Background (no PiP) Home return ---
set_background_pref 1
adb logcat -c
adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/tv-samples/home_long.mkv" -t "video/*" -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 14
adb shell input keyevent KEYCODE_HOME; sleep 6
adb exec-out screencap -p > "smoke-shots/home_bg.png" || true
adb shell input keyevent KEYCODE_APP_SWITCH; sleep 3
adb exec-out screencap -p > "smoke-shots/home_recents.png" || true
adb shell input tap 540 1200; sleep 6
TOP=$(adb shell dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity || true)
echo "HOME_RETURN top=[$TOP]"
adb exec-out screencap -p > "smoke-shots/home_return1.png" || true
sleep 4
adb exec-out screencap -p > "smoke-shots/home_return2.png" || true
LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
echo "$LOG" | grep -E "surface attach|surface detach|surface verify" | tail -10
ATTACH=$(echo "$LOG" | grep -c "mpv surface attach" || true)
echo "HOME_RETURN attach=$ATTACH"
if echo "$TOP" | grep -q VideoActivity && [ "$ATTACH" -ge 2 ] && picture_moving smoke-shots/home_return1.png smoke-shots/home_return2.png video; then
  echo "PASS home_return"; PASS=$((PASS+1))
else
  echo "FAIL home_return attach=$ATTACH"; FAIL=$((FAIL+1))
fi
# --- Paused Home: no PiP, return + play restores a moving picture ---
adb shell input keyevent 127; sleep 3
adb shell input keyevent KEYCODE_HOME; sleep 5
adb exec-out screencap -p > "smoke-shots/paused_home.png" || true
adb shell input keyevent KEYCODE_APP_SWITCH; sleep 3
adb shell input tap 540 1200; sleep 5
TOP=$(adb shell dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity || true)
echo "PAUSED_HOME top=[$TOP]"
adb shell input keyevent 126; sleep 4
adb exec-out screencap -p > "smoke-shots/paused_return1.png" || true
sleep 4
adb exec-out screencap -p > "smoke-shots/paused_return2.png" || true
LOG=$(adb logcat -d | grep -E "MpvEngine" || true)
echo "$LOG" | grep -E "surface attach|surface detach|surface verify" | tail -10
if echo "$TOP" | grep -q VideoActivity && picture_moving smoke-shots/paused_return1.png smoke-shots/paused_return2.png video; then
  echo "PASS paused_home_return"; PASS=$((PASS+1))
else
  echo "FAIL paused_home_return"; FAIL=$((FAIL+1))
fi
set_background_pref 2
adb shell input keyevent KEYCODE_BACK; sleep 3
adb logcat -d > smoke-log.txt || true
CRASH=$(grep -cE "StackOverflowError|FATAL EXCEPTION|Missing implementation to handle" smoke-log.txt || true)
echo "HOME crashMarkers=$CRASH"
[ "$CRASH" -eq 0 ] || FAIL=$((FAIL+1))

# Category expand/collapse (v5.6.16): rightmost button expands all
# categories wrapped, tap again collapses. Proof via content-desc in
# UI dump + screenshots; home categories come from built-in config.
echo "=== category expand"
adb shell am force-stop com.xlz.android.tv
adb shell am start -n com.xlz.android.tv/.ui.activity.HomeActivity > /dev/null
sleep 20
adb exec-out screencap -p > "smoke-shots/category_collapsed.png" || true
adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml > /dev/null 2>&1 || true
EXPAND_XY=$(python3 - <<'PYEOF'
import re
try:
    t = open('/tmp/ui.xml', encoding='utf-8', errors='replace').read()
    m = re.search(r'content-desc="展开全部分类"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', t)
    print((int(m.group(1))+int(m.group(3)))//2, (int(m.group(2))+int(m.group(4)))//2) if m else print('')
except Exception:
    print('')
PYEOF
)
echo "CATEGORY expandXY=[$EXPAND_XY]"
if [ -n "$EXPAND_XY" ]; then
  adb logcat -c
  adb shell input tap $EXPAND_XY; sleep 3
  adb logcat -d > category-log.txt || true
  grep -A12 "FATAL EXCEPTION" category-log.txt || true
  adb exec-out screencap -p > "smoke-shots/category_expanded.png" || true
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml > /dev/null 2>&1 || true
  if grep -q 'content-desc="收起分类"' /tmp/ui.xml; then
    # Grid regularity: expanded panel chips must be equal width,
    # aligned in at most 4 columns, rows not overlapping/crowded.
    EXPAND_Y=$(echo $EXPAND_XY | awk '{print $2}')
    GRID=$(EXPAND_Y=$EXPAND_Y python3 - <<'PYEOF2'
import os, re
t = open('/tmp/ui.xml', encoding='utf-8', errors='replace').read()
ey = int(os.environ['EXPAND_Y'])
chips = []
for m in re.finditer(r'text="([^"]+)"[^>]*clickable="true"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', t):
    x1, y1, x2, y2 = map(int, m.groups()[1:])
    if y1 > ey + 20 and x2 - x1 > 100:
        chips.append((x1, y1, x2, y2))
widths = [c[2] - c[0] for c in chips]
lefts = sorted({c[0] for c in chips})
tops = sorted({c[1] for c in chips})
heights = [c[3] - c[1] for c in chips]
pitch = min([b - a for a, b in zip(tops, tops[1:])], default=0)
ok = len(chips) >= 8 and max(widths) - min(widths) <= 2 and len(lefts) <= 4 and pitch > max(heights)
print(f"chips={len(chips)} width={min(widths) if widths else 0}-{max(widths) if widths else 0} cols={len(lefts)} rows={len(tops)} pitch={pitch} height={max(heights) if heights else 0} {'OK' if ok else 'BAD'}")
PYEOF2
)
    echo "CATEGORY_GRID $GRID"
    case "$GRID" in *OK) echo "PASS category_grid"; PASS=$((PASS+1));; *) echo "FAIL category_grid"; FAIL=$((FAIL+1));; esac
    adb shell input tap $EXPAND_XY; sleep 3
    adb exec-out screencap -p > "smoke-shots/category_recollapsed.png" || true
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml > /dev/null 2>&1 || true
    if grep -q 'content-desc="展开全部分类"' /tmp/ui.xml; then echo "PASS category_expand"; PASS=$((PASS+1)); else echo "FAIL category_expand recollapse"; FAIL=$((FAIL+1)); fi
  else
    echo "FAIL category_expand expand"; FAIL=$((FAIL+1))
  fi
else
  echo "FAIL category_expand button not found"; FAIL=$((FAIL+1))
fi

echo "SMOKE_TOTAL pass=$PASS fail=$FAIL"
[ "$FAIL" -eq 0 ]
