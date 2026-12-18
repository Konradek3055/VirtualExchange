
from fastapi import FastAPI,Header,HTTPException,WebSocket,WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from .db import init_db,connect,db_path
from .schemas import CreateAccount,OrderIn,AssetCreate
from .engine import place_order,cancel_order,seed
from .assets import asset_info, create_user_asset, report_asset
from .economy.api import router as economy_router
from . import production, founding
from .economy import scheduler as economy_scheduler
from . import market_bots
from . import ai_lab
from . import candles as candles_store
from . import mining
from . import studios
from . import social
from . import ws_hub
from . import leader
from . import backup
from fastapi import Request, Path, Query
from fastapi.responses import HTMLResponse, JSONResponse, Response
from fastapi.middleware.gzip import GZipMiddleware
from starlette.concurrency import run_in_threadpool
from .companies import (get_company_development, upgrade_company, fund_company, withdraw_company, manage_company_staff)
import asyncio
import threading
import ipaddress
import os
import logging
import json
from contextlib import asynccontextmanager
import calendar
import secrets
import time
import sqlite3
from decimal import Decimal

@asynccontextmanager
async def lifespan(app: FastAPI):
    # Kilka procesów (VE_WORKERS): schemat bazy po kolei, prace w tle tylko w procesie-liderze (app/leader.py).
    with leader.init_lock():
        init_db()
        seed()
    tasks = [asyncio.create_task(ws_hub.hub.run(ws_validate_many, cross_process=leader.workers() > 1,
                                                 legacy_notify=_legacy_notify))]
    if os.environ.get("VE_PROFILE_DB") == "1":
        tasks.append(asyncio.create_task(_log_lock_stats()))
    lead = leader.leader_lock()
    stop_backfill = threading.Event()
    state: dict = {}

    async def start_leader() -> None:
        social.announce_owner_setup()
        economy_scheduler.bootstrap_if_requested()   # po init_db()
        seconds = economy_scheduler.interval_seconds()
        if seconds:
            tasks.append(asyncio.create_task(economy_scheduler.run_loop(seconds)))
        if mining.mining_enabled():
            tasks.append(asyncio.create_task(mining.run_loop()))
        if market_bots.bots_enabled():
            await asyncio.to_thread(market_bots.seed_bots_and_history)
            tasks.append(asyncio.create_task(market_bots.run_loop(market_bots.bot_interval_seconds(), notify_many)))
        if backup.schedule() is not None:
            tasks.append(asyncio.create_task(backup.run_loop()))
        # Uzupełnianie historii świec w tle (paczkami) – serwer przyjmuje graczy od razu.
        state["backfill"] = asyncio.create_task(asyncio.to_thread(candles_store.backfill_all, 0.02, stop_backfill))

    async def wait_for_leadership() -> None:
        while not lead.acquire():
            await asyncio.sleep(5)                     # lider padł → system zwolnił blokadę → przejmujemy
        log.warning("Ten proces przejął prace w tle (lider)")
        await start_leader()

    if lead.acquire():
        await start_leader()                         # jeden proces: wszystko jak dotąd, przed przyjęciem graczy
    else:
        tasks.append(asyncio.create_task(wait_for_leadership()))
    try:
        yield
    finally:
        for task in tasks:
            task.cancel()
        # Wątek uzupełniania kończy bieżącą paczkę (cała albo nic) – czekamy na niego, zanim baza zostanie zamknięta.
        stop_backfill.set()
        if "backfill" in state:
            try:
                await asyncio.wait_for(asyncio.shield(state["backfill"]), 30)
            except Exception:
                log.warning("Uzupełnianie świec nie zakończyło się przy zamykaniu – wznowi się przy następnym starcie")
        lead.release()

async def _log_lock_stats(every: float = 60.0) -> None:
    """Co minutę w logu: ile transakcji zapisu, ile czekały na blokadę SQLite i jak długo najdłużej ją trzymały."""
    from .db import lock_stats_reset
    while True:
        await asyncio.sleep(every)
        s = lock_stats_reset()
        if s["count"]:
            log.warning("SQLite: %d transakcji zapisu, czekanie śr. %.1f ms, maks. %.1f ms, >100 ms: %d, najdłuższe trzymanie %.1f ms (%s)",
                        s["count"], s["wait_total_ms"] / s["count"], s["wait_max_ms"], s["slow_waits"], s["hold_max_ms"], s["hold_where"])

def is_production() -> bool:
    """Serwer publiczny (np. Oracle Cloud za Caddy z HTTPS): VE_ENV=production."""
    return os.environ.get("VE_ENV", "").strip().lower() == "production"

# W produkcji bez publicznej dokumentacji API (mapa wszystkich tras) i bez CORS: aplikacja na Androida
# i panel administratora (ta sama domena) go nie potrzebują, a obce strony nie powinny wołać API.
_PROD = is_production()
app = FastAPI(title="VirtualExchange API",version="1.1",lifespan=lifespan,
              docs_url=None if _PROD else "/docs", redoc_url=None if _PROD else "/redoc",
              openapi_url=None if _PROD else "/openapi.json")
app.include_router(economy_router)
# Kompresja odpowiedzi – dodana PIERWSZA, więc jest warstwą najbliższą aplikacji. Musi być pod warstwami
# @app.middleware (limiter, nagłówki): one przekazują odpowiedź strumieniowo i GZip nad nimi nie znałby rozmiaru,
# kompresując nawet kilkubajtowe odpowiedzi. Klient wysyła Accept-Encoding: gzip (OkHttp w aplikacji i Cloudflare
# robią to same) – bez tego nagłówka odpowiedź idzie bez zmian. Poziom 5: świece 1000×1m 101 KB → 18 KB w ok.
# 1,4 ms (domyślny poziom 9: 17,6 KB w 5 ms). Odpowiedzi < 1 KB (m.in. logowanie z kluczem API) bez kompresji.
# WebSockety nie przechodzą przez tę warstwę.
app.add_middleware(GZipMiddleware, minimum_size=1024, compresslevel=5)
if not _PROD:
    app.add_middleware(CORSMiddleware,allow_origins=["*"],allow_methods=["*"],allow_headers=["*"])
