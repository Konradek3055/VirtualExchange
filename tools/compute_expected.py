"""Wzorzec zgodności farmy obliczeń i hostingu: backend/app/compute.py → android test resources.

    python tools/compute_expected.py   (z katalogu głównego repozytorium)
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend"))
from app import compute  # noqa: E402

out = {"offers": [], "hosting": [], "work": []}
for seed in (1, 7, 42, 99999):
    for slot in (0, 3, 1000):
        for cap in (0, 32, 128, 3840):
            out["offers"].append({"seed": seed, "slot": slot, "cap": cap, "offers": compute.offers_for(seed, slot, cap)})
for price, ups in ((20, [True] * 30), (35, [True] * 10 + [False] * 4 + [True] * 10), (8, [True] * 20)):
    st = compute.new_state()
    st["hosting"]["plan_cents"] = price
    seq = []
    for i, up in enumerate(ups):
        cents = compute.hosting_hour(st, 128.0 if i % 7 else 96.0, up, 1.0 if i % 3 else 0.5)
        seq.append({"cents": cents, "occupied": st["hosting"]["occupied"], "reputation": st["hosting"]["reputation"]})
    out["hosting"].append({"price": price, "ups": ups, "steps": seq})
st = compute.new_state()
compute.refresh_offers(st, 5, 0.0, 128)
for o in st["offers"][:3]:
    compute.accept(st, o["id"], 0.0)
steps = []
for i in range(80):
    done, failed = compute.work(st, 128.0 * 0.9, (i + 1) * 60.0)
    steps.append({"done": [j["id"] for j in done], "failed": [j["id"] for j in failed]})
out["work"] = {"steps": steps, "earned": st["earned_cents"], "done": st["done"], "failed": st["failed"]}
path = ROOT / "android/app/src/test/resources/compute_expected.json"
path.write_text(json.dumps(out, ensure_ascii=False, separators=(",", ":")))
print(path, path.stat().st_size)
