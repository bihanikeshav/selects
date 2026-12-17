"""DirectML gets a Reshape-allowzero-free copy; CPU retries with fewer fusions."""
from __future__ import annotations

import types

import numpy as np
import pytest

onnx = pytest.importorskip("onnx")
ort = pytest.importorskip("onnxruntime")
from onnx import TensorProto, helper

from selects.ml import onnx_rt


def _reshape_model(path, allowzero: int) -> None:
    shape = helper.make_tensor("shape", TensorProto.INT64, [2], [2, 3])
    node = helper.make_node("Reshape", ["x", "shape"], ["y"], allowzero=allowzero)
    graph = helper.make_graph(
        [node], "g",
        [helper.make_tensor_value_info("x", TensorProto.FLOAT, [3, 2])],
        [helper.make_tensor_value_info("y", TensorProto.FLOAT, [2, 3])],
        initializer=[shape],
    )
    onnx.save(helper.make_model(graph, opset_imports=[helper.make_opsetid("", 18)]), str(path))


def test_dml_copy_clears_allowzero_and_keeps_results(tmp_path):
    src = tmp_path / "m.onnx"
    _reshape_model(src, allowzero=1)
    out = onnx_rt.dml_path(str(src))
    assert out.endswith("m.dml.onnx")
    copy = onnx.load(out)
    assert [a.i for a in copy.graph.node[0].attribute if a.name == "allowzero"] == [0]
    x = np.arange(6, dtype=np.float32).reshape(3, 2)
    a = ort.InferenceSession(str(src), providers=["CPUExecutionProvider"]).run(None, {"x": x})[0]
    b = ort.InferenceSession(out, providers=["CPUExecutionProvider"]).run(None, {"x": x})[0]
    np.testing.assert_array_equal(a, b)
    # Written once, then reused.
    assert onnx_rt.dml_path(str(src)) == out


def test_dml_copy_not_made_when_nothing_to_fix(tmp_path):
    src = tmp_path / "m.onnx"
    _reshape_model(src, allowzero=0)
    assert onnx_rt.dml_path(str(src)) == str(src)
    assert not (tmp_path / "m.dml.onnx").exists()


def test_cpu_session_retries_with_fewer_fusions(monkeypatch):
    levels = []

    class FakeOrt:
        GraphOptimizationLevel = types.SimpleNamespace(ORT_ENABLE_ALL="all", ORT_ENABLE_EXTENDED="extended")

        class SessionOptions:
            graph_optimization_level = None

        @staticmethod
        def InferenceSession(path, sess_options, providers):
            levels.append(sess_options.graph_optimization_level)
            if sess_options.graph_optimization_level == "all":
                raise RuntimeError("fusion bug")
            return "session"

    assert onnx_rt._open(FakeOrt, "m.onnx", ["CPUExecutionProvider"]) == "session"
    assert levels == ["all", "extended"]


def test_gpu_session_failure_is_not_retried_at_lower_level():
    class FakeOrt:
        GraphOptimizationLevel = types.SimpleNamespace(ORT_ENABLE_ALL="all", ORT_ENABLE_EXTENDED="extended")

        class SessionOptions:
            graph_optimization_level = None

        @staticmethod
        def InferenceSession(path, sess_options, providers):
            raise RuntimeError("no gpu")

    with pytest.raises(RuntimeError):
        onnx_rt._open(FakeOrt, "m.onnx", ["DmlExecutionProvider", "CPUExecutionProvider"])


def test_failed_directml_session_is_kept_and_remembered(tmp_path, monkeypatch):
    model = tmp_path / "m.onnx"
    model.write_bytes(b"x")

    class Sess:
        def __init__(self, providers):
            self.providers = providers

        def get_providers(self):
            return self.providers

        def run(self, *_):
            if self.providers[0] == "DmlExecutionProvider":
                raise RuntimeError("Reshape failed on DML")
            return ["cpu result"]

    def fake_build(self, cpu_only):
        if cpu_only:
            self._cpu_only = True
            return Sess(["CPUExecutionProvider"])
        return Sess(["DmlExecutionProvider", "CPUExecutionProvider"])

    monkeypatch.setattr(onnx_rt._ResilientSession, "_build", fake_build)
    monkeypatch.setattr(onnx_rt, "_DML_FAILED_SESSIONS", [])
    s = onnx_rt._ResilientSession(str(model), ["DmlExecutionProvider", "CPUExecutionProvider"])
    assert s.run(None, {}) == ["cpu result"]
    # The failed DirectML session is never freed: that crashes the next DML run.
    assert len(onnx_rt._DML_FAILED_SESSIONS) == 1
    # A new process starts this model on CPU straight away.
    again = onnx_rt._ResilientSession(str(model), ["DmlExecutionProvider", "CPUExecutionProvider"])
    assert again._cpu_only
    # A changed model file tries the GPU again.
    model.write_bytes(b"xy")
    assert not onnx_rt._ResilientSession(str(model), ["DmlExecutionProvider", "CPUExecutionProvider"])._cpu_only
