"""Serwerownia AI: budowa serwerów, wspólne karty z kopalnią, trening, dostrajanie, badania, rynek, asystent, prąd."""
import json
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


def _ai(client, h, op, **body):
    r = client.post(f"/ai/{op}", json=body, headers=h)
    assert r.status_code == 200, r.json()
    return r.json()


def _server(client, h, model="ws4", card="nx4090", n=4, role="train", **cfg):
    v = _ai(client, h, "buy_server", model=model, **cfg)
    sid = max(s["id"] for s in v["servers"])
    if n:
        v = _ai(client, h, "buy_cards", model=card, qty=n, server=sid)
    if role != "train":
        v = _ai(client, h, "role", server=sid, role=role)
    return sid, v


def _usd(acc_id):
    return get_balance(connect(), acc_id, "USD")[0]


def _run_until_idle(client, h, steps=600, minutes=60.0):
    for _ in range(steps):
        mining.step(minutes)
        if not client.get("/ai", headers=h).json()["job"]:
            return
    raise AssertionError("zadanie się nie skończyło")


def test_scaling_law_rewards_data_and_size():
    small, big = ai_lab.loss(1e8, 2e9), ai_lab.loss(7e9, 1.4e11)
    assert 3.2 < small < 3.5 and 2.1 < big < 2.3
    assert ai_lab.score(big) > ai_lab.score(small) > 0
    # Przy tym samym budżecie model zbliżony do optimum Chinchilli (~20 tokenów/param) wypada lepiej niż za duży.
    budget = 6 * 1e9 * 2e10
    assert ai_lab.loss(1e9, 2e10) < ai_lab.loss(1e10, budget / 6 / 1e10)
    # Dostrajanie: malejące zyski i limit.
    a = ai_lab.ft_gain(0, 12, 1e8, 1e9)
    b = ai_lab.ft_gain(0, 12, 1e10, 1e9)
    assert 0 < a < b <= 12


def test_server_is_built_from_parts_and_lives_outside_the_mine(client):
    acc, h = _player(client, "budowniczy")
    before = _usd(acc["id"])
    v = _ai(client, h, "buy_server", model="srv4u8", cpu="c2x96", ram="r2t", net="ib400", disk="d120")
    s = v["servers"][0]
    assert s["cfg"] == dict(cpu="c2x96", ram="r2t", net="ib400", disk="d120") and s["role"] == "train"
    parts = mining.cfg_value(s["cfg"])
    spent = before - _usd(acc["id"])
    assert spent >= D(str(parts + mining.HW["srv4u8"]["price"])) - D("0.01")
    # W kopalni nie ma serwerów, nie da się ich tam kupić ani nimi sterować.
    m = client.get("/mining", headers=h).json()
    assert all(d["kind"] != "server" for d in m["devices"]) and all(x["kind"] != "server" for x in m["shop"])
    r = client.post("/mining/buy", json={"model": "ws4"}, headers=h)
    assert r.status_code == 400 and "Serwerowni" in r.json()["detail"]
    r = client.post("/mining/sell", json={"device": s["id"]}, headers=h)
    assert r.status_code == 400
    # Wymiana części: płaci się nową, za starą wraca 40%.
    cash = _usd(acc["id"])
    v = _ai(client, h, "configure", server=s["id"], slot="disk", part="d4")
    assert v["servers"][0]["cfg"]["disk"] == "d4"
    assert _usd(acc["id"]) == cash - D("350") + D(str(round(9000 * 0.4, 2)))
    assert client.post("/ai/configure", json={"server": s["id"], "slot": "disk", "part": "c16"}, headers=h).status_code == 400


