"""Regrouping faces keeps the owner's names, hidden flags and merges."""
from __future__ import annotations

import numpy as np

from selects.config import get_folder_config
from selects.db import init_db, session_scope
from selects.db.models import FaceEmbedding, Person, Photo, PhotoPerson
from selects.ml.persons import run_person_stage


def _vec(seed: int) -> np.ndarray:
    v = np.random.default_rng(seed).standard_normal(512).astype(np.float32)
    return v / np.linalg.norm(v)


def _add_faces(Session, tmp_path, base: np.ndarray, n: int, start: int, seed: int):
    rng = np.random.default_rng(seed)
    with session_scope(Session) as s:
        for i in range(n):
            p = Photo(path=str(tmp_path / f"{start + i:04d}.jpg"), sha256=f"{start + i:064x}")
            s.add(p)
            s.flush()
            e = base + 0.05 * rng.standard_normal(512).astype(np.float32)
            s.add(FaceEmbedding(
                photo_id=p.id, face_index=0,
                embedding=(e / np.linalg.norm(e)).astype(np.float16).tobytes(),
                bbox_x=0, bbox_y=0, bbox_w=50, bbox_h=50, confidence=0.9,
            ))


def _persons(Session):
    with session_scope(Session) as s:
        return {
            p.id: (p.label, p.hidden, p.photo_count)
            for p in s.query(Person).all()
        }


def test_regroup_keeps_names_hidden_and_merges(tmp_path):
    cfg = get_folder_config(tmp_path)
    Session = init_db(cfg.db_path)
    a, b, c = _vec(1), _vec(2), _vec(3)
    _add_faces(Session, tmp_path, a, 3, 0, 10)
    _add_faces(Session, tmp_path, b, 3, 100, 11)
    _add_faces(Session, tmp_path, c, 3, 200, 12)
    assert run_person_stage(cfg) == 3

    # Name A, hide C, merge B into A by hand.
    with session_scope(Session) as s:
        by_size = {}
        for p in s.query(Person).all():
            first = s.query(PhotoPerson).filter_by(person_id=p.id).first()
            by_size[s.get(Photo, first.photo_id).path] = p.id
    pid = {k[-8:-4]: v for k, v in by_size.items()}
    id_a = next(v for k, v in pid.items() if k.startswith("00"))
    id_b = next(v for k, v in pid.items() if k.startswith("01"))
    id_c = next(v for k, v in pid.items() if k.startswith("02"))
    with session_scope(Session) as s:
        s.get(Person, id_a).label = "Asha"
        s.get(Person, id_c).hidden = True
        for row in s.query(PhotoPerson).filter_by(person_id=id_b).all():
            s.add(PhotoPerson(photo_id=row.photo_id, person_id=id_a,
                              face_embedding_id=row.face_embedding_id,
                              confidence=row.confidence))
            s.delete(row)
        s.flush()
        s.delete(s.get(Person, id_b))

    # New photos arrive; the stage runs again.
    _add_faces(Session, tmp_path, a, 2, 300, 13)
    run_person_stage(cfg)

    persons = _persons(Session)
    assert persons[id_a] == ("Asha", False, 8)
    assert persons[id_c] == (None, True, 3)
    assert id_b not in persons
    assert len(persons) == 2


def test_named_person_follows_centroid_when_faces_are_redone(tmp_path):
    cfg = get_folder_config(tmp_path)
    Session = init_db(cfg.db_path)
    a = _vec(5)
    _add_faces(Session, tmp_path, a, 3, 0, 20)
    run_person_stage(cfg)
    with session_scope(Session) as s:
        (person,) = s.query(Person).all()
        person.label = "Ravi"
        old_id = person.id
        # Faces read again (for example after a rotation fix): new face rows.
        for fe in s.query(FaceEmbedding).all():
            s.add(FaceEmbedding(
                photo_id=fe.photo_id, face_index=1, embedding=fe.embedding,
                bbox_x=0, bbox_y=0, bbox_w=50, bbox_h=50, confidence=0.9,
            ))
            s.delete(fe)
    run_person_stage(cfg)
    assert _persons(Session) == {old_id: ("Ravi", False, 3)}


def test_edit_saved_while_faces_cluster_is_kept(tmp_path):
    """A hide or rename saved after the stage read the faces, before it wrote
    the Persons, must survive the rewrite."""
    cfg = get_folder_config(tmp_path)
    Session = init_db(cfg.db_path)
    _add_faces(Session, tmp_path, _vec(7), 3, 0, 30)
    run_person_stage(cfg)
    (pid,) = _persons(Session)

    def edit(i, _total, _msg):
        if i == 1:  # between the clustering passes
            with session_scope(Session) as s:
                p = s.get(Person, pid)
                p.label = "Mira"
                p.hidden = True

    run_person_stage(cfg, on_progress=edit)
    assert _persons(Session) == {pid: ("Mira", True, 3)}


def test_named_person_with_no_group_is_kept_for_later(tmp_path):
    cfg = get_folder_config(tmp_path)
    Session = init_db(cfg.db_path)
    a = _vec(8)
    _add_faces(Session, tmp_path, a, 3, 0, 40)
    run_person_stage(cfg)
    with session_scope(Session) as s:
        (person,) = s.query(Person).all()
        person.label = "Asha"
        pid = person.id
        # Her photos leave the library; someone else's arrive.
        s.query(PhotoPerson).delete()
        s.query(FaceEmbedding).delete()
    _add_faces(Session, tmp_path, _vec(9), 3, 100, 41)
    run_person_stage(cfg)
    persons = _persons(Session)
    assert persons[pid] == ("Asha", False, 0)

    # Her faces come back: the name is found again.
    _add_faces(Session, tmp_path, a, 3, 200, 42)
    run_person_stage(cfg)
    assert _persons(Session)[pid] == ("Asha", False, 3)


def test_person_list_shows_a_named_one_photo_person(tmp_path):
    from fastapi import FastAPI
    from fastapi.testclient import TestClient

    from selects.server.persons_routes import register_persons_routes

    cfg = get_folder_config(tmp_path)
    Session = init_db(cfg.db_path)
    _add_faces(Session, tmp_path, _vec(10), 1, 0, 50)
    with session_scope(Session) as s:
        fe = s.query(FaceEmbedding).one()
        named = Person(label="Ira", photo_count=1)
        hidden = Person(hidden=True, photo_count=1)
        plain = Person(photo_count=1)
        s.add_all([named, hidden, plain])
        s.flush()
        for p in (named, hidden, plain):
            s.add(PhotoPerson(photo_id=fe.photo_id, person_id=p.id,
                              face_embedding_id=fe.id, confidence=0.9))
        ids = (named.id, hidden.id)
    app = FastAPI()
    register_persons_routes(app, cfg)
    client = TestClient(app)
    shown = {p["id"] for p in client.get("/api/persons").json()["persons"]}
    assert shown == {ids[0]}
    shown = {p["id"] for p in client.get("/api/persons?include_hidden=true").json()["persons"]}
    assert shown == set(ids)
