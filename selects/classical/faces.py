from __future__ import annotations

import logging
import threading
from dataclasses import dataclass, field
from pathlib import Path
from typing import Optional

import numpy as np

log = logging.getLogger(__name__)

_detector = None
_detector_failed = False
# One loader at a time: two first callers must not end with both a detector
# and a failure recorded (Haar faces would then be marked as model results).
_detector_lock = threading.Lock()


@dataclass
class Face:
    x: int
    y: int
    w: int
    h: int
    confidence: float
    embedding: Optional[np.ndarray] = field(default=None, compare=False)
    # Sub-model outputs from buffalo_l (the default FaceAnalysis loads all
    # modules — detection, recognition, landmark_2d_106, landmark_3d_68/pose).
    kps: Optional[np.ndarray] = field(default=None, compare=False)              # 5x2 keypoints
    landmark_2d_106: Optional[np.ndarray] = field(default=None, compare=False)  # 106x2 landmarks
    pose: Optional[np.ndarray] = field(default=None, compare=False)             # (pitch, yaw, roll) deg


def _dml_buffalo_root(root: Path, det: int) -> Optional[Path]:
    """An InsightFace root whose buffalo_l detector has its input fixed for DirectML.

    Only det_10g.onnx changes (input [1, 3, det, det] instead of dynamic); the
    other models are hard links (copies where linking fails). Rebuilt when the
    originals change. None when it cannot be made; the caller then uses CPU.
    """
    src = root / "models" / "buffalo_l"
    dst_root = src.parent / f"buffalo_l-dml-{det}"
    dst = dst_root / "models" / "buffalo_l"
    try:
        import onnx

        models = sorted(src.glob("*.onnx"))
        if not any(m.name == "det_10g.onnx" for m in models):
            return None
        newest = max(m.stat().st_mtime for m in models)
        stamp = dst / ".made"
        if stamp.is_file() and stamp.stat().st_mtime >= newest:
            return dst_root
        dst.mkdir(parents=True, exist_ok=True)
        for m in models:
            out = dst / m.name
            out.unlink(missing_ok=True)
            if m.name == "det_10g.onnx":
                model = onnx.load(str(m))
                dims = model.graph.input[0].type.tensor_type.shape.dim
                for d, v in zip(dims, (1, 3, det, det)):
                    d.ClearField("dim_param")
                    d.dim_value = v
                onnx.save(model, str(out))
            else:
                try:
                    out.hardlink_to(m)
                except OSError:
                    import shutil

                    shutil.copy2(m, out)
        stamp.write_text("ok", encoding="utf-8")
        return dst_root
    except Exception as exc:
        log.info("DirectML face models unavailable: %s", exc)
        return None


def _get_detector():
    if _detector_failed:
        return None
    if _detector is not None:
        return _detector
    with _detector_lock:
        if _detector_failed:
            return None
        if _detector is not None:
            return _detector
        return _load_detector()


def _load_detector():
    global _detector, _detector_failed
    try:
        import os

        from insightface.app import FaceAnalysis

        from selects.ml.model_assets import insightface_root

        # det_size drives small-face recall: at 640x640 distant/small faces vanish.
        # 1280x1280 recovers them (slower). det_thresh 0.4 (< default 0.5) keeps more
        # low-confidence faces. Both overridable via env for tuning.
        det = int(os.environ.get("SELECTS_FACE_DET_SIZE", "1280"))
        thr = float(os.environ.get("SELECTS_FACE_DET_THRESH", "0.4"))
        try:
            from selects.ml.onnx_rt import select_providers

            providers = select_providers()
        except Exception:
            providers = ["CPUExecutionProvider"]
        root = str(insightface_root())
        if "DmlExecutionProvider" in providers:
            # SCRFD's dynamic input makes DirectML fail on its Reshapes; a copy with
            # the input fixed at det_size (the canvas InsightFace always pads to)
            # runs about 7x faster than CPU with the same faces and embeddings.
            dml_root = _dml_buffalo_root(Path(root), det)
            if dml_root is None:
                providers = [p for p in providers if p != "DmlExecutionProvider"]
            else:
                root = str(dml_root)
        try:
            app = FaceAnalysis(name="buffalo_l", root=root, providers=providers)
            app.prepare(ctx_id=0, det_size=(det, det), det_thresh=thr)
            log.info("face models on %s", providers[0])
        except Exception as exc:
            log.warning("face models on %s failed (%s); using CPU", providers[0], type(exc).__name__)
            app = FaceAnalysis(
                name="buffalo_l",
                root=str(insightface_root()),
                providers=["CPUExecutionProvider"],
            )
        try:
            app.prepare(ctx_id=0, det_size=(det, det), det_thresh=thr)
        except Exception:
            app = FaceAnalysis(
                name="buffalo_l",
                root=str(insightface_root()),
                providers=["CPUExecutionProvider"],
            )
            app.prepare(ctx_id=0, det_size=(det, det), det_thresh=thr)
        _detector = app
        return app
    except Exception as exc:
        log.warning("face detector unavailable (%s); falling back to Haar", exc)
        _detector_failed = True
        return None


def has_face_model() -> bool:
    """True once InsightFace is loaded (faces carry embeddings), not Haar."""
    return _detector is not None


def _detect_haar(img: np.ndarray) -> list[Face]:
    """OpenCV Haar fallback when InsightFace is unavailable. Boxes only, no embeddings."""
    import cv2

    try:
        cascade_dir = getattr(getattr(cv2, "data", None), "haarcascades", None)
        if not cascade_dir:
            return []
        xml = str(Path(cascade_dir) / "haarcascade_frontalface_default.xml")
        classifier = cv2.CascadeClassifier(xml)
        if classifier.empty():
            return []
        if img.ndim == 3:
            gray = cv2.cvtColor(img, cv2.COLOR_RGB2GRAY)
        else:
            gray = img
        rects = classifier.detectMultiScale(gray)
    except Exception as exc:
        log.warning("Haar face detector unavailable (%s)", exc)
        return []
    faces: list[Face] = []
    for rect in rects:
        x, y, w, h = (int(v) for v in rect[:4])
        faces.append(Face(x=x, y=y, w=w, h=h, confidence=0.5, embedding=None))
    return faces


def detect_faces(img: np.ndarray) -> list[Face]:
    import cv2

    try:
        det = _get_detector()
    except Exception:
        det = None
    if det is None:
        return _detect_haar(img)
    bgr = cv2.cvtColor(img, cv2.COLOR_RGB2BGR)
    faces = det.get(bgr)
    result = []
    for f in faces:
        x1, y1, x2, y2 = (int(v) for v in f.bbox)
        emb: Optional[np.ndarray] = None
        if hasattr(f, "embedding") and f.embedding is not None:
            emb = np.array(f.embedding, dtype=np.float32)

        def _arr(name: str) -> Optional[np.ndarray]:
            v = getattr(f, name, None)
            return np.array(v, dtype=np.float64) if v is not None else None

        result.append(
            Face(
                x=x1, y=y1, w=x2 - x1, h=y2 - y1,
                confidence=float(f.det_score), embedding=emb,
                kps=_arr("kps"),
                landmark_2d_106=_arr("landmark_2d_106"),
                pose=_arr("pose"),
            )
        )
    return result
