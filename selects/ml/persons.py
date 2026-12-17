"""Cluster ArcFace face embeddings into Person identities.

Apple-style two-pass:
  Pass 1: agglomerative complete-linkage with TIGHT cosine threshold (~0.55)
          — produces high-precision clusters (few false merges).
  Pass 2: agglomerative complete-linkage on Pass-1 centroids with looser threshold (~0.65)
          — merges high-precision sub-clusters that are clearly the same person.

Singletons below MIN_OCCURRENCES are dropped (random strangers in crowd shots).

The owner's answers survive a regroup. Before the old Persons are wiped, each
new cluster is matched to the old Person most of its known faces belonged to;
that Person's id, name and hidden flag carry over, and every cluster it owned
joins it (so a merge made by hand stays merged). A named or hidden Person whose
faces are all gone falls back to the nearest new centroid (cosine >= 0.65).
If nothing matches, it is kept with no photos (name, hidden flag and centroid)
so a later run can match it again.

The old Persons are read inside the transaction that rewrites them, after
taking SQLite's write lock, so a rename, hide or merge saved while faces were
clustering is not overwritten.
"""
from __future__ import annotations

import logging
from collections import Counter, defaultdict
from typing import Callable

import numpy as np
from sqlalchemy import text

from selects.config import FolderConfig
from selects.db import init_db, session_scope
from selects.db.models import FaceEmbedding, Person, PhotoPerson

log = logging.getLogger(__name__)

PRECISION_THRESHOLD = 0.55  # tight cosine-distance threshold (pass 1)
RECALL_THRESHOLD = 0.65     # looser cosine-distance for centroid merging (pass 2)
MIN_OCCURRENCES = 2         # drop persons appearing in fewer photos
CARRY_SIMILARITY = 0.65     # centroid cosine needed to carry a name without shared faces


def run_person_stage(
    cfg: FolderConfig,
    on_progress: Callable[[int, int, str], None] | None = None,
) -> int:
    """Cluster face embeddings into Persons. Idempotent — wipes and rebuilds."""
    from sklearn.cluster import AgglomerativeClustering

    Session = init_db(cfg.db_path)

    with session_scope(Session) as s:
        rows = s.query(
            FaceEmbedding.id,
            FaceEmbedding.photo_id,
            FaceEmbedding.embedding,
            FaceEmbedding.confidence,
        ).all()

    if not rows:
        log.info("no face embeddings to cluster")
        return 0

    face_ids = [r[0] for r in rows]
    photo_ids = [r[1] for r in rows]
    confidences = np.array([r[3] for r in rows], dtype=np.float32)
    embeddings = np.stack(
        [np.frombuffer(r[2], dtype=np.float16).astype(np.float32) for r in rows]
    )
    embeddings /= np.linalg.norm(embeddings, axis=1, keepdims=True) + 1e-9

    n = embeddings.shape[0]
    if on_progress:
        on_progress(0, 3, f"clustering {n} faces (pass 1)")

    # Pass 1: tight clustering
    if n < 2:
        labels_p1 = np.array([0])
    else:
        labels_p1 = AgglomerativeClustering(
            n_clusters=None,
            distance_threshold=PRECISION_THRESHOLD,
            metric="cosine",
            linkage="complete",
        ).fit_predict(embeddings)

    unique_p1 = np.unique(labels_p1)

    # Pass 2: merge close centroids
    if on_progress:
        on_progress(1, 3, f"pass 2 over {len(unique_p1)} sub-clusters")

    p1_centroids = np.stack(
        [embeddings[labels_p1 == c].mean(axis=0) for c in unique_p1]
    )
    p1_centroids /= np.linalg.norm(p1_centroids, axis=1, keepdims=True) + 1e-9

    if len(p1_centroids) >= 2:
        merge_labels = AgglomerativeClustering(
            n_clusters=None,
            distance_threshold=RECALL_THRESHOLD,
            metric="cosine",
            linkage="complete",
        ).fit_predict(p1_centroids)
        p1_to_merged = dict(zip(unique_p1.tolist(), merge_labels.tolist()))
        final_labels = np.array([p1_to_merged[int(lbl)] for lbl in labels_p1])
    else:
        final_labels = labels_p1.copy()

    # Group faces by final person label
    person_to_face_indices: dict[int, list[int]] = defaultdict(list)
    for i, lbl in enumerate(final_labels):
        person_to_face_indices[int(lbl)].append(i)

    if on_progress:
        on_progress(2, 3, "writing persons")

    with session_scope(Session) as s:
        # Take the write lock first, so People edits wait until this commits
        # and the rows read below are the latest.
        s.execute(text("UPDATE persons SET id = id WHERE 0"))
        old_persons, old_owner = _read_old_persons(s)
        groups = _carry_over(
            person_to_face_indices, face_ids, embeddings, old_persons, old_owner
        )
        kept = []
        for old_id, indices in groups:
            photos = {photo_ids[i] for i in indices}
            old = old_persons.get(old_id) if old_id is not None else None
            user_set = old is not None and (old["label"] or old["hidden"])
            if len(photos) >= MIN_OCCURRENCES or user_set:
                kept.append((old_id, indices, photos))
        # Carried-over Persons keep their ids, so insert them first; new ones
        # follow by size, as before.
        kept.sort(key=lambda g: (g[0] is None, -len(g[2])))
        claimed = {g[0] for g in kept if g[0] is not None}

        s.query(PhotoPerson).delete()
        s.query(Person).delete()
        s.flush()

        # A named or hidden Person no group took this time: keep it, without
        # photos, so its faces can find it again on a later run.
        for pid, old in old_persons.items():
            if pid in claimed or not (old["label"] or old["hidden"]):
                continue
            s.add(Person(
                id=pid, label=old["label"], hidden=old["hidden"],
                centroid=old["centroid"], photo_count=0,
            ))

        for old_id, indices, photo_set in kept:
            cover_local = indices[int(np.argmax(confidences[indices]))]
            cover_face_id = face_ids[cover_local]
            centroid_bytes = (
                embeddings[indices].mean(axis=0).astype(np.float16).tobytes()
            )
            old = old_persons.get(old_id) if old_id is not None else None

            person = Person(
                cover_face_embedding_id=cover_face_id,
                photo_count=len(photo_set),
                centroid=centroid_bytes,
            )
            if old is not None:
                person.id = old_id
                person.label = old["label"]
                person.hidden = old["hidden"]
            s.add(person)
            s.flush()

            for photo_id in photo_set:
                photo_local = [i for i in indices if photo_ids[i] == photo_id]
                best = max(photo_local, key=lambda i: confidences[i])
                s.add(
                    PhotoPerson(
                        photo_id=photo_id,
                        person_id=person.id,
                        face_embedding_id=face_ids[best],
                        confidence=float(confidences[best]),
                    )
                )

    if on_progress:
        on_progress(3, 3, "done")
    return len(kept)


