"""System capability endpoint — reports CPU vs GPU backend for the UI so the
indexing screen can set expectations (and nudge CPU users toward a GPU build).
"""
from __future__ import annotations

import os
import subprocess
import sys

from fastapi import FastAPI, HTTPException, Request


def _open_folder(path) -> None:
    if sys.platform == "win32":
        os.startfile(str(path))  # noqa: S606 - our own log folder
        return
    cmd = ["open" if sys.platform == "darwin" else "xdg-open", str(path)]
    proc = subprocess.Popen(cmd)
    try:
        code = proc.wait(timeout=5)
    except subprocess.TimeoutExpired:
        return  # Some launchers stay open with the file manager: it started.
    if code != 0:
        raise OSError(f"{cmd[0]} exited with code {code}")


def register_system_routes(app: FastAPI, cfg=None, bind_host: str = "127.0.0.1") -> None:
    from selects.server.fs_routes import is_loopback_host

    bind_ok = is_loopback_host(bind_host)

    @app.post("/api/system/open-logs")
    def open_logs(request: Request) -> dict:
        """Open the log folder in the file manager on this computer."""
        from selects.logging_setup import log_dir

        client_host = request.client.host if request.client else ""
        if not bind_ok or not is_loopback_host(client_host):
            raise HTTPException(403, detail="Only on the computer running Selects")
        path = log_dir()
        try:
            _open_folder(path)
        except Exception as exc:
            raise HTTPException(500, detail=f"Could not open {path}: {exc}") from exc
        return {"ok": True, "path": str(path)}

    @app.get("/api/system")
    def system() -> dict:
        from selects.gpu import detect_capabilities

        caps = detect_capabilities()
        speed = "full"
        try:
            if cfg is not None:
                speed = getattr(cfg, "speed_mode", "full") or "full"
        except Exception:
            speed = "full"
        return {
            "backend": "gpu" if caps.gpu_available else "cpu",
            "gpu_available": caps.gpu_available,
            "provider": caps.provider,
            "device_name": caps.device_name,
            "vram_total_mb": caps.vram_total_mb,
            "speed_mode": speed,
        }
