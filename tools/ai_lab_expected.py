"""Dane dla AiLabTest (serwerownia AI offline = ta sama logika co serwer).

    cd backend && python ../tools/ai_lab_expected.py > ../android/app/src/test/resources/ai_lab_expected.json

Uruchom po każdej zmianie wzorów w backend/app/ai_lab.py albo sprzętu w mining.py, a potem dostosuj AiLab.kt,
żeby AiLabTest znowu przechodził.
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "backend"))
from app import ai_lab as A  # noqa: E402


def dev(i, model, rig=0, cfg=None, role=None):
    d = dict(id=i, model=model, rig=rig, condition=100.0, broken=False)
    if cfg:
        d["cfg"] = cfg
    if role:
        d["role"] = role
    return d


farm = {"devices": [dev(1, "ws4", role="train"), dev(2, "nx4090", 1), dev(3, "nx4080", 1),
                    dev(4, "srv4u8", cfg=dict(cpu="c16", ram="r512", net="e25", disk="d30"), role="train"),
                    *[dev(5 + i, "nv_v80", 4) for i in range(6)],
                    dev(20, "hgx8", role="serve"), *[dev(21 + i, "nv_h90", 20) for i in range(8)]]}
servers = A._servers(farm)
out = {}
out["loss"] = [A.loss(p, t) for p, t in [(1e9, 2e10), (7e9, 1.4e11), (7e10, 1.4e12)]]
out["score"] = [A.score(l) for l in out["loss"]]
out["ft_gain"] = [A.ft_gain(3.0, 15.0, 2e9, 7e9), A.ft_gain(0.0, 12.0, 5e8, 1e9)]
out["shares"] = A._shares([80.0, 86.0, 91.0, 85.0, 85.5], [0.3, 1.5, 8.0, 1.0, 1.2], ["n0", "n1", "n2", "p1", "p1"])
out["pool_train"] = A.pool(farm, servers[:2], False)
out["pool_train_fp8"] = A.pool(farm, servers[:2], True)
out["pool_serve"] = A.pool(farm, servers[2:], False, serving=True)
out["mem"] = [list(A.train_memory_ok(out["pool_train"], p, m, o)) for p, m, o in
              [(5e9, "full", False), (5e10, "full", False), (5e10, "full", True), (8e10, "lora", False)]]
out["serve_cap"] = [list(A.serve_capacity(out["pool_serve"], p, r)) for p, r in [(7e9, []), (7e10, ["quant", "spec"]), (5e11, [])]]
out["est_pre"] = A.estimate_pretrain(dict(params_b=3, tokens_b=60, dataset="code"), out["pool_train"], ["data_filter", "moe"])
lab = A._new()
lab["models"] = [dict(id=1, name="M", params=7e9, tokens=1.4e11, loss=2.1, score=80.0, skills=dict(chat=2.0, code=0.0, business=0.0))]
lab["research"] = ["rlhf"]
out["est_ft"] = A.estimate_finetune(dict(base=1, domain="chat", method="full", tokens_b=2, offload=True), out["pool_train"], lab)
print(json.dumps(out))
