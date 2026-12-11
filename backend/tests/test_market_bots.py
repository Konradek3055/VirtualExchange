from decimal import Decimal as D
from app import market_bots
from app.db import init_db, connect
from app.engine import seed


def test_market_bots_seed_and_step(monkeypatch):
    monkeypatch.setenv("VE_MARKET_BOTS_ENABLED", "1")
    init_db()
    seed()
    market_bots.seed_bots_and_history()

    with connect() as db:
        trade_count = db.execute("SELECT COUNT(*) FROM trades WHERE symbol='BTC'").fetchone()[0]
        book_count = db.execute(
            "SELECT COUNT(*) FROM orders WHERE symbol='BTC' AND status IN ('OPEN','PARTIAL')"
        ).fetchone()[0]
        assert trade_count >= 10
        assert book_count >= 4

    touched = market_bots.step_once()
    assert isinstance(touched, list)

    overview = market_bots.bot_overview()
    assert len(overview) == 4
    assert all(item["decision"] in ("KUPUJ", "SPRZEDAJ", "OBSERWUJ") for item in overview)
    assert all(D(str(item["confidence"])) >= 0 for item in overview)


def test_crypto_sentiment_and_bot_portfolios(monkeypatch):
    monkeypatch.setenv("VE_MARKET_BOTS_ENABLED", "1")
    init_db()
    seed()
    market_bots.seed_bots_and_history()
    for _ in range(30):
        market_bots.step_once()
    s = market_bots.crypto_sentiment()
    assert 0.0 <= s["value"] <= 100.0
    assert s["label"]
    bots = market_bots.bot_overview()
    assert len(bots) == 4
    assert any(b["strategy"] == "Wieloryb krypto" for b in bots)
    assert all(b["equity"] > 0 for b in bots)
