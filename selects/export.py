"""Export engine: get keepers OUT of the app.

Two independent operations:

1. **File export** (:func:`export_photos`) — copy (or zip) originals for a
   chosen source set (curated / liked / a specific story) to a target folder,
   flat or grouped ``by-day``.
2. **XMP rating write-back** (:func:`preview_xmp_writes`, :func:`write_xmp_ratings`)
   — stamp ``Xmp.xmp.Rating`` onto the *original* files so any downstream DAM
   (Lightroom, darktable, digiKam...) picks up the user's verdicts. RAW files
   are never touched in place: a ``.xmp`` sidecar is written/updated instead.
   JPEG/HEIC get the rating written directly into the file.

Both operations are pure w.r.t. the DB: callers pass in already-queried rows
(as lightweight :class:`ExportItem` records) so this module has no SQLAlchemy
dependency and is trivial to unit test with tmp dirs + fake images.
"""
from __future__ import annotations

import shutil
import os
import zipfile
from dataclasses import dataclass
from pathlib import Path
from tempfile import NamedTemporaryFile
from typing import Callable, Iterable, Literal, Optional

from selects.indexer.walker import FileKind, classify

Mode = Literal["copy", "zip"]
Structure = Literal["flat", "by-day"]

# Verdict -> XMP star rating. "curated" here means "in the curated/best-of set
# but not explicitly liked" (used by the caller to distinguish liked vs curated
# subsets when both feed the same export).
VERDICT_RATING: dict[str, int] = {
    "liked": 5,
    "curated": 4,
    "rejected": 1,
    "hero": 5,
    "grade": 4,
    "story": 3,
    "maybe": 2,
    "reject": 1,
}


@dataclass(frozen=True)
class ExportItem:
    """One photo to export, resolved by the caller from the DB."""

    photo_id: int
    path: Path
    day: Optional[str] = None  # YYYY-MM-DD, used for by-day structure
    rank: Optional[int] = None  # optional ordering (e.g. story order)


@dataclass
class ExportResult:
    count: int
    bytes: int
    path: str
    skipped: list[dict]
    cancelled: bool = False


def _clean_name(name: str) -> str:
    cleaned = "".join(c if c.isalnum() or c in "-_ " else "_" for c in name).strip()
    return cleaned[:120] or "untitled"


def _unique_fs_path(path: Path) -> Path:
    """If *path* exists, return ``stem (n).suffix`` in the same directory."""
    if not path.exists():
        return path
    stem, suffix, parent = path.stem, path.suffix, path.parent
    n = 1
    while True:
        candidate = parent / f"{stem} ({n}){suffix}"
        if not candidate.exists():
            return candidate
        n += 1


def _unique_arcname(arcname: str, taken: set[str]) -> str:
    """If *arcname* is already in the archive, return ``stem (n).suffix``."""
    if arcname not in taken:
        taken.add(arcname)
        return arcname
    p = Path(arcname)
    stem, suffix, parent = p.stem, p.suffix, p.parent
    n = 1
    while True:
        extra = f"{stem} ({n}){suffix}"
        candidate = extra if str(parent) in (".", "") else str(parent / extra)
        if candidate not in taken:
            taken.add(candidate)
            return candidate
        n += 1


def _dest_rel_path(item: ExportItem, structure: Structure) -> Path:
    """Relative path (under the export root) for *item*, honoring *structure*."""
    name = item.path.name
    if item.rank is not None:
        name = f"{item.rank:03d}_{name}"
    if structure == "by-day" and item.day:
        return Path(_clean_name(item.day)) / name
    return Path(name)


def _is_zip_file(path: Path) -> bool:
    """True if *path* is an existing regular file named as a zip archive."""
    return path.is_file() and path.suffix.lower() == ".zip"


def _validate_dest_dir(path: Path) -> None:
    """Refuse files and paths whose parent is not already a directory.

    Creating the dest dir if missing is only allowed as the last component
    under an existing parent — never ``mkdir(parents=True)``.
    """
    if path.exists() and not path.is_dir():
        raise ValueError(f"export target must be a directory, not a file: {path}")
    if not path.exists() and not path.parent.is_dir():
        raise ValueError(f"export target parent is not an existing directory: {path.parent}")


