"""Tests for selects.video (frame sampling, dead-footage, highlights,
pipeline stage) and selects.server.video_routes."""
from __future__ import annotations

import json
import threading
import time
from pathlib import Path

import numpy as np
import pytest

from selects.config import get_folder_config
from selects.db import init_db, session_scope
from selects.db.models import Video
from selects.video import (
    FRAME_SAMPLES,
    VideoDecodeError,
    analyze_video,
    detect_highlights,
    extract_frames,
    frames_dir_for,
    run_video_stage,
)


# --------------------------------------------------------------------------- #
# Synthetic video helpers
# --------------------------------------------------------------------------- #

W, H, FPS = 128, 96, 15.0


@pytest.fixture(autouse=True)
def _skip_heavy_video_ml(monkeypatch):
    """Keep unit tests on classical signals; SigLIP/ffmpeg are optional extras."""
    monkeypatch.setattr("selects.video._measure_iqa", lambda images: [None] * len(images))
    monkeypatch.setattr("selects.video._audio_energy_by_second", lambda *a, **k: ({}, False))
    monkeypatch.setattr("selects.ml.video_cull.enrich_face_quality", lambda _img: 0.0)
    monkeypatch.setattr("selects.ml.video_speech.transcribe_video", lambda *_a, **_k: [])


def _write_video(path: Path, frames: list[np.ndarray], fps: float = FPS) -> None:
    import cv2

    fourcc = cv2.VideoWriter_fourcc(*"mp4v")
    writer = cv2.VideoWriter(str(path), fourcc, fps, (W, H))
    assert writer.isOpened(), "cv2.VideoWriter failed to open (mp4v)"
    try:
        for f in frames:
            writer.write(cv2.cvtColor(f, cv2.COLOR_RGB2BGR))
    finally:
        writer.release()


def _sharp_frame(seed: int) -> np.ndarray:
    """High-frequency noise: huge Laplacian variance, mid-gray exposure."""
    rng = np.random.default_rng(seed)
    return rng.integers(0, 256, size=(H, W, 3), dtype=np.uint8)


def _black_frame() -> np.ndarray:
    return np.zeros((H, W, 3), dtype=np.uint8)


@pytest.fixture()
def sharp_video(tmp_path: Path) -> Path:
    p = tmp_path / "sharp.mp4"
    _write_video(p, [_sharp_frame(i) for i in range(60)])
    return p


@pytest.fixture()
def black_video(tmp_path: Path) -> Path:
    p = tmp_path / "black.mp4"
    _write_video(p, [_black_frame() for _ in range(60)])
    return p


# --------------------------------------------------------------------------- #
# Frame extraction
# --------------------------------------------------------------------------- #


class TestExtractFrames:
    def test_extracts_n_evenly_spaced_frames(self, sharp_video: Path):
        info, frames = extract_frames(sharp_video, n=FRAME_SAMPLES)
        assert len(frames) == FRAME_SAMPLES
        assert info.width == W and info.height == H
        assert info.fps == pytest.approx(FPS, rel=0.01)
        assert info.duration_sec == pytest.approx(60 / FPS, rel=0.05)
        # timestamps strictly increasing and spanning the clip
        ts = [t for _, t, _ in frames]
        assert ts == sorted(ts)
        assert frames[0][0] == 0
        assert frames[-1][0] == 59
        # RGB uint8 arrays of the right shape
        assert frames[0][2].shape == (H, W, 3)
        assert frames[0][2].dtype == np.uint8

    def test_short_video_yields_fewer_frames(self, tmp_path: Path):
        p = tmp_path / "short.mp4"
        _write_video(p, [_sharp_frame(i) for i in range(5)])
        _, frames = extract_frames(p, n=FRAME_SAMPLES)
        assert 1 <= len(frames) <= 5

    def test_unopenable_file_raises(self, tmp_path: Path):
        p = tmp_path / "junk.mp4"
        p.write_bytes(b"\x00" * 200)
        with pytest.raises(VideoDecodeError):
            extract_frames(p)


# --------------------------------------------------------------------------- #
# Analysis: dead footage + highlights
# --------------------------------------------------------------------------- #


