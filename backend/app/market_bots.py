"""Live market-maker and algorithmic trader bot engine for the local VirtualExchange server.

All orders go through the real matching engine (`place_order` / `cancel_order`) so orderbooks,
trades, last prices, and candlesticks are 100% real and driven by actual order matching.
"""
from __future__ import annotations

import asyncio
import logging
import os
import random
import secrets
import time
from decimal import Decimal, ROUND_DOWN, ROUND_HALF_UP
from typing import Iterable

from . import bot_brain
from .db import connect, transaction
from .engine import D, get_balance, place_order, cancel_order, set_balance
from .schemas import OrderIn

log = logging.getLogger("virtualexchange.bots")

STARTER_REF_PRICES: dict[str, Decimal] = {
    "BTC": D("65000"),
    "ETH": D("3200"),
    "NVDA": D("140"),
    "AAPL": D("230"),
    "MSFT": D("425"),
    "GOOGL": D("175"),
    "AMZN": D("185"),
    "META": D("520"),
    "TSLA": D("250"),
    "AMD": D("160"),
    "INTC": D("30"),
    "JPM": D("225"),
    "KO": D("63"),
    "DIS": D("105"),
    "NFLX": D("900"),
    "ORCL": D("170"),
    "VXC": D("40"),
    "KRN": D("0.85"),
}

CRYPTO = ("BTC", "ETH", "VXC", "KRN")
CRYPTO_VOL = {"BTC": 0.030, "ETH": 0.038, "VXC": 0.060, "KRN": 0.060}

MAKER_NAMES = ("MM-Alfa", "MM-Beta")
TRADER_PROFILES = (
    ("Kuba", "Inwestor wartościowy", "Porównuje kurs z wartością odniesienia i długim trendem"),
    ("Ola", "Momentum / trend", "Szuka potwierdzenia krótkiego i średniego momentum"),
    ("Wieloryb", "Wieloryb krypto", "Duże zlecenia na skrajnych nastrojach: kupuje strach, sprzedaje chciwość"),
    ("Marek", "Kwant / przepływ zleceń", "Gra na przewagę w księdze i powrót do średniej"),
)

# Ostatnie transakcje botów i bazowa wartość portfela (do wyniku), trzymane w pamięci serwera.
_recent_bot_trades: dict[int, list[dict]] = {}
_base_equity: dict[int, float] = {}
# Średnia cena zakupu pozycji botów (mózg: realizacja zysku / ucięcie straty) i ostatnia decyzja z powodem.
# Po restarcie serwera koszt nieznanej pozycji = bieżący kurs (wynik od zera), więc nic się nie psuje.
_avg_cost: dict[tuple[int, str], float] = {}
_tracked: dict[tuple[int, str], float] = {}          # ilość, przy której bot ostatnio liczył średnią
BOT_ORDER_TTL = 600                                    # s – zlecenia z limitem botów żyją najwyżej 10 minut
_last_expiry = 0.0
_last_decision: dict[int, str] = {}

_rnd = random.Random()


def bots_enabled() -> bool:
    explicit = os.environ.get("VE_MARKET_BOTS_ENABLED")
    if explicit is not None:
        return explicit == "1"
    return "PYTEST_CURRENT_TEST" not in os.environ


def bot_interval_seconds() -> float:
    try:
        val = float(os.environ.get("VE_MARKET_BOTS_INTERVAL", "1.5"))
    except ValueError:
        return 1.5
    return max(0.4, min(val, 30.0))


def _px(value: Decimal) -> Decimal:
    q = D("0.01") if value >= D("1") else D("0.000001")
    return value.quantize(q, rounding=ROUND_HALF_UP)


