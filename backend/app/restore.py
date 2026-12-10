"""Przywracanie bazy z kopii zapasowej (Windows i Linux, bez dodatkowych narzędzi).

  python -m app.restore --check <plik>        próba: kopia w katalogu tymczasowym, kontrola spójności, uruchomienie
                                              migracji jak przy starcie serwera – obecna baza NIE jest ruszana
  python -m app.restore <plik>                przywrócenie (serwer musi być zatrzymany)
  python -m app.restore --latest <katalog>    przywrócenie najnowszej kopii z katalogu (np. %VE_BACKUP_DIR%)

Przy przywróceniu obecna baza razem z plikami -wal i -shm (mogą zawierać zatwierdzone, jeszcze nieprzepisane
zmiany) jest PRZENOSZONA do katalogu `przed-przywroceniem` obok bazy – operację da się cofnąć, przywracając
stamtąd. Nowa baza trafia na miejsce dopiero po kontroli spójności (zapis do pliku tymczasowego i podmiana).
"""
from __future__ import annotations

import argparse
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

from .backup import PREFIX, SUFFIX
from .db import db_path

REQUIRED_TABLES = ("accounts", "balances", "orders", "trades")
ASIDE_DIR = "przed-przywroceniem"


class RestoreError(Exception):
    pass


def inspect(path: str | Path) -> dict:
    """Kontrola pliku kopii (tylko odczyt): spójność, wymagane tabele, podstawowe liczby."""
    p = Path(path)
    if not p.is_file():
        raise RestoreError(f"Nie ma pliku: {p}")
    try:
        # immutable: bez tworzenia -wal/-shm obok kopii (kopia się nie zmienia; bieżącej bazy tak nie otwieramy).
        con = sqlite3.connect(f"{p.resolve().as_uri()}?mode=ro&immutable=1", uri=True, timeout=5)
    except sqlite3.Error as e:
        raise RestoreError(f"Nie da się otworzyć {p.name}: {e}") from e
    try:
        ok = con.execute("PRAGMA integrity_check").fetchone()[0]
        if ok != "ok":
            raise RestoreError(f"Kopia {p.name} jest uszkodzona: {ok}")
        tables = {r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        missing = [t for t in REQUIRED_TABLES if t not in tables]
        if missing:
            raise RestoreError(f"{p.name} nie wygląda na bazę VirtualExchange (brak tabel: {', '.join(missing)})")
        last = con.execute("SELECT MAX(created_at) FROM trades").fetchone()[0]
        return {
            "accounts": con.execute("SELECT COUNT(*) FROM accounts").fetchone()[0],
            "trades": con.execute("SELECT COUNT(*) FROM trades").fetchone()[0],
            "last_trade": str(last) if last is not None else "brak",
            "size_mb": round(p.stat().st_size / 2**20, 1),
        }
    except sqlite3.DatabaseError as e:
        raise RestoreError(f"{p.name} nie jest poprawną bazą SQLite: {e}") from e
    finally:
        con.close()


def latest(directory: str | Path) -> Path:
    copies = [p for p in Path(directory).glob(f"{PREFIX}*{SUFFIX}") if p.is_file()]
    if not copies:
        raise RestoreError(f"Brak kopii w {directory}")
    return max(copies, key=lambda p: (p.stat().st_mtime, p.name))


def server_running(port: int | None = None) -> bool:
    port = port or int(os.environ.get("VE_PORT", "8000"))
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=2) as r:
            return r.status == 200
    except Exception:
        return False


def _assert_not_in_use(db: Path) -> None:
    """Druga ochrona obok /health: wyłączna blokada bazy (zawodzi, gdy inny proces ma ją otwartą)."""
    if not db.exists():
        return
    con = sqlite3.connect(db, timeout=0.5, isolation_level=None)
    try:
        con.execute("PRAGMA locking_mode=EXCLUSIVE")
        con.execute("BEGIN EXCLUSIVE")
        con.execute("ROLLBACK")
    except sqlite3.OperationalError as e:
        raise RestoreError("Baza jest używana przez inny proces – zatrzymaj serwer (Ctrl+C w jego oknie)") from e
    finally:
        con.close()


