from __future__ import annotations

import json
import logging
from pathlib import Path
from typing import Callable, Iterable, Optional

from sqlalchemy import delete, func, select, update

from selects.config import FolderConfig
from selects.db import init_db, session_scope
from selects.db.models import (
    AestheticScore,
    FaceEmbedding,
    Person,
    PhotoPerson,
    PipelineState,
    Photo,
    StageMark,
    Video,
)
from selects.decode import decode, has_rotation, image_size
from selects.decode.video import decode_first_frame, probe
from selects.indexer.exif import read_exif
from selects.indexer.metadata import METADATA_VERSION
from selects.indexer.preview import same_picture, write_previews
from selects.indexer.walker import FileKind, classify_paths, sha256_of, walk_supported
from selects.util import chunked, is_transient_error

log = logging.getLogger(__name__)
ProgressCb = Callable[[int, int, str], None] | None

# Video analysis columns cleared when the file at a path is replaced.
_VIDEO_ANALYSIS_ATTRS = (
    "fps",
    "frame_count",
    "best_frame_index",
    "sharpness",
    "exposure",
    "dead_footage",
    "frames_json",
    "highlights_json",
    "siglip",
    "processed_at",
)


_FAILED_FILES = "index_failures.json"


def _same_mtime(a: Optional[float], b: float) -> bool:
    return a is not None and abs(a - b) <= 1e-6


def load_failed_files(cfg: FolderConfig) -> dict[str, tuple[int, float]]:
    """{path: (size, mtime)} of files that could not be read last time.

    They are skipped until the file changes, so one broken file does not
    start the whole pipeline again on every watch poll.
    """
    p = cfg.state_dir / _FAILED_FILES
    try:
        data = json.loads(p.read_text(encoding="utf-8"))
        return {str(k): (int(v[0]), float(v[1])) for k, v in data.items()}
    except (OSError, ValueError, TypeError, IndexError, AttributeError):
        return {}


def _save_failed_files(cfg: FolderConfig, failed: dict[str, tuple[int, float]]) -> None:
    p = cfg.state_dir / _FAILED_FILES
    try:
        if not failed:
            p.unlink(missing_ok=True)
            return
        p.parent.mkdir(parents=True, exist_ok=True)
        tmp = p.with_name(p.name + ".tmp")
        tmp.write_text(json.dumps({k: list(v) for k, v in failed.items()}), encoding="utf-8")
        tmp.replace(p)
    except OSError as exc:
        log.warning("Could not save the list of unreadable files: %s", exc)