def _ensure_dest_dir(path: Path) -> Path:
    """Return *path* as an existing directory, creating only the last component."""
    _validate_dest_dir(path)
    if not path.exists():
        path.mkdir()
    if not path.is_dir():
        raise ValueError(f"export target must be a directory, not a file: {path}")
    return path


def _zip_path_for(target: Path, zip_name: str) -> Path:
    if target.suffix.lower() == ".zip":
        return target
    return target / zip_name


def validate_export_target(
    target: Path | str,
    mode: Mode = "copy",
    zip_name: str = "export.zip",
) -> Path:
    """Raise ``ValueError`` if *target* is not a legal export destination.

    ``mode="copy"``: *target* must be an existing directory, or a name whose
    parent already exists as a directory (last component may be created later).
    Existing files are refused.

    ``mode="zip"``: parent of the zip path must be an existing directory (for
    an explicit ``.zip`` path) or a legal dest dir as in copy mode (zip lands
    inside *target*). The zip path itself must not be an existing non-zip file.
    """
    target = Path(target)
    if mode == "zip":
        zip_path = _zip_path_for(target, zip_name)
        if target.suffix.lower() == ".zip":
            if not zip_path.parent.is_dir():
                raise ValueError(
                    f"zip export parent is not an existing directory: {zip_path.parent}"
                )
        else:
            _validate_dest_dir(target)
        if zip_path.exists() and not _is_zip_file(zip_path):
            raise ValueError(f"zip export path is an existing non-zip file: {zip_path}")
        return target
    _validate_dest_dir(target)
    return target


def export_photos(
    items: Iterable[ExportItem],
    target: Path | str,
    mode: Mode = "copy",
    structure: Structure = "flat",
    zip_name: str = "export.zip",
    progress: Optional[Callable[[int, int], None]] = None,
    should_cancel: Optional[Callable[[], bool]] = None,
) -> ExportResult:
    """Copy or zip *items* into *target*.

    ``mode="copy"``: files land directly under *target*, optionally grouped
    into ``YYYY-MM-DD`` subfolders. *target* must already be a directory, or
    a single new name under an existing parent (no ``mkdir -p`` of arbitrary
    trees). Existing files are refused.
    ``mode="zip"``: a single archive named *zip_name* is written directly at
    *target* (if *target* looks like a file / ends in .zip) or inside *target*
    as a directory. The zip's parent must already exist; an existing non-zip
    file at the zip path is refused.

    Missing source files are skipped (not fatal) and reported in
    ``ExportResult.skipped``. Returns counts + total bytes copied and the
    resolved output path (folder or zip file).

    ``should_cancel`` is checked before each file; when it returns True the
    export stops and the result has ``cancelled=True``. Files already written
    stay (a zip is closed and valid, holding the files so far).
    """
    items = list(items)
    target = Path(target)
    skipped: list[dict] = []
    total = len(items)
    validate_export_target(target, mode, zip_name=zip_name)

    if mode == "zip":
        if target.suffix.lower() == ".zip":
            zip_path = target
        else:
            target = _ensure_dest_dir(target)
            zip_path = target / zip_name

        count = 0
        total_bytes = 0
        taken_arcnames: set[str] = set()
        cancelled = False
        with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
            for i, item in enumerate(items):
                if should_cancel is not None and should_cancel():
                    cancelled = True
                    break
                if not item.path.exists():
                    skipped.append({"photo_id": item.photo_id, "reason": "missing"})
                    continue
                arcname = _unique_arcname(str(_dest_rel_path(item, structure)), taken_arcnames)
                try:
                    zf.write(item.path, arcname=arcname)
                    total_bytes += item.path.stat().st_size
                    count += 1
                except Exception as exc:
                    skipped.append({"photo_id": item.photo_id, "reason": str(exc)})
                if progress:
                    progress(i + 1, total)
        return ExportResult(
            count=count, bytes=total_bytes, path=str(zip_path), skipped=skipped,
            cancelled=cancelled,
        )

    # mode == "copy"
    target = _ensure_dest_dir(target)
    count = 0
    total_bytes = 0
    cancelled = False
    for i, item in enumerate(items):
        if should_cancel is not None and should_cancel():
            cancelled = True
            break
        if not item.path.exists():
            skipped.append({"photo_id": item.photo_id, "reason": "missing"})
            continue
        dst = _unique_fs_path(target / _dest_rel_path(item, structure))
        dst.parent.mkdir(exist_ok=True)
        try:
            shutil.copy2(item.path, dst)
            total_bytes += dst.stat().st_size
            count += 1
        except Exception as exc:
            skipped.append({"photo_id": item.photo_id, "reason": str(exc)})
        if progress:
            progress(i + 1, total)

    return ExportResult(
        count=count, bytes=total_bytes, path=str(target), skipped=skipped,
        cancelled=cancelled,
    )


