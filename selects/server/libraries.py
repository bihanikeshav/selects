"""Library-registry HTTP endpoints (add / list / activate / delete / index)."""
from __future__ import annotations

import logging
import threading
from pathlib import Path
from typing import Callable

from fastapi import Body, FastAPI, HTTPException

from selects.config import get_folder_config

from .library_manager import (
    ActiveLibraryError,
    LibraryBusyError,
    DuplicateLibraryError,
    LibraryManager,
)
from .pipeline_runner import run_pipeline_stages

log = logging.getLogger(__name__)


def register_libraries(
    app: FastAPI,
    manager: LibraryManager,
    publish: Callable[[dict], None],
) -> None:
    @app.get("/api/libraries")
    def list_libraries():
        libraries, active_id = manager.list_libraries()
        return {"libraries": libraries, "active_id": active_id}

    @app.post("/api/libraries")
    def add_library(payload: dict = Body(...)):
        name = (payload.get("name") or "").strip()
        path = (payload.get("path") or "").strip()
        if not name or not path:
            raise HTTPException(400, detail="name and path are required")
        p = Path(path).expanduser()
        if not p.exists() or not p.is_dir():
            raise HTTPException(400, detail="path does not exist or is not a directory")
        try:
            lib = manager.add_library(name, path)
        except DuplicateLibraryError:
            # Already registered: open it instead of dead-ending. Activate the
            # existing library and return it so the UI can proceed straight in.
            existing = manager.find_by_path(path)
            if existing is not None:
                try:
                    manager.activate(existing["id"])
                except LibraryBusyError:
                    raise HTTPException(409, detail=LibraryBusyError.message)
                return {"library": existing, "already_registered": True}
            raise HTTPException(409, detail="path is already registered")
        return {"library": lib}

    @app.post("/api/libraries/{lib_id}/activate")
    def activate_library(lib_id: str):
        try:
            lib = manager.activate(lib_id)
        except KeyError:
            raise HTTPException(404, detail="unknown library")
        except LibraryBusyError:
            raise HTTPException(409, detail=LibraryBusyError.message)
        return {"ok": True, "library": lib}

    @app.delete("/api/libraries/{lib_id}")
    def delete_library(lib_id: str):
        try:
            manager.delete(lib_id)
        except KeyError:
            raise HTTPException(404, detail="unknown library")
        except LibraryBusyError:
            raise HTTPException(409, detail=LibraryBusyError.message)
        except ActiveLibraryError:
            raise HTTPException(
                400,
                detail="cannot delete the active library while others exist; activate another first",
            )
        return {"ok": True}

    @app.post("/api/libraries/{lib_id}/index")
    def index_library(lib_id: str):
        lib = manager.get(lib_id)
        if lib is None:
            raise HTTPException(404, detail="unknown library")
        if not manager.begin_indexing():
            raise HTTPException(409, detail="an indexing run is already in progress")

        cfg = get_folder_config(lib["path"])

        def worker():
            try:
                run_pipeline_stages(cfg, publish, should_cancel=manager.should_cancel)
            except Exception as exc:
                log.exception("library index failed")
                try:
                    publish({"stage": "error", "message": str(exc)})
                except Exception:
                    pass
            finally:
                manager.end_indexing()

        threading.Thread(target=worker, daemon=True).start()
        return {"started": True}

    @app.get("/api/libraries/{lib_id}/cover")
    def library_cover(lib_id: str):
        from fastapi.responses import Response

        thumb = manager.cover_thumb(lib_id)
        if thumb is None:
            # 1x1 transparent PNG so the <img> just shows the card's fallback bg.
            import base64

            px = base64.b64decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
            )
            return Response(content=px, media_type="image/png")
        from selects.server.http_cache import jpeg_file

        return jpeg_file(str(thumb))

    @app.post("/api/libraries/cancel")
    def cancel_indexing():
        """Ask the in-progress indexing run to stop at the next checkpoint."""
        stopping = manager.request_cancel()
        return {"stopping": stopping}

    @app.get("/api/libraries/status")
    def libraries_status():
        return manager.status()
