from pathlib import Path

import numpy as np
import pytest

from selects.decode.raw import decode_raw_preview

DNG = Path(__file__).parent / "fixtures" / "small.dng"


@pytest.mark.skipif(not DNG.exists(), reason="No DNG fixture")
def test_decode_raw_preview_returns_uint8_rgb():
    img = decode_raw_preview(DNG)
    assert img.dtype == np.uint8
    assert img.ndim == 3
    assert img.shape[2] == 3
    assert img.shape[0] >= 200 and img.shape[1] >= 200


def _raw_with_thumb(monkeypatch, thumb_size, flip=0, width=3000, height=2000):
    import io
    from types import SimpleNamespace

    import rawpy
    from PIL import Image

    buf = io.BytesIO()
    Image.new("RGB", thumb_size, (10, 20, 30)).save(buf, "JPEG")
    calls: list[dict] = []

    class Raw:
        sizes = SimpleNamespace(flip=flip, width=width, height=height)

        def __enter__(self):
            return self

        def __exit__(self, *_):
            return False

        def extract_thumb(self):
            return SimpleNamespace(format=rawpy.ThumbFormat.JPEG, data=buf.getvalue())

        def postprocess(self, **kwargs):
            calls.append(kwargs)
            return np.zeros((height // 2, width // 2, 3), dtype=np.uint8)

    monkeypatch.setattr(rawpy, "imread", lambda _path: Raw())
    return calls


def test_full_size_preview_is_used(monkeypatch):
    calls = _raw_with_thumb(monkeypatch, (1620, 1080))
    assert decode_raw_preview(Path("a.nef")).shape == (1080, 1620, 3)
    assert calls == []


def test_small_preview_falls_back_to_half_size_decode(monkeypatch):
    calls = _raw_with_thumb(monkeypatch, (640, 427))
    assert decode_raw_preview(Path("a.nef")).shape == (1000, 1500, 3)
    assert calls and calls[0]["half_size"] is True


def test_preview_with_another_shape_falls_back(monkeypatch):
    calls = _raw_with_thumb(monkeypatch, (1920, 1080))  # 16:9 preview, 3:2 sensor
    decode_raw_preview(Path("a.nef"))
    assert calls and calls[0]["half_size"] is True


def test_photo_size_is_the_raw_size_turned_upright(monkeypatch):
    from selects.decode import image_size
    from selects.indexer.walker import FileKind

    _raw_with_thumb(monkeypatch, (1620, 1080), flip=6)
    small = np.zeros((10, 20, 3), dtype=np.uint8)
    assert image_size(Path("a.nef"), FileKind.RAW, small) == (2000, 3000)
    assert image_size(Path("a.jpg"), FileKind.JPEG, small) == (20, 10)