# --------------------------------------------------------------------------- #
# XMP rating write-back
# --------------------------------------------------------------------------- #


@dataclass(frozen=True)
class XmpPlan:
    """What would happen (or did happen) to one photo's rating metadata."""

    photo_id: int
    path: str
    verdict: str
    new_rating: int
    target: str  # path actually written to (sidecar or original)
    is_sidecar: bool
    existing_rating: Optional[int]
    action: Literal["write", "skip_lower", "skip_same", "no_op"]
    reason: Optional[str] = None


def _sidecar_path(path: Path) -> Path:
    return path.with_suffix(path.suffix + ".xmp")


def rating_sidecar_path(path: Path) -> Path:
    """Choose an external rating file without merging RAW/JPEG pair decisions."""
    extension = ".xmp" if classify(path) == FileKind.RAW else path.suffix + ".xmp"
    return path.with_suffix(extension)


def _read_existing_rating(target: Path) -> Optional[int]:
    """Best-effort read of an existing Xmp.xmp.Rating, or None if absent/unreadable."""
    if not target.exists():
        return None
    try:
        import pyexiv2  # noqa: PLC0415

        if target.suffix.lower() == ".xmp":
            img = pyexiv2.ImageData(target.read_bytes())
        else:
            try:
                img = pyexiv2.Image(str(target))
            except Exception:
                img = pyexiv2.ImageData(target.read_bytes())
        try:
            xmp = img.read_xmp()
        finally:
            img.close()
        raw = xmp.get("Xmp.xmp.Rating")
        if raw is None:
            return None
        return int(raw)
    except Exception:
        return None


def _minimal_xmp_sidecar(rating: int) -> str:
    """A minimal standalone XMP sidecar containing just the rating.

    Used only when creating a brand-new sidecar (no existing file to edit
    in place via pyexiv2, e.g. a RAW whose sidecar doesn't exist yet).
    """
    return (
        '<?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>\n'
        '<x:xmpmeta xmlns:x="adobe:ns:meta/">\n'
        '  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">\n'
        '    <rdf:Description rdf:about=""\n'
        '        xmlns:xmp="http://ns.adobe.com/xap/1.0/">\n'
        f'      <xmp:Rating>{rating}</xmp:Rating>\n'
        '    </rdf:Description>\n'
        '  </rdf:RDF>\n'
        '</x:xmpmeta>\n'
        '<?xpacket end="w"?>\n'
    )


def _update_xmp_sidecar(target: Path, rating: int) -> None:
    """Update a small sidecar through bytes, preserving metadata and Unicode paths."""
    import pyexiv2

    with pyexiv2.ImageData(target.read_bytes()) as image:
        image.modify_xmp({"Xmp.xmp.Rating": str(rating)})
        payload = image.get_bytes()
    temporary = None
    try:
        with NamedTemporaryFile(dir=target.parent, prefix=".rating-", delete=False) as stream:
            temporary = Path(stream.name)
            stream.write(payload)
            stream.flush()
            os.fsync(stream.fileno())
        os.chmod(temporary, target.stat().st_mode)
        os.replace(temporary, target)
    finally:
        if temporary is not None:
            try:
                temporary.unlink(missing_ok=True)
            except PermissionError:
                # A read-only destination transfers that attribute to the
                # staged file on Windows. Clean it up if replacement fails.
                temporary.chmod(0o600)
                temporary.unlink()


def _outside_library(path: Path, library_root: Path) -> bool:
    try:
        return not Path(path).resolve().is_relative_to(Path(library_root).resolve())
    except (OSError, ValueError):
        return True


