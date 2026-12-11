"""Pełny pomiar wydajności jednym poleceniem (Windows i Linux) – na Windowsie: tools\\loadtest\\run_windows.bat

    python tools/loadtest/run_all.py                       # 10, 25, 50, 100, 200 graczy po 40 s
    python tools/loadtest/run_all.py --players 10,50 --duration 60

Kroki:
  1. baza testowa data/loadtest_base.sqlite3 (300 tys. transakcji z 3 dni, konta testowe) – tworzona raz,
     przy kolejnych pomiarach używana ponownie (--reseed tworzy od nowa),
  2. kopia bazy i OSOBNY serwer testowy na porcie 8765 (gra na 8000 może działać dalej – nic nie jest dzielone)
     z tymi samymi ustawieniami botów i gospodarki co start_server; bez kopii zapasowych (VE_BACKUP_DIR jest
     usuwany, żeby kopie testowej bazy nie wypchnęły prawdziwych), bez trybu publicznego,
  3. dla każdej liczby graczy: symulowani gracze zachowujący się jak obecna aplikacja (--mode v5) w kilku
     procesach (po 50 graczy), równolegle próbkowanie procesu serwera (CPU, pamięć, uchwyty bazy),
  4. tabela wyników w tools/loadtest/wyniki/<data>.md – do wklejenia w rozmowie.

Limity zapytań NA KONTO są włączone (jak na prawdziwym serwerze); limity na adres są podniesione, bo wszyscy
symulowani gracze łączą się z jednego komputera (127.0.0.1).
"""
from __future__ import annotations

import argparse
import json
import math
import os
import platform
import re
import shutil
import socket
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

import psutil

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
DATA = ROOT / "data"
PER_PROCESS = 50


def say(text: str) -> None:
    print(text, flush=True)


def port_free(port: int) -> bool:
    with socket.socket() as s:
        return s.connect_ex(("127.0.0.1", port)) != 0


def healthy(port: int) -> bool:
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=2) as r:
            return r.status == 200
    except Exception:
        return False


def kill_tree(pid: int) -> None:
    try:
        parent = psutil.Process(pid)
    except psutil.Error:
        return
    procs = parent.children(recursive=True) + [parent]
    for p in procs:
        try:
            p.terminate()
        except psutil.Error:
            pass
    _, alive = psutil.wait_procs(procs, timeout=10)
    for p in alive:
        try:
            p.kill()
        except psutil.Error:
            pass


def server_pid(root_pid: int, port: int) -> int:
    """Proces, który naprawdę nasłuchuje (python.exe z .venv na Windowsie uruchamia proces potomny)."""
    try:
        family = {root_pid} | {c.pid for c in psutil.Process(root_pid).children(recursive=True)}
    except psutil.Error:
        family = {root_pid}
    try:
        for c in psutil.net_connections(kind="tcp"):
            if c.laddr and c.laddr.port == port and c.status == psutil.CONN_LISTEN and c.pid in family:
                return c.pid
    except psutil.Error:
        pass
    return max(family)          # bez dostępu do listy połączeń: najmłodszy proces z drzewa serwera


def pct(xs: list[float], p: float) -> float:
    if not xs:
        return float("nan")
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(round(p / 100 * (len(xs) - 1))))]


def fmt(x: float) -> str:
    return "–" if x != x else f"{x:.0f}"      # NaN → kreska


def seed(a, keys_file: Path, base: Path) -> None:
    say(f"[1/3] Tworzę bazę testową ({a.trades:,} transakcji, {a.accounts} kont) – kilka minut, tylko za pierwszym razem…".replace(",", " "))
    DATA.mkdir(exist_ok=True)
    base.unlink(missing_ok=True)
    r = subprocess.run([sys.executable, str(HERE / "seed.py"), "--db", str(base), "--trades", str(a.trades),
                        "--days", "3", "--players", str(a.accounts), "--keys", str(keys_file)],
                       cwd=ROOT, env=clean_env(base))
    if r.returncode != 0:
        sys.exit("Nie udało się utworzyć bazy testowej")


def base_clean(base: Path) -> bool:
    """Baza jak na działającym serwerze: bez instrumentów czekających na przeliczenie świec."""
    import sqlite3
    try:
        con = sqlite3.connect(f"{base.resolve().as_uri()}?mode=ro", uri=True)
        try:
            return con.execute("SELECT COUNT(*) FROM candle_dirty").fetchone()[0] == 0
        finally:
            con.close()
    except sqlite3.Error:
        return False


