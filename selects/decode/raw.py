from __future__ import annotations

import io
from pathlib import Path

import numpy as np

# LibRaw's flip codes, as counter-clockwise quarter turns.
_QUARTER_TURNS = {3: 2, 5: 1, 6: 3}


# An embedded preview smaller than this (long edge) is too small to analyse;
# the RAW data is decoded at half size instead.
MIN_PREVIEW_LONG_EDGE = 1024
# How far the preview's shape may differ from the sensor image's (long/short).
_ASPECT_TOLERANCE = 0.03


def decode_raw_preview(path: Path) -> np.ndarray:
    """Read the embedded JPEG preview from a RAW file.

    Falls back to a half-size rawpy decode if there is no embedded preview, or
    it is too small (long edge under 1024 px), or its shape does not match the
    image (a cropped or letterboxed preview). LibRaw turns that decode upright.
    """
    import rawpy

    with rawpy.imread(str(path)) as raw:
        try:
            thumb = raw.extract_thumb()
            if thumb.format == rawpy.ThumbFormat.JPEG:
                from PIL import Image, ImageOps

                with Image.open(io.BytesIO(thumb.data)) as im:
                    tagged = im.getexif().get(0x0112, 1) not in (0, 1)
                    out = np.asarray(ImageOps.exif_transpose(im).convert("RGB"), dtype=np.uint8)
                img = out if tagged else _apply_flip(out, raw.sizes)
            else:
                img = _apply_flip(np.asarray(thumb.data, dtype=np.uint8), raw.sizes)
            if _preview_usable(img, raw.sizes):
                return img
        except (rawpy.LibRawNoThumbnailError, rawpy.LibRawUnsupportedThumbnailError):
            pass
        rgb = raw.postprocess(
            half_size=True, use_camera_wb=True, output_bps=8, no_auto_bright=True
        )
        return np.ascontiguousarray(rgb, dtype=np.uint8)


def raw_size(path: Path) -> tuple[int, int] | None:
    """(width, height) of the RAW image, the way up it is shown. Header only."""
    import rawpy

    try:
        with rawpy.imread(str(path)) as raw:
            w, h = int(raw.sizes.width), int(raw.sizes.height)
            flip = raw.sizes.flip
    except Exception:
        return None
    if not w or not h:
        return None
    return (h, w) if flip in (5, 6) else (w, h)


def _preview_usable(img: np.ndarray, sizes) -> bool:
    h, w = img.shape[:2]
    if max(h, w) < MIN_PREVIEW_LONG_EDGE:
        return False
    sw, sh = int(getattr(sizes, "width", 0) or 0), int(getattr(sizes, "height", 0) or 0)
    if not sw or not sh or not h or not w:
        return True
    want = max(sw, sh) / min(sw, sh)
    got = max(h, w) / min(h, w)
    return abs(got - want) / want <= _ASPECT_TOLERANCE


def _apply_flip(img: np.ndarray, sizes) -> np.ndarray:
    """Turn a preview that has no rotation of its own the way the RAW file says.

    Some cameras store the preview already upright. Its shape then differs from the
    sensor's, so it is left alone.
    """
    turns = _QUARTER_TURNS.get(sizes.flip, 0)
    already_turned = (img.shape[1] >= img.shape[0]) != (sizes.width >= sizes.height)
    if not turns or (turns != 2 and already_turned):
        return img
    return np.ascontiguousarray(np.rot90(img, turns))
