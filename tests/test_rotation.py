"""Photos must come out the way up the camera recorded, exactly once."""
from pathlib import Path
from types import SimpleNamespace

import numpy as np
import pytest
from PIL import Image
from pillow_heif import register_heif_opener

from selects.config import get_folder_config
from selects.db import init_db, session_scope
from selects.db.models import FaceEmbedding, Photo, PipelineState, Swipe
from selects.decode.heic import decode_heic
from selects.decode.jpeg import decode_jpeg
from selects.decode.raw import decode_raw_preview
from selects.indexer.metadata import METADATA_VERSION
from selects.indexer.orchestrator import index_folder
from selects.indexer.preview import write_previews
from tests.test_indexer_orchestrator import _dispose_engine

register_heif_opener()

RED, BLUE = (255, 0, 0), (0, 0, 255)
# Stored pixels are landscape, red left and blue right. For each EXIF value: the
# upright (height, width) and the colour of the top-left corner.
UPRIGHT = {1: ((64, 128), RED), 3: ((64, 128), BLUE), 6: ((128, 64), RED), 8: ((128, 64), BLUE)}


def _stored() -> Image.Image:
    im = Image.new("RGB", (128, 64), RED)
    im.paste(BLUE, (64, 0, 128, 64))
    return im


def _save(path: Path, orientation: int, fmt: str | None = None) -> Path:
    exif = Image.Exif()
    exif[0x0112] = orientation
    _stored().save(path, format=fmt, exif=exif.tobytes(), quality=95)
    return path


def _assert_upright(img: np.ndarray, orientation: int) -> None:
    shape, colour = UPRIGHT[orientation]
    assert img.shape[:2] == shape
    assert np.abs(img[4, 4].astype(int) - colour).max() < 40


@pytest.mark.parametrize("orientation", UPRIGHT)
def test_heic_is_rotated_once(tmp_path, orientation):
    _assert_upright(decode_heic(_save(tmp_path / "a.heic", orientation)), orientation)


@pytest.mark.parametrize("orientation", UPRIGHT)
def test_jpeg_is_rotated_once(tmp_path, orientation):
    _assert_upright(decode_jpeg(_save(tmp_path / "a.jpg", orientation)), orientation)


def test_heic_named_jpg_is_rotated_once(tmp_path):
    _assert_upright(decode_jpeg(_save(tmp_path / "a.jpg", 6, "HEIF")), 6)


def _fake_raw(monkeypatch, flip: int, thumb) -> None:
    import rawpy

    class Raw:
        sizes = SimpleNamespace(flip=flip, width=1280, height=640)

        def __enter__(self):
            return self

        def __exit__(self, *_):
            return False

        def extract_thumb(self):
            return thumb

    monkeypatch.setattr(rawpy, "imread", lambda _path: Raw())
    # The 128 px test preview stands in for a full-size one here.
    monkeypatch.setattr("selects.decode.raw.MIN_PREVIEW_LONG_EDGE", 64)


def _jpeg_thumb(image: Image.Image, orientation: int | None):
    import io

    import rawpy

    buf, exif = io.BytesIO(), Image.Exif()
    if orientation:
        exif[0x0112] = orientation
    image.save(buf, "JPEG", exif=exif.tobytes(), quality=95)
    return SimpleNamespace(format=rawpy.ThumbFormat.JPEG, data=buf.getvalue())


# LibRaw's flip: 3 = 180, 5 = 90 counter-clockwise, 6 = 90 clockwise.
@pytest.mark.parametrize(("flip", "orientation"), [(0, 1), (3, 3), (5, 8), (6, 6)])
@pytest.mark.parametrize("tagged", [True, False])
def test_raw_jpeg_preview_is_rotated_once(monkeypatch, flip, orientation, tagged):
    _fake_raw(monkeypatch, flip, _jpeg_thumb(_stored(), orientation if tagged else None))
    _assert_upright(decode_raw_preview(Path("a.nef")), orientation)


def test_raw_bitmap_preview_is_rotated(monkeypatch):
    import rawpy

    _fake_raw(monkeypatch, 6, SimpleNamespace(format=rawpy.ThumbFormat.BITMAP, data=np.asarray(_stored())))
    _assert_upright(decode_raw_preview(Path("a.dng")), 6)


def test_raw_preview_the_camera_already_turned_is_left_alone(monkeypatch):
    upright = _stored().transpose(Image.Transpose.ROTATE_270)
    _fake_raw(monkeypatch, 6, _jpeg_thumb(upright, None))
    _assert_upright(decode_raw_preview(Path("a.nef")), 6)


@pytest.fixture()
def sideways_library(tmp_path):
    """A library indexed by a version that showed a portrait HEIC sideways."""
    _save(tmp_path / "portrait.heic", 6)
    _save(tmp_path / "landscape.heic", 1)
    cfg = get_folder_config(tmp_path)
    try:
        assert index_folder(cfg) == 2
        with session_scope(init_db(cfg.db_path)) as s:
            for photo in s.query(Photo):
                photo.metadata_version = METADATA_VERSION - 1
                state = s.get(PipelineState, photo.id)
                state.classical_done = state.embedding_done = True
                s.add(Swipe(photo_id=photo.id, decision="keep"))
                s.add(FaceEmbedding(photo_id=photo.id, face_index=0, embedding=b"", bbox_x=0, bbox_y=0,
                                    bbox_w=1, bbox_h=1, confidence=1.0))
                if photo.path.endswith("portrait.heic"):
                    write_previews(np.asarray(_stored()), photo.sha256, cfg.thumbs_dir, cfg.previews_dir)
                    photo.width, photo.height = 128, 64
                    cached = cfg.state_dir / "enhanced" / "v4" / f"{photo.sha256}-film.jpg"
                    cached.parent.mkdir(parents=True)
                    cached.write_bytes(b"old")
        yield cfg
    finally:
        _dispose_engine(cfg.db_path)


def test_reindex_turns_old_previews_upright(sideways_library):
    cfg = sideways_library
    messages = []
    assert index_folder(cfg, on_progress=lambda _i, _n, text: messages.append(text)) == 1
    assert "Fixed the rotation of 1 photo(s)" in messages
    with session_scope(init_db(cfg.db_path)) as s:
        photos = {Path(p.path).name: p for p in s.query(Photo)}
        fixed, untouched = photos["portrait.heic"], photos["landscape.heic"]
        assert (fixed.width, fixed.height) == (64, 128)
        for rel in (fixed.thumb_path, fixed.preview_path):
            with Image.open(cfg.state_dir / rel) as im:
                assert im.height > im.width
        # Scores and faces came from the sideways picture, so only they are redone.
        assert not s.get(PipelineState, fixed.id).classical_done
        assert not s.get(PipelineState, fixed.id).embedding_done
        assert s.query(FaceEmbedding).filter_by(photo_id=fixed.id).count() == 0
        assert s.get(PipelineState, untouched.id).classical_done
        assert s.query(FaceEmbedding).filter_by(photo_id=untouched.id).count() == 1
        assert {s.get(Swipe, p.id).decision for p in photos.values()} == {"keep"}
    assert not list((cfg.state_dir / "enhanced").rglob("*.jpg"))
    assert index_folder(cfg) == 0


def test_reindex_skips_photos_that_were_already_upright(sideways_library):
    cfg = sideways_library
    assert index_folder(cfg) == 1
    with session_scope(init_db(cfg.db_path)) as s:
        for photo in s.query(Photo):
            photo.metadata_version = METADATA_VERSION - 1
    assert index_folder(cfg) == 0
