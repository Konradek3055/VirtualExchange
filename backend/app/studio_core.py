"""Studia gier i animacji – czysta logika na słowniku stanu (bez bazy i bez przelewów).

Serwer (studios.py) i telefon offline (local/Studios.kt) liczą to samo: ten plik jest przeniesiony 1:1,
a zgodność sprawdza tools/studios_expected.py → android/app/src/test/resources/studios_expected.json.
Pieniądze w centach (int); funkcje zwracają kwoty, a przelewy robi wywołujący (gospodarstwa ↔ gracz),
więc pieniądze w grze się nie mnożą.

Gra ani animacja nie jest kodem: projekt to tylko liczby (ziarno, gatunek, jakość działów, błędy).
Aplikacja buduje z nich grę własnym silnikiem (pakiet games/), więc nic obcego nie uruchamia się na telefonie.
"""
from __future__ import annotations

from .compute import Lcg

ROLES = [
    ("dev", "Programista"), ("design", "Projektant gier"), ("art", "Grafik"), ("sound", "Dźwiękowiec"),
    ("qa", "Tester"), ("anim", "Animator"), ("writer", "Scenarzysta"),
]
ROLE_IDS = [r[0] for r in ROLES]

GAME_GENRES = [
    ("platformer", "Platformówka"), ("shooter", "Strzelanka"), ("racing", "Wyścigi"), ("puzzle", "Logiczna"),
    ("tower", "Tower defense"), ("dungeon", "Roguelike"), ("rhythm", "Rytmiczna"),
]
ANIM_GENRES = [("comedy", "Komedia"), ("adventure", "Przygodowa"), ("scifi", "Sci-fi"), ("fairy", "Bajka"),
               ("mystery", "Zagadka")]

# Działy projektu: (dział, rola, waga %). Rola spoza listy pomaga przy najmniej zaawansowanym dziale (40%).
AREAS = {
    "game": [("design", "design", 20), ("code", "dev", 30), ("art", "art", 25), ("sound", "sound", 10), ("polish", "qa", 15)],
    "anim": [("story", "writer", 20), ("motion", "anim", 35), ("art", "art", 25), ("sound", "sound", 10), ("polish", "qa", 10)],
}
BUGGY = ("code", "motion", "art")

# Skala: praca (punkty), baza sprzedaży (sztuk/h) lub wyświetleń (/h), zaliczka wydawcy (centy przy ocenie 60).
SCOPES = {
    "small": {"label": "Mała", "work": 800, "units": 8.0, "views": 560.0, "advance": 300_000, "bonus": -3},
    "medium": {"label": "Średnia", "work": 2400, "units": 28.0, "views": 2100.0, "advance": 1_200_000, "bonus": 0},
    "large": {"label": "Duża", "work": 6400, "units": 80.0, "views": 7000.0, "advance": 4_000_000, "bonus": 5},
}
SCOPE_IDS = ["small", "medium", "large"]
ANIM_SCOPE_LABEL = {"small": "Krótki film", "medium": "Odcinek", "large": "Pełny metraż"}

LEVELS = [
    {"name": "Studio indie", "staff": 6, "projects": 2, "cost": 0, "reach": 1.0},
    {"name": "Studio", "staff": 15, "projects": 4, "cost": 15_000_000, "reach": 1.6},
    {"name": "Wydawca", "staff": 40, "projects": 8, "cost": 90_000_000, "reach": 2.5},
]
FOUND_COST = 2_000_000                 # 20 000 USD
CANDIDATES = 6
PLATFORM_FEE = 30                      # dystrybucja przy wydaniu własnym bierze 30%
AD_CENTS_PER_VIEW = 2                  # reklamy przy animacjach: 0,02 USD za wyświetlenie
MAX_PRICE = 7000                       # 70 USD
MAX_SCRIPT = 65536                     # kod gry VX: do 64 KB

PLATFORMS = {
    "game": {"id": "glitch", "name": "Wydanie własne"},
    "anim": {"id": "zanimation", "name": "Wydanie własne"},
}
# Wydawcy NPC: (id, nazwa, rodzaj, udział wydawcy w %, zasięg reklamy).
PUBLISHERS = [
    ("nebula", "Nebula Interactive", "game", 55, 2.2),
    ("ironclad", "Ironclad Games", "game", 45, 1.7),
    ("pixelforge", "Pixelforge Publishing", "game", 35, 1.3),
    ("kite", "Kite Animation", "anim", 50, 2.0),
    ("lumen", "Lumen Pictures", "anim", 40, 1.6),
]