def _read_old_persons(s) -> tuple[dict[int, dict], dict[int, int]]:
    """The current Persons and which Person owns each face."""
    old_persons = {
        pid: {"label": label, "hidden": bool(hidden), "centroid": centroid}
        for pid, label, hidden, centroid in s.query(
            Person.id, Person.label, Person.hidden, Person.centroid
        ).all()
    }
    old_owner: dict[int, int] = {}
    for face_id, person_id in s.query(
        PhotoPerson.face_embedding_id, PhotoPerson.person_id
    ).all():
        old_owner.setdefault(face_id, person_id)
    return old_persons, old_owner


def _carry_over(
    clusters: dict[int, list[int]],
    face_ids: list[int],
    embeddings: np.ndarray,
    old_persons: dict[int, dict],
    old_owner: dict[int, int],
) -> list[tuple[int | None, list[int]]]:
    """Match new clusters to old Persons. Returns (old person id or None, face indices).

    A cluster belongs to the old Person that owned at least half of its faces
    that had an owner. One old Person may own several clusters (a hand merge,
    or a cluster that split); they become one group again. Named or hidden
    Persons that own nothing take the nearest unowned cluster by centroid,
    best match first, one to one.
    """
    owner_of_cluster: dict[int, int] = {}
    for lbl, indices in clusters.items():
        votes = Counter(
            old_owner[face_ids[i]] for i in indices if face_ids[i] in old_owner
        )
        if not votes:
            continue
        pid, n = votes.most_common(1)[0]
        if pid in old_persons and 2 * n >= sum(votes.values()):
            owner_of_cluster[lbl] = pid

    owned = set(owner_of_cluster.values())
    lonely = [
        pid for pid, old in old_persons.items()
        if pid not in owned and (old["label"] or old["hidden"]) and old["centroid"]
    ]
    free = [lbl for lbl in clusters if lbl not in owner_of_cluster]
    if lonely and free:
        old_c = np.stack([
            np.frombuffer(old_persons[pid]["centroid"], dtype=np.float16).astype(np.float32)
            for pid in lonely
        ])
        old_c /= np.linalg.norm(old_c, axis=1, keepdims=True) + 1e-9
        new_c = np.stack([embeddings[clusters[lbl]].mean(axis=0) for lbl in free])
        new_c /= np.linalg.norm(new_c, axis=1, keepdims=True) + 1e-9
        if old_c.shape[1] == new_c.shape[1]:
            sims = old_c @ new_c.T
            pairs = sorted(
                ((float(sims[a, b]), a, b) for a in range(len(lonely)) for b in range(len(free))),
                reverse=True,
            )
            used_old: set[int] = set()
            used_new: set[int] = set()
            for sim, a, b in pairs:
                if sim < CARRY_SIMILARITY:
                    break
                if a in used_old or b in used_new:
                    continue
                used_old.add(a)
                used_new.add(b)
                owner_of_cluster[free[b]] = lonely[a]

    by_old: dict[int, list[int]] = defaultdict(list)
    groups: list[tuple[int | None, list[int]]] = []
    for lbl, indices in clusters.items():
        pid = owner_of_cluster.get(lbl)
        if pid is None:
            groups.append((None, list(indices)))
        else:
            by_old[pid].extend(indices)
    groups.extend(by_old.items())
    return groups
