"""Etap 4: jedno gniazdo na gracza (`/ws/v2`) z logowaniem, subskrypcjami i zdarzeniami konta.

Protokół (JSON, jedna wiadomość = jeden obiekt):
  klient → {"type":"auth","key":"<klucz API>"}            – PIERWSZA wiadomość, najpóźniej po AUTH_TIMEOUT s
  serwer → {"type":"hello","v":2}
  klient → {"type":"subscribe","symbols":["AAPL"],"market":true}   (market = paczka zmian całego rynku)
  klient → {"type":"unsubscribe","symbols":["AAPL"],"market":false}
  klient → {"type":"ping"}                                 serwer → {"type":"pong"}
  serwer → {"type":"update","symbol":"AAPL"}               – od razu, tylko dla zasubskrybowanych instrumentów
  serwer → {"type":"market","symbols":[...]}               – najwyżej raz na FLUSH_SECONDS, gdy market=true
  serwer → {"type":"account","reasons":["trade","notification","order"]} – TYLKO do gniazd właściciela konta

Zdarzenia niosą tylko „co się zmieniło”, nie dane – aplikacja pobiera dane zwykłym API z kluczem, więc gniazdo
nie omija żadnej kontroli uprawnień. Zdarzenia konta pochodzą z obserwacji tabel trades i notifications
(tylko odczyt, po id), więc obejmują zlecenia graczy, boty, kopanie, gospodarkę – bez zmian w ścieżce pieniędzy.

Bezpieczeństwo:
  - przed zalogowaniem: limit gniazd na adres (PENDING_PER_IP) i łącznie (PENDING_TOTAL), limit czasu AUTH_TIMEOUT,
  - po zalogowaniu: limit gniazd na konto (PER_ACCOUNT), limit wiadomości od klienta, limit subskrypcji,
  - każde gniazdo ma własną kolejkę wysyłki: wolny telefon nie spowalnia zleceń ani innych graczy
    (przepełnienie kolejki = zamknięcie tego gniazda),
  - ban, zmiana klucza/hasła, reset hasła, usunięcie konta, przerwa techniczna: [request_recheck] sprawdza klucze
    od razu i zamyka gniazda, które straciły dostęp; dodatkowo pełne sprawdzenie co RECHECK_SECONDS
    (zmiany zrobione z konsoli `manage.py`, wygaśnięcie kodu resetu).
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import time
from typing import Callable

from .db import connect

log = logging.getLogger("virtualexchange.ws")

AUTH_TIMEOUT = 5.0
# Niezalogowane gniazda żyją najwyżej AUTH_TIMEOUT; limit na adres chroni przed trzymaniem ich masowo, a musi
# przepuścić naraz wielu graczy zza jednego adresu (CGNAT) łączących się ponownie po restarcie serwera.
def _per_worker(value: int, floor: int) -> int:
    from .leader import workers
    return max(floor, value // workers())


PENDING_PER_IP = _per_worker(int(os.environ.get("VE_WS_PENDING_PER_IP", "20")), 3)
PENDING_TOTAL = _per_worker(int(os.environ.get("VE_WS_PENDING_TOTAL", "200")), 20)
PER_ACCOUNT = 5
MAX_SUBSCRIPTIONS = 20
MAX_MESSAGE = 4096
MSG_RATE, MSG_BURST = 5.0, 20          # wiadomości od klienta na sekundę / zapas
QUEUE_MAX = 64
SEND_TIMEOUT = 5.0
FLUSH_SECONDS = 1.0
POLL_SECONDS = 2.0                     # obserwacja kont także bez zmian rynku (powiadomienia z kopania, gospodarki)
RECHECK_SECONDS = 30.0

# Kody zamknięcia (4000–4999 = własne aplikacji).
CLOSE_UNAUTHORIZED = 4401
CLOSE_FORBIDDEN = 4403
CLOSE_TIMEOUT = 4408
CLOSE_TOO_MANY = 4429
CLOSE_BAD_MESSAGE = 4400
CLOSE_MAINTENANCE = 4503
CLOSE_SLOW = 1013


class Conn:
    __slots__ = ("ws", "ip", "key", "account", "subs", "market", "queue", "closed", "tokens", "last")

    def __init__(self, ws, ip: str):
        self.ws, self.ip = ws, ip
        self.key: str | None = None
        self.account: int | None = None
        self.subs: set[str] = set()
        self.market = False
        self.queue: asyncio.Queue = asyncio.Queue(maxsize=QUEUE_MAX)
        self.closed: int | None = None          # kod zamknięcia, gdy serwer postanowił zamknąć
        self.tokens, self.last = float(MSG_BURST), time.monotonic()

    def push(self, payload: dict) -> None:
        if self.closed is not None:
            return
        try:
            self.queue.put_nowait(payload)
        except asyncio.QueueFull:
            self.close(CLOSE_SLOW)              # telefon nie odbiera – nie trzymamy dla niego rosnącej kolejki

    def close(self, code: int) -> None:
        if self.closed is None:
            self.closed = code
            try:
                self.queue.put_nowait(None)     # budzi wątek wysyłki, który zamknie gniazdo
            except asyncio.QueueFull:
                pass

    def allow_message(self) -> bool:
        now = time.monotonic()
        self.tokens = min(MSG_BURST, self.tokens + (now - self.last) * MSG_RATE)
        self.last = now
        if self.tokens < 1:
            return False
        self.tokens -= 1
        return True


class Hub:
    def __init__(self):
        self.reset()

    def reset(self) -> None:
        self.conns: set[Conn] = set()
        self.by_account: dict[int, set[Conn]] = {}
        self.pending_by_ip: dict[str, int] = {}
        self.pending_total = 0
        self.market_changed: set[str] = set()
        self.account_reasons: dict[int, set[str]] = {}
        self.loop: asyncio.AbstractEventLoop | None = None
        self.wake_event: asyncio.Event | None = None
        self.recheck_event: asyncio.Event | None = None
        self.trade_mark: int | None = None
        self.notif_mark: int | None = None
        self.cross_process = False
        self.legacy_notify = None
        self.access_version = ""

    # ------------------------------------------------------------------ publikowanie (pętla zdarzeń)

    def publish(self, symbol: str) -> None:
        """Zmiana na instrumencie: od razu do subskrybentów, do paczki rynku, budzi obserwację kont."""
        symbol = symbol.upper()
        payload = {"type": "update", "symbol": symbol}
        for c in self.conns:
            if symbol in c.subs:
                c.push(payload)
        self.market_changed.add(symbol)
        self.wake()

    def account_event(self, account_id: int, reason: str) -> None:
        if account_id in self.by_account:
            self.account_reasons.setdefault(account_id, set()).add(reason)
            self.wake()

    def wake(self) -> None:
        if self.wake_event is not None:
            self.wake_event.set()

    def request_recheck(self) -> None:
        """Wywoływane także z wątków (synchroniczne trasy FastAPI) – przekazuje sygnał do pętli zdarzeń."""
        loop, ev, wake = self.loop, self.recheck_event, self.wake_event
        if loop is None or ev is None or wake is None:
            return
        try:
            loop.call_soon_threadsafe(lambda: (ev.set(), wake.set()))
        except RuntimeError:
            pass                                 # pętla już zamknięta

    # ------------------------------------------------------------------ obsługa gniazda

    async def serve(self, ws, ip: str, validate: Callable[[str], tuple[int | None, int]]) -> None:
        if self.pending_by_ip.get(ip, 0) >= PENDING_PER_IP or self.pending_total >= PENDING_TOTAL:
            await ws.close(code=1008)
            return
        self.pending_by_ip[ip] = self.pending_by_ip.get(ip, 0) + 1
        self.pending_total += 1
        conn = Conn(ws, ip)
        account, code = None, 1000
        try:
            await ws.accept()
            account, code = await self._authenticate(conn, validate)
        finally:
            self.pending_total -= 1
            self.pending_by_ip[ip] -= 1
            if self.pending_by_ip[ip] <= 0:
                self.pending_by_ip.pop(ip, None)
        if account is None:
            await _safe_close(ws, code)
            return
        if len(self.by_account.get(account, ())) >= PER_ACCOUNT:
            await _safe_close(ws, CLOSE_TOO_MANY)
            return
        conn.account = account
        self.conns.add(conn)
        self.by_account.setdefault(account, set()).add(conn)
        writer = asyncio.create_task(self._writer(conn))
        conn.push({"type": "hello", "v": 2})
        try:
            await self._reader(conn)
        finally:
            self.conns.discard(conn)
            mine = self.by_account.get(account)
            if mine is not None:
                mine.discard(conn)
                if not mine:
                    self.by_account.pop(account, None)
                    self.account_reasons.pop(account, None)
            conn.close(conn.closed or 1000)
            try:
                await asyncio.wait_for(writer, SEND_TIMEOUT + 1)
            except Exception:
                writer.cancel()

    async def _authenticate(self, conn: Conn, validate) -> tuple[int | None, int]:
        try:
            text = await asyncio.wait_for(conn.ws.receive_text(), AUTH_TIMEOUT)
        except asyncio.TimeoutError:
            return None, CLOSE_TIMEOUT
        except Exception:
            return None, 1000                    # klient się rozłączył albo przysłał dane binarne
        msg = _parse(text)
        key = msg.get("key") if msg and msg.get("type") == "auth" else None
        if not isinstance(key, str) or not key or len(key) > 128:
            return None, CLOSE_UNAUTHORIZED
        account, code = await asyncio.to_thread(validate, key)
        if account is not None:
            conn.key = key
        return account, code

    async def _reader(self, conn: Conn) -> None:
        while conn.closed is None:
            try:
                text = await conn.ws.receive_text()
            except Exception:
                return                           # rozłączenie (albo zamknięcie przez wątek wysyłki)
            if not conn.allow_message():
                conn.close(CLOSE_TOO_MANY)
                return
            msg = _parse(text)
            if msg is None:
                conn.close(CLOSE_BAD_MESSAGE)
                return
            kind = msg.get("type")
            if kind in ("subscribe", "unsubscribe"):
                symbols = msg.get("symbols", [])
                if not isinstance(symbols, list) or not all(isinstance(s, str) and 0 < len(s) <= 24 for s in symbols):
                    conn.close(CLOSE_BAD_MESSAGE)
                    return
                wanted = {s.upper() for s in symbols}
                if kind == "subscribe":
                    if len(conn.subs | wanted) > MAX_SUBSCRIPTIONS:
                        conn.close(CLOSE_TOO_MANY)
                        return
                    conn.subs |= wanted
                else:
                    conn.subs -= wanted
                if isinstance(msg.get("market"), bool):
                    conn.market = msg["market"]
            elif kind == "ping":
                conn.push({"type": "pong"})
            else:
                conn.close(CLOSE_BAD_MESSAGE)
                return

    async def _writer(self, conn: Conn) -> None:
        ws = conn.ws
        try:
            while True:
                payload = await conn.queue.get()
                if payload is None or conn.closed is not None:
                    break
                await asyncio.wait_for(ws.send_text(json.dumps(payload, separators=(",", ":"))), SEND_TIMEOUT)
        except Exception:
            conn.closed = conn.closed or CLOSE_SLOW
        await _safe_close(ws, conn.closed or 1000)

    # ------------------------------------------------------------------ pętla w tle

    async def run(self, validate_many: Callable[[list[str]], dict[str, tuple[int | None, int]]],
                  cross_process: bool = False, legacy_notify=None) -> None:
        """cross_process (VE_WORKERS > 1): transakcje z innych procesów serwera też wysyłają aktualizacje rynku
        (wykrywane z tabeli trades), a zmiana dostępu (ban, klucz) w innym procesie – sprawdzenie gniazd."""
        self.reset()
        self.cross_process, self.legacy_notify = cross_process, legacy_notify
        self.access_version = await asyncio.to_thread(access_version)
        self.loop = asyncio.get_running_loop()
        self.wake_event, self.recheck_event = asyncio.Event(), asyncio.Event()
        self.trade_mark, self.notif_mark = await asyncio.to_thread(_marks)
        try:
            await self._loop(validate_many)
        finally:
            self.loop = self.wake_event = self.recheck_event = None   # po zamknięciu serwera nikt nie budzi starej pętli

    async def _loop(self, validate_many) -> None:
        next_recheck = time.monotonic() + RECHECK_SECONDS
        while True:
            try:
                # Czekamy na zmianę (albo pełne sprawdzenie kluczy); pierwsza zmiana po ciszy idzie od razu,
                # kolejne zbierają się w paczkę – najwyżej jedno przejście na FLUSH_SECONDS.
                try:
                    await asyncio.wait_for(self.wake_event.wait(),
                                           max(0.05, min(POLL_SECONDS, next_recheck - time.monotonic())))
                except asyncio.TimeoutError:
                    pass
                self.wake_event.clear()
                if self.cross_process:
                    v = await asyncio.to_thread(access_version)
                    if v != self.access_version:
                        self.access_version = v
                        self.recheck_event.set()
                if self.recheck_event.is_set() or time.monotonic() >= next_recheck:
                    self.recheck_event.clear()
                    next_recheck = time.monotonic() + RECHECK_SECONDS
                    await self._recheck(validate_many)
                await self._collect_account_events()
                self._flush()
                await asyncio.sleep(FLUSH_SECONDS)
            except asyncio.CancelledError:
                raise
            except Exception:
                log.exception("Pętla gniazd v2: błąd, kontynuuję")
                await asyncio.sleep(1)

    async def _collect_account_events(self) -> None:
        if not self.by_account and not self.cross_process:
            self.trade_mark, self.notif_mark = await asyncio.to_thread(_marks)
            return
        trades, notes, self.trade_mark, self.notif_mark = await asyncio.to_thread(
            _changes, self.trade_mark or 0, self.notif_mark or 0)
        if self.cross_process and trades:
            # Instrumenty z transakcjami (także z innych procesów): aktualizacje dla subskrybentów i paczka rynku.
            symbols = sorted({sym for _, _, sym in trades})
            for sym in symbols:
                payload = {"type": "update", "symbol": sym}
                for c in self.conns:
                    if sym in c.subs:
                        c.push(payload)
            self.market_changed.update(symbols)
            if self.legacy_notify is not None:
                await self.legacy_notify(symbols)
        for buyer, seller, _ in trades:
            for acc in (buyer, seller):
                if acc in self.by_account:
                    self.account_reasons.setdefault(acc, set()).add("trade")
        for acc in notes:
            targets = self.by_account.keys() if acc is None else ([acc] if acc in self.by_account else [])
            for t in list(targets):
                self.account_reasons.setdefault(t, set()).add("notification")

    def _flush(self) -> None:
        if self.market_changed:
            symbols = sorted(self.market_changed)[:500]
            self.market_changed.clear()
            payload = {"type": "market", "symbols": symbols}
            for c in self.conns:
                if c.market:
                    c.push(payload)
        if self.account_reasons:
            pending, self.account_reasons = self.account_reasons, {}
            for acc, reasons in pending.items():
                payload = {"type": "account", "reasons": sorted(reasons)}
                for c in self.by_account.get(acc, ()):
                    c.push(payload)

    async def _recheck(self, validate_many) -> None:
        conns = [c for c in self.conns if c.closed is None and c.key]
        if not conns:
            return
        results = await asyncio.to_thread(validate_many, sorted({c.key for c in conns}))
        for c in conns:
            account, code = results.get(c.key, (None, CLOSE_UNAUTHORIZED))
            if account != c.account:
                c.close(code if account is None else CLOSE_UNAUTHORIZED)


def _parse(text: str) -> dict | None:
    if not isinstance(text, str) or len(text) > MAX_MESSAGE:
        return None
    try:
        msg = json.loads(text)
    except ValueError:
        return None
    return msg if isinstance(msg, dict) else None


async def _safe_close(ws, code: int) -> None:
    try:
        await asyncio.wait_for(ws.close(code=code), 1.0)
    except Exception:
        pass


def _marks() -> tuple[int, int]:
    with connect() as db:
        t = db.execute("SELECT COALESCE(MAX(id),0) FROM trades").fetchone()[0]
        n = db.execute("SELECT COALESCE(MAX(id),0) FROM notifications").fetchone()[0]
    return t, n


def _changes(trade_mark: int, notif_mark: int):
    """Nowe transakcje (kupujący, sprzedający) i powiadomienia (konto albo None = wszyscy) od ostatnich id."""
    with connect() as db:
        trades = db.execute("SELECT id,buyer_id,seller_id,symbol FROM trades WHERE id>? ORDER BY id LIMIT 20000",
                            (trade_mark,)).fetchall()
        notes = db.execute("SELECT id,account_id FROM notifications WHERE id>? ORDER BY id LIMIT 5000",
                           (notif_mark,)).fetchall()
    if trades:
        trade_mark = trades[-1][0]
    if notes:
        notif_mark = notes[-1][0]
    return [(r[1], r[2], r[3]) for r in trades], [r[1] for r in notes], trade_mark, notif_mark


hub = Hub()


def access_version() -> str:
    with connect() as db:
        row = db.execute("SELECT value FROM server_settings WHERE key='access_version'").fetchone()
    return row["value"] if row else ""


def bump_access_version() -> None:
    """Zmiana dostępu (ban, klucz, hasło, usunięcie konta, ustawienia) – sygnał dla pozostałych procesów serwera."""
    import secrets
    from .db import transaction
    with transaction() as db:
        db.execute("INSERT INTO server_settings(key,value) VALUES('access_version',?) "
                   "ON CONFLICT(key) DO UPDATE SET value=excluded.value", (secrets.token_hex(8),))
