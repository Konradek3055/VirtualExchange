import json
from decimal import Decimal as D

from app import mining
from app.db import connect
from app.engine import get_balance, set_balance


def _account(client, name):
    r = client.post("/accounts", json={"username": name})
    assert r.status_code in (200, 201), r.text
    return r.json()


def _usd(acc_id):
    with connect() as db:
        return get_balance(db, acc_id, "USD")[0]


def test_mining_buy_mine_and_money_moves(client):
    acc = _account(client, "gornik")
    key = acc["api_key"]
    h = {"X-API-Key": key}
    with connect() as db:
        set_balance(db, acc["id"], "USD", D("50000"), D("0"))
        db.commit()
    v = client.get("/mining", headers=h).json()
    assert v["location"]["id"] == "room"
    assert client.post("/mining/location", json={"location": "garage"}, headers=h).status_code == 200
    assert client.post("/mining/buy", json={"model": "rig6p"}, headers=h).status_code == 200
    v = client.post("/mining/buy", json={"model": "nx3070", "qty": 4}, headers=h).json()
    gpus = [d for d in v["devices"] if d["kind"] == "gpu"]
    assert len(gpus) == 4 and all(g["rig"] for g in gpus)
    before_usd = _usd(acc["id"])
    for _ in range(120):
        mining.step(5.0)
    v = client.get("/mining", headers=h).json()
    vxc = next(c for c in v["coins"] if c["symbol"] == "VXC")
    assert vxc["player_hash"] > 200
    assert v["power_cost_total"] > 0
    assert _usd(acc["id"]) < before_usd
    with connect() as db:
        mined = get_balance(db, acc["id"], "VXC")[0]
    assert mined > 0
    # GPU nie kopie BTC
    rig = next(d for d in v["devices"] if d["kind"] == "rig")
    r = client.post("/mining/coin", json={"device": rig["id"], "coin": "BTC"}, headers=h)
    assert r.status_code == 400


def test_mining_room_breaker_trips_with_asic(client):
    acc = _account(client, "asicowiec")
    h = {"X-API-Key": acc["api_key"]}
    with connect() as db:
        set_balance(db, acc["id"], "USD", D("20000"), D("0"))
        db.commit()
    client.post("/mining/buy", json={"model": "hf_s19"}, headers=h)
    mining.step(5.0)
    v = client.get("/mining", headers=h).json()
    assert v["tripped"] is True


def test_leaderboard_and_server_info(client):
    a = _account(client, "ranking1")
    with connect() as db:
        set_balance(db, a["id"], "USD", D("99000000"), D("0"))
        db.commit()
    board = client.get("/leaderboard").json()
    assert board[0]["username"] == "ranking1"
    info = client.get("/server/info").json()
    assert info["players"] >= 1


def _farm(client, name, cards=4, usd="80000", model="nx3070", location="garage"):
    acc = _account(client, name)
    h = {"X-API-Key": acc["api_key"]}
    with connect() as db:
        set_balance(db, acc["id"], "USD", D(usd), D("0"))
        db.commit()
    if location != "room":
        assert client.post("/mining/location", json={"location": location}, headers=h).status_code == 200
    rigs = (cards + 5) // 6
    for _ in range(rigs):
        assert client.post("/mining/buy", json={"model": "rig6p"}, headers=h).status_code == 200
    assert client.post("/mining/buy", json={"model": model, "qty": cards}, headers=h).status_code == 200
    return acc, h


def _vxc(client, h):
    return next(c for c in client.get("/mining", headers=h).json()["coins"] if c["symbol"] == "VXC")


def test_stopped_farm_reports_no_active_power(client):
    acc = _account(client, "bezpiecznik")
    h = {"X-API-Key": acc["api_key"]}
    with connect() as db:
        set_balance(db, acc["id"], "USD", D("20000"), D("0"))
        db.commit()
    client.post("/mining/buy", json={"model": "hf_s19"}, headers=h)          # 3,25 kW w pokoju z przyłączem 1,8 kW
    mining.step(5.0)
    v = client.get("/mining", headers=h).json()
    assert v["tripped"] and v["status"] == "Wybity bezpiecznik" and not v["running"]
    btc = next(c for c in v["coins"] if c["symbol"] == "BTC")
    assert btc["player_hash"] == 0 and btc["installed_hash"] > 0
    assert v["hour_revenue"] == 0 and v["location"]["power_kw"] == 0
    assert all(d["unit_hash"] == 0 for d in v["devices"])


def test_no_money_for_power_stops_mining_and_charges_nothing(client):
    acc, h = _farm(client, "bankrut", cards=2, usd="4000")
    with connect() as db:
        set_balance(db, acc["id"], "USD", D("0"), D("0"))
        db.commit()
    for _ in range(3):
        mining.step(5.0)
    v = client.get("/mining", headers=h).json()
    assert v["no_power"] and _vxc(client, h)["player_hash"] == 0
    with connect() as db:
        assert get_balance(db, acc["id"], "USD")[0] == 0 and get_balance(db, acc["id"], "VXC")[0] == 0


def test_pool_rewards_are_proportional_and_conserve_coins(client):
    a, ha = _farm(client, "pula_a", cards=2)
    b, hb = _farm(client, "pula_b", cards=4)
    for _ in range(240):
        mining.step(5.0)
    with connect() as db:
        ma = float(get_balance(db, a["id"], "VXC")[0])
        mb = float(get_balance(db, b["id"], "VXC")[0])
        net = json.loads(db.execute("SELECT state FROM mining_networks WHERE symbol='VXC'").fetchone()["state"])
    assert ma > 0 and 1.7 < mb / ma < 2.3            # 2× więcej kart → ~2× więcej monet
    # Emisja nie przekracza nagród za znalezione bloki.
    assert net["minted"] <= net["height"] * 0.04 + 1e-6


