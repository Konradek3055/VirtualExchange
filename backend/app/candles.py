"""Świece OHLCV i statystyki 24 h liczone przyrostowo przy zapisie transakcji.

Dlaczego tak: wcześniej każde zapytanie o świece przeliczało od zera do 200 000 ostatnich transakcji (setki ms na
zapytanie, a aplikacja pyta po każdym sygnale rynku). Teraz każda transakcja raz aktualizuje świece we wszystkich
interwałach, a odczyt to kilkaset wierszy z indeksu.

Gwarancje poprawności:
  - Wyzwalacz SQLite na tabeli `trades` (AFTER INSERT) aktualizuje świece w tej samej transakcji co zapis transakcji:
    obejmuje każdą ścieżkę zapisu (silnik, boty, przyszły kod), a wycofana transakcja wycofuje też świecę.
    Wyzwalacz nie może przerwać zapisu transakcji: zły czas zastępuje bieżącym, zła liczba daje 0.
  - Historia sprzed wprowadzenia świec: wyzwalacz i granica (najwyższe id transakcji) powstają w jednej transakcji
    zapisu. Transakcje o id > granicy liczy wyzwalacz, o id ≤ granicy – uzupełnianie w tle, paczkami, z zapisanym
    postępem w tej samej transakcji co paczka. Przedziały się nie nakładają, więc nic nie jest liczone dwa razy ani
    pomijane; przerwane uzupełnianie wznawia się od zapisanego miejsca.
  - Zmiana albo usunięcie transakcji (UPDATE/DELETE – np. boty przesuwają czas pierwszych transakcji nowego
    instrumentu) oznacza instrument do przeliczenia; przed odczytem jest on liczony od nowa ze wszystkich transakcji.
  - Dopóki uzupełnianie nie skończy się, odczyty używają starego liczenia z transakcji (wolno, ale poprawnie).
  - `open`/`close` wybierane są po id transakcji (first_id/last_id), więc wynik nie zależy od kolejności łączenia.
"""
from __future__ import annotations

import logging
import threading
import time

from .db import connect, transaction

log = logging.getLogger("virtualexchange.candles")

# Interwały w sekundach – te same co w GET /candles (1m … 1d).
SECONDS = (60, 180, 300, 900, 1800, 3600, 14400, 86400)
BATCH = 5_000      # krótka blokada zapisu na paczkę (ok. 0,1 s) – zlecenia graczy nie czekają
HOLDERS_TTL = 45.0

_COLUMNS = "symbol,iv,bucket,open,high,low,close,volume,turnover,trades,first_id,last_id"
_MERGE = """ON CONFLICT(symbol,iv,bucket) DO UPDATE SET
    high = max(high, excluded.high),
    low = min(low, excluded.low),
    open = CASE WHEN excluded.first_id < first_id THEN excluded.open ELSE open END,
    first_id = min(first_id, excluded.first_id),
    close = CASE WHEN excluded.last_id > last_id THEN excluded.close ELSE close END,
    last_id = max(last_id, excluded.last_id),
    volume = volume + excluded.volume,
    turnover = turnover + excluded.turnover,
    trades = trades + excluded.trades"""


def _source(t: str) -> str:
    """Wiersze świec dla transakcji `t` (NEW w wyzwalaczu albo alias tabeli) we wszystkich interwałach."""
    ts = f"COALESCE(CAST(strftime('%s', {t}.created_at) AS INTEGER), CAST(strftime('%s', 'now') AS INTEGER))"
    p, q = f"CAST({t}.price AS REAL)", f"CAST({t}.quantity AS REAL)"
    return (f"SELECT {t}.symbol, i.sec, ({ts} / i.sec) * i.sec, {p}, {p}, {p}, {p}, {q}, {p} * {q}, 1, {t}.id, {t}.id "
            f"FROM candle_intervals i")


