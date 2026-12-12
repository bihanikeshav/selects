"""Write docs/models/models.json, the list the Android app downloads from selects.best.

    python catalog.py            write it
    python catalog.py --check    fail when it is out of date or wrong (CI)

Edit the parts, not the result:
    catalog/chips.json    phone chips: class, the names Android reports, and the measured chip each is like
    catalog/models.json   the models, their builds and the memory they need
    catalog/files.json    size and SHA-256 of every released file (from build.py and the release)
    catalog/speeds.json   measurements on real phones; "failed" where a processor could not run a model
"""
import json
import sys
from pathlib import Path

HERE = Path(__file__).parent / "catalog"
OUT = Path(__file__).parents[2] / "docs/models/models.json"
RELEASE = "https://github.com/bihanikeshav/selects/releases/download/models/"


def load(name):
    return json.loads((HERE / name).read_text(encoding="utf-8"))


def catalog():
    parts, models, files, speeds = load("chips.json"), load("models.json"), load("files.json"), load("speeds.json")
    chips = {c["id"]: c for c in parts["chips"]}
    assert len(chips) == len(parts["chips"]), "A chip is listed twice"
    names = [n.lower() for c in chips.values() for n in c["match"]]
    assert len(names) == len(set(names)), "Two chips share a name"
    tiers = [t["id"] for t in parts["tiers"]]
    assert all(c["tier"] in tiers for c in chips.values())
    measured = {s["chip"] for s in speeds["measured"]}
    assert measured <= chips.keys(), measured - chips.keys()
    for c in [*chips.values(), *parts["tiers"]]:
        assert c.get("like") is None or c["like"] in measured, f"{c['id']} is like {c['like']}, which was not measured"
    out = []
    for m in models:
        for b in m["builds"]:
            assert set(b.get("chips", [])) <= chips.keys()
            assert b["main"] in b["files"]
            b["files"] = [{"name": f, "url": RELEASE + files[f]["asset"], "sha256": files[f]["sha256"], "bytes": files[f]["bytes"]} for f in b["files"]]
        assert any("chips" not in b for b in m["builds"]), f"{m['id']} has no build for every phone"
        m["speeds"] = [{k: v for k, v in s.items() if k != "model"} for s in speeds["measured"] if s["model"] == m["id"]]
        out.append(m)
    unknown = {s["model"] for s in speeds["measured"]} - {m["id"] for m in models}
    assert not unknown, unknown
    return {"schema": 1, "updated": speeds["updated"], "tiers": parts["tiers"], "chips": parts["chips"], "models": out}


def text(c):
    """One line per chip and per speed, so a change is easy to see in git."""

    def rows(items):
        return "[\n" + ",\n".join("    " + json.dumps(i, ensure_ascii=False) for i in items) + "\n  ]"

    models = []
    for m in c["models"]:
        head = json.dumps({k: v for k, v in m.items() if k not in ("builds", "speeds")}, ensure_ascii=False)[:-1]
        models.append(f'    {head},\n     "builds": {rows(m["builds"])},\n     "speeds": {rows(m["speeds"])}}}')
    return (
        f'{{\n  "schema": {c["schema"]},\n  "updated": "{c["updated"]}",\n  "tiers": {rows(c["tiers"])},\n  "chips": {rows(c["chips"])},\n  "models": [\n'
        + ",\n".join(models)
        + "\n  ]\n}\n"
    )


if __name__ == "__main__":
    new = text(catalog())
    json.loads(new)
    if "--check" in sys.argv:
        old = OUT.read_text(encoding="utf-8") if OUT.exists() else ""
        sys.exit(None if old == new else "docs/models/models.json is out of date: run python mobile/models/catalog.py")
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(new, encoding="utf-8", newline="\n")
    print(f"{OUT}: {len(new) // 1024} KB")
