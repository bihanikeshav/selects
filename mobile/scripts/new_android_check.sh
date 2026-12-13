#!/usr/bin/env bash
# Checks on an emulator of a recent Android that smaller copies keep their originals' dates,
# and that a restored original is listed beside its copy.
set -euo pipefail
APP=app.selects.mobile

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
adb logcat -c
adb shell am instrument -w -e class "$APP.OldAndroidTest#copiesKeepTheDatesOfTheirOriginals,$APP.OldAndroidTest#aRestoredOriginalIsListedWithItsCopy" "$APP.test/androidx.test.runner.AndroidJUnitRunner" | tee dates.txt
adb logcat -d -s SelectsDates
grep -q "^OK (" dates.txt
