
import os
import sqlite3
import time
from pathlib import Path
from contextlib import contextmanager

DEFAULT_DB_PATH = Path(__file__).resolve().parent.parent / "virtualexchange.sqlite3"

def db_path():
    """Ścieżka bazy; można nadpisać zmienną VE_DB_PATH (np. w testach)."""
    return Path(os.environ.get("VE_DB_PATH") or DEFAULT_DB_PATH)

class _Connection(sqlite3.Connection):
    """Połączenie, które po bloku `with connect() as db:` zatwierdza (albo wycofuje) zmiany jak zwykle i dodatkowo
    się ZAMYKA. Standardowy kontekst sqlite3 tylko zatwierdza – połączenie czekało na odśmiecacz, a przy dużym
    ruchu otwartych zostawały ich tysiące (wyczerpanie uchwytów plików i pamięci: „unable to open database file”)."""

    def __exit__(self, exc_type, exc, tb):
        try:
            return super().__exit__(exc_type, exc, tb)
        finally:
            self.close()


def connect():
    db = sqlite3.connect(db_path(), timeout=30, factory=_Connection)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    db.execute("PRAGMA busy_timeout=30000")
    return db

def init_db():
    # WAL: odczyty (aplikacja, panel) nie czekają na zapisy pętli tła i odwrotnie.
    with connect() as db:
        try:
            db.execute("PRAGMA journal_mode=WAL")
        except sqlite3.OperationalError:
            pass
    with connect() as db:
        db.executescript("""
        CREATE TABLE IF NOT EXISTS accounts(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            username TEXT UNIQUE NOT NULL,
            api_key TEXT UNIQUE NOT NULL
        );
        CREATE TABLE IF NOT EXISTS balances(
            account_id INTEGER NOT NULL REFERENCES accounts(id),
            symbol TEXT NOT NULL,
            available TEXT NOT NULL DEFAULT '0',
            locked TEXT NOT NULL DEFAULT '0',
            PRIMARY KEY(account_id,symbol)
        );
        CREATE TABLE IF NOT EXISTS assets(
            symbol TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            last_price TEXT NOT NULL DEFAULT '0',
            description TEXT NOT NULL DEFAULT '',
            creator_id INTEGER REFERENCES accounts(id),
            total_supply TEXT NOT NULL DEFAULT '0',
            created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
        );
        CREATE TABLE IF NOT EXISTS orders(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            account_id INTEGER NOT NULL REFERENCES accounts(id),
            symbol TEXT NOT NULL REFERENCES assets(symbol),
            side TEXT NOT NULL,
            order_type TEXT NOT NULL,
            quantity TEXT NOT NULL,
            remaining TEXT NOT NULL,
            price TEXT,
            price_i INTEGER,
            status TEXT NOT NULL,
            created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
        );
        CREATE TABLE IF NOT EXISTS trades(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            symbol TEXT NOT NULL,
            price TEXT NOT NULL,
            quantity TEXT NOT NULL,
            buy_order_id INTEGER NOT NULL,
            sell_order_id INTEGER NOT NULL,
            buyer_id INTEGER NOT NULL,
            seller_id INTEGER NOT NULL,
            created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
        );
        CREATE TABLE IF NOT EXISTS asset_reports(
            symbol TEXT NOT NULL REFERENCES assets(symbol),
            account_id INTEGER NOT NULL REFERENCES accounts(id),
            created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
            PRIMARY KEY(symbol,account_id)
        );
        CREATE TABLE IF NOT EXISTS company_development(
            symbol TEXT PRIMARY KEY REFERENCES assets(symbol) ON DELETE CASCADE,
            owner_id INTEGER NOT NULL REFERENCES accounts(id),
            office_level INTEGER NOT NULL DEFAULT 0,
            research_level INTEGER NOT NULL DEFAULT 0,
            marketing_level INTEGER NOT NULL DEFAULT 0,
            invested TEXT NOT NULL DEFAULT '0',
            updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
        );
        """)
        cols = {r[1] for r in db.execute("PRAGMA table_info(orders)")}
        if "price_i" not in cols:   # migracja starszych baz: cena jako liczba całkowita (cena*1e8)
            db.execute("ALTER TABLE orders ADD COLUMN price_i INTEGER")
            db.execute("UPDATE orders SET price_i=CAST(ROUND(CAST(price AS REAL)*100000000) AS INTEGER) WHERE price IS NOT NULL")
        company_cols = {r[1] for r in db.execute("PRAGMA table_info(company_development)")}
        company_migrations = {
            "production_level": "INTEGER NOT NULL DEFAULT 0",
            "logistics_level": "INTEGER NOT NULL DEFAULT 0",
            "employees": "INTEGER NOT NULL DEFAULT 3",
            "cash": "TEXT NOT NULL DEFAULT '0'",
            "revenue_total": "TEXT NOT NULL DEFAULT '0'",
            "expense_total": "TEXT NOT NULL DEFAULT '0'",
            "dividends_total": "TEXT NOT NULL DEFAULT '0'",
            "last_revenue": "TEXT NOT NULL DEFAULT '0'",
            "last_expense": "TEXT NOT NULL DEFAULT '0'",
            "reputation": "REAL NOT NULL DEFAULT 50",
            "customers": "INTEGER NOT NULL DEFAULT 0",
            "last_settlement": "INTEGER NOT NULL DEFAULT 0",
        }
        for column, declaration in company_migrations.items():
            if column not in company_cols:
                db.execute(f"ALTER TABLE company_development ADD COLUMN {column} {declaration}")
        db.execute("CREATE INDEX IF NOT EXISTS idx_orders_book ON orders(symbol,side,status,id)")
        db.execute("CREATE INDEX IF NOT EXISTS idx_orders_match ON orders(symbol,side,status,price_i,id)")
        db.execute("CREATE INDEX IF NOT EXISTS idx_trades_symbol ON trades(symbol,id)")
        # Historia i koszt pozycji gracza: osobno po stronie kupującego i sprzedającego.
        db.execute("CREATE INDEX IF NOT EXISTS idx_trades_buyer ON trades(buyer_id,id)")
        db.execute("CREATE INDEX IF NOT EXISTS idx_trades_seller ON trades(seller_id,id)")
        db.commit()
        from .economy.store import migrate   # additive economy tables + versioned migrations
        migrate(db)
        from .mining import init_tables as init_mining
        init_mining(db)
        from .social import init_tables as init_social
        init_social(db)
        db.commit()
    # Świece liczone przy zapisie transakcji: tabele, wyzwalacze i granica uzupełniania w jednej transakcji zapisu.
    from .candles import init as init_candles
    init_candles()

