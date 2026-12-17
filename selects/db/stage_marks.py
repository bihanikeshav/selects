"""Helpers for :class:`selects.db.models.StageMark`."""
from __future__ import annotations

from typing import Iterable

from sqlalchemy import select

from selects.db.models import StageMark


def marked_ids(s, stage: str, version: int) -> set[int]:
    """Photo ids this stage already tried at *version* or later."""
    return set(
        s.scalars(
            select(StageMark.photo_id).where(
                StageMark.stage == stage, StageMark.version >= version
            )
        )
    )


def mark(s, stage: str, version: int, photo_ids: Iterable[int]) -> None:
    """Record that *stage* tried these photos at *version*."""
    for pid in set(photo_ids):
        s.merge(StageMark(photo_id=pid, stage=stage, version=version))
