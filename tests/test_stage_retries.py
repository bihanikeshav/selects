"""Stages do not redo photos they already finished or could not use."""
from __future__ import annotations

import numpy as np
import pytest
from PIL import Image

from selects.config import get_folder_config
from selects.db import init_db, session_scope
from selects.db.models import (
    AestheticScore,
    ClassicalScore,
    Embedding,
    Photo,
    PipelineState,
)


def _library(tmp_path, n=2, preview=True):
    cfg = get_folder_config(tmp_path)
    Session = init_db(cfg.db_path)
    cfg.previews_dir.mkdir(parents=True, exist_ok=True)
    ids = []
    with session_scope(Session) as s:
        for i in range(n):
            rel = f"previews/{i}.jpg"
            if preview:
                Image.new("RGB", (64, 48), (i * 40, 90, 20)).save(cfg.state_dir / rel)
            p = Photo(path=str(tmp_path / f"{i}.jpg"), sha256=f"{i:064x}", preview_path=rel)
            s.add(p)
            s.flush()
            s.add(PipelineState(photo_id=p.id))
            ids.append(p.id)
    return cfg, Session, ids


def test_aesthetic_scores_only_new_photos(tmp_path, monkeypatch):
    import selects.ml.aesthetic as aesthetic
    import selects.ml.onnx_rt as onnx_rt

    cfg, Session, ids = _library(tmp_path, n=3)
    (cfg.state_dir / "previews/2.jpg").unlink()  # this one cannot be read
    with session_scope(Session) as s:
        s.add(AestheticScore(photo_id=ids[0], ap25_score=7.0))
    monkeypatch.setattr(onnx_rt, "model_session", lambda _name: object())
    scored: list[int] = []

    def fake_score(images):
        scored.append(len(images))
        return np.full(len(images), 5.0, dtype=np.float32)

    monkeypatch.setattr(aesthetic, "score_images", fake_score)

    assert aesthetic.run_aesthetic_stage(cfg) == 1
    assert scored == [1]
    assert aesthetic.run_aesthetic_stage(cfg) == 0  # nothing left, nothing retried
    assert scored == [1]
    assert aesthetic.run_aesthetic_stage(cfg, rescore=True) == 2
    with session_scope(Session) as s:
        assert s.get(AestheticScore, ids[0]).ap25_score == 5.0


def test_ram_tags_do_not_retry_photos_with_no_tags(tmp_path, monkeypatch):
    import selects.ml.ram_tags as ram_tags

    cfg, Session, ids = _library(tmp_path)
    with session_scope(Session) as s:
        s.add_all([Embedding(photo_id=pid, siglip=b"\x00" * 8) for pid in ids])
    seen: list[str] = []
    monkeypatch.setattr(ram_tags, "_load_ram", lambda _m: None)
    monkeypatch.setattr(ram_tags, "_unload_ram", lambda: None)
    monkeypatch.setattr(
        ram_tags, "_infer_tags",
        lambda path, top_n: seen.append(path) or (["beach"] if path.endswith("0.jpg") else []),
    )

    assert ram_tags.run_ram_tagging_stage(cfg) == 2
    assert ram_tags.run_ram_tagging_stage(cfg) == 0
    assert len(seen) == 2


def test_face_stage_does_not_retry_photos_without_faces(tmp_path, monkeypatch):
    import selects.ml.faces as faces

    cfg, Session, ids = _library(tmp_path, n=1)
    with session_scope(Session) as s:
        s.add(ClassicalScore(photo_id=ids[0], faces_count=1))
    calls: list[int] = []
    monkeypatch.setattr(faces, "detect_faces", lambda img: calls.append(1) or [])
    monkeypatch.setattr(faces, "has_face_model", lambda: True)

    faces.run_face_embedding_stage(cfg)
    faces.run_face_embedding_stage(cfg)
    assert calls == [1]


def test_classical_stage_does_not_retry_a_failed_photo(tmp_path, monkeypatch):
    import selects.pipeline as pipeline

    cfg, Session, ids = _library(tmp_path, n=1, preview=False)
    assert pipeline.run_classical_stage(cfg) == 1
    with session_scope(Session) as s:
        assert s.get(PipelineState, ids[0]).error
    assert pipeline.run_classical_stage(cfg) == 0


