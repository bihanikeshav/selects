"""Tests for selects.ml.model_assets and the /api/models/* routes.

Never hits the network: HF/insightface presence checks are monkeypatched and
the url downloader is exercised against a fake ``requests.get``.
"""
from __future__ import annotations

import hashlib
from pathlib import Path
import threading

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from selects.ml import model_assets
from selects.server.models_routes import register_model_routes


# --------------------------------------------------------------------------- #
# Fake HTTP plumbing (no network)                                             #
# --------------------------------------------------------------------------- #

class _FakeResp:
    def __init__(self, data: bytes):
        self._data = data

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def raise_for_status(self):
        return None

    def iter_content(self, chunk_size=1 << 20):
        for i in range(0, len(self._data), chunk_size):
            yield self._data[i : i + chunk_size]


def _serve(monkeypatch, data: bytes):
    """Monkeypatch requests.get (inside model_assets) to serve *data*."""
    import requests

    def fake_get(url, stream=False, timeout=None):
        return _FakeResp(data)

    monkeypatch.setattr(requests, "get", fake_get)


# --------------------------------------------------------------------------- #
# Manifest                                                                     #
# --------------------------------------------------------------------------- #

def test_manifest_well_formed():
    ids = set()
    for a in model_assets.MANIFEST:
        for key in ("id", "name", "kind", "ref", "approx_size_mb", "required_for", "sha256"):
            assert key in a, f"asset {a.get('id')} missing {key}"
        assert a["kind"] in {"hf", "url", "insightface", "onnx"}
        assert isinstance(a["approx_size_mb"], int) and a["approx_size_mb"] >= 0
        assert isinstance(a["required_for"], str) and a["required_for"]
        assert a["id"] not in ids, f"duplicate id {a['id']}"
        ids.add(a["id"])
        if a["kind"] == "url":
            assert "filename" in a and a["filename"]
        elif a["kind"] in {"onnx", "hf"}:
            # Pinned to a commit, and every listed file has a digest.
            assert len(a["revision"]) == 40
            int(a["revision"], 16)
            assert all(len(d) == 64 for d in a["sha256"].values())
            for rel in a.get("files") or ():
                assert rel in a["sha256"], f"{a['id']}: no digest for {rel}"
        else:
            # buffalo_l: GitHub publishes no digest for the zip.
            assert a["sha256"] is None

    refs = {a["ref"] for a in model_assets.MANIFEST}
    assert "onnx-community/siglip2-so400m-patch16-384-ONNX" in refs
    assert "bihanikeshav/selects-onnx" in refs
    assert "86Cao/IQA-ONNX-Models" in refs
    assert "Systran/faster-whisper-small" in refs
    ids_present = {a["id"] for a in model_assets.MANIFEST}
    assert ids_present == {"siglip2", "ram_plus", "hyperiqa", "buffalo_l", "whisper_small"}


# --------------------------------------------------------------------------- #
# Hardened downloader                                                          #
# --------------------------------------------------------------------------- #

def test_download_atomic_success(tmp_path, monkeypatch):
    data = b"weight-bytes" * 1000
    _serve(monkeypatch, data)
    target = tmp_path / "sub" / "model.pth"

    out = model_assets.download_file("http://example/model.pth", target)

    assert out == target
    assert target.read_bytes() == data
    # No leftover temp file, and the parent dir was created.
    assert not (tmp_path / "sub" / "model.pth.part").exists()


def test_download_sha256_match(tmp_path, monkeypatch):
    data = b"abc123" * 10
    _serve(monkeypatch, data)
    digest = hashlib.sha256(data).hexdigest()
    target = tmp_path / "model.pth"

    model_assets.download_file("http://example/model.pth", target, sha256=digest)
    assert target.read_bytes() == data


def test_download_sha256_mismatch(tmp_path, monkeypatch):
    data = b"real-bytes"
    _serve(monkeypatch, data)
    target = tmp_path / "model.pth"

    with pytest.raises(ValueError, match="sha256 mismatch"):
        model_assets.download_file(
            "http://example/model.pth", target, sha256="deadbeef" * 8
        )

    # Nothing written to the real path, no leftover temp file.
    assert not target.exists()
    assert not (tmp_path / "model.pth.part").exists()


