"""Narzędzia pomiarowe (tools/loadtest) i licznik blokad SQLite działają i niczego nie zmieniają w grze."""
import os
import subprocess
import sys
from pathlib import Path

from app import db as dbmod

ROOT = Path(__file__).resolve().parents[2]


def test_lock_profiling_counts_only_when_enabled(monkeypatch):
    dbmod.init_db()
    dbmod.lock_stats_reset()
    with dbmod.transaction() as db:
        db.execute("SELECT 1")
    assert dbmod.LOCK_STATS["count"] == 0
    monkeypatch.setenv("VE_PROFILE_DB", "1")
    with dbmod.transaction() as db:
        db.execute("SELECT 1")
    try:
        with dbmod.transaction() as db:
            raise RuntimeError("wycofanie")
    except RuntimeError:
        pass
    s = dbmod.lock_stats_reset()
    assert s["count"] == 2 and s["wait_max_ms"] >= 0 and dbmod.LOCK_STATS["count"] == 0


def test_seed_and_bench_run(tmp_path):
    env = {k: v for k, v in os.environ.items() if k != "VE_DB_PATH"}
    db = tmp_path / "loadtest.sqlite3"
    keys = tmp_path / "keys.txt"
    out = subprocess.run([sys.executable, str(ROOT / "tools/loadtest/seed.py"), "--db", str(db), "--trades", "3000",
                          "--days", "0.2", "--players", "2", "--keys", str(keys)], capture_output=True, text=True, env=env, timeout=300)
    assert out.returncode == 0, out.stderr[-2000:]
    assert len(keys.read_text().split()) == 2
    out = subprocess.run([sys.executable, str(ROOT / "tools/loadtest/bench.py"), "--db", str(db), "--keys", str(keys),
                          "--repeat", "2"], capture_output=True, text=True, env=env, timeout=300)
    assert out.returncode == 0, out.stderr[-2000:]
    assert "razem po sygnale" in out.stdout and "| 200 |" in out.stdout
    # Nazwa bez „loadtest” jest odrzucana – narzędzie nie nadpisze bazy gry.
    bad = subprocess.run([sys.executable, str(ROOT / "tools/loadtest/seed.py"), "--db", str(tmp_path / "gra.sqlite3")],
                         capture_output=True, text=True, env=env, timeout=60)
    assert bad.returncode != 0
