"""First-class model-weights management for selects.

Every ML stage in selects silently downloads several GB of weights on first
use. This module makes those downloads explicit and inspectable:

* ``MANIFEST`` enumerates every model asset the app can fetch, its rough size
  and what feature needs it.
* ``asset_present`` / ``status`` report what is already on disk.
* ``download_all`` fetches everything that is missing, publishing progress in
  the same ``{"stage", "current", "total", "message"}`` shape used by the rest
  of the pipeline.
* ``download_file`` is a hardened HTTP downloader (connect timeout, ``.part``
  temp file + atomic rename, optional sha256 verification) shared with the
  three enhancement modules that used to call ``urllib.request.urlretrieve``
  with no timeout and no checksum.

Kinds of asset:

* ``"hf"``          — a HuggingFace repo, fetched via ``snapshot_download``.
* ``"url"``         — a single weight file downloaded over HTTP.
* ``"insightface"`` — the insightface ``buffalo_l`` model pack.

HuggingFace assets are pinned: ``revision`` is a commit sha, so a changed
repo cannot change what the app downloads. ``sha256`` is a ``{file: digest}``
map for them (the LFS sha256 from the HF API for large files, a local hash for
small ones); each file is checked after download and removed on a mismatch.
For ``kind="url"`` it is a single digest. The insightface ``buffalo_l`` zip has
no published digest (288 MB GitHub release asset), so it is not checked.
"""
from __future__ import annotations

import hashlib
import logging
import os
import shutil
from pathlib import Path
from typing import Callable, Optional

log = logging.getLogger(__name__)

# --------------------------------------------------------------------------- #
# Manifest                                                                     #
# --------------------------------------------------------------------------- #

# ``ref`` is the HF repo id (kind="onnx"/"hf"), a zip URL (kind="insightface"),
# or a single file URL (kind="url"). kind="onnx" lists the files to pull from
# *ref* into asset_dir(id). Sizes are approximate download footprints in MB.
MANIFEST: list[dict] = [
    {
        "id": "siglip2",
        "name": "SigLIP 2 SO400M (search, tags, prompt IQA)",
        "kind": "onnx",
        "ref": "onnx-community/siglip2-so400m-patch16-384-ONNX",
        "files": (
            "onnx/vision_model_fp16.onnx",
            "onnx/text_model_fp16.onnx",
            "tokenizer.model",
        ),
        "approx_size_mb": 2300,
        "required_for": "photo search, zero-shot tags, CLIP-style IQA",
        "revision": "29f74e673c298fd07482d8e20138179282001eb7",
        "sha256": {
            "onnx/vision_model_fp16.onnx": "7a8059233d8076973f8f754b8bf588674baa3ac4982bd605bd1f25986e85096a",
            "onnx/text_model_fp16.onnx": "6aed8a7f6fbfbbc1464e57ac7dc3582557bd9da8d7abe761163e2eaf7ad66994",
            "tokenizer.model": "61a7b147390c64585d6c3543dd6fc636906c9af3865a5548f27f31aee1d4c8e2",
        },
    },
    {
        "id": "ram_plus",
        "name": "RAM++ open-vocabulary tags",
        "kind": "onnx",
        "ref": "bihanikeshav/selects-onnx",
        "files": (
            "ram_plus.onnx",
            "ram_plus.onnx.data",
            "ram_tags.json",
            "ram_meta.npz",
        ),
        "approx_size_mb": 1600,
        "required_for": "open-vocabulary object tags",
        "revision": "658de7d93d582a30a919dbbda4d75a677a050991",
        "sha256": {
            "ram_plus.onnx": "128f20c2596d56bd0ab5652f6fdfbe98cfed1d24558b494647269bbc15564231",
            "ram_plus.onnx.data": "8388049149a5667f7df47ce0d4a9eb4b898c8d0aa6a10e233c50b967ac842211",
            "ram_tags.json": "1acea450ede9579066c91ee7309af9cda653c0e4a151a10ec926f1f60f152259",
            "ram_meta.npz": "b14a4ffea8d93dafeb7049b349c21c36165cf4ce0f736366ec9c10325e5a141e",
        },
    },
    {
        "id": "hyperiqa",
        "name": "HyperIQA (in-the-wild photo quality)",
        "kind": "onnx",
        "ref": "86Cao/IQA-ONNX-Models",
        "files": (
            "hyperiqa_model.onnx",
            "hyperiqa_model.onnx.data",
        ),
        "approx_size_mb": 105,
        "required_for": "aesthetic ranking (KonIQ-10k, not AVA art scores)",
        "revision": "2e32ab1ad40c592da9d199f4c7fb8a2383bbae94",
        "sha256": {
            "hyperiqa_model.onnx": "b1f4f3ab88c6155bd353541cb759386e8f62a1852347bc3586840249f3d78d3d",
            "hyperiqa_model.onnx.data": "87cf3a379c456a245e5dcee75a9e76c374b6690e68d12d25cb85c3029ac96fbb",
        },
    },
    {
        "id": "buffalo_l",
        "name": "InsightFace buffalo_l (face detection + recognition)",
        "kind": "insightface",
        "ref": "https://github.com/deepinsight/insightface/releases/download/v0.7/buffalo_l.zip",
        "approx_size_mb": 330,
        "required_for": "face recognition and video highlight faces",
        "sha256": None,
    },
    {
        "id": "whisper_small",
        "name": "faster-whisper small (word-timed transcript)",
        "kind": "hf",
        "ref": "Systran/faster-whisper-small",
        "approx_size_mb": 490,
        "required_for": "video transcript, silence and filler selects",
        "revision": "536b0662742c02347bc0e980a01041f333bce120",
        "sha256": {
            "model.bin": "3e305921506d8872816023e4c273e75d2419fb89b24da97b4fe7bce14170d671",
            "config.json": "b55496ac7940a7ae47d2c01eab40edfd8701feec1229d9cce3b40014383fb828",
            "tokenizer.json": "fb7b63191e9bb045082c79fd742a3106a12c99513ab30df4a0d47fa6cb6fd0ab",
            "vocabulary.txt": "34ce3fe1c5041027b3f8d42912270993f986dbc4bb34cf27f951e34a1e453913",
        },
    },
]


