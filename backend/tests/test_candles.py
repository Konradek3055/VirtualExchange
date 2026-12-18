"""Świece i statystyki liczone przy zapisie transakcji: zgodność ze starym liczeniem, uzupełnianie historii
(wznawialne, bez podwójnego liczenia przy równoczesnych transakcjach), zmiany wstecz, wycofania."""
import calendar
import math
import random
import time
from decimal import Decimal as D

import pytest

from app import candles
from app.db import connect, init_db, transaction
from app.engine import set_balance

SECONDS = {"1m": 60, "3m": 180, "5m": 300, "15m": 900, "30m": 1800, "1h": 3600, "4h": 14400, "1d": 86400}


def old_candles(symbol: str, sec: int) -> list[dict]:
    """Dotychczasowy algorytm z GET /candles – bez obcinania liczby transakcji (pełna prawda)."""
    with connect() as db:
        rows = db.execute("SELECT price,quantity,created_at FROM trades WHERE symbol=? ORDER BY id", (symbol,)).fetchall()
    result = {}
    for row in rows:
        ts = calendar.timegm(time.strptime(row["created_at"], "%Y-%m-%d %H:%M:%S"))
        label = time.strftime("%Y-%m-%d %H:%M", time.gmtime(ts // sec * sec))
        p, q = float(row["price"]), float(row["quantity"])
        c = result.setdefault(label, {"time": label, "open": p, "high": p, "low": p, "close": p, "volume": 0.0})
        c["high"], c["low"], c["close"], c["volume"] = max(c["high"], p), min(c["low"], p), p, c["volume"] + q
    # Po czasie, nie w kolejności transakcji: transakcja z datą wstecz (boty) w minucie bez wcześniejszych transakcji
    # trafiłaby inaczej na koniec listy (tak robił stary algorytm – patrz test_fallback_keeps_time_order).
    return sorted(result.values(), key=lambda c: c["time"])


def same(a: list[dict], b: list[dict]) -> bool:
    if [x["time"] for x in a] != [x["time"] for x in b]:
        return False
    return all(math.isclose(x[k], y[k], rel_tol=1e-12, abs_tol=1e-12) for x, y in zip(a, b)
               for k in ("open", "high", "low", "close", "volume"))


def insert_trades(n: int, symbols=("AAA", "BBB"), start=None, step=7.0, seed=1, db=None):
    rnd = random.Random(seed)
    start = start if start is not None else time.time() - n * step - 60
    rows = [(rnd.choice(symbols), f"{rnd.uniform(1, 500):.4f}", f"{rnd.uniform(0.001, 9):.6f}", 0, 0, 1, 1,
             time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(start + i * step))) for i in range(n)]
    sql = ("INSERT INTO trades(symbol,price,quantity,buy_order_id,sell_order_id,buyer_id,seller_id,created_at) "
           "VALUES(?,?,?,?,?,?,?,?)")
    if db is not None:
        db.executemany(sql, rows)
        return
    with transaction() as tx:
        tx.executemany(sql, rows)


@pytest.fixture
def fresh():
    init_db()
    return None


def all_match(symbols=("AAA", "BBB")):
    for s in symbols:
        for sec in SECONDS.values():
            got = candles.get(s, sec, 100000)
            assert got is not None
            assert same(got, old_candles(s, sec)), (s, sec)
    assert candles.verify() == []


def test_trigger_matches_old_algorithm_for_all_intervals(fresh):
    insert_trades(3000)
    all_match()


def test_history_backfill_is_resumable_and_never_double_counts(fresh, monkeypatch):
    # Stara baza: transakcje zapisane przed wprowadzeniem świec (bez wyzwalaczy).
    with transaction() as db:
        for t in ("trades_candles_ai", "trades_candles_au", "trades_candles_ad"):
            db.execute(f"DROP TRIGGER {t}")
        db.execute("DELETE FROM candle_state")
    insert_trades(5000, seed=2)
    candles.init()                                   # granica = najwyższe id, wyzwalacze od teraz
    with connect() as db:
        boundary, done = candles._state(db)
        assert boundary > 0 and done == 0 and not candles.ready(db)
    # Dopóki historia się uzupełnia, endpoint liczy starym sposobem (wynik poprawny).
    assert candles.get("AAA", 60, 100) is None
    # Paczka, potem nowe transakcje (ponad granicą – liczy je wyzwalacz), potem przerwanie w trakcie paczki.
    assert candles.backfill_step(batch=1500) is False
    insert_trades(700, seed=3, start=time.time() - 3000)
    real = candles.transaction

    class Boom(Exception):
        pass

    class Proxy:
        """Połączenie, które „pada” przy zapisie postępu – świece paczki już wstawione, postęp jeszcze nie."""
        def __init__(self, db):
            self.db = db

        def execute(self, sql, *args):
            if sql.startswith("UPDATE candle_state"):
                raise Boom()
            return self.db.execute(sql, *args)

        def __getattr__(self, name):
            return getattr(self.db, name)

    from contextlib import contextmanager

    @contextmanager
    def crashing():
        with real() as db:
            yield Proxy(db)

    monkeypatch.setattr(candles, "transaction", crashing)
    with pytest.raises(Boom):
        candles.backfill_step(batch=1500)
    monkeypatch.setattr(candles, "transaction", real)
    with connect() as db:
        assert candles._state(db)[1] == 1500         # przerwana paczka wycofana w całości
    candles.backfill_all(pause=0)
    candles.backfill_all(pause=0)                     # drugi raz nic nie zmienia
    all_match()


def test_backdated_and_deleted_trades_are_recomputed(fresh):
    insert_trades(800, seed=4)
    with transaction() as db:
        ids = [r["id"] for r in db.execute("SELECT id FROM trades WHERE symbol='AAA' ORDER BY id LIMIT 50")]
        for i, tid in enumerate(ids):            # jak boty: przesunięcie czasu pierwszych transakcji
            db.execute("UPDATE trades SET created_at=? WHERE id=?",
                       (time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(time.time() - 90000 + i * 600)), tid))
        db.execute("DELETE FROM trades WHERE id=?", (ids[-1] + 1,))
        db.execute("UPDATE trades SET price='1234.5' WHERE symbol='BBB' AND id=(SELECT MAX(id) FROM trades WHERE symbol='BBB')")
    with connect() as db:
        assert {r[0] for r in db.execute("SELECT symbol FROM candle_dirty")} >= {"AAA"}
    all_match()
    with connect() as db:
        assert db.execute("SELECT COUNT(*) FROM candle_dirty").fetchone()[0] == 0


