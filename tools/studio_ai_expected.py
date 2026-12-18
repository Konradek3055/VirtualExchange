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
    ("game", "platformer", "Lis skacze po lesie, trudna i szybka", "Lis", 11, "pl"),
    ("game", "shooter", "Space shooter with UFOs, very hard", "Stars", 22, "en"),
    ("game", "racing", "Rennen in einer Neon-Stadt, turbo", "Neon", 33, "de"),
    ("game", "puzzle", "Rompecabezas tranquilo con dulces para niños", "Dulces", 44, "es"),
    ("game", "tower", "Défendre le château contre un dragon, longue campagne", "Forteresse", 55, "fr"),
    ("game", "dungeon", "Ciemne lochy pełne duchów i zombie", "Lochy", 66, "pl"),
    ("game", "rhythm", "Music on the beach, short and easy", "Waves", 77, "en"),
    ("anim", "comedy", "Kot Mruczek leci w kosmos. Pomaga mu Robo", "Mruczek", 88, "pl"),
    ("anim", "fairy", "a robot looks for a friend in the winter forest", "Winter", 99, "en"),
    ("anim", "mystery", "x", "Mystère", 7, "fr"),
    ("anim", "scifi", "Der Fuchs Felix fliegt zu den Sternen", "Felix", 15, "de"),
]
EXTRA = {"q": {"design": 61.5, "code": 70.0}, "bugs": 2.5, "progress": 1.0, "studio": "Wzorzec"}

out = []
for kind, genre, prompt, title, seed, lang in CASES:
    d = studio_ai.heuristic_design(kind, genre, prompt, title, seed, lang)
    tpl = studio_ai.template_for(kind, genre)
    header = studio_ai.assemble(tpl, d, EXTRA).split("\n")[1]
    out.append({"kind": kind, "genre": genre, "prompt": prompt, "title": title, "seed": seed, "lang": lang,
                "design": d, "template": tpl, "config_line": header})

if len(sys.argv) > 2 and sys.argv[1] == "--scripts":
    dst = Path(sys.argv[2])
    dst.mkdir(parents=True, exist_ok=True)
    for c in out:
        (dst / f"{c['template']}_{c['seed']}_{c['lang']}.vx").write_text(studio_ai.assemble(c["template"], c["design"], EXTRA), encoding="utf-8")
    print(f"{len(out)} skryptów w {dst}")
else:
    target = ROOT / "android/app/src/test/resources/studio_ai_expected.json"
    target.write_text(json.dumps({"extra": EXTRA, "cases": out}, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"zapisano {target}")
