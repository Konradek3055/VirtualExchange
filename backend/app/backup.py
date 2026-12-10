"""Kopia zapasowa bazy SQLite bez zatrzymywania serwera.

Użycie:  python -m app.backup <katalog> [--keep 14]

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
