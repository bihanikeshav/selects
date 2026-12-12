"""Serve on-device models to a phone over USB while testing.

Layout of --root (one folder per model):
    <root>/<model-id>/model.json   name, purpose, version, runtime ("onnx"/"tflite"), main, input
    <root>/<model-id>/<files>      everything in the folder is downloaded with the model

Builds <root>/models.json (sizes + SHA-256, cached in .sha256 files), runs
`adb reverse tcp:PORT tcp:PORT` so the phone reaches this server as 127.0.0.1, and serves
files with HTTP Range support so interrupted downloads resume.

    python scripts/serve_models.py --root path/to/model-host
"""

import argparse
import datetime
import hashlib
import http.server
import json
import os
import shutil
import subprocess
from pathlib import Path


def sha256(path: Path) -> str:
    cache = path.with_name(path.name + ".sha256")
    stamp = f"{path.stat().st_size}:{path.stat().st_mtime_ns}"
    if cache.is_file():
        saved = cache.read_text().split()
        if len(saved) == 2 and saved[1] == stamp:
            return saved[0]
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    cache.write_text(f"{digest.hexdigest()} {stamp}")
    return digest.hexdigest()


def build(root: Path) -> dict:
    models = []
    for folder in sorted(p for p in root.iterdir() if p.is_dir()):
        meta_path = folder / "model.json"
        if not meta_path.is_file():
            continue
        meta = json.loads(meta_path.read_text(encoding="utf-8"))
        files = [
            {
                "name": f.name,
                "url": f"{folder.name}/{f.name}",
                "sha256": sha256(f),
                "bytes": f.stat().st_size,
            }
            for f in sorted(folder.iterdir())
            if f.is_file() and f.name != "model.json" and not f.name.endswith(".sha256")
        ]
        models.append({"id": folder.name, **meta, "files": files})
        print(f"  {folder.name} v{meta['version']}: {sum(f['bytes'] for f in files) / 1e6:.0f} MB in {len(files)} files")
    catalog = {"updated": datetime.datetime.now().isoformat(timespec="seconds"), "models": models}
    (root / "models.json").write_text(json.dumps(catalog, indent=2), encoding="utf-8")
    return catalog


class RangeHandler(http.server.SimpleHTTPRequestHandler):
    """SimpleHTTPRequestHandler plus single-range requests, so downloads can resume."""

    def send_head(self):
        path = Path(self.translate_path(self.path))
        header = self.headers.get("Range")
        if not header or not path.is_file() or not header.startswith("bytes="):
            return super().send_head()
        size = path.stat().st_size
        start_text, _, end_text = header[6:].partition("-")
        start = int(start_text or 0)
        end = int(end_text) if end_text else size - 1
        if start >= size:
            self.send_error(416)
            return None
        f = path.open("rb")
        f.seek(start)
        self.send_response(206)
        self.send_header("Content-Type", self.guess_type(str(path)))
        self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("Content-Length", str(end - start + 1))
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()
        self._remaining = end - start + 1
        return f

    def copyfile(self, source, outputfile):
        remaining = getattr(self, "_remaining", None)
        if remaining is None:
            return super().copyfile(source, outputfile)
        while remaining > 0:
            chunk = source.read(min(1 << 20, remaining))
            if not chunk:
                break
            outputfile.write(chunk)
            remaining -= len(chunk)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--port", type=int, default=8765)
    # Prefer the Android SDK's adb. Another copy (e.g. scrcpy's) restarts the adb server with a
    # different version, which drops the phone's connection.
    sdk = Path(os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"))
    parser.add_argument("--adb", default=str(sdk) if sdk.is_file() else shutil.which("adb"))
    args = parser.parse_args()
    print("Models:")
    build(args.root)
    try:
        subprocess.run([args.adb, "reverse", f"tcp:{args.port}", f"tcp:{args.port}"], check=True)
        print(f"Phone reaches this server at http://127.0.0.1:{args.port}/models.json")
    except Exception as error:  # The server still works for a phone on the same network.
        print(f"adb reverse failed ({error}); connect the phone over USB and rerun")
    os.chdir(args.root)
    http.server.ThreadingHTTPServer(("127.0.0.1", args.port), RangeHandler).serve_forever()


if __name__ == "__main__":
    main()