class TestAnalyzeVideo:
    def test_black_video_flagged_dead(self, black_video: Path):
        analysis, arrays = analyze_video(black_video)
        assert analysis.dead_footage is True
        assert analysis.highlights == []
        assert all(not f.good for f in analysis.frames)
        assert len(arrays) == len(analysis.frames)

    def test_sharp_video_not_dead_and_has_highlight(self, sharp_video: Path):
        analysis, _ = analyze_video(sharp_video)
        assert analysis.dead_footage is False
        assert analysis.dead_ratio < 0.7
        assert analysis.best_index is not None
        assert 0.0 <= analysis.frames[analysis.best_index].quality <= 1.0
        assert analysis.best_score >= 0.0

    def test_detect_highlights_runs(self):
        from selects.video import FrameScore

        def fs(i: int, good: bool) -> FrameScore:
            return FrameScore(
                index=i, frame_index=i, t_sec=float(i),
                blur=200.0 if good else 1.0,
                exposure=0.6 if good else 0.0,
                quality=0.8 if good else 0.1, good=good,
            )

        # good runs: [0..2], [5], [8..9] -> single-frame run dropped
        pattern = [True, True, True, False, False, True, False, False, True, True]
        segs = detect_highlights([fs(i, g) for i, g in enumerate(pattern)])
        assert segs == [
            {"start": 0.0, "end": 2.0, "frames": 3},
            {"start": 8.0, "end": 9.0, "frames": 2},
        ]


# --------------------------------------------------------------------------- #
# Pipeline stage
# --------------------------------------------------------------------------- #


def _ingest_video_row(cfg, path: Path, sha: str) -> int:
    Session = init_db(cfg.db_path)
    with session_scope(Session) as s:
        v = Video(path=str(path), sha256=sha, format="MP4")
        s.add(v)
        s.flush()
        return v.id


class TestRunVideoStage:
    def test_stage_populates_row_thumb_and_frames(self, tmp_path: Path, sharp_video: Path, monkeypatch):
        cfg = get_folder_config(tmp_path)
        sha = "a" * 64
        _ingest_video_row(cfg, sharp_video, sha)
        monkeypatch.setattr("selects.video._embed_best_frame", lambda img: b"\x01" * 8)

        progress: list[tuple[int, int, str]] = []
        n = run_video_stage(cfg, lambda i, t, name: progress.append((i, t, name)))
        assert n == 1
        assert progress and progress[-1][0] == progress[-1][1] == 1

        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            v = s.query(Video).one()
            assert v.processed_at is not None
            assert v.dead_footage is False
            assert v.fps == pytest.approx(FPS, rel=0.01)
            assert v.frame_count == 60
            assert v.duration_sec == pytest.approx(4.0, rel=0.05)
            assert v.best_frame_index is not None
            assert v.sharpness is not None and v.sharpness > 0
            assert v.siglip == b"\x01" * 8
            frames = json.loads(v.frames_json)
            assert len(frames) >= 1
            assert v.analysis_version == "video-cull-v2"
            assert v.dead_ratio is not None

        # best-frame thumb + preview written into the /api/thumb cache layout
        assert (cfg.thumbs_dir / f"{sha}.jpg").exists()
        assert (cfg.previews_dir / f"{sha}.jpg").exists()
        # filmstrip persisted
        strip = sorted(frames_dir_for(cfg, sha).glob("*.jpg"))
        assert len(strip) == len(frames)

    def test_stage_marks_black_video_dead(self, tmp_path: Path, black_video: Path):
        cfg = get_folder_config(tmp_path)
        _ingest_video_row(cfg, black_video, "b" * 64)
        assert run_video_stage(cfg, embed=False) == 1
        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            v = s.query(Video).one()
            assert v.dead_footage is True
            assert v.highlights_json == "[]"

    def test_stage_survives_undecodable_video(self, tmp_path: Path):
        cfg = get_folder_config(tmp_path)
        bad = tmp_path / "bad.mp4"
        bad.write_bytes(b"\x00" * 300)
        _ingest_video_row(cfg, bad, "c" * 64)
        assert run_video_stage(cfg, embed=False) == 1
        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            v = s.query(Video).one()
            # marked processed so the stage never loops on it
            assert v.processed_at is not None
            assert v.dead_footage is None
            assert json.loads(v.frames_json) == []

    def test_stage_idempotent(self, tmp_path: Path, black_video: Path):
        cfg = get_folder_config(tmp_path)
        _ingest_video_row(cfg, black_video, "d" * 64)
        assert run_video_stage(cfg, embed=False) == 1
        assert run_video_stage(cfg, embed=False) == 0

    def test_stage_persists_transcript_and_silence(self, tmp_path: Path, sharp_video: Path, monkeypatch):
        from selects.db.models import VideoSegment, VideoTranscriptSegment
        from selects.ml.video_speech import Word

        cfg = get_folder_config(tmp_path)
        sha = "e" * 64
        _ingest_video_row(cfg, sharp_video, sha)
        monkeypatch.setattr(
            "selects.ml.video_speech.transcribe_video",
            lambda _path, **_kw: [Word(0.0, 0.3, "hello"), Word(2.0, 0.3, "there")],
        )
        assert run_video_stage(cfg, embed=False) == 1
        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            texts = [row.text for row in s.query(VideoTranscriptSegment).all()]
            assert any("hello" in text for text in texts)
            kinds = {row.kind for row in s.query(VideoSegment).all()}
            assert "silence" in kinds