sockets = {}
log = logging.getLogger("virtualexchange.api")


@app.middleware("http")
async def rate_limit(request: Request, call_next):
    if request.url.path not in ("/health", "/admin/panel") and social.rate_limit_enabled():
        # Kubełek: konto dla POPRAWNEGO klucza API (sprawdzonego w bazie – samego nagłówka nie da się użyć, bo jest
        # dowolny), adres dla reszty. Gracze za wspólnym adresem (CGNAT) nie dzielą więc jednego limitu, a losowe
        # klucze nie dają nowych kubełków. Dodatkowo wysoki sufit na adres dla wszystkiego razem.
        ip = client_ip(request)
        if not social.ip_ceiling.allow(ip):
            return JSONResponse({"detail": "Za dużo zapytań – zwolnij na chwilę"}, status_code=429)
        key = request.headers.get("x-api-key")
        known, account = social.rate_account_cached(key)
        if not known:
            account = await run_in_threadpool(social.rate_account, key)
        if not social.api_limiter.allow(f"a:{account}" if account is not None else f"ip:{ip}"):
            return JSONResponse({"detail": "Za dużo zapytań – zwolnij na chwilę"}, status_code=429)
    return await call_next(request)

# Rejestrowane po limiterze, więc jest warstwą zewnętrzną: nagłówki mają też odpowiedzi 429.
_SECURITY_HEADERS = {
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
    "Permissions-Policy": "camera=(), microphone=(), geolocation=()",
    "Cache-Control": "no-store",
}

# Panel administratora: skrypt tylko z tej strony, zapytania tylko do tego serwera. Nawet gdyby ktoś przemycił
# w danych (np. w czacie) kod strony, klucz admina nie wyjdzie do obcego adresu (connect-src/img-src 'self').
_PANEL_CSP = ("default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; "
              "connect-src 'self'; img-src 'self' data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")

@app.middleware("http")
async def security_headers(request: Request, call_next):
    """Nagłówki bezpieczeństwa dla każdej odpowiedzi (panel administratora nie da się osadzić w ramce,
    dane konta nie trafiają do pamięci podręcznej pośredników)."""
    response = await call_next(request)
    for k, v in _SECURITY_HEADERS.items():
        response.headers.setdefault(k, v)
    if request.url.path == "/admin/panel":
        response.headers["Content-Security-Policy"] = _PANEL_CSP
    if _PROD:
        # Serwer publiczny działa tylko przez HTTPS (Cloudflare / Caddy) – przeglądarka ma nie próbować http://.
        response.headers.setdefault("Strict-Transport-Security", "max-age=15552000")
    return response


MAX_BODY_BYTES = int(os.environ.get("VE_MAX_BODY", str(256 * 1024)))


class _BodyTooLarge(Exception):
    pass


class BodyLimit:
    """Limit rozmiaru treści zapytania (domyślnie 256 KB). Gra wysyła małe JSON-y; bez limitu jedno zapytanie
    na kilkaset MB zajęłoby pamięć serwera. Działa też dla treści bez nagłówka Content-Length (chunked)."""

    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        for name, value in scope.get("headers", ()):
            if name == b"content-length":
                try:
                    too_big = int(value) > MAX_BODY_BYTES
                except ValueError:
                    too_big = True
                if too_big:
                    return await self._reject(send)
        seen = 0
        started = False
        exceeded = False

        async def limited_receive():
            nonlocal seen, exceeded
            message = await receive()
            if message["type"] == "http.request":
                seen += len(message.get("body", b""))
                if seen > MAX_BODY_BYTES:
                    exceeded = True
                    raise _BodyTooLarge()
            return message

        async def tracking_send(message):
            nonlocal started
            if exceeded:
                # FastAPI zamienia przerwany odczyt treści na 400 – graczowi odpowiadamy właściwym 413.
                if message["type"] == "http.response.start" and not started:
                    started = True
                    await self._reject(send)
                return
            if message["type"] == "http.response.start":
                started = True
            await send(message)

        try:
            await self.app(scope, limited_receive, tracking_send)
        except _BodyTooLarge:
            if not started:
                await self._reject(send)

    @staticmethod
    async def _reject(send):
        body = '{"detail":"Za duże zapytanie"}'.encode()
        await send({"type": "http.response.start", "status": 413, "headers": [
            (b"content-type", b"application/json"), (b"content-length", str(len(body)).encode()),
            (b"x-content-type-options", b"nosniff"), (b"cache-control", b"no-store"), (b"connection", b"close")]})
        await send({"type": "http.response.body", "body": body})


app.add_middleware(BodyLimit)   # dodany ostatni = warstwa zewnętrzna, przed limiterem i resztą


_seen: dict[int, float] = {}

_ACCOUNT_SQL = "SELECT id,username,role,banned,muted_until,must_change_password,reset_expires FROM accounts WHERE api_key=?"

def account_from_key(key, allow_password_change: bool = False):
    if not key:
        raise HTTPException(401,"Zaloguj się (brak klucza API)")
    with connect() as db:
        row = db.execute(_ACCOUNT_SQL,(key,)).fetchone()
    account = _check_account(row, allow_password_change)
    now = time.time()
    if now - _seen.get(account["id"], 0) > 60:
        _seen[account["id"]] = now
        social.touch(account["id"])
    return account

