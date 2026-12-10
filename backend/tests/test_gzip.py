"""Etap 2: kompresja odpowiedzi – tylko gdy klient o nią prosi, treść identyczna, małe odpowiedzi i gniazda bez zmian."""
import gzip
import json

from app.db import transaction


def _trades(n=3000):
    import time
    start = time.time() - n * 30
    rows = [("AAA", f"{100 + (i % 50) * 0.37:.2f}", "1.5", 0, 0, 1, 1, time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(start + i * 30)))
            for i in range(n)]
    with transaction() as db:
        db.executemany("INSERT INTO trades(symbol,price,quantity,buy_order_id,sell_order_id,buyer_id,seller_id,created_at) "
                       "VALUES(?,?,?,?,?,?,?,?)", rows)


def test_large_responses_are_gzipped_only_on_request(client):
    _trades()
    url = "/candles/AAA?limit=1000&interval=1m"
    plain = client.get(url, headers={"Accept-Encoding": "identity"})
    zipped = client.get(url, headers={"Accept-Encoding": "gzip"})
    assert plain.status_code == zipped.status_code == 200
    assert "content-encoding" not in plain.headers
    assert zipped.headers["content-encoding"] == "gzip" and "Accept-Encoding" in zipped.headers.get("vary", "")
    assert zipped.json() == plain.json() and len(plain.json()) == 1000
    assert zipped.num_bytes_downloaded < len(plain.content) * 0.4          # świece kompresują się kilkukrotnie
    # Nagłówki bezpieczeństwa zostają na skompresowanej odpowiedzi.
    assert zipped.headers["x-content-type-options"] == "nosniff" and zipped.headers["cache-control"] == "no-store"


def test_small_responses_and_errors_stay_uncompressed(client):
    r = client.get("/health", headers={"Accept-Encoding": "gzip"})
    assert r.status_code == 200 and "content-encoding" not in r.headers
    acc = client.post("/accounts", json={"username": "maly"}, headers={"Accept-Encoding": "gzip"})
    assert acc.status_code == 200 and "content-encoding" not in acc.headers      # odpowiedź z kluczem API < 1 KB
    r = client.get("/candles/AAA?interval=zly", headers={"Accept-Encoding": "gzip"})
    assert r.status_code == 400 and "content-encoding" not in r.headers


def test_raw_bytes_are_valid_gzip_for_any_client(client):
    # Klient, który sam rozpakowuje (jak OkHttp czy Cloudflare): surowe bajty to poprawny gzip z tym samym JSON-em.
    _trades(500)
    with client.stream("GET", "/candles/AAA?limit=500&interval=1m", headers={"Accept-Encoding": "gzip"}) as r:
        raw = b"".join(r.iter_raw())
    assert json.loads(gzip.decompress(raw)) == client.get("/candles/AAA?limit=500&interval=1m").json()


def test_websocket_is_not_affected(client):
    with client.websocket_connect("/ws/market") as ws:
        assert ws.receive_json()["type"] == "connected"
