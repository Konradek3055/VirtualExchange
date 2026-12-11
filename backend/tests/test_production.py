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


_names = iter(range(1, 10_000))


def _company(client, h, legal="sp_zoo", capital="60000", name=None, crbr=True):
    name = name or f"Kopalnia Test {next(_names)}"
    r = client.post("/companies/private", json={"name": name, "description": "Koparki i serwery dla sieci VXC, usługi IT",
                                                 "sector": "technology", "legal_form": legal, "capital": capital,
                                                 "premises": "hala"}, headers=h)
    assert r.status_code == 200, r.text
    key = r.json()["business_id"]
    register(client, h, key)
    if crbr and legal == "sp_zoo":                                       # obowiązek po wpisie do KRS
        assert client.post(f"/companies/{key}/submit", json={"step": "crbr"}, headers=h).status_code == 200
        production.economy_hour()
    return key


def register(client, h, key, limit=30):
    """Godziny gry, aż formalności się skończą (wezwania sądu poprawia jak gracz)."""
    for _ in range(limit):
        production.economy_hour()
        c = client.get(f"/companies/{key}/development", headers=h).json()
        if c["stage"] == "OPERATING":
            return c
    raise AssertionError(f"Rejestracja nie skończyła się w {limit} h: {c['obligations']}")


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
    key = _company(client, h, crbr=False)
    cid = int(key.split("-")[1])
    blocked = client.get(f"/companies/{key}/development", headers=h).json()
    assert any("CRBR" in x for x in blocked["ipo_blockers"])                # spółka musi zgłosić beneficjenta
    assert client.post(f"/companies/{key}/submit", json={"step": "crbr"}, headers=h).status_code == 200
    production.economy_hour()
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


def test_bad_inputs_are_400_not_500(client):
    p, h = _player(client, "Psotnik")
    key = _company(client, h)
    assert client.post(f"/companies/{key}/staff", json={"action": "hire", "count": "abc"}, headers=h).status_code == 400
    for op, body in [("upgrade", {"node": "abc"}), ("move", {"node": 1, "x": "x"}), ("unlink", {"from": "x", "to": 1}),
                     ("build", {"type": "farm", "x": [1]}), ("sell-coins", {"quantity": "0.000000001"}),
                     ("sell-coins", {"quantity": "nan"})]:
        r = client.post(f"/companies/{key}/production/{op}", json=body, headers=h)
        assert r.status_code in (400, 404), (op, r.status_code, r.text)


def test_sell_coins_without_buyers_sells_nothing(client):
    p, h = _player(client, "BezKupca")
    key = _company(client, h)
    cid = int(key.split("-")[1])
    with transaction() as db:
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        acc = production.treasury(db, cid, st)
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))
        set_balance(db, acc, "VXC", D("5"), D("0"))
        db.execute("DELETE FROM orders WHERE symbol='VXC'")
    r = client.post(f"/companies/{key}/production/sell-coins", json={"quantity": "5"}, headers=h)
    assert r.status_code == 409
    assert D(client.get(f"/companies/{key}/production", headers=h).json()["coins"]) == D("5")


def test_pending_ticker_does_not_hijack_other_company(client):
    p, h = _player(client, "Rezerwujacy")
    key = _company(client, h)
    cid = int(key.split("-")[1])
    with transaction() as db:
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        st.update(revenue_total="5000", expense_total="1000", reputation=60.0, operating_hours=100)
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))
    assert client.post(f"/companies/{key}/ipo", json={"symbol": "ACME", "total_supply": "1000"}, headers=h).status_code == 200
    assert not production.is_player_company("ACME")                         # dopiero po debiucie
    _, h2 = _player(client, "Drugi")
    key2 = _company(client, h2)
    cid2 = int(key2.split("-")[1])
    with transaction() as db:
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid2,)).fetchone()["state"])
        st.update(revenue_total="5000", expense_total="1000", reputation=60.0, operating_hours=100)
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid2))
    assert client.post(f"/companies/{key2}/ipo", json={"symbol": "ACME", "total_supply": "1000"}, headers=h2).status_code == 409
    # Ktoś inny zajmuje ticker przed debiutem: IPO odrzucone, opłata zwrócona, rezerwacja zwolniona.
    with connect() as db:
        db.execute("INSERT INTO assets(symbol,name,last_price) VALUES('ACME','Inna','1')")
        db.commit()
    for _ in range(production.IPO_REVIEW_HOURS):
        production.economy_hour()
    dev = client.get(f"/companies/{key}/development", headers=h).json()
    assert dev["ipo_status"] == "REJECTED" and dev["ipo_symbol"] == "" and "Opłata" in dev["ipo_reject_reason"]
    assert not production.is_player_company("ACME")