def plan_xmp_write(
    photo_id: int, path: Path, verdict: str, force: bool = False,
    library_root: Optional[Path] = None, *, sidecar_only: bool = False,
) -> XmpPlan:
    """Resolve the destination and validate a rating operation without writing."""
    rating = VERDICT_RATING.get(verdict)
    raw = classify(path) == FileKind.RAW
    external = raw or sidecar_only
    if sidecar_only:
        target = rating_sidecar_path(path)
    elif raw:
        target = _sidecar_path(path)
    else:
        target = path
    values = dict(photo_id=photo_id, path=str(path), verdict=verdict,
                  new_rating=rating or 0, target=str(target),
                  is_sidecar=external, existing_rating=None)

    def result(action, reason=None):
        return XmpPlan(**values, action=action, reason=reason)

    if rating is None:
        values.update(target=str(path), is_sidecar=False)
        return result("no_op", f"unknown verdict {verdict!r}")
    if library_root is not None and _outside_library(path, library_root):
        return result("no_op", "outside library")
    if sidecar_only and classify(path) not in (FileKind.JPEG, FileKind.HEIC, FileKind.RAW):
        return result("no_op", "unsupported photo format")
    if external:
        unsafe = target.is_symlink()
        if target.exists():
            unsafe = unsafe or target.stat().st_nlink > 1
        if library_root is not None:
            unsafe = unsafe or _outside_library(target, library_root)
        if unsafe:
            return result("no_op", "unsafe sidecar target")
    if not path.is_file():
        return result("no_op", "source RAW missing" if raw else "source file missing")
    existing = _read_existing_rating(target)
    values["existing_rating"] = existing
    if not force and existing is not None:
        if existing > rating:
            return result("skip_lower")
        if existing == rating:
            return result("skip_same")
    return result("write")


def preview_xmp_writes(
    photos: Iterable[tuple[int, Path, str]],
    force: bool = False,
    library_root: Optional[Path] = None,
    *,
    sidecar_only: bool = False,
) -> list[XmpPlan]:
    """Dry-run: compute the write plan, optionally using only rating sidecars."""
    return [
        plan_xmp_write(pid, path, verdict, force=force, library_root=library_root,
                       sidecar_only=sidecar_only)
        for pid, path, verdict in photos
    ]


def write_xmp_ratings(
    photos: Iterable[tuple[int, Path, str]],
    force: bool = False,
    library_root: Optional[Path] = None,
    *,
    sidecar_only: bool = False,
) -> list[XmpPlan]:
    """Actually write the ratings, returning the same plan shape with results applied.

    Plans with action ``skip_lower`` / ``skip_same`` / ``no_op`` are left as-is
    (nothing written). Plans with action ``write`` get the rating stamped via
    pyexiv2, creating a sidecar file for RAW sources.

    With ``sidecar_only=True`` every still format uses a sidecar; original
    image bytes are never modified. Existing sidecar metadata is preserved.
    """
    results: list[XmpPlan] = []
    for pid, path, verdict in photos:
        plan = plan_xmp_write(pid, path, verdict, force=force, library_root=library_root,
                              sidecar_only=sidecar_only)
        if plan.action != "write":
            results.append(plan)
            continue

        target = Path(plan.target)
        try:
            if plan.is_sidecar and not target.exists():
                with target.open("x", encoding="utf-8") as f:
                    f.write(_minimal_xmp_sidecar(plan.new_rating))
            elif plan.is_sidecar:
                _update_xmp_sidecar(target, plan.new_rating)
            else:
                import pyexiv2  # noqa: PLC0415

                img = pyexiv2.Image(str(target))
                try:
                    img.modify_xmp({"Xmp.xmp.Rating": str(plan.new_rating)})
                finally:
                    img.close()
            results.append(plan)
        except Exception as exc:
            results.append(
                XmpPlan(
                    photo_id=plan.photo_id, path=plan.path, verdict=plan.verdict,
                    new_rating=plan.new_rating, target=plan.target, is_sidecar=plan.is_sidecar,
                    existing_rating=plan.existing_rating, action="no_op",
                    reason=f"write failed: {exc}",
                )
            )
    return results