def _check_account(row, allow_password_change: bool = False) -> dict:
    """Te same reguły dostępu dla API i gniazda v2 (bez zapisu „ostatnio widziany”)."""
    if row is None:
        raise HTTPException(401,"Nieprawidłowy klucz API – zaloguj się ponownie")
    if social.reset_expired(row):
        raise HTTPException(401,"Kod resetu hasła wygasł – poproś właściciela serwera o nowy")
    account = dict(row)
    if account["banned"]:
        raise HTTPException(403,"Konto zablokowane przez administratora")
    if account.get("must_change_password") and not allow_password_change:
        raise HTTPException(403,"Musisz ustawić nowe hasło (Ustawienia → Zmień hasło)")
    if account["role"] not in social.STAFF and social.setting("maintenance") == "1":
        raise HTTPException(503,"Przerwa techniczna – serwer wróci za chwilę")
    return account

_WS_CLOSE = {401: ws_hub.CLOSE_UNAUTHORIZED, 403: ws_hub.CLOSE_FORBIDDEN, 503: ws_hub.CLOSE_MAINTENANCE}

def ws_validate_many(keys: list[str]) -> dict[str, tuple[int | None, int]]:
    """Klucz → (id konta albo None, kod zamknięcia gniazda). Jedno połączenie z bazą na całą paczkę."""
    out = {}
    with connect() as db:
        for key in keys:
            try:
                out[key] = (_check_account(db.execute(_ACCOUNT_SQL, (key,)).fetchone())["id"], 1000)
            except HTTPException as e:
                out[key] = (None, _WS_CLOSE.get(e.status_code, ws_hub.CLOSE_FORBIDDEN))
    return out

def ws_validate(key: str) -> tuple[int | None, int]:
    return ws_validate_many([key])[key]

def access_changed() -> None:
    """Po zmianie klucza, hasła, banie, usunięciu konta, zmianie ustawień: limit wraca na adres,
    gniazda v2 są od razu sprawdzane i zamykane, jeśli straciły dostęp."""
    social.forget_rate_keys()
    ws_hub.hub.request_recheck()
    ws_hub.bump_access_version()     # pozostałe procesy serwera (VE_WORKERS) sprawdzą swoje gniazda od razu

@app.get("/health")
def health():
    return {"ok":True,"version":"1.1","features":["market","bots","mining","sentiment"],"server_id":social.server_id(),
            "maintenance":social.setting("maintenance") == "1"}

@app.post("/accounts")
def create_account(body:CreateAccount):
    import os
    if os.environ.get("VE_LEGACY_ACCOUNTS") != "1":
        raise HTTPException(410, "Zaktualizuj aplikację – konta zakłada się teraz z hasłem")
    key = secrets.token_urlsafe(32)
    try:
        with connect() as db:
            cur = db.execute("INSERT INTO accounts(username,api_key) VALUES(?,?)",(body.username,key))
            db.execute("INSERT INTO balances(account_id,symbol,available,locked) VALUES(?,?,?,?)",
                (cur.lastrowid,"USD","10000","0"))
            db.commit()
    except sqlite3.IntegrityError:
        raise HTTPException(409,"Username already exists")
    return {"id":cur.lastrowid,"username":body.username,"api_key":key,"starting_usd":"10000"}

@app.get("/me")
def me(x_api_key:str|None=Header(default=None)):
    return account_from_key(x_api_key)

