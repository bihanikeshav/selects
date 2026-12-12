from __future__ import annotations

import io
from pathlib import Path

import numpy as np

# LibRaw's flip codes, as counter-clockwise quarter turns.
_QUARTER_TURNS = {3: 2, 5: 1, 6: 3}


def decode_raw_preview(path: Path) -> np.ndarray:
    """Read the embedded JPEG preview from a RAW file.

    Falls back to a full rawpy demosaic if no embedded preview exists.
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
                return out if tagged else _apply_flip(out, raw.sizes)
            return _apply_flip(np.asarray(thumb.data, dtype=np.uint8), raw.sizes)
        except rawpy.LibRawNoThumbnailError:
            rgb = raw.postprocess(use_camera_wb=True, output_bps=8, no_auto_bright=True)
            return np.ascontiguousarray(rgb, dtype=np.uint8)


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