def test_cards_are_shared_with_the_mine_and_fit_rules(client):
    acc, h = _player(client, "karciarz", usd="2000000")
    ws, _ = _server(client, h, n=0)
    # Karta z magazynu kopalni trafia do serwera i znika z widoku kopalni.
    client.post("/mining/buy", json={"model": "nx3080"}, headers=h)
    card = next(d for d in client.get("/mining", headers=h).json()["devices"] if d["model"] == "nx3080")
    assert card["rig"] == 0
    v = _ai(client, h, "install", card=card["id"], server=ws)
    assert v["servers"][0]["cards"][0]["id"] == card["id"]
    assert all(d["id"] != card["id"] for d in client.get("/mining", headers=h).json()["devices"])
    r = client.post("/mining/sell", json={"device": card["id"]}, headers=h)
    assert r.status_code == 400 and "Serwerowni" in r.json()["detail"]
    v = _ai(client, h, "uninstall", card=card["id"])
    assert any(c["id"] == card["id"] for c in v["storage_cards"])
    # SXM tylko w HGX, a HGX tylko SXM.
    r = client.post("/ai/buy_cards", json={"model": "nv_h90", "qty": 1, "server": ws}, headers=h)
    assert r.status_code == 400 and "SXM" in r.json()["detail"]
    hgx, _ = _server(client, h, model="hgx8", n=0)
    r = client.post("/ai/buy_cards", json={"model": "nx4090", "qty": 1, "server": hgx}, headers=h)
    assert r.status_code == 400 and "SXM" in r.json()["detail"]
    r = client.post("/ai/buy_cards", json={"model": "nx4090", "qty": 5, "server": ws}, headers=h)
    assert r.status_code == 400                          # ws4 ma 4 gniazda
    # Karty kupione bez serwera lądują w magazynie, nie w ramie górniczej.
    client.post("/mining/buy", json={"model": "rig6"}, headers=h)
    v = _ai(client, h, "buy_cards", model="nx3070", qty=2)
    assert sum(1 for c in v["storage_cards"] if c["model"] == "nx3070") == 2
    # Biuro mieści 2 serwery.
    r = client.post("/ai/buy_server", json={"model": "ws4"}, headers=h)
    assert r.status_code == 400 and "mieści" in r.json()["detail"]


def test_pools_scale_by_interconnect_cpu_and_network(client):
    acc, h = _player(client, "skalowanie", usd="3000000")
    _ai(client, h, "location", location="colo")
    pcie, _ = _server(client, h, model="srv4u8", card="nv_v80", n=8, cpu="c64")
    v = client.get("/ai", headers=h).json()
    one = 312 * ai_lab.MFU["pro"]
    pcie_eff = v["train_pool"]["tflops_eff"]
    assert 8 * one * 0.4 < pcie_eff < 8 * one * 0.6          # PCIe: wyraźne straty
    hgx, _ = _server(client, h, model="hgx8", card="nv_h90", n=8, role="serve")
    s = next(x for x in client.get("/ai", headers=h).json()["servers"] if x["id"] == hgx)
    assert s["tflops_eff"] > 8 * 990 * ai_lab.MFU["pro"] * 0.75   # NVLink: prawie liniowo
    # Za słaby procesor nie nadąża z danymi dla 8 kart.
    v = _ai(client, h, "configure", server=pcie, slot="cpu", part="c16")
    assert v["train_pool"]["cpu_limited"] and v["train_pool"]["tflops_eff"] < pcie_eff
    # Dwa serwery treningowe: zysk zależy od sieci.
    _ai(client, h, "role", server=hgx, role="train")
    slow = client.get("/ai", headers=h).json()["train_pool"]
    _ai(client, h, "configure", server=pcie, slot="net", part="ib400")
    fast = client.get("/ai", headers=h).json()["train_pool"]
    assert slow["servers"] == 2 and slow["net_scale"] < fast["net_scale"] < 1.0
    assert fast["tflops_eff"] > slow["tflops_eff"]
    # Dołożenie słabego serwera nigdy nie zmniejsza mocy grupy.
    hgx_alone = 0.0
    _ai(client, h, "role", server=pcie, role="off")
    hgx_alone = client.get("/ai", headers=h).json()["train_pool"]["tflops_eff"]
    weak, _ = _server(client, h, model="ws4", card="nx2060", n=1)
    both = client.get("/ai", headers=h).json()["train_pool"]
    assert both["servers"] == 2 and both["tflops_eff"] >= hgx_alone