# --------------------------------------------------------------------------- #
# HTTP endpoints
# --------------------------------------------------------------------------- #


@pytest.fixture()
def client_with_videos(tmp_path: Path, sharp_video: Path, black_video: Path, monkeypatch):
    from fastapi import FastAPI
    from fastapi.testclient import TestClient

    from selects.server.video_routes import register_video_routes

    cfg = get_folder_config(tmp_path)
    _ingest_video_row(cfg, sharp_video, "a" * 64)
    _ingest_video_row(cfg, black_video, "b" * 64)
    monkeypatch.setattr("selects.video._embed_best_frame", lambda img: None)
    run_video_stage(cfg)

    app = FastAPI()
    register_video_routes(app, cfg)
    return TestClient(app)


class TestVideoRoutes:
    def test_list_videos(self, client_with_videos):
        r = client_with_videos.get("/api/videos")
        assert r.status_code == 200
        body = r.json()
        assert body["total"] == 2
        assert body["processed"] == 2
        assert body["dead_footage_count"] == 1
        by_sha = {v["sha256"]: v for v in body["videos"]}
        sharp, black = by_sha["a" * 64], by_sha["b" * 64]
        assert sharp["dead_footage"] is False
        assert sharp["dead_footage"] is False
        assert sharp["thumb_url"] == f"/api/thumb/{'a' * 64}?v=2"
        assert sharp["sampled_frames"] >= 1
        assert black["dead_footage"] is True
        assert black["highlight_count"] == 0

    def test_frames_endpoint(self, client_with_videos):
        r = client_with_videos.get(f"/api/videos/{'a' * 64}/frames")
        assert r.status_code == 200
        body = r.json()
        assert len(body["frames"]) >= 1
        f0 = body["frames"][0]
        assert set(f0) >= {"index", "t_sec", "blur", "exposure", "quality", "good", "url"}
        assert f0["url"] == f"/api/videos/{'a' * 64}/frames/0"
        assert body["best_frame_index"] is not None

    def test_frame_image_served(self, client_with_videos):
        r = client_with_videos.get(f"/api/videos/{'a' * 64}/frames/0")
        assert r.status_code == 200
        assert r.headers["content-type"] == "image/jpeg"
        assert r.content[:2] == b"\xff\xd8"

    def test_frames_404_unknown_sha(self, client_with_videos):
        assert client_with_videos.get(f"/api/videos/{'f' * 64}/frames").status_code == 404
        assert client_with_videos.get(f"/api/videos/{'a' * 64}/frames/99").status_code == 404

    def test_clip_and_segment_decisions(self, client_with_videos, tmp_path):
        sha = "a" * 64
        r = client_with_videos.put(f"/api/videos/{sha}/decision", json={"decision": "kept"})
        assert r.status_code == 200
        assert r.json()["decision"] == "kept"
        listed = client_with_videos.get("/api/videos").json()["videos"]
        sharp = next(v for v in listed if v["sha256"] == sha)
        assert sharp["review_state"] == "kept"

        from selects.config import get_folder_config
        from selects.db import init_db, session_scope
        from selects.db.models import Video, VideoSegment

        cfg = get_folder_config(tmp_path)
        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            video = s.query(Video).filter(Video.sha256 == sha).one()
            row = VideoSegment(
                video_id=video.id, start_ms=9000, end_ms=10000, kind="quote",
            )
            s.add(row)
            s.flush()
            segment_id = row.id
        r = client_with_videos.put(
            f"/api/videos/{sha}/segments/{segment_id}/decision",
            json={"decision": "keep"},
        )
        assert r.status_code == 200
        assert r.json()["decision"] == "keep"

    def test_frames_rejects_non_hex_sha(self, client_with_videos):
        assert client_with_videos.get("/api/videos/zz/frames").status_code == 400
        assert client_with_videos.get("/api/videos/not-a-hash/frames").status_code == 400
        assert client_with_videos.get("/api/videos/not-a-hash/frames/0").status_code == 400
        assert client_with_videos.get(f"/api/videos/{'a' * 63}/frames").status_code == 400


