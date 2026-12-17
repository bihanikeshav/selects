"""The DirectML face-model copy fixes only the detector's input size."""
from __future__ import annotations

import pytest

onnx = pytest.importorskip("onnx")
from onnx import TensorProto, helper

from selects.classical import faces


def _model(path, dims):
    node = helper.make_node("Identity", ["x"], ["y"])
    graph = helper.make_graph(
        [node], "g",
        [helper.make_tensor_value_info("x", TensorProto.FLOAT, dims)],
        [helper.make_tensor_value_info("y", TensorProto.FLOAT, dims)],
    )
    onnx.save(helper.make_model(graph), str(path))


def test_detector_input_is_fixed_and_others_are_kept(tmp_path):
    src = tmp_path / "models" / "buffalo_l"
    src.mkdir(parents=True)
    _model(src / "det_10g.onnx", [1, 3, "h", "w"])
    _model(src / "w600k_r50.onnx", ["n", 3, 112, 112])
    root = faces._dml_buffalo_root(tmp_path, 1280)
    assert root == tmp_path / "models" / "buffalo_l-dml-1280"
    out = root / "models" / "buffalo_l"
    det = onnx.load(str(out / "det_10g.onnx"))
    assert [d.dim_value for d in det.graph.input[0].type.tensor_type.shape.dim] == [1, 3, 1280, 1280]
    rec = onnx.load(str(out / "w600k_r50.onnx"))
    assert rec.graph.input[0].type.tensor_type.shape.dim[0].dim_param == "n"
    # Reused while the originals are unchanged.
    assert faces._dml_buffalo_root(tmp_path, 1280) == root


def test_no_detector_means_no_copy(tmp_path):
    (tmp_path / "models" / "buffalo_l").mkdir(parents=True)
    assert faces._dml_buffalo_root(tmp_path, 1280) is None