def test_pretrain_respects_memory_offload_disk_and_finishes(client):
    acc, h = _player(client, "trener")
    _server(client, h, n=4, ram="r512")                         # 4×24 GB, 512 GB RAM, dysk 4 TB
    r = client.post("/ai/train", json={"name": "Za duży", "params_b": 7, "tokens_b": 140}, headers=h)
    assert r.status_code == 400 and "pamięci kart" in r.json()["detail"]
    est = _ai(client, h, "estimate", params_b=7, tokens_b=140, offload=True)
    assert est["ok"] and est["hours"] > 0
    no_off = _ai(client, h, "estimate", params_b=6, tokens_b=120)
    assert not no_off["ok"]
    r = client.post("/ai/train", json={"name": "Dużo danych", "params_b": 1, "tokens_b": 1000}, headers=h)
    assert r.status_code == 400 and "TB" in r.json()["detail"]
    est = _ai(client, h, "estimate", params_b=0.05, tokens_b=1, dataset="code")
    assert est["ok"] and math.isclose(est["flops"], 6 * 5e7 * 1e9)
    cash = _usd(acc["id"])
    v = _ai(client, h, "train", name="Mały", params_b=0.05, tokens_b=1, dataset="code")
    assert v["job"]["name"] == "Mały" and _usd(acc["id"]) == cash - D(str(est["data_cost"]))
    assert client.post("/ai/train", json={"name": "Drugi", "params_b": 0.05, "tokens_b": 1}, headers=h).status_code == 400
    _run_until_idle(client, h, minutes=30.0)
    v = client.get("/ai", headers=h).json()
    assert v["models"][0]["name"] == "Mały" and v["models"][0]["score"] == est["score"]


def test_license_finetune_and_research(client):
    acc, h = _player(client, "dostrajacz", usd="1000000")
    _server(client, h, n=4)
    cash = _usd(acc["id"])
    v = _ai(client, h, "license", open="open8b")
    base = v["models"][0]
    assert base["origin"] == "open" and _usd(acc["id"]) == cash - D("18000")
    # Pełne dostrajanie 8B nie mieści się w 96 GB, LoRA tak.
    full = _ai(client, h, "estimate_ft", base=base["id"], domain="code", method="full", tokens_b=1)
    lora = _ai(client, h, "estimate_ft", base=base["id"], domain="code", method="lora", tokens_b=1)
    assert not full["ok"] and lora["ok"] and 0 < lora["skill_after"] <= 12
    _ai(client, h, "finetune", name="Koder-8B", base=base["id"], domain="code", method="lora", tokens_b=1)
    _run_until_idle(client, h)
    m = client.get("/ai", headers=h).json()["models"][0]
    assert m["name"] == "Koder-8B" and m["skills"]["code"] == lora["skill_after"] and m["score"] == base["score"]
    # Badanie: płatne z góry, liczone na serwerach, z wymaganiami.
    r = client.post("/ai/research", json={"research": "spec"}, headers=h)
    assert r.status_code == 400 and "Najpierw" in r.json()["detail"]
    cash = _usd(acc["id"])
    _ai(client, h, "research", research="quant")
    assert _usd(acc["id"]) == cash - D("9000")
    _run_until_idle(client, h)
    v = client.get("/ai", headers=h).json()
    assert next(r for r in v["research"] if r["id"] == "quant")["done"]
    assert next(r for r in v["research"] if r["id"] == "spec")["available"]


