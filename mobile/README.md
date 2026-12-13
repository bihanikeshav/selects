# Selects for Android

Sorts trip photos on the phone, with no computer, account or upload. Android 9 or newer; moving
things to the trash needs Android 11. [Download it](https://selects.best/android/), or see the
[main README](../README.md#selects-for-android) for what it does.

This folder holds the app (`app/`), the recipe for its models (`models/`), and the release scripts
(`scripts/`). [DESIGN.md](DESIGN.md) and [PRODUCT.md](PRODUCT.md) describe how it should look and behave.

## How it works

- **Photos stay where they are.** The app keeps a list of them (addresses, dates, places, what was
  found in them) in its own database. Reading is done in the background and picks up where it stopped.
- **Trips** come from dates and places: days away from where the owner usually is. Place names come
  from a GeoNames list inside the app, so this works offline. See [third-party notices](THIRD_PARTY_NOTICES.md).
- **Clean up** ticks nothing by itself except exact copies, where one always stays. Photos that were
  kept, liked, or are in a trip's Best are never suggested. Videos are never suggested either: the
  app cannot judge them. The exception is a Google Photos batch, where a video can leave unless it is kept.
- **Clearing** moves things to Android's trash, after Android's own question. The app checks what
  really moved and only counts that. Recently cleared lists what Selects itself put there.
- **Smaller copies** are read back and checked when made. Their originals stay until the owner clears them.
- **Totals** count what clearing freed, less the copy that stays. Restoring takes it off again.

## Online

The app goes online to check for a new version, and to download models and, on phones with a
Qualcomm AI chip, the files that chip needs. It works without the models, but then has no
search, people or learned taste. No photo, video or face is ever sent anywhere by the app.

## Build

Open this folder in Android Studio, or install Android SDK 36 and JDK 17 or 21 and set
`ANDROID_HOME` (or `sdk.dir` in an untracked `local.properties`).

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug
```

The APK lands in `app/build/outputs/apk/debug/`. Pictures of the screens are drawn by
`ScreenshotTest`, which needs a folder of sample photos in `SELECTS_SHOTS` and is skipped without one.

## Publishing an update

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Build with `./gradlew -Pphones :app:assembleRelease`.
3. Run `sh scripts/publish_android.sh "What is new"`.

The script uploads the APK and `latest.json` to the GitHub release tagged `android`, which installed
apps check at most twice a day. That release stays a prerelease so the desktop app's own "latest"
is not affected. After a change of the `qnn-runtime` version, run `python scripts/chip_files.py`
on its AAR and upload the results to the same release first; the script refuses to publish otherwise.

Every build has to be signed with the same key, or phones refuse the update. Release builds use
`~/.android/debug.keystore` on the computer that makes them: keep a copy of it.