def _ensure_bot_accounts() -> tuple[list[int], list[int]]:
    makers: list[int] = []
    traders: list[int] = []
    with transaction() as db:
        for name in MAKER_NAMES:
            row = db.execute("SELECT id FROM accounts WHERE username=?", (name,)).fetchone()
            if row is None:
                cur = db.execute(
                    "INSERT INTO accounts(username,api_key) VALUES(?,?)",
                    (name, f"bot-{name.lower()}-{secrets.token_hex(8)}"),
                )
                uid = cur.lastrowid
                set_balance(db, uid, "USD", D("5000000"), D("0"))
            else:
                uid = row["id"]
                av, lk = get_balance(db, uid, "USD")
                if av + lk < D("500000"):
                    set_balance(db, uid, "USD", D("5000000"), lk)
            makers.append(uid)

        for name, _, _ in TRADER_PROFILES:
            row = db.execute("SELECT id FROM accounts WHERE username=?", (name,)).fetchone()
            if row is None:
                cur = db.execute(
                    "INSERT INTO accounts(username,api_key) VALUES(?,?)",
                    (name, f"bot-{name.lower()}-{secrets.token_hex(8)}"),
                )
                uid = cur.lastrowid
                set_balance(db, uid, "USD", D("1000000"), D("0"))
            else:
                uid = row["id"]
                av, lk = get_balance(db, uid, "USD")
                if av + lk < D("100000"):
                    set_balance(db, uid, "USD", D("1000000"), lk)
            traders.append(uid)

        assets = db.execute("SELECT symbol,total_supply FROM assets").fetchall()
        for asset in assets:
            sym = asset["symbol"]
            supply = D(asset["total_supply"] or "0")
            if supply <= 0:
                supply = D("100000") if sym not in ("BTC", "ETH") else (D("1000") if sym == "BTC" else D("10000"))
            maker_target = (supply * D("0.35")).quantize(D("0.0001"), rounding=ROUND_DOWN)
            trader_target = (supply * D("0.04")).quantize(D("0.0001"), rounding=ROUND_DOWN)
            for uid in makers:
                av, lk = get_balance(db, uid, sym)
                if av + lk == 0 and maker_target > 0:
                    set_balance(db, uid, sym, maker_target, D("0"))
            for uid in traders:
                av, lk = get_balance(db, uid, sym)
                if av + lk == 0 and trader_target > 0:
                    set_balance(db, uid, sym, trader_target, D("0"))
    return makers, traders


def _recent_prices(symbol: str, limit: int = 64) -> list[float]:
    with connect() as db:
        rows = db.execute(
            "SELECT price FROM trades WHERE symbol=? ORDER BY id DESC LIMIT ?",
            (symbol, limit),
        ).fetchall()
    return [float(r["price"]) for r in reversed(rows) if float(r["price"]) > 0]


def _orderbook_imbalance(symbol: str) -> float:
    with connect() as db:
        rows = db.execute(
            "SELECT side, remaining FROM orders WHERE symbol=? AND status IN ('OPEN','PARTIAL') AND price_i IS NOT NULL",
            (symbol,),
        ).fetchall()
    bid_qty = sum(float(r["remaining"]) for r in rows if r["side"] == "buy")
    ask_qty = sum(float(r["remaining"]) for r in rows if r["side"] == "sell")
    total = bid_qty + ask_qty
    if total <= 0:
        return 0.0
    return max(-1.0, min(1.0, (bid_qty - ask_qty) / total))


def _has_liquidity(symbol: str) -> bool:
    with connect() as db:
        row = db.execute(
            "SELECT 1 FROM orders WHERE symbol=? AND status IN ('OPEN','PARTIAL') AND price_i IS NOT NULL LIMIT 1",
            (symbol,),
        ).fetchone()
    return row is not None


def _requote(maker_id: int, symbol: str) -> None:
    with connect() as db:
        open_ids = [
            r["id"]
            for r in db.execute(
                "SELECT id FROM orders WHERE account_id=? AND symbol=? AND status IN ('OPEN','PARTIAL')",
                (maker_id, symbol),
            ).fetchall()
        ]
        asset = db.execute("SELECT last_price, total_supply FROM assets WHERE symbol=?", (symbol,)).fetchone()
        if asset is None:
            return
        last_price = D(asset["last_price"] or "0")
        supply = D(asset["total_supply"] or "0")
        if supply <= 0:
            supply = D("100000") if symbol not in ("BTC", "ETH") else (D("1000") if symbol == "BTC" else D("10000"))
        av_sym, _ = get_balance(db, maker_id, symbol)

    for oid in open_ids:
        try:
            cancel_order(maker_id, oid)
        except Exception:
            pass

    ref = STARTER_REF_PRICES.get(symbol, last_price if last_price > 0 else D("10"))
    last = last_price if last_price > 0 else ref
    prices = _recent_prices(symbol, 32)
    momentum = 0.0
    if len(prices) >= 2 and prices[0] > 0:
        momentum = max(-0.08, min(0.08, prices[-1] / prices[0] - 1.0))
    volatility = 0.0
    if len(prices) >= 3:
        diffs = [abs(b / a - 1.0) for a, b in zip(prices, prices[1:]) if a > 0]
        if diffs:
            volatility = sum(diffs) / len(diffs)

    inv_share = float(av_sym / supply) if supply > 0 else 0.0
    inv_skew = max(-0.003, min(0.003, (0.08 - inv_share) * 0.004))
    adjustment = max(0.90, min(1.10, 1.0 + momentum * 0.18 + inv_skew + _rnd.gauss(0.0, 0.00025)))
    fair = max(D("0.000001"), last * D(str(round(adjustment, 6))))
    spread_base = max(0.0010, min(0.012, 0.0012 + volatility * 1.35))
    level_qty = (supply * D("0.0025")).quantize(D("0.0001"), rounding=ROUND_DOWN)
    if level_qty <= 0:
        return

    for i in range(1, 5):
        spread = D(str(round(spread_base * i, 6)))
        bid = _px(fair * (D("1") - spread))
        ask = _px(fair * (D("1") + spread))
        if bid > 0:
            try:
                place_order(maker_id, OrderIn(symbol=symbol, side="buy", order_type="limit", quantity=str(level_qty), price=str(bid)))
            except Exception:
                pass
        if ask > 0:
            try:
                place_order(maker_id, OrderIn(symbol=symbol, side="sell", order_type="limit", quantity=str(level_qty), price=str(ask)))
            except Exception:
                pass