def test_quantization_lets_a_bigger_model_serve(client):
    acc, h = _player(client, "kwant")
    _server(client, h, card="nx3070", n=2, role="serve")            # 16 GB do serwowania
    v = _ai(client, h, "license", open="open8b")
    m = v["models"][0]
    assert m["capacity_tokens_hour"] == 0 and "pamięci" in m["serve_note"]
    with transaction() as db:
        lab = ai_lab._lab(db, acc["id"])
        lab["research"].append("quant")
        ai_lab._save(db, acc["id"], lab)
    m = client.get("/ai", headers=h).json()["models"][0]
    assert m["capacity_tokens_hour"] > 0 and m["quality"]["chat"] == m["score"] - 0.5


def _deployed(acc_id, score=80.0, skills=None, params=1e9):
    with transaction() as db:
        ai_lab.init_tables(db)
        lab = ai_lab._lab(db, acc_id)
        lab["seq"] += 1
        lab["models"].insert(0, dict(id=lab["seq"], name=f"Model{acc_id}", params=params, tokens=2e10, origin="pretrain",
                                     dataset="web", loss=2.4, score=score, skills=skills or dict(chat=0.0, code=0.0, business=0.0),
                                     trained_hours=1, created="", deployed=True, price=1.0, served_tokens=0.0, revenue=0.0))
        ai_lab._save(db, acc_id, lab)
        return lab["seq"]


def _total_usd(ids):
    with connect() as db:
        return sum(get_balance(db, i, "USD")[0] for i in ids)


def test_api_market_pays_from_households_and_conserves_money(client):
    accs = []
    for i in range(3):
        acc, h = _player(client, f"api{i}")
        _server(client, h, n=4, role="serve")
        _deployed(acc["id"], score=80.0 + i)
        accs.append(acc["id"])
    with transaction() as db:
        hh = production.households(db)
        power = mining._system_account(db, mining.POWER_ACCOUNT)
        set_balance(db, hh, "USD", D("100000"), D("0"))
    before = _total_usd(accs + [hh, power])
    with transaction() as db:
        revenue = ai_lab.step(db, {a: mining._farm(db, a) for a in accs}, 1.0, 600.0, "t")
    assert sum(revenue.values()) > 0
    assert _total_usd(accs + [hh, power]) == before                   # przychód z gospodarstw, prąd do sieci
    with connect() as db:
        assert get_balance(db, hh, "USD")[0] < D("100000")
        lab = ai_lab._lab(db, accs[2])
    assert lab["models"][0]["revenue"] > 0 and lab["dc"]["bill_hour"] > 0
    # Prawie pusta kasa gospodarstw: wypłaty nie przekraczają tego, co mają.
    with transaction() as db:
        set_balance(db, hh, "USD", D("0.05"), D("0"))
    with transaction() as db:
        revenue = ai_lab.step(db, {a: mining._farm(db, a) for a in accs}, 1.0, 600.0, "t")
        assert get_balance(db, hh, "USD")[0] >= 0 and D(str(round(sum(revenue.values()), 2))) <= D("0.05")


def test_cheaper_and_better_models_win_share(client):
    acc, h = _player(client, "cennik")
    _server(client, h, n=4, role="serve")
    mid = _deployed(acc["id"], score=85.0)
    with transaction() as db:
        set_balance(db, production.households(db), "USD", D("1000000"), D("0"))
    mining.step(60.0)
    share_cheap = client.get("/ai", headers=h).json()["models"][0]["last_share"]["chat"]
    _ai(client, h, "deploy", model=mid, price=40)
    mining.step(60.0)
    share_dear = client.get("/ai", headers=h).json()["models"][0]["last_share"]["chat"]
    assert 0 < share_dear < share_cheap
    # Dostrojony do kodu model ma większy udział w segmencie kodu niż w czacie.
    acc2, h2 = _player(client, "koder")
    _server(client, h2, n=4, role="serve")
    _deployed(acc2["id"], score=85.0, skills=dict(chat=0.0, code=12.0, business=0.0))
    mining.step(60.0)
    s = client.get("/ai", headers=h2).json()["models"][0]["last_share"]
    assert s["code"] > s["chat"]