def test_banned_owner_company_is_frozen(client):
    p, h = _player(client, "Zamrozony")
    key = _company(client, h)
    before = client.get(f"/companies/{key}/development", headers=h).json()["operating_hours"]
    with transaction() as db:
        db.execute("UPDATE accounts SET banned=1 WHERE id=?", (p["id"],))
    production.economy_hour()
    with transaction() as db:
        db.execute("UPDATE accounts SET banned=0 WHERE id=?", (p["id"],))
    assert client.get(f"/companies/{key}/development", headers=h).json()["operating_hours"] == before


def test_admin_overview_counts_companies(client):
    from test_social import _owner_code
    client.post("/auth/register", json={"username": "Szef", "password": "sekret123"})
    owner = client.post("/auth/login", json={"username": "Szef", "password": "sekret123", "owner_code": _owner_code()}).json()
    p, h = _player(client, "Przedsiebiorca")
    _company(client, h)
    stats = client.get("/admin/overview", headers={"X-API-Key": owner["api_key"]}).json()["stats"]
    assert stats["companies"] == 1 and stats["companies_operating"] == 1 and stats["companies_cash"] > 0
    assert stats["economy_error"] == ""
    assert client.get("/server/info").json()["companies"] == 1


def _producer(client, h, facility, hire):
    key = _company(client, h)
    _unlock(key, facility)
    assert client.post(f"/companies/{key}/staff", json={"action": "hire", "count": hire}, headers=h).status_code == 200
    r = client.post(f"/companies/{key}/production/build", json={"type": facility}, headers=h)
    assert r.status_code == 200, r.text
    return key


def test_contract_between_players_needs_acceptance_and_delivers(client):
    _, hf = _player(client, "Rolnik", usd="200000")
    farm = _producer(client, hf, "farm", 6)
    _, hp = _player(client, "Piekarz", usd="200000")
    plant = _producer(client, hp, "food_plant", 9)
    price = client.get("/market/commodities").json()["grain"]["price"]
    # Piekarz proponuje kupno zboża od rolnika – to propozycja, nie zobowiązanie.
    r = client.post(f"/companies/{plant}/contracts", json={"partner": farm, "good": "grain", "side": "buy",
                                                          "qty": 10, "price": price, "hours": 5}, headers=hp)
    assert r.status_code == 200, r.text
    assert r.json()["pending"] is True
    c = r.json()["contracts"][0]
    assert c["status"] == "pending" and c["awaiting"] == farm
    # Proponujący nie może sam zaakceptować, obcy gracz w ogóle nie widzi umowy.
    assert client.post(f"/companies/{plant}/contracts/{c['id']}/accept", headers=hp).status_code == 400
    _, hx = _player(client, "Obcy2")
    assert client.post(f"/companies/{farm}/contracts/{c['id']}/accept", headers=hx).status_code == 403
    production.economy_hour()                                                        # w toku propozycji nic się nie dzieje
    assert client.get(f"/companies/{farm}/contracts", headers=hf).json()["contracts"][0]["delivered_total"] == 0
    assert client.post(f"/companies/{farm}/contracts/{c['id']}/accept", headers=hf).status_code == 200
    for _ in range(3):
        production.economy_hour()
    c = client.get(f"/companies/{farm}/contracts", headers=hf).json()["contracts"][0]
    assert c["status"] == "active" and c["delivered_total"] > 0 and c["hours_left"] == 2
    # Zerwanie kosztuje karę na rzecz drugiej strony.
    cash = D(client.get(f"/companies/{farm}/development", headers=hf).json()["cash"])
    r = client.post(f"/companies/{plant}/contracts/{c['id']}/cancel", headers=hp)
    assert r.status_code == 200 and r.json()["contracts"][0]["status"] == "cancelled"
    assert D(client.get(f"/companies/{farm}/development", headers=hf).json()["cash"]) > cash


