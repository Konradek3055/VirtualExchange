"""Silnik gier w VirtualExchange = kopia repozytorium Vexa (język VX + VX Engine).

Silnik rozwija się w https://github.com/Konradek3055/vexa. Tu leży jego kopia w engine/ (Android, serwer i CI
budują ją bez dodatkowych kroków). Aktualizacja do nowej wersji Vexy:

    python tools/vexa_sync.py            # najnowszy main
    python tools/vexa_sync.py beta       # inna gałąź albo tag

Wersja jest zapisana w engine/VEXA_VERSION. Zmian w engine/ nie rób tutaj – rób je w repo Vexa i zsynchronizuj.
(Vexa używa SHA-256, więc submoduł git nie jest możliwy w repo SHA-1 – stąd kopia.)
"""
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
URL = "https://github.com/Konradek3055/vexa"
SKIP = {".git", ".github", ".gitignore"}


def main() -> None:
    ref = sys.argv[1] if len(sys.argv) > 1 else "main"
    with tempfile.TemporaryDirectory() as tmp:
        src = Path(tmp) / "vexa"
        subprocess.run(["git", "clone", "--depth", "1", "--branch", ref, URL, str(src)], check=True)
        commit = subprocess.run(["git", "-C", str(src), "rev-parse", "HEAD"], check=True, capture_output=True, text=True).stdout.strip()
        dst = ROOT / "engine"
        for p in dst.iterdir():
            if p.name in ("build-pc", "out") or p.name in SKIP:
                continue                      # lokalne wyniki budowania zostają
            shutil.rmtree(p) if p.is_dir() else p.unlink()
        for p in src.iterdir():
            if p.name in SKIP:
                continue
            if p.is_dir():
                shutil.copytree(p, dst / p.name)
            else:
                shutil.copy2(p, dst / p.name)
        (dst / "VEXA_VERSION").write_text(f"{URL}\n{ref}\n{commit}\n", encoding="utf-8")
    print(f"engine/ = Vexa {ref} @ {commit[:12]}")


if __name__ == "__main__":
    main()