def test_download_timeout_propagates(tmp_path, monkeypatch):
    import requests

    def fake_get(url, stream=False, timeout=None):
        raise requests.exceptions.Timeout("connect timed out")

    monkeypatch.setattr(requests, "get", fake_get)
    target = tmp_path / "model.pth"

    with pytest.raises(requests.exceptions.Timeout):
        model_assets.download_file("http://example/model.pth", target)

    assert not target.exists()
    assert not (tmp_path / "model.pth.part").exists()


# --------------------------------------------------------------------------- #
# Presence / status                                                           #
# --------------------------------------------------------------------------- #

def test_asset_present_url(tmp_path):
    asset = {
        "id": "fake",
        "name": "Fake",
        "kind": "url",
        "ref": "http://example/fake.pth",
        "filename": "fake.pth",
        "approx_size_mb": 1,
        "required_for": "testing",
        "sha256": None,
    }
    assert model_assets.asset_present(asset, base_models_dir=tmp_path) is False

    (tmp_path / "fake.pth").write_bytes(b"x" * 100)
    assert model_assets.asset_present(asset, base_models_dir=tmp_path) is True


def test_asset_present_url_sha256(tmp_path):
    data = b"hello world"
    (tmp_path / "fake.pth").write_bytes(data)
    good = {
        "id": "fake", "name": "Fake", "kind": "url", "ref": "http://x/fake.pth",
        "filename": "fake.pth", "approx_size_mb": 1, "required_for": "t",
        "sha256": hashlib.sha256(data).hexdigest(),
    }
    assert model_assets.asset_present(good, base_models_dir=tmp_path) is True

    bad = dict(good, sha256="00" * 32)
    assert model_assets.asset_present(bad, base_models_dir=tmp_path) is False


def test_status_shape(tmp_path, monkeypatch):
    # Force every asset "missing": no hf cache, no insightface, empty onnx dirs.
    monkeypatch.setattr(model_assets, "_hf_repo_cached", lambda repo_id: False)
    monkeypatch.setattr("selects.ml.video_speech.whisper_files_present", lambda: False)

    st = model_assets.status(base_models_dir=tmp_path)
    assert {"models", "total_missing_mb", "cache_root", "runtime"} <= set(st)
    assert st["cache_root"] == str(tmp_path)
    assert "device" in st["runtime"]
    assert len(st["models"]) == len(model_assets.MANIFEST)
    for m in st["models"]:
        assert {
            "id", "name", "kind", "ref", "present", "approx_size_mb",
            "required_for", "cache_path",
        } <= set(m)
        assert m["present"] is False
    expected = sum(int(a["approx_size_mb"]) for a in model_assets.MANIFEST)
    assert st["total_missing_mb"] == expected


def test_download_all_only_missing(monkeypatch):
    # First asset present, rest missing -> download_all touches only the rest.
    present_id = model_assets.MANIFEST[0]["id"]
    monkeypatch.setattr(
        model_assets, "asset_present",
        lambda a, base_models_dir=None: a["id"] == present_id,
    )
    downloaded: list[str] = []
    monkeypatch.setattr(
        model_assets, "_download_asset",
        lambda asset, base: downloaded.append(asset["id"]),
    )
    msgs: list[dict] = []

    total = model_assets.download_all(publish=msgs.append)

    assert total == len(model_assets.MANIFEST) - 1
    assert present_id not in downloaded
    assert len(downloaded) == total
    # Progress is published per asset in the models stage.
    assert all(m["stage"] == "models" for m in msgs)
    assert msgs[-1]["current"] == total and msgs[-1]["total"] == total


# --------------------------------------------------------------------------- #
# Routes                                                                       #
# --------------------------------------------------------------------------- #

def _app_with_routes(publish):
    app = FastAPI()
    register_model_routes(app, publish)
    return app


