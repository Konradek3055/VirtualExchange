"""Konta z hasłem, role, czat, powiadomienia, ustawienia serwera i panel administratora.

- Hasła: PBKDF2-SHA256 (biblioteka standardowa), sól per konto.
- Role: owner (właściciel serwera), admin, developer, player. Właściciela wskazuje się tylko z poziomu
  serwera: jednorazowym kodem z konsoli przy starcie, zmienną VE_OWNER albo poleceniem
  `python -m app.manage role <nazwa> owner`. Tylko właściciel nadaje role admin/developer.
- Konta systemowe i boty mają klucze zaczynające się od "bot-" / "sys-" i nie mogą się logować.
"""
from __future__ import annotations

import hashlib
import hmac
import json
import os
import secrets
import time
from collections import defaultdict, deque
from decimal import Decimal

from fastapi import HTTPException

from .db import connect, transaction
from .engine import D, get_balance, set_balance

APP_LATEST_VERSION = "0.9"
MIN_PASSWORD = 8
ROLES = ("player", "developer", "admin", "owner")
STAFF = ("owner", "admin", "developer")
ADMINS = ("owner", "admin")
CHANGELOG = [
    {"version": "0.9", "items": [
        "Konta z hasłem, czat graczy i powiadomienia",
        "Kopalnia online: wspólne sieci BTC, VXC i KRN",
        "Ranking graczy i profile",
        "Drzewa rozwoju firm, nowe wprowadzenie i samouczek",
        "Panel administratora i role nadawane tylko przez właściciela",
        "Bezpieczniejsze konta: silniejsze hasła, limit prób logowania, szyfrowany klucz",
        "Firmy, produkcja, badania i IPO na serwerze; koparki firm kopią we wspólnej sieci VXC",
        "Hurtownia sprzętu z magazynem, dostawami i importem; opisy opłacalności z bieżącego rynku",
        "Prywatność portfela, zmiana hasła, usuwanie konta; reset hasła tylko przez właściciela",
        "Umowy dostaw między firmami graczy z karami za braki",
        "Firmy usuniętych kont: prywatne likwidowane, spółki giełdowe działają dalej dla akcjonariuszy",
        "Kod resetu hasła ważny 24 h; stabilniejszy serwer po zamknięciu aplikacji",
        "Wprowadzenie z muzyką zgraną ze scenami, płynniejsze przejścia; lżejsza i szybsza wersja release",
        "Interfejs po polsku i po angielsku (Ustawienia → Język / Language)",
        "Handel: ochrona ceny zleceń rynkowych, wartość w USD, szacowana średnia cena, średnia cena zakupu i wynik pozycji",
        "Handel z wykresu: przyciski z cenami kupna i sprzedaży, panel zlecenia pod wykresem, linie zleceń i pozycji na wykresie",
        "Wersja serwera na Oracle Cloud: HTTPS, usługa systemowa, tryb produkcyjny, kopie zapasowe; ostrzeżenie przed http:// do internetu",
        "Serwery AI, budowa z części (procesor, RAM, sieć, dyski), role trening/serwowanie, limit mocy i PUE serwerowni",
        "Pretrening, dostrajanie (LoRA i pełne), modele otwarte na licencji, badania, rynek API w trzech segmentach, asystent obniżający płace w firmach",
        "Nowe karty: NX 4080, L20 do serwowania, B100 SXM; karty wspólne dla kopalni i serwerowni",
    ]},
]
DEFAULT_SETTINGS = {
    "announcement": "",
    "maintenance": "0",
    "bots_paused": "0",
    "mining_time_scale": "",
    "latest_app_version": APP_LATEST_VERSION,
    "chat_enabled": "1",
    "starting_usd": "10000",
}


# ---------------------------------------------------------------- baza

def init_tables(db) -> None:
    cols = {r[1] for r in db.execute("PRAGMA table_info(accounts)")}
    for column, decl in {
        "password_hash": "TEXT",
        "role": "TEXT NOT NULL DEFAULT 'player'",
        "banned": "INTEGER NOT NULL DEFAULT 0",
        "muted_until": "INTEGER NOT NULL DEFAULT 0",
        "created_at": "INTEGER NOT NULL DEFAULT 0",
        "last_seen": "INTEGER NOT NULL DEFAULT 0",
        "must_change_password": "INTEGER NOT NULL DEFAULT 0",
        "deleted": "INTEGER NOT NULL DEFAULT 0",
        "hide_portfolio": "INTEGER NOT NULL DEFAULT 0",
        "reset_expires": "INTEGER NOT NULL DEFAULT 0",
    }.items():
        if column not in cols:
            db.execute(f"ALTER TABLE accounts ADD COLUMN {column} {decl}")
            if column == "reset_expires":
                # Kody resetu wydane przed wprowadzeniem terminu dostają 24 h od aktualizacji serwera.
                db.execute("UPDATE accounts SET reset_expires=? WHERE must_change_password=1", (int(time.time()) + RESET_CODE_TTL,))
    db.executescript("""
    CREATE TABLE IF NOT EXISTS chat_messages(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        account_id INTEGER NOT NULL,
        username TEXT NOT NULL,
        channel TEXT NOT NULL DEFAULT 'global',
        text TEXT NOT NULL,
        role TEXT NOT NULL DEFAULT 'player',
        deleted INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL
    );
    CREATE INDEX IF NOT EXISTS idx_chat_channel ON chat_messages(channel,id);
    CREATE TABLE IF NOT EXISTS notifications(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        account_id INTEGER,
        kind TEXT NOT NULL DEFAULT 'info',
        text TEXT NOT NULL,
        created_at INTEGER NOT NULL
    );
    CREATE INDEX IF NOT EXISTS idx_notif_account ON notifications(account_id,id);
    CREATE TABLE IF NOT EXISTS notification_reads(
        account_id INTEGER PRIMARY KEY,
        last_read INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS server_settings(
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
    );
    CREATE TABLE IF NOT EXISTS admin_log(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        admin_id INTEGER NOT NULL,
        admin TEXT NOT NULL,
        action TEXT NOT NULL,
        details TEXT NOT NULL DEFAULT '',
        created_at INTEGER NOT NULL
    );
    """)