def init(db=None) -> None:
    """Tabele, wyzwalacze i granica uzupełniania – atomowo, w jednej transakcji zapisu (idempotentne)."""
    if db is None:
        with transaction() as tx:
            return init(tx)
    db.execute("""CREATE TABLE IF NOT EXISTS candles(
        symbol TEXT NOT NULL, iv INTEGER NOT NULL, bucket INTEGER NOT NULL,
        open REAL NOT NULL, high REAL NOT NULL, low REAL NOT NULL, close REAL NOT NULL,
        volume REAL NOT NULL, turnover REAL NOT NULL, trades INTEGER NOT NULL,
        first_id INTEGER NOT NULL, last_id INTEGER NOT NULL,
        PRIMARY KEY(symbol, iv, bucket)) WITHOUT ROWID""")
    db.execute("CREATE INDEX IF NOT EXISTS idx_candles_iv_bucket ON candles(iv, bucket)")
    db.execute("CREATE TABLE IF NOT EXISTS candle_intervals(sec INTEGER PRIMARY KEY)")
    db.execute("CREATE TABLE IF NOT EXISTS candle_state(key TEXT PRIMARY KEY, value INTEGER NOT NULL)")
    db.execute("CREATE TABLE IF NOT EXISTS candle_dirty(symbol TEXT PRIMARY KEY)")
    db.executemany("INSERT OR IGNORE INTO candle_intervals(sec) VALUES(?)", [(s,) for s in SECONDS])
    triggers = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='trigger' AND name LIKE 'trades_candles_%'")}
    state = dict(db.execute("SELECT key, value FROM candle_state").fetchall())
    if triggers == {"trades_candles_ai", "trades_candles_au", "trades_candles_ad"} and "boundary" in state:
        return
    # Pierwsze uruchomienie albo niepełna instalacja (np. ręcznie usunięty wyzwalacz): liczymy od nowa,
    # bo transakcje zapisane bez wyzwalacza mogłyby zostać pominięte.
    for name in triggers:
        db.execute(f"DROP TRIGGER IF EXISTS {name}")
    db.execute("DELETE FROM candles")
    db.execute("DELETE FROM candle_dirty")
    boundary = db.execute("SELECT COALESCE(MAX(id), 0) FROM trades").fetchone()[0]
    db.execute("INSERT OR REPLACE INTO candle_state(key, value) VALUES('boundary', ?)", (boundary,))
    db.execute("INSERT OR REPLACE INTO candle_state(key, value) VALUES('done_upto', 0)")
    db.execute(f"CREATE TRIGGER trades_candles_ai AFTER INSERT ON trades BEGIN "
               f"INSERT INTO candles({_COLUMNS}) {_source('NEW')} WHERE true {_MERGE}; END")
    db.execute("CREATE TRIGGER trades_candles_au AFTER UPDATE OF symbol, price, quantity, created_at ON trades BEGIN "
               "INSERT OR IGNORE INTO candle_dirty(symbol) VALUES(OLD.symbol); "
               "INSERT OR IGNORE INTO candle_dirty(symbol) VALUES(NEW.symbol); END")
    db.execute("CREATE TRIGGER trades_candles_ad AFTER DELETE ON trades BEGIN "
               "INSERT OR IGNORE INTO candle_dirty(symbol) VALUES(OLD.symbol); END")
    log.info("Świece: wyzwalacze założone, historia do uzupełnienia do transakcji #%d", boundary)


def _state(db) -> tuple[int, int]:
    s = dict(db.execute("SELECT key, value FROM candle_state").fetchall())
    return int(s.get("boundary", 0)), int(s.get("done_upto", 0))


def ready(db) -> bool:
    try:
        boundary, done = _state(db)
    except Exception:
        return False
    return done >= boundary


def backfill_step(batch: int = BATCH) -> bool:
    """Jedna paczka uzupełniania historii (transakcje o id w (done, done+batch] ∩ ≤ granica). True = gotowe."""
    with transaction() as db:
        boundary, done = _state(db)
        if done >= boundary:
            return True
        hi = min(boundary, done + batch)
        db.execute(f"INSERT INTO candles({_COLUMNS}) {_source('t')} JOIN trades t ON t.id > ? AND t.id <= ? "
                   f"ORDER BY t.id {_MERGE}", (done, hi))
        db.execute("UPDATE candle_state SET value=? WHERE key='done_upto'", (hi,))
        return hi >= boundary


