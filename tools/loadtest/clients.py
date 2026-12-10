"""Symulowani gracze przez prawdziwą sieć (lokalnie albo przez Cloudflare Tunnel).

Przykład:
    python tools/loadtest/clients.py --url http://127.0.0.1:8000 --keys data/loadtest_keys.txt --clients 50 --duration 60

Każdy klient zachowuje się jak dzisiejsza aplikacja (stan z commitu, na którym mierzymy):
  - gniazdo /ws/market; po sygnale – jedno odświeżenie naraz (sygnały w trakcie odświeżania łączą się w jedno,
    jak w aplikacji, gdzie kolejne odświeżenie zaczyna się zaraz po poprzednim),
  - odświeżenie po sygnale: assets, orderbook, trades, candles 2000×1m, stats, me, portfolio, orders,
  - co 5 s pełne odświeżenie (rynek + konto + powiadomienia, me/trades i pozycje co 30 s),
  - co 30 s miniwykresy: candles 60×5m dla 32 instrumentów.
--mode v2 – zachowanie aplikacji od etapu 3 (planista odświeżania, te same progi co RefreshPlanner.kt):
  rynek oglądanego instrumentu po sygnale dla niego najwyżej raz na 1 s (bez sygnałów co 5 s), lista aktywów
  i konto po dowolnym sygnale najwyżej co 3 s (inaczej co 5 s), statystyki/ranking/nastroje co 15 s,
  powiadomienia co 5 s, miniwykresy co 30 s; czat nie wywołuje odświeżania; jedno pobieranie naraz.
W obu trybach mierzona jest „świeżość rynku”: czas od sygnału transakcji na oglądanym instrumencie do końca
pobrania danych, które ją uwzględniają.
--mode v3 – jak v2, plus świece przyrostowo (`?since=` od ostatniej świecy, całość co 5 min albo przy niespójności;
  jak CandleSync.kt w aplikacji).

Wynik: zapytania na sekundę, opóźnienia p50/p95/p99 na grupę, bajty przesłane siecią (po kompresji),
kody 429/5xx, rozłączenia gniazd. --json zapisuje surowe podsumowanie.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import random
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
        self.account_events = 0
        self.ws_drops = 0
        self.ws_drop_kinds: dict[str, int] = defaultdict(int)
        self.refreshes = 0
        self.freshness: list[float] = []

    def pct(self, xs: list[float], p: float) -> float:
        if not xs:
            return float("nan")
        xs = sorted(xs)
        return xs[min(len(xs) - 1, int(round(p / 100 * (len(xs) - 1))))]


async def get(http: httpx.AsyncClient, st: Stats, group: str, path: str, key: str):
    t = time.perf_counter()
    r = None
    try:
        r = await http.get(path, headers={"X-API-Key": key})
        st.codes[r.status_code] += 1
        st.bytes += r.num_bytes_downloaded
    except Exception as e:
        st.errors += 1
        st.error_kinds[f"{type(e).__name__} {path.split('?')[0]}"] += 1
    st.requests += 1
    st.lat[group].append((time.perf_counter() - t) * 1000)
    return r


async def client(i: int, url: str, key: str, symbols: list[str], symbol: str, stop: float, st: Stats) -> None:
    ws_url = url.replace("https://", "wss://").replace("http://", "ws://").rstrip("/") + "/ws/market"
    tick = asyncio.Event()
    limits = httpx.Limits(max_connections=4, max_keepalive_connections=4)
    async with httpx.AsyncClient(base_url=url, timeout=30, limits=limits, headers={"Accept-Encoding": "gzip"}) as http:

        pending = {"since": None}

        async def socket() -> None:
            while time.time() < stop:
                try:
                    async with websockets.connect(ws_url, ping_interval=20, open_timeout=15) as ws:
                        while time.time() < stop:
                            msg = await asyncio.wait_for(ws.recv(), timeout=max(0.1, stop - time.time()))
                            st.ws_messages += 1
                            if signal_symbol(msg) in ("*", symbol) and pending["since"] is None:
                                pending["since"] = time.perf_counter()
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
                covered, pending["since"] = pending["since"], None
                for p in ["/assets", f"/orderbook/{symbol}", f"/trades/{symbol}", f"/candles/{symbol}?limit=2000&interval=1m",
                          "/stats", "/me", "/portfolio", "/orders"]:
                    await get(http, st, "po sygnale", p, key)
                if covered is not None:
                    st.freshness.append((time.perf_counter() - covered) * 1000)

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


def signal_symbol(text) -> str | None:
    """Jak signalSymbol() w aplikacji: update → instrument, czat → None, inne → "*"."""
    try:
        o = json.loads(text)
    except Exception:
        return "*"
    if o.get("type") == "update":
        return o.get("symbol") or "*"
    return None if o.get("type") == "chat" else "*"


# Progi jak w RefreshPlanner.kt (ms).
MARKET_MIN, MARKET_MAX, SIGNAL_MIN, PERIOD, SLOW, SPARKS = 1000, 5000, 3000, 5000, 15000, 30000


def label_epoch(label: str) -> int:
    import calendar
    return calendar.timegm(time.strptime(label, "%Y-%m-%d %H:%M"))


async def client_v2(i: int, url: str, key: str, symbols: list[str], symbol: str, stop: float, st: Stats,
                    incremental: bool = False, push: bool = False, batch_sparks: bool = False) -> None:
    ws_url = url.replace("https://", "wss://").replace("http://", "ws://").rstrip("/") + ("/ws/v2" if push else "/ws/market")
    limits = httpx.Limits(max_connections=4, max_keepalive_connections=4)
    sig = {"market": 0, "any": 0, "since": None, "acct": 0, "notif": 0}
    last = {}
    handled = {"market": 0, "assets": 0, "account": 0, "acct": 0, "notif": 0}
    trades_at = [0.0]
    raw = {"candles": [], "full_at": 0.0}      # v3: świece w pamięci do pobierania przyrostowego

    def since(part: str, now: float) -> float:
        return (now - last[part]) * 1000 if part in last else 1e18

    async with httpx.AsyncClient(base_url=url, timeout=30, limits=limits, headers={"Accept-Encoding": "gzip"}) as http:

        async def socket() -> None:
            while time.time() < stop:
                try:
                    async with websockets.connect(ws_url, ping_interval=20, open_timeout=15) as ws:
                        if push:                       # v4: logowanie pierwszą wiadomością, subskrypcja oglądanego
                            await ws.send(json.dumps({"type": "auth", "key": key}))
                            hello = json.loads(await asyncio.wait_for(ws.recv(), 10))
                            if hello.get("type") != "hello":
                                raise RuntimeError(f"brak hello: {hello}")
                            await ws.send(json.dumps({"type": "subscribe", "symbols": [symbol], "market": True}))
                        while time.time() < stop:
                            msg = await asyncio.wait_for(ws.recv(), timeout=max(0.1, stop - time.time()))
                            st.ws_messages += 1
                            if push:
                                m = json.loads(msg)
                                if m.get("type") == "account":
                                    st.account_events += 1
                                    sig["acct"] += 1
                                    if "notification" in m.get("reasons", []):
                                        sig["notif"] += 1
                                    continue
                                target = m.get("symbol") if m.get("type") == "update" else ("~" if m.get("type") == "market" else None)
                            else:
                                target = signal_symbol(msg)
                            if target is None:
                                continue
                            sig["any"] += 1
                            if target in ("*", symbol):
                                sig["market"] += 1
                                if sig["since"] is None:
                                    sig["since"] = time.perf_counter()
                except asyncio.TimeoutError:
                    return
                except Exception as e:
                    if time.time() < stop:
                        st.ws_drops += 1
                        code = getattr(getattr(e, "rcvd", None), "code", None) or getattr(e, "status_code", None)
                        st.ws_drop_kinds[f"{type(e).__name__}:{code}"] += 1
                        await asyncio.sleep(2)

        async def loop() -> None:
            await asyncio.sleep(random.uniform(0, 0.25))
            while time.time() < stop:
                now = time.monotonic()
                m_seq, a_seq = sig["market"], sig["any"]
                due = set()
                if since("market", now) >= MARKET_MAX or (m_seq > handled["market"] and since("market", now) >= MARKET_MIN):
                    due.add("market")
                if since("assets", now) >= PERIOD or (a_seq > handled["assets"] and since("assets", now) >= SIGNAL_MIN):
                    due.add("assets")
                acct_seq, notif_seq = sig["acct"], sig["notif"]
                if push:                               # v4: konto po zdarzeniach własnego konta, siatka co 10 s
                    if since("account", now) >= 10_000 or (acct_seq > handled["acct"] and since("account", now) >= 1_000):
                        due.add("account")
                    if since("notifications", now) >= SLOW or (notif_seq > handled["notif"] and since("notifications", now) >= 1_000):
                        due.add("notifications")
                else:
                    if since("account", now) >= PERIOD or (a_seq > handled["account"] and since("account", now) >= SIGNAL_MIN):
                        due.add("account")
                    if since("notifications", now) >= PERIOD:
                        due.add("notifications")
                for part, every in (("stats", SLOW), ("lists", SLOW), ("sparks", SPARKS)):
                    if since(part, now) >= every:
                        due.add(part)
                if due:
                    st.refreshes += 1
                    covered = None
                    if "market" in due:
                        covered, sig["since"] = sig["since"], None
                    if "assets" in due:
                        await get(http, st, "lista aktywów", "/assets", key)
                    if "market" in due:
                        for p in [f"/orderbook/{symbol}", f"/trades/{symbol}"]:
                            await get(http, st, "rynek", p, key)
                        merged = None
                        if incremental and raw["candles"] and time.monotonic() - raw["full_at"] < 300:
                            since_label = raw["candles"][-1]["time"]
                            r = await get(http, st, "rynek", f"/candles/{symbol}?limit=2000&interval=1m&since={label_epoch(since_label)}", key)
                            if r is not None and r.status_code == 200:
                                newer = [c for c in r.json() if c["time"] >= since_label]
                                if newer and newer[0]["time"] == since_label:
                                    merged = [c for c in raw["candles"] if c["time"] < since_label] + newer
                        if merged is None:
                            r = await get(http, st, "rynek", f"/candles/{symbol}?limit=2000&interval=1m", key)
                            if incremental and r is not None and r.status_code == 200:
                                merged = r.json()
                                raw["full_at"] = time.monotonic()
                        if incremental and merged is not None:
                            raw["candles"] = merged[-2000:]
                        if covered is not None:
                            st.freshness.append((time.perf_counter() - covered) * 1000)
                    if "stats" in due:
                        await get(http, st, "co 15 s", "/stats", key)
                    if "lists" in due:
                        for p in ["/leaderboard", "/market/sentiment"]:
                            await get(http, st, "co 15 s", p, key)
                    if "notifications" in due:
                        await get(http, st, "konto", "/notifications", key)
                    if "sparks" in due:
                        if batch_sparks:               # v5: wszystkie miniwykresy jednym zapytaniem
                            await get(http, st, "miniwykresy", "/sparks?symbols=" + ",".join(symbols[:32]), key)
                        else:
                            for s in symbols[:32]:
                                await get(http, st, "miniwykresy", f"/candles/{s}?limit=60&interval=5m", key)
                    if "account" in due:
                        for p in ["/me", "/portfolio", "/orders"]:
                            await get(http, st, "konto", p, key)
                        if time.monotonic() - trades_at[0] >= 30:
                            trades_at[0] = time.monotonic()
                            for p in ["/me/trades?limit=200", "/me/positions"]:
                                await get(http, st, "konto", p, key)
                    done_at = time.monotonic()
                    for part in due:
                        last[part] = done_at
                    if "market" in due:
                        handled["market"] = max(handled["market"], m_seq)
                    if "assets" in due:
                        handled["assets"] = max(handled["assets"], a_seq)
                    if "account" in due:
                        handled["account"] = max(handled["account"], a_seq)
                        handled["acct"] = max(handled["acct"], acct_seq)
                    if "notifications" in due:
                        handled["notif"] = max(handled["notif"], notif_seq)
                await asyncio.sleep(0.25)

        await asyncio.gather(socket(), loop())


async def run(a) -> dict:
    keys = Path(a.keys).read_text(encoding="utf-8").split()[a.key_offset:]
    if len(keys) < a.clients:
        raise SystemExit(f"Za mało kluczy w {a.keys}: {len(keys)} < {a.clients} (od {a.key_offset})")
    async with httpx.AsyncClient(base_url=a.url, timeout=30) as http:
        symbols = [x["symbol"] for x in (await http.get("/assets")).json()]
    st = Stats()
    t0 = time.time()
    stop = t0 + a.duration
    if a.mode == "legacy":
        jobs = [client(i, a.url, keys[i], symbols, a.symbol, stop, st) for i in range(a.clients)]
    else:
        jobs = [client_v2(i, a.url, keys[i], symbols, a.symbol, stop, st, incremental=a.mode in ("v3", "v4", "v5"),
                          push=a.mode in ("v4", "v5"), batch_sparks=a.mode == "v5") for i in range(a.clients)]
    await asyncio.gather(*jobs)
    took = time.time() - t0
    summary = dict(clients=a.clients, duration_s=round(took, 1), requests=st.requests, rps=round(st.requests / took, 1),
                   wire_mb=round(st.bytes / 1e6, 2), wire_kbps_per_client=round(st.bytes / took / 1024 / a.clients, 1),
                   codes=dict(st.codes), errors=st.errors, error_kinds=dict(st.error_kinds), ws_messages=st.ws_messages, account_events=st.account_events, ws_drops=st.ws_drops, ws_drop_kinds=dict(st.ws_drop_kinds),
                   refreshes_after_signal=st.refreshes, mode=a.mode,
                   market_freshness_ms=dict(p50=round(st.pct(st.freshness, 50), 1), p95=round(st.pct(st.freshness, 95), 1),
                                            n=len(st.freshness)),
                   latency_ms={g: dict(p50=round(st.pct(v, 50), 1), p95=round(st.pct(v, 95), 1), p99=round(st.pct(v, 99), 1),
                                       n=len(v)) for g, v in st.lat.items()})
    if a.raw:   # surowe pomiary – run_all.py scala wyniki kilku procesów klientów w dokładne percentyle
        summary["raw"] = dict(lat={g: [round(x, 2) for x in v] for g, v in st.lat.items()},
                              freshness=[round(x, 2) for x in st.freshness], bytes=st.bytes)
    return summary


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--url", required=True, help="adres serwera, np. http://127.0.0.1:8000 albo https://gra.twojadomena.pl")
    ap.add_argument("--keys", required=True)
    ap.add_argument("--clients", type=int, default=50)
    ap.add_argument("--duration", type=int, default=60)
    ap.add_argument("--symbol", default="AAPL")
    ap.add_argument("--json", default="")
    ap.add_argument("--key-offset", type=int, default=0, help="pomiń tyle pierwszych kluczy (kilka procesów klientów)")
    ap.add_argument("--raw", action="store_true", help="dołącz surowe pomiary do --json")
    ap.add_argument("--mode", choices=["legacy", "v2", "v3", "v4", "v5"], default="legacy",
                    help="legacy = aplikacja do etapu 2, v2 = z planistą odświeżania (etap 3), v3 = v2 + przyrostowe świece (etap 5), v4 = v3 + gniazdo /ws/v2 ze zdarzeniami konta (etap 4), v5 = v4 + miniwykresy jednym zapytaniem (etap 6)")
    a = ap.parse_args()
    s = asyncio.run(run(a))
    print(json.dumps({k: v for k, v in s.items() if k != "raw"}, ensure_ascii=False, indent=2))
    if a.json:
        Path(a.json).write_text(json.dumps(s, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