def check(path: str | Path) -> dict:
    """Próba przywrócenia na kopii w katalogu tymczasowym – z migracjami jak przy starcie serwera."""
    info = inspect(path)
    with tempfile.TemporaryDirectory(prefix="ve-restore-check-") as tmp:
        trial = Path(tmp) / "virtualexchange.sqlite3"
        shutil.copy2(path, trial)
        # Migracje w osobnym procesie wskazanym na kopię próbną – bieżący proces (i jego VE_DB_PATH) bez zmian.
        env = dict(os.environ, VE_DB_PATH=str(trial))
        r = subprocess.run([sys.executable, "-c", "from app.db import init_db; init_db()"], env=env,
                           cwd=Path(__file__).resolve().parent.parent, capture_output=True, text=True, timeout=600)
        if r.returncode != 0:
            raise RestoreError("Serwer nie uruchomiłby się na tej kopii (błąd migracji): "
                               + (r.stderr.strip().splitlines() or ["?"])[-1])
        info_after = inspect(trial)
    if info_after["accounts"] != info["accounts"] or info_after["trades"] != info["trades"]:
        raise RestoreError("Po migracjach zmieniła się liczba kont lub transakcji – nie przywracaj tej kopii")
    return info


def restore(path: str | Path, *, port: int | None = None) -> dict:
    src = Path(path).resolve()
    info = inspect(src)
    db = db_path().resolve()
    if src == db:
        raise RestoreError("To jest bieżąca baza – wskaż plik kopii")
    if server_running(port):
        raise RestoreError("Serwer działa – zatrzymaj go (Ctrl+C w oknie serwera) i uruchom przywracanie ponownie")
    _assert_not_in_use(db)
    db.parent.mkdir(parents=True, exist_ok=True)
    tmp = db.with_name(db.name + ".restoring")
    shutil.copy2(src, tmp)
    try:
        inspect(tmp)                                      # kopia przeniesiona w całości (np. pełny dysk)
    except RestoreError:
        tmp.unlink(missing_ok=True)
        raise
    aside = None
    if db.exists():
        aside = db.parent / ASIDE_DIR / time.strftime("%Y%m%d-%H%M%S")
        aside.mkdir(parents=True, exist_ok=True)
        for suffix in ("", "-wal", "-shm"):
            f = db.with_name(db.name + suffix)
            if f.exists():
                os.replace(f, aside / f.name)              # na Windowsie zawiedzie, gdy plik jest otwarty
    os.replace(tmp, db)
    try:
        os.chmod(db, 0o600)
    except OSError:
        pass
    info["restored_to"] = str(db)
    info["previous_saved_in"] = str(aside) if aside else None
    return info


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description="Przywracanie bazy VirtualExchange z kopii zapasowej")
    ap.add_argument("file", nargs="?", help="plik kopii virtualexchange-*.sqlite3")
    ap.add_argument("--latest", metavar="KATALOG", help="użyj najnowszej kopii z katalogu")
    ap.add_argument("--check", action="store_true", help="tylko próba – nie zmienia bazy serwera")
    args = ap.parse_args(argv)
    try:
        if bool(args.file) == bool(args.latest):
            raise RestoreError("Podaj plik kopii albo --latest <katalog>")
        src = latest(args.latest) if args.latest else Path(args.file)
        if args.check:
            info = check(src)
            print(f"Próba udana: {src}")
        else:
            info = restore(src)
            print(f"Przywrócono: {src}")
            print(f"  baza: {info['restored_to']}")
            if info["previous_saved_in"]:
                print(f"  poprzednia baza: {info['previous_saved_in']}")
        print(f"  konta: {info['accounts']}, transakcje: {info['trades']}, ostatnia transakcja: {info['last_trade']}, "
              f"rozmiar: {info['size_mb']} MB")
        return 0
    except RestoreError as e:
        print(f"Nie przywrócono: {e}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