# --------------------------------------------------------------------------- #
# /api/videos/process takes the library-wide run slot
# --------------------------------------------------------------------------- #


def _manager_app(tmp_path: Path, monkeypatch, run_video, publish=None):
    """A real LibraryManager + the video routes, with run_video_stage faked."""
    from fastapi import FastAPI
    from fastapi.testclient import TestClient

    from selects.server.library_manager import LibraryManager
    from selects.server.video_routes import register_video_routes

    cfg = get_folder_config(tmp_path)
    manager = LibraryManager(registry_path=tmp_path / "libraries.json")
    monkeypatch.setattr("selects.server.video_routes.run_video_stage", run_video)

    app = FastAPI()

    @app.get("/api/libraries/status")
    def status():
        return manager.status()

    register_video_routes(app, cfg, publish, manager)
    return TestClient(app), manager


def test_process_marks_the_library_as_indexing_while_it_runs(tmp_path, monkeypatch):
    running = threading.Event()
    release = threading.Event()

    def fake_stage(cfg, cb=None, should_cancel=None):
        running.set()
        release.wait(timeout=10)

    client, manager = _manager_app(tmp_path, monkeypatch, fake_stage)
    try:
        assert client.get("/api/libraries/status").json()["indexing"] is False
        assert client.post("/api/videos/process").json() == {"started": True}
        assert running.wait(timeout=10)
        assert client.get("/api/libraries/status").json()["indexing"] is True
    finally:
        release.set()

    for _ in range(200):
        if not manager.indexing:
            break
        time.sleep(0.02)
    assert manager.indexing is False
    assert client.get("/api/libraries/status").json()["indexing"] is False


def test_process_409s_when_an_index_run_already_holds_the_slot(tmp_path, monkeypatch):
    def fake_stage(cfg, cb=None, should_cancel=None):
        raise AssertionError("the stage must not start while the slot is taken")

    client, manager = _manager_app(tmp_path, monkeypatch, fake_stage)
    assert manager.begin_indexing() is True
    r = client.post("/api/videos/process")
    assert r.status_code == 409
    assert r.json() == {"detail": "an indexing run is already in progress"}

    # The refusal must not leave the local guard latched.
    assert client.get("/api/videos/process/status").json()["running"] is False
    manager.end_indexing()


def test_run_video_stage_stops_between_videos_when_cancelled(tmp_path, sharp_video, black_video, monkeypatch):
    """Cancel lands at the next video boundary; finished work stays committed."""
    from selects.pipeline import PipelineCancelled

    cfg = get_folder_config(tmp_path)
    _ingest_video_row(cfg, sharp_video, "a" * 64)
    _ingest_video_row(cfg, black_video, "b" * 64)
    monkeypatch.setattr("selects.video._embed_best_frame", lambda img: None)

    seen: list[int] = []

    def cancel_after_first() -> bool:
        seen.append(len(seen))
        return len(seen) > 1

    with pytest.raises(PipelineCancelled):
        run_video_stage(cfg, should_cancel=cancel_after_first)

    Session = init_db(cfg.db_path)
    with session_scope(Session) as s:
        processed = [v for v in s.query(Video).all() if v.processed_at is not None]
        assert len(processed) == 1


