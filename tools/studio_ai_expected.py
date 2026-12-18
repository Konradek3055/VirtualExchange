"""Wzorzec zgodności AI studia (projekt z opisu bez modelu + skład skryptu): backend → android test resources.

    python tools/studio_ai_expected.py              # android/app/src/test/resources/studio_ai_expected.json
    python tools/studio_ai_expected.py --scripts DIR  # gotowe gry/filmy z każdego szablonu (CI uruchamia je w silniku)
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend"))
from app import studio_ai  # noqa: E402

CASES = [
    ("game", "platformer", "Lis skacze po lesie, trudna i szybka", "Lis", 11),
    ("game", "shooter", "Kosmiczna strzelanka z UFO, bardzo trudna", "Gwiazdy", 22),
    ("game", "racing", "Wyścigi w neonowym mieście, turbo", "Neon", 33),
    ("game", "puzzle", "Spokojna łamigłówka z cukierkami dla dzieci", "Słodycze", 44),
    ("game", "tower", "Obrona zamku przed smokiem, długa kampania", "Twierdza", 55),
    ("game", "dungeon", "Ciemne lochy pełne duchów i zombie", "Lochy", 66),
    ("game", "rhythm", "Muzyka na plaży, krótka i łatwa", "Fale", 77),
    ("anim", "comedy", "Kot Mruczek leci w kosmos. Pomaga mu Robo", "Mruczek", 88),
    ("anim", "fairy", "robot szuka przyjaciela w zimowym lesie", "Zima", 99),
    ("anim", "mystery", "x", "Tajemnica", 7),
]
EXTRA = {"q": {"design": 61.5, "code": 70.0}, "bugs": 2.5, "progress": 1.0, "studio": "Wzorzec"}

out = []
for kind, genre, prompt, title, seed in CASES:
    d = studio_ai.heuristic_design(kind, genre, prompt, title, seed)
    tpl = studio_ai.template_for(kind, genre)
    header = studio_ai.assemble(tpl, d, EXTRA).split("\n")[1]
    out.append({"kind": kind, "genre": genre, "prompt": prompt, "title": title, "seed": seed,
                "design": d, "template": tpl, "config_line": header})

if len(sys.argv) > 2 and sys.argv[1] == "--scripts":
    dst = Path(sys.argv[2])
    dst.mkdir(parents=True, exist_ok=True)
    for c in out:
        (dst / f"{c['template']}_{c['seed']}.vx").write_text(studio_ai.assemble(c["template"], c["design"], EXTRA), encoding="utf-8")
    print(f"{len(out)} skryptów w {dst}")
else:
    target = ROOT / "android/app/src/test/resources/studio_ai_expected.json"
    target.write_text(json.dumps({"extra": EXTRA, "cases": out}, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"zapisano {target}")
