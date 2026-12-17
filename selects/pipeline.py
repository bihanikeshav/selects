from __future__ import annotations

import logging
from typing import Callable

import numpy as np
from PIL import Image

from selects.classical.auto_reject import RejectInput, evaluate_reject
from selects.classical.blur import laplacian_variance
from selects.classical.exposure import exposure_score
from selects.classical.faces import detect_faces
from selects.config import FolderConfig
from selects.db import init_db, session_scope
from selects.db.models import ClassicalScore, FaceEmbedding, PipelineState, Photo
from selects.util import is_transient_error


class PipelineCancelled(Exception):
    """Raised out of a progress callback to unwind a stage when cancelled."""


# Re-export ML stages (imported lazily).
# Callers can do: from selects.pipeline import run_embedding_stage
def run_embedding_stage(cfg, on_progress=None, batch_size=16):  # noqa: F811
    """Lazy proxy: imports selects.ml.embed.run_embedding_stage on first call."""
    from selects.ml.embed import run_embedding_stage as _fn
    return _fn(cfg, on_progress=on_progress, batch_size=batch_size)


def run_tag_stage(cfg, on_progress=None, top_k=3, min_score=0.0, tag_prompts=None):  # noqa: F811
    """Lazy proxy: imports selects.ml.tags.run_tag_stage on first call."""
    from selects.ml.tags import run_tag_stage as _fn
    return _fn(cfg, on_progress=on_progress, top_k=top_k, min_score=min_score, tag_prompts=tag_prompts)


def run_story_stage(cfg, on_progress=None):  # noqa: F811
    """Lazy proxy: imports selects.ml.stories.run_story_stage on first call."""
    from selects.ml.stories import run_story_stage as _fn
    return _fn(cfg, on_progress=on_progress)


def run_face_embedding_stage(cfg, on_progress=None):  # noqa: F811
    """Lazy proxy: imports selects.ml.faces.run_face_embedding_stage on first call."""
    from selects.ml.faces import run_face_embedding_stage as _fn
    return _fn(cfg, on_progress=on_progress)


def run_face_attribute_stage(cfg, on_progress=None):  # noqa: F811
    """Lazy proxy: imports selects.ml.face_attributes.run_face_attribute_stage on first call."""
    from selects.ml.face_attributes import run_face_attribute_stage as _fn
    return _fn(cfg, on_progress=on_progress)


def run_moment_stage(cfg, on_progress=None):  # noqa: F811
    """Lazy proxy: imports selects.ml.moments.run_moment_stage on first call."""
    from selects.ml.moments import run_moment_stage as _fn
    return _fn(cfg, on_progress=on_progress)


def run_smart_cluster_stage(cfg, on_progress=None, vlm_model=None):  # noqa: F811
    """Lazy proxy for selects.ml.smart_clusters.run_smart_cluster_stage.

    ``vlm_model`` is accepted for backward compatibility but ignored — cluster
    naming is now SigLIP zero-shot, not a VLM.
    """
    from selects.ml.smart_clusters import run_smart_cluster_stage as _fn
    return _fn(cfg, on_progress=on_progress)

log = logging.getLogger(__name__)
ProgressCb = Callable[[int, int, str], None] | None


def run_classical_stage(cfg: FolderConfig, on_progress: ProgressCb = None) -> int:
    """Run classical signals on every photo with classical_done=False. Returns count processed."""
    Session = init_db(cfg.db_path)

    with session_scope(Session) as s:
        pending = (
            s.query(Photo, PipelineState)
            .join(PipelineState, Photo.id == PipelineState.photo_id)
            .filter(PipelineState.classical_done.is_(False))
            # A photo that failed keeps its error and is not tried on every
            # run; re-indexing a changed file clears the error.
            .filter(PipelineState.error.is_(None))
            .all()
        )
        # Detach for use outside session
        pending_ids = [(photo.id, photo.preview_path) for photo, _ in pending]

    if not pending_ids:
        return 0

    total = len(pending_ids)
    for i, (photo_id, preview_path) in enumerate(pending_ids, start=1):
        try:
            if on_progress:
                on_progress(i, total, preview_path or "")
            _score_one(cfg, Session, photo_id, preview_path)
        except PipelineCancelled:
            raise
        except Exception as exc:
            log.warning("classical stage failed on photo %s: %s", photo_id, exc)
            if is_transient_error(exc):
                # A locked preview or a busy database: try again next run.
                continue
            with session_scope(Session) as s:
                ps = s.get(PipelineState, photo_id)
                if ps:
                    ps.error = str(exc)[:500]
                    s.add(ps)
    return total


def _score_one(cfg: FolderConfig, Session, photo_id: int, preview_path: str) -> None:
    img = _load_preview(cfg, preview_path)
    blur = laplacian_variance(img)
    exp = exposure_score(img)
    faces = detect_faces(img)
    from selects.ml.face_attributes import photo_eyes_open_ratio

    eyes_ratio = photo_eyes_open_ratio(faces)
    rej = evaluate_reject(
        RejectInput(
            blur=blur,
            exposure_score=exp.score,
            clipped_ratio=exp.clipped_ratio,
            faces_count=len(faces),
            mean=exp.mean,
        )
    )

    with session_scope(Session) as s:
        score = s.get(ClassicalScore, photo_id) or ClassicalScore(photo_id=photo_id)
        score.blur = blur
        score.exposure = exp.score
        score.faces_count = len(faces)
        score.eyes_open_ratio = eyes_ratio
        score.auto_reject = rej.auto_reject
        score.reject_reason = rej.reason
        # exposure.clipped_ratio folds both ends; store it as clipped_high so
        # the overexposed chip can reuse the classical pass (no second decode).
        score.luma_mean = exp.mean
        score.clipped_high = exp.clipped_ratio
        s.add(score)
        ps = s.get(PipelineState, photo_id)
        if ps:
            ps.classical_done = True
            s.add(ps)
        # The detector just ran on the same preview the face stage reads, with
        # embeddings: store the faces now instead of detecting them again.
        if faces and s.query(FaceEmbedding.id).filter(
            FaceEmbedding.photo_id == photo_id
        ).first() is None:
            from selects.ml.faces import store_faces

            store_faces(s, photo_id, img, faces)


def _load_preview(cfg: FolderConfig, preview_path: str) -> np.ndarray:
    preview_abs = cfg.state_dir / preview_path
    with Image.open(preview_abs) as im:
        return np.asarray(im.convert("RGB"), dtype=np.uint8)