def index_folder(
    cfg: FolderConfig,
    on_progress: ProgressCb = None,
    paths: Optional[Iterable[Path]] = None,
) -> int:
    """Walk the folder (or an explicit *paths* subset) and upsert files by path.

    Identity is path: a new path is INSERT even if sha256 collides with another
    row. An existing path with unchanged sha only retries outdated metadata readers.
    An existing path whose content changed is UPDATE (thumbs rewritten,
    pipeline flags reset).

    When *paths* is given, only those paths are classified/ingested instead of
    walking the whole tree — used by the watch-folder poller to index just the
    newly-detected files without re-scanning the entire library.

    Returns count of new rows plus files whose missing metadata was recovered.
    Metadata recovery counts as a change so downstream date/location groups
    are rebuilt by the shared pipeline.
    """
    # Emit an immediate ping so the UI shows "Scanning folder…" while the
    # (potentially slow, count-unknown) directory walk runs, instead of an
    # empty bar with no feedback.
    if on_progress:
        on_progress(0, 0, "Scanning folder…")
    files = list(classify_paths(paths)) if paths is not None else list(walk_supported(cfg.folder))
    total = len(files)
    added = 0
    recovered = 0
    rotated = 0
    failed = 0

    Session = init_db(cfg.db_path)

    with session_scope(Session) as s:
        photo_by_path = {
            path: (id_, sha, version, thumb, preview)
            for path, id_, sha, version, thumb, preview in s.execute(
                select(Photo.path, Photo.id, Photo.sha256, Photo.metadata_version,
                       Photo.thumb_path, Photo.preview_path)
            )
        }
        video_by_path = {
            path: (id_, sha, version)
            for path, id_, sha, version in s.execute(
                select(Video.path, Video.id, Video.sha256, Video.metadata_version)
            )
        }
        # (model, id, mtime, size) per path: an unchanged size + mtime means
        # the file was not touched, so it is not read again to hash it.
        stat_by_path = {
            path: (model, id_, mtime, size)
            for model in (Photo, Video)
            for path, id_, mtime, size in s.execute(
                select(model.path, model.id, model.mtime, model.size_bytes)
            )
        }

    failed_files = load_failed_files(cfg)
    failed_before = dict(failed_files)
    if paths is None:
        on_disk = {str(p) for p, _ in files}
        failed_files = {k: v for k, v in failed_files.items() if k in on_disk}
    stat_updates: list[tuple[type, int, float, int]] = []

    for i, (path, kind) in enumerate(files, start=1):
        if on_progress:
            on_progress(i, total, str(path.name))
        key = str(path)
        fingerprint: Optional[tuple[int, float]] = None
        try:
            st = path.stat()
            fingerprint = (st.st_size, st.st_mtime)
            known_bad = failed_files.get(key)
            if known_bad is not None and known_bad[0] == st.st_size and _same_mtime(
                known_bad[1], st.st_mtime
            ):
                continue
            known = stat_by_path.get(key)
            existing_sha = (
                (video_by_path if kind == FileKind.VIDEO else photo_by_path).get(key, (None, None))[1]
            )
            if (
                known is not None
                and existing_sha
                and known[3] == st.st_size
                and _same_mtime(known[2], st.st_mtime)
            ):
                sha = existing_sha
            else:
                sha = sha256_of(path)
                if known is not None and sha == existing_sha:
                    # Same content, new mtime (copied back, touched): save the
                    # new mtime so the watcher stops seeing it as changed.
                    stat_updates.append((known[0], known[1], st.st_mtime, st.st_size))
            if kind == FileKind.VIDEO:
                existing = video_by_path.get(key)
                if existing is not None and existing[1] == sha:
                    if (existing[2] or 0) < METADATA_VERSION:
                        recovered += _backfill_video_metadata(Session, path, existing[0], sha)
                    continue
                video_id = existing[0] if existing is not None else None
                added += _ingest_video(cfg, Session, path, sha, video_id=video_id)
                video_by_path[key] = (video_id or 0, sha, METADATA_VERSION)
            else:
                existing = photo_by_path.get(key)
                if existing is not None and existing[1] == sha and all(
                    rel and (cfg.state_dir / rel).is_file() for rel in existing[3:]
                ):
                    if (existing[2] or 0) < METADATA_VERSION:
                        if _fix_rotation(cfg, Session, path, existing[0], sha, kind):
                            rotated += 1
                        recovered += _backfill_photo_metadata(Session, path, existing[0], sha)
                    continue
                photo_id = existing[0] if existing is not None else None
                added += _ingest_photo(cfg, Session, path, sha, kind, photo_id=photo_id)
                photo_by_path[key] = (
                    photo_id or 0, sha, METADATA_VERSION,
                    f"thumbs/{sha}.jpg", f"previews/{sha}.jpg",
                )
            failed_files.pop(key, None)
        except Exception as exc:
            failed += 1
            # A locked file, a full disk or a busy database is tried again on
            # the next run; only a file that could not be read is set aside.
            if fingerprint is not None and not is_transient_error(exc):
                failed_files[key] = fingerprint
            log.warning("Failed to ingest %s: %s", path, exc)

    if stat_updates:
        with session_scope(Session) as s:
            for model, id_, mtime, size in stat_updates:
                s.execute(
                    update(model).where(model.id == id_).values(mtime=mtime, size_bytes=size)
                )
    if failed_files != failed_before:
        _save_failed_files(cfg, failed_files)

    if failed:
        log.warning("%d file(s) could not be read during index", failed)
        if on_progress:
            on_progress(total, total, f"{failed} file(s) could not be read")

    # Only a full walk knows the complete set of files on disk; a `paths=`
    # subset says nothing about the rest of the library, so never prune then.
    # A walk that found nothing is not evidence the library is empty either --
    # an unmounted drive or an unreachable network share yields zero files
    # without raising, and pruning on that would delete every row.
    if paths is None and total > 0 and cfg.folder.exists():
        pruned = prune_missing(cfg, Session)
        if pruned and on_progress:
            on_progress(total, total, f"{pruned} missing file(s) removed")

    if recovered:
        log.info("Recovered missing metadata for %d file(s)", recovered)
        if on_progress:
            on_progress(total, total, f"Recovered missing metadata for {recovered} file(s)")

    if rotated:
        log.info("Fixed the rotation of %d photo(s)", rotated)
        if on_progress:
            on_progress(total, total, f"Fixed the rotation of {rotated} photo(s)")

    return added + recovered + rotated


