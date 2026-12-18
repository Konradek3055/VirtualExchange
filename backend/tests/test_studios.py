"""Studia gier i animacji: zespół, projekty, wydanie, sklepy Glitch/Zanimation, merch, oceny, bezpieczeństwo."""
from decimal import Decimal
import json
import subprocess
import sys
from pathlib import Path

from fastapi.testclient import TestClient

from app import mining, studio_core as core, studios
from app.db import connect, transaction
from app.engine import set_balance
from app.main import app


def _player(c, name, usd="500000"):
    r = c.post("/auth/register", json={"username": name, "password": "haslo1234"}).json()
    with transaction() as db:
        set_balance(db, r["id"], "USD", Decimal(usd), Decimal("0"))
    return {"X-API-Key": r["api_key"]}


def _usd_total():
    with connect() as db:
        return sum(Decimal(r[0]) + Decimal(r[1]) for r in db.execute("SELECT available, locked FROM balances WHERE symbol='USD'"))


def test_core_project_quality_bugs_and_skill_growth():
    st = core.new_state(5, "Test", 0.0)
    core.refresh_candidates(st, 0.0)
    assert len(st["candidates"]) == core.CANDIDATES
    assert st["candidates"] == core.candidates_for(5, 0)
    p = core.new_project(st, "game", "shooter", "small", "Gra", 0.0)
    for i, (role, skill) in enumerate([("dev", 80.0), ("design", 70.0), ("art", 75.0), ("sound", 60.0), ("qa", 70.0)]):
        st["staff"].append({"id": 100 + i, "name": "X", "role": role, "skill": skill, "wage_cents": 0, "project": p["id"]})
    weak = core.new_state(6, "Słabe", 0.0)
    pw = core.new_project(weak, "game", "shooter", "small", "Gra", 0.0)
    for i, role in enumerate(["dev", "design", "art", "sound", "qa"]):
        weak["staff"].append({"id": 200 + i, "name": "Y", "role": role, "skill": 20.0, "wage_cents": 0, "project": pw["id"]})
    for _ in range(400):
        core.work_hour(st, 1.0)
        core.work_hour(weak, 1.0)
    assert core.progress(p) == 1.0 and core.progress(pw) == 1.0
    assert core.score_of(p) > core.score_of(pw) + 20
    assert st["staff"][0]["skill"] > 80.0 and weak["staff"][0]["skill"] > 20.0
    spec = core.spec_of(p)
    assert set(spec) == {"seed", "kind", "genre", "scope", "q", "progress", "bugs"}     # same liczby, bez kodu


def test_unfinished_release_is_penalised():
    st = core.new_state(1, "A", 0.0)
    p = core.new_project(st, "anim", "comedy", "small", "Film", 0.0)
    for a in p["need"]:
        p["done"][a] = p["need"][a] * 0.6
        p["qsum"][a] = p["done"][a] * 70.0
    early = core.score_of(p)
    for a in p["need"]:
        p["done"][a] = float(p["need"][a])
        p["qsum"][a] = p["done"][a] * 70.0
    assert core.score_of(p) - early >= 20


def test_npc_catalog_is_stable():
    a = core.npc_catalog(5000.0)
    assert a == core.npc_catalog(5000.0) and len(a) == 11
    assert all(g["id"] <= 0 and 1 <= g["score"] <= 99 for g in a)


