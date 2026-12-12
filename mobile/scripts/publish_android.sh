#!/usr/bin/env sh
# Publish the built release APK so every installed Selects offers it as an update.
# Run from mobile/ after raising versionCode and versionName:
#   ./gradlew -Pphones assembleRelease && scripts/publish_android.sh "What is new"
#
# The files live on one GitHub release, tag "android", whose links never change. It stays a
# prerelease and never "latest": the desktop app and the website read releases/latest. Phones that
# have the app look for updates there. A copy also goes on the latest release, as
# selects-android.apk, for people who come to the repository's page.
set -eu
REPO="bihanikeshav/selects"
TAG="android"
APK="app/build/outputs/apk/release/app-release.apk"
META="app/build/outputs/apk/release/output-metadata.json"
NOTES="${1:?Say what is new, in one short line}"
OUT="app/build/publish"
rm -rf "$OUT" && mkdir -p "$OUT"
cp "$APK" "$OUT/selects.apk"
python -I - "$META" "$OUT" "$REPO" "$TAG" "$NOTES" <<'PY'
import hashlib, json, sys, zipfile
from pathlib import Path
meta, out, repo, tag, notes = sys.argv[1], Path(sys.argv[2]), *sys.argv[3:]
build = json.loads(Path(meta).read_text())["elements"][0]
apk = out / "selects.apk"
if any(n.startswith("lib/x86") for n in zipfile.ZipFile(apk).namelist()):
    sys.exit("This build carries files only emulators need. Build it with: ./gradlew -Pphones assembleRelease")
# Each build keeps its own file name, so a phone part way through a download is never given another build.
name = f"selects-{build['versionName']}-{build['versionCode']}.apk"
latest = {
    "versionCode": build["versionCode"],
    "versionName": build["versionName"],
    "url": f"https://github.com/{repo}/releases/download/{tag}/{name}",
    "bytes": apk.stat().st_size,
    "sha256": hashlib.sha256(apk.read_bytes()).hexdigest(),
    "notes": notes,
}
(out / name).write_bytes(apk.read_bytes())
(out / "latest.json").write_text(json.dumps(latest, indent=2), encoding="utf-8")
print(json.dumps(latest, indent=2))
PY
gh release view "$TAG" -R "$REPO" >/dev/null 2>&1 ||
  gh release create "$TAG" -R "$REPO" --prerelease --latest=false --title "Selects for Android" \
    --notes "The Android app. Download selects.apk, open it on the phone and allow the install. After that the app offers its own updates."
# The APKs first, latest.json last: a phone must never be told about a file that is not there yet.
gh release upload "$TAG" -R "$REPO" --clobber "$OUT"/selects-*.apk
gh release upload "$TAG" -R "$REPO" --clobber "$OUT/selects.apk"
gh release upload "$TAG" -R "$REPO" --clobber "$OUT/latest.json"
LATEST="$(gh api "repos/$REPO/releases/latest" --jq .tag_name)"
cp "$OUT/selects.apk" "$OUT/selects-android.apk"
gh release upload "$LATEST" -R "$REPO" --clobber "$OUT/selects-android.apk"
echo "Published, and added to $LATEST"
