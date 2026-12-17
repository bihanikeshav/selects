"""Small shared helpers used across the backend."""

import errno
from datetime import datetime, timezone
from typing import Iterator, Sequence, TypeVar

T = TypeVar("T")

# SQLite's default SQLITE_MAX_VARIABLE_NUMBER is 999 on many system builds, so
# an ``IN (...)`` over a whole library's worth of ids raises "too many SQL
# variables". Every unbounded IN in the codebase goes through ``chunked``.
ID_CHUNK = 500


def chunked(items: Sequence[T], size: int = ID_CHUNK) -> Iterator[Sequence[T]]:
    """Yield *items* in slices small enough for a single SQL ``IN (...)``."""
    for start in range(0, len(items), size):
        yield items[start:start + size]


# The verdicts that mean "the user kept this photo". "silver" is the legacy
# second keep tier, still accepted for compatibility; "skip" is deliberately
# absent — a skipped photo is still undecided. Single source of truth for the
# routes, the exporter and the taste model.
KEEP_DECISIONS = ("keep", "silver")


def utcnow() -> datetime:
    """Return the current UTC time as a naive datetime.

    Equivalent to the deprecated ``datetime.utcnow()`` but explicit about
    the timezone it is derived from.
    """
    return datetime.now(timezone.utc).replace(tzinfo=None)


# Thumbs and previews are cached by the browser for a year. Raise this when a fix
# redraws them for files that have not changed. Keep in step with frontend/src/api/images.ts.
IMAGE_VERSION = 2


def thumb_url(sha256: str) -> str:
    return f"/api/thumb/{sha256}?v={IMAGE_VERSION}"


def preview_url(sha256: str) -> str:
    return f"/api/preview/{sha256}?v={IMAGE_VERSION}"


# errno values for conditions that pass on their own: no access, file in use,
# disk full, try again.
_TRANSIENT_ERRNOS = frozenset(
    getattr(errno, name)
    for name in ("EACCES", "EPERM", "EBUSY", "EAGAIN", "ENOSPC", "EDQUOT", "EINTR")
    if hasattr(errno, name)
)
# Windows: sharing and lock violations.
_TRANSIENT_WINERRORS = frozenset({32, 33})


def is_transient_error(exc: BaseException) -> bool:
    """True for a failure that is not about the file's content (a locked or
    unreadable file, a full disk, a busy database). Such files are tried
    again on the next run instead of being recorded as broken."""
    try:
        from sqlalchemy.exc import SQLAlchemyError

        if isinstance(exc, SQLAlchemyError):
            return True
    except ImportError:
        pass
    if isinstance(exc, PermissionError):
        return True
    if isinstance(exc, OSError):
        if getattr(exc, "winerror", None) in _TRANSIENT_WINERRORS:
            return True
        return exc.errno in _TRANSIENT_ERRNOS
    return False