def test_route_status(monkeypatch):
    monkeypatch.setattr(
        model_assets, "status",
        lambda: {"models": [{"id": "siglip"}], "total_missing_mb": 42},
    )
    client = TestClient(_app_with_routes(lambda msg: None))

    r = client.get("/api/models/status")
    assert r.status_code == 200
    body = r.json()
    assert body["total_missing_mb"] == 42
    assert body["downloading"] is False
    assert body["models"] == [{"id": "siglip"}]


def test_standard_cache_layout(tmp_path):
    buffalo = next(a for a in model_assets.MANIFEST if a["id"] == "buffalo_l")
    whisper = next(a for a in model_assets.MANIFEST if a["id"] == "whisper_small")
    siglip = next(a for a in model_assets.MANIFEST if a["id"] == "siglip2")
    root = model_assets.status(base_models_dir=tmp_path)["cache_root"]
    assert model_assets.asset_cache_path(siglip, tmp_path) == str(tmp_path / "siglip2")
    assert model_assets.asset_cache_path(whisper, tmp_path) == str(tmp_path / "whisper-small")
    assert model_assets.asset_cache_path(buffalo, tmp_path) == str(tmp_path / "buffalo_l")
    assert root == str(tmp_path)


def test_runtime_info_does_not_require_cuda():
    from selects.ml.onnx_rt import runtime_info

    info = runtime_info()
    assert info["cuda_required"] is False
    assert "CPUExecutionProvider" in info["installed_providers"] or "CPUExecutionProvider" in info["selected"]
    assert info["device"]


def test_download_one_unknown_raises():
    with pytest.raises(KeyError):
        model_assets.download_one("not-a-real-model")


def test_download_one_calls_asset(monkeypatch):
    seen: list[str] = []
    monkeypatch.setattr(
        model_assets, "_download_asset",
        lambda asset, base: seen.append(asset["id"]),
    )
    monkeypatch.setattr(model_assets, "asset_present", lambda a, base_models_dir=None: True)
    out = model_assets.download_one("whisper_small")
    assert seen == ["whisper_small"]
    assert out == {"id": "whisper_small", "present": True}


def test_route_download_one(monkeypatch):
    seen: list[str] = []
    monkeypatch.setattr(
        model_assets, "download_one",
        lambda asset_id, publish=None, base_models_dir=None: seen.append(asset_id) or {"id": asset_id, "present": True},
    )
    client = TestClient(_app_with_routes(lambda msg: None))
    r = client.post("/api/models/download/buffalo_l")
    assert r.status_code == 200
    assert r.json() == {"started": True, "id": "buffalo_l"}
    r404 = client.post("/api/models/download/nope")
    assert r404.status_code == 404


def test_route_download_and_conflict(monkeypatch):
    msgs: list[dict] = []
    gate = threading.Event()
    started = threading.Event()

    def fake_download_all(publish, only_missing=True, base_models_dir=None):
        started.set()
        gate.wait(timeout=5)
        return 3

    monkeypatch.setattr(model_assets, "download_all", fake_download_all)
    client = TestClient(_app_with_routes(msgs.append))

    # First request starts the worker and returns immediately.
    r1 = client.post("/api/models/download")
    assert r1.status_code == 200
    assert r1.json() == {"started": True}

    assert started.wait(timeout=5)
    # While in-flight, a second request is a 409.
    r2 = client.post("/api/models/download")
    assert r2.status_code == 409

    # Let the worker finish and confirm it publishes a final "done".
    gate.set()
    for _ in range(500):
        if msgs and msgs[-1].get("message") == "done":
            break
        threading.Event().wait(0.01)
    assert msgs[-1] == {
        "stage": "models", "current": 3, "total": 3, "message": "done", "final": "done",
    }

    # Guard cleared -> a fresh download is accepted again.
    monkeypatch.setattr(
        model_assets, "download_all",
        lambda publish, only_missing=True, base_models_dir=None: 0,
    )
    r3 = client.post("/api/models/download")
    assert r3.status_code == 200


