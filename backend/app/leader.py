"""Kilka procesów serwera (VE_WORKERS > 1): jeden „lider” prowadzi prace w tle, pozostałe tylko obsługują graczy.

Poprawność pieniędzy i zleceń pilnują transakcje SQLite (także między procesami), więc procesy mogą obsługiwać
zapytania równolegle – Python w każdym procesie liczy na osobnym rdzeniu. Prace w tle (boty, gospodarka,
kopalnia, uzupełnianie świec, kopie zapasowe) muszą działać dokładnie raz: robi je proces, który trzyma blokadę
pliku `<baza>.leader`. Gdy lider padnie, system zwalnia blokadę i przejmuje ją inny proces.
Start (schemat bazy, migracje) idzie po kolei pod blokadą `<baza>.init`.
"""
from __future__ import annotations

import os
import sys
import time
from contextlib import contextmanager
from pathlib import Path

from .db import db_path


def workers() -> int:
    try:
        return max(1, min(64, int(os.environ.get("VE_WORKERS", "1"))))
    except ValueError:
        return 1


class FileLock:
    """Wyłączna blokada pliku między procesami (Windows: msvcrt, Linux: flock). Zwalnia ją też śmierć procesu."""

    def __init__(self, path: Path):
        self.path = Path(path)
        self._fh = None

    @property
    def held(self) -> bool:
        return self._fh is not None

    def acquire(self, blocking: bool = False, timeout: float = 120.0) -> bool:
        if self._fh is not None:
            return True
        self.path.parent.mkdir(parents=True, exist_ok=True)
        deadline = time.monotonic() + timeout
        while True:
            fh = open(self.path, "a+b")
            try:
                if sys.platform == "win32":
                    import msvcrt
                    fh.seek(0)
                    msvcrt.locking(fh.fileno(), msvcrt.LK_NBLCK, 1)
                else:
                    import fcntl
                    fcntl.flock(fh.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
                self._fh = fh
                try:                                   # numer procesu lidera (diagnostyka, testy)
                    fh.seek(0); fh.truncate(); fh.write(str(os.getpid()).encode()); fh.flush()
                except OSError:
                    pass
                return True
            except OSError:
                fh.close()
                if not blocking or time.monotonic() > deadline:
                    return False
                time.sleep(0.2)

    def release(self) -> None:
        fh, self._fh = self._fh, None
        if fh is None:
            return
        try:
            if sys.platform == "win32":
                import msvcrt
                fh.seek(0)
                msvcrt.locking(fh.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                import fcntl
                fcntl.flock(fh.fileno(), fcntl.LOCK_UN)
        except OSError:
            pass
        fh.close()


def leader_lock() -> FileLock:
    p = db_path()
    return FileLock(p.with_name(p.name + ".leader"))


@contextmanager
def init_lock():
    """Start procesów po kolei (tworzenie i migracje schematu nie mogą iść równolegle)."""
    p = db_path()
    lock = FileLock(p.with_name(p.name + ".init"))
    lock.acquire(blocking=True)
    try:
        yield
    finally:
        lock.release()
