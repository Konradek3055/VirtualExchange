"""Firmy graczy na serwerze: zakładanie, własność, produkcja i koparki firm w sieci VXC."""
import json
from decimal import Decimal as D

from app import mining, production
from app.db import connect, transaction
from app.engine import get_balance, set_balance


def _player(client, name, usd="100000"):
    r = client.post("/auth/register", json={"username": name, "password": "sekret123"})
    assert r.status_code == 200, r.text
    p = r.json()
    with connect() as db:
        set_balance(db, p["id"], "USD", D(usd), D("0"))
        db.commit()
    return p, {"X-API-Key": p["api_key"]}


def _company(client, h, legal="sp_zoo", capital="60000"):
    r = client.post("/companies/private", json={"name": "Kopalnia Test", "description": "x", "sector": "technology",
                                                 "legal_form": legal, "capital": capital}, headers=h)
    assert r.status_code == 200, r.text
    key = r.json()["business_id"]
    for _ in range(production.REGISTRATION_HOURS):
        production.economy_hour()
    return key


def _unlock(key, *facilities):
    """Skrót testowy: odblokowuje badania potrzebne do zakładów (normalnie gracz je bada)."""
    cid = int(key.split("-")[1])
    with transaction() as db:
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        for n in production._all_nodes():
            if any(f in n.get("unlocks", []) for f in facilities):
                st.setdefault("research", {"levels": {}}).setdefault("levels", {})[n["id"]] = 1
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))


def test_found_company_and_ownership(client):
    p, h = _player(client, "Zalozyciel")
    key = _company(client, h)
    lst = client.get("/companies/private", headers=h).json()
    assert [c["business_id"] for c in lst] == [key] and lst[0]["stage"] == "OPERATING"
    assert client.get(f"/companies/{key}/development", headers=h).status_code == 200
    _, h2 = _player(client, "Obcy")
    assert client.get(f"/companies/{key}/development", headers=h2).status_code == 403
    assert client.get(f"/companies/{key}/production", headers=h2).status_code == 403
    assert client.post(f"/companies/{key}/capital", json={"amount": "10"}, headers=h2).status_code == 403
    assert client.post(f"/companies/{key}/production/build", json={"type": "crypto_farm"}, headers=h2).status_code == 403
    assert client.post(f"/companies/{key}/dividend", json={"amount": "10"}, headers=h).status_code == 400   # prywatna
    assert client.get("/companies/private", headers=h2).json() == []


def test_crypto_farm_locked_until_research(client):
    p, h = _player(client, "Badacz")
    key = _company(client, h)
    r = client.post(f"/companies/{key}/production/build", json={"type": "crypto_farm"}, headers=h)
    assert r.status_code == 400 and "badania" in r.json()["detail"]


def test_company_crypto_farm_mines_in_shared_network(client):
    p, h = _player(client, "Firmowy")
    key = _company(client, h)
    _unlock(key, "crypto_farm")
    assert client.post(f"/companies/{key}/staff", json={"action": "hire", "count": 3}, headers=h).status_code == 200
    r = client.post(f"/companies/{key}/production/build", json={"type": "crypto_farm"}, headers=h)
    assert r.status_code == 200, r.text
    hh_before = get_balance_households()
    production.economy_hour()
    view = client.get(f"/companies/{key}/production", headers=h).json()
    assert view["farm_hash"] > 0
    assert get_balance_households() > hh_before                 # prąd i płace trafiają do gospodarstw, nie znikają
    for _ in range(24):
        mining.step(60.0)
    view = client.get(f"/companies/{key}/production", headers=h).json()
    assert D(view["coins"]) > 0
    vxc = next(c for c in client.get("/mining", headers=h).json()["coins"] if c["symbol"] == "VXC")
    assert vxc["company_hash"] == view["farm_hash"]
    assert vxc["network_hash"] >= vxc["npc_hash"] + vxc["company_hash"]

    # Sprzedaż monet: kupiec na rynku, wpływ do kasy firmy.
    _, hb = _player(client, "Kupiec")
    assert client.post("/orders", json={"symbol": "VXC", "side": "buy", "order_type": "limit", "quantity": "1000",
                                        "price": "30"}, headers=hb).status_code in (200, 201)
    cash_before = D(client.get(f"/companies/{key}/development", headers=h).json()["cash"])
    qty = view["coins"]
    r = client.post(f"/companies/{key}/production/sell-coins", json={"quantity": qty}, headers=h)
    assert r.status_code == 200, r.text
    assert D(r.json()["coins"]) < D(qty)
    assert D(client.get(f"/companies/{key}/development", headers=h).json()["cash"]) > cash_before
    assert client.post(f"/companies/{key}/production/sell-coins", json={"quantity": "999999"}, headers=h).status_code == 400


def test_banned_owner_company_does_not_mine(client):
    p, h = _player(client, "FirmaBan")
    key = _company(client, h)
    _unlock(key, "crypto_farm")
    client.post(f"/companies/{key}/staff", json={"action": "hire", "count": 3}, headers=h)
    client.post(f"/companies/{key}/production/build", json={"type": "crypto_farm"}, headers=h)
    production.economy_hour()
    with transaction() as db:
        db.execute("UPDATE accounts SET banned=1 WHERE id=?", (p["id"],))
        assert production.mining_farms(db) == []


def get_balance_households():
    with connect() as db:
        return get_balance(db, production.households(db), "USD")[0]


def test_ipo_then_listed_company_pays_dividend(client):
    p, h = _player(client, "Debiutant")
    key = _company(client, h)
    cid = int(key.split("-")[1])
    with transaction() as db:
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        st.update(revenue_total="5000", expense_total="1000", reputation=60.0, operating_hours=100)
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))
    r = client.post(f"/companies/{key}/ipo", json={"symbol": "DEBI", "total_supply": "1000000"}, headers=h)
    assert r.status_code == 200, r.text
    for _ in range(production.IPO_REVIEW_HOURS):
        production.economy_hour()
    production.ipo_float_orders()
    assert client.get("/companies/private", headers=h).json() == []          # już nie „prywatna”
    dev = client.get("/companies/DEBI/development", headers=h).json()
    assert dev["stage"] == "PUBLIC" and dev["business_id"] == key
    assert client.get("/companies/DEBI/production", headers=h).status_code == 200
    # Akcjonariusz z rynku dostaje dywidendę proporcjonalnie.
    _, hb = _player(client, "Akcjonariusz")
    with connect() as db:
        b_id = db.execute("SELECT id FROM accounts WHERE username='Akcjonariusz'").fetchone()["id"]
        owner_shares = get_balance(db, p["id"], "DEBI")[0]
        set_balance(db, p["id"], "DEBI", owner_shares - D("250000"), D("0"))
        set_balance(db, b_id, "DEBI", D("250000"), D("0"))
        usd_before = get_balance(db, b_id, "USD")[0]
        db.commit()
    r = client.post("/companies/DEBI/dividend", json={"amount": "1000"}, headers=h)
    assert r.status_code == 200, r.text
    with connect() as db:
        got = get_balance(db, b_id, "USD")[0] - usd_before
        assert got == D("333.33")                                             # 250k z 750k akcji poza emitentem
    assert client.post("/companies/DEBI/dividend", json={"amount": "1000"}, headers=hb).status_code == 403