@app.get("/portfolio")
def portfolio(x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    with connect() as db:
        rows = db.execute("""
            SELECT b.symbol,b.available,b.locked,a.last_price,a.name
            FROM balances b LEFT JOIN assets a ON a.symbol=b.symbol
            WHERE b.account_id=? ORDER BY b.symbol
        """,(account["id"],)).fetchall()
    return [dict(row) for row in rows]

@app.get("/assets")
def assets():
    with connect() as db:
        rows = db.execute("""
            SELECT symbol,name,last_price,description,total_supply,created_at,creator_id
            FROM assets ORDER BY symbol
        """).fetchall()
    return [dict(row) for row in rows]

@app.get("/stats")
def stats():
    """Statystyki aktywów z ostatnich 24 godzin (ze świec minutowych, dokładność do minuty)."""
    with connect() as db:
        symbols = [r["symbol"] for r in db.execute("SELECT symbol FROM assets")]
        fast = candles_store.stats(symbols)
        if fast is not None:
            held = candles_store.holders(db)
            for sym, item in fast.items():
                item["holders"] = held.get(sym, 0)
            return JSONResponse(fast)
        rows = db.execute("""
            SELECT symbol,price,quantity FROM trades
            WHERE created_at >= datetime('now','-1 day')
            ORDER BY id
        """).fetchall()

        holders = {
            r["symbol"]: r["n"]
            for r in db.execute("""
                SELECT b.symbol,COUNT(*) AS n FROM balances b JOIN accounts a ON a.id=b.account_id
                WHERE CAST(b.available AS REAL) + CAST(b.locked AS REAL) > 0
                  AND a.api_key NOT LIKE 'bot-%' AND a.api_key NOT LIKE 'sys-%' AND a.deleted=0
                GROUP BY b.symbol
            """)
        }

    acc = {
        symbol: {
            "open": None,
            "last": None,
            "high": None,
            "low": None,
            "volume": Decimal(0),
            "trades": 0,
        }
        for symbol in symbols
    }

    for row in rows:
        item = acc.get(row["symbol"])
        if item is None:
            continue

        price = Decimal(row["price"])
        quantity = Decimal(row["quantity"])

        if item["open"] is None:
            item["open"] = price

        item["last"] = price
        item["high"] = price if item["high"] is None else max(item["high"], price)
        item["low"] = price if item["low"] is None else min(item["low"], price)
        item["volume"] += price * quantity
        item["trades"] += 1

    result = {}

    for symbol, item in acc.items():
        change = Decimal(0)

        if item["open"] is not None and item["open"] > 0:
            change = (
                (item["last"] - item["open"])
                / item["open"]
                * Decimal(100)
            )

        result[symbol] = {
            "change_pct": round(float(change), 4),
            "volume_usd": (
                format(item["volume"].normalize(), "f")
                if item["trades"] else "0"
            ),
            "high": str(item["high"]) if item["high"] is not None else None,
            "low": str(item["low"]) if item["low"] is not None else None,
            "trades": item["trades"],
            "holders": holders.get(symbol, 0),
        }

    return result


@app.get("/assets/{symbol}")
def asset_detail(symbol:str):
    with connect() as db:
        return asset_info(db,symbol.upper())

@app.post("/assets/{symbol}/report")
def report(symbol:str,x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return report_asset(account["id"],symbol.upper())

@app.post("/assets",status_code=201)
def add_asset(body:AssetCreate,x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return create_user_asset(account["id"],body)

# ---- firmy: prywatne firmy graczy (BIZ-n, po IPO także ich ticker) obsługuje production.py,
# ---- dawne spółki z /assets – companies.py. Każda operacja sprawdza właściciela po stronie serwera.

@app.get("/companies/private")
def companies_private(x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return production.list_companies(account["id"])

@app.get("/founding/options")
def founding_options():
    return founding.options()

@app.post("/founding/preview")
def founding_preview(body:dict, x_api_key:str|None=Header(default=None)):
    account_from_key(x_api_key)
    return production.founding_preview(body or {})

@app.post("/founding/compare")
def founding_compare(body:dict, x_api_key:str|None=Header(default=None)):
    account_from_key(x_api_key)
    return production.founding_compare(body or {})

@app.post("/companies/private")
def companies_found(body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return production.found_company(account["id"], account["username"], body or {})

@app.get("/market/commodities")
def market_commodities():
    return production.commodity_market()

@app.get("/companies/{symbol}/development")
def company_development(symbol:str,x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    if production.is_player_company(symbol):
        return production.company_view(symbol, account["id"])
    return get_company_development(account["id"],symbol.upper())

@app.post("/companies/{symbol}/{op}")
def company_op(symbol:str, op:str, body:dict|None=None, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    body = body or {}
    if production.is_player_company(symbol):
        if op == "tech":
            return production.start_research(symbol, account["id"], str(body.get("tech", "")), bool(body.get("speedup")))
        if op == "contracts":
            return production.propose_contract(symbol, account["id"], body)
        if op not in ("capital", "staff", "upgrade", "convert", "ipo", "dividend", "withdraw", "amend", "submit", "premises", "tax_form"):
            raise HTTPException(404, "Nieznana operacja")
        return production.company_action(symbol, account["id"], op, body)
    if op == "upgrade":
        return upgrade_company(account["id"],symbol.upper(),str(body.get("branch", "")))
    if op == "capital":
        return fund_company(account["id"],symbol.upper(),body.get("amount"))
    if op == "dividend":
        return withdraw_company(account["id"],symbol.upper(),body.get("amount"))
    if op == "staff":
        return manage_company_staff(account["id"],symbol.upper(),str(body.get("action", "")),body.get("count", 1))
    raise HTTPException(404, "Nieznana operacja")

@app.get("/companies/{symbol}/production")
def company_production(symbol:str, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return production.production_view(symbol, account["id"])

@app.post("/companies/{symbol}/production/{op}")
def company_production_op(symbol:str, op:str, body:dict|None=None, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return production.production_action(symbol, account["id"], op, body or {})

@app.get("/companies/{symbol}/contracts")
def company_contracts(symbol:str, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return production.contracts_view(symbol, account["id"])

@app.post("/companies/{symbol}/contracts/{contract_id}/{op}")
def company_contract_op(symbol:str, op:str, contract_id:int=Path(ge=1, le=2**62), x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return production.contract_action(symbol, account["id"], contract_id, op)

@app.get("/companies/{symbol}/tech")
def company_tech(symbol:str, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return production.tech_view(symbol, account["id"])

@app.get("/bots")
def bots():
    if not market_bots.bots_enabled():
        return []
    return market_bots.bot_overview()

# ---------------------------------------------------------------- konta, czat, powiadomienia, admin

@app.post("/auth/register")
def auth_register(body:dict, request:Request):
    username = str(body.get("username","")).strip()
    social.guard_login(client_ip(request), username)
    return social.register(username, str(body.get("password","")), str(body.get("owner_code","")))

@app.post("/auth/login")
def auth_login(body:dict, request:Request):
    username = str(body.get("username","")).strip()
    social.guard_login(client_ip(request), username)
    return social.login(username, str(body.get("password","")), str(body.get("owner_code","")))

@app.post("/auth/rotate")
def auth_rotate(x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    try:
        return social.rotate_key(account["id"])
    finally:
        access_changed()

@app.post("/auth/password")
def auth_password(body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key, allow_password_change=True)
    try:
        return social.change_password(account["id"], str(body.get("old_password","")), str(body.get("password","")))
    finally:
        access_changed()

@app.post("/auth/delete")
def auth_delete(body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    try:
        return social.delete_own_account(account, str(body.get("password","")), str(body.get("confirm","")))
    finally:
        access_changed()

@app.post("/auth/privacy")
def auth_privacy(body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return social.set_privacy(account["id"], bool(body.get("hide_portfolio", True)))

@app.get("/app/version")
def app_version():
    return social.app_version()

@app.get("/chat")
def chat_list(channel:str="global", after:int=0, x_api_key:str|None=Header(default=None)):
    account_from_key(x_api_key)
    return social.chat_list(channel, after)

@app.post("/chat")
async def chat_post(body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    msg = social.chat_post(account, str(body.get("channel","global")), str(body.get("text","")))
    for ws in list(sockets.get("*", set())):
        try:
            await ws.send_json({"type":"chat","channel":msg["channel"]})
        except Exception:
            sockets["*"].discard(ws)
    return msg

@app.get("/notifications")
def notifications(x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return social.notifications(account["id"])

@app.post("/notifications/read")
def notifications_read(x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return social.mark_read(account["id"])

@app.get("/profile/{username}")
def profile(username:str, x_api_key:str|None=Header(default=None)):
    viewer = None
    if x_api_key:
        try:
            viewer = account_from_key(x_api_key)["id"]
        except HTTPException:
            viewer = None
    return social.profile(username, viewer)

def _admin(x_api_key):
    account = account_from_key(x_api_key)
    social.require_admin(account)
    return account

def _dev(x_api_key):
    account = account_from_key(x_api_key)
    social.require_developer(account)
    return account

@app.get("/admin/overview")
def admin_overview(x_api_key:str|None=Header(default=None)):
    _admin(x_api_key)
    data = social.admin_overview()
    data["mining_time_scale"] = mining.time_scale()
    return data

@app.post("/admin/players/{player_id}/{op}")
def admin_player(player_id:int, op:str, body:dict, x_api_key:str|None=Header(default=None)):
    try:
        return social.admin_player(_admin(x_api_key), player_id, op, body or {})
    finally:
        access_changed()   # ban, reset hasła, usunięcie – limit konta i gniazda v2 od razu

@app.post("/admin/broadcast")
def admin_broadcast(body:dict, x_api_key:str|None=Header(default=None)):
    return social.admin_broadcast(_admin(x_api_key), str(body.get("text","")))

@app.post("/admin/settings")
def admin_settings(body:dict, x_api_key:str|None=Header(default=None)):
    try:
        return social.admin_settings(_admin(x_api_key), body or {})
    finally:
        access_changed()   # np. przerwa techniczna zamyka gniazda graczy

@app.post("/admin/assets/{symbol}/price")
def admin_asset_price(symbol:str, body:dict, x_api_key:str|None=Header(default=None)):
    return social.admin_asset_price(_admin(x_api_key), symbol, str(body.get("price","0")))

@app.post("/admin/mining/step")
def admin_mining_step(body:dict, x_api_key:str|None=Header(default=None)):
    _admin(x_api_key)
    try:
        hours = max(0.0, min(24.0, float(body.get("hours", 1))))
    except (TypeError, ValueError):
        raise HTTPException(400, "Nieprawidłowa liczba godzin")
    for _ in range(int(hours * 12)):
        mining.step(5.0)
    return {"ok": True, "hours": hours}

@app.delete("/admin/chat/{message_id}")
def admin_chat_delete(message_id:int, x_api_key:str|None=Header(default=None)):
    return social.admin_delete_message(_admin(x_api_key), message_id)

@app.get("/admin/panel", response_class=HTMLResponse)
def admin_panel():
    from pathlib import Path
    return (Path(__file__).parent / "admin_panel.html").read_text(encoding="utf-8")

@app.get("/mining")
def mining_view(x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return mining.view(account["id"])

@app.post("/mining/{op}")
def mining_action(op:str, body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    try:
        return mining.action(account["id"], op, body or {})
    except mining.MiningError as error:
        raise HTTPException(400, str(error))

@app.get("/ai")
def ai_view(x_api_key:str|None=Header(default=None)):
    """Laboratorium AI: klaster z kopalni, trening, modele i rynek API."""
    account = account_from_key(x_api_key)
    return ai_lab.view(account["id"])

@app.post("/ai/{op}")
def ai_action(op:str, body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return ai_lab.action(account["id"], op, body or {})

@app.get("/studio")
def studio_view(x_api_key:str|None=Header(default=None)):
    """Studio gier i animacji gracza."""
    account = account_from_key(x_api_key)
    return studios.view(account["id"])

@app.get("/studio/store/{kind}")
def studio_store(kind:str, x_api_key:str|None=Header(default=None)):
    """Lista wydanych produkcji graczy i studiów NPC (z serwera; aplikacja jej już nie pokazuje)."""
    account = account_from_key(x_api_key)
    return studios.store(account["id"], kind)

@app.post("/studio/store/{store_id}/{op}")
def studio_store_action(store_id:int, op:str, body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    if op == "play":
        return studios.play(account["id"], store_id)
    if op == "buy":
        return studios.buy(account["id"], store_id)
    if op == "rate":
        try:
            stars = int((body or {}).get("stars"))
        except (TypeError, ValueError):
            raise HTTPException(400, "Ocena 1–5")
        return studios.rate(account["id"], store_id, stars)
    raise HTTPException(404, "Nieznana operacja")

@app.post("/studio/{op}")
def studio_action(op:str, body:dict, x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    return studios.action(account["id"], op, body or {}, role=account.get("role") or "player")

@app.get("/leaderboard")
def leaderboard(limit:int=20):
    """Ranking graczy serwera według wartości portfela (bez botów i kont systemowych)."""
    with connect() as db:
        rows = db.execute(
            "SELECT a.id, a.username, b.symbol, b.available, b.locked, s.last_price FROM accounts a "
            "JOIN balances b ON b.account_id=a.id LEFT JOIN assets s ON s.symbol=b.symbol "
            "WHERE a.api_key NOT LIKE 'bot-%' AND a.api_key NOT LIKE 'sys-%' AND a.banned=0 AND a.deleted=0 AND a.hide_portfolio=0"
        ).fetchall()
        farms = {r["account_id"] for r in db.execute("SELECT account_id,state FROM mining_farms")
                 if any(v > 0 for v in json.loads(r["state"]).get("active_hash", {}).values())}
    totals = {}
    for r in rows:
        qty = Decimal(r["available"] or "0") + Decimal(r["locked"] or "0")
        value = qty if r["symbol"] == "USD" else qty * Decimal(r["last_price"] or "0")
        entry = totals.setdefault(r["id"], {"id": r["id"], "username": r["username"], "equity": Decimal("0")})
        entry["equity"] += value
    ranked = sorted(totals.values(), key=lambda e: e["equity"], reverse=True)[:max(1, min(limit, 100))]
    return [{"rank": i + 1, "id": e["id"], "username": e["username"], "equity": float(e["equity"]),
             "miner": e["id"] in farms} for i, e in enumerate(ranked)]

@app.get("/server/info")
def server_info():
    with connect() as db:
        players = db.execute("SELECT COUNT(*) FROM accounts WHERE api_key NOT LIKE 'bot-%' AND api_key NOT LIKE 'sys-%'").fetchone()[0]
        miners = mining.active_miners(db)
        trades = db.execute("SELECT COUNT(*) FROM trades").fetchone()[0]
        assets = db.execute("SELECT COUNT(*) FROM assets").fetchone()[0]
        production.init_tables(db)
        companies = db.execute("SELECT COUNT(*) FROM player_companies").fetchone()[0]
    return {"version": "1.1", "players": players, "miners": miners, "trades": trades, "assets": assets, "companies": companies,
            "mining_time_scale": mining.time_scale(), "bots": market_bots.bots_enabled()}

@app.get("/market/sentiment")
def market_sentiment():
    return market_bots.crypto_sentiment()

WS_SEND_TIMEOUT = 2.0

async def _send_or_drop(target, ws, payload):
    """Wysyła powiadomienie; martwe lub zawieszone gniazdo (np. telefon zamknął aplikację
    bez rozłączenia) jest usuwane, żeby nie blokowało botów ani zleceń."""
    try:
        await asyncio.wait_for(ws.send_json(payload), WS_SEND_TIMEOUT)
    except Exception:
        sockets.get(target, set()).discard(ws)
        try:
            await asyncio.wait_for(ws.close(code=1011), 1.0)
        except Exception:
            pass

async def notify(symbol):
    symbol = symbol.upper()
    ws_hub.hub.publish(symbol)
    payload = {"type":"update","symbol":symbol}
    jobs = [_send_or_drop(target, ws, payload) for target in (symbol, "*") for ws in list(sockets.get(target,set()))]
    if jobs:
        await asyncio.gather(*jobs)

async def _legacy_notify(symbols):
    """Zmiany z innych procesów serwera (VE_WORKERS > 1) do starych gniazd /ws/market i /ws/{symbol} tego procesu."""
    for symbol in symbols:
        payload = {"type":"update","symbol":symbol}
        jobs = [_send_or_drop(target, ws, payload) for target in (symbol, "*") for ws in list(sockets.get(target,set()))]
        if jobs:
            await asyncio.gather(*jobs)

async def notify_many(symbols):
    for sym in symbols:
        await notify(sym)

@app.post("/orders")
async def add_order(body:OrderIn,x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    result = place_order(account["id"],body)
    ws_hub.hub.account_event(account["id"], "order")
    await notify(result["symbol"])
    return result

@app.delete("/orders/{order_id}")
async def delete_order(order_id:int,x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    result = cancel_order(account["id"],order_id)
    ws_hub.hub.account_event(account["id"], "order")
    await notify(result["symbol"])
    return result

@app.get("/orders")
def my_orders(x_api_key:str|None=Header(default=None)):
    account = account_from_key(x_api_key)
    with connect() as db:
        rows = db.execute(
            "SELECT * FROM orders WHERE account_id=? ORDER BY id DESC LIMIT 100",
            (account["id"],)
        ).fetchall()
    return [dict(row) for row in rows]

def _my_fills(db, account_id, symbol=None, limit=None, newest_first=True):
    """Transakcje konta z obu stron, każda strona przez własny indeks (buyer_id/seller_id, id)."""
    cond = " AND symbol=?" if symbol else ""
    args = [account_id] + ([symbol] if symbol else []) + [account_id] + ([symbol] if symbol else [])
    sql = f"""SELECT id,symbol,price,quantity,buy_order_id AS order_id,created_at,'buy' AS side FROM trades WHERE buyer_id=?{cond}
              UNION ALL
              SELECT id,symbol,price,quantity,sell_order_id AS order_id,created_at,'sell' AS side FROM trades WHERE seller_id=?{cond}
              ORDER BY id {"DESC" if newest_first else "ASC"}"""
    if limit:
        sql += " LIMIT ?"; args.append(limit)
    return db.execute(sql, args).fetchall()

@app.get("/me/trades")
def my_trades(symbol:str|None=None,limit:int=200,x_api_key:str|None=Header(default=None)):
    """Moje wykonane transakcje (najnowsze pierwsze): strona, cena, ilość, wartość, numer zlecenia."""
    account = account_from_key(x_api_key)
    limit = max(1,min(limit,1000))
    with connect() as db:
        rows = _my_fills(db, account["id"], symbol.strip().upper() if symbol else None, limit)
    return [{"id":r["id"],"symbol":r["symbol"],"side":r["side"],"price":r["price"],"quantity":r["quantity"],
             "value":str((Decimal(r["price"])*Decimal(r["quantity"])).quantize(Decimal("0.00000001"))),
             "order_id":r["order_id"],"created_at":r["created_at"]} for r in rows]

@app.get("/me/positions")
def my_positions(x_api_key:str|None=Header(default=None)):
    """Koszt pozycji z całej historii transakcji (metoda średniego kosztu): ilość kupiona i niesprzedana,
    średnia cena zakupu, zrealizowany wynik. Monety z kopalni czy akcje z emisji nie mają ceny zakupu."""
    account = account_from_key(x_api_key)
    with connect() as db:
        rows = _my_fills(db, account["id"], newest_first=False)
    pos = {}
    for r in rows:
        p = pos.setdefault(r["symbol"], {"qty":Decimal(0),"cost":Decimal(0),"realized":Decimal(0),"bought":Decimal(0),"sold":Decimal(0)})
        price, q = Decimal(r["price"]), Decimal(r["quantity"])
        if r["side"] == "buy":
            p["qty"] += q; p["cost"] += price*q; p["bought"] += q
        else:
            p["sold"] += q
            covered = min(q, p["qty"])
            if covered > 0:
                avg = p["cost"]/p["qty"]
                p["realized"] += (price-avg)*covered
                p["cost"] -= avg*covered
                p["qty"] -= covered
                if p["qty"] == 0:
                    p["cost"] = Decimal(0)
    step = Decimal("0.00000001")
    return {s:{"qty":str(p["qty"].normalize()),"avg_cost":str((p["cost"]/p["qty"]).quantize(step)) if p["qty"] > 0 else None,
               "realized":str(p["realized"].quantize(step)),"bought":str(p["bought"].normalize()),"sold":str(p["sold"].normalize())}
            for s,p in pos.items()}

@app.get("/orderbook/{symbol}")
def orderbook(symbol:str):
    with connect() as db:
        rows = db.execute("""
            SELECT side,price,price_i,remaining FROM orders
            WHERE symbol=? AND status IN ('OPEN','PARTIAL') AND price_i IS NOT NULL
        """,(symbol.upper(),)).fetchall()
    levels = {"buy":{}, "sell":{}}
    for r in rows:
        lvl = levels[r["side"]].setdefault(r["price_i"],{"price":r["price"],"qty":Decimal(0)})
        lvl["qty"] += Decimal(r["remaining"])
    def out(side,reverse):
        return [{"price":v["price"],"quantity":str(v["qty"])}
                for k,v in sorted(levels[side].items(),reverse=reverse)[:30]]
    return {"symbol":symbol.upper(),"bids":out("buy",True),"asks":out("sell",False)}

@app.get("/trades/{symbol}")
def trades(symbol:str):
    with connect() as db:
        rows = db.execute(
            "SELECT * FROM trades WHERE symbol=? ORDER BY id DESC LIMIT 100",
            (symbol.upper(),)
        ).fetchall()
    return [dict(r) for r in rows]

INTERVALS={"1m":60,"3m":180,"5m":300,"15m":900,"30m":1800,"1h":3600,"4h":14400,"1d":86400}

# Miniwykresy list (ostatnie 60 świec 5 min): jedno zapytanie zamiast 32 osobnych /candles na gracza co 30 s,
# liczone raz na SPARK_TTL s dla wszystkich graczy. Tylko czas i zamknięcie – miniwykres rysuje same zamknięcia.
SPARK_TTL = 10.0
SPARK_MAX = 64
_spark_cache: dict[tuple[str, str], tuple[float, list]] = {}
# Gotowa odpowiedź dla całej listy (wszyscy gracze pytają o te same aktywa): bez ponownego składania JSON,
# a po wygaśnięciu liczy ją jedno zapytanie – pozostałe czekają chwilę i dostają wynik (bez lawiny przeliczeń).
_spark_body: dict[tuple[str, str], tuple[float, bytes]] = {}
_spark_lock = threading.Lock()

@app.get("/sparks")
def sparks(symbols: str = Query(default="", max_length=4000)):
    """{symbol: [[czas, zamknięcie], ...]} dla instrumentów z listy (po przecinku, najwyżej 64)."""
    wanted: list[str] = []
    for part in symbols.split(","):
        sym = part.strip().upper()
        if sym and len(sym) <= 24 and sym not in wanted:
            wanted.append(sym)
    if len(wanted) > SPARK_MAX:
        raise HTTPException(400, f"Najwyżej {SPARK_MAX} instrumentów")
    path = str(db_path())
    key = (path, ",".join(wanted))
    hit = _spark_body.get(key)
    if hit is not None and time.monotonic() - hit[0] < SPARK_TTL:
        return Response(hit[1], media_type="application/json")
    with _spark_lock:
        hit = _spark_body.get(key)
        if hit is not None and time.monotonic() - hit[0] < SPARK_TTL:
            return Response(hit[1], media_type="application/json")
        body = json.dumps(_spark_rows(wanted, path), separators=(",", ":")).encode()
        if len(_spark_body) > 500:
            _spark_body.clear()
        _spark_body[key] = (time.monotonic(), body)
    return Response(body, media_type="application/json")

def _spark_rows(wanted: list[str], path: str) -> dict:
    now = time.monotonic()
    out = {}
    for sym in wanted:
        hit = _spark_cache.get((path, sym))
        if hit is not None and now - hit[0] < SPARK_TTL:
            out[sym] = hit[1]
            continue
        rows = candles_store.get(sym, 300, 60)
        if rows is None:                                   # historia świec jeszcze się uzupełnia
            rows = candles(sym, limit=60, interval="5m")
            if isinstance(rows, JSONResponse):
                rows = json.loads(rows.body)
        value = [[c["time"], c["close"]] for c in rows]
        if len(_spark_cache) > 5000:
            _spark_cache.clear()
        _spark_cache[(path, sym)] = (now, value)
        out[sym] = value
    return out

@app.get("/candles/{symbol}")
def candles(symbol:str,limit:int=100,interval:str="1m",since:int|None=None):
    """Świece OHLCV z faktycznych transakcji. interval: 1m, 3m, 5m, 15m, 30m, 1h, 4h, 1d.

    since (unix s, opcjonalnie): tylko świece od przedziału zawierającego tę chwilę – łącznie z bieżącą, jeszcze
    otwartą. Aplikacja pobiera tak tylko zmiany zamiast całej historii; bez since odpowiedź jak dotąd."""
    if interval not in INTERVALS:
        raise HTTPException(400,"interval must be one of 1m, 3m, 5m, 15m, 30m, 1h, 4h, 1d")
    sec=INTERVALS[interval]
    limit = max(1,min(limit,1000))
    if since is not None:
        if since < 0 or since > 2**40:
            raise HTTPException(400,"since: znacznik czasu unix w sekundach")
        since = since // sec * sec
    fast = candles_store.get(symbol.upper(), sec, limit, since)
    if fast is not None:
        return JSONResponse(fast)       # gotowe typy JSON – bez kosztownego jsonable_encoder dla 1000 świec
    # Historia świec jeszcze się uzupełnia (pierwsze uruchomienie po aktualizacji) – stare liczenie z transakcji.
    with connect() as db:
        rows = db.execute(
            "SELECT price,quantity,created_at FROM trades WHERE symbol=? ORDER BY id DESC LIMIT ?",
            (symbol.upper(),min(limit*60*(sec//60),200000))
        ).fetchall()

    result = {}
    for row in reversed(rows):
        ts = calendar.timegm(time.strptime(row["created_at"],"%Y-%m-%d %H:%M:%S"))
        label = time.strftime("%Y-%m-%d %H:%M",time.gmtime(ts//sec*sec))
        p = float(row["price"])
        q = float(row["quantity"])
        if label not in result:
            result[label] = {"time":label,"open":p,"high":p,"low":p,"close":p,"volume":q}
        else:
            c = result[label]
            c["high"] = max(c["high"],p)
            c["low"] = min(c["low"],p)
            c["close"] = p
            c["volume"] += q
    # Po czasie: transakcje z datą wstecz (boty) mają wyższe id niż późniejsze, a świeca minuty bez innych
    # transakcji trafiałaby na koniec listy.
    out = sorted(result.values(), key=lambda c: c["time"])
    if since is not None:
        out = [c for c in out if calendar.timegm(time.strptime(c["time"],"%Y-%m-%d %H:%M")) >= since]
    return out[-limit:]

# Limity WebSocketów (zwykły limiter HTTP ich nie widzi): ile gniazd z jednego adresu i ile łącznie.
# Na proces (VE_WORKERS > 1 dzieli limit między procesy). Aplikacja otwiera 1 gniazdo; 50 = gracze za CGNAT/wi-fi.
WS_PER_IP = max(5, int(os.environ.get("VE_WS_PER_IP", "50")) // leader.workers())
WS_TOTAL = max(50, int(os.environ.get("VE_WS_TOTAL", "2000")) // leader.workers())
_LOOPBACK = {"127.0.0.1", "::1"}


def client_ip(conn) -> str:
    """Adres gracza. Za tunelem Cloudflare (VE_PROXY=cloudflare) wszyscy przychodzą z 127.0.0.1 – wtedy prawdziwy adres
    jest w nagłówku CF-Connecting-IP. Ufamy mu tylko w tym trybie i tylko od lokalnego cloudflared, inaczej da się go podrobić."""
    host = conn.client.host if conn.client else "?"
    if os.environ.get("VE_PROXY", "").strip().lower() == "cloudflare" and host in _LOOPBACK:
        cf = conn.headers.get("cf-connecting-ip", "").strip()
        try:
            return str(ipaddress.ip_address(cf))
        except ValueError:
            pass
    return host


_ws_by_ip: dict[str, int] = {}
_ws_total = 0

def _take_ws_slot(ip: str) -> bool:
    """Limit gniazd z adresu i łącznie – wspólny dla starych gniazd rynku i /ws/v2."""
    global _ws_total
    if _ws_by_ip.get(ip, 0) >= WS_PER_IP or _ws_total >= WS_TOTAL:
        return False
    _ws_by_ip[ip] = _ws_by_ip.get(ip, 0) + 1
    _ws_total += 1
    return True

def _release_ws_slot(ip: str) -> None:
    global _ws_total
    _ws_total -= 1
    _ws_by_ip[ip] = _ws_by_ip.get(ip, 1) - 1
    if _ws_by_ip[ip] <= 0:
        _ws_by_ip.pop(ip, None)

@app.websocket("/ws/v2")
async def ws_v2(ws: WebSocket):
    """Jedno gniazdo gracza z logowaniem i subskrypcjami (protokół w app/ws_hub.py). Musi być zarejestrowane
    przed /ws/{symbol}, inaczej „v2” zostałoby potraktowane jak symbol instrumentu."""
    ip = client_ip(ws)
    if not _take_ws_slot(ip):
        await ws.close(code=1008)
        return
    try:
        await ws_hub.hub.serve(ws, ip, ws_validate)
    finally:
        _release_ws_slot(ip)

async def _serve_socket(ws: WebSocket, key: str):
    ip = client_ip(ws)
    if not _take_ws_slot(ip):
        await ws.close(code=1008)          # policy violation: za dużo połączeń
        return
    try:
        await ws.accept()
    except Exception:
        _release_ws_slot(ip)
        raise
    sockets.setdefault(key,set()).add(ws)
    try:
        await ws.send_json({"type":"connected","symbol":key})
        while True:
            await ws.receive_text()
    except WebSocketDisconnect:
        pass
    except Exception:
        log.debug("WebSocket %s closed with error", key, exc_info=True)
    finally:
        sockets.get(key,set()).discard(ws)
        _release_ws_slot(ip)

@app.websocket("/ws/market")
async def global_market_ws(ws:WebSocket):
    await _serve_socket(ws, "*")

@app.websocket("/ws/{symbol}")
async def market_ws(ws:WebSocket,symbol:str):
    await _serve_socket(ws, symbol.upper()[:24])
