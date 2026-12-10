"""Symulowani gracze przez prawdziwą sieć (lokalnie albo przez Cloudflare Tunnel).

Przykład:
    python tools/loadtest/clients.py --url http://127.0.0.1:8000 --keys data/loadtest_keys.txt --clients 50 --duration 60

Każdy klient zachowuje się jak dzisiejsza aplikacja (stan z commitu, na którym mierzymy):
  - gniazdo /ws/market; po sygnale – jedno odświeżenie naraz (sygnały w trakcie odświeżania łączą się w jedno,
    jak w aplikacji, gdzie kolejne odświeżenie zaczyna się zaraz po poprzednim),
  - odświeżenie po sygnale: assets, orderbook, trades, candles 2000×1m, stats, me, portfolio, orders,
  - co 5 s pełne odświeżenie (rynek + konto + powiadomienia, me/trades i pozycje co 30 s),
  - co 30 s miniwykresy: candles 60×5m dla 32 instrumentów.
Flaga --mode=v2 będzie później mierzyć nowe zachowanie aplikacji (po etapach 3–5).

Wynik: zapytania na sekundę, opóźnienia p50/p95/p99 na grupę, bajty przesłane siecią (po kompresji),
kody 429/5xx, rozłączenia gniazd. --json zapisuje surowe podsumowanie.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import random
import statistics
import time
from collections import defaultdict
from pathlib import Path

import httpx
import websockets


class Stats:
    def __init__(self) -> None:
        self.lat: dict[str, list[float]] = defaultdict(list)
        self.codes: dict[int, int] = defaultdict(int)
        self.bytes = 0
        self.requests = 0
        self.errors = 0
        self.error_kinds: dict[str, int] = defaultdict(int)
        self.ws_messages = 0
        self.ws_drops = 0
        self.refreshes = 0

    def pct(self, xs: list[float], p: float) -> float:
        if not xs:
            return float("nan")
        xs = sorted(xs)
        return xs[min(len(xs) - 1, int(round(p / 100 * (len(xs) - 1))))]


async def get(http: httpx.AsyncClient, st: Stats, group: str, path: str, key: str) -> None:
    t = time.perf_counter()
    try:
        r = await http.get(path, headers={"X-API-Key": key})
        st.codes[r.status_code] += 1
        st.bytes += r.num_bytes_downloaded
    except Exception as e:
        st.errors += 1
        st.error_kinds[f"{type(e).__name__} {path.split('?')[0]}"] += 1
    st.requests += 1
    st.lat[group].append((time.perf_counter() - t) * 1000)


async def client(i: int, url: str, key: str, symbols: list[str], symbol: str, stop: float, st: Stats) -> None:
    ws_url = url.replace("https://", "wss://").replace("http://", "ws://").rstrip("/") + "/ws/market"
    tick = asyncio.Event()
    limits = httpx.Limits(max_connections=4, max_keepalive_connections=4)
    async with httpx.AsyncClient(base_url=url, timeout=30, limits=limits, headers={"Accept-Encoding": "gzip"}) as http:

        async def socket() -> None:
            while time.time() < stop:
                try:
                    async with websockets.connect(ws_url, ping_interval=20, open_timeout=15) as ws:
                        while time.time() < stop:
                            await asyncio.wait_for(ws.recv(), timeout=max(0.1, stop - time.time()))
                            st.ws_messages += 1
                            tick.set()
                except asyncio.TimeoutError:
                    return
                except Exception:
                    if time.time() < stop:
                        st.ws_drops += 1
                        await asyncio.sleep(2)

        async def live() -> None:
            while time.time() < stop:
                try:
                    await asyncio.wait_for(tick.wait(), timeout=max(0.1, stop - time.time()))
                except asyncio.TimeoutError:
                    return
                tick.clear()
                st.refreshes += 1
                for p in ["/assets", f"/orderbook/{symbol}", f"/trades/{symbol}", f"/candles/{symbol}?limit=2000&interval=1m",
                          "/stats", "/me", "/portfolio", "/orders"]:
                    await get(http, st, "po sygnale", p, key)

        async def periodic() -> None:
            n = 0
            await asyncio.sleep(random.uniform(0, 5))
            while time.time() < stop:
                for p in ["/assets", f"/orderbook/{symbol}", f"/trades/{symbol}", f"/candles/{symbol}?limit=2000&interval=1m",
                          "/stats", "/market/sentiment", "/notifications", "/me", "/portfolio", "/orders"]:
                    await get(http, st, "co 5 s", p, key)
                if n % 6 == 0:
                    for p in ["/me/trades?limit=200", "/me/positions"]:
                        await get(http, st, "co 5 s", p, key)
                    for s in symbols[:32]:
                        await get(http, st, "miniwykresy", f"/candles/{s}?limit=60&interval=5m", key)
                n += 1
                await asyncio.sleep(5)

        await asyncio.gather(socket(), live(), periodic())


async def run(a) -> dict:
    keys = Path(a.keys).read_text(encoding="utf-8").split()
    if len(keys) < a.clients:
        raise SystemExit(f"Za mało kluczy w {a.keys}: {len(keys)} < {a.clients}")
    async with httpx.AsyncClient(base_url=a.url, timeout=30) as http:
        symbols = [x["symbol"] for x in (await http.get("/assets")).json()]
    st = Stats()
    t0 = time.time()
    stop = t0 + a.duration
    await asyncio.gather(*(client(i, a.url, keys[i], symbols, a.symbol, stop, st) for i in range(a.clients)))
    took = time.time() - t0
    summary = dict(clients=a.clients, duration_s=round(took, 1), requests=st.requests, rps=round(st.requests / took, 1),
                   wire_mb=round(st.bytes / 1e6, 2), wire_kbps_per_client=round(st.bytes / took / 1024 / a.clients, 1),
                   codes=dict(st.codes), errors=st.errors, error_kinds=dict(st.error_kinds), ws_messages=st.ws_messages, ws_drops=st.ws_drops,
                   refreshes_after_signal=st.refreshes,
                   latency_ms={g: dict(p50=round(st.pct(v, 50), 1), p95=round(st.pct(v, 95), 1), p99=round(st.pct(v, 99), 1),
                                       n=len(v)) for g, v in st.lat.items()})
    return summary


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--url", required=True, help="adres serwera, np. http://127.0.0.1:8000 albo https://gra.twojadomena.pl")
    ap.add_argument("--keys", required=True)
    ap.add_argument("--clients", type=int, default=50)
    ap.add_argument("--duration", type=int, default=60)
    ap.add_argument("--symbol", default="AAPL")
    ap.add_argument("--json", default="")
    a = ap.parse_args()
    s = asyncio.run(run(a))
    print(json.dumps(s, ensure_ascii=False, indent=2))
    if a.json:
        Path(a.json).write_text(json.dumps(s, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