def _reference(symbol: str, last: float, prices: list[float]) -> float:
    """Wartość odniesienia inwestora: połowa ceny startowej, połowa średniej z ostatnich transakcji (dawniej na
    zawsze cena startowa – po latach gry bot uznawał każdy kurs za „za drogi” albo „za tani”)."""
    start = float(STARTER_REF_PRICES.get(symbol, D(str(last))))
    mean = sum(prices) / len(prices) if prices else last
    return 0.5 * start + 0.5 * mean


def _signal_for(profile_idx: int, symbol: str) -> dict:
    with connect() as db:
        row = db.execute("SELECT last_price FROM assets WHERE symbol=?", (symbol,)).fetchone()
    last = float(row["last_price"]) if row and float(row["last_price"]) > 0 else float(STARTER_REF_PRICES.get(symbol, D("10")))
    prices = _recent_prices(symbol, 64)
    ref = _reference(symbol, last, prices)

    def trend(window: int) -> float:
        if len(prices) < 2:
            return 0.0
        start = prices[max(0, len(prices) - window)]
        return max(-0.5, min(0.5, last / start - 1.0)) if start > 0 else 0.0

    short_t = trend(8)
    long_t = trend(32)
    gap = max(-0.5, min(0.5, (ref - last) / ref)) if ref > 0 else 0.0
    imbalance = _orderbook_imbalance(symbol)

    if profile_idx == 0:
        raw = gap * 0.85 - long_t * 0.25 + imbalance * 0.15
    elif profile_idx == 1:
        raw = short_t * 0.95 + long_t * 0.45 + imbalance * 0.10
    elif profile_idx == 2:
        raw = -short_t * 0.90 - gap * 0.20 + imbalance * 0.08
    else:
        raw = gap * 0.35 + long_t * 0.55 + imbalance * 0.55

    val = max(-0.25, min(0.25, raw))
    return {
        "value": val,
        "short_trend": short_t,
        "long_trend": long_t,
        "value_gap": gap,
        "book_imbalance": imbalance,
        "ref": ref,
    }


def crypto_sentiment() -> dict:
    """Indeks nastrojów krypto 0–100: odchylenie ostatniej ceny od średniej z ostatnich ~200 transakcji."""
    import math
    coins = []
    score = 0.0
    for sym in CRYPTO:
        prices = _recent_prices(sym, 200)
        if len(prices) < 10:
            continue
        avg = sum(math.log(p) for p in prices) / len(prices)
        dev = math.log(prices[-1]) - avg
        score += dev / (CRYPTO_VOL[sym] * 0.5)
        coins.append({"symbol": sym, "vs_avg": math.exp(dev) - 1.0})
    value = 50.0 + 50.0 * math.tanh(score / len(coins)) if coins else 50.0
    if value < 20: label = "Skrajny strach"
    elif value < 40: label = "Strach"
    elif value < 60: label = "Neutralnie"
    elif value < 80: label = "Chciwość"
    else: label = "Skrajna chciwość"
    return {"value": value, "label": label, "coins": coins}


