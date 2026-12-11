"""Pomiar pojedynczych zapytań w procesie (bez sieci): czas serwera i rozmiar odpowiedzi.

Przykład:
    python tools/loadtest/bench.py --db data/loadtest.sqlite3 --keys data/loadtest_keys.txt --out wynik.md

Mierzy dokładnie te zapytania, które dziś wysyła aplikacja:
  - po każdym sygnale WebSocket (refreshLive),
  - co 5 s (refreshAll, bez miniwykresów),
  - co 30 s miniwykresy (świece 5m dla 32 instrumentów).
Pętle tła serwera są wyłączone, żeby wynik był powtarzalny. Wynik: tabela Markdown (mediana, p95, KB).
"""
from __future__ import annotations

import argparse
import os
import statistics
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "backend"))


def pct(xs: list[float], p: float) -> float:
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(round(p / 100 * (len(xs) - 1))))]


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--db", required=True)
    ap.add_argument("--keys", required=True)
    ap.add_argument("--symbol", default="AAPL")
    ap.add_argument("--repeat", type=int, default=15)
    ap.add_argument("--out", default="")
    a = ap.parse_args()
    os.environ["VE_DB_PATH"] = str(Path(a.db).resolve())
    os.environ["VE_RATE_LIMIT_ENABLED"] = "0"
    from fastapi.testclient import TestClient
    from app.main import app
    from app.db import init_db

    # Stan jak po starcie serwera: migracje i (od etapu 1) uzupełniona historia świec.
    t = time.perf_counter()
    init_db()
    try:
        from app import candles
        candles.backfill_all(pause=0)
    except ImportError:
        pass
    print(f"Przygotowanie bazy: {time.perf_counter() - t:.1f} s")

    key = Path(a.keys).read_text(encoding="utf-8").split()[0]
    h = {"X-API-Key": key}
    c = TestClient(app)          # bez kontekstu: bez pętli tła (boty, kopalnia, gospodarka)
    s = a.symbol
    live = ["assets", f"orderbook/{s}", f"trades/{s}", f"candles/{s}?limit=2000&interval=1m", "stats", "me", "portfolio", "orders"]
    full = ["market/sentiment", "notifications", "me/trades?limit=200", "me/positions"]
    syms = [x["symbol"] for x in c.get("/assets").json()][:32]
    rows = []

    def measure(path: str, group: str) -> tuple[float, float, int]:
        times, size, wire, status = [], 0, 0, 0
        for _ in range(a.repeat):
            t = time.perf_counter()
            r = c.get("/" + path, headers={**h, "Accept-Encoding": "gzip"})     # jak aplikacja (OkHttp)
            times.append((time.perf_counter() - t) * 1000)
            size, wire, status = len(r.content), r.num_bytes_downloaded, r.status_code
        rows.append((group, path, status, statistics.median(times), pct(times, 95), size, wire))
        return statistics.median(times), pct(times, 95), wire

    for p in live:
        measure(p, "po sygnale")
    for p in full:
        measure(p, "co 5 s")
    spark_t, spark_b = 0.0, 0
    for sym in syms:
        m, _, b = measure(f"candles/{sym}?limit=60&interval=5m", "miniwykresy")
        spark_t += m
        spark_b += b
    live_ms = sum(r[3] for r in rows if r[0] == "po sygnale")
    live_kb = sum(r[5] for r in rows if r[0] == "po sygnale") / 1024
    live_wire = sum(r[6] for r in rows if r[0] == "po sygnale") / 1024
    out = ["| grupa | zapytanie | status | mediana ms | p95 ms | KB | KB w sieci |", "|---|---|---|---|---|---|---|"]
    for g, p, st, med, p95, size, wire in rows:
        if g == "miniwykresy":
            continue
        out.append(f"| {g} | `{p}` | {st} | {med:.1f} | {p95:.1f} | {size / 1024:.1f} | {wire / 1024:.1f} |")
    out.append(f"| miniwykresy | {len(syms)} × `candles/*?limit=60&interval=5m` | – | {spark_t:.1f} (suma) | – | – | {spark_b / 1024:.1f} |")
    out.append(f"| **razem po sygnale** | 8 zapytań | – | **{live_ms:.1f}** | – | **{live_kb:.1f}** | **{live_wire:.1f}** |")
    text = "\n".join(out)
    print(text)
    if a.out:
        Path(a.out).write_text(text + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
