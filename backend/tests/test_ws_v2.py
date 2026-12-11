"""Etap 4: gniazdo /ws/v2 – logowanie pierwszą wiadomością, limity przed zalogowaniem, subskrypcje,
zdarzenia konta tylko dla właściciela, ban i zmiana klucza zamykają gniazdo, stare /ws/market działa dalej.

Odbiór w TestClient nie ma limitu czasu, więc „czekanie na zdarzenie” to pętla ping → odpowiedzi aż do pong:
kolejność wiadomości jednego gniazda jest zachowana, więc test nigdy nie zawiśnie."""
import time
from decimal import Decimal as D

import pytest
from starlette.websockets import WebSocketDisconnect

from app import social, ws_hub
from app.db import connect, transaction
from app.engine import set_balance


def _reg(client, name):
    r = client.post("/auth/register", json={"username": name, "password": "sekret123"})
    assert r.status_code == 200, r.text
    return r.json()


def _owner(client):
    _reg(client, "Szef")
    with connect() as db:
        code = db.execute("SELECT value FROM server_settings WHERE key='owner_setup_code'").fetchone()["value"]
    return client.post("/auth/login", json={"username": "Szef", "password": "sekret123", "owner_code": code}).json()


def _login(ws, key):
    ws.send_json({"type": "auth", "key": key})
    assert ws.receive_json() == {"type": "hello", "v": 2}


def _drain(ws):
    """Wszystkie wiadomości do najbliższego pong."""
    ws.send_json({"type": "ping"})
    got = []
    while True:
        m = ws.receive_json()
        if m["type"] == "pong":
            return got
        got.append(m)


def _wait(ws, pred, tries=30):
    seen = []
    for _ in range(tries):
        for m in _drain(ws):
            seen.append(m)
            if pred(m):
                return m, seen
        time.sleep(0.25)                 # 4 pingi/s – poniżej limitu wiadomości od klienta
    raise AssertionError(f"brak oczekiwanego zdarzenia, przyszło: {seen}")


def _wait_closed(ws, tries=30):
    for _ in range(tries):
        try:
            _drain(ws)
        except WebSocketDisconnect as e:
            return e.code
        time.sleep(0.25)
    raise AssertionError("gniazdo nie zostało zamknięte")


def _trade(client, buyer, seller):
    sym = client.get("/assets").json()[0]["symbol"]
    with transaction() as db:
        set_balance(db, buyer["id"], "USD", D("100000"), D("0"))
        set_balance(db, seller["id"], sym, D("100"), D("0"))
    r = client.post("/orders", json={"symbol": sym, "side": "sell", "order_type": "limit", "quantity": "1",
                                     "price": "50"}, headers={"X-API-Key": seller["api_key"]})
    assert r.status_code == 200, r.text
    r = client.post("/orders", json={"symbol": sym, "side": "buy", "order_type": "market", "quantity": "1"},
                    headers={"X-API-Key": buyer["api_key"]})
    assert r.status_code == 200 and r.json()["trades"], r.text
    return sym


def _is_trade_event(m):
    return m["type"] == "account" and "trade" in m["reasons"]


def test_account_events_reach_only_the_owner(client):
    a, b, c = _reg(client, "Kupujacy"), _reg(client, "Postronny"), _reg(client, "Sprzedajacy")
    with client.websocket_connect("/ws/v2") as wa, client.websocket_connect("/ws/v2") as wb, \
            client.websocket_connect("/ws/v2") as wc:
        _login(wa, a["api_key"]); _login(wb, b["api_key"]); _login(wc, c["api_key"])
        for w in (wa, wb, wc):                             # najpierw własne powitania z rejestracji
            _wait(w, lambda m: m == {"type": "account", "reasons": ["notification"]})
        _trade(client, buyer=a, seller=c)
        _wait(wa, _is_trade_event)
        _wait(wc, _is_trade_event)
        # Zdarzenia wszystkich kont wychodzą w tym samym przejściu, więc gdyby B coś dostał, byłoby przed pong.
        assert _drain(wb) == []
        time.sleep(1.5)
        assert _drain(wb) == []

        with transaction() as db:                          # powiadomienie osobiste A – tylko do A
            social.notify(db, a["id"], "tylko dla A")
        _wait(wa, lambda m: m["type"] == "account" and "notification" in m["reasons"])
        assert all(m["type"] != "account" for m in _drain(wb))
        with transaction() as db:                          # ogłoszenie dla wszystkich – do każdego
            social.notify(db, None, "dla wszystkich", "broadcast")
        _wait(wb, lambda m: m["type"] == "account" and "notification" in m["reasons"])


def test_subscriptions_and_market_batches(client):
    a, c = _reg(client, "Widz"), _reg(client, "Handlarz")
    sym = client.get("/assets").json()[0]["symbol"]
    with client.websocket_connect("/ws/v2") as wa, client.websocket_connect("/ws/v2") as wn:
        _login(wa, a["api_key"]); _login(wn, c["api_key"])
        wa.send_json({"type": "subscribe", "symbols": [sym.lower()], "market": True})
        _trade(client, buyer=c, seller=_reg(client, "Trzeci"))
        _, seen = _wait(wa, lambda m: m["type"] == "market" and sym in m["symbols"])
        assert {"type": "update", "symbol": sym} in seen        # od razu, przed paczką rynku
        # wn nic nie subskrybuje: dostaje tylko zdarzenia własnego konta (kupił), żadnych update/market.
        _, seen = _wait(wn, _is_trade_event)
        assert all(m["type"] == "account" for m in seen)
        wa.send_json({"type": "unsubscribe", "symbols": [sym], "market": False})
        _drain(wa)
        _trade(client, buyer=c, seller=_reg(client, "Czwarty"))
        time.sleep(1.5)
        assert [m for m in _drain(wa) if m["type"] in ("update", "market")] == []


