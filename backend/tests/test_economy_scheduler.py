from decimal import Decimal as D

import pytest

from app.db import connect, transaction
from app.economy import scheduler, store, world


def test_interval_requires_flag_and_sane_value(monkeypatch):
    monkeypatch.delenv("VE_ECONOMY_ENABLED", raising=False)
    monkeypatch.setenv("VE_ECONOMY_AUTOTICK_SECONDS", "30")
    assert scheduler.interval_seconds() == 0.0
    monkeypatch.setenv("VE_ECONOMY_ENABLED", "1")
    assert scheduler.interval_seconds() == 30.0
    for bad in ("1", "0", "abc", "-5", ""):
        monkeypatch.setenv("VE_ECONOMY_AUTOTICK_SECONDS", bad)
        assert scheduler.interval_seconds() == 0.0


def test_tick_once_advances_world_and_keeps_supply(client):
    with transaction() as db:
        world.bootstrap_demo(db)
    for _ in range(3):
        assert scheduler.tick_once()["tick"] > 0
    with connect() as db:
        assert store.status(db)["last_tick"] == 3
        store.load_ledger(db).assert_money_supply(D("50000"))


def test_failed_tick_is_swallowed_and_rolled_back(client, monkeypatch):
    with transaction() as db:
        world.bootstrap_demo(db)
    scheduler.tick_once()
    monkeypatch.setattr(world, "run_production_tick", lambda *a, **k: (_ for _ in ()).throw(RuntimeError("boom")))
    assert scheduler.tick_once() is None
    with connect() as db:
        assert store.status(db)["last_tick"] == 1


def test_auto_bootstrap_is_opt_in_and_idempotent(client, monkeypatch):
    monkeypatch.setenv("VE_ECONOMY_ENABLED", "1")
    assert scheduler.bootstrap_if_requested() is False            # flag not set
    monkeypatch.setenv("VE_ECONOMY_AUTO_BOOTSTRAP", "1")
    assert scheduler.bootstrap_if_requested() is True
    assert scheduler.bootstrap_if_requested() is False            # second boot keeps the world
    with connect() as db:
        assert store.status(db)["firms"] == 1
        store.load_ledger(db).assert_money_supply(D("50000"))


def test_tick_runs_in_separate_process_and_keeps_supply(client, monkeypatch):
    """Krok gospodarki w osobnym procesie (bez dzielenia GIL z obsługą graczy) – ten sam wynik co w wątku."""
    import asyncio
    with transaction() as db:
        world.bootstrap_demo(db)
    monkeypatch.delenv("VE_ECONOMY_PROCESS", raising=False)

    async def run():
        task = asyncio.create_task(scheduler.run_loop(0.05))
        for _ in range(300):                       # start procesu (spawn) trwa chwilę
            await asyncio.sleep(0.1)
            with connect() as db:
                if store.status(db)["last_tick"] >= 2:
                    break
        task.cancel()
        try:
            await task
        except asyncio.CancelledError:
            pass

    asyncio.run(run())
    with connect() as db:
        assert store.status(db)["last_tick"] >= 2
        store.load_ledger(db).assert_money_supply(D("50000"))
