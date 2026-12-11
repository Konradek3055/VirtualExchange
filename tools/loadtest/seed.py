"""Baza do testów wydajności: serwer z wielodniową historią rynku i kontami testowych graczy.

Przykład (z katalogu repozytorium):
    python tools/loadtest/seed.py --db data/loadtest.sqlite3 --trades 300000 --days 3 --players 100 --keys data/loadtest_keys.txt

Tworzy NOWĄ bazę (istniejący plik o tej nazwie jest nadpisywany – nigdy nie wskazuj bazy gry!):
  1. start serwera w procesie (aktywa, boty, zwykłe uzupełnienie historii),
  2. dopisanie [trades] transakcji rozłożonych równo na [days] dni, głównie na jednym instrumencie
     (tak jak przy długo działającym serwerze z aktywnymi botami),
  3. konta graczy testowych (bez limitu logowań – zapis bezpośrednio przez funkcję rejestracji),
     ich klucze API trafiają do pliku [keys], po jednym w wierszu.
Transakcje są wstawiane zwykłym INSERT, więc przechodzą przez te same mechanizmy bazy co prawdziwe.
"""
from __future__ import annotations

import argparse
import os
import random
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "backend"))


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--db", required=True, help="ścieżka NOWEJ bazy testowej")
    ap.add_argument("--trades", type=int, default=300_000)
    ap.add_argument("--days", type=float, default=3.0)
    ap.add_argument("--main-share", type=float, default=0.7, help="część transakcji na głównym instrumencie")
    ap.add_argument("--players", type=int, default=100)
    ap.add_argument("--keys", default="", help="plik na klucze API graczy testowych")
    ap.add_argument("--seed", type=int, default=7)
    a = ap.parse_args()

    db_path = Path(a.db).resolve()
    if db_path.name in ("virtualexchange.sqlite3", "exchange.db") or "loadtest" not in db_path.name:
        sys.exit("Dla bezpieczeństwa nazwa pliku bazy testowej musi zawierać „loadtest” (np. data/loadtest.sqlite3).")
    db_path.parent.mkdir(parents=True, exist_ok=True)
    for suffix in ("", "-wal", "-shm"):
        Path(str(db_path) + suffix).unlink(missing_ok=True)
    os.environ["VE_DB_PATH"] = str(db_path)
    os.environ["VE_MINING_ENABLED"] = "0"
    os.environ["VE_RATE_LIMIT_ENABLED"] = "0"

    from fastapi.testclient import TestClient
    from app.main import app
    from app.db import connect, transaction
    from app import social

    t0 = time.time()
    with TestClient(app):           # lifespan: baza, aktywa, boty i ich pierwsza historia
        pass
    rnd = random.Random(a.seed)
    with connect() as db:
        symbols = [r["symbol"] for r in db.execute("SELECT symbol FROM assets ORDER BY symbol")]
        tpl = db.execute("SELECT * FROM trades ORDER BY id DESC LIMIT 1").fetchone()
        any_acc = db.execute("SELECT id FROM accounts ORDER BY id LIMIT 1").fetchone()
    if not symbols:
        sys.exit("Serwer nie utworzył aktywów – sprawdź konfigurację.")
    if tpl is None:
        # Boty wyłączone (np. w testach): transakcje syntetyczne między pierwszym kontem a nim samym.
        if any_acc is None:
            with transaction() as db:
                any_acc = {"id": db.execute("INSERT INTO accounts(username,api_key) VALUES('loadtest_market','sys-loadtest')").lastrowid}
        tpl = {"buy_order_id": 0, "sell_order_id": 0, "buyer_id": any_acc["id"], "seller_id": any_acc["id"]}
    main_symbol = "AAPL" if "AAPL" in symbols else symbols[0]
    others = [s for s in symbols if s != main_symbol] or [main_symbol]
    start = time.time() - a.days * 86400
    step = a.days * 86400 / max(1, a.trades)
    price = {s: 100.0 for s in symbols}
    batch = []
    with transaction() as db:
        for i in range(a.trades):
            s = main_symbol if rnd.random() < a.main_share else rnd.choice(others)
            price[s] = max(0.5, price[s] * (1 + rnd.gauss(0, 0.002)))
            ts = time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(start + i * step))
            batch.append((s, f"{price[s]:.2f}", f"{rnd.uniform(0.01, 5):.4f}", tpl["buy_order_id"], tpl["sell_order_id"],
                          tpl["buyer_id"], tpl["seller_id"], ts))
            if len(batch) >= 20_000:
                db.executemany("INSERT INTO trades(symbol,price,quantity,buy_order_id,sell_order_id,buyer_id,seller_id,created_at)"
                               " VALUES(?,?,?,?,?,?,?,?)", batch)
                batch.clear()
        if batch:
            db.executemany("INSERT INTO trades(symbol,price,quantity,buy_order_id,sell_order_id,buyer_id,seller_id,created_at)"
                           " VALUES(?,?,?,?,?,?,?,?)", batch)
    keys = []
    for i in range(a.players):
        keys.append(social.register(f"loadtest_{i:04d}", f"Test-haslo-{a.seed}-{i:04d}!")["api_key"])
    if a.keys:
        Path(a.keys).parent.mkdir(parents=True, exist_ok=True)
        Path(a.keys).write_text("\n".join(keys) + "\n", encoding="utf-8")
    # Jak na działającym serwerze: historia świec uzupełniona, a instrumenty z przestawionymi datami (przygotowanie
    # botów przy pierwszym starcie) przeliczone – inaczej każdy pomiar zaczynałby się od przeliczania całej bazy.
    from app import candles
    import threading
    candles.backfill_all(0.0, threading.Event())
    with connect() as db:
        n = db.execute("SELECT COUNT(*) FROM trades").fetchone()[0]
        assert db.execute("SELECT COUNT(*) FROM candle_dirty").fetchone()[0] == 0
    print(f"Baza {db_path}: {n} transakcji ({main_symbol} główny), {len(keys)} graczy, {time.time() - t0:.1f} s")


if __name__ == "__main__":
    main()