def test_difficulty_rises_when_players_add_hash(client):
    _farm(client, "duza_farma", cards=16, usd="200000", location="warehouse")
    mining.step(5.0)
    # Mała sieć (1000 MH/s), żeby moc gracza (~1000 MH/s) była wyraźnie widoczna ponad losowością bloków.
    with connect() as db:
        st = json.loads(db.execute("SELECT state FROM mining_networks WHERE symbol='VXC'").fetchone()["state"])
        st.update(npc_hash=1000.0, difficulty_hash=1000.0, window_blocks=0, window_minutes=0.0)
        db.execute("UPDATE mining_networks SET state=? WHERE symbol='VXC'", (json.dumps(st),))
        db.commit()
    for _ in range(400):
        mining.step(5.0)
    with connect() as db:
        end = json.loads(db.execute("SELECT state FROM mining_networks WHERE symbol='VXC'").fetchone()["state"])["difficulty_hash"]
    assert end > 1400.0


def test_banned_player_does_not_mine(client):
    acc, h = _farm(client, "zbanowany", cards=2)
    with connect() as db:
        db.execute("UPDATE accounts SET banned=1 WHERE id=?", (acc["id"],))
        db.commit()
    for _ in range(60):
        mining.step(5.0)
    with connect() as db:
        assert get_balance(db, acc["id"], "VXC")[0] == 0


def test_shop_stock_prices_and_import_delivery(client):
    acc = _account(client, "hurtownik")
    h = {"X-API-Key": acc["api_key"]}
    with connect() as db:
        set_balance(db, acc["id"], "USD", D("500000"), D("0"))
        db.commit()
    shop = {s["id"]: s for s in client.get("/mining", headers=h).json()["shop"]}
    s19 = shop["hf_s19"]
    assert s19["stock"] == s19["stock_max"] == 20 and s19["in_stock"]
    client.post("/mining/location", json={"location": "hydro"}, headers=h)
    assert client.post("/mining/buy", json={"model": "hf_s19", "qty": 20}, headers=h).status_code == 200
    shop = {s["id"]: s for s in client.get("/mining", headers=h).json()["shop"]}
    assert shop["hf_s19"]["stock"] == 0 and not shop["hf_s19"]["in_stock"]
    assert shop["hf_s19"]["price"] > s19["price"]                         # braki podnoszą cenę
    r = client.post("/mining/buy", json={"model": "hf_s19"}, headers=h)
    assert r.status_code == 400 and "Dostawa" in r.json()["detail"]
    v = client.post("/mining/buy", json={"model": "hf_s19", "import": True}, headers=h).json()
    pending = [d for d in v["devices"] if d["status"].startswith("W drodze")]
    assert len(pending) == 1
    assert client.post("/mining/repair", json={"device": pending[0]["id"]}, headers=h).status_code == 400
    for _ in range(13):
        mining.step(60.0)
    v = client.get("/mining", headers=h).json()
    assert not any(d["status"].startswith("W drodze") for d in v["devices"])
    assert sum(1 for d in v["devices"] if d["kind"] == "asic" and d["installed"]) == 21
    # Dostawa hurtowni uzupełnia magazyn.
    for _ in range(12):
        mining.step(60.0)
    shop = {s["id"]: s for s in client.get("/mining", headers=h).json()["shop"]}
    assert shop["hf_s19"]["stock"] >= 5


def test_network_starts_near_equilibrium():
    """Na starcie przychód na jednostkę mocy jest wyższy niż koszt sieci, ale nie wielokrotnie – bez gorączki i krachu."""
    for c in mining.COINS:
        ratio = c["reward"] * 1440 / c["block_minutes"] * mining.START_PRICE[c["symbol"]] / c["npc_start"] / c["npc_cost"]
        assert 1.2 < ratio < 2.5, (c["symbol"], ratio)


def test_shop_descriptions_follow_the_market(client):
    acc = _account(client, "analityk")
    h = {"X-API-Key": acc["api_key"]}
    s19 = next(s for s in client.get("/mining", headers=h).json()["shop"] if s["id"] == "hf_s19")
    assert s19["outlook"]["profit_day"] > 0 and "zysk" in s19["note"]
    with connect() as db:
        db.execute("UPDATE assets SET last_price='20000' WHERE symbol='BTC'")    # krach BTC
        db.commit()
    s19 = next(s for s in client.get("/mining", headers=h).json()["shop"] if s["id"] == "hf_s19")
    assert s19["outlook"]["profit_day"] < 0 and "nie opłaca" in s19["note"]


def test_import_needs_a_free_slot(client):
    acc = _account(client, "importer")
    h = {"X-API-Key": acc["api_key"]}
    with connect() as db:
        set_balance(db, acc["id"], "USD", D("100000"), D("0"))
        db.commit()
    # Pokój ma 2 gniazda: dwie ramy zajmują wszystko, import trzeciej musi zostać odrzucony od razu.
    assert client.post("/mining/buy", json={"model": "rig6", "qty": 2}, headers=h).status_code == 200
    r = client.post("/mining/buy", json={"model": "rig6", "import": True}, headers=h)
    assert r.status_code == 400 and "miejsc" in r.json()["detail"]
