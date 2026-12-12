#!/usr/bin/env bash
# Checks the app on an emulator of an older Android: the device tests on the debug build, then the
# release build people download, opened and left running. Needs both builds and one running emulator.
set -euo pipefail
APP=app.selects.mobile
OUT=app/build/old-android
mkdir -p "$OUT"
trap 'adb logcat -d > "$OUT/logcat.txt" || true' EXIT

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb push app/src/androidTest/assets/dated.mp4 /data/local/tmp/dated.mp4
adb logcat -c
adb shell am instrument -w -e class "$APP.OldAndroidTest" "$APP.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/tests.txt"
adb logcat -d -s VIDEOPLACE | tee "$OUT/place.txt"
adb pull "/sdcard/Android/data/$APP/files/home.png" "$OUT/home-debug.png" || true
for i in 0 1 2; do adb pull "/sdcard/Android/data/$APP/files/reel-$i.png" "$OUT/" || true; done
grep -q "^OK (" "$OUT/tests.txt"

adb uninstall "$APP.test"
adb uninstall "$APP"
adb install app/build/outputs/apk/release/app-release.apk
adb shell pm grant "$APP" android.permission.READ_EXTERNAL_STORAGE
adb logcat -c
adb shell am start -W -n "$APP/.MainActivity"
sleep 40
adb exec-out screencap -p > "$OUT/home-release.png"
adb shell pidof "$APP"
if adb logcat -d | grep -A 20 "FATAL EXCEPTION"; then echo "The release build crashed"; exit 1; fi
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -lt 29 ]; then
  adb shell dumpsys package "$APP" | grep "WRITE_EXTERNAL_STORAGE: granted=true"
fi
echo "Works on Android $(adb shell getprop ro.build.version.release)"
