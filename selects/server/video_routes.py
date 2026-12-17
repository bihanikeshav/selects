"""Video-culling HTTP endpoints.

Registered the same way as :mod:`selects.server.recap_routes` — a
``register_video_routes(app, cfg, publish)`` call the orchestrator
(``build_app``) is expected to wire in (see wiring_needed in the feature's
final report). ``cfg`` may be the ``ActiveConfigProxy`` so these follow
whichever library is active.

Endpoints:
    GET  /api/videos                          list videos with scores / flags
    GET  /api/videos/{sha256}/frames          sampled filmstrip + per-frame metrics
    GET  /api/videos/{sha256}/frames/{index}  one filmstrip JPEG
    POST /api/videos/process                  run the analysis stage (background)
    GET  /api/videos/process/status           poll the background analysis
"""
from __future__ import annotations

import json
import threading
from pathlib import Path
from typing import Any, Callable, Optional

from fastapi import APIRouter, FastAPI, HTTPException
from pydantic import BaseModel, Field

from selects.config import FolderConfig
from selects.db import init_db, session_scope
from selects.db.models import (
    Video,
    VideoAudioAnalysis,
    VideoCollectionItem,
    VideoEdit,
    VideoRating,
    VideoSegment,
    VideoTag,
)
from selects.pipeline import PipelineCancelled
from selects.server.schemas import require_sha256
from selects.video import frames_dir_for, run_video_stage
from selects.util import thumb_url

PublishFn = Callable[[dict], None]


class VideoOut(BaseModel):
    id: int
    sha256: Optional[str]
    path: str
    name: str
    format: Optional[str]
    width: Optional[int]
    height: Optional[int]
    duration_sec: Optional[float]
    fps: Optional[float]
    taken_at: Optional[str]
    thumb_url: Optional[str]
    processed: bool
    sharpness: Optional[float]
    exposure: Optional[float]
    dead_footage: Optional[bool]
    dead_ratio: Optional[float] = None
    best_score: Optional[float] = None
    analysis_version: Optional[str] = None
    highlight_count: int
    highlights: list[dict]
    sampled_frames: int
    has_audio: Optional[bool] = None
    edited: bool = False
    review_state: Optional[str] = None
    tags: list[str] = Field(default_factory=list)
    rating: Optional[int] = None
    collection_ids: list[int] = Field(default_factory=list)


class VideoListOut(BaseModel):
    videos: list[VideoOut]
    total: int
    processed: int
    dead_footage_count: int


class VideoFrameOut(BaseModel):
    index: int
    frame_index: int
    t_sec: float
    blur: float
    exposure: float
    quality: float
    good: bool
    url: str


class DecisionBody(BaseModel):
    decision: str


_CLIP_DECISIONS = {"kept", "archived", "review", "clear"}
_SEGMENT_DECISIONS = {"keep", "skip", "clear"}
_CLIP_TAGS = ("kept", "archived", "review")


class VideoFramesOut(BaseModel):
    sha256: str
    path: str
    duration_sec: Optional[float]
    dead_footage: Optional[bool]
    highlights: list[dict]
    best_frame_index: Optional[int]
    frames: list[VideoFrameOut]


def _video_to_out(
    v: Video,
    *,
    has_audio: Optional[bool] = None,
    edited: bool = False,
    tags: Optional[list[str]] = None,
    rating: Optional[int] = None,
    collection_ids: Optional[list[int]] = None,
) -> VideoOut:
    highlights = json.loads(v.highlights_json) if v.highlights_json else []
    frames = json.loads(v.frames_json) if v.frames_json else []
    return VideoOut(
        id=v.id,
        sha256=v.sha256,
        path=v.path,
        name=Path(v.path).name,
        format=v.format,
        width=v.width,
        height=v.height,
        duration_sec=v.duration_sec,
        fps=v.fps,
        taken_at=v.taken_at.isoformat() if v.taken_at else None,
        thumb_url=thumb_url(v.sha256) if v.sha256 else None,
        processed=v.processed_at is not None,
        sharpness=v.sharpness,
        exposure=v.exposure,
        dead_footage=v.dead_footage,
        dead_ratio=v.dead_ratio,
        best_score=v.best_score,
        analysis_version=v.analysis_version,
        highlight_count=len(highlights),
        highlights=highlights,
        sampled_frames=len(frames),
        has_audio=has_audio,
        edited=edited,
        review_state=next((state for state in ("review", "kept", "archived") if tags and state in tags), "new"),
        tags=tags or [],
        rating=rating,
        collection_ids=collection_ids or [],
    )