def test_contract_validation(client):
    _, hf = _player(client, "Rolnik2", usd="200000")
    farm = _producer(client, hf, "farm", 6)
    _, hp = _player(client, "Piekarz2", usd="200000")
    plant = _producer(client, hp, "food_plant", 9)
    price = D(client.get("/market/commodities").json()["grain"]["price"])
    base = {"partner": farm, "good": "grain", "side": "buy", "qty": 10, "price": str(price), "hours": 5}
    for bad in [{"qty": 1000}, {"price": str(price * 10)}, {"hours": 0}, {"good": "food"}, {"partner": plant},
                {"qty": "abc"}, {"price": "nan"}, {"side": "x"}]:
        r = client.post(f"/companies/{plant}/contracts", json={**base, **bad}, headers=hp)
        assert r.status_code in (400, 404), (bad, r.status_code, r.text)
    # Sprzedaż firmie, która towaru nie zużywa – odrzucone.
    r = client.post(f"/companies/{farm}/contracts", json={"partner": plant, "good": "food", "side": "sell", "qty": 1,
                                                         "price": "5", "hours": 5}, headers=hf)
    assert r.status_code == 400


def test_own_companies_contract_is_active_and_penalizes_shortfall(client):
    _, h = _player(client, "Holding", usd="500000")
    farm = _producer(client, h, "farm", 6)
    plant = _producer(client, h, "food_plant", 9)
    price = client.get("/market/commodities").json()["grain"]["price"]
    r = client.post(f"/companies/{plant}/contracts", json={"partner": farm, "good": "grain", "side": "buy",
                                                          "qty": 16, "price": price, "hours": 3}, headers=h)
    assert r.status_code == 200 and r.json()["pending"] is False
    assert r.json()["contracts"][0]["status"] == "active"
    # Rolnik z 2 z 5 potrzebnych ludzi produkuje 8/h zamiast 20/h, a magazyn opróżniamy – braki kosztują go kary.
    client.post(f"/companies/{farm}/staff", json={"action": "fire", "count": 6}, headers=h)
    cid = int(farm.split("-")[1])
    with transaction() as db:
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        st["network"]["stock"] = {}
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))
    for _ in range(3):
        production.economy_hour()
    c = client.get(f"/companies/{plant}/contracts", headers=h).json()["contracts"][0]
    assert c["status"] == "completed" and c["failed_total"] > 0 and D(c["penalties"]) > 0


def test_broke_buyer_cannot_farm_penalties(client):
    _, hf = _player(client, "Uczciwy", usd="200000")
    farm = _producer(client, hf, "farm", 6)
    _, hp = _player(client, "Cwaniak", usd="200000")
    plant = _producer(client, hp, "food_plant", 9)
    price = client.get("/market/commodities").json()["grain"]["price"]
    c = client.post(f"/companies/{plant}/contracts", json={"partner": farm, "good": "grain", "side": "buy",
                                                          "qty": 10, "price": price, "hours": 5}, headers=hp).json()["contracts"][0]
    client.post(f"/companies/{farm}/contracts/{c['id']}/accept", headers=hf)
    cid = int(plant.split("-")[1])
    with transaction() as db:
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        st["cash"] = "0"
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))
    farm_cash = D(client.get(f"/companies/{farm}/development", headers=hf).json()["cash"])
    production.economy_hour()
    assert D(client.get(f"/companies/{farm}/development", headers=hf).json()["cash"]) >= farm_cash - D("100")   # płace, nie kary
    c = client.get(f"/companies/{farm}/contracts", headers=hf).json()
    assert c["self"] == farm


def test_huge_ids_are_not_500(client):
    _, h = _player(client, "Duzy")
    key = _company(client, h)
    assert client.post(f"/companies/{key}/contracts/99999999999999999999999/accept", headers=h).status_code == 422
    r = client.post(f"/companies/{key}/contracts", json={"partner": "BIZ-99999999999999999999999", "good": "grain",
                                                       "side": "buy", "qty": 1, "price": "1", "hours": 1}, headers=h)
    assert r.status_code in (400, 404)
    assert client.get("/companies/BIZ-99999999999999999999999/development", headers=h).status_code in (403, 404)


def _state(key):
    cid = int(key.split("-")[1])
    with connect() as db:
        return json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])


def _patch(key, **fields):
    cid = int(key.split("-")[1])
    with transaction() as db:
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        st.update(fields)
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))


def _contract(client, plant, hp, farm, hf, qty=10, hours=5):
    price = client.get("/market/commodities").json()["grain"]["price"]
    c = client.post(f"/companies/{plant}/contracts", json={"partner": farm, "good": "grain", "side": "buy",
                                                          "qty": qty, "price": price, "hours": hours}, headers=hp).json()["contracts"][0]
    if c["status"] == "pending":
        assert client.post(f"/companies/{farm}/contracts/{c['id']}/accept", headers=hf).status_code == 200
    return c["id"]


def _contract_row(cid):
    with connect() as db:
        return dict(db.execute("SELECT * FROM company_contracts WHERE id=?", (cid,)).fetchone())


