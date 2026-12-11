"""Mózg botów: zasady wyjścia z pozycji każdej osobowości, limit udziału w portfelu, średnia cena zakupu."""
from decimal import Decimal as D

from app import bot_brain as B, market_bots
from app.db import transaction
from app.engine import set_balance


def test_exit_rules_per_persona():
    # Wartość: kurs 10% powyżej wartości przy zysku → połowa.
    assert B.manage(0, 111, 100, 5, 0.1, 100, 0.0, None)["fraction"] == 0.5
    assert B.manage(0, 105, 100, 5, 0.1, 100, 0.0, None) is None
    # Momentum: stop-loss, realizacja zysku, odwrócenie trendu.
    assert B.manage(1, 91, 100, 5, 0.1, 100, 0.0, None)["reason"] == "stop_loss"
    assert B.manage(1, 116, 100, 5, 0.1, 100, 0.0, None)["reason"] == "take_profit"
    assert B.manage(1, 105, 100, 5, 0.1, 100, -0.02, None)["reason"] == "trend_reversal"
    assert B.manage(1, 105, 100, 5, 0.1, 100, 0.01, None) is None
    # Wieloryb: chciwość na krypto przy zysku.
    assert B.manage(2, 101, 100, 5, 0.1, 100, 0.0, 80)["reason"] == "greed"
    assert B.manage(2, 101, 100, 5, 0.1, 100, 0.0, 50) is None
    # Kwant: szybki zysk i szybkie ucięcie straty.
    assert B.manage(3, 104.5, 100, 5, 0.1, 100, 0.0, None)["reason"] == "take_profit"
    assert B.manage(3, 96.9, 100, 5, 0.1, 100, 0.0, None)["reason"] == "stop_loss"
    # Brak pozycji – nic.
    assert B.manage(3, 50, 100, 0, 0.0, 100, 0.0, None) is None


def test_overweight_and_buy_limit():
    d = B.manage(3, 100, 100, 5, 0.30, 100, 0.0, None)             # limit kwanta 15%, ma 30%
    assert d["reason"] == "overweight" and abs(d["fraction"] - 0.5) < 1e-9
    assert B.manage(3, 100, 100, 5, 0.17, 100, 0.0, None) is None   # w luzie 120% – bez przepychania
    assert B.allow_buy(1, 0.19) and not B.allow_buy(1, 0.20)


def test_average_cost():
    assert B.update_cost(0.0, 0.0, "buy", 2, 10) == 10
    assert B.update_cost(10.0, 2.0, "buy", 2, 20) == 15
    assert B.update_cost(15.0, 4.0, "sell", 1, 30) == 15
    assert B.update_cost(15.0, 3.0, "sell", 3, 30) == 0.0


def test_server_bot_takes_profit_with_reason(client, monkeypatch):
    makers, traders = market_bots._ensure_bot_accounts()
    quant = traders[3]
    market_bots._requote(makers[0], "AAPL")                            # animator rynku: ktoś musi odkupić
    with transaction() as db:
        price = D(db.execute("SELECT last_price FROM assets WHERE symbol='AAPL'").fetchone()["last_price"] or "230")
        set_balance(db, quant, "AAPL", D("20"), D("0"))
        set_balance(db, quant, "USD", D("1000000"), D("0"))
    market_bots._avg_cost[(quant, "AAPL")] = float(price) / 1.10       # kupione 10% taniej → cel kwanta (+4%)
    market_bots._tracked[(quant, "AAPL")] = 20.0
    monkeypatch.setattr(market_bots._rnd, "randrange", lambda n: 3)
    assert market_bots._trader_action(traders, ["AAPL"], forced_symbol="AAPL", always_act=True) == "AAPL"
    assert "Cel osiągnięty" in market_bots._last_decision[quant]
    over = next(b for b in market_bots.bot_overview() if b["name"] == "Marek")
    assert "Cel osiągnięty" in over["last_decision"]


def _open_orders(account_id, symbol="AAPL"):
    from app.db import connect
    with connect() as db:
        return db.execute("SELECT id, order_type, price FROM orders WHERE account_id=? AND symbol=? AND status IN ('OPEN','PARTIAL')",
                          (account_id, symbol)).fetchall()


def test_patient_bot_rests_one_limit_order_and_old_ones_expire(client, monkeypatch):
    makers, traders = market_bots._ensure_bot_accounts()
    value = traders[0]
    with transaction() as db:
        set_balance(db, value, "USD", D("1000000"), D("0"))
        set_balance(db, value, "AAPL", D("0"), D("0"))
    monkeypatch.setattr(market_bots._rnd, "randrange", lambda n: 0)
    monkeypatch.setattr(market_bots, "_signal_for", lambda i, s: dict(value=0.01, short_trend=0.0, long_trend=0.0,
                                                                     value_gap=0.05, book_imbalance=0.0, ref=300.0))
    assert market_bots._trader_action(traders, ["AAPL"], forced_symbol="AAPL") == "AAPL"
    first = _open_orders(value)
    assert len(first) == 1 and first[0]["order_type"] == "limit"
    assert "zlecenie z limitem" in market_bots._last_decision[value]
    market_bots._trader_action(traders, ["AAPL"], forced_symbol="AAPL")
    again = _open_orders(value)
    assert len(again) == 1 and again[0]["id"] != first[0]["id"]          # poprzednie anulowane – jedno na instrument
    from app.db import transaction as tx
    with tx() as db:
        db.execute("UPDATE orders SET created_at=datetime('now','-700 seconds') WHERE id=?", (again[0]["id"],))
    assert market_bots._cancel_bot_orders(value, older_than=market_bots.BOT_ORDER_TTL) == 1
    assert _open_orders(value) == []


def test_reconcile_after_late_limit_fill():
    avg, qty = B.reconcile(100.0, 2.0, 3.0, 130.0)                       # zlecenie dokupiło 1 szt. po cichu
    assert qty == 3.0 and abs(avg - 110.0) < 1e-9
    assert B.reconcile(100.0, 2.0, 1.0, 130.0) == (100.0, 1.0)           # sprzedaż – średnia bez zmian
    assert B.reconcile(100.0, 2.0, 0.0, 130.0) == (0.0, 0.0)
