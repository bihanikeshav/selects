#!/usr/bin/env sh
# Copy the debug app's database from a connected phone and print the album suggestions
# it would make, without touching the phone's screen. Run from mobile/.
# Output: app/build/grouping-report.tsv (name, photos, located, automatic, reason).
set -eu
ADB="${ADB:-adb}"
# Relative paths work for both Git Bash and native Windows tools. Tests run from app/.
OUT="app/build/device-db"
export MSYS_NO_PATHCONV=1
for attempt in 1 2 3 4 5; do
  rm -rf "$OUT" && mkdir -p "$OUT"
  # One on-device command copies the database and its write-ahead log together, so a
  # background scan is unlikely to write between them. The integrity check catches it if so.
  "$ADB" shell "run-as app.selects.mobile sh -c 'rm -rf cache/snap; mkdir cache/snap; cp databases/selects.db* cache/snap/'"
  for f in selects.db selects.db-wal selects.db-shm; do
    "$ADB" exec-out run-as app.selects.mobile cat "cache/snap/$f" > "$OUT/$f" 2>/dev/null || rm -f "$OUT/$f"
  done
  "$ADB" shell "run-as app.selects.mobile rm -rf cache/snap"
  if python -I -c "import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); sys.exit(c.execute('pragma quick_check').fetchone()[0] != 'ok')" "$OUT/selects.db"; then
    break
  fi
  echo "Copy $attempt caught a write in progress; retrying" >&2
  [ "$attempt" = 5 ] && { echo "Could not get a consistent copy; pause the scan and retry" >&2; exit 1; }
done
SELECTS_DB="build/device-db/selects.db" SELECTS_REPORT="build/grouping-report.tsv" \
  ./gradlew --console=plain -q testDebugUnitTest --tests '*GroupingReport*' --rerun -i \
  | grep -E "GroupingReport:" || true
