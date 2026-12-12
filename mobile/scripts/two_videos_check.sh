#!/usr/bin/env bash
# Plays a 4K video and its 1080p copy side by side on the running emulator and measures the memory.
# Needs big.mp4 and small.mp4 here and both debug APKs built.
set -euo pipefail
APP=app.selects.mobile
OUT=app/build/two-videos
mkdir -p "$OUT"
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
for f in big small; do adb push $f.mp4 /data/local/tmp/$f.mp4; done
adb shell chmod 644 /data/local/tmp/big.mp4 /data/local/tmp/small.mp4
adb logcat -c
adb shell am instrument -w -e class "$APP.TwoVideosTest" "$APP.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/tests.txt" || true
adb logcat -d > "$OUT/logcat.txt"
adb pull "/sdcard/Android/data/$APP/files/two-videos.png" "$OUT/" || true
grep "TWOVIDEOS" "$OUT/logcat.txt" || true
grep -A 25 -E "FATAL EXCEPTION|OutOfMemoryError" "$OUT/logcat.txt" | head -60 || true
grep -q "^OK (" "$OUT/tests.txt"