def test_deleted_owner_private_company_is_liquidated_once(client):
    pf, hf = _player(client, "Odchodzacy", usd="200000")
    farm = _producer(client, hf, "farm", 6)
    pp, hp = _player(client, "Kontrahent", usd="200000")
    plant = _producer(client, hp, "food_plant", 9)
    contract = _contract(client, plant, hp, farm, hf)
    production.economy_hour()
    cash = D(_state(farm)["cash"])
    assert cash > 0
    plant_cash = D(client.get(f"/companies/{plant}/development", headers=hp).json()["cash"])
    hh = get_balance_households()
    r = client.post("/auth/delete", json={"password": "sekret123", "confirm": "USUŃ"}, headers=hf)
    assert r.status_code == 200, r.text
    st = _state(farm)
    assert st["stage"] == "LIQUIDATED" and st["cash"] == "0" and st["previous_stage"] == "OPERATING"
    assert get_balance_households() == hh + cash                              # gotówka wraca do gospodarki
    row = _contract_row(contract)
    assert row["status"] == "terminated" and D(row["penalties"]) == 0         # bez kar dla niewinnej strony
    assert D(client.get(f"/companies/{plant}/development", headers=hp).json()["cash"]) == plant_cash
    notes = client.get("/notifications", headers=hp).json()
    assert any("bez kar" in str(n) for n in (notes.get("items", notes) if isinstance(notes, dict) else notes))
    # Druga likwidacja nic nie zmienia, a godzina gospodarki zlikwidowanej firmy nie rusza.
    with transaction() as db:
        again = production.close_owner_companies(db, pf["id"])
    assert again == {"liquidated": [], "ownerless": []}
    hh2 = get_balance_households()
    production.economy_hour()
    assert _state(farm)["cash"] == "0" and _state(farm)["stage"] == "LIQUIDATED"
    assert get_balance_households() >= hh2 - D("100000")                      # ludność dalej kupuje, ale nie od trupa
    with connect() as db:                                                      # historia zostaje
        assert db.execute("SELECT COUNT(*) FROM player_companies WHERE id=?", (int(farm.split('-')[1]),)).fetchone()[0] == 1


def test_deleted_owner_public_company_keeps_running_and_pays_shareholders(client):
    p, h = _player(client, "Emitent")
    key = _company(client, h)
    _patch(key, revenue_total="5000", expense_total="1000", reputation=60.0, operating_hours=100)
    assert client.post(f"/companies/{key}/ipo", json={"symbol": "SIER", "total_supply": "1000000"}, headers=h).status_code == 200
    for _ in range(production.IPO_REVIEW_HOURS):
        production.economy_hour()
    production.ipo_float_orders()
    hb_player, _ = _player(client, "Wierny")
    with transaction() as db:
        owner_shares = get_balance(db, p["id"], "SIER")[0]
        set_balance(db, p["id"], "SIER", owner_shares - D("100000"), D("0"))
        set_balance(db, hb_player["id"], "SIER", D("100000"), D("0"))
    _patch(key, cash="500000")
    usd = lambda: get_balance(connect(), hb_player["id"], "USD")[0]
    before = usd()
    assert client.post("/auth/delete", json={"password": "sekret123", "confirm": "USUŃ"}, headers=h).status_code == 200
    st = _state(key)
    assert st["stage"] == "PUBLIC" and st["ownerless"] is True
    with connect() as db:
        assert get_balance(db, hb_player["id"], "SIER")[0] == D("100000")      # akcje nietknięte
    hours = st.get("operating_hours", 0)
    for _ in range(production.OWNERLESS_DIVIDEND_EVERY):
        production.economy_hour()
    assert _state(key)["operating_hours"] == hours + production.OWNERLESS_DIVIDEND_EVERY   # działa dalej
    assert usd() > before                                                      # nadwyżka trafia do akcjonariuszy
    assert client.get("/companies/SIER/development", headers={"X-API-Key": hb_player["api_key"]}).status_code == 403