def _remember(trader_id: int, symbol: str, side: str, usd: float) -> None:
    rows = _recent_bot_trades.setdefault(trader_id, [])
    rows.insert(0, {"symbol": symbol, "side": side, "usd": usd, "at": int(time.time() * 1000)})
    del rows[6:]


def _equity(trader_id: int) -> tuple[float, float, list[dict]]:
    with connect() as db:
        rows = db.execute(
            "SELECT b.symbol AS symbol, b.available, b.locked, a.last_price FROM balances b "
            "LEFT JOIN assets a ON a.symbol=b.symbol WHERE b.account_id=?", (trader_id,)
        ).fetchall()
    total = 0.0
    cash = 0.0
    holdings = []
    for r in rows:
        qty = float(D(r["available"] or "0") + D(r["locked"] or "0"))
        if r["symbol"] == "USD":
            cash = float(D(r["available"] or "0"))
            total += qty
            continue
        value = qty * float(D(r["last_price"] or "0"))
        total += value
        if value > 0:
            holdings.append({"symbol": r["symbol"], "usd": value})
    holdings.sort(key=lambda h: h["usd"], reverse=True)
    return total, cash, holdings[:3]


def _trader_action(traders: list[int], universe: list[str], forced_symbol: str | None = None, always_act: bool = False) -> str | None:
    if not traders or not universe:
        return None
    profile_idx = _rnd.randrange(len(traders))
    trader_id = traders[profile_idx]

    if forced_symbol is not None:
        symbol = forced_symbol
        sig = _signal_for(profile_idx, symbol)
    elif _rnd.random() < 0.28:
        liquid = [s for s in universe if _has_liquidity(s)]
        if not liquid:
            return None
        symbol = _rnd.choice(liquid)
        sig = _signal_for(profile_idx, symbol)
    else:
        sample = _rnd.sample(universe, min(6, len(universe)))
        ranked = sorted(((s, _signal_for(profile_idx, s)) for s in sample), key=lambda x: abs(x[1]["value"]), reverse=True)
        chosen = next(((s, sg) for s, sg in ranked if _has_liquidity(s)), None)
        if chosen is None:
            return None
        symbol, sig = chosen

    val = sig["value"]
    whale = False
    if symbol in CRYPTO and not always_act:
        mood = crypto_sentiment()["value"]
        if profile_idx == 2:
            # Wieloryb: kupuje skrajny strach, sprzedaje skrajną chciwość, dużymi zleceniami.
            if mood < 28:
                val, whale = 0.02, True
            elif mood > 74:
                val, whale = -0.02, True
        else:
            # Tłum na krypto: FOMO przy chciwości, panika przy strachu.
            val += (mood - 50.0) / 50.0 * 0.002
    if abs(val) < 0.0008:
        if not always_act and _rnd.random() > 0.20:
            return None
        val = 0.0012 if _rnd.random() < 0.5 else -0.0012

    side = "buy" if val >= 0 else "sell"
    with connect() as db:
        asset = db.execute("SELECT last_price FROM assets WHERE symbol=?", (symbol,)).fetchone()
        if asset is None:
            return None
        price = D(asset["last_price"] or "0")
        if price <= 0:
            price = STARTER_REF_PRICES.get(symbol, D("10"))
        usd_av, _ = get_balance(db, trader_id, "USD")
        sym_av, sym_locked = get_balance(db, trader_id, symbol)

    # Mózg: najpierw istniejąca pozycja (zysk, strata, za duży udział), potem limit dokupowania.
    held = float(sym_av + sym_locked)
    equity = _equity(trader_id)[0]
    weight = held * float(price) / equity if equity > 0 else 0.0
    key = (trader_id, symbol)
    # Zlecenia z limitem wykonują się później – uzgadniamy zapamiętaną pozycję z saldem.
    avg, _tracked[key] = bot_brain.reconcile(_avg_cost.get(key, 0.0), _tracked.get(key, 0.0), held, float(price))
    _avg_cost[key] = avg
    mood = crypto_sentiment()["value"] if symbol in CRYPTO else None
    managed = bot_brain.manage(profile_idx, float(price), avg, held, weight, sig.get("ref", 0.0), sig["short_trend"], mood)
    if managed is not None and sym_av > 0:
        qty = (sym_av * D(str(managed["fraction"]))).quantize(D("0.0001"), rounding=ROUND_DOWN)
        if qty > 0:
            return _execute(trader_id, symbol, "sell", qty, price, held, avg, managed["text"])
    if side == "buy" and not bot_brain.allow_buy(profile_idx, weight):
        _last_decision[trader_id] = f"{symbol}: pozycja to już {weight * 100:.0f}% portfela – nie dokupuję"
        return None

    risk = D("0.04") if profile_idx == 3 or whale else D("0.015")
    cap = 80000.0 if whale else (40000.0 if profile_idx == 3 else 12000.0)
    notional_f = max(250.0, min(cap, 300.0 + abs(val) * (300000.0 if whale else 100000.0)))
    notional = D(str(round(notional_f, 2)))

    if side == "buy":
        budget = min(notional, usd_av * risk)
        qty = (budget / price).quantize(D("0.0001"), rounding=ROUND_DOWN)
    else:
        qty = min(
            (notional / price).quantize(D("0.0001"), rounding=ROUND_DOWN),
            (sym_av * risk).quantize(D("0.0001"), rounding=ROUND_DOWN),
        )
    if qty <= 0:
        return None
    why = (f"{'Kupuję' if side == 'buy' else 'Sprzedaję'} {symbol}: sygnał {val * 100:+.2f}% "
           f"(trend {sig['short_trend'] * 100:+.1f}%, wycena {sig['value_gap'] * 100:+.1f}%)")
    limit = None
    if profile_idx in bot_brain.PATIENT and not whale and not always_act:     # rozruch historii potrzebuje obrotu
        # Cierpliwi: zlecenie z limitem tuż przy kursie (głębsza księga, mniejszy wpływ na cenę).
        off = bot_brain.limit_offset(abs(val) / 0.02)
        limit = _px(price * D(str(1 - off if side == "buy" else 1 + off)))
        why = f"{why}; zlecenie z limitem {limit}"
    return _execute(trader_id, symbol, side, qty, price, held, avg, why, limit)