# --------------------------------------------------------------------------- #
# Paths                                                                        #
# --------------------------------------------------------------------------- #

# Every pack lives under models_dir() / <folder>. InsightFace's FaceAnalysis
# API is {root}/models/{name}, so buffalo_l is models_dir()/buffalo_l with
# root = models_dir().parent (the default models_dir is named "models").
_ASSET_FOLDERS = {
    "siglip2": "siglip2",
    "ram_plus": "ram-plus",
    "hyperiqa": "hyperiqa",
    "whisper_small": "whisper-small",
    "whisper_small_onnx": "whisper-small",  # legacy id
    "buffalo_l": "buffalo_l",
}

_LEGACY_INSIGHTFACE = Path.home() / ".insightface" / "models" / "buffalo_l"


def models_dir() -> Path:
    """Canonical weights root. Override with ``SELECTS_MODELS_DIR``.

    Default: ``~/.cache/selects/models``. Packs are subdirectories:
    ``siglip2``, ``ram-plus``, ``hyperiqa``, ``whisper-small``, ``buffalo_l``.
    """
    env = os.environ.get("SELECTS_MODELS_DIR")
    if env:
        return Path(env)
    return Path.home() / ".cache" / "selects" / "models"


def asset_dir(asset_id: str, base_models_dir: Optional[Path] = None) -> Path:
    """Directory for one manifest asset under the canonical cache."""
    base = Path(base_models_dir) if base_models_dir is not None else models_dir()
    return base / _ASSET_FOLDERS.get(asset_id, asset_id)


def insightface_dir() -> Path:
    """Directory that contains the buffalo_l pack (canonical cache)."""
    return asset_dir("buffalo_l")


def insightface_root(base_models_dir: Optional[Path] = None) -> Path:
    """FaceAnalysis ``root`` so ``{root}/models/buffalo_l`` is ``asset_dir('buffalo_l')``."""
    base = Path(base_models_dir) if base_models_dir is not None else models_dir()
    return base.parent


def _url_target(asset: dict, base: Optional[Path]) -> Path:
    base = base if base is not None else models_dir()
    return base / asset["filename"]


# --------------------------------------------------------------------------- #
# Hardened downloader                                                          #
# --------------------------------------------------------------------------- #

