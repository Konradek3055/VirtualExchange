"""Wpisuje backend/app/data/countries.json do android/.../local/FoundingData.kt (gra offline korzysta z tych samych danych).

    python tools/gen_founding_data.py          # zapisuje plik
    python tools/gen_founding_data.py --check  # kod 1, gdy plik Kotlin jest nieaktualny (test serwera to sprawdza)
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "backend" / "app" / "data" / "countries.json"
OUT = ROOT / "android" / "app" / "src" / "main" / "java" / "pl" / "virtualexchange" / "local" / "FoundingData.kt"


def render() -> str:
    compact = json.dumps(json.loads(SRC.read_text(encoding="utf-8")), ensure_ascii=False, separators=(",", ":"))
    assert '"""' not in compact and "$" not in compact
    return ("package pl.virtualexchange.local\n\n"
            "// WYGENEROWANE z backend/app/data/countries.json przez tools/gen_founding_data.py – nie edytuj ręcznie.\n"
            "internal object FoundingData {\n"
            f'    const val JSON = """{compact}"""\n'
            "}\n")


if __name__ == "__main__":
    text = render()
    if "--check" in sys.argv:
        sys.exit(0 if OUT.exists() and OUT.read_text(encoding="utf-8") == text else 1)
    OUT.write_text(text, encoding="utf-8")
    print(f"{OUT.relative_to(ROOT)}: {len(text)} znaków")
