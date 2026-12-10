"""Laboratorium AI: klaster z kopalni, prawa skalowania, pamięć kart, rynek API."""
import math
from decimal import Decimal as D

from app import ai_lab, mining, production
from app.db import connect, transaction
from app.engine import get_balance, set_balance


def _player(client, name, usd="500000"):
    acc = client.post("/accounts", json={"username": name}).json()
    with transaction() as db:
        set_balance(db, acc["id"], "USD", D(usd), D("0"))
    return acc, {"X-API-Key": acc["api_key"]}


def _ai_rig(client, h, rig="rig6p", card="nx3070", n=4, location="garage"):
    if location:
        assert client.post("/mining/location", json={"location": location}, headers=h).status_code == 200
    v = client.post("/mining/buy", json={"model": rig}, headers=h).json()
    rig_id = max(d["id"] for d in v["devices"] if d["kind"] == "rig")
    v = client.post("/mining/buy", json={"model": card, "qty": n}, headers=h).json()
    assert client.post("/mining/coin", json={"device": rig_id, "coin": "AI"}, headers=h).status_code == 200
    mining.step(5.0)
    return rig_id


def test_scaling_law_rewards_data_and_size():
    small, big = ai_lab.loss(1e8, 2e9), ai_lab.loss(7e9, 1.4e11)
    assert 3.2 < small < 3.5 and 2.1 < big < 2.3
    assert ai_lab.score(big) > ai_lab.score(small) > 0
    # Przy tym samym budżecie (6·N·D) model zbliżony do optimum Chinchilli (~20 tokenów/param) wypada lepiej
    # niż za duży, niedouczony model.
    budget = 6 * 1e9 * 2e10
    optimal = ai_lab.loss(1e9, 2e10)
    oversized = ai_lab.loss(1e10, budget / 6 / 1e10)
    assert optimal < oversized


def test_ai_mode_builds_cluster_and_risers_scale_badly(client):
    _, h = _player(client, "badacz")
    _ai_rig(client, h, n=6)
    cl = client.get("/ai", headers=h).json()["cluster"]
    assert cl["cards"] == 6 and cl["vram_gb"] == 48 and cl["fabric"] == "risers"
    single = 40.0 * ai_lab.MFU["consumer"]
    # 6 kart na riserach x1 daje znacznie mniej niż 6× jedna karta
    assert single < cl["tflops_eff"] < 6 * single * 0.6
    # Karty w trybie AI nie kopią
    v = client.get("/mining", headers=h).json()
    assert all(c["player_hash"] == 0 for c in v["coins"])


def test_server_with_nvlink_scales_and_sxm_needs_server(client):
    acc, h = _player(client, "centrum", usd="1000000")
    assert client.post("/mining/location", json={"location": "warehouse"}, headers=h).status_code == 200
    v = client.post("/mining/buy", json={"model": "rig6p"}, headers=h).json()
    rig = max(d["id"] for d in v["devices"] if d["kind"] == "rig")
    v = client.post("/mining/buy", json={"model": "nv_h90"}, headers=h).json()
    card = max(d["id"] for d in v["devices"] if d["model"] == "nv_h90")
    assert next(d for d in v["devices"] if d["id"] == card)["rig"] == 0           # nie trafiła do ramy górniczej
    r = client.post("/mining/install", json={"device": card, "rig": rig}, headers=h)
    assert r.status_code == 400 and "SXM" in r.json()["detail"]
    v = client.post("/mining/buy", json={"model": "srv8"}, headers=h).json()
    srv = max(d["id"] for d in v["devices"] if d["model"] == "srv8")
    assert client.post("/mining/install", json={"device": card, "rig": srv}, headers=h).status_code == 200
    v = client.post("/mining/buy", json={"model": "nv_h90", "qty": 3}, headers=h).json()
    assert client.post("/mining/coin", json={"device": srv, "coin": "AI"}, headers=h).status_code == 200
    mining.step(5.0)
    cl = client.get("/ai", headers=h).json()["cluster"]
    assert cl["cards"] == 4 and cl["fabric"] == "nvlink" and cl["vram_gb"] == 376
    assert cl["tflops_eff"] > 4 * 990 * ai_lab.MFU["pro"] * 0.9                 # prawie liniowo
    assert cl["max_params"] > 15e9