def download_file(
    url: str,
    target: Path | str,
    sha256: Optional[str] = None,
    timeout: float = 30.0,
    chunk_size: int = 1 << 20,
) -> Path:
    """Download *url* to *target* safely.

    Hardened compared to ``urllib.request.urlretrieve``:

    * a connect/read timeout so a dead host can't hang the worker forever,
    * streamed to a ``<target>.part`` temp file then atomically renamed, so an
      interrupted download never leaves a truncated file at the real path,
    * optional sha256 verification — on mismatch the temp file is removed and a
      clear ``ValueError`` is raised (nothing is written to *target*).

    Returns the final path on success.
    """
    import requests

    target = Path(target)
    target.parent.mkdir(parents=True, exist_ok=True)
    part = target.with_name(target.name + ".part")

    hasher = hashlib.sha256()
    try:
        with requests.get(url, stream=True, timeout=timeout) as resp:
            resp.raise_for_status()
            with open(part, "wb") as fh:
                for chunk in resp.iter_content(chunk_size=chunk_size):
                    if chunk:
                        fh.write(chunk)
                        hasher.update(chunk)
    except Exception:
        # Never leave a partial temp file behind on a failed transfer.
        try:
            part.unlink()
        except FileNotFoundError:
            pass
        raise

    if sha256:
        actual = hasher.hexdigest()
        if actual.lower() != sha256.lower():
            try:
                part.unlink()
            except FileNotFoundError:
                pass
            raise ValueError(
                f"sha256 mismatch for {url}: expected {sha256}, got {actual}"
            )

    os.replace(part, target)  # atomic on same filesystem
    return target


# --------------------------------------------------------------------------- #
# Presence checks                                                              #
# --------------------------------------------------------------------------- #

def _hf_repo_cached(repo_id: str) -> bool:
    from huggingface_hub import snapshot_download

    try:
        snapshot_download(repo_id, local_files_only=True)
        return True
    except Exception:
        return False


def asset_cache_path(asset: dict, base_models_dir: Optional[Path] = None) -> str:
    """Directory or file where this asset lives on disk."""
    if asset["kind"] == "url":
        return str(_url_target(asset, base_models_dir))
    return str(asset_dir(asset["id"], base_models_dir))


def _onnx_files_present(asset: dict, base_models_dir: Optional[Path] = None) -> bool:
    folder = asset_dir(asset["id"], base_models_dir)
    files = asset.get("files") or ()
    if not files:
        return folder.is_dir() and any(folder.iterdir())
    return all(
        (folder / rel).is_file() and (folder / rel).stat().st_size > 0 for rel in files
    )


def asset_present(asset: dict, base_models_dir: Optional[Path] = None) -> bool:
    """Return True if *asset* is already available on disk."""
    kind = asset["kind"]
    if kind == "onnx":
        return _onnx_files_present(asset, base_models_dir)
    if kind == "hf":
        if asset.get("id") in {"whisper_small", "whisper_small_onnx"}:
            from selects.ml.video_speech import whisper_files_present

            return whisper_files_present()
        return _hf_repo_cached(asset["ref"])
    if kind == "insightface":
        pack = asset_dir("buffalo_l", base_models_dir)
        if pack.is_dir() and any(pack.iterdir()):
            return True
        # Existing installs that used InsightFace's default home.
        if base_models_dir is None and _LEGACY_INSIGHTFACE.is_dir():
            return True
        return False
    if kind == "url":
        target = _url_target(asset, base_models_dir)
        if not target.exists() or target.stat().st_size <= 0:
            return False
        sha = asset.get("sha256")
        if sha:
            h = hashlib.sha256()
            with open(target, "rb") as fh:
                for chunk in iter(lambda: fh.read(1 << 20), b""):
                    h.update(chunk)
            return h.hexdigest().lower() == sha.lower()
        return True
    raise ValueError(f"unknown asset kind: {kind!r}")


# --------------------------------------------------------------------------- #
# Status + downloads                                                           #
# --------------------------------------------------------------------------- #

def status(base_models_dir: Optional[Path] = None) -> dict:
    """Return the presence/size summary for every manifest asset."""
    models = []
    total_missing = 0
    for a in MANIFEST:
        present = asset_present(a, base_models_dir)
        if not present:
            total_missing += int(a["approx_size_mb"])
        models.append(
            {
                "id": a["id"],
                "name": a["name"],
                "kind": a["kind"],
                "ref": a["ref"],
                "present": present,
                "approx_size_mb": int(a["approx_size_mb"]),
                "required_for": a["required_for"],
                "cache_path": asset_cache_path(a, base_models_dir),
            }
        )
    runtime = {}
    try:
        from selects.ml.onnx_rt import runtime_info

        runtime = runtime_info()
    except Exception:
        runtime = {"device": "CPU", "cuda_required": False, "gpu_without_cuda": False}
    return {
        "models": models,
        "total_missing_mb": total_missing,
        "cache_root": str(base_models_dir or models_dir()),
        "runtime": runtime,
    }


