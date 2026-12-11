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
    monkeypatch.setattr(market_bots._rnd, "randrange", lambda n: 3)
    assert market_bots._trader_action(traders, ["AAPL"], forced_symbol="AAPL", always_act=True) == "AAPL"
    assert "Cel osiągnięty" in market_bots._last_decision[quant]
    over = next(b for b in market_bots.bot_overview() if b["name"] == "Marek")
    assert "Cel osiągnięty" in over["last_decision"]
