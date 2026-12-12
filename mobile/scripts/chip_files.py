"""Packs Qualcomm's AI chip libraries for phones to fetch, and writes their list into the app.

Run after changing the version of com.qualcomm.qti:qnn-runtime in app/build.gradle.kts, then upload
the files it makes to the "android" release before publishing the app:

    python scripts/chip_files.py <qnn-runtime.aar>
    gh release upload android -R bihanikeshav/selects app/build/chip/*

File names hold the version, so phones with an older app keep finding theirs.
"""
import gzip
import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path

MOBILE = Path(__file__).resolve().parent.parent
URL = "https://github.com/bihanikeshav/selects/releases/download/android/"
WANTED = re.compile(r"jni/arm64-v8a/(libQnnHtpPrepare|libQnnHtpV\d+(Skel|Stub))\.so$")

version = re.search(r"qnn-runtime:([\d.]+)", (MOBILE / "app/build.gradle.kts").read_text(encoding="utf-8")).group(1)
aar = Path(sys.argv[1])
if version not in aar.name:
    sys.exit(f"{aar.name} is not version {version}, which the app is built with")
out = MOBILE / "app/build/chip"
out.mkdir(parents=True, exist_ok=True)
files = []
with zipfile.ZipFile(aar) as z:
    for entry in sorted(z.namelist()):
        if not WANTED.match(entry):
            continue
        name = entry.rsplit("/", 1)[1]
        data = z.read(entry)
        packed = gzip.compress(data, 9, mtime=0)
        asset = f"qnn-{version}-{name}.gz"
        (out / asset).write_bytes(packed)
        files.append({"name": name, "url": URL + asset, "sha256": hashlib.sha256(packed).hexdigest(), "bytes": len(packed), "unpacked": len(data)})
listing = {"version": version, "files": files}
(MOBILE / "app/src/main/assets/chip-files.json").write_text(json.dumps(listing, indent=1) + "\n", encoding="utf-8", newline="\n")
print(f"{len(files)} files, {sum(f['bytes'] for f in files) / 1e6:.0f} MB in {out}")