def test_train_respects_memory_and_finishes_with_score(client):
    acc, h = _player(client, "trener")
    _ai_rig(client, h, n=6)
    # 6×8 GB nie zmieści 7 mld parametrów (potrzeba ok. 140 GB)
    r = client.post("/ai/train", json={"name": "Za duży", "params_b": 7, "tokens_b": 140, "dataset": "web"}, headers=h)
    assert r.status_code == 400 and "pamięci" in r.json()["detail"]
    est = client.post("/ai/estimate", json={"params_b": 0.05, "tokens_b": 1, "dataset": "code"}, headers=h).json()
    assert est["fits"] and est["hours"] > 0 and math.isclose(est["flops"], 6 * 5e7 * 1e9)
    usd = get_balance(connect(), acc["id"], "USD")[0]
    v = client.post("/ai/train", json={"name": "Mały", "params_b": 0.05, "tokens_b": 1, "dataset": "code"}, headers=h).json()
    assert v["job"]["name"] == "Mały"
    assert get_balance(connect(), acc["id"], "USD")[0] == usd - D(str(est["data_cost"]))
    assert client.post("/ai/train", json={"name": "Drugi", "params_b": 0.05, "tokens_b": 1}, headers=h).status_code == 400
    for _ in range(400):
        mining.step(30.0)
        if not client.get("/ai", headers=h).json()["job"]:
            break
    v = client.get("/ai", headers=h).json()
    assert v["job"] is None and v["models"][0]["name"] == "Mały" and v["models"][0]["score"] == est["score"]


def test_deployed_model_earns_from_households_and_competes(client):
    acc, h = _player(client, "apiowiec")
    _ai_rig(client, h, n=6)
    with transaction() as db:
        lab = ai_lab._new()
        lab["models"] = [dict(id=1, name="Gotowy", params=1e9, tokens=2e10, dataset="web", loss=2.6, score=60.0,
                              trained_hours=1, created="", deployed=False, price=1.0, served_tokens=0.0, revenue=0.0)]
        ai_lab._save(db, acc["id"], lab)
        hh = production.households(db)
        set_balance(db, hh, "USD", D("1000000"), D("0"))
    assert client.post("/ai/deploy", json={"model": 1, "price": 0.8}, headers=h).status_code == 200
    before = get_balance(connect(), acc["id"], "USD")[0]
    for _ in range(6):
        mining.step(60.0)
    v = client.get("/ai", headers=h).json()
    m = v["models"][0]
    assert m["deployed"] and m["revenue"] > 0 and v["last_hour"]["share"] > 0
    mine = [o for o in v["market"] if o.get("mine")]
    assert len(mine) == 1 and mine[0]["name"] == "Gotowy"
    # Przychód API trafił na konto (prąd kart idzie w przeciwną stronę, więc porównujemy z przychodem modelu)
    assert v["revenue_total"] == m["revenue"]
    assert get_balance(connect(), acc["id"], "USD")[0] > before - D("1000")
    # Droższy model przy tej samej jakości ma mniejszy udział
    assert client.post("/ai/deploy", json={"model": 1, "price": 50}, headers=h).status_code == 200
    share_cheap = v["last_hour"]["share"]
    mining.step(60.0)
    assert client.get("/ai", headers=h).json()["last_hour"]["share"] < share_cheap


def test_ai_errors_are_clear(client):
    _, h = _player(client, "bezklastra")
    r = client.post("/ai/train", json={"name": "X1", "params_b": 0.1, "tokens_b": 2}, headers=h)
    assert r.status_code == 400 and "AI" in r.json()["detail"]
    assert client.post("/ai/train", json={"name": "X1", "params_b": "abc", "tokens_b": 2}, headers=h).status_code == 400
    assert client.post("/ai/train", json={"name": "X1", "params_b": 1e9, "tokens_b": 2}, headers=h).status_code == 400
    assert client.post("/ai/nieznane", json={}, headers=h).status_code == 404
    assert client.get("/ai").status_code == 401