def test_rolled_back_trade_leaves_no_candle_and_bad_time_never_blocks_a_trade(fresh):
    insert_trades(50, seed=5)
    before = candles.get("AAA", 60, 1000)
    with pytest.raises(RuntimeError):
        with transaction() as db:
            insert_trades(10, seed=6, db=db)
            raise RuntimeError("wycofanie zlecenia")
    assert candles.get("AAA", 60, 1000) == before
    with transaction() as db:      # zły czas nie może przerwać zapisu transakcji
        db.execute("INSERT INTO trades(symbol,price,quantity,buy_order_id,sell_order_id,buyer_id,seller_id,created_at) "
                   "VALUES('CCC','abc','2',0,0,1,1,'nie-data')")
    assert candles.get("CCC", 60, 10)[0]["volume"] == 2.0


def test_returns_full_limit_even_with_many_trades_per_minute(client):
    # Ponad 60 transakcji na minutę: stare liczenie zwracało mniej świec, niż żądano.
    insert_trades(6000, symbols=("AAA",), step=0.5, seed=7)
    got = client.get("/candles/AAA?limit=50&interval=1m").json()
    assert len(got) == 50 and same(got, old_candles("AAA", 60)[-50:])


def test_engine_trades_and_api_use_the_new_candles(client):
    a = client.post("/accounts", json={"username": "kupiec"}).json()
    b = client.post("/accounts", json={"username": "sprzedawca"}).json()
    with transaction() as db:
        set_balance(db, a["id"], "USD", D("100000"), D("0"))
    sym = client.get("/assets").json()[0]["symbol"]
    with transaction() as db:
        set_balance(db, b["id"], sym, D("1000"), D("0"))
    for i in range(5):
        r = client.post("/orders", json={"symbol": sym, "side": "sell", "order_type": "limit", "quantity": "2",
                                         "price": str(100 + i)}, headers={"X-API-Key": b["api_key"]})
        assert r.status_code == 200, r.json()
        r = client.post("/orders", json={"symbol": sym, "side": "buy", "order_type": "market", "quantity": "2"},
                        headers={"X-API-Key": a["api_key"]})
        assert r.status_code == 200, r.json()
    for iv, sec in SECONDS.items():
        got = client.get(f"/candles/{sym}?limit=1000&interval={iv}").json()
        assert same(got, old_candles(sym, sec)), iv
    assert candles.verify() == []


def test_stats_match_previous_semantics(client):
    now = time.time()
    insert_trades(2000, symbols=("AAPL",), start=now - 20 * 3600, step=30, seed=8)
    insert_trades(30, symbols=("AAPL",), start=now - 3 * 86400, step=60, seed=9)   # poza oknem 24 h
    new = client.get("/stats").json()
    with transaction() as db:      # wymuszenie starego liczenia z transakcji
        db.execute("UPDATE candle_state SET value=value+1000000000 WHERE key='boundary'")
    old = client.get("/stats").json()
    with transaction() as db:
        db.execute("UPDATE candle_state SET value=value-1000000000 WHERE key='boundary'")
    assert set(new) == set(old)
    for sym in old:
        n, o = new[sym], old[sym]
        assert n["trades"] == o["trades"] and n["holders"] == o["holders"]
        assert math.isclose(n["change_pct"], o["change_pct"], abs_tol=1e-3)
        assert math.isclose(float(n["volume_usd"]), float(o["volume_usd"]), rel_tol=1e-9, abs_tol=1e-6)
        if o["high"] is None:
            assert n["high"] is None and n["low"] is None
        else:
            assert math.isclose(float(n["high"]), float(o["high"]), rel_tol=1e-12)
            assert math.isclose(float(n["low"]), float(o["low"]), rel_tol=1e-12)
    assert new["AAPL"]["trades"] == 2000