def _file_sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def verify_files(asset_id: str, folder: Path) -> None:
    """Check downloaded files of a pinned asset against the manifest digests.

    A file that does not match is deleted (so the next try downloads it
    again) and ``ValueError`` is raised. Files without a digest, or not on
    disk (optional files), are skipped.
    """
    asset = next((item for item in MANIFEST if item["id"] == asset_id), None)
    digests = asset.get("sha256") if asset else None
    if not isinstance(digests, dict):
        return
    for rel, expected in digests.items():
        path = Path(folder) / rel
        if not path.is_file():
            continue
        actual = _file_sha256(path)
        if actual.lower() != expected.lower():
            path.unlink(missing_ok=True)
            raise ValueError(
                f"{asset['name']}: {rel} did not match its checksum and was removed. "
                "Try the download again."
            )


def asset_revision(asset_id: str) -> Optional[str]:
    """Pinned HF commit for *asset_id*, or None."""
    asset = next((item for item in MANIFEST if item["id"] == asset_id), None)
    return asset.get("revision") if asset else None


def install_verified(asset_id: str, dest: Path, fetch: Callable[[Path], None]) -> None:
    """Fetch files into a staging folder, check them, then move them into *dest*.

    *fetch* downloads into the folder it is given. Loaders only read *dest*,
    so a file is never used before its digest was checked, even if the app
    stops part way. A bad file is removed and ``ValueError`` is raised.
    """
    dest = Path(dest)
    staging = dest.parent / f".{dest.name}.download"
    staging.mkdir(parents=True, exist_ok=True)
    fetch(staging)
    verify_files(asset_id, staging)
    dest.mkdir(parents=True, exist_ok=True)
    for path in sorted(staging.rglob("*")):
        rel = path.relative_to(staging)
        if not path.is_file() or rel.parts[0] == ".cache":
            continue
        target = dest / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        os.replace(path, target)
    shutil.rmtree(staging, ignore_errors=True)


def _download_onnx_files(asset: dict, base_models_dir: Optional[Path]) -> None:
    from huggingface_hub import hf_hub_download

    dest = asset_dir(asset["id"], base_models_dir)
    missing = [
        rel for rel in asset.get("files") or ()
        if not ((dest / rel).is_file() and (dest / rel).stat().st_size > 0)
    ]

    def fetch(staging: Path) -> None:
        for rel in missing:
            hf_hub_download(
                asset["ref"], rel, local_dir=str(staging), revision=asset.get("revision")
            )

    install_verified(asset["id"], dest, fetch)


def _download_asset(asset: dict, base_models_dir: Optional[Path]) -> None:
    kind = asset["kind"]
    if kind == "onnx":
        _download_onnx_files(asset, base_models_dir)
    elif kind == "hf":
        if asset.get("id") in {"whisper_small", "whisper_small_onnx"}:
            from selects.ml.video_speech import _ensure_whisper_files

            _ensure_whisper_files()
        else:
            from huggingface_hub import snapshot_download

            snapshot_download(asset["ref"])
    elif kind == "url":
        download_file(
            asset["ref"],
            _url_target(asset, base_models_dir),
            sha256=asset.get("sha256"),
        )
    elif kind == "insightface":
        from insightface.utils import storage

        storage.ensure_available(
            "models",
            "buffalo_l",
            root=str(insightface_root(base_models_dir)),
        )
    else:
        raise ValueError(f"unknown asset kind: {kind!r}")


def download_one(
    asset_id: str,
    publish: Optional[Callable[[dict], None]] = None,
    base_models_dir: Optional[Path] = None,
) -> dict:
    """Download a single manifest asset by id. Raises ``KeyError`` if unknown."""
    asset = next((item for item in MANIFEST if item["id"] == asset_id), None)
    if asset is None:
        raise KeyError(asset_id)
    if publish is not None:
        publish({"stage": "models", "current": 1, "total": 1, "message": asset["name"]})
    log.info("downloading model asset %s (%s)", asset["id"], asset["name"])
    _download_asset(asset, base_models_dir)
    return {"id": asset_id, "present": asset_present(asset, base_models_dir)}


def download_all(
    publish: Optional[Callable[[dict], None]] = None,
    only_missing: bool = True,
    base_models_dir: Optional[Path] = None,
) -> int:
    """Download every (missing) manifest asset.

    *publish* receives ``{"stage": "models", "current": i, "total": n,
    "message": "<asset name>"}`` before each asset is fetched. Returns the
    number of assets that were (attempted to be) downloaded.
    """
    todo = [
        a
        for a in MANIFEST
        if not (only_missing and asset_present(a, base_models_dir))
    ]
    total = len(todo)
    for i, asset in enumerate(todo, start=1):
        if publish is not None:
            publish(
                {
                    "stage": "models",
                    "current": i,
                    "total": total,
                    "message": asset["name"],
                }
            )
        log.info("downloading model asset %s (%s)", asset["id"], asset["name"])
        _download_asset(asset, base_models_dir)
    return total