def test_cancel_ends_the_video_job_and_frees_the_slot(tmp_path, monkeypatch):
    """POST /api/libraries/cancel must actually stop video analysis.

    The manager's cancel event used to be set with nothing on the video side
    reading it: the pill said "stopping" and the run carried on to the end.
    """
    from selects.pipeline import PipelineCancelled

    started = threading.Event()

    def fake_stage(cfg, cb=None, should_cancel=None):
        started.set()
        for _ in range(2000):
            if should_cancel is not None and should_cancel():
                raise PipelineCancelled()
            time.sleep(0.005)
        raise AssertionError("the stage was never cancelled")

    published: list[dict] = []
    client, manager = _manager_app(
        tmp_path, monkeypatch, fake_stage, publish=published.append,
    )

    assert client.post("/api/videos/process").json() == {"started": True}
    assert started.wait(timeout=10)
    assert client.get("/api/libraries/status").json()["indexing"] is True

    assert manager.request_cancel() is True

    for _ in range(400):
        if not manager.indexing:
            break
        time.sleep(0.02)
    assert manager.indexing is False
    assert client.get("/api/libraries/status").json()["indexing"] is False
    # Not an error — a cancel is a clean stop.
    assert client.get("/api/videos/process/status").json() == {
        "running": False, "error": None,
    }
    assert published[-1] == {
        "stage": "cancelled",
        "current": 0,
        "total": 0,
        "message": "Stopped — you can pick up where you left off",
    }


def test_process_releases_both_guards_when_the_thread_cannot_start(tmp_path, monkeypatch):
    client, manager = _manager_app(tmp_path, monkeypatch, lambda cfg, cb=None, should_cancel=None: None)

    from selects.server import video_routes

    class _BoomThread:
        def __init__(self, *args, **kwargs):
            pass

        def start(self):
            raise RuntimeError("can't start new thread")

    # Only the route's own threading reference — patching the global module
    # would also break the test client's anyio portal thread.
    class _Shim:
        Thread = _BoomThread

    monkeypatch.setattr(video_routes, "threading", _Shim)
    with pytest.raises(RuntimeError):
        client.post("/api/videos/process")

    assert manager.indexing is False
    assert client.get("/api/libraries/status").json()["indexing"] is False
    assert client.get("/api/videos/process/status").json()["running"] is False


def test_process_runs_on_the_library_it_started_in(tmp_path, monkeypatch):
    """The routes get a config that follows the active library; the run must
    keep the library that was active when it started, and switching is refused
    while it runs."""
    from fastapi import FastAPI
    from fastapi.testclient import TestClient

    from selects.server.library_manager import (
        ActiveConfigProxy,
        LibraryBusyError,
        LibraryManager,
    )
    from selects.server.video_routes import register_video_routes

    a, b = tmp_path / "a", tmp_path / "b"
    a.mkdir()
    b.mkdir()
    manager = LibraryManager(registry_path=tmp_path / "libraries.json")
    manager.add_library("A", str(a))
    id_b = manager.add_library("B", str(b))["id"]
    running, release = threading.Event(), threading.Event()
    seen: list = []

    def fake_stage(cfg, cb=None, should_cancel=None):
        running.set()
        release.wait(timeout=10)
        seen.append(cfg.folder)

    monkeypatch.setattr("selects.server.video_routes.run_video_stage", fake_stage)
    app = FastAPI()
    register_video_routes(app, ActiveConfigProxy(manager), None, manager)
    client = TestClient(app)
    try:
        assert client.post("/api/videos/process").json() == {"started": True}
        assert running.wait(timeout=10)
        with pytest.raises(LibraryBusyError):
            manager.activate(id_b)
    finally:
        release.set()
    for _ in range(200):
        if not manager.indexing:
            break
        time.sleep(0.02)
    assert seen == [a.resolve()] or seen == [a]
    manager.activate(id_b)  # free again once the run ended
