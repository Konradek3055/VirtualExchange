"""Kopia zapasowa bazy SQLite bez zatrzymywania serwera.

Użycie:  python -m app.backup <katalog> [--keep 14]
Serwer robi kopie sam, gdy ustawiono VE_BACKUP_DIR (co VE_BACKUP_HOURS h, domyślnie 6; VE_BACKUP_KEEP kopii,
domyślnie 14 = 3,5 dnia). Przywracanie: python -m app.restore (opis w app/restore.py).

Korzysta z wbudowanego mechanizmu kopii SQLite (spójna kopia także w trakcie zapisów, tryb WAL), zapisuje
plik `virtualexchange-RRRRMMDD-GGMMSS.sqlite3`, sprawdza go (`PRAGMA integrity_check`) i usuwa najstarsze
kopie ponad limit. Kod wyjścia różny od zera, gdy kopia się nie udała – systemd pokaże błąd.
"""
import argparse
import os
import sqlite3
import sys
import time
from pathlib import Path

from .db import db_path

PREFIX = "virtualexchange-"
SUFFIX = ".sqlite3"


def backup(target_dir: str | Path, keep: int = 14) -> Path:
    target = Path(target_dir)
    target.mkdir(parents=True, exist_ok=True)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = target / f"{PREFIX}{stamp}{SUFFIX}"
    n = 1
    while out.exists():                # dwie kopie w tej samej sekundzie nie nadpisują się
        out = target / f"{PREFIX}{stamp}-{n}{SUFFIX}"; n += 1
    tmp = out.with_suffix(".part")
    src = sqlite3.connect(db_path(), timeout=30)
    try:
        dst = sqlite3.connect(tmp)
        try:
            src.backup(dst)
            # Kopia jako jeden samodzielny plik (bez -wal/-shm obok); serwer po przywróceniu sam wraca do WAL.
            dst.execute("PRAGMA journal_mode=DELETE")
            ok = dst.execute("PRAGMA integrity_check").fetchone()[0]
        finally:
            dst.close()
    except Exception:
        tmp.unlink(missing_ok=True)     # np. pełny dysk: nie zostawiamy połówki pliku
        raise
    finally:
        src.close()
    if ok != "ok":
        tmp.unlink(missing_ok=True)
        raise RuntimeError(f"Kopia nie przeszła kontroli spójności: {ok}")
    os.replace(tmp, out)
    try:
        os.chmod(out, 0o600)          # baza zawiera skróty haseł i klucze API
    except OSError:
        pass
    # Od najstarszej (czas zapisu, nie nazwa – kopie z tej samej sekundy mają przyrostek).
    copies = sorted((p for p in target.glob(f"{PREFIX}*{SUFFIX}") if p.is_file()), key=lambda p: (p.stat().st_mtime, p.name))
    for old in copies[:-keep] if keep > 0 else []:
        old.unlink(missing_ok=True)
    return out


# ---------------------------------------------------------------- kopie robione przez sam serwer

FIRST_DELAY = 60.0       # pierwsza kopia po starcie (gdy w katalogu nie ma żadnej) – serwer najpierw wstaje
RETRY_DELAY = 3600.0     # po nieudanej kopii


def schedule() -> tuple[Path, float, int] | None:
    """(katalog, co ile sekund, ile kopii zostawić) z VE_BACKUP_DIR / VE_BACKUP_HOURS / VE_BACKUP_KEEP, albo None."""
    directory = os.environ.get("VE_BACKUP_DIR", "").strip()
    if not directory:
        return None
    hours = float(os.environ.get("VE_BACKUP_HOURS", "6"))
    keep = int(os.environ.get("VE_BACKUP_KEEP", "14"))
    return Path(directory), max(0.05, hours) * 3600, keep


def newest_age(directory: Path, now: float | None = None) -> float | None:
    """Wiek najnowszej kopii w sekundach (None, gdy brak) – po restarcie serwera nie robimy kopii od razu, jeśli
    ostatnia jest świeża, ani nie czekamy pełnego okresu, jeśli jest stara."""
    copies = [p for p in directory.glob(f"{PREFIX}*{SUFFIX}") if p.is_file()] if directory.is_dir() else []
    if not copies:
        return None
    return (now or time.time()) - max(p.stat().st_mtime for p in copies)


async def run_loop() -> None:
    import asyncio
    import logging
    log = logging.getLogger("virtualexchange.backup")
    plan = schedule()
    if plan is None:
        return
    directory, every, keep = plan
    log.warning("Kopie zapasowe: %s, co %.1f h, %d ostatnich", directory, every / 3600, keep)
    while True:
        age = newest_age(directory)
        wait = FIRST_DELAY if age is None else max(0.0, every - age)
        await asyncio.sleep(wait)
        try:
            out = await asyncio.to_thread(backup, directory, keep)
            log.warning("Kopia zapasowa zapisana: %s", out)
        except asyncio.CancelledError:
            raise
        except Exception:
            # Nieudana kopia (pełny dysk, odłączony dysk sieciowy) nie zatrzymuje gry; ponowna próba za godzinę.
            log.exception("Kopia zapasowa nie powiodła się – ponowna próba za godzinę")
            await asyncio.sleep(min(RETRY_DELAY, every))


def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description="Kopia zapasowa bazy VirtualExchange")
    ap.add_argument("directory")
    ap.add_argument("--keep", type=int, default=14, help="ile ostatnich kopii zostawić (domyślnie 14)")
    args = ap.parse_args(argv)
    try:
        out = backup(args.directory, args.keep)
    except Exception as e:  # noqa: BLE001 – komunikat dla operatora, kod wyjścia dla systemd
        print(f"Błąd kopii zapasowej: {e}", file=sys.stderr)
        return 1
    print(f"Kopia zapisana: {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