def test_banned_owner_contract_ends_without_penalties_and_firm_resumes(client):
    pf, hf = _player(client, "Banowany", usd="200000")
    farm = _producer(client, hf, "farm", 6)
    _, hp = _player(client, "Odbiorca", usd="200000")
    plant = _producer(client, hp, "food_plant", 9)
    contract = _contract(client, plant, hp, farm, hf)
    plant_cash = D(_state(plant)["cash"])
    with transaction() as db:
        db.execute("UPDATE accounts SET banned=1 WHERE id=?", (pf["id"],))
    production.economy_hour()
    row = _contract_row(contract)
    assert row["status"] == "terminated" and D(row["penalties"]) == 0 and row["failed_total"] == 0
    assert D(_state(plant)["cash"]) <= plant_cash                               # żadnych kar wpłaconych ani pobranych
    assert _state(farm)["stage"] == "OPERATING"                                 # ban nie likwiduje (można go cofnąć)
    with transaction() as db:
        db.execute("UPDATE accounts SET banned=0 WHERE id=?", (pf["id"],))
    hours = _state(farm)["operating_hours"]
    production.economy_hour()
    assert _state(farm)["operating_hours"] == hours + 1


def test_contract_continues_after_ipo(client):
    p, h = _player(client, "Gielda", usd="500000")
    farm = _producer(client, h, "farm", 6)
    plant = _producer(client, h, "food_plant", 9)
    contract = _contract(client, plant, h, farm, h, qty=5, hours=30)
    _patch(farm, revenue_total="5000", expense_total="1000", reputation=60.0, operating_hours=100)
    assert client.post(f"/companies/{farm}/ipo", json={"symbol": "ROLA", "total_supply": "1000000"}, headers=h).status_code == 200
    for _ in range(production.IPO_REVIEW_HOURS):
        production.economy_hour()
    assert _state(farm)["stage"] == "PUBLIC"
    row = _contract_row(contract)
    assert row["status"] == "active" and row["delivered_total"] > 0
    delivered = row["delivered_total"]
    production.economy_hour()
    assert _contract_row(contract)["delivered_total"] > delivered
    view = client.get("/companies/ROLA/contracts", headers=h).json()
    assert view["self"] == farm and view["contracts"][0]["id"] == contract


def test_bankrupt_both_sides_never_go_negative(client):
    _, hf = _player(client, "Bankrut1", usd="200000")
    farm = _producer(client, hf, "farm", 6)
    _, hp = _player(client, "Bankrut2", usd="200000")
    plant = _producer(client, hp, "food_plant", 9)
    contract = _contract(client, plant, hp, farm, hf)
    client.post(f"/companies/{farm}/staff", json={"action": "fire", "count": 6}, headers=hf)
    _patch(farm, cash="0", network={**_state(farm)["network"], "stock": {}})
    _patch(plant, cash="0")
    for _ in range(3):
        production.economy_hour()
        assert D(_state(farm)["cash"]) >= 0 and D(_state(plant)["cash"]) >= 0
    row = _contract_row(contract)
    assert row["failed_total"] > 0 and D(row["penalties"]) >= 0


def test_ownerless_company_coins_are_sold_into_cash(client):
    p, h = _player(client, "Gornik")
    key = _company(client, h)
    cid = int(key.split("-")[1])
    _patch(key, stage="PUBLIC", ownerless=True)
    with transaction() as db:
        st = _state(key)
        acc = production.treasury(db, cid, st)
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))
        db.execute("DELETE FROM orders WHERE symbol='VXC'")
        set_balance(db, acc, "VXC", D("2"), D("0"))
    _, hb = _player(client, "KupiecVXC", usd="100000")
    r = client.post("/orders", json={"symbol": "VXC", "side": "buy", "order_type": "limit", "price": "10", "quantity": "2"}, headers=hb)
    assert r.status_code == 200, r.text
    cash = D(_state(key)["cash"])
    assert production.sell_ownerless_coins() == 1
    assert D(_state(key)["cash"]) == cash + D("20")
    with connect() as db:
        assert get_balance(db, acc, "VXC")[0] == 0
    # Firma z właścicielem nie jest ruszana.
    _patch(key, ownerless=False)
    with transaction() as db:
        set_balance(db, acc, "VXC", D("1"), D("0"))
    assert production.sell_ownerless_coins() == 0


def test_accounts_deleted_before_liquidation_are_backfilled(client):
    p, h = _player(client, "Dawny")
    key = _company(client, h)
    with transaction() as db:   # stare usunięcie: konto oznaczone, firmy nieruszone
        db.execute("UPDATE accounts SET deleted=1, banned=1 WHERE id=?", (p["id"],))
        db.execute("DELETE FROM production_meta WHERE key='deleted_owners_closed'")
    hh = get_balance_households()
    cash = D(_state(key)["cash"])
    production.economy_hour()
    assert _state(key)["stage"] == "LIQUIDATED"
    assert get_balance_households() >= hh + cash - D("1000")   # gotówka firmy wróciła (minus zakupy ludności w tej godzinie)
