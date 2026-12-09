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