def test_assistant_cuts_wages_in_own_companies(client):
    acc, h = _player(client, "szef")
    _server(client, h, n=4, role="serve")
    mid = _deployed(acc["id"], score=88.0, skills=dict(chat=0.0, code=0.0, business=8.0))
    _ai(client, h, "undeploy", model=mid)
    _ai(client, h, "assist", model=mid)
    with transaction() as db:
        production.init_tables(db)
        db.execute("INSERT INTO player_companies(owner_id, name, state, created_at) VALUES(?,?,?,?)",
                   (acc["id"], "Firma AI", json.dumps({"network": {"nodes": [{"id": 1}]}, "employees": 20}), 0))
    mining.step(60.0)
    a = client.get("/ai", headers=h).json()["assist"]
    assert a["employees"] == 20 and a["coverage"] == 1.0
    assert math.isclose(a["discount"], 0.2 * min(1.0, (96 - 70) / 25), rel_tol=1e-3)
    with connect() as db:
        assert ai_lab.wage_discounts(db)[acc["id"]] == a["discount"]
    _ai(client, h, "assist", model=0)
    with connect() as db:
        assert acc["id"] not in ai_lab.wage_discounts(db)


def test_power_limit_bills_and_no_money(client):
    acc, h = _player(client, "pradozerny", usd="2000000")
    hgx, v = _server(client, h, model="hgx8", card="nv_h90", n=8)
    # 8×700 W nie zmieści się w biurowych 4 kW.
    mining.step(5.0)
    v = client.get("/ai", headers=h).json()
    assert v["servers"][0]["status"] == "Za mało mocy w serwerowni" and not v["train_pool"]
    _ai(client, h, "location", location="colo")
    mining.step(5.0)
    v = client.get("/ai", headers=h).json()
    assert v["servers"][0]["status"] == "Trening" and v["train_pool"]["cards"] == 8
    assert v["dc"]["bill_hour"] > 0 and v["dc"]["it_kw"] < v["servers"][0]["nameplate_kw"]   # bezczynne karty
    _ai(client, h, "research", research="data_filter")
    mining.step(5.0)
    busy = client.get("/ai", headers=h).json()["dc"]
    assert busy["it_kw"] > v["dc"]["it_kw"] * 2.5
    # Bez pieniędzy serwery stają, a zadanie nie postępuje.
    with transaction() as db:
        set_balance(db, acc["id"], "USD", D("0"), D("0"))
    done = client.get("/ai", headers=h).json()["job"]["flops_done"]
    mining.step(5.0)
    v = client.get("/ai", headers=h).json()
    assert v["dc"]["no_power"] and v["job"]["flops_done"] == done


def test_selling_server_returns_cards_and_stops_training(client):
    acc, h = _player(client, "sprzedawca")
    sid, _ = _server(client, h, n=4)
    _ai(client, h, "train", name="Duży", params_b=0.76, tokens_b=15)
    mining.step(60.0)
    done = client.get("/ai", headers=h).json()["job"]["flops_done"]
    assert done > 0
    cash = _usd(acc["id"])
    v = _ai(client, h, "sell_server", server=sid)
    assert not v["servers"] and len(v["storage_cards"]) == 4 and _usd(acc["id"]) > cash
    for _ in range(3):
        mining.step(60.0)
    v = client.get("/ai", headers=h).json()
    assert v["job"]["flops_done"] == done and v["job"]["stalled"]