def register_video_routes(
    app: FastAPI,
    cfg: FolderConfig,
    publish: Optional[PublishFn] = None,
    manager: Optional[Any] = None,
) -> None:
    """Register the video endpoints.

    *manager* is the :class:`~selects.server.library_manager.LibraryManager`.
    Video analysis is a library-wide run like indexing, so it takes the same
    single slot: ``/api/libraries/status.indexing`` is truthful while it runs,
    and an index and a video pass can never trample each other.
    """
    # Router is created per-call: a module-level router would accumulate
    # duplicate routes (closing over the first cfg) when build_app is
    # called more than once, e.g. across tests.
    router = APIRouter()

    # Single in-flight analysis guard, shared across requests.
    state = {"running": False, "error": None}
    lock = threading.Lock()

    @router.get("/api/videos", response_model=VideoListOut)
    def list_videos():
        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            rows = s.query(Video).order_by(Video.taken_at.is_(None), Video.taken_at, Video.path).all()
            ids = [v.id for v in rows]
            ratings = dict(s.query(VideoRating.video_id, VideoRating.rating).filter(VideoRating.video_id.in_(ids)).all()) if ids else {}
            edited_ids = {row[0] for row in s.query(VideoEdit.video_id).filter(VideoEdit.video_id.in_(ids)).distinct()} if ids else set()
            audio_rows = (
                s.query(VideoAudioAnalysis.video_id, VideoAudioAnalysis.audio_present)
                .filter(VideoAudioAnalysis.video_id.in_(ids))
                .order_by(VideoAudioAnalysis.updated_at)
                .all()
            ) if ids else []
            audio = dict(audio_rows)
            tags_by_id: dict[int, list[str]] = {}
            collections_by_id: dict[int, list[int]] = {}
            if ids:
                for video_id, tag in s.query(VideoTag.video_id, VideoTag.tag).filter(VideoTag.video_id.in_(ids)).all():
                    tags_by_id.setdefault(video_id, []).append(tag)
                for video_id, collection_id in s.query(
                    VideoCollectionItem.video_id,
                    VideoCollectionItem.collection_id,
                ).filter(VideoCollectionItem.video_id.in_(ids)).all():
                    collections_by_id.setdefault(video_id, []).append(collection_id)
            out = [
                _video_to_out(
                    v,
                    has_audio=audio.get(v.id),
                    edited=v.id in edited_ids,
                    tags=tags_by_id.get(v.id, []),
                    rating=ratings.get(v.id),
                    collection_ids=collections_by_id.get(v.id, []),
                )
                for v in rows
            ]
        return VideoListOut(
            videos=out,
            total=len(out),
            processed=sum(1 for v in out if v.processed),
            dead_footage_count=sum(1 for v in out if v.dead_footage),
        )

    @router.put("/api/videos/{sha256}/decision")
    def set_video_decision(sha256: str, body: DecisionBody):
        require_sha256(sha256)
        if body.decision not in _CLIP_DECISIONS:
            raise HTTPException(400, detail="decision must be kept, archived, review, or clear")
        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            v = s.query(Video).filter(Video.sha256 == sha256).one_or_none()
            if v is None:
                raise HTTPException(404, detail="video not found")
            s.query(VideoTag).filter(
                VideoTag.video_id == v.id,
                VideoTag.tag.in_(_CLIP_TAGS),
            ).delete(synchronize_session=False)
            if body.decision != "clear":
                s.add(VideoTag(video_id=v.id, tag=body.decision, source="manual", score=1.0))
        return {"ok": True, "sha256": sha256, "decision": None if body.decision == "clear" else body.decision}

    @router.put("/api/videos/{sha256}/segments/{segment_id}/decision")
    def set_segment_decision(sha256: str, segment_id: int, body: DecisionBody):
        require_sha256(sha256)
        if body.decision not in _SEGMENT_DECISIONS:
            raise HTTPException(400, detail="decision must be keep, skip, or clear")
        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            v = s.query(Video).filter(Video.sha256 == sha256).one_or_none()
            if v is None:
                raise HTTPException(404, detail="video not found")
            row = s.get(VideoSegment, segment_id)
            if row is None or row.video_id != v.id:
                raise HTTPException(404, detail="segment not found")
            row.decision = None if body.decision == "clear" else body.decision
        return {"ok": True, "id": segment_id, "decision": None if body.decision == "clear" else body.decision}

    @router.get("/api/videos/{sha256}/frames", response_model=VideoFramesOut)
    def video_frames(sha256: str):
        require_sha256(sha256)
        Session = init_db(cfg.db_path)
        with session_scope(Session) as s:
            v = s.query(Video).filter(Video.sha256 == sha256).one_or_none()
            if v is None:
                raise HTTPException(404, detail="video not found")
            if v.frames_json is None:
                raise HTTPException(409, detail="video not analysed yet — POST /api/videos/process first")
            frames_raw = json.loads(v.frames_json)
            highlights = json.loads(v.highlights_json) if v.highlights_json else []
            return VideoFramesOut(
                sha256=sha256,
                path=v.path,
                duration_sec=v.duration_sec,
                dead_footage=v.dead_footage,
                highlights=highlights,
                best_frame_index=v.best_frame_index,
                frames=[
                    VideoFrameOut(**f, url=f"/api/videos/{sha256}/frames/{f['index']}")
                    for f in frames_raw
                ],
            )

    @router.get("/api/videos/{sha256}/frames/{index}")
    def video_frame_image(sha256: str, index: int):
        require_sha256(sha256)
        if index < 0 or index > 999:
            raise HTTPException(404, detail="frame not found")
        path = frames_dir_for(cfg, sha256) / f"{index:02d}.jpg"
        if not path.exists():
            raise HTTPException(404, detail="frame not found")
        from selects.server.http_cache import jpeg_file

        return jpeg_file(path)

    @router.post("/api/videos/process")
    def process_videos():
        with lock:
            if state["running"]:
                raise HTTPException(409, detail="video analysis is already in progress")
            state["running"] = True
            state["error"] = None

        # Take the library-wide run slot so /api/libraries/status reports
        # indexing:true for the duration (and an index can't start underneath).
        if manager is not None and not manager.begin_indexing():
            with lock:
                state["running"] = False
            raise HTTPException(409, detail="an indexing run is already in progress")

        # Resolve the library once: *cfg* may follow the active library, and
        # the run must stay on the library it started in.
        run_cfg = cfg
        if manager is not None and manager.active_cfg is not None:
            run_cfg = manager.active_cfg

        def worker() -> None:
            def cb(i: int, total: int, name: str) -> None:
                if publish is not None:
                    publish({"stage": "video", "current": i, "total": total, "message": name})

            try:
                run_video_stage(
                    run_cfg,
                    cb,
                    should_cancel=manager.should_cancel if manager is not None else None,
                )
                if publish is not None:
                    publish({"stage": "done", "current": 1, "total": 1, "message": "Videos done"})
            except PipelineCancelled:
                # Same frame shape the pipeline runner publishes, so the UI's
                # single "cancelled" handler clears the pill either way. Not an
                # error: /process/status stays clean.
                if publish is not None:
                    publish({
                        "stage": "cancelled",
                        "current": 0,
                        "total": 0,
                        "message": "Stopped — you can pick up where you left off",
                    })
            except Exception as e:  # noqa: BLE001 — surfaced via /process/status
                with lock:
                    state["error"] = str(e)
                if publish is not None:
                    publish({
                        "stage": "error",
                        "current": 0,
                        "total": 0,
                        "message": str(e),
                        "final": "failed",
                    })
            finally:
                if manager is not None:
                    manager.end_indexing()
                with lock:
                    state["running"] = False

        # If the thread cannot even start, both guards must come back off or
        # the library is wedged as "indexing" until the process restarts.
        try:
            threading.Thread(target=worker, daemon=True).start()
        except BaseException:
            if manager is not None:
                manager.end_indexing()
            with lock:
                state["running"] = False
            raise
        return {"started": True}

    @router.get("/api/videos/process/status")
    def process_status():
        with lock:
            return {"running": state["running"], "error": state["error"]}

    app.include_router(router)