def clean_env(db: Path) -> dict:
    env = dict(os.environ)
    for k in ("VE_BACKUP_DIR", "VE_ENV", "VE_PROXY", "VE_DEMO_ACCOUNT"):
        env.pop(k, None)
    env.update(
        VE_DB_PATH=str(db),
        VE_MARKET_BOTS_ENABLED="1", VE_MARKET_BOTS_INTERVAL="1.5",
        VE_ECONOMY_ENABLED="1", VE_ECONOMY_AUTO_BOOTSTRAP="1", VE_ECONOMY_AUTOTICK_SECONDS="15",
        VE_RATE_LIMIT_ENABLED="1", VE_RATE_LIMIT_IP="1000000",
        VE_WS_PER_IP="100000", VE_WS_PENDING_PER_IP="100000", VE_WS_TOTAL="100000",
        VE_PROFILE_DB="1", PYTHONIOENCODING="utf-8",
    )
    return env


def run_round(a, n: int, port: int, pid: int, db: Path, keys_file: Path, tmp: Path) -> dict:
    procs, outs = [], []
    k = max(1, math.ceil(n / PER_PROCESS))
    sizes = [n // k + (1 if i < n % k else 0) for i in range(k)]
    sample_out = tmp / f"sample_{n}.json"
    sampler = subprocess.Popen([sys.executable, str(HERE / "sample.py"), "--pid", str(pid), "--duration", str(a.duration + 2),
                                "--db", str(db), "--out", str(sample_out), *(["--tree"] if a.workers > 1 else [])], cwd=ROOT,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    offset = 0
    for i, size in enumerate(sizes):
        out = tmp / f"clients_{n}_{i}.json"
        outs.append(out)
        procs.append(subprocess.Popen([sys.executable, str(HERE / "clients.py"), "--url", f"http://127.0.0.1:{port}",
                                       "--keys", str(keys_file), "--key-offset", str(offset), "--clients", str(size),
                                       "--duration", str(a.duration), "--mode", a.mode, "--raw", "--json", str(out)],
                                      cwd=ROOT, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True))
        offset += size
    errors = []
    for p in procs:
        try:
            _, err = p.communicate(timeout=a.duration + 180)
        except subprocess.TimeoutExpired:
            kill_tree(p.pid)
            err = "przekroczony czas"
        if p.returncode != 0:
            errors.append((err or "").strip().splitlines()[-1:] or ["?"])
    try:
        sampler.wait(timeout=60)
    except subprocess.TimeoutExpired:
        kill_tree(sampler.pid)
    if errors:
        say(f"   Błąd procesu klientów: {errors[0][0]}")
    parts = [json.loads(o.read_text(encoding="utf-8")) for o in outs if o.exists()]
    sample = json.loads(sample_out.read_text(encoding="utf-8")) if sample_out.exists() else {}
    return merge(n, parts, sample, a.duration)


def merge(n: int, parts: list[dict], sample: dict, duration: int) -> dict:
    lat: dict[str, list[float]] = {}
    fresh: list[float] = []
    codes: dict[str, int] = {}
    total = dict(requests=0, errors=0, ws_drops=0, ws_messages=0, bytes=0)
    kinds: dict[str, int] = {}
    for p in parts:
        for g, v in p["raw"]["lat"].items():
            lat.setdefault(g, []).extend(v)
        fresh.extend(p["raw"]["freshness"])
        total["bytes"] += p["raw"]["bytes"]
        for c, v in p["codes"].items():
            codes[str(c)] = codes.get(str(c), 0) + v
        for key in ("requests", "errors", "ws_drops", "ws_messages"):
            total[key] += p[key]
        for d in (p["error_kinds"], p.get("ws_drop_kinds", {})):
            for kk, v in d.items():
                kinds[kk] = kinds.get(kk, 0) + v
    all_lat = [x for v in lat.values() for x in v]
    return dict(
        players=n, processes=len(parts), complete=len(parts) > 0,
        rps=total["requests"] / duration, rps_per_player=total["requests"] / duration / n,
        p50=pct(all_lat, 50), p95=pct(all_lat, 95), p99=pct(all_lat, 99),
        groups={g: dict(p95=pct(v, 95), n=len(v)) for g, v in lat.items()},
        fresh_p50=pct(fresh, 50), fresh_p95=pct(fresh, 95), fresh_n=len(fresh),
        status_5xx=sum(v for c, v in codes.items() if c.startswith("5")), status_429=codes.get("429", 0),
        errors=total["errors"], ws_drops=total["ws_drops"], kinds=kinds,
        ws_msg_per_player=total["ws_messages"] / duration / n,
        kbps_per_player=total["bytes"] / duration / 1024 / n,
        cpu_mean=sample.get("cpu_pct_mean", float("nan")), cpu_max=sample.get("cpu_pct_max", float("nan")),
        rss=sample.get("rss_mb_max", float("nan")), handles=sample.get("db_handles_max"),
        handles_after=sample.get("db_handles_after"),
    )


def lock_stats(log: Path) -> str:
    waits, holds, slow = [], [], 0
    pat = re.compile(r"maks\. ([\d.]+) ms, >100 ms: (\d+), najdłuższe trzymanie ([\d.]+) ms(?: \((.*)\))?")
    where = ""
    try:
        for line in log.read_text(encoding="utf-8", errors="replace").splitlines():
            m = pat.search(line)
            if m:
                waits.append(float(m.group(1))); slow += int(m.group(2))
                if not holds or float(m.group(3)) > max(holds):
                    where = m.group(4) or ""
                holds.append(float(m.group(3)))
    except OSError:
        return "brak logu"
    if not waits:
        return "brak danych (pomiar krótszy niż minuta)"
    return (f"najdłuższe czekanie na zapis {max(waits):.0f} ms, czekań >100 ms: {slow}, najdłuższe trzymanie blokady "
            f"{max(holds):.0f} ms" + (f" ({where})" if where else ""))


def machine() -> str:
    try:
        cpu = platform.processor() or "?"
        if sys.platform == "win32":
            import winreg
            with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"HARDWARE\DESCRIPTION\System\CentralProcessor\0") as k:
                cpu = winreg.QueryValueEx(k, "ProcessorNameString")[0].strip()
        elif Path("/proc/cpuinfo").exists():
            for line in Path("/proc/cpuinfo").read_text().splitlines():
                if line.startswith("model name"):
                    cpu = line.split(":", 1)[1].strip(); break
    except Exception:
        cpu = platform.processor() or "?"
    return (f"{platform.system()} {platform.release()}, {cpu}, rdzenie: {psutil.cpu_count(logical=False)}, "
            f"wątki: {psutil.cpu_count()}, RAM {psutil.virtual_memory().total / 2**30:.0f} GB, Python {platform.python_version()}")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--players", default="10,25,50,100,200", help="liczby graczy po przecinku")
    ap.add_argument("--duration", type=int, default=40, help="sekundy na każdą liczbę graczy")
    ap.add_argument("--mode", default="v5", choices=["legacy", "v2", "v3", "v4", "v5"],
                    help="zachowanie aplikacji (v5 = obecna; v4 = przed etapem 6, do porównania)")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--trades", type=int, default=300_000)
    ap.add_argument("--reseed", action="store_true", help="utwórz bazę testową od nowa")
    ap.add_argument("--workers", type=int, default=int(os.environ["VE_WORKERS"]) if os.environ.get("VE_WORKERS", "").isdigit() else 1,
                    help="procesy serwera (domyślnie z VE_WORKERS); porównaj 1 i np. 4")
    ap.add_argument("--keep-files", action="store_true", help="zostaw bazę i pliki tej rundy w data/")
    ap.add_argument("--stop-p95", type=float, default=15_000, help="przerwij zwiększanie liczby graczy, gdy p95 przekroczy (ms)")
    a = ap.parse_args()
    players = sorted({int(x) for x in a.players.split(",") if x.strip()})
    a.accounts = max(100, max(players))

    if not port_free(a.port):
        sys.exit(f"Port {a.port} jest zajęty – zamknij poprzedni pomiar albo użyj --port")
    base, keys_file = DATA / "loadtest_base.sqlite3", DATA / "loadtest_keys.txt"
    have = len(keys_file.read_text(encoding="utf-8").split()) if keys_file.exists() else 0
    if base.exists() and not a.reseed and not base_clean(base):
        say("[1/3] Baza testowa z poprzedniej wersji narzędzia (świece do przeliczenia przy starcie) – tworzę ją od nowa.")
        a.reseed = True
    if a.reseed or not base.exists() or have < a.accounts:
        seed(a, keys_file, base)
    else:
        say("[1/3] Baza testowa jest – używam jej ponownie (--reseed tworzy od nowa).")

    stamp = time.strftime("%Y%m%d-%H%M%S")
    tmp = DATA / f"loadtest_run_{stamp}"
    tmp.mkdir(parents=True)
    db = tmp / "loadtest_run.sqlite3"
    shutil.copy2(base, db)
    log = tmp / "server.log"
    say(f"[2/3] Uruchamiam serwer testowy na porcie {a.port}…")
    with open(log, "w", encoding="utf-8") as lf:
        server = subprocess.Popen([sys.executable, "-m", "uvicorn", "app.main:app", "--host", "127.0.0.1", "--port", str(a.port),
                                   "--ws-ping-interval", "20", "--ws-ping-timeout", "20", "--ws-max-size", "65536",
                                   "--timeout-keep-alive", "30", *(["--workers", str(a.workers)] if a.workers > 1 else [])],
                                  cwd=ROOT / "backend", env=dict(clean_env(db), VE_WORKERS=str(a.workers)),
                                  stdout=lf, stderr=subprocess.STDOUT)
    results = []
    try:
        t0 = time.time()
        while not healthy(a.port):
            if server.poll() is not None or time.time() - t0 > 180:
                sys.exit(f"Serwer testowy nie wystartował – zobacz {log}")
            time.sleep(1)
        time.sleep(20)                                   # rozgrzewka: boty, gospodarka, pamięć podręczna
        pid = server.pid if a.workers > 1 else server_pid(server.pid, a.port)   # przy kilku procesach: całe drzewo
        say(f"[3/3] Pomiar: {', '.join(map(str, players))} graczy po {a.duration} s (tryb {a.mode})")
        for n in players:
            say(f"   {n} graczy…")
            r = run_round(a, n, a.port, pid, db, keys_file, tmp)
            results.append(r)
            say(f"   {n}: {r['rps']:.0f} zapytań/s, p95 {fmt(r['p95'])} ms, CPU {fmt(r['cpu_mean'])}%, 5xx {r['status_5xx']}, "
                f"błędy {r['errors']}, zerwania WS {r['ws_drops']}")
            if server.poll() is not None:
                say("   Serwer się wyłączył – przerywam.")
                break
            if r["p95"] == r["p95"] and r["p95"] > a.stop_p95:
                say(f"   p95 powyżej {a.stop_p95:.0f} ms – nie zwiększam dalej liczby graczy.")
                break
            time.sleep(8)
    finally:
        kill_tree(server.pid)

    cores = psutil.cpu_count() or 1
    lines = [
        f"# Pomiar VirtualExchange {time.strftime('%Y-%m-%d %H:%M')}",
        "",
        f"- Komputer: {machine()}",
        f"- Tryb klientów: {a.mode}, {a.duration} s na rundę, po {PER_PROCESS} graczy na proces klientów; procesy serwera: {a.workers}",
        f"- Baza: {a.trades:,} transakcji z 3 dni; limity zapytań na konto włączone".replace(",", " "),
        f"- Blokady SQLite: {lock_stats(log)}",
        f"- Wyjątki w logu serwera: {log.read_text(encoding='utf-8', errors='replace').count('Traceback')}",
        "",
        "CPU: 100% = jeden rdzeń w pełni zajęty (serwer to jeden proces Pythona; "
        f"cały procesor = {cores * 100}%).",
        "",
        "| graczy | zapytań/s | na gracza | p50 / p95 / p99 ms | najwolniejsza grupa p95 ms | świeżość rynku p50 / p95 ms | "
        "CPU śr / maks | RAM MB | uchwyty bazy maks / po | 5xx | 429 | błędy | zerwania WS | KB/s na gracza |",
        "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for r in results:
        worst = max(r["groups"].items(), key=lambda kv: kv[1]["p95"] if kv[1]["p95"] == kv[1]["p95"] else -1,
                    default=("–", {"p95": float("nan")}))
        lines.append(
            f"| {r['players']} | {r['rps']:.1f} | {r['rps_per_player']:.1f} | {fmt(r['p50'])} / {fmt(r['p95'])} / {fmt(r['p99'])} | "
            f"{worst[0]}: {fmt(worst[1]['p95'])} | {fmt(r['fresh_p50'])} / {fmt(r['fresh_p95'])} (n={r['fresh_n']}) | "
            f"{fmt(r['cpu_mean'])}% / {fmt(r['cpu_max'])}% | {fmt(r['rss'])} | {r['handles']} / {r['handles_after']} | "
            f"{r['status_5xx']} | {r['status_429']} | {r['errors']} | {r['ws_drops']} | {r['kbps_per_player']:.1f} |")
    problems = {k: v for r in results for k, v in r["kinds"].items()}
    if problems:
        lines += ["", "Rodzaje błędów: " + ", ".join(f"{k} ×{v}" for k, v in sorted(problems.items()))]
    report = "\n".join(lines) + "\n"
    out_dir = HERE / "wyniki"
    out_dir.mkdir(exist_ok=True)
    out = out_dir / f"pomiar-{stamp}.md"
    out.write_text(report, encoding="utf-8")
    say("")
    say(report)
    shutil.copy2(log, out_dir / f"pomiar-{stamp}-serwer.log")
    say(f"Zapisano: {out}")
    say("Wklej tę tabelę w rozmowie.")
    if not a.keep_files:
        shutil.rmtree(tmp, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
