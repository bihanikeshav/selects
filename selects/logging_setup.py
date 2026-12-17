"""Persistent file logging so crashes in the windowed (no-console) build are
recoverable. Writes to ``~/.selects/logs/selects.log`` (rotating), and routes
uncaught exceptions — main thread and worker threads — into the same file.

Hard crashes (a native library faulting, which no Python hook sees) are written
by :mod:`faulthandler` to ``crash.log`` in the same folder. That file is not
rotated daily, so a crash is still there when someone looks days later.
"""
from __future__ import annotations

import logging
import logging.handlers
import os
import sys
import threading
from pathlib import Path

_CONFIGURED = False
# Days of selects.log kept besides today's.
LOG_DAYS_KEPT = 7
# crash.log is moved aside to crash.log.1 once it grows past this.
CRASH_LOG_MAX_BYTES = 5 * 1024 * 1024
_crash_file = None


def log_dir() -> Path:
    d = Path.home() / ".selects" / "logs"
    d.mkdir(parents=True, exist_ok=True)
    return d


def log_file() -> Path:
    return log_dir() / "selects.log"


def crash_file() -> Path:
    return log_dir() / "crash.log"


def _enable_faulthandler() -> None:
    """Write native crash tracebacks (all threads) to crash.log."""
    global _crash_file
    import faulthandler
    from datetime import datetime

    path = crash_file()
    try:
        if path.exists() and path.stat().st_size > CRASH_LOG_MAX_BYTES:
            path.replace(path.with_name("crash.log.1"))
        # Kept open for the life of the process: faulthandler writes to the
        # file descriptor when the process is already going down.
        _crash_file = open(path, "a", encoding="utf-8")
        _crash_file.write(f"--- started {datetime.now():%Y-%m-%d %H:%M:%S} pid {os.getpid()}\n")
        _crash_file.flush()
        faulthandler.enable(file=_crash_file, all_threads=True)
    except Exception:
        logging.getLogger("selects").warning("could not set up crash.log", exc_info=True)


def setup_logging(level: int = logging.INFO) -> Path:
    """Idempotently attach a rotating file handler to the root logger and install
    exception hooks. Returns the log file path."""
    global _CONFIGURED
    path = log_file()
    if _CONFIGURED:
        return path

    # Windowed (console=False) builds run with sys.stdout/stderr == None. Any
    # stray print(), or a library that probes stream.isatty() (uvicorn's colour
    # formatter does), then raises and can take down a thread. Give the streams
    # a harmless sink so nothing crashes for lack of a console.
    for _name in ("stdout", "stderr"):
        if getattr(sys, _name, None) is None:
            try:
                setattr(sys, _name, open(os.devnull, "w", encoding="utf-8"))
            except Exception:
                pass

    fmt = logging.Formatter(
        "%(asctime)s %(levelname)-7s %(name)s: %(message)s",
        datefmt="%Y-%m-%d %H:%M:%S",
    )
    # Rotate once a day and keep a week of old files, so a problem reported a
    # few days later is still in the log, and the log never grows unbounded.
    fh = logging.handlers.TimedRotatingFileHandler(
        path, when="H", interval=24, backupCount=LOG_DAYS_KEPT, encoding="utf-8", utc=False
    )
    fh.setFormatter(fmt)

    root = logging.getLogger()
    root.setLevel(level)
    root.addHandler(fh)

    # Third-party libraries log HTTP/transfer chatter at INFO — e.g. httpx logs
    # every HuggingFace HEAD/GET. Quiet them so the log (and console) stays useful.
    for noisy in ("httpx", "httpcore", "huggingface_hub", "urllib3", "filelock"):
        logging.getLogger(noisy).setLevel(logging.WARNING)

    # Silence noisy third-party deprecation warnings that we can't act on
    # (e.g. insightface's face_align calling scikit-image's deprecated estimate()).
    import warnings

    warnings.filterwarnings("ignore", category=FutureWarning, module=r"insightface\..*")
    warnings.filterwarnings("ignore", message=r".*estimate.*is deprecated.*")
    # Keep console output too when a console exists (dev / CLI).
    if sys.stderr is not None:
        sh = logging.StreamHandler(sys.stderr)
        sh.setFormatter(fmt)
        root.addHandler(sh)

    def _excepthook(exc_type, exc, tb):
        logging.getLogger("selects").critical(
            "uncaught exception", exc_info=(exc_type, exc, tb)
        )

    sys.excepthook = _excepthook

    def _thread_excepthook(args: threading.ExceptHookArgs):
        logging.getLogger("selects").critical(
            "uncaught exception in thread %s",
            args.thread.name if args.thread else "?",
            exc_info=(args.exc_type, args.exc_value, args.exc_traceback),
        )

    threading.excepthook = _thread_excepthook
    _enable_faulthandler()

    logging.getLogger("selects").info("logging to %s", path)
    _CONFIGURED = True
    return path
