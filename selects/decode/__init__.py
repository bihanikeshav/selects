from pathlib import Path

import numpy as np

from selects.indexer.walker import FileKind

from .heic import decode_heic
from .jpeg import _try_nvimg, decode_jpeg
from .raw import decode_raw_preview


def decode(path: Path, kind: FileKind) -> np.ndarray:
    """Decode any supported image format to HWC uint8 RGB ndarray."""
    if kind == FileKind.JPEG:
        return decode_jpeg(path)
    if kind == FileKind.HEIC:
        return decode_heic(path)
    if kind == FileKind.RAW:
        return decode_raw_preview(path)
    raise ValueError(f"decode() does not handle {kind}; use video.decode_video_frame")


def has_rotation(path: Path, kind: FileKind) -> bool:
    """Whether a file asks to be shown turned, in a format that was once turned wrongly.

    Reads the header only. JPEGs were only affected when the NVIDIA decoder is installed.
    """
    if kind == FileKind.JPEG and _try_nvimg():
        from PIL import Image

        with Image.open(path) as im:
            return im.getexif().get(0x0112, 1) not in (0, 1)
    if kind == FileKind.HEIC:
        from PIL import Image

        with Image.open(path) as im:
            return im.info.get("original_orientation") not in (None, 1)
    if kind == FileKind.RAW:
        import rawpy

        with rawpy.imread(str(path)) as raw:
            return raw.sizes.flip != 0
    return False
