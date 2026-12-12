#!/usr/bin/env bash
# Checks the app on an emulator of an older Android: the device tests on the debug build, then the
# release build people download, opened and left running. Needs one running emulator, and both builds:
# on GitHub they are fetched from the jobs that make them, as soon as they are ready.
set -euo pipefail
APP=app.selects.mobile
OUT=app/build/old-android
mkdir -p "$OUT"
trap 'adb logcat -d > "$OUT/logcat.txt" || true' EXIT

# built KIND: waits for the app-KIND job of this run and puts its files where a local build would.
built() {
  [ -n "${GITHUB_RUN_ID:-}" ] || return 0
  local into="$PWD/app/build/outputs/apk" got state
  for _ in $(seq 1 180); do
    # A new folder each time: files left by a download that broke off would stop the next one.
    got="$(mktemp -d)"
    if gh run download "$GITHUB_RUN_ID" -R "$GITHUB_REPOSITORY" -n "app-$1" -D "$got" 2>/dev/null; then
      mkdir -p "$into" && cp -r "$got"/. "$into"/
      return 0
    fi
    state="$(gh api "repos/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID/jobs" --jq ".jobs[] | select(.name == \"app-$1\") | .conclusion // empty" 2>/dev/null || true)"
    case "$state" in failure|cancelled|timed_out) echo "app-$1 was not built: $state"; exit 1 ;; esac
    sleep 5
  done
  echo "app-$1 did not arrive"
  exit 1
}

built debug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb push app/src/androidTest/assets/dated.mp4 /data/local/tmp/dated.mp4
adb logcat -c
adb shell am instrument -w -e class "$APP.OldAndroidTest" "$APP.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/tests.txt"
# Which tests ran, and which found nothing to test on this Android.
adb logcat -d -s TestRunner SelectsShrink > "$OUT/test-log.txt"
# The app is closed for real while it makes a video smaller, then started again: each run of
# "am instrument" begins and ends by stopping the app, as a force close does.
for step in startsAndIsClosed goesOnWhereItWas; do
  adb shell am instrument -w -e class "$APP.ClosedVideoTest#$step" "$APP.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/closed-$step.txt"
done
adb pull "/sdcard/Android/data/$APP/files/home.png" "$OUT/home-debug.png" || true
for i in 0 1 2; do adb pull "/sdcard/Android/data/$APP/files/reel-$i.png" "$OUT/" || true; done
for f in tests closed-startsAndIsClosed closed-goesOnWhereItWas; do grep -q "^OK (" "$OUT/$f.txt"; done

adb uninstall "$APP.test"
adb uninstall "$APP"
built release
adb install app/build/outputs/apk/release/app-release.apk
adb shell pm grant "$APP" android.permission.READ_EXTERNAL_STORAGE
adb logcat -c
adb shell am start -W -n "$APP/.MainActivity"
sleep 20
adb exec-out screencap -p > "$OUT/home-release.png"
adb shell pidof "$APP"
if adb logcat -d | grep -A 20 "FATAL EXCEPTION"; then echo "The release build crashed"; exit 1; fi
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -lt 29 ]; then
  adb shell dumpsys package "$APP" | grep "WRITE_EXTERNAL_STORAGE: granted=true"
fi
echo "Works on Android $(adb shell getprop ro.build.version.release)"