# Pomiar czekania na blokadę zapisu (VE_PROFILE_DB=1): ile transakcji, łączny i najdłuższy czas czekania na
# BEGIN IMMEDIATE oraz najdłuższe trzymanie blokady. Bez zmiennej – brak jakiegokolwiek narzutu.
LOCK_STATS = {"count": 0, "wait_total_ms": 0.0, "wait_max_ms": 0.0, "slow_waits": 0, "hold_max_ms": 0.0, "hold_where": ""}


def _caller() -> str:
    """Miejsce w kodzie, które otworzyło transakcję (pierwsza ramka spoza db.py i contextlib) – tylko przy profilowaniu."""
    import sys
    f = sys._getframe(2)
    while f is not None and f.f_code.co_filename.endswith(("db.py", "contextlib.py")):
        f = f.f_back
    if f is None:
        return "?"
    return f"{Path(f.f_code.co_filename).name}:{f.f_lineno} {f.f_code.co_name}"


def _profiling() -> bool:
    return os.environ.get("VE_PROFILE_DB") == "1"


def lock_stats_reset() -> dict:
    """Zwraca zebrane liczniki i zeruje je (do okresowego logu)."""
    out = dict(LOCK_STATS)
    LOCK_STATS.update(count=0, wait_total_ms=0.0, wait_max_ms=0.0, slow_waits=0, hold_max_ms=0.0, hold_where="")
    return out


@contextmanager
def transaction():
    db = connect()
    try:
        if _profiling():
            where = _caller()
            t0 = time.perf_counter()
            db.execute("BEGIN IMMEDIATE")
            waited = (time.perf_counter() - t0) * 1000
            LOCK_STATS["count"] += 1
            LOCK_STATS["wait_total_ms"] += waited
            LOCK_STATS["wait_max_ms"] = max(LOCK_STATS["wait_max_ms"], waited)
            LOCK_STATS["slow_waits"] += waited > 100
            t1 = time.perf_counter()
            try:
                yield db
                db.commit()
            finally:
                held = (time.perf_counter() - t1) * 1000
                if held > LOCK_STATS["hold_max_ms"]:
                    LOCK_STATS["hold_max_ms"], LOCK_STATS["hold_where"] = held, where
            return
        db.execute("BEGIN IMMEDIATE")
        yield db
        db.commit()
    except Exception:
        db.rollback()
        raise
    finally:
        db.close()
