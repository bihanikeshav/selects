"""Build the bundled offline place index from GeoNames (CC BY 4.0).

Run from mobile: python scripts/build_places.py [--source /path/to/cities500.zip]
Only public gazetteer data is downloaded. No photo data is used.
"""

import argparse
import gzip
import hashlib
import io
from pathlib import Path
import urllib.request
import zipfile


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path)
    parser.add_argument("--admin-source", type=Path)
    args = parser.parse_args()
    data = (
        args.source.read_bytes()
        if args.source
        else urllib.request.urlopen(
            "https://download.geonames.org/export/dump/cities500.zip", timeout=120
        ).read()
    )
    admin_data = (args.admin_source.read_bytes() if args.admin_source else
        urllib.request.urlopen("https://download.geonames.org/export/dump/admin1CodesASCII.txt", timeout=60).read())
    admins = {row[0]: row[2] for row in
        (line.split("\t") for line in admin_data.decode("utf-8").splitlines())}
    rows = []
    for line in zipfile.ZipFile(io.BytesIO(data)).read("cities500.txt").decode("utf-8").splitlines():
        row = line.split("\t")
        # ID, ASCII place name, coordinates, country, population. Keep small towns too.
        region_key = row[8] + "." + row[10]
        rows.append([row[0], row[2] or row[1], row[4], row[5], row[8], row[14],
            region_key, admins.get(region_key, "")])
    rows.sort(key=lambda row: int(row[0]))
    raw = "\n".join("\t".join(row) for row in rows).encode("utf-8")
    output = Path(__file__).resolve().parents[1] / "app/src/main/assets/places.bin"
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(gzip.compress(raw, compresslevel=9, mtime=0))
    print(f"{len(rows):,} places; {output.stat().st_size:,} bytes")
    print("Source SHA256:", hashlib.sha256(data).hexdigest())
    print("Asset SHA256:", hashlib.sha256(output.read_bytes()).hexdigest())


if __name__ == "__main__":
    main()