def test_old_saves_are_migrated(client):
    acc, h = _player(client, "weteran")
    with transaction() as db:
        mining.init_tables(db)
        farm = mining._new_farm()
        farm["seq"] = 3
        farm["devices"] = [
            dict(id=1, model="srv8", rig=0, installed=True, condition=100.0, mode="std", coin="AI", broken=False, hours=0.0),
            dict(id=2, model="nv_h90", rig=1, installed=False, condition=100.0, mode="std", coin="", broken=False, hours=0.0),
            dict(id=3, model="rig6", rig=0, installed=True, condition=100.0, mode="std", coin="AI", broken=False, hours=0.0),
        ]
        mining._save_farm(db, acc["id"], farm)
        ai_lab.init_tables(db)
        db.execute("INSERT INTO ai_labs(account_id,state) VALUES(?,?)", (acc["id"], json.dumps(dict(
            seq=1, job=None, models=[dict(id=1, name="Stary", params=1e8, tokens=2e9, dataset="web", loss=3.3, score=12.0,
                                          trained_hours=1, created="", deployed=False, price=1.0, served_tokens=0.0, revenue=0.0)],
            revenue_total=0.0, last_hour=None, events=[]))))
    mining.step(5.0)
    v = client.get("/ai", headers=h).json()
    assert v["servers"][0]["model"] == "hgx8" and v["servers"][0]["cards"][0]["model"] == "nv_h90"
    assert v["models"][0]["skills"] == dict(chat=0.0, code=0.0, business=0.0)
    rig = next(d for d in client.get("/mining", headers=h).json()["devices"] if d["id"] == 3)
    assert rig["coin"] == ""


def test_others_cannot_touch_my_things_and_bad_input_is_rejected(client):
    owner, oh = _player(client, "wlasciciel")
    sid, _ = _server(client, oh, n=1)
    mid = _deployed(owner["id"])
    _, h2 = _player(client, "intruz")
    for op, body in [("undeploy", {"model": mid}), ("delete", {"model": mid}), ("role", {"server": sid, "role": "off"}),
                     ("sell_server", {"server": sid}), ("configure", {"server": sid, "slot": "cpu", "part": "c64"})]:
        assert client.post(f"/ai/{op}", json=body, headers=h2).status_code == 404, op
    with connect() as db:
        assert ai_lab._lab(db, owner["id"])["models"][0]["deployed"]
    r = client.post("/ai/estimate", content='{"params_b": 1' + "0" * 400 + ', "tokens_b": 2}',
                    headers={**h2, "Content-Type": "application/json"})
    assert r.status_code == 400
    for body in [{"params_b": "abc", "tokens_b": 2}, {"params_b": -1, "tokens_b": 2}, {"params_b": 1, "tokens_b": 2, "dataset": "x"}]:
        assert client.post("/ai/estimate", json=body, headers=h2).status_code == 400
    assert client.post("/ai/deploy", json={"model": mid, "price": 0}, headers=oh).status_code == 400
    assert client.post("/ai/nieznane", json={}, headers=h2).status_code == 404
    assert client.get("/ai").status_code == 401


def test_cloudflare_ip_is_trusted_only_in_tunnel_mode(monkeypatch):
    from types import SimpleNamespace
    from app.main import client_ip

    def conn(host, cf):
        return SimpleNamespace(client=SimpleNamespace(host=host), headers={"cf-connecting-ip": cf})

    monkeypatch.delenv("VE_PROXY", raising=False)
    assert client_ip(conn("127.0.0.1", "203.0.113.7")) == "127.0.0.1"
    monkeypatch.setenv("VE_PROXY", "cloudflare")
    assert client_ip(conn("127.0.0.1", "203.0.113.7")) == "203.0.113.7"
    assert client_ip(conn("198.51.100.1", "203.0.113.7")) == "198.51.100.1"     # nie od lokalnego cloudflared
    assert client_ip(conn("127.0.0.1", "nie-adres")) == "127.0.0.1"


