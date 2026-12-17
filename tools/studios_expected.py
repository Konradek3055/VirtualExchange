"""Wzorzec zgodności studiów: backend/app/studio_core.py → android test resources.

    python tools/studios_expected.py   (z katalogu głównego repozytorium)

Scenariusz to lista operacji; test w Kotlinie (StudiosTest) wykonuje je na local/Studios.kt i porównuje stan.
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend"))
from app import studio_core as core  # noqa: E402

ops = [{"op": "found", "seed": 4242, "now": 0.0}]
for i in range(6):
    ops.append({"op": "hire_first"})
ops += [{"op": "project", "kind": "game", "genre": "dungeon", "scope": "medium", "title": "Lochy"},
        {"op": "project", "kind": "anim", "genre": "scifi", "scope": "small", "title": "Kosmos"}]
for eid in range(1, 7):
    ops.append({"op": "assign", "id": eid, "project": 7 if eid % 3 else 8})
t = 0.0
for k in range(90):
    h = [1.0, 0.5, 2.0, 3.0][k % 4]
    t += h * 60
    ops.append({"op": "step", "hours": h, "now": t, "cash": 10**9 if k % 17 else 1000})
ops += [{"op": "release", "id": 8, "how": "kite", "price": 0}, {"op": "release", "id": 7, "how": "glitch", "price": 1299}]
ops.append({"op": "merch", "game": 7, "kind": "shirt", "qty": 300})
ops.append({"op": "merch", "game": 8, "kind": "poster", "qty": 500})
for k in range(60):
    t += 120
    ops.append({"op": "step", "hours": 2.0, "now": t, "cash": 10**9})


def run(ops):
    snaps = []
    st = None
    for o in ops:
        if o["op"] == "found":
            st = core.new_state(o["seed"], "Wzorzec", o["now"])
            core.refresh_candidates(st, o["now"])
            snaps.append(None)
            continue
        if o["op"] == "hire_first":
            core.hire(st, st["candidates"][0]["cid"])
        elif o["op"] == "project":
            core.new_project(st, o["kind"], o["genre"], o["scope"], o["title"], 0.0)
        elif o["op"] == "assign":
            next(e for e in st["staff"] if e["id"] == o["id"])["project"] = o["project"]
        elif o["op"] == "step":
            w, i = core.step(st, o["hours"], o["now"], o["cash"])
            snaps.append({"wages": w, "income": i, "strike": st["strike"],
                          "progress": [core.progress(p) for p in st["projects"]],
                          "scores": [core.score_of(p) for p in st["projects"]],
                          "bugs": [p["bugs"] for p in st["projects"]],
                          "skills": [e["skill"] for e in st["staff"]],
                          "released": [{"units": r["units"], "views": r["views"], "fans": r["fans"], "heat": r["heat"],
                                        "revenue": r["revenue_cents"]} for r in st["released"]],
                          "merch": [{"stock": m["stock"], "sold": m["sold"]} for m in st["merch"]]})
            continue
        elif o["op"] == "release":
            p = next(p for p in st["projects"] if p["id"] == o["id"])
            r, adv = core.release(st, p, o["how"], o["price"], 0.0)
            snaps.append({"score": r["score"], "advance": adv, "spec": r["spec"], "offers": core.publisher_offers(p)})
            continue
        elif o["op"] == "merch":
            core.add_merch(st, o["game"], o["kind"], o["qty"])
        snaps.append(None)
    return st, snaps


st, snaps = run(ops)
out = {"ops": ops, "snaps": snaps, "candidates": [core.candidates_for(s, d) for s, d in ((1, 0), (4242, 3), (99, 77))],
       "npc": core.npc_catalog(10_000.0), "titles": [core.title_for(s) for s in (1, 2, 3, 1000)],
       "final": {"earned": st["earned_cents"], "wages": st["wages_cents"], "merch": st["merch_cents"]}}
dst = ROOT / "android/app/src/test/resources/studios_expected.json"
dst.write_text(json.dumps(out, ensure_ascii=False))
print("zapisano", dst, len(ops), "operacji")
