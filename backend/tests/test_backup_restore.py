"""Etap 8: kopie robione przez serwer i przywracanie (próba bez ruszania bazy, przywrócenie z odłożeniem
poprzedniej bazy razem z -wal/-shm, odmowa przy uszkodzonej kopii i działającym serwerze)."""
import asyncio
import os
import sqlite3
import time
from pathlib import Path

import pytest

from app import backup, restore, social
from app.db import connect, db_path, init_db


def _accounts():
    with connect() as db:
        return [r[0] for r in db.execute("SELECT username FROM accounts ORDER BY id")]


@pytest.fixture(autouse=True)
def no_server(monkeypatch):
    monkeypatch.setattr(restore, "server_running", lambda port=None: False)


def test_restore_roundtrip_keeps_previous_database(client, tmp_path):
    client.post("/auth/register", json={"username": "Przed", "password": "sekret123"})
    copy = backup.backup(tmp_path / "kopie")
    client.post("/auth/register", json={"username": "PoKopii", "password": "sekret123"})
    assert "PoKopii" in _accounts()
    with connect() as db:                                   # ostatnia zmiana (mogła zostać w -wal)
        db.execute("PRAGMA wal_autocheckpoint=0")
        db.execute("UPDATE accounts SET username='PoWal' WHERE username='PoKopii'")
        db.commit()

    info = restore.restore(copy)
    names = _accounts()
    assert "Przed" in names and "PoKopii" not in names and "PoWal" not in names
    aside = Path(info["previous_saved_in"])
    saved = {p.name for p in aside.iterdir()}
    assert db_path().name in saved                          # poprzednia baza odłożona, nie skasowana
    # Odłożona baza (z plikiem -wal) zawiera zmianę sprzed przywrócenia – operację da się cofnąć.
    con = sqlite3.connect(aside / db_path().name)
    assert con.execute("SELECT COUNT(*) FROM accounts WHERE username='PoWal'").fetchone()[0] == 1
    con.close()


def test_check_does_not_touch_live_database(tmp_path):
    # Bez serwera testowego: jego pętle tła same zmieniają bazę, a tu sprawdzamy, że próba jej nie rusza.
    init_db()
    social.register("Zywy", "sekret123")
    copy = backup.backup(tmp_path / "kopie")
    live = db_path().read_bytes(), _accounts()
    env_before = os.environ.get("VE_DB_PATH")
    info = restore.check(copy)
    assert info["accounts"] >= 1
    assert os.environ.get("VE_DB_PATH") == env_before
    assert (db_path().read_bytes(), _accounts()) == live
    assert restore.main(["--check", str(copy)]) == 0


def test_refuses_broken_or_foreign_files(client, tmp_path):
    bad = tmp_path / "virtualexchange-zly.sqlite3"
    bad.write_bytes(b"to nie jest baza" * 100)
    foreign = tmp_path / "obca.sqlite3"
    con = sqlite3.connect(foreign); con.execute("CREATE TABLE x(a)"); con.commit(); con.close()
    before = _accounts()
    for f in (bad, foreign, tmp_path / "brak.sqlite3"):
        with pytest.raises(restore.RestoreError):
            restore.restore(f)
        assert restore.main([str(f)]) == 1
    assert _accounts() == before
    with pytest.raises(restore.RestoreError):
        restore.restore(db_path())                          # bieżąca baza to nie kopia


def test_refuses_while_server_runs(client, tmp_path, monkeypatch):
    copy = backup.backup(tmp_path / "kopie")
    monkeypatch.setattr(restore, "server_running", lambda port=None: True)
    with pytest.raises(restore.RestoreError, match="Serwer działa"):
        restore.restore(copy)


def test_refuses_when_database_is_open_elsewhere(client, tmp_path):
    copy = backup.backup(tmp_path / "kopie")
    holder = sqlite3.connect(db_path())
    holder.execute("BEGIN")
    holder.execute("SELECT COUNT(*) FROM accounts").fetchone()   # inny proces czyta – blokada współdzielona
    try:
        with pytest.raises(restore.RestoreError, match="używana"):
            restore.restore(copy)
    finally:
        holder.rollback()
        holder.close()


def test_latest_and_schedule(tmp_path, monkeypatch):
    d = tmp_path / "kopie"
    d.mkdir()
    old, new = d / "virtualexchange-1.sqlite3", d / "virtualexchange-2.sqlite3"
    old.write_text("a"); new.write_text("b")
    os.utime(old, (time.time() - 7200, time.time() - 7200))
    assert restore.latest(d) == new
    assert 0 <= backup.newest_age(d) < 60
    assert backup.newest_age(tmp_path / "brak") is None
    monkeypatch.delenv("VE_BACKUP_DIR", raising=False)
    assert backup.schedule() is None
    monkeypatch.setenv("VE_BACKUP_DIR", str(d))
    assert backup.schedule() == (d, 6 * 3600, 14)
    monkeypatch.setenv("VE_BACKUP_HOURS", "0.5"); monkeypatch.setenv("VE_BACKUP_KEEP", "3")
    assert backup.schedule() == (d, 1800, 3)


def test_server_loop_makes_and_rotates_copies(tmp_path, monkeypatch):
    # Bez uruchamiania serwera i bez podmiany asyncio.sleep (to przyspieszało też pętle tła serwera testowego,
    # a ich zadania w wątkach trafiały potem do bazy następnego testu).
    init_db()
    d = tmp_path / "auto"
    monkeypatch.setattr(backup, "schedule", lambda: (d, 0.2, 2))   # co 0,2 s (z env najkrócej co 3 min)
    monkeypatch.setattr(backup, "FIRST_DELAY", 0.0)

    async def run():
        task = asyncio.create_task(backup.run_loop())
        await asyncio.sleep(1.5)
        task.cancel()
        with pytest.raises(asyncio.CancelledError):
            await task
        await asyncio.sleep(0.3)                              # kopia w wątku kończy się po anulowaniu zadania

    asyncio.run(run())
    copies = list(d.glob("virtualexchange-*.sqlite3"))
    assert len(copies) == 2                                   # kilka kopii, zostały 2 najnowsze
    assert all(restore.inspect(c)["accounts"] >= 0 for c in copies)
    assert not list(d.glob("*-wal")) and not list(d.glob("*.part"))