def test_login_required_and_validated(client, monkeypatch):
    monkeypatch.setattr(ws_hub, "AUTH_TIMEOUT", 0.3)
    with client.websocket_connect("/ws/v2") as ws:           # brak logowania → zamknięcie po limicie czasu
        with pytest.raises(WebSocketDisconnect) as e:
            ws.receive_json()
        assert e.value.code == ws_hub.CLOSE_TIMEOUT
    for first in ({"type": "auth", "key": "zly-klucz"}, {"type": "subscribe", "symbols": ["AAPL"]},
                  {"type": "auth", "key": "x" * 500}):
        with client.websocket_connect("/ws/v2") as ws:
            ws.send_json(first)
            with pytest.raises(WebSocketDisconnect) as e:
                ws.receive_json()
            assert e.value.code == ws_hub.CLOSE_UNAUTHORIZED
    with client.websocket_connect("/ws/v2") as ws:           # śmieci zamiast JSON
        ws.send_text("{nie json")
        with pytest.raises(WebSocketDisconnect) as e:
            ws.receive_json()
        assert e.value.code == ws_hub.CLOSE_UNAUTHORIZED


def test_pending_and_per_account_limits(client, monkeypatch):
    monkeypatch.setattr(ws_hub, "PENDING_PER_IP", 2)
    monkeypatch.setattr(ws_hub, "PER_ACCOUNT", 2)
    a = _reg(client, "Limitowany")
    with client.websocket_connect("/ws/v2"), client.websocket_connect("/ws/v2"):
        with pytest.raises(WebSocketDisconnect):             # trzecie niezalogowane z tego adresu – odmowa
            with client.websocket_connect("/ws/v2") as ws:
                ws.receive_json()
    with client.websocket_connect("/ws/v2") as w1, client.websocket_connect("/ws/v2") as w2:
        _login(w1, a["api_key"]); _login(w2, a["api_key"])
        with client.websocket_connect("/ws/v2") as w3:
            w3.send_json({"type": "auth", "key": a["api_key"]})
            with pytest.raises(WebSocketDisconnect) as e:
                w3.receive_json()
            assert e.value.code == ws_hub.CLOSE_TOO_MANY
    assert ws_hub.hub.pending_total == 0 and ws_hub.hub.pending_by_ip == {}


def test_too_many_subscriptions_or_messages_close_socket(client, monkeypatch):
    a = _reg(client, "Spamer")
    with client.websocket_connect("/ws/v2") as ws:
        _login(ws, a["api_key"])
        ws.send_json({"type": "subscribe", "symbols": [f"S{i}" for i in range(ws_hub.MAX_SUBSCRIPTIONS + 1)]})
        with pytest.raises(WebSocketDisconnect) as e:
            ws.receive_json()
        assert e.value.code == ws_hub.CLOSE_TOO_MANY
    monkeypatch.setattr(ws_hub, "MSG_BURST", 3)
    with client.websocket_connect("/ws/v2") as ws:
        _login(ws, a["api_key"])
        for _ in range(10):
            ws.send_json({"type": "ping"})
        codes = []
        try:
            while True:
                ws.receive_json()
        except WebSocketDisconnect as e:
            codes.append(e.code)
        assert codes == [ws_hub.CLOSE_TOO_MANY]


def test_ban_closes_socket_immediately(client):
    owner = _owner(client)
    p = _reg(client, "Oszust")
    with client.websocket_connect("/ws/v2") as ws:
        _login(ws, p["api_key"])
        r = client.post(f"/admin/players/{p['id']}/ban", json={"banned": True}, headers={"X-API-Key": owner["api_key"]})
        assert r.status_code == 200, r.text
        assert _wait_closed(ws, tries=8) == ws_hub.CLOSE_FORBIDDEN    # bez czekania na pełne sprawdzenie (30 s)
    with client.websocket_connect("/ws/v2") as ws:              # i nie zaloguje się ponownie
        ws.send_json({"type": "auth", "key": p["api_key"]})
        with pytest.raises(WebSocketDisconnect) as e:
            ws.receive_json()
        assert e.value.code == ws_hub.CLOSE_FORBIDDEN


def test_key_rotation_closes_old_sockets(client):
    p = _reg(client, "Ostrozny")
    with client.websocket_connect("/ws/v2") as ws:
        _login(ws, p["api_key"])
        new = client.post("/auth/rotate", headers={"X-API-Key": p["api_key"]}).json()["api_key"]
        assert _wait_closed(ws, tries=8) == ws_hub.CLOSE_UNAUTHORIZED
    with client.websocket_connect("/ws/v2") as ws:
        _login(ws, new)


def test_legacy_market_socket_still_works(client):
    with client.websocket_connect("/ws/market") as ws:
        assert ws.receive_json() == {"type": "connected", "symbol": "*"}
    with client.websocket_connect("/ws/AAPL") as ws:
        assert ws.receive_json() == {"type": "connected", "symbol": "AAPL"}