def test_face_stage_retries_haar_boxes_once_the_face_model_loads(tmp_path, monkeypatch):
    import selects.ml.faces as faces
    from selects.classical.faces import Face

    cfg, Session, ids = _library(tmp_path, n=1)
    with session_scope(Session) as s:
        s.add(ClassicalScore(photo_id=ids[0], faces_count=1))
    calls: list[int] = []
    monkeypatch.setattr(
        faces, "detect_faces",
        lambda img: calls.append(1) or [Face(x=0, y=0, w=4, h=4, confidence=0.5)],
    )
    monkeypatch.setattr(faces, "has_face_model", lambda: False)

    faces.run_face_embedding_stage(cfg)
    faces.run_face_embedding_stage(cfg)
    assert calls == [1, 1]


def _fake_faces():
    from selects.classical.faces import Face

    rng = np.random.default_rng(0)
    kps = np.array([[20, 20], [40, 20], [30, 30], [22, 40], [38, 40]], dtype=np.float64)
    return [
        Face(x=10, y=10, w=40, h=40, confidence=0.9,
             embedding=rng.standard_normal(512).astype(np.float32),
             kps=kps, landmark_2d_106=None, pose=np.array([1.0, 2.0, 0.0])),
        Face(x=0, y=0, w=4, h=4, confidence=0.3),  # no embedding: skipped
    ]


def _face_rows(Session):
    from selects.db.models import FaceEmbedding

    cols = ("face_index", "embedding", "bbox_x", "bbox_y", "bbox_w", "bbox_h",
            "confidence", "eyes_open", "yaw", "pitch", "face_area_ratio")
    with session_scope(Session) as s:
        return [tuple(getattr(f, c) for c in cols) for f in s.query(FaceEmbedding).all()]


def test_classical_pass_stores_the_faces_the_face_stage_would(tmp_path, monkeypatch):
    import selects.ml.faces as faces
    import selects.pipeline as pipeline

    # Reference: what the face stage stores on its own.
    cfg_a, Session_a, ids_a = _library(tmp_path / "a", n=1)
    with session_scope(Session_a) as s:
        s.add(ClassicalScore(photo_id=ids_a[0], faces_count=2))
    monkeypatch.setattr(faces, "detect_faces", lambda img: _fake_faces())
    faces.run_face_embedding_stage(cfg_a)

    # The classical pass stores the same rows, and the face stage then skips it.
    cfg_b, Session_b, _ = _library(tmp_path / "b", n=1)
    monkeypatch.setattr(pipeline, "detect_faces", lambda img: _fake_faces())
    pipeline.run_classical_stage(cfg_b)
    monkeypatch.setattr(faces, "detect_faces", lambda img: pytest.fail("detected twice"))
    assert faces.run_face_embedding_stage(cfg_b) == 0

    assert _face_rows(Session_b) == _face_rows(Session_a)
    assert len(_face_rows(Session_b)) == 1


def test_classical_stage_retries_a_locked_preview(tmp_path, monkeypatch):
    import selects.pipeline as pipeline

    cfg, Session, ids = _library(tmp_path, n=1)
    real = pipeline._load_preview

    def locked(*_a):
        raise PermissionError(13, "file in use")

    monkeypatch.setattr(pipeline, "_load_preview", locked)
    pipeline.run_classical_stage(cfg)
    with session_scope(Session) as s:
        assert s.get(PipelineState, ids[0]).error is None
    monkeypatch.setattr(pipeline, "_load_preview", real)
    monkeypatch.setattr(pipeline, "detect_faces", lambda img: [])
    assert pipeline.run_classical_stage(cfg) == 1
    with session_scope(Session) as s:
        assert s.get(PipelineState, ids[0]).classical_done


def test_aesthetic_stage_does_not_mark_a_locked_preview(tmp_path, monkeypatch):
    import selects.ml.aesthetic as aesthetic
    import selects.ml.onnx_rt as onnx_rt
    from selects.db.stage_marks import marked_ids

    cfg, Session, ids = _library(tmp_path, n=1)
    monkeypatch.setattr(onnx_rt, "model_session", lambda _name: object())
    monkeypatch.setattr(
        aesthetic.Image, "open",
        lambda *_a, **_k: (_ for _ in ()).throw(PermissionError(13, "file in use")),
    )
    aesthetic.run_aesthetic_stage(cfg)
    with session_scope(Session) as s:
        assert marked_ids(s, "aesthetic", aesthetic.AESTHETIC_VERSION) == set()