def backfill_all(pause: float = 0.02, stop: threading.Event | None = None) -> bool:
    """Uzupełnia historię w paczkach (krótkie blokady zapisu, przerwy dla zleceń), potem przelicza oznaczone
    instrumenty. `stop` ustawia serwer przy zamykaniu: bieżąca paczka kończy się w całości, a kolejne uruchomienie
    wznawia od zapisanego miejsca. Zwraca False, gdy przerwano."""
    from .db import db_path
    stop = stop or threading.Event()
    path = str(db_path())
    t0 = time.time()
    with connect() as db:
        boundary, done = _state(db)
    if done < boundary:
        log.warning("Świece: uzupełnianie historii %d → %d transakcji", done, boundary)
    while True:
        # Zatrzymanie serwera albo zmiana bazy (np. testy) – nie piszemy do innej bazy niż ta, od której zaczęliśmy.
        if stop.is_set() or str(db_path()) != path:
            return False
        if backfill_step():
            break
        time.sleep(pause)
    if done < boundary:
        log.warning("Świece: historia uzupełniona w %.1f s", time.time() - t0)
    if stop.is_set() or str(db_path()) != path:
        return False
    rebuild_dirty()
    return True


def rebuild_dirty(symbol: str | None = None) -> None:
    """Przelicza od nowa instrumenty oznaczone po zmianie/usunięciu transakcji (tylko po uzupełnieniu historii).
    Każdy instrument we własnej transakcji – blokada zapisu trwa tyle, ile przeliczenie jednego, nie wszystkich."""
    with connect() as db:
        if not ready(db):
            return
        pending = [r[0] for r in db.execute("SELECT symbol FROM candle_dirty" + (" WHERE symbol=?" if symbol else ""),
                                            (symbol,) if symbol else ()).fetchall()]
    for sym in pending:
        with transaction() as db:
            if db.execute("SELECT 1 FROM candle_dirty WHERE symbol=?", (sym,)).fetchone() is None:
                continue                                  # przeliczony w międzyczasie (np. przez zapytanie o świece)
            db.execute("DELETE FROM candles WHERE symbol=?", (sym,))
            db.execute(f"INSERT INTO candles({_COLUMNS}) {_source('t')} JOIN trades t ON t.symbol = ? "
                       f"ORDER BY t.id {_MERGE}", (sym,))
            db.execute("DELETE FROM candle_dirty WHERE symbol=?", (sym,))


def _label(bucket: int) -> str:
    return time.strftime("%Y-%m-%d %H:%M", time.gmtime(bucket))


def get(symbol: str, seconds: int, limit: int, since: int | None = None) -> list[dict] | None:
    """Ostatnie `limit` świec instrumentu w formacie GET /candles (od przedziału `since`, jeśli podany),
    albo None, gdy historia nie jest jeszcze gotowa."""
    with connect() as db:
        if not ready(db):
            return None
        dirty = db.execute("SELECT 1 FROM candle_dirty WHERE symbol=?", (symbol,)).fetchone()
    if dirty:
        rebuild_dirty(symbol)
    with connect() as db:
        rows = db.execute("SELECT bucket, open, high, low, close, volume FROM candles WHERE symbol=? AND iv=? AND bucket>=? "
                          "ORDER BY bucket DESC LIMIT ?", (symbol, seconds, since or 0, limit)).fetchall()
    return [{"time": _label(r[0]), "open": r[1], "high": r[2], "low": r[3], "close": r[4], "volume": r[5]}
            for r in reversed(rows)]


_holders_cache: dict = {"at": 0.0, "path": None, "value": {}}


def holders(db) -> dict[str, int]:
    """Liczba graczy posiadających aktywo (bez botów i kont systemowych) – w pamięci przez 45 s."""
    from .db import db_path
    now = time.monotonic()
    path = str(db_path())
    if _holders_cache["path"] == path and now - _holders_cache["at"] < HOLDERS_TTL:
        return _holders_cache["value"]
    value = {r["symbol"]: r["n"] for r in db.execute("""
        SELECT b.symbol, COUNT(*) AS n FROM balances b JOIN accounts a ON a.id=b.account_id
        WHERE CAST(b.available AS REAL) + CAST(b.locked AS REAL) > 0
          AND a.api_key NOT LIKE 'bot-%' AND a.api_key NOT LIKE 'sys-%' AND a.deleted=0
        GROUP BY b.symbol""")}
    _holders_cache.update(at=now, path=path, value=value)
    return value