def test_verify_detects_inconsistency(fresh):
    insert_trades(200, seed=10)
    assert candles.verify() == []
    with transaction() as db:
        db.execute("UPDATE candles SET trades=trades+1 WHERE symbol='AAA' AND iv=3600 "
                   "AND bucket=(SELECT MIN(bucket) FROM candles WHERE symbol='AAA' AND iv=3600)")
    assert any("AAA 3600s" in p for p in candles.verify())


def test_backfill_stops_cleanly_and_resumes(fresh):
    import threading
    with transaction() as db:
        for t in ("trades_candles_ai", "trades_candles_au", "trades_candles_ad"):
            db.execute(f"DROP TRIGGER {t}")
        db.execute("DELETE FROM candle_state")
    insert_trades(3000, seed=11)
    candles.init()
    stop = threading.Event()
    stop.set()                                   # serwer się zamyka – nic nie zaczynamy
    assert candles.backfill_all(pause=0, stop=stop) is False
    with connect() as db:
        assert candles._state(db)[1] == 0
    assert candles.backfill_all(pause=0) is True  # kolejny start wznawia i kończy
    all_match()


def test_incremental_candles_since(client):
    # Historia sprzed doby: wynik nie zależy od tego, czy w trakcie testu zaczyna się nowa minuta (losowy błąd w CI).
    insert_trades(600, symbols=("AAA",), step=20, seed=12, start=time.time() - 86400 - 600 * 20)
    full = client.get("/candles/AAA?limit=1000&interval=1m").json()
    assert len(full) > 100
    pivot = full[-5]["time"]
    since = calendar.timegm(time.strptime(pivot, "%Y-%m-%d %H:%M"))
    part = client.get(f"/candles/AAA?limit=1000&interval=1m&since={since}").json()
    assert part == full[-5:]                                         # od przedziału since, łącznie z bieżącym
    mid = client.get(f"/candles/AAA?limit=1000&interval=1m&since={since + 30}").json()
    assert mid == full[-5:]                                          # środek przedziału = cały przedział
    # Nowa transakcja w bieżącej świecy: przyrost zawiera zaktualizowaną świecę.
    last_ts = calendar.timegm(time.strptime(full[-1]["time"], "%Y-%m-%d %H:%M"))
    with transaction() as db:
        db.execute("INSERT INTO trades(symbol,price,quantity,buy_order_id,sell_order_id,buyer_id,seller_id,created_at) "
                   "VALUES('AAA','999','3',0,0,1,1,?)", (time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(last_ts + 5)),))
    again = client.get(f"/candles/AAA?limit=1000&interval=1m&since={last_ts}").json()
    assert len(again) == 1 and again[0]["close"] == 999 and again[0]["volume"] == full[-1]["volume"] + 3
    assert client.get(f"/candles/AAA?interval=1m&since={last_ts + 3600}").json() == []
    assert client.get("/candles/AAA?interval=1m&since=-1").status_code == 400
    assert client.get("/candles/AAA?interval=1m&since=abc").status_code == 422
    # Ta sama semantyka, gdy historia świec jeszcze się uzupełnia (stare liczenie z transakcji).
    with transaction() as db:
        db.execute("UPDATE candle_state SET value=value+1000000000 WHERE key='boundary'")
    old = client.get(f"/candles/AAA?limit=1000&interval=1m&since={since}").json()
    with transaction() as db:
        db.execute("UPDATE candle_state SET value=value-1000000000 WHERE key='boundary'")
    assert same(old, client.get(f"/candles/AAA?limit=1000&interval=1m&since={since}").json())


def test_fallback_keeps_time_order(client, monkeypatch):
    """Tryb zapasowy /candles (historia świec jeszcze się buduje): świeca z transakcji z datą wstecz w minucie bez
    innych transakcji ląduje na swoim miejscu, nie na końcu (stary algorytm dokładał ją na koniec)."""
    now = time.time() // 60 * 60
    insert_trades(30, symbols=("AAA",), start=now - 3600, step=60, seed=21)     # minuty -60 … -31
    insert_trades(1, symbols=("AAA",), start=now - 7200, seed=22)               # później dopisana, 2 h wstecz
    monkeypatch.setattr(candles, "get", lambda *a, **k: None)
    got = client.get("/candles/AAA?limit=100&interval=1m").json()
    assert [c["time"] for c in got] == sorted(c["time"] for c in got) and len(got) == 31
    assert same(got, old_candles("AAA", 60))