# Merch: (id, nazwa, koszt produkcji szt., cena, popularność).
MERCH = [
    ("poster", "Plakaty", 200, 1200, 1.6),
    ("shirt", "Koszulki", 600, 2500, 1.0),
    ("plush", "Pluszaki", 900, 3500, 0.7),
    ("figure", "Figurki", 1800, 6000, 0.45),
]
MERCH_MAX = 5000

FIRST = ["Ada", "Bartek", "Celina", "Dawid", "Ewa", "Filip", "Gosia", "Hubert", "Iga", "Jakub", "Kasia", "Leon",
         "Maja", "Nikodem", "Ola", "Piotr", "Roksana", "Szymon", "Tola", "Wiktor", "Zosia", "Igor", "Lena", "Oskar"]
LAST = ["Nowak", "Kowalska", "Wiśniewski", "Lewandowska", "Zieliński", "Kamińska", "Wójcik", "Dąbrowska",
        "Mazur", "Krawczyk", "Sikora", "Baran", "Pawlak", "Michalska", "Król", "Wieczorek"]


def new_state(seed: int, name: str, now_min: float) -> dict:
    return {"seed": seed % 2147483647, "name": name, "level": 0, "founded_min": now_min, "staff": [], "next_id": 1,
            "cand_slot": -1, "candidates": [], "projects": [], "released": [], "merch": [], "events": [],
            "carry": 0.0, "carry_w": 0.0, "strike": False, "earned_cents": 0, "wages_cents": 0, "merch_cents": 0}


def wage_cents(skill: float) -> int:
    """Pensja na godzinę gry: 5 USD + 0,45 USD za punkt umiejętności."""
    return 500 + int(skill * 45)


def candidates_for(seed: int, slot: int) -> list[dict]:
    """Kandydaci do pracy na dany dzień gry (ci sami na serwerze i w telefonie)."""
    rng = Lcg(seed * 31 + slot * 7 + 3)
    out = []
    for i in range(CANDIDATES):
        role = ROLE_IDS[rng.next(len(ROLE_IDS))]
        name = FIRST[rng.next(len(FIRST))] + " " + LAST[rng.next(len(LAST))]
        skill = float(15 + rng.next(56))
        out.append({"cid": slot * 10 + i, "name": name, "role": role, "skill": skill, "wage_cents": wage_cents(skill)})
    return out