def _fix_rotation(
    cfg: FolderConfig, Session, path: Path, photo_id: int, sha: str, kind: FileKind
) -> bool:
    """Redraw a preview that an earlier version turned the wrong way.

    Only a photo whose picture really changes is analysed again: its scores and
    faces were read from the sideways preview. Verdicts and edits are kept.
    """
    if not has_rotation(path, kind):
        return False
    img = decode(path, kind)
    with session_scope(Session) as s:
        photo = s.get(Photo, photo_id)
        if photo is None or photo.sha256 != sha:
            return False
        if same_picture(img, cfg.state_dir / photo.thumb_path):
            return False
        write_previews(img, sha, cfg.thumbs_dir, cfg.previews_dir)
        photo.width, photo.height = image_size(path, kind, img)
        _reset_pipeline(s, photo_id)
        s.execute(delete(FaceEmbedding).where(FaceEmbedding.photo_id == photo_id))
    for stale in (cfg.state_dir / "enhanced").glob(f"*/{sha}-*.jpg"):
        stale.unlink(missing_ok=True)
    return True


def _backfill_photo_metadata(Session, path: Path, photo_id: int, sha: str) -> int:
    """Fill missing fields only, leaving previews and analysis state intact."""
    exif = read_exif(path)
    if exif.error is not None:
        return 0
    values = {
        field: value for field in ("taken_at", "camera", "gps_lat", "gps_lon")
        if (value := getattr(exif, field)) is not None
    }
    with session_scope(Session) as s:
        photo = s.get(Photo, photo_id)
        if photo is None or photo.sha256 != sha:
            return 0
        changed = False
        for field, value in values.items():
            if getattr(photo, field) is None:
                setattr(photo, field, value)
                changed = True
        # A successful read with no embedded tags is complete too. Do not retry
        # optional/missing fields on every subsequent reindex.
        photo.metadata_version = METADATA_VERSION
    return int(changed)


def _backfill_video_metadata(Session, path: Path, video_id: int, sha: str) -> int:
    meta = probe(path)
    if meta.metadata_error is not None:
        return 0
    with session_scope(Session) as s:
        video = s.get(Video, video_id)
        if video is None or video.sha256 != sha:
            return 0
        changed = video.taken_at is None and meta.taken_at is not None
        if changed:
            video.taken_at = meta.taken_at
        video.metadata_version = METADATA_VERSION
    return int(changed)


def prune_missing(cfg: FolderConfig, Session) -> int:
    """Delete Photo/Video rows whose file is gone, and their orphaned derivatives.

    Thumbs/previews are content-addressed by sha256, so a thumb is only unlinked
    when no surviving row still references that sha. Returns the row count.
    """
    gone: list[tuple[type, int, str | None, str | None, str | None]] = []
    orphans: list[Path] = []

    with session_scope(Session) as s:
        for model in (Photo, Video):
            for id_, path, sha, thumb, preview in s.execute(
                select(model.id, model.path, model.sha256, model.thumb_path, model.preview_path)
            ):
                if not Path(path).exists():
                    gone.append((model, id_, sha, thumb, preview))
        if not gone:
            return 0

        # Persons that will lose at least one photo. Read the association BEFORE
        # the delete, because the ON DELETE CASCADE takes those rows with it.
        photo_ids = [id_ for model, id_, *_ in gone if model is Photo]
        touched_persons: set[int] = set()
        for batch in chunked(photo_ids):
            touched_persons |= set(
                s.scalars(
                    select(PhotoPerson.person_id).where(PhotoPerson.photo_id.in_(batch))
                )
            )

        # One DELETE per batch instead of one round trip per row; the DB-level
        # ON DELETE CASCADE clears scores, tags, swipes, moment members, etc.
        for model in (Photo, Video):
            ids = [id_ for m, id_, *_ in gone if m is model]
            for batch in chunked(ids):
                s.execute(delete(model).where(model.id.in_(batch)))
        s.flush()

        # Person.photo_count is denormalised, so pruning has to maintain it —
        # a stale count keeps ghost faces on the People page (or hides real ones
        # behind the min_photo_count filter). One GROUP BY over the surviving
        # associations answers it for every touched person at once; a person
        # missing from the result has no photos left and goes.
        if touched_persons:
            person_ids = sorted(touched_persons)
            remaining: dict[int, int] = {}
            for batch in chunked(person_ids):
                for person_id, n in s.execute(
                    select(
                        PhotoPerson.person_id,
                        func.count(func.distinct(PhotoPerson.photo_id)),
                    )
                    .where(PhotoPerson.person_id.in_(batch))
                    .group_by(PhotoPerson.person_id)
                ):
                    remaining[person_id] = n

            # A person with no surviving photos is deleted outright — including a
            # labelled one: if those files come back on a later walk the faces
            # re-cluster anonymously and the label has to be applied again.
            emptied = [pid for pid in person_ids if pid not in remaining]
            for batch in chunked(emptied):
                s.execute(delete(Person).where(Person.id.in_(batch)))
            # One UPDATE per person instead of a SELECT + attribute write per
            # person: no identity-map round trip, and nothing to flush per row.
            for person_id, n in remaining.items():
                s.execute(
                    update(Person).where(Person.id == person_id).values(photo_count=n)
                )
            s.flush()

        surviving = set(s.scalars(select(Photo.sha256))) | set(s.scalars(select(Video.sha256)))
        for _, _, sha, thumb, preview in gone:
            if sha is not None and sha in surviving:
                continue
            for rel in (thumb, preview):
                if rel:
                    orphans.append(cfg.state_dir / rel)

    for f in orphans:
        try:
            f.unlink(missing_ok=True)
        except OSError as exc:
            log.warning("Could not remove %s: %s", f, exc)

    log.info("Pruned %d row(s) for files no longer on disk", len(gone))
    return len(gone)


