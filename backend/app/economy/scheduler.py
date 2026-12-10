"""Optional background ticker so the economy keeps running while nobody plays.

Enabled only when VE_ECONOMY_ENABLED=1 and VE_ECONOMY_AUTOTICK_SECONDS >= 5. Each tick advances
the world by one simulated hour and runs in its own atomic transaction; a failing tick is rolled
back, logged and retried at the next interval (it never takes the API down).
"""
from __future__ import annotations

import asyncio
import logging
import os
from decimal import Decimal
from typing import Optional

from ..db import transaction
from . import store, world

log = logging.getLogger("virtualexchange.economy")
MIN_INTERVAL = 5.0


def interval_seconds() -> float:
    if os.environ.get("VE_ECONOMY_ENABLED") != "1":
        return 0.0
    try:
        value = float(os.environ.get("VE_ECONOMY_AUTOTICK_SECONDS", "0"))
    except ValueError:
        return 0.0
    return value if value >= MIN_INTERVAL else 0.0


def tick_once(hours: Decimal = Decimal(1)) -> Optional[dict]:
    try:
        with transaction() as db:
            return world.run_persistent_tick(db, None, hours)
    except store.EconomyError as exc:
        log.warning("Economy tick skipped: %s", exc)
    except Exception:  # noqa: BLE001 - the loop must survive; the transaction was rolled back
        log.exception("Economy tick failed and was rolled back")
    return None


def _tick_in_worker() -> float:
    """Wykonywane w osobnym procesie (patrz run_loop). Zwraca czas kroku w ms (cały krok to jedna transakcja)."""
    import time
    t0 = time.perf_counter()
    tick_once()
    return (time.perf_counter() - t0) * 1000


def _record(ms: float) -> None:
    """Czas transakcji z procesu gospodarki do statystyk blokad serwera (VE_PROFILE_DB=1)."""
    from .. import db as dbmod
    if dbmod._profiling() and ms > dbmod.LOCK_STATS["hold_max_ms"]:
        dbmod.LOCK_STATS["hold_max_ms"], dbmod.LOCK_STATS["hold_where"] = ms, "gospodarka (osobny proces)"
    if ms > 2000:
        log.warning("Economy tick took %.0f ms", ms)


def _new_pool():
    import multiprocessing
    from concurrent.futures import ProcessPoolExecutor
    # spawn tak samo na Windowsie i Linuksie: czysty proces z tymi samymi zmiennymi (VE_DB_PATH itd.).
    return ProcessPoolExecutor(max_workers=1, mp_context=multiprocessing.get_context("spawn"))


async def run_loop(seconds: float) -> None:
    """Krok gospodarki to dużo obliczeń w Pythonie wewnątrz JEDNEJ transakcji zapisu. W procesie serwera dzieli
    blokadę GIL z obsługą graczy i przy dużym ruchu trzymał blokadę zapisu bazy nawet 15 s (zlecenia i boty
    czekały). W osobnym procesie liczy się z pełną prędkością; transakcja i jej atomowość bez zmian
    (SQLite pilnuje blokady między procesami). VE_ECONOMY_PROCESS=0: po staremu w wątku serwera."""
    use_process = os.environ.get("VE_ECONOMY_PROCESS", "1") != "0"
    loop = asyncio.get_running_loop()
    pool = _new_pool() if use_process else None
    try:
        while True:
            await asyncio.sleep(seconds)
            if pool is None:
                await asyncio.to_thread(tick_once)
                continue
            try:
                _record(await loop.run_in_executor(pool, _tick_in_worker))
            except asyncio.CancelledError:
                raise
            except Exception:  # noqa: BLE001 – np. proces gospodarki padł: nowy przy następnym kroku
                log.exception("Economy worker failed – restarting it")
                pool.shutdown(wait=False, cancel_futures=True)
                pool = _new_pool()
    finally:
        if pool is not None:
            # Bieżący krok kończy się w całości (albo wycofuje) – czekamy, zanim serwer zamknie bazę.
            await asyncio.shield(asyncio.to_thread(pool.shutdown, True, cancel_futures=True))


def bootstrap_if_requested() -> bool:
    """VE_ECONOMY_AUTO_BOOTSTRAP=1: create the sandbox world once (regions, suppliers, households,
    government) so players can found firms without an admin call. Never touches existing worlds."""
    if os.environ.get("VE_ECONOMY_ENABLED") != "1" or os.environ.get("VE_ECONOMY_AUTO_BOOTSTRAP") != "1":
        return False
    try:
        with transaction() as db:
            world.bootstrap_demo(db)
        log.info("Economy sandbox world created")
        return True
    except store.TickConflict:
        return False   # already exists
    except Exception:  # noqa: BLE001
        log.exception("Economy bootstrap failed and was rolled back")
        return False