def test_full_studio_flow_store_and_money_is_conserved():
    with TestClient(app) as c:
        a = _player(c, "studio_a")
        b = _player(c, "studio_b")
        assert c.get("/studio", headers=a).json()["studio"] is None
        bad = c.post("/studio/found", json={"name": "<script>"}, headers=a)
        assert bad.status_code == 200 and bad.json()["studio"]["name"] == "script"      # znaki specjalne wycięte
        assert c.post("/studio/found", json={"name": "Drugie"}, headers=a).status_code == 400
        mining.step(1.0)
        start = _usd_total()
        v = c.get("/studio", headers=a).json()["studio"]
        for cand in v["candidates"][:5]:
            assert c.post("/studio/hire", json={"cid": cand["cid"]}, headers=a).status_code == 200
        r = c.post("/studio/new_project", json={"kind": "game", "genre": "platformer", "scope": "small", "title": "Lis {x}"},
                   headers=a).json()
        pid = r["studio"]["projects"][0]["id"]
        assert r["studio"]["projects"][0]["title"] == "Lis x"
        for e in r["studio"]["staff"]:
            c.post("/studio/assign", json={"id": e["id"], "project": pid}, headers=a)
        assert c.post("/studio/release", json={"id": pid}, headers=a).status_code == 400        # za wcześnie
        for _ in range(400):            # random team skill: weak hires need longer (was flaky at 60 steps)
            mining.step(120.0)
            proj = c.get("/studio", headers=a).json()["studio"]["projects"]
            if proj and proj[0]["progress"] >= 1.0:
                break
        assert proj[0]["progress"] >= 1.0
        rel = c.post("/studio/release", json={"id": pid, "how": "glitch", "price_cents": 999}, headers=a).json()
        assert rel["studio"]["released"][0]["score"] >= 1 and not rel["studio"]["projects"]
        shop = c.get("/studio/store/game", headers=b).json()
        mine = shop["players"][0]
        assert mine["title"] == "Lis x" and not mine["owned"] and shop["npc"]
        assert c.post(f"/studio/store/{mine['id']}/play", json={}, headers=b).status_code == 403
        assert c.post(f"/studio/store/{mine['id']}/rate", json={"stars": 5}, headers=b).status_code == 403
        assert c.post(f"/studio/store/{mine['id']}/buy", json={}, headers=b).status_code == 200
        assert c.post(f"/studio/store/{mine['id']}/buy", json={}, headers=b).status_code == 400
        spec = c.post(f"/studio/store/{mine['id']}/play", json={}, headers=b).json()["spec"]
        assert spec["genre"] == "platformer"
        assert c.post(f"/studio/store/{mine['id']}/rate", json={"stars": 4}, headers=b).status_code == 200
        assert c.post(f"/studio/store/{mine['id']}/rate", json={"stars": 9}, headers=b).status_code == 400
        assert c.post(f"/studio/store/{mine['id']}/rate", json={"stars": 5}, headers=a).status_code == 400
        npc = shop["npc"][0]
        assert c.post(f"/studio/store/{npc['id']}/play", json={}, headers=b).json()["spec"]["kind"] == "game"
        assert c.post("/studio/store/-999999/play", json={}, headers=b).status_code == 404
        assert c.post("/studio/merch", json={"game": pid, "kind": "shirt", "qty": 100}, headers=a).status_code == 200
        for _ in range(24):
            mining.step(60.0)
        st = c.get("/studio", headers=a).json()["studio"]
        assert st["released"][0]["units"] > 0 and st["earned_cents"] > 0 and st["wages_cents"] > 0
        assert st["released"][0]["player_sales"] == 1 and st["released"][0]["rating_n"] == 1
        assert _usd_total() == start


def test_strike_when_broke_and_limits():
    with TestClient(app) as c:
        a = _player(c, "studio_c", usd="20100")
        c.post("/studio/found", json={"name": "Biedne"}, headers=a)
        v = c.get("/studio", headers=a).json()["studio"]
        for cand in v["candidates"]:
            c.post("/studio/hire", json={"cid": cand["cid"]}, headers=a)
        v = c.get("/studio", headers=a).json()["studio"]
        assert len(v["staff"]) == core.LEVELS[0]["staff"]
        r = c.post("/studio/new_project", json={"kind": "anim", "genre": "fairy", "scope": "medium", "title": "Bajka"}, headers=a).json()
        pid = r["studio"]["projects"][0]["id"]
        for e in r["studio"]["staff"]:
            c.post("/studio/assign", json={"id": e["id"], "project": pid}, headers=a)
        for _ in range(10):
            mining.step(60.0)
        st = c.get("/studio", headers=a).json()["studio"]
        assert st["strike"] is True
        done = sum(x["done"] for x in st["projects"][0]["areas"])
        mining.step(60.0)
        st2 = c.get("/studio", headers=a).json()["studio"]
        assert sum(x["done"] for x in st2["projects"][0]["areas"]) == done
        assert c.post("/studio/new_project", json={"kind": "game", "genre": "x", "scope": "small", "title": "A"},
                      headers=a).status_code == 400
        assert c.post("/studio/upgrade", json={}, headers=a).status_code == 400


def test_ollama_is_optional_and_sanitised(monkeypatch):
    assert studios._ollama("x") == ""
    monkeypatch.setenv("VE_OLLAMA_URL", "http://127.0.0.1:9")       # nic tam nie słucha → szablon
    assert studios.suggest_title("game", "shooter")


def test_studios_kotlin_parity_data_is_current(tmp_path):
    """android/.../studios_expected.json musi pochodzić z obecnego studio_core.py (python tools/studios_expected.py)."""
    import subprocess, sys, json
    from pathlib import Path
    root = Path(__file__).resolve().parents[2]
    path = root / "android/app/src/test/resources/studios_expected.json"
    before = path.read_text()
    subprocess.run([sys.executable, str(root / "tools/studios_expected.py")], check=True, capture_output=True)
    after = path.read_text()
    if after != before:
        path.write_text(before)
    assert json.loads(after) == json.loads(before), "uruchom: python tools/studios_expected.py"