def _execute(trader_id: int, symbol: str, side: str, qty: D, price: D, held: float, avg: float, why: str,
             limit: D | None = None) -> str | None:
    try:
        if limit is not None:
            _cancel_bot_orders(trader_id, symbol)        # najwyżej jedno zlecenie bota na instrument
            res = place_order(trader_id, OrderIn(symbol=symbol, side=side, order_type="limit", quantity=str(qty), price=str(limit)))
        else:
            res = place_order(trader_id, OrderIn(symbol=symbol, side=side, order_type="market", quantity=str(qty)))
        trades = res.get("trades") or []
        key = (trader_id, symbol)
        if trades:
            filled = sum(float(t["quantity"]) for t in trades)
            fill_px = sum(float(t["quantity"]) * float(t["price"]) for t in trades) / filled if filled > 0 else float(price)
            _avg_cost[key] = bot_brain.update_cost(avg, held, side, filled, fill_px)
            _tracked[key] = held + filled if side == "buy" else max(0.0, held - filled)
            _remember(trader_id, symbol, side, filled * fill_px)
        if trades or (limit is not None and res.get("status") in ("OPEN", "PARTIAL")):
            _last_decision[trader_id] = why
            return symbol                                  # zmieniła się księga albo był obrót
    except Exception:
        pass
    return None


def _cancel_bot_orders(trader_id: int, symbol: str | None = None, older_than: int | None = None) -> int:
    """Anuluje otwarte zlecenia bota (na instrumencie albo starsze niż older_than sekund). Zwraca ich liczbę."""
    sql = "SELECT id FROM orders WHERE account_id=? AND status IN ('OPEN','PARTIAL')"
    args: list = [trader_id]
    if symbol is not None:
        sql += " AND symbol=?"; args.append(symbol)
    if older_than is not None:
        sql += " AND created_at < datetime('now', ?)"; args.append(f"-{int(older_than)} seconds")
    with connect() as db:
        ids = [r["id"] for r in db.execute(sql, args).fetchall()]
    n = 0
    for oid in ids:
        try:
            cancel_order(trader_id, oid)
            n += 1
        except Exception:
            pass
    return n


