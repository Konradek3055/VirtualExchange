"""Etap 6: miniwykresy wielu instrumentów jednym zapytaniem – te same zamknięcia co /candles, wspólna pamięć."""
import time

from app import main
from test_candles import insert_trades


def test_sparks_match_candles_endpoint(client):
    insert_trades(3000, symbols=("AAA", "BBB"), start=time.time() - 4 * 3600, step=5, seed=11)
    got = client.get("/sparks?symbols=aaa,BBB,NIEMA,aaa").json()
    assert list(got) == ["AAA", "BBB", "NIEMA"]               # bez powtórzeń, w kolejności zapytania
    for sym in ("AAA", "BBB"):
        full = client.get(f"/candles/{sym}?limit=60&interval=5m").json()
        assert got[sym] == [[c["time"], c["close"]] for c in full] and len(full) > 40
    assert got["NIEMA"] == []


def test_sparks_cached_and_validated(client, monkeypatch):
    insert_trades(200, symbols=("AAA",), start=time.time() - 3600, step=10, seed=12)
    calls = []
    real = main.candles_store.get
    monkeypatch.setattr(main.candles_store, "get", lambda *a, **k: calls.append(a) or real(*a, **k))
    main._spark_cache.clear(); main._spark_body.clear()
    first = client.get("/sparks?symbols=AAA").json()
    for _ in range(5):
        assert client.get("/sparks?symbols=AAA").json() == first
    assert len(calls) == 1                                       # liczone raz na SPARK_TTL dla wszystkich
    assert client.get("/sparks?symbols=" + ",".join(f"S{i}" for i in range(65))).status_code == 400
    assert client.get("/sparks?symbols=" + "A" * 5000).status_code == 422
    assert client.get("/sparks").json() == {}


def test_sparks_fallback_while_history_builds(client, monkeypatch):
    insert_trades(300, symbols=("AAA",), start=time.time() - 3600, step=10, seed=13)
    main._spark_cache.clear(); main._spark_body.clear()
    expected = client.get("/sparks?symbols=AAA").json()
    main._spark_cache.clear(); main._spark_body.clear()
    monkeypatch.setattr(main.candles_store, "get", lambda *a, **k: None)     # świece jeszcze się budują
    assert client.get("/sparks?symbols=AAA").json() == expected


def test_concurrent_requests_compute_once(client, monkeypatch):
    """Po wygaśnięciu pamięci wiele równoczesnych zapytań liczy odpowiedź raz (bez lawiny przeliczeń)."""
    import threading
    insert_trades(300, symbols=("AAA", "BBB"), start=time.time() - 3600, step=10, seed=14)
    main._spark_cache.clear(); main._spark_body.clear()
    calls = []
    real = main._spark_rows

    def slow(*a):
        calls.append(1)
        time.sleep(0.2)
        return real(*a)

    monkeypatch.setattr(main, "_spark_rows", slow)
    results = []
    threads = [threading.Thread(target=lambda: results.append(client.get("/sparks?symbols=AAA,BBB").json()))
               for _ in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert len(calls) == 1 and len(results) == 8 and all(r == results[0] for r in results)
