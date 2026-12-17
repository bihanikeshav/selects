"""Crash log and the open-logs endpoint."""
from __future__ import annotations

import faulthandler
import sys

from fastapi import FastAPI
from fastapi.testclient import TestClient


def test_crash_log_is_written_to_the_log_folder(tmp_path, monkeypatch):
    import selects.logging_setup as ls

    monkeypatch.setattr(ls, "log_dir", lambda: tmp_path)
    try:
        ls._enable_faulthandler()
        assert faulthandler.is_enabled()
        faulthandler.dump_traceback(file=ls._crash_file)
        ls._crash_file.flush()
        text = (tmp_path / "crash.log").read_text(encoding="utf-8")
        assert text.startswith("--- started ")
        assert "test_crash_log_is_written" in text
    finally:
        faulthandler.enable(file=sys.stderr)
        ls._crash_file.close()


def test_big_crash_log_is_moved_aside(tmp_path, monkeypatch):
    import selects.logging_setup as ls

    monkeypatch.setattr(ls, "log_dir", lambda: tmp_path)
    monkeypatch.setattr(ls, "CRASH_LOG_MAX_BYTES", 10)
    (tmp_path / "crash.log").write_text("x" * 100, encoding="utf-8")
    try:
        ls._enable_faulthandler()
    finally:
        faulthandler.enable(file=sys.stderr)
        ls._crash_file.close()
    assert (tmp_path / "crash.log.1").read_text(encoding="utf-8") == "x" * 100


def test_open_logs_opens_the_log_folder(tmp_path, monkeypatch):
    import selects.logging_setup as ls
    import selects.server.system_routes as sr

    opened: list = []
    monkeypatch.setattr(ls, "log_dir", lambda: tmp_path)
    monkeypatch.setattr(sr, "_open_folder", opened.append)
    app = FastAPI()
    sr.register_system_routes(app)
    r = TestClient(app).post("/api/system/open-logs")
    assert r.status_code == 200
    assert opened == [tmp_path]


def test_open_logs_is_refused_on_the_lan(monkeypatch):
    import selects.server.system_routes as sr

    monkeypatch.setattr(sr, "_open_folder", lambda _p: None)
    app = FastAPI()
    sr.register_system_routes(app, bind_host="0.0.0.0")
    assert TestClient(app).post("/api/system/open-logs").status_code == 403


def test_open_logs_reports_a_launcher_that_failed(tmp_path, monkeypatch):
    import subprocess

    import selects.logging_setup as ls
    import selects.server.system_routes as sr

    class FailedLauncher:
        def __init__(self, _cmd):
            pass

        def wait(self, timeout=None):
            return 3  # xdg-open: a required tool was not found

    monkeypatch.setattr(ls, "log_dir", lambda: tmp_path)
    monkeypatch.setattr(sr.sys, "platform", "linux")
    monkeypatch.setattr(subprocess, "Popen", FailedLauncher)
    app = FastAPI()
    sr.register_system_routes(app)
    r = TestClient(app).post("/api/system/open-logs")
    assert r.status_code == 500
    assert "exited with code 3" in r.json()["detail"]
