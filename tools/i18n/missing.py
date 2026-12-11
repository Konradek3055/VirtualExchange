"""Lista polskich tekstów bez tłumaczenia angielskiego.

Użycie (z katalogu repozytorium):  python3 tools/i18n/missing.py
Wyciąga literały z aplikacji (android/.../java) i z serwera (backend/app), porównuje ze słownikiem
android/app/src/main/assets/i18n_en.json i wypisuje brakujące. Nowe tłumaczenia dopisz do słownika jako
["tekst polski", "English text"] – miejsca na liczby oznaczaj {} (tak samo w obu językach).
"""
import json, os, re, subprocess, sys
here = os.path.dirname(os.path.abspath(__file__))
subprocess.run([sys.executable, os.path.join(here, "extract.py"), "android/app/src/main/java", "backend/app"], check=True,
               stdout=subprocess.DEVNULL)
found = json.load(open(os.environ.get("I18N_OUT", "strings.json")))
have = {e[0] for e in json.load(open("android/app/src/main/assets/i18n_en.json"))}
pl = re.compile(r"[ąćęłńóśźżĄĆĘŁŃÓŚŹŻ]")
for s in sorted(found):
    if s not in have and pl.search(s):
        print(json.dumps(s, ensure_ascii=False))