def _deployed_model(acc_id, name="Gotowy", score=60.0):
    with transaction() as db:
        ai_lab.init_tables(db)
        lab = ai_lab._new()
        lab["seq"] = 1
        lab["models"] = [dict(id=1, name=name, params=1e9, tokens=2e10, dataset="web", loss=2.6, score=score,
                              trained_hours=1, created="", deployed=True, price=1.0, served_tokens=0.0, revenue=0.0)]
        ai_lab._save(db, acc_id, lab)


def test_selling_hardware_stops_training_and_serving(client):
    acc, h = _player(client, "sprzedawca")
    _ai_rig(client, h, n=6)
    client.post("/ai/train", json={"name": "Duży", "params_b": 0.76, "tokens_b": 15, "dataset": "web"}, headers=h)
    mining.step(60.0)
    done = client.get("/ai", headers=h).json()["job"]["flops_done"]
    assert done > 0
    for d in client.get("/mining", headers=h).json()["devices"]:
        if d["kind"] == "gpu":
            client.post("/mining/sell", json={"device": d["id"]}, headers=h)
    for d in client.get("/mining", headers=h).json()["devices"]:
        client.post("/mining/sell", json={"device": d["id"]}, headers=h)
    assert client.get("/mining", headers=h).json()["devices"] == []
    for _ in range(3):
        mining.step(60.0)
    v = client.get("/ai", headers=h).json()
    assert v["cluster"] == {} and v["job"]["flops_done"] == done


def test_idle_cards_draw_little_power_until_lab_works(client):
    acc, h = _player(client, "oszczedny")
    rig = _ai_rig(client, h, n=6)
    idle = next(d for d in client.get("/mining", headers=h).json()["devices"] if d["id"] == rig)["unit_watts"]
    client.post("/ai/train", json={"name": "Pracuś", "params_b": 0.125, "tokens_b": 2.5, "dataset": "web"}, headers=h)
    mining.step(5.0)
    busy = next(d for d in client.get("/mining", headers=h).json()["devices"] if d["id"] == rig)["unit_watts"]
    assert busy > 3 * idle


def test_api_money_is_conserved_and_capped_by_households(client):
    accs = []
    for i in range(3):
        acc, h = _player(client, f"lab{i}")
        _ai_rig(client, h, n=6)
        _deployed_model(acc["id"], name=f"M{i}")
        accs.append(acc["id"])
    with transaction() as db:
        hh = production.households(db)
        set_balance(db, hh, "USD", D("0.05"), D("0"))        # prawie pusta kasa gospodarstw
    with transaction() as db:
        revenue = ai_lab.step(db, {a: mining._farm(db, a) for a in accs}, 1.0, 600.0, "t")
        assert get_balance(db, hh, "USD")[0] >= 0
        assert D(str(round(sum(revenue.values()), 2))) <= D("0.05")
    with transaction() as db:
        set_balance(db, hh, "USD", D("100000"), D("0"))
        before = sum(get_balance(db, a, "USD")[0] for a in accs) + get_balance(db, hh, "USD")[0]
        ai_lab.step(db, {a: mining._farm(db, a) for a in accs}, 1.0, 600.0, "t")
        after = sum(get_balance(db, a, "USD")[0] for a in accs) + get_balance(db, hh, "USD")[0]
        assert before == after
        assert get_balance(db, hh, "USD")[0] < D("100000")


def test_others_cannot_touch_my_model_and_huge_numbers_are_rejected(client):
    owner, _ = _player(client, "wlasciciel")
    _deployed_model(owner["id"])
    _, h2 = _player(client, "intruz")
    assert client.post("/ai/undeploy", json={"model": 1}, headers=h2).status_code == 404
    assert client.post("/ai/delete", json={"model": 1}, headers=h2).status_code == 404
    with connect() as db:
        assert ai_lab._lab(db, owner["id"])["models"][0]["deployed"]
    r = client.post("/ai/estimate", content='{"params_b": 1' + "0" * 400 + ', "tokens_b": 2}',
                    headers={**h2, "Content-Type": "application/json"})
    assert r.status_code == 400