def test_pinned_download_uses_revision_and_rejects_a_bad_file(tmp_path, monkeypatch):
    import sys
    import types

    calls: list[dict] = []

    def fake_download(repo, rel, local_dir, revision=None):
        calls.append({"rel": rel, "revision": revision})
        path = Path(local_dir) / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"not the real model")
        return str(path)

    monkeypatch.setitem(
        sys.modules, "huggingface_hub",
        types.SimpleNamespace(hf_hub_download=fake_download),
    )
    with pytest.raises(ValueError, match="did not match its checksum"):
        model_assets.download_one("hyperiqa", base_models_dir=tmp_path)
    assert calls and all(c["revision"] == model_assets.asset_revision("hyperiqa") for c in calls)
    # The bad file is gone, so the asset reads as missing and is fetched again.
    assert not model_assets.asset_present(
        next(a for a in model_assets.MANIFEST if a["id"] == "hyperiqa"), tmp_path
    )


def test_pinned_download_accepts_matching_files(tmp_path, monkeypatch):
    import sys
    import types

    asset = next(a for a in model_assets.MANIFEST if a["id"] == "hyperiqa")
    payload = {rel: f"bytes for {rel}".encode() for rel in asset["files"]}
    monkeypatch.setitem(asset, "sha256", {
        rel: hashlib.sha256(data).hexdigest() for rel, data in payload.items()
    })

    def fake_download(repo, rel, local_dir, revision=None):
        path = Path(local_dir) / rel
        path.write_bytes(payload[rel])
        return str(path)

    monkeypatch.setitem(
        sys.modules, "huggingface_hub",
        types.SimpleNamespace(hf_hub_download=fake_download),
    )
    assert model_assets.download_one("hyperiqa", base_models_dir=tmp_path)["present"]


def test_files_stay_out_of_the_model_folder_until_checked(tmp_path, monkeypatch):
    """If the app stops after the files arrive but before the check, the
    loaders never see them: the asset still reads as missing."""
    import sys
    import types

    asset = next(a for a in model_assets.MANIFEST if a["id"] == "hyperiqa")

    def fake_download(repo, rel, local_dir, revision=None):
        Path(local_dir, rel).write_bytes(b"unchecked")
        return str(Path(local_dir, rel))

    monkeypatch.setitem(
        sys.modules, "huggingface_hub",
        types.SimpleNamespace(hf_hub_download=fake_download),
    )

    def stop(*_a):
        raise KeyboardInterrupt

    monkeypatch.setattr(model_assets, "verify_files", stop)
    with pytest.raises(KeyboardInterrupt):
        model_assets.download_one("hyperiqa", base_models_dir=tmp_path)
    dest = model_assets.asset_dir("hyperiqa", tmp_path)
    assert not any((dest / rel).exists() for rel in asset["files"])
    assert not model_assets.asset_present(asset, tmp_path)


def test_missing_whisper_sidecar_is_downloaded_again(tmp_path, monkeypatch):
    """A tokenizer removed by the checksum check makes Whisper incomplete,
    and the next try fetches only that file."""
    import sys
    import types

    from selects.ml import video_speech

    folder = tmp_path / "whisper"
    folder.mkdir()
    monkeypatch.setattr(video_speech, "whisper_cache_dir", lambda: folder)
    for rel in ("model.bin", "config.json", "vocabulary.txt"):
        (folder / rel).write_bytes(b"x")
    assert not video_speech.whisper_files_present()

    asked: list[list[str]] = []

    def fake_snapshot(repo, revision=None, local_dir=None, allow_patterns=None):
        asked.append(list(allow_patterns))
        for rel in allow_patterns:
            Path(local_dir, rel).write_bytes(b"tok")

    monkeypatch.setitem(
        sys.modules, "huggingface_hub",
        types.SimpleNamespace(snapshot_download=fake_snapshot),
    )
    monkeypatch.setattr(model_assets, "verify_files", lambda *_a: None)
    assert video_speech._ensure_whisper_files()
    assert asked == [["tokenizer.json"]]
    assert (folder / "tokenizer.json").read_bytes() == b"tok"
    assert not (tmp_path / ".whisper.download").exists()