def _ingest_photo(
    cfg: FolderConfig,
    Session,
    path,
    sha: str,
    kind: FileKind,
    photo_id: Optional[int] = None,
) -> int:
    img = decode(path, kind)
    exif = read_exif(path)
    thumb_path, preview_path = write_previews(img, sha, cfg.thumbs_dir, cfg.previews_dir)
    st = path.stat()

    with session_scope(Session) as s:
        p = s.get(Photo, photo_id) if photo_id is not None else None
        if p is None:
            p = Photo(path=str(path))
            s.add(p)
            s.flush()
            s.add(PipelineState(photo_id=p.id))
            is_new = True
        else:
            is_new = False
            # Rebuilding a missing cache for an unchanged source must not
            # trigger several GB of model inference again.
            if p.sha256 != sha:
                _reset_pipeline(s, p.id)
            else:
                # The preview was rebuilt: let a failed classical pass and a
                # preview the aesthetic stage could not read try again.
                ps = s.get(PipelineState, p.id)
                if ps is not None:
                    ps.error = None
                s.execute(
                    delete(StageMark).where(
                        StageMark.photo_id == p.id, StageMark.stage == "aesthetic"
                    )
                )

        p.sha256 = sha
        p.mtime = st.st_mtime
        p.size_bytes = st.st_size
        p.format = kind.value
        p.width, p.height = image_size(path, kind, img)
        p.taken_at = exif.taken_at
        p.gps_lat = exif.gps_lat
        p.gps_lon = exif.gps_lon
        p.camera = exif.camera
        p.metadata_version = METADATA_VERSION if exif.error is None else None
        p.thumb_path = str(thumb_path.relative_to(cfg.state_dir))
        p.preview_path = str(preview_path.relative_to(cfg.state_dir))
    return 1 if is_new else 0


def _ingest_video(
    cfg: FolderConfig, Session, path, sha: str, video_id: Optional[int] = None
) -> int:
    meta = probe(path)
    frame = decode_first_frame(path)
    thumb_path, preview_path = write_previews(frame, sha, cfg.thumbs_dir, cfg.previews_dir)
    st = path.stat()

    with session_scope(Session) as s:
        v = s.get(Video, video_id) if video_id is not None else None
        if v is None:
            v = Video(path=str(path))
            s.add(v)
            is_new = True
        else:
            is_new = False
            for attr in _VIDEO_ANALYSIS_ATTRS:
                setattr(v, attr, None)

        v.sha256 = sha
        v.mtime = st.st_mtime
        v.size_bytes = st.st_size
        v.format = meta.codec
        v.width = meta.width
        v.height = meta.height
        v.duration_sec = meta.duration_sec
        v.taken_at = meta.taken_at
        v.metadata_version = METADATA_VERSION if meta.metadata_error is None else None
        v.thumb_path = str(thumb_path.relative_to(cfg.state_dir))
        v.preview_path = str(preview_path.relative_to(cfg.state_dir))
    return 1 if is_new else 0


def _reset_pipeline(s, photo_id: int) -> None:
    # New picture: score it again and let stages that found nothing retry.
    s.execute(
        update(AestheticScore)
        .where(AestheticScore.photo_id == photo_id)
        .values(ap25_score=None)
    )
    s.execute(delete(StageMark).where(StageMark.photo_id == photo_id))
    ps = s.get(PipelineState, photo_id)
    if ps is None:
        s.add(PipelineState(photo_id=photo_id))
        return
    ps.classical_done = False
    ps.embedding_done = False
    ps.vl_done = False
    ps.ordering_done = False
    ps.error = None
