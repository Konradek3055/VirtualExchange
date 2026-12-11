"""Próbkowanie procesu serwera w czasie testu: CPU, pamięć, wysłane bajty (Windows i Linux).

Przykład (w drugim oknie, w trakcie clients.py):
    python tools/loadtest/sample.py --port 8000 --duration 60 --out probki.json

Proces serwera wskazuje się numerem (--pid) albo portem, na którym nasłuchuje (--port).
Wysłane bajty to licznik całej karty sieciowej (psutil nie liczy ruchu per proces) – przy teście przez tunel
obejmuje też ruch cloudflared, czyli dokładnie to, co obciąża łącze domowe. Przy teście lokalnym (127.0.0.1)
ruch idzie przez pętlę zwrotną i nie jest wliczany – wtedy bajty podaje clients.py.
"""
from __future__ import annotations

import argparse
import json
import statistics
import time
from pathlib import Path

import psutil


def find_pid(port: int) -> int:
    for c in psutil.net_connections(kind="tcp"):
        if c.laddr and c.laddr.port == port and c.status == psutil.CONN_LISTEN and c.pid:
            return c.pid
    raise SystemExit(f"Nie znaleziono procesu nasłuchującego na porcie {port} (uruchom jako administrator albo podaj --pid)")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--pid", type=int, default=0)
    ap.add_argument("--port", type=int, default=8000)
    ap.add_argument("--duration", type=int, default=60)
    ap.add_argument("--interval", type=float, default=1.0)
    ap.add_argument("--out", default="")
    ap.add_argument("--tree", action="store_true", help="sumuj proces i jego procesy potomne (VE_WORKERS > 1)")
    ap.add_argument("--db", default="", help="plik bazy serwera – liczy otwarte uchwyty do niego (wyciek połączeń)")
    a = ap.parse_args()
    proc = psutil.Process(a.pid or find_pid(a.port))
    tracked: dict[int, psutil.Process] = {}

    def procs() -> list[psutil.Process]:
        """Proces serwera (a z --tree także jego potomne) – te same obiekty, żeby cpu_percent liczył przyrosty."""
        try:
            current = [proc] + (proc.children(recursive=True) if a.tree else [])
        except psutil.Error:
            current = [proc]
        out = []
        for p in current:
            if p.pid not in tracked:
                tracked[p.pid] = p
                try:
                    p.cpu_percent(None)
                except psutil.Error:
                    continue
            out.append(tracked[p.pid])
        return out

    procs()
    net0 = psutil.net_io_counters()
    cpu, rss, handles, t0 = [], [], [], time.time()
    db = str(Path(a.db).resolve()) if a.db else ""

    def db_handles() -> int:
        n = 0
        for p in procs():
            try:
                n += sum(1 for f in p.open_files() if f.path.startswith(db))
            except psutil.Error:
                pass
        return n

    def total(fn) -> float:
        v = 0.0
        for p in procs():
            try:
                v += fn(p)
            except psutil.Error:
                pass
        return v

    while time.time() - t0 < a.duration:
        time.sleep(a.interval)
        cpu.append(total(lambda p: p.cpu_percent(None)))       # 100% = jeden rdzeń w pełni zajęty
        rss.append(total(lambda p: p.memory_info().rss / 1e6))
        if db:
            handles.append(db_handles())
    net1 = psutil.net_io_counters()
    took = time.time() - t0
    s = dict(pid=proc.pid, seconds=round(took, 1), cpu_pct_mean=round(statistics.mean(cpu), 1), cpu_pct_max=round(max(cpu), 1),
             rss_mb_max=round(max(rss), 1), net_sent_mbit_s=round((net1.bytes_sent - net0.bytes_sent) * 8 / took / 1e6, 2),
             cores=psutil.cpu_count())
    if db:
        time.sleep(2)
        s.update(db_handles_max=max(handles) if handles else None, db_handles_after=db_handles())
    print(json.dumps(s, ensure_ascii=False, indent=2))
    if a.out:
        Path(a.out).write_text(json.dumps(s, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