def test_review_regressions(client):
    """Błędy z przeglądu: migracja nie daje darmowych pieniędzy, asystent ma pierwszeństwo, łączna pamięć modeli,
    kopie modelu nie mnożą udziału, karta do sprzedanego serwera trafia do magazynu, złe dane = 400."""
    acc, h = _player(client, "regresja", usd="3000000")
    # Migracja srv8: odkup części 0, odsprzedaż w granicach dawnej wartości.
    with transaction() as db:
        mining.init_tables(db)
        farm = mining._farm(db, acc["id"])
        farm["seq"] = 1
        farm["devices"] = [dict(id=1, model="srv8", rig=0, installed=True, condition=100.0, mode="std", coin="AI",
                                broken=False, hours=0.0)]
        mining._save_farm(db, acc["id"], farm)
    cash = _usd(acc["id"])
    for slot, part in [("cpu", "c16"), ("ram", "r128"), ("net", "e25"), ("disk", "d4")]:
        _ai(client, h, "configure", server=1, slot=slot, part=part)
    spent = cash - _usd(acc["id"])
    assert spent == D(str(600 + 450 + 300 + 350))                     # bez odkupu nieopłaconych części
    srv = client.get("/ai", headers=h).json()["servers"][0]
    assert srv["resale"] <= (9000 + 600 + 450 + 300 + 350) * 0.5
    # Zły numer serwera: 400, nie 500.
    for bad in ["abc", 1e300, -1]:
        assert client.post("/ai/buy_cards", json={"model": "nx2060", "qty": 1, "server": bad}, headers=h).status_code in (400, 404)
    # Karta zamówiona do serwera, który sprzedano przed dostawą, zostaje w magazynie (nie trafia do ramy górniczej).
    client.post("/mining/buy", json={"model": "rig6"}, headers=h)
    ws, _ = _server(client, h, n=0)
    _ai(client, h, "buy_cards", model="nx4090", qty=2, server=ws, **{"import": True})
    _ai(client, h, "sell_server", server=ws)
    mining.step(mining.IMPORT_ETA_MINUTES + 5)
    v = client.get("/ai", headers=h).json()
    assert sum(1 for c in v["storage_cards"] if c["model"] == "nx4090") == 2


def test_market_and_serving_regressions(client):
    acc, h = _player(client, "rynek2", usd="3000000")
    _server(client, h, n=4, role="serve")                               # 96 GB do serwowania
    with transaction() as db:
        set_balance(db, production.households(db), "USD", D("10000000"), D("0"))
    # Trzy modele po 35 mld parametrów (ok. 70 GB każdy) nie zmieszczą się naraz w 96 GB.
    ids = [_deployed(acc["id"], score=85.0, params=3.5e10) for _ in range(3)]
    mining.step(60.0)
    models = {m["id"]: m for m in client.get("/ai", headers=h).json()["models"]}
    served = [i for i in ids if models[i]["capacity_tokens_hour"] > 0]
    assert len(served) == 1 and "naraz" in models[ids[2]]["serve_note"]
    for i in ids:
        _ai(client, h, "delete", model=i)
    # Kopie: trzy identyczne modele prawie nie zwiększają udziału gracza.
    one = _deployed(acc["id"], score=85.0)
    mining.step(60.0)
    single = sum(client.get("/ai", headers=h).json()["models"][0]["last_share"].values())
    _deployed(acc["id"], score=85.0)
    _deployed(acc["id"], score=85.0)
    mining.step(60.0)
    total = sum(sum(m.get("last_share", {}).values()) for m in client.get("/ai", headers=h).json()["models"] if m.get("deployed"))
    assert total < single * 1.15
    # Asystent ma pierwszeństwo przed tanim API, które zapycha serwery.
    for m in client.get("/ai", headers=h).json()["models"]:
        _ai(client, h, "delete", model=m["id"])
    mid = _deployed(acc["id"], score=88.0, skills=dict(chat=0.0, code=0.0, business=8.0))
    _ai(client, h, "deploy", model=mid, price=0.05)
    _ai(client, h, "assist", model=mid)
    with transaction() as db:
        production.init_tables(db)
        db.execute("INSERT INTO player_companies(owner_id, name, state, created_at) VALUES(?,?,?,?)",
                   (acc["id"], "Firma", json.dumps({"network": {"nodes": [{"id": 1}]}, "employees": 5}), 0))
    mining.step(60.0)
    assert client.get("/ai", headers=h).json()["assist"]["coverage"] == 1.0
