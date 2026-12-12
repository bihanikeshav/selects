"""Pack simplified Natural Earth outlines (public domain) into assets/map.bin for the trip map.

Sources: ne_10m_admin_0_countries_ind (India's official boundaries) and
ne_10m_admin_1_states_provinces, from https://www.naturalearthdata.com. Simplify first, with
shared borders kept aligned:

  npx mapshaper ne_10m_admin_0_countries_ind.shp -simplify 12% keep-shapes \
    -filter-islands min-area=30km2 -filter-fields ISO_A2_EH,NAME -o fine0.json format=geojson precision=0.001
  (same with -simplify 2% and min-area=400km2 -> coarse0.json)
  npx mapshaper ne_10m_admin_1_states_provinces.shp -simplify 8% keep-shapes \
    -filter-islands min-area=50km2 -filter-fields iso_a2,name -o fine1.json format=geojson precision=0.001

Usage: python -I scripts/build_map.py <folder with the three files> app/src/main/assets/map.bin

Format (gzip): per layer (coarse countries, fine countries, states): varint shape count; per shape:
utf8 code, utf8 name (varint length each), varint ring count; per ring: varint point count, then
zigzag varint deltas of lon and lat in thousandths of a degree.
"""

import gzip
import json
import sys
from pathlib import Path


def varint(out: bytearray, n: int) -> None:
    while n > 127:
        out.append(n & 127 | 128)
        n >>= 7
    out.append(n)


def text(out: bytearray, s: str) -> None:
    b = s.encode()
    varint(out, len(b))
    out += b


def layer(out: bytearray, path: Path, code: str, name: str) -> int:
    shapes = []
    for f in json.loads(path.read_text(encoding="utf-8"))["features"]:
        g = f["geometry"]
        if not g:
            continue
        polygons = [g["coordinates"]] if g["type"] == "Polygon" else g["coordinates"]
        rings = []
        for ring in (r for p in polygons for r in p):
            points = []
            for lon, lat in ring:
                q = (round(lon * 1000), round(lat * 1000))
                if not points or points[-1] != q:
                    points.append(q)
            if len(points) >= 4:
                rings.append(points)
        if rings:
            shapes.append((f["properties"].get(code) or "", f["properties"].get(name) or "", rings))
    varint(out, len(shapes))
    total = 0
    for c, n, rings in shapes:
        text(out, c)
        text(out, n)
        varint(out, len(rings))
        for points in rings:
            varint(out, len(points))
            total += len(points)
            x = y = 0
            for a, b in points:
                for d in (a - x, b - y):
                    varint(out, d * 2 if d >= 0 else -d * 2 - 1)
                x, y = a, b
    return total


if __name__ == "__main__":
    folder, target = Path(sys.argv[1]), Path(sys.argv[2])
    out = bytearray()
    counts = [
        layer(out, folder / "coarse0.json", "ISO_A2_EH", "NAME"),
        layer(out, folder / "fine0.json", "ISO_A2_EH", "NAME"),
        layer(out, folder / "fine1.json", "iso_a2", "name"),
    ]
    target.write_bytes(gzip.compress(bytes(out), 9, mtime=0))
    print("points", counts, "bytes", target.stat().st_size)