def refresh_candidates(st: dict, now_min: float) -> None:
    slot = int(now_min // 1440)
    if slot != st["cand_slot"]:
        st["cand_slot"] = slot
        st["candidates"] = candidates_for(st["seed"], slot)


def hire(st: dict, cid: int) -> dict | None:
    cand = next((c for c in st["candidates"] if c["cid"] == cid), None)
    if cand is None:
        return None
    eid = st["next_id"]
    st["next_id"] += 1
    e = {"id": eid, "name": cand["name"], "role": cand["role"], "skill": cand["skill"],
         "wage_cents": cand["wage_cents"], "project": 0}
    st["staff"].append(e)
    st["candidates"] = [c for c in st["candidates"] if c["cid"] != cid]
    return e


def add_merch(st: dict, game: int, kind: str, qty: int) -> dict:
    line = next((x for x in st["merch"] if x["game"] == game and x["kind"] == kind), None)
    if line is None:
        line = {"game": game, "kind": kind, "stock": 0, "sold": 0, "acc": 0.0, "revenue_cents": 0, "made": 0}
        st["merch"].append(line)
    line["stock"] += qty
    line["made"] += qty
    return line


def event(st: dict, label: str, text: str, tone: str = "info") -> None:
    st["events"].insert(0, {"t": label, "text": text, "tone": tone})
    del st["events"][25:]


def level(st: dict) -> dict:
    return LEVELS[st["level"]]


def areas(kind: str) -> list:
    return AREAS[kind]


def new_project(st: dict, kind: str, genre: str, scope: str, title: str, now_min: float) -> dict:
    work = SCOPES[scope]["work"]
    pid = st["next_id"]
    st["next_id"] += 1
    need = {a: work * w // 100 for a, _, w in AREAS[kind]}
    p = {"id": pid, "kind": kind, "genre": genre, "scope": scope, "title": title, "need": need,
         "done": {a: 0.0 for a in need}, "qsum": {a: 0.0 for a in need}, "bugs": 0.0, "started_min": now_min,
         "seed": (st["seed"] * 131 + pid * 977) % 2147483647}
    st["projects"].append(p)
    return p


def progress(p: dict) -> float:
    total = sum(p["need"].values())
    got = sum(min(p["done"][a], float(p["need"][a])) for a in p["need"])
    return got / total if total > 0 else 1.0


def _target_area(p: dict, role: str) -> tuple[str, float]:
    """Dział, w którym pracuje rola, i wydajność (1.0 w swoim dziale, 0.4 gdy pomaga gdzie indziej)."""
    for a, r, _ in AREAS[p["kind"]]:
        if r == role and p["done"][a] < p["need"][a]:
            return a, 1.0
    # Swój dział skończony albo rola spoza projektu: pomoc przy najmniej zaawansowanym dziale.
    best = None
    best_frac = 2.0
    for a, _, _ in AREAS[p["kind"]]:
        frac = p["done"][a] / p["need"][a] if p["need"][a] > 0 else 1.0
        if frac < best_frac:
            best, best_frac = a, frac
    if best is None or best_frac >= 1.0:
        return "", 0.0
    return best, 0.4


def work_hour(st: dict, hours: float) -> None:
    """Praca zespołów: punkty w działach, jakość (średnia umiejętności), błędy i nauka pracowników."""
    by_id = {p["id"]: p for p in st["projects"]}
    for e in st["staff"]:
        p = by_id.get(e["project"])
        if p is None:
            continue
        skill = e["skill"]
        pts = hours * (1.0 + skill / 25.0)
        if e["role"] == "qa":
            # Testerzy zawsze łatają błędy, a do tego dopracowują (dział „polish”).
            p["bugs"] = max(0.0, p["bugs"] - pts * 0.06 * (0.5 + skill / 100.0))
        area, eff = _target_area(p, e["role"])
        if area:
            got = pts * eff
            p["done"][area] += got
            p["qsum"][area] += got * skill
            if area in BUGGY:
                p["bugs"] += got * 0.02 * (1.2 - skill / 100.0)
        e["skill"] = min(100.0, skill + pts * 0.003 * (1.0 - skill / 100.0))
        e["wage_cents"] = wage_cents(e["skill"])


def quality(p: dict) -> dict:
    """Jakość działów 0–100 (średnia umiejętności osób, które je robiły)."""
    out = {}
    for a, _, _ in AREAS[p["kind"]]:
        d = p["done"][a]
        out[a] = p["qsum"][a] / d if d > 0 else 0.0
    return out


def score_of(p: dict) -> int:
    """Ocena krytyków 1–99: jakość działów, skala, błędy i niedokończenie."""
    q = quality(p)
    weighted = 0.0
    for a, _, w in AREAS[p["kind"]]:
        weighted += q[a] * w / 100.0
    total = float(sum(p["need"].values()))
    density = p["bugs"] * 100.0 / total if total > 0 else 0.0
    bug_pen = min(40.0, density * 3.0)
    unfinished = (1.0 - progress(p)) * 60.0
    s = 20.0 + 0.8 * weighted + SCOPES[p["scope"]]["bonus"] - bug_pen - unfinished
    return int(max(1.0, min(99.0, s)))


def spec_of(p: dict) -> dict:
    """To, z czego aplikacja buduje grę albo film – same liczby, żadnego kodu."""
    q = quality(p)
    total = float(sum(p["need"].values()))
    out = {"seed": p["seed"], "kind": p["kind"], "genre": p["genre"], "scope": p["scope"],
           "q": {a: round(v, 1) for a, v in q.items()}, "progress": round(progress(p), 3),
           "bugs": round(p["bugs"] * 100.0 / total if total > 0 else 0.0, 2)}
    if p.get("script"):
        out["script"] = p["script"]          # gra w silniku VX (kod uruchamia piaskownica w aplikacji)
    return out


def publisher_offers(p: dict) -> list[dict]:
    s = score_of(p)
    out = []
    for pid, name, kind, cut, reach in PUBLISHERS:
        if kind != p["kind"]:
            continue
        advance = int(SCOPES[p["scope"]]["advance"] * s * s / 3600 * reach / 2.0)
        out.append({"id": pid, "name": name, "cut": cut, "reach": reach, "advance_cents": advance})
    return out


def release(st: dict, p: dict, how: str, price_cents: int, now_min: float) -> tuple[dict, int]:
    """Wydanie projektu. Zwraca (wpis wydanej produkcji, zaliczka od wydawcy w centach)."""
    advance = 0
    cut = PLATFORM_FEE
    reach = LEVELS[st["level"]]["reach"]
    platform = PLATFORMS[p["kind"]]["id"]
    publisher = ""
    if how != platform:
        offer = next(o for o in publisher_offers(p) if o["id"] == how)
        advance = offer["advance_cents"]
        cut = offer["cut"]
        reach = reach * offer["reach"]
        publisher = offer["name"]
    score = score_of(p)
    r = {"id": p["id"], "kind": p["kind"], "title": p["title"], "genre": p["genre"], "scope": p["scope"],
         "score": score, "price_cents": price_cents if p["kind"] == "game" else 0, "platform": platform,
         "publisher": publisher, "cut": cut, "reach": reach, "heat": 1.0, "fans": 0.0, "units": 0.0, "views": 0.0,
         "revenue_cents": 0, "released_min": now_min, "spec": spec_of(p), "rating_sum": 0, "rating_n": 0,
         "player_sales": 0, "store_id": 0}
    st["projects"] = [x for x in st["projects"] if x["id"] != p["id"]]
    for e in st["staff"]:
        if e["project"] == p["id"]:
            e["project"] = 0
    st["released"].insert(0, r)
    del st["released"][40:]
    return r, advance


def effective_score(r: dict) -> float:
    """Ocena krytyków, a od 3 ocen graczy: 70% krytycy + 30% gracze."""
    if r["rating_n"] >= 3:
        return 0.7 * r["score"] + 0.3 * (r["rating_sum"] * 20.0 / r["rating_n"])
    return float(r["score"])


def sales_hour(st: dict, hours: float) -> int:
    """Sprzedaż gier, wyświetlenia animacji i merch. Zwraca przychód netto gracza w centach (od gospodarstw)."""
    total = 0.0
    for r in st["released"]:
        q = effective_score(r) / 60.0
        qm = q * q * q
        sc = SCOPES[r["scope"]]
        keep = (100 - r["cut"]) / 100.0
        if r["kind"] == "game":
            price = r["price_cents"]
            if price > 0:
                pf = min(3.0, (2000.0 / price) ** 1.3)
            else:
                pf = 3.0
            units = sc["units"] * r["reach"] * qm * r["heat"] * pf * hours
            r["units"] += units
            gross = units * price
            if price == 0:
                gross = units * 5.0             # gry za darmo zarabiają na reklamach: 0,05 USD za gracza
            r["fans"] += units * (0.5 if price > 0 else 0.25)
        else:
            views = sc["views"] * r["reach"] * qm * r["heat"] * hours
            r["views"] += views
            gross = views * AD_CENTS_PER_VIEW
            r["fans"] += views * 0.02
        net = gross * keep
        r["revenue_cents"] += int(net)
        total += net
        r["heat"] = max(0.03, r["heat"] * max(0.0, 1.0 - 0.007 * hours))
        r["fans"] = r["fans"] * max(0.0, 1.0 - 0.002 * hours)
    total += merch_hour(st, hours)
    st["carry"] += total
    pay = int(st["carry"])
    st["carry"] -= pay
    st["earned_cents"] += pay
    return pay


def merch_hour(st: dict, hours: float) -> float:
    by_id = {r["id"]: r for r in st["released"]}
    total = 0.0
    for m in st["merch"]:
        r = by_id.get(m["game"])
        if r is None or m["stock"] <= 0:
            continue
        kind = next(k for k in MERCH if k[0] == m["kind"])
        q = effective_score(r) / 60.0
        demand = r["fans"] * 0.002 * kind[4] * q * max(0.2, r["heat"]) * hours
        m["acc"] += demand
        sold = min(m["stock"], int(m["acc"]))
        m["acc"] -= sold
        if m["acc"] > 5.0:
            m["acc"] = 5.0                       # popyt nie kumuluje się w nieskończoność przy pustym magazynie
        m["stock"] -= sold
        m["sold"] += sold
        cents = sold * kind[3]
        m["revenue_cents"] += cents
        total += cents
    st["merch_cents"] += int(total)
    return total


def wages_hour(st: dict, hours: float) -> int:
    cents = 0.0
    for e in st["staff"]:
        cents += e["wage_cents"] * hours
    st["carry_w"] += cents
    pay = int(st["carry_w"])
    st["carry_w"] -= pay
    st["wages_cents"] += pay
    return pay


def step(st: dict, hours: float, now_min: float, cash_cents: int) -> tuple[int, int]:
    """Porcja czasu studia: praca, sprzedaż, merch. Zwraca (płace do gospodarstw, przychód od gospodarstw).
    Gdy gracza nie stać na pensje, zespół nie pracuje (strajk), a płaci się tyle, ile jest w kasie."""
    refresh_candidates(st, now_min)
    owed = 0.0
    for e in st["staff"]:
        owed += e["wage_cents"] * hours
    strike = owed > cash_cents
    if strike and not st["strike"]:
        event(st, "", "Brakuje pieniędzy na pensje – zespół przestał pracować.", "bad")
    elif not strike and st["strike"]:
        event(st, "", "Pensje wypłacone – zespół wrócił do pracy.", "good")
    st["strike"] = strike
    if not strike:
        work_hour(st, hours)
    wages = wages_hour(st, hours)
    if wages > cash_cents:
        st["carry_w"] += wages - max(0, cash_cents)      # niezapłacona część przechodzi na później
        st["wages_cents"] -= wages - max(0, cash_cents)
        wages = max(0, cash_cents)
    income = sales_hour(st, hours)
    return wages, income


# ---------------------------------------------------------------- studia NPC (żeby sklepy nie były puste)

NPC_STUDIOS = [
    ("Pixelforge", "game"), ("Nebula Interactive", "game"), ("Ironclad Games", "game"), ("Mała Wiewiórka", "game"),
    ("Neon Bytes", "game"), ("Kite Animation", "anim"), ("Lumen Pictures", "anim"), ("Studio Kreska", "anim"),
]
NPC_SLOT_MIN = 480                     # nowa produkcja NPC co 8 h gry
NPC_SHOWN = 24
TITLE_A = ["Neon", "Ostatni", "Mroczny", "Szalony", "Kosmiczny", "Mały", "Złoty", "Cichy", "Wielki", "Dziki",
           "Zagubiony", "Lodowy", "Ognisty", "Senny", "Stalowy", "Tajemniczy"]
TITLE_B = ["Rycerz", "Lis", "Pilot", "Robot", "Ogród", "Zamek", "Wyścig", "Labirynt", "Smok", "Kot", "Detektyw",
           "Statek", "Las", "Rytm", "Bastion", "Duch"]


def title_for(seed: int) -> str:
    rng = Lcg(seed + 11)
    return TITLE_A[rng.next(len(TITLE_A))] + " " + TITLE_B[rng.next(len(TITLE_B))]


def npc_release(slot: int) -> dict:
    rng = Lcg(slot * 2654435 + 99)
    studio, kind = NPC_STUDIOS[rng.next(len(NPC_STUDIOS))]
    genres = GAME_GENRES if kind == "game" else ANIM_GENRES
    genre = genres[rng.next(len(genres))][0]
    scope = SCOPE_IDS[rng.next(3)]
    q = {a: float(35 + rng.next(60)) for a, _, _ in AREAS[kind]}
    seed = (slot * 7477 + 13) % 2147483647
    bugs = float(rng.next(30)) / 10.0
    weighted = sum(q[a] * w / 100.0 for a, _, w in AREAS[kind])
    score = int(max(1.0, min(99.0, 20.0 + 0.8 * weighted + SCOPES[scope]["bonus"] - min(40.0, bugs * 3.0))))
    price = 0 if kind == "anim" else [0, 499, 999, 1499, 1999, 2999][rng.next(6)]
    return {"id": -slot, "npc": True, "kind": kind, "title": title_for(seed), "studio": studio, "genre": genre,
            "scope": scope, "score": score, "price_cents": price, "released_min": float(slot * NPC_SLOT_MIN),
            "spec": {"seed": seed, "kind": kind, "genre": genre, "scope": scope, "q": q, "progress": 1.0, "bugs": bugs}}


def npc_catalog(now_min: float) -> list[dict]:
    last = int(now_min // NPC_SLOT_MIN)
    return [npc_release(s) for s in range(last, max(-1, last - NPC_SHOWN), -1)]