def seed_bots_and_history() -> None:
    makers, traders = _ensure_bot_accounts()
    with connect() as db:
        symbols = [r["symbol"] for r in db.execute("SELECT symbol FROM assets").fetchall()]
        existing_counts = {
            r["symbol"]: r["c"]
            for r in db.execute("SELECT symbol, COUNT(*) AS c FROM trades GROUP BY symbol").fetchall()
        }

    needs_seed = [s for s in symbols if existing_counts.get(s, 0) < 10]
    if not needs_seed:
        # Ensure makers still have open liquidity on startup.
        for s in symbols:
            if not _has_liquidity(s):
                _requote(_rnd.choice(makers), s)
        return

    for s in needs_seed:
        for m in makers:
            _requote(m, s)
        for _ in range(14):
            _trader_action(traders, symbols, forced_symbol=s, always_act=True)
        _requote(makers[0], s)

    # Spread seeded trade timestamps across the past 45 minutes so initial candlesticks are meaningful.
    now = int(time.time())
    with transaction() as db:
        for s in needs_seed:
            rows = db.execute("SELECT id FROM trades WHERE symbol=? ORDER BY id ASC", (s,)).fetchall()
            n = len(rows)
            for idx, r in enumerate(rows):
                offset = max(0, (n - 1 - idx) * 120)
                ts_str = time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(now - offset))
                db.execute("UPDATE trades SET created_at=? WHERE id=?", (ts_str, r["id"]))


def step_once() -> list[str]:
    makers, traders = _ensure_bot_accounts()
    with connect() as db:
        universe = [r["symbol"] for r in db.execute("SELECT symbol FROM assets").fetchall()]
    if not universe:
        return []

    touched: list[str] = []
    global _last_expiry
    if time.monotonic() - _last_expiry > 30:
        # Zlecenia z limitem botów żyją najwyżej BOT_ORDER_TTL – stare nie zalegają w księdze (także po restarcie).
        _last_expiry = time.monotonic()
        for t in traders:
            _cancel_bot_orders(t, older_than=BOT_ORDER_TTL)
    if _rnd.random() < 0.72:
        sym = _rnd.choice(universe)
        _requote(_rnd.choice(makers), sym)
        touched.append(sym)
    for _ in range(_rnd.randint(1, 2)):
        traded = _trader_action(traders, universe)
        if traded and traded not in touched:
            touched.append(traded)
    return touched


def bot_overview() -> list[dict]:
    _, traders = _ensure_bot_accounts()
    with connect() as db:
        universe = [r["symbol"] for r in db.execute("SELECT symbol FROM assets").fetchall()]
    out: list[dict] = []
    for idx, (name, strategy, reason) in enumerate(TRADER_PROFILES):
        best_sym = "BTC"
        best_sig = {"value": 0.0, "short_trend": 0.0, "long_trend": 0.0, "value_gap": 0.0, "book_imbalance": 0.0}
        best_abs = -1.0
        for s in universe[:16]:
            sg = _signal_for(idx, s)
            if abs(sg["value"]) > best_abs:
                best_abs = abs(sg["value"])
                best_sym = s
                best_sig = sg
        val = best_sig["value"]
        if idx == 2:
            val = max(-0.25, min(0.25, (50.0 - crypto_sentiment()["value"]) / 250.0))
            best_sym = "BTC"
        decision = "KUPUJ" if val > 0.001 else ("SPRZEDAJ" if val < -0.001 else "OBSERWUJ")
        trader_id = traders[idx] if idx < len(traders) else None
        equity, cash, top = _equity(trader_id) if trader_id is not None else (0.0, 0.0, [])
        base = _base_equity.setdefault(trader_id, equity) if trader_id is not None else equity
        out.append({
            "name": name,
            "strategy": strategy,
            "symbol": best_sym,
            "decision": decision,
            "signal": val,
            "confidence": min(100.0, max(0.0, abs(val) / 0.02 * 100.0)),
            "short_trend": best_sig["short_trend"],
            "long_trend": best_sig["long_trend"],
            "value_gap": best_sig["value_gap"],
            "book_imbalance": best_sig["book_imbalance"],
            "reason": reason,
            "equity": equity,
            "cash": cash,
            "pnl": equity - base,
            "pnl_pct": (equity / base - 1.0) * 100.0 if base > 0 else 0.0,
            "top": top,
            "recent": _recent_bot_trades.get(trader_id, []) if trader_id is not None else [],
            "last_decision": _last_decision.get(trader_id, "") if trader_id is not None else "",
        })
    return out


async def run_loop(interval: float, on_symbols: callable) -> None:
    while True:
        await asyncio.sleep(interval)
        try:
            from .social import setting
            if setting("bots_paused") == "1":
                continue
            touched = await asyncio.to_thread(step_once)
            if touched:
                await on_symbols(touched)
        except asyncio.CancelledError:
            raise
        except Exception:
            log.exception("Market bot step failed")
