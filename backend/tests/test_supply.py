"""Łańcuch dostaw sprzętu: giganci, awarie, hurtownia zależna od produkcji, firmy graczy jako dostawcy."""
import json
import random
from decimal import Decimal

from app import mining, production, supply
from app.db import connect, transaction
from app.engine import get_balance, set_balance


def test_lithova_outage_starves_the_chain():
    st = supply.new_state()
    for _ in range(24):
        supply.hour(st, random.Random(0))
    assert st["made"]["gpu"] > 0 and st["made"]["cpu"] > 0 and st["made"]["ram"] > 0
    st["outage"]["LTHV"] = 10_000
    hours = 0
    while st["wafers"] > 0 and hours < 1000:
        supply.hour(st, random.Random(1))
        hours += 1
    # Formosa ma zapas maszyn na kilka dni gry, potem staje – a z nią karty, procesory i RAM.
    assert 100 < hours < 400
    assert st["made"]["gpu"] == st["made"]["cpu"] == st["made"]["ram"] == 0
    assert st["made"]["chips"] > 0 or st["outage"].get("SLCA")       # Sileca nie potrzebuje wafli
    rows = {r["symbol"]: r for r in supply.view(st)}
    assert rows["LTHV"]["status"] == "awaria" and rows["FRMS"]["per_hour"] == 0


def test_shop_deliveries_come_from_the_chain(client):
    with transaction() as db:
        mining.init_tables(db)
        sup = mining._supply(db)
        sup["pool"]["gpu"] = 0.0
        mining._save_supply(db, sup)
        shop = mining._shop_state(db, 0.0)
        shop["stock"]["nx3070"] = 0
        shop["stock"]["hf_s19"] = 0
        mining._save_shop(db, shop)
        after = mining._shop_state(db, mining.SHOP_DELIVERY_MINUTES + 1)
        mining._save_shop(db, after)
    assert after["stock"]["nx3070"] == 0 and "nx3070" in after["short"]      # Nerovia nie dała kart
    assert after["stock"]["hf_s19"] > 0 and "hf_s19" not in after["short"]   # chipy Sileki są
    with transaction() as db:
        sup = mining._supply(db)
        sup["pool"]["gpu"] = 100.0
        mining._save_supply(db, sup)
        later = mining._shop_state(db, 2 * mining.SHOP_DELIVERY_MINUTES + 1)
        sup = mining._supply(db)
    assert later["stock"]["nx3070"] == 10 and "nx3070" not in later["short"]
    assert sup["pool"]["gpu"] < 100.0


def test_player_factories_sell_to_the_shop(client):
    with transaction() as db:
        mining.init_tables(db)
        shop = mining._system_account(db, mining.SHOP_ACCOUNT)
        set_balance(db, shop, "USD", Decimal("5000"), Decimal("0"))
        sup = mining._supply(db)
        sup["pool"]["cpu"] = supply.pool_cap("cpu") - 4.0      # miejsce na 4 procesory
        mining._save_supply(db, sup)
        production.init_tables(db)
        m = production._market(db)
        firm = {"cash": "100", "network": {"stock": {"cpu": 10.0}}}
        books = {id(firm): {"revenue": Decimal("0"), "sold": 0.0}}
        production._sell_to_hardware_shop(db, m, [firm], books)
        price = production._price(m, "cpu")
        left = get_balance(db, shop, "USD")[0]
        sup = mining._supply(db)
    paid = (price * Decimal("4")).quantize(Decimal("0.01"))
    assert abs(firm["network"]["stock"]["cpu"] - 6.0) < 1e-9
    assert Decimal(firm["cash"]) == Decimal("100") + paid and left == Decimal("5000") - paid     # pieniądze tylko przeszły
    assert abs(sup["pool"]["cpu"] - supply.pool_cap("cpu")) < 1e-9 and sup["bought"]["cpu"] == 4.0


def test_shop_view_shows_the_chain(client):
    r = client.post("/auth/register", json={"username": "gornik", "password": "haslo1234"})
    key = r.json()["api_key"]
    v = client.get("/mining", headers={"X-API-Key": key}).json()
    chain = {c["symbol"]: c for c in v["shop_info"]["chain"]}
    assert {"LTHV", "FRMS", "NRVA", "CRTX", "MMRA", "SLCA"} <= set(chain)
    assert v["shop_info"]["litho_hours"] > 0
    assert all("short" in s for s in v["shop"])