def setting(key: str) -> str:
    with connect() as db:
        row = db.execute("SELECT value FROM server_settings WHERE key=?", (key,)).fetchone()
    return row["value"] if row else DEFAULT_SETTINGS.get(key, "")


def all_settings() -> dict:
    out = dict(DEFAULT_SETTINGS)
    with connect() as db:
        for r in db.execute("SELECT key,value FROM server_settings"):
            if r["key"] in DEFAULT_SETTINGS:      # klucze wewnętrzne (np. kod właściciela) nie wychodzą na zewnątrz
                out[r["key"]] = r["value"]
    return out


_SERVER_IDS: dict[str, str] = {}


def server_id() -> str:
    """Stały, jawny identyfikator tej bazy serwera (nie sekret). Aplikacja przypina do niego klucz konta,
    więc po zmianie adresu serwera wie, że to nadal ten sam serwer, a klucza nie wyśle obcemu."""
    from .db import db_path
    path = str(db_path())
    cached = _SERVER_IDS.get(path)
    if cached:
        return cached
    with connect() as db:
        db.execute("CREATE TABLE IF NOT EXISTS server_settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        # INSERT OR IGNORE: przy kilku procesach serwera (VE_WORKERS) wygrywa pierwszy, reszta czyta jego wartość.
        db.execute("INSERT OR IGNORE INTO server_settings(key,value) VALUES('server_id',?)", (secrets.token_hex(8),))
        db.commit()
        value = db.execute("SELECT value FROM server_settings WHERE key='server_id'").fetchone()["value"]
    _SERVER_IDS[path] = value
    return value


def set_setting(db, key: str, value: str) -> None:
    db.execute("INSERT INTO server_settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
               (key, value))


def notify(db, account_id: int | None, text: str, kind: str = "info") -> None:
    """Powiadomienie dla gracza (account_id) albo dla wszystkich (None)."""
    db.execute("INSERT INTO notifications(account_id,kind,text,created_at) VALUES(?,?,?,?)",
               (account_id, kind, text[:300], int(time.time())))


def is_system_key(key: str) -> bool:
    return key.startswith("bot-") or key.startswith("sys-")


# ---------------------------------------------------------------- hasła i konta

# PBKDF2-SHA256: 600 000 powtórzeń (zalecenie OWASP), ok. 0,15 s na i7. Stare hasła (format „pbkdf2$”, 120 000)
# nadal działają i są przeliczane na nowy format przy najbliższym udanym logowaniu.
PBKDF2_ITERATIONS = 600_000
_LEGACY_ITERATIONS = 120_000


def _hash(password: str, salt: str, iterations: int = _LEGACY_ITERATIONS) -> str:
    return hashlib.pbkdf2_hmac("sha256", password.encode(), salt.encode(), iterations).hex()


def make_password(password: str) -> str:
    salt = secrets.token_hex(12)
    return f"pbkdf2_sha256${PBKDF2_ITERATIONS}${salt}${_hash(password, salt, PBKDF2_ITERATIONS)}"


def check_password(password: str, stored: str | None) -> bool:
    if not stored:
        return False
    try:
        if stored.startswith("pbkdf2_sha256$"):
            _, iterations, salt, digest = stored.split("$", 3)
            rounds = int(iterations)
            if not 1_000 <= rounds <= 5_000_000:
                return False
        elif stored.startswith("pbkdf2$"):
            _, salt, digest = stored.split("$", 2)
            rounds = _LEGACY_ITERATIONS
        else:
            return False
    except ValueError:
        return False
    return hmac.compare_digest(_hash(password, salt, rounds), digest)


def needs_rehash(stored: str | None) -> bool:
    return bool(stored) and not stored.startswith(f"pbkdf2_sha256${PBKDF2_ITERATIONS}$")


_DUMMY_HASH: dict[int, str] = {}


def _spend_like_password_check(password: str) -> None:
    """Nieznana nazwa liczy hasło tak samo długo jak znana – po czasie odpowiedzi nie da się sprawdzić,
    czy konto istnieje."""
    stored = _DUMMY_HASH.get(PBKDF2_ITERATIONS)
    if stored is None:
        stored = _DUMMY_HASH[PBKDF2_ITERATIONS] = make_password(secrets.token_hex(8))
    check_password(password, stored)


def _validate(username: str, password: str) -> None:
    import re
    if not re.fullmatch(r"[A-Za-z0-9_]{3,24}", username or ""):
        raise HTTPException(400, "Nazwa: 3–24 znaki, litery, cyfry i _")
    check_strength(password, username)


def check_strength(password: str, username: str = "") -> None:
    pw = password or ""
    if len(pw) < MIN_PASSWORD:
        raise HTTPException(400, f"Hasło musi mieć co najmniej {MIN_PASSWORD} znaków")
    if username and pw.lower() == username.lower():
        raise HTTPException(400, "Hasło nie może być takie samo jak nazwa")
    if pw.isdigit() or pw.isalpha():
        raise HTTPException(400, "Hasło musi zawierać litery i cyfry")


def _owner_names() -> set[str]:
    return {n.strip().lower() for n in os.environ.get("VE_OWNER", "").split(",") if n.strip()}


def _internal(db, key: str) -> str:
    row = db.execute("SELECT value FROM server_settings WHERE key=?", (key,)).fetchone()
    return row["value"] if row else ""


def announce_owner_setup() -> None:
    """Gdy serwer nie ma właściciela: jednorazowy kod w konsoli. Kto poda go przy logowaniu, zostaje właścicielem."""
    with transaction() as db:
        if db.execute("SELECT 1 FROM accounts WHERE role='owner'").fetchone():
            db.execute("DELETE FROM server_settings WHERE key='owner_setup_code'")
            return
        code = _internal(db, "owner_setup_code")
        if not code:
            code = "-".join(secrets.token_hex(2).upper() for _ in range(3))
            set_setting(db, "owner_setup_code", code)
    print("\n" + "=" * 60)
    print("  SERWER NIE MA WŁAŚCICIELA")
    print(f"  Kod właściciela: {code}")
    print("  Wpisz go w aplikacji (Ustawienia → Zaawansowane) przy logowaniu")
    print("  albo zakładaniu konta. Kod działa jeden raz.")
    print("=" * 60 + "\n", flush=True)


def _claim_owner(db, account_id: int, username: str, code: str, allow_env_name: bool = False) -> bool:
    """Nadaje rolę właściciela przez kod z konsoli albo VE_OWNER. Zwraca True, gdy nadano."""
    if db.execute("SELECT 1 FROM accounts WHERE role='owner'").fetchone():
        return False
    expected = _internal(db, "owner_setup_code")
    secret = os.environ.get("VE_OWNER_SETUP_SECRET", "")
    code = (code or "").strip()
    raw = code.encode("utf-8")
    by_code = bool(code) and ((bool(expected) and hmac.compare_digest(code.upper().encode("utf-8"), expected.encode("utf-8"))) or
                              (len(secret) >= 12 and hmac.compare_digest(raw, secret.encode("utf-8"))))
    # VE_OWNER działa tylko przy logowaniu na istniejące konto (nie przy rejestracji – ktoś obcy mógłby zająć nazwę).
    if not by_code and not (allow_env_name and username.lower() in _owner_names()):
        return False
    db.execute("UPDATE accounts SET role='owner' WHERE id=?", (account_id,))
    db.execute("DELETE FROM server_settings WHERE key='owner_setup_code'")
    return True


login_limiter: "RateLimiter | None" = None


def guard_login(ip: str, username: str = "") -> None:
    """Ochrona przed zgadywaniem haseł: ok. 10 prób na minutę na adres i na nazwę."""
    if not rate_limit_enabled():
        return
    name = (username or "").strip().lower()
    for key in (f"ip:{ip}", f"user:{name}" if name else None):
        if key and not login_limiter.allow(key):
            raise HTTPException(429, "Za dużo prób logowania – odczekaj minutę")


def register(username: str, password: str, owner_code: str = "") -> dict:
    _validate(username, password)
    key = secrets.token_urlsafe(32)
    now = int(time.time())
    hashed = make_password(password)   # liczone przed blokadą bazy – ok. 0,15 s nie wstrzymuje giełdy
    with transaction() as db:
        if db.execute("SELECT 1 FROM accounts WHERE lower(username)=lower(?)", (username,)).fetchone():
            raise HTTPException(409, "Ta nazwa jest już zajęta")
        cur = db.execute("INSERT INTO accounts(username,api_key,password_hash,role,created_at,last_seen) VALUES(?,?,?,?,?,?)",
                         (username, key, hashed, "player", now, now))
        role = "owner" if _claim_owner(db, cur.lastrowid, username, owner_code) else "player"
        start = D(setting("starting_usd") or "10000")
        set_balance(db, cur.lastrowid, "USD", start, D("0"))
        notify(db, cur.lastrowid, f"Witaj na serwerze, {username}! Na start masz {start} USD.", "welcome")
    return {"id": cur.lastrowid, "username": username, "api_key": key, "role": role, "starting_usd": str(start)}


_LOGIN_SQL = ("SELECT id,username,api_key,password_hash,role,banned,must_change_password,reset_expires "
              "FROM accounts WHERE lower(username)=lower(?)")


def login(username: str, password: str, owner_code: str = "") -> dict:
    # Hasło sprawdzamy poza blokadą zapisu bazy (PBKDF2 trwa ok. 0,15 s), w transakcji tylko krótkie zmiany.
    with connect() as db:
        row = db.execute(_LOGIN_SQL, (username or "",)).fetchone()
    if row is None or is_system_key(row["api_key"]) or not row["password_hash"]:
        _spend_like_password_check(password or "")
        raise HTTPException(401, "Zła nazwa albo hasło")
    if not check_password(password or "", row["password_hash"]):
        raise HTTPException(401, "Zła nazwa albo hasło")
    upgraded = make_password(password) if needs_rehash(row["password_hash"]) else None
    with transaction() as db:
        # Hasło albo klucz mogły się zmienić w międzyczasie (reset, zmiana hasła) – wtedy logujemy się od nowa.
        fresh = db.execute(_LOGIN_SQL, (username or "",)).fetchone()
        if fresh is None or fresh["password_hash"] != row["password_hash"] or fresh["api_key"] != row["api_key"]:
            raise HTTPException(409, "Konto zmieniło się w trakcie logowania – spróbuj jeszcze raz")
        row = fresh
        if upgraded:
            db.execute("UPDATE accounts SET password_hash=? WHERE id=?", (upgraded, row["id"]))
        if reset_expired(row):
            raise HTTPException(401, "Kod resetu hasła wygasł – poproś właściciela serwera o nowy")
        if row["banned"]:
            raise HTTPException(403, "Konto zablokowane przez administratora")
        role = "owner" if _claim_owner(db, row["id"], row["username"], owner_code, allow_env_name=True) else row["role"]
    return {"id": row["id"], "username": row["username"], "api_key": row["api_key"], "role": role,
            "must_change_password": bool(row["must_change_password"])}


RESET_CODE_TTL = 24 * 3600


def reset_expired(row) -> bool:
    """Kod resetu (hasło tymczasowe) działa 24 h; potem ani on, ani wydany do niego klucz nic nie otwierają."""
    keys = row.keys() if hasattr(row, "keys") else row
    if not row["must_change_password"] or "reset_expires" not in keys:
        return False
    return bool(row["reset_expires"]) and time.time() > row["reset_expires"]


def rotate_key(account_id: int) -> dict:
    """Nowy klucz API – stare (np. z zgubionego telefonu) przestają działać."""
    key = secrets.token_urlsafe(32)
    with transaction() as db:
        db.execute("UPDATE accounts SET api_key=? WHERE id=?", (key, account_id))
    return {"api_key": key}


def change_password(account_id: int, old_password: str, password: str) -> dict:
    """Zmiana hasła wymaga starego hasła i unieważnia stare klucze (nowy klucz wraca do wywołującego)."""
    check_strength(password)
    key = secrets.token_urlsafe(32)
    sql = "SELECT password_hash, must_change_password, reset_expires FROM accounts WHERE id=?"
    with connect() as db:
        row = db.execute(sql, (account_id,)).fetchone()
    if row is None or (row["password_hash"] and not check_password(old_password, row["password_hash"])):
        raise HTTPException(403, "Nieprawidłowe obecne hasło")
    hashed = make_password(password)
    with transaction() as db:
        fresh = db.execute(sql, (account_id,)).fetchone()
        if fresh is None or fresh["password_hash"] != row["password_hash"]:
            raise HTTPException(409, "Hasło zmieniło się w międzyczasie – spróbuj jeszcze raz")
        if reset_expired(fresh):
            raise HTTPException(403, "Kod resetu hasła wygasł – poproś właściciela serwera o nowy")
        db.execute("UPDATE accounts SET password_hash=?, api_key=?, must_change_password=0, reset_expires=0 WHERE id=?",
                   (hashed, key, account_id))
    return {"ok": True, "api_key": key}


def touch(account_id: int) -> None:
    with connect() as db:
        db.execute("UPDATE accounts SET last_seen=? WHERE id=?", (int(time.time()), account_id))
        db.commit()


# ---------------------------------------------------------------- limity zapytań

class RateLimiter:
    """Prosty limit na klucz: [rate] zapytań na sekundę z zapasem [burst]."""

    def __init__(self, rate: float, burst: int):
        self.rate, self.burst = rate, burst
        self.state: dict[str, tuple[float, float]] = {}

    def allow(self, key: str) -> bool:
        now = time.monotonic()
        tokens, last = self.state.get(key, (float(self.burst), now))
        tokens = min(self.burst, tokens + (now - last) * self.rate)
        if tokens < 1:
            self.state[key] = (tokens, now)
            return False
        self.state[key] = (tokens - 1, now)
        if len(self.state) > 20_000:
            # Usuń tylko kubełki już pełne (nieaktywni klienci) – nie zerujemy limitu aktywnym.
            for k, (tok, last) in list(self.state.items()):
                if tok + (now - last) * self.rate >= self.burst:
                    del self.state[k]
        return True


def rate_limit_enabled() -> bool:
    # Serwer publiczny zawsze ma limity (ochrona przed zgadywaniem haseł i zalewaniem zapytaniami).
    if os.environ.get("VE_ENV", "").strip().lower() == "production":
        return True
    explicit = os.environ.get("VE_RATE_LIMIT_ENABLED")
    if explicit is not None:
        return explicit == "1"
    return "PYTEST_CURRENT_TEST" not in os.environ


def _share(rate: float, burst: int) -> dict:
    """Limity na proces: przy VE_WORKERS > 1 każdy proces liczy swoje, a ruch rozkłada się między procesy –
    dzielimy, żeby łączny limit był taki jak przy jednym procesie (zapas co najmniej 3, żeby nie blokować startu)."""
    from .leader import workers
    n = workers()
    return dict(rate=rate / n, burst=max(3, burst // n))


login_limiter = RateLimiter(**_share(10 / 60, 10))
# Limit zwykłych zapytań: na KONTO dla poprawnego klucza API, na adres dla reszty (bez klucza, zły klucz, logowanie).
api_limiter = RateLimiter(**_share(float(os.environ.get("VE_RATE_LIMIT", "15")), 40))
# Sufit na adres dla wszystkich zapytań razem: gracze za wspólnym adresem (CGNAT operatora, szkolne wi-fi) mają
# własne limity kont, ale jeden adres nie zaleje serwera dowolną liczbą kont ani losowymi kluczami.
ip_ceiling = RateLimiter(**_share(float(os.environ.get("VE_RATE_LIMIT_IP", "150")), 300))

# Klucz API → id konta, tylko do wyboru kubełka limitu (autoryzacja i tak sprawdza konto w bazie przy każdym
# zapytaniu). Zbanowane/usunięte konta i nieznane klucze → None, czyli limit na adres.
RATE_KEY_TTL = 30.0
_rate_keys: dict[str, tuple[int | None, float]] = {}


def rate_account_cached(key: str | None) -> tuple[bool, int | None]:
    """(czy znane bez pytania bazy, id konta) – żeby middleware pytał bazę tylko w wątku, nie w pętli zdarzeń."""
    if not key or len(key) > 128:
        return True, None
    hit = _rate_keys.get(key)
    if hit is not None and time.monotonic() - hit[1] < RATE_KEY_TTL:
        return True, hit[0]
    return False, None


def rate_account(key: str | None) -> int | None:
    known, account = rate_account_cached(key)
    if known:
        return account
    now = time.monotonic()
    with connect() as db:
        row = db.execute("SELECT id FROM accounts WHERE api_key=? AND banned=0 AND deleted=0", (key,)).fetchone()
    if len(_rate_keys) > 50_000:
        _rate_keys.clear()
    account = row[0] if row else None
    _rate_keys[key] = (account, now)
    return account


def forget_rate_keys() -> None:
    """Po zmianie klucza, banie lub usunięciu konta – limit od razu wraca na adres."""
    _rate_keys.clear()
chat_limiter = RateLimiter(rate=0.5, burst=3)


# ---------------------------------------------------------------- czat

CHANNELS = {"global": "Ogólny", "trade": "Handel", "mining": "Kopalnie"}


def chat_list(channel: str, after: int = 0, limit: int = 60) -> list[dict]:
    channel = channel if channel in CHANNELS else "global"
    with connect() as db:
        rows = db.execute(
            "SELECT id,account_id,username,channel,text,role,created_at FROM chat_messages "
            "WHERE channel=? AND deleted=0 AND id>? ORDER BY id DESC LIMIT ?", (channel, after, max(1, min(limit, 200)))
        ).fetchall()
    return [dict(r) for r in reversed(rows)]


def chat_post(account: dict, channel: str, text: str) -> dict:
    channel = channel if channel in CHANNELS else "global"
    text = " ".join((text or "").split())[:300]
    if not text:
        raise HTTPException(400, "Pusta wiadomość")
    if setting("chat_enabled") != "1" and account.get("role") not in STAFF:
        raise HTTPException(403, "Czat jest wyłączony przez administratora")
    if account.get("muted_until", 0) > time.time():
        left = int((account["muted_until"] - time.time()) // 60) + 1
        raise HTTPException(403, f"Wyciszono Cię na czacie (jeszcze {left} min)")
    if rate_limit_enabled() and not chat_limiter.allow(str(account["id"])):
        raise HTTPException(429, "Zwolnij – za dużo wiadomości naraz")
    with transaction() as db:
        cur = db.execute("INSERT INTO chat_messages(account_id,username,channel,text,role,created_at) VALUES(?,?,?,?,?,?)",
                         (account["id"], account["username"], channel, text, account.get("role", "player"), int(time.time())))
        mid = cur.lastrowid
    return {"id": mid, "account_id": account["id"], "username": account["username"], "channel": channel, "text": text,
            "role": account.get("role", "player"), "created_at": int(time.time())}


# ---------------------------------------------------------------- powiadomienia

def notifications(account_id: int, limit: int = 50) -> dict:
    with connect() as db:
        rows = db.execute("SELECT id,kind,text,created_at,account_id FROM notifications "
                          "WHERE account_id IS NULL OR account_id=? ORDER BY id DESC LIMIT ?", (account_id, limit)).fetchall()
        read = db.execute("SELECT last_read FROM notification_reads WHERE account_id=?", (account_id,)).fetchone()
    last = read["last_read"] if read else 0
    items = [dict(r, unread=r["id"] > last, broadcast=r["account_id"] is None) for r in rows]
    return {"items": items, "unread": sum(1 for i in items if i["unread"]), "announcement": setting("announcement")}


def mark_read(account_id: int) -> dict:
    with transaction() as db:
        top = db.execute("SELECT COALESCE(MAX(id),0) FROM notifications WHERE account_id IS NULL OR account_id=?",
                         (account_id,)).fetchone()[0]
        db.execute("INSERT INTO notification_reads(account_id,last_read) VALUES(?,?) "
                   "ON CONFLICT(account_id) DO UPDATE SET last_read=excluded.last_read", (account_id, top))
    return {"ok": True}


# ---------------------------------------------------------------- profile i ranking

def equities(db) -> dict[int, Decimal]:
    rows = db.execute(
        "SELECT a.id, b.symbol, b.available, b.locked, s.last_price FROM accounts a "
        "JOIN balances b ON b.account_id=a.id LEFT JOIN assets s ON s.symbol=b.symbol "
        "WHERE a.api_key NOT LIKE 'bot-%' AND a.api_key NOT LIKE 'sys-%' AND a.deleted=0").fetchall()
    out: dict[int, Decimal] = defaultdict(Decimal)
    for r in rows:
        qty = Decimal(r["available"] or "0") + Decimal(r["locked"] or "0")
        out[r["id"]] += qty if r["symbol"] == "USD" else qty * Decimal(r["last_price"] or "0")
    return out


def profile(username: str, viewer_id: int | None = None) -> dict:
    with connect() as db:
        acc = db.execute("SELECT id,username,role,created_at,last_seen,api_key,hide_portfolio,deleted FROM accounts WHERE lower(username)=lower(?)",
                         (username,)).fetchone()
        if acc is None or is_system_key(acc["api_key"]) or acc["deleted"]:
            raise HTTPException(404, "Nie ma takiego gracza")
        eq = equities(db)
        ranked = sorted(eq.items(), key=lambda kv: kv[1], reverse=True)
        rank = next((i + 1 for i, (aid, _) in enumerate(ranked) if aid == acc["id"]), None)
        holdings = []
        for r in db.execute("SELECT b.symbol,b.available,b.locked,s.last_price,s.name FROM balances b LEFT JOIN assets s ON s.symbol=b.symbol "
                            "WHERE b.account_id=?", (acc["id"],)):
            qty = Decimal(r["available"] or "0") + Decimal(r["locked"] or "0")
            if qty <= 0:
                continue
            value = qty if r["symbol"] == "USD" else qty * Decimal(r["last_price"] or "0")
            holdings.append({"symbol": r["symbol"], "name": r["name"] or r["symbol"], "quantity": float(qty), "usd": float(value)})
        holdings.sort(key=lambda h: h["usd"], reverse=True)
        trades = db.execute("SELECT COUNT(*) FROM trades WHERE buyer_id=? OR seller_id=?", (acc["id"], acc["id"])).fetchone()[0]
        created = db.execute("SELECT COUNT(*) FROM assets WHERE creator_id=?", (acc["id"],)).fetchone()[0]
        farm = db.execute("SELECT state FROM mining_farms WHERE account_id=?", (acc["id"],)).fetchone()
        messages = db.execute("SELECT COUNT(*) FROM chat_messages WHERE account_id=?", (acc["id"],)).fetchone()[0]
    mining = json.loads(farm["state"]) if farm else None
    if acc["hide_portfolio"] and viewer_id != acc["id"]:
        holdings, mining = [], None
    return {
        "id": acc["id"], "username": acc["username"], "role": acc["role"], "created_at": acc["created_at"],
        "last_seen": acc["last_seen"], "hide_portfolio": bool(acc["hide_portfolio"]),
        "equity": None if acc["hide_portfolio"] and viewer_id != acc["id"] else float(eq.get(acc["id"], Decimal(0))),
        "rank": None if acc["hide_portfolio"] and viewer_id != acc["id"] else rank, "players": len(ranked),
        "holdings": holdings[:8], "trades": trades, "companies": created, "chat_messages": messages,
        "mining": None if mining is None else {
            "devices": len(mining.get("devices", [])), "mined_usd_total": mining.get("mined_usd_total", 0.0),
            "location": mining.get("location", "room")},
    }


# ---------------------------------------------------------------- blokady i usuwanie kont

def cancel_open_orders(db, account_id: int) -> int:
    """Anuluje otwarte zlecenia gracza i zwalnia zablokowane środki (w bieżącej transakcji)."""
    n = 0
    for o in db.execute("SELECT id,side,symbol,remaining,price FROM orders WHERE account_id=? AND status IN ('OPEN','PARTIAL')",
                        (account_id,)).fetchall():
        remaining = D(o["remaining"])
        if o["side"] == "buy":
            av, lk = get_balance(db, account_id, "USD")
            release = min(lk, remaining * D(o["price"] or "0"))
            set_balance(db, account_id, "USD", av + release, lk - release)
        else:
            av, lk = get_balance(db, account_id, o["symbol"])
            release = min(lk, remaining)
            set_balance(db, account_id, o["symbol"], av + release, lk - release)
        db.execute("UPDATE orders SET status='CANCELLED' WHERE id=?", (o["id"],))
        n += 1
    return n


def anonymize_account(db, account_id: int) -> None:
    """Miękkie usunięcie: konto nie loguje się, dane osobowe znikają, historia giełdy zostaje (wykresy i rozliczenia)."""
    cancel_open_orders(db, account_id)
    # Myślnik jest poza alfabetem rejestracji – nikt nie zajmie tej nazwy wcześniej i nie zablokuje usunięcia.
    name = f"usuniety-{account_id}-{secrets.token_hex(3)}"
    db.execute("UPDATE accounts SET username=?, api_key=?, password_hash=NULL, role='player', banned=1, deleted=1, "
               "hide_portfolio=1 WHERE id=?", (name, f"sys-deleted-{secrets.token_hex(12)}", account_id))
    db.execute("UPDATE chat_messages SET username='Usunięty gracz' WHERE account_id=?", (account_id,))
    db.execute("DELETE FROM notifications WHERE account_id=?", (account_id,))
    db.execute("DELETE FROM notification_reads WHERE account_id=?", (account_id,))
    db.execute("DELETE FROM mining_farms WHERE account_id=?", (account_id,))
    from . import production
    production.close_owner_companies(db, account_id)


def delete_own_account(account: dict, password: str, confirm: str) -> dict:
    if confirm != "USUŃ":
        raise HTTPException(400, "Wpisz USUŃ, żeby potwierdzić usunięcie konta")
    if account.get("role") == "owner":
        raise HTTPException(400, "Właściciel serwera nie może usunąć konta – najpierw przekaż własność z konsoli")
    with connect() as db:
        row = db.execute("SELECT password_hash FROM accounts WHERE id=?", (account["id"],)).fetchone()
    if row is None or not check_password(password or "", row["password_hash"]):
        raise HTTPException(403, "Nieprawidłowe hasło")
    with transaction() as db:
        fresh = db.execute("SELECT password_hash FROM accounts WHERE id=?", (account["id"],)).fetchone()
        if fresh is None or fresh["password_hash"] != row["password_hash"]:
            raise HTTPException(409, "Hasło zmieniło się w międzyczasie – spróbuj jeszcze raz")
        anonymize_account(db, account["id"])
    return {"ok": True}


def set_privacy(account_id: int, hide: bool) -> dict:
    with transaction() as db:
        db.execute("UPDATE accounts SET hide_portfolio=? WHERE id=?", (1 if hide else 0, account_id))
    return {"ok": True, "hide_portfolio": hide}


# ---------------------------------------------------------------- administracja

def require_admin(account: dict) -> None:
    if account.get("role") not in ADMINS:
        raise HTTPException(403, "Tylko dla administratora")


def require_developer(account: dict) -> None:
    if account.get("role") not in STAFF:
        raise HTTPException(403, "Tylko dla zespołu serwera")


def _log(db, admin: dict, action: str, details: str = "") -> None:
    db.execute("INSERT INTO admin_log(admin_id,admin,action,details,created_at) VALUES(?,?,?,?,?)",
               (admin["id"], admin["username"], action, details[:500], int(time.time())))


def admin_overview() -> dict:
    with connect() as db:
        return admin_overview_db(db)


def _active_miners(db) -> int:
    from . import mining
    return mining.active_miners(db)


def _company_stats(db) -> dict:
    """Firmy graczy w panelu: ile ich jest, ile działa, ile mają gotówki i mocy koparek, czy gospodarka nie stoi."""
    from . import production
    production.init_tables(db)
    n = operating = liquidated = 0
    cash = Decimal(0)
    farm_hash = 0.0
    for r in db.execute("SELECT state FROM player_companies"):
        st = json.loads(r["state"])
        n += 1
        operating += st.get("stage") in ("OPERATING", "IPO_REVIEW", "PUBLIC")
        liquidated += st.get("stage") == "LIQUIDATED"
        try:
            cash += Decimal(str(st.get("cash", "0")))
        except Exception:
            pass
        farm_hash += float(st.get("farm_hash", 0.0) or 0.0)
    err = db.execute("SELECT value FROM production_meta WHERE key='economy_error'").fetchone()
    return {"companies": n, "companies_operating": operating, "companies_liquidated": liquidated, "companies_cash": float(cash),
            "company_farm_hash": round(farm_hash, 1), "economy_error": err["value"] if err else ""}


def admin_overview_db(db) -> dict:
    if True:
        eq = equities(db)
        players = []
        for r in db.execute("SELECT id,username,role,banned,muted_until,created_at,last_seen,api_key,password_hash,deleted FROM accounts ORDER BY id"):
            if is_system_key(r["api_key"]) or r["deleted"]:
                continue
            usd = get_balance(db, r["id"], "USD")[0]
            players.append({"id": r["id"], "username": r["username"], "role": r["role"], "banned": bool(r["banned"]),
                            "muted_until": r["muted_until"], "created_at": r["created_at"], "last_seen": r["last_seen"],
                            "equity": float(eq.get(r["id"], Decimal(0))), "usd": float(usd), "has_password": bool(r["password_hash"])})
        stats = {
            "players": len(players),
            "online_15min": sum(1 for p in players if p["last_seen"] > time.time() - 900),
            "trades": db.execute("SELECT COUNT(*) FROM trades").fetchone()[0],
            "trades_24h": db.execute("SELECT COUNT(*) FROM trades WHERE created_at > datetime('now','-1 day')").fetchone()[0],
            "open_orders": db.execute("SELECT COUNT(*) FROM orders WHERE status IN ('OPEN','PARTIAL')").fetchone()[0],
            "assets": db.execute("SELECT COUNT(*) FROM assets").fetchone()[0],
            "chat_messages": db.execute("SELECT COUNT(*) FROM chat_messages").fetchone()[0],
            "miners": _active_miners(db),
            **_company_stats(db),
            "usd_total": float(sum(Decimal(r["available"] or "0") + Decimal(r["locked"] or "0")
                                   for r in db.execute("SELECT available,locked FROM balances WHERE symbol='USD'"))),
        }
        log = [dict(r) for r in db.execute("SELECT admin,action,details,created_at FROM admin_log ORDER BY id DESC LIMIT 40")]
        assets = [dict(r) for r in db.execute("SELECT symbol,name,last_price,total_supply,creator_id FROM assets ORDER BY symbol")]
    players.sort(key=lambda p: p["equity"], reverse=True)
    return {"stats": stats, "players": players, "settings": all_settings(), "log": log, "assets": assets}


def admin_player(admin: dict, player_id: int, op: str, body: dict) -> dict:
    with transaction() as db:
        row = db.execute("SELECT id,username,api_key,role FROM accounts WHERE id=?", (player_id,)).fetchone()
        if row is None or is_system_key(row["api_key"]):
            raise HTTPException(404, "Nie ma takiego gracza")
        name = row["username"]
        # Hierarchia: właściciela nie rusza nikt przez API, członków zespołu tylko właściciel.
        if op in ("grant", "mute", "ban", "password") and row["id"] != admin["id"]:
            if row["role"] == "owner":
                raise HTTPException(403, "Konta właściciela nie można zmieniać przez panel")
            if row["role"] in ADMINS and admin.get("role") != "owner":
                raise HTTPException(403, "Administratora może zmieniać tylko właściciel")
        if op in ("grant",) and row["id"] == admin["id"]:
            raise HTTPException(403, "Nie możesz przyznawać środków samemu sobie")
        if op == "grant":
            symbol = str(body.get("symbol", "USD")).upper()
            amount = _admin_decimal(body.get("amount", "0"), D("1000000000000"))
            if not db.execute("SELECT 1 FROM assets WHERE symbol=?", (symbol,)).fetchone() and symbol != "USD":
                raise HTTPException(404, "Nie ma takiego aktywa")
            av, lk = get_balance(db, player_id, symbol)
            if av + amount < 0:
                raise HTTPException(400, "Saldo nie może być ujemne")
            set_balance(db, player_id, symbol, av + amount, lk)
            notify(db, player_id, f"Administrator {'dodał' if amount >= 0 else 'odjął'} {abs(amount)} {symbol}.", "admin")
            _log(db, admin, "grant", f"{name}: {amount} {symbol}")
        elif op == "ban":
            banned = 1 if body.get("banned", True) else 0
            if player_id == admin["id"] or row["role"] == "owner":
                raise HTTPException(400, "Nie można zablokować tego konta")
            if row["role"] in ADMINS and admin.get("role") != "owner":
                raise HTTPException(403, "Administratora blokuje tylko właściciel")
            db.execute("UPDATE accounts SET banned=? WHERE id=?", (banned, player_id))
            if banned:
                cancelled = cancel_open_orders(db, player_id)
                if cancelled:
                    _log(db, admin, "ban-cancel-orders", f"{name}: {cancelled}")
            _log(db, admin, "ban" if banned else "unban", name)
        elif op == "mute":
            try:
                minutes = max(0, min(525_600, int(body.get("minutes", 60))))
            except (TypeError, ValueError):
                raise HTTPException(400, "Nieprawidłowa liczba minut")
            db.execute("UPDATE accounts SET muted_until=? WHERE id=?", (int(time.time()) + minutes * 60 if minutes else 0, player_id))
            if minutes:
                notify(db, player_id, f"Administrator wyciszył Cię na czacie na {minutes} min.", "admin")
            _log(db, admin, "mute", f"{name}: {minutes} min")
        elif op == "role":
            role = str(body.get("role", "player"))
            if admin.get("role") != "owner":
                raise HTTPException(403, "Role nadaje tylko właściciel serwera")
            if role not in ("player", "developer", "admin"):
                raise HTTPException(400, "Rola: player, developer albo admin")
            if row["role"] == "owner":
                raise HTTPException(400, "Właściciela zmienia się tylko z konsoli serwera")
            db.execute("UPDATE accounts SET role=? WHERE id=?", (role, player_id))
            _log(db, admin, "role", f"{name}: {role}")
        elif op == "reset_password":
            # Nikt nie ustawia cudzego hasła. Właściciel może tylko wymusić reset: jednorazowy kod,
            # który gracz musi zmienić przy pierwszym logowaniu. Stare klucze przestają działać.
            if admin.get("role") != "owner":
                raise HTTPException(403, "Reset hasła może wymusić tylko właściciel serwera")
            if row["id"] == admin["id"]:
                raise HTTPException(400, "Własne hasło zmień w Ustawieniach (wymaga obecnego hasła)")
            # Nowy kod nadpisuje poprzedni (stary przestaje działać), ważny 24 h, po zmianie hasła bezużyteczny.
            code = secrets.token_urlsafe(9)
            db.execute("UPDATE accounts SET password_hash=?, api_key=?, must_change_password=1, reset_expires=? WHERE id=?",
                       (make_password(code), secrets.token_urlsafe(32), int(time.time()) + RESET_CODE_TTL, player_id))
            _log(db, admin, "reset-password", name)
            out = admin_overview_db(db)
            out["reset_code"] = code
            out["reset_for"] = name
            out["reset_valid_hours"] = RESET_CODE_TTL // 3600
            return out
        elif op == "delete":
            if admin.get("role") != "owner":
                raise HTTPException(403, "Konta usuwa tylko właściciel serwera")
            if row["role"] == "owner" or row["id"] == admin["id"]:
                raise HTTPException(400, "Nie można usunąć konta właściciela")
            anonymize_account(db, player_id)
            _log(db, admin, "delete", name)
        else:
            raise HTTPException(400, "Nieznana operacja")
    return admin_overview()


def admin_broadcast(admin: dict, text: str) -> dict:
    text = (text or "").strip()
    if not text:
        raise HTTPException(400, "Pusta wiadomość")
    with transaction() as db:
        notify(db, None, text, "broadcast")
        db.execute("INSERT INTO chat_messages(account_id,username,channel,text,role,created_at) VALUES(?,?,?,?,?,?)",
                   (admin["id"], admin["username"], "global", "📢 " + text[:290], "admin", int(time.time())))
        _log(db, admin, "broadcast", text)
    return {"ok": True}


def admin_settings(admin: dict, values: dict) -> dict:
    with transaction() as db:
        for key, value in values.items():
            if key not in DEFAULT_SETTINGS:
                raise HTTPException(400, f"Nieznane ustawienie: {key}")
            value = str(value).strip()
            if not SETTING_RULES[key](value):
                raise HTTPException(400, f"Nieprawidłowa wartość ustawienia {key}")
            set_setting(db, key, value)
            _log(db, admin, "setting", f"{key}={value}")
    return all_settings()


def _admin_decimal(raw, limit: Decimal) -> Decimal:
    """Kwota z panelu: skończona, w limicie, maks. 8 miejsc po przecinku (bez Infinity/NaN)."""
    try:
        v = D(str(raw))
    except Exception:
        raise HTTPException(400, "Nieprawidłowa liczba")
    if not v.is_finite() or abs(v) > limit or v != v.quantize(D("0.00000001")):
        raise HTTPException(400, f"Liczba musi być skończona, do {limit}, maks. 8 miejsc po przecinku")
    return v


SETTING_RULES = {
    "maintenance": lambda v: v in ("0", "1"), "bots_paused": lambda v: v in ("0", "1"), "chat_enabled": lambda v: v in ("0", "1"),
    "announcement": lambda v: len(v) <= 300,
    "mining_time_scale": lambda v: v == "" or (v.replace(".", "", 1).isdigit() and 1 <= float(v) <= 1440),
    "latest_app_version": lambda v: bool(__import__("re").fullmatch(r"\d{1,3}(\.\d{1,3}){0,2}", v)),
    "starting_usd": lambda v: v.isdigit() and 0 <= int(v) <= 10_000_000,
}


def admin_asset_price(admin: dict, symbol: str, price: str) -> dict:
    p = _admin_decimal(price, D("1000000000"))
    if p <= 0:
        raise HTTPException(400, "Cena musi być dodatnia")
    with transaction() as db:
        if db.execute("UPDATE assets SET last_price=? WHERE symbol=?", (str(p), symbol.upper())).rowcount == 0:
            raise HTTPException(404, "Nie ma takiego aktywa")
        _log(db, admin, "price", f"{symbol.upper()}={p}")
    return {"ok": True}


def admin_delete_message(admin: dict, message_id: int) -> dict:
    with transaction() as db:
        db.execute("UPDATE chat_messages SET deleted=1 WHERE id=?", (message_id,))
        _log(db, admin, "chat-delete", str(message_id))
    return {"ok": True}


def app_version() -> dict:
    return {"latest": setting("latest_app_version") or APP_LATEST_VERSION, "changelog": CHANGELOG,
            "announcement": setting("announcement"), "maintenance": setting("maintenance") == "1"}