def _num(x: float) -> str:
    """Liczba jako tekst bez notacji wykładniczej i zbędnych zer (jak dotychczasowe pola tekstowe /stats)."""
    s = f"{x:.8f}".rstrip("0").rstrip(".")
    return s if s not in ("", "-0") else "0"


def stats(symbols: list[str], now: float | None = None) -> dict | None:
    """Statystyki 24 h ze świec minutowych (dokładność do minuty: od pełnej minuty 24 h temu do teraz).
    None, gdy historia nie jest jeszcze gotowa."""
    with connect() as db:
        if not ready(db):
            return None
        dirty = db.execute("SELECT 1 FROM candle_dirty LIMIT 1").fetchone()
    if dirty:
        rebuild_dirty()
    start = (int(now if now is not None else time.time()) - 86400) // 60 * 60
    out = {}
    with connect() as db:
        db.row_factory = None
        for s in symbols:
            # Zakres klucza głównego (symbol, 60, bucket ≥ start) – ciągły odczyt bez doczytywania wierszy.
            a = db.execute("SELECT ?, MIN(bucket), MAX(bucket), MAX(high), MIN(low), SUM(turnover), SUM(trades) "
                           "FROM candles WHERE symbol=? AND iv=60 AND bucket>=?", (s, s, start)).fetchone()
            if not a or not a[6]:
                out[s] = {"change_pct": 0.0, "volume_usd": "0", "high": None, "low": None, "trades": 0}
                continue
            first = db.execute("SELECT open FROM candles WHERE symbol=? AND iv=60 AND bucket=?", (s, a[1])).fetchone()[0]
            last = db.execute("SELECT close FROM candles WHERE symbol=? AND iv=60 AND bucket=?", (s, a[2])).fetchone()[0]
            change = (last - first) / first * 100.0 if first > 0 else 0.0
            out[s] = {"change_pct": round(change, 4), "volume_usd": _num(a[5]), "high": _num(a[3]), "low": _num(a[4]),
                      "trades": int(a[6])}
    return out


def verify(db=None) -> list[str]:
    """Kontrola zgodności: liczba transakcji i wolumen w świecach każdego interwału = w tabeli trades.
    Zwraca listę rozbieżności (pusta = zgodne). Tylko po uzupełnieniu historii i bez oznaczonych instrumentów."""
    own = db is None
    db = db or connect()
    try:
        if not ready(db):
            return ["historia świec nie jest jeszcze uzupełniona"]
        problems = []
        truth = {r[0]: (r[1], r[2]) for r in db.execute(
            "SELECT symbol, COUNT(*), SUM(CAST(quantity AS REAL)) FROM trades GROUP BY symbol")}
        dirty = {r[0] for r in db.execute("SELECT symbol FROM candle_dirty")}
        for sec in SECONDS:
            got = {r[0]: (r[1], r[2]) for r in db.execute(
                "SELECT symbol, SUM(trades), SUM(volume) FROM candles WHERE iv=? GROUP BY symbol", (sec,))}
            for sym in set(truth) | set(got):
                if sym in dirty:
                    continue
                n0, v0 = truth.get(sym, (0, 0.0))
                n1, v1 = got.get(sym, (0, 0.0))
                if n0 != n1 or abs((v0 or 0.0) - (v1 or 0.0)) > 1e-6 * max(1.0, abs(v0 or 0.0)):
                    problems.append(f"{sym} {sec}s: transakcji {n1} zamiast {n0}, wolumen {v1} zamiast {v0}")
        return problems
    finally:
        if own:
            db.close()


if __name__ == "__main__":
    import sys
    if sys.argv[1:] == ["verify"]:
        p = verify()
        print("Zgodne." if not p else "\n".join(p))
        sys.exit(1 if p else 0)
    print("Użycie: python -m app.candles verify")
