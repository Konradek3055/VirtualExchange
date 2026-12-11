"""Kilka procesów serwera (VE_WORKERS): jeden lider prac w tle, aktualizacje rynku i zmiany dostępu między procesami."""
import time
from decimal import Decimal as D

from app import leader, social, ws_hub
from app.db import transaction


def test_leader_lock_is_exclusive_and_released(tmp_path):
    a, b = leader.FileLock(tmp_path / "x.leader"), leader.FileLock(tmp_path / "x.leader")
    assert a.acquire() and not b.acquire()          # drugi proces (osobny uchwyt) nie zostanie liderem
    a.release()
    assert b.acquire()                               # po śmierci/zamknięciu lidera blokadę przejmuje inny
    b.release()


def test_limits_are_shared_between_workers(monkeypatch):
    monkeypatch.setenv("VE_WORKERS", "4")
    assert leader.workers() == 4
    assert social._share(15.0, 40) == dict(rate=3.75, burst=10)
    assert social._share(10 / 60, 10)["burst"] == 3
    monkeypatch.setenv("VE_WORKERS", "nie-liczba")
    assert leader.workers() == 1


def _reg(client, name):
    r = client.post("/auth/register", json={"username": name, "password": "sekret123"})
    assert r.status_code == 200, r.text
    return r.json()


def test_trade_from_another_process_reaches_subscriber(client, monkeypatch):
    """Transakcja zapisana poza tym procesem (tu: wprost do bazy) – gracz dostaje update i paczkę rynku."""
    from test_ws_v2 import _login, _wait
    a = _reg(client, "Obserwator")
    ws_hub.hub.cross_process = True
    sym = client.get("/assets").json()[0]["symbol"]
    with client.websocket_connect("/ws/v2") as ws:
        _login(ws, a["api_key"])
        ws.send_json({"type": "subscribe", "symbols": [sym], "market": True})
        with transaction() as db:                     # „inny proces” – bez notify() w tym procesie
            ids = [db.execute("INSERT INTO orders(account_id,symbol,side,order_type,quantity,remaining,status) "
                              "VALUES(?,?,?,'market','1','0','FILLED')", (a["id"], sym, side)).lastrowid for side in ("buy", "sell")]
            db.execute("INSERT INTO trades(symbol,price,quantity,buy_order_id,sell_order_id,buyer_id,seller_id) "
                       "VALUES(?,?,?,?,?,?,?)", (sym, "10", "1", ids[0], ids[1], a["id"], a["id"]))
        _, seen = _wait(ws, lambda m: m["type"] == "market" and sym in m["symbols"])
        assert {"type": "update", "symbol": sym} in seen


def test_access_change_in_another_process_closes_socket(client):
    """Ban w innym procesie: licznik dostępu w bazie → ten proces od razu sprawdza swoje gniazda."""
    from test_ws_v2 import _login, _wait_closed
    p = _reg(client, "Zbanowany")
    ws_hub.hub.cross_process = True
    with client.websocket_connect("/ws/v2") as ws:
        _login(ws, p["api_key"])
        with transaction() as db:
            db.execute("UPDATE accounts SET banned=1 WHERE id=?", (p["id"],))
        ws_hub.bump_access_version()                  # to robi access_changed() w procesie, który zbanował
        assert _wait_closed(ws, tries=12) == ws_hub.CLOSE_FORBIDDEN
