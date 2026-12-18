"""Serwery CPU: farma obliczeń (zlecenia z terminem i karą) i hosting (abonamenty, opinia)."""
from decimal import Decimal

from app import compute, mining, production
from app.db import connect, transaction
from app.engine import get_balance, set_balance


def test_offers_are_deterministic_and_scale_with_capacity():
    a = compute.offers_for(7, 12, 32)
    assert a == compute.offers_for(7, 12, 32) and len(a) == compute.OFFERS
    assert a != compute.offers_for(8, 12, 32)
    big = compute.offers_for(7, 12, 3840)
    assert sum(o["core_hours"] for o in big) > sum(o["core_hours"] for o in a)
    for o in a + big:
        assert 12 <= o["hours"] <= 72 and o["core_hours"] >= 500 and o["core_hours"] % 100 == 0
        assert o["reward_cents"] >= o["core_hours"] * 6 * 80 // 100      # co najmniej 0,048 USD/rdzeniogodzinę
        assert o["penalty_cents"] == o["reward_cents"] * compute.PENALTY_PCT // 100


def test_work_completes_and_expires_jobs():
    st = compute.new_state()
    compute.refresh_offers(st, 1, 0.0, 128)
    first, second = st["offers"][0], st["offers"][1]
    compute.accept(st, first["id"], 0.0)
    compute.accept(st, second["id"], 0.0)
    done, failed = compute.work(st, first["core_hours"] + 10, 60.0)
    assert [j["id"] for j in done] in ([first["id"]], [second["id"]]) or len(done) >= 1
    left = st["active"][0] if st["active"] else None
    if left:
        done, failed = compute.work(st, 0.0, left["deadline"] + 1)
        assert failed and failed[0]["id"] == left["id"] and not st["active"]
    assert st["done"] >= 1


def test_hosting_prefers_fair_price_and_uptime():
    cheap, pricey = compute.new_state(), compute.new_state()
    pricey["hosting"]["plan_cents"] = 60
    for _ in range(48):
        compute.hosting_hour(cheap, 128, True, 1.0)
        compute.hosting_hour(pricey, 128, True, 1.0)
    assert cheap["hosting"]["occupied"] > 3 * pricey["hosting"]["occupied"]
    assert cheap["hosting"]["occupied"] <= 32 * compute.MAX_OCCUPANCY + 1e-9
    rep = cheap["hosting"]["reputation"]
    for _ in range(5):
        assert compute.hosting_hour(cheap, 128, False, 1.0) == 0
    assert cheap["hosting"]["reputation"] < rep - 20 and cheap["hosting"]["occupied"] < 0.25 * 32 * compute.MAX_OCCUPANCY


def _player(client, name):
    r = client.post("/auth/register", json={"username": name, "password": "haslo1234"})
    return r.json()["id"], r.json()["api_key"]


def test_cpu_server_runs_jobs_and_money_is_conserved(client):
    acc, key = _player(client, "obliczenia")
    h = {"X-API-Key": key}
    with transaction() as db:
        set_balance(db, acc, "USD", Decimal("20000"), Decimal("0"))
    r = client.post("/mining/buy", json={"model": "cpu2u"}, headers=h)
    assert r.status_code == 200, r.text
    v = r.json()
    server = next(d for d in v["devices"] if d["kind"] == "cpu")
    assert server["installed"] and server["role"] == "compute"
    assert v["compute"]["cores"]["compute"] == 128 and len(v["compute"]["offers"]) == compute.OFFERS
    job = min(v["compute"]["offers"], key=lambda o: o["core_hours"])
    assert client.post("/mining/job_accept", json={"id": job["id"]}, headers=h).status_code == 200

    def total():
        with connect() as db:
            return sum(Decimal(r[0]) + Decimal(r[1]) for r in db.execute("SELECT available, locked FROM balances WHERE symbol='USD'"))
    mining.step(1.0)                                            # konto gospodarstw domowych powstaje przy pierwszym kroku
    before = total()
    hours = int(job["core_hours"] / 128) + 2
    for _ in range(hours):
        mining.step(60.0)
    v = client.get("/mining", headers=h).json()
    assert v["compute"]["done"] == 1 and v["compute"]["earned"] == job["reward"]
    assert total() == before                                    # nagroda przyszła z gospodarki, prąd do sieci
    # Hosting: ta sama maszyna przełączona na hosting zaczyna zarabiać na abonamentach.
    assert client.post("/mining/cpu_role", json={"device": server["id"], "role": "hosting"}, headers=h).status_code == 200
    for _ in range(12):
        mining.step(60.0)
    v = client.get("/mining", headers=h).json()
    assert v["compute"]["hosting"]["plans"] == 32 and v["compute"]["hosting"]["occupied"] > 0
    assert v["compute"]["hosting"]["earned"] > 0
    assert total() == before
    r = client.post("/mining/coin", json={"device": server["id"], "coin": "VXC"}, headers=h)
    assert r.status_code == 400 and "nie kopie" in r.json()["detail"]
    r = client.post("/mining/hosting_price", json={"price": 99}, headers=h)
    assert r.status_code == 400


def test_dropping_a_job_costs_the_penalty(client):
    acc, key = _player(client, "zrywacz")
    h = {"X-API-Key": key}
    with transaction() as db:
        set_balance(db, acc, "USD", Decimal("5000"), Decimal("0"))
    assert client.post("/mining/buy", json={"model": "cpu1u"}, headers=h).status_code == 200
    v = client.get("/mining", headers=h).json()
    job = v["compute"]["offers"][0]
    client.post("/mining/job_accept", json={"id": job["id"]}, headers=h)
    cash = client.get("/mining", headers=h).json()["cash"]
    v = client.post("/mining/job_drop", json={"id": job["id"]}, headers=h).json()
    assert abs(cash - v["cash"] - job["penalty"]) < 0.011 and v["compute"]["failed"] == 1


def test_kotlin_parity_data_is_current(tmp_path):
    """android/.../compute_expected.json musi pochodzić z obecnego compute.py (python tools/compute_expected.py)."""
    import subprocess, sys, json
    from pathlib import Path
    root = Path(__file__).resolve().parents[2]
    path = root / "android/app/src/test/resources/compute_expected.json"
    before = path.read_text()
    subprocess.run([sys.executable, str(root / "tools/compute_expected.py")], check=True, capture_output=True)
    after = path.read_text()
    if after != before:
        path.write_text(before)
    assert json.loads(after) == json.loads(before), "uruchom: python tools/compute_expected.py"
