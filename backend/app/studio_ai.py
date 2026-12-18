"""AI studia: gracz opisuje grę albo film, a serwer składa projekt w silniku VX.

Jak to działa (bezpiecznie dla telefonów graczy):
1. Z opisu powstaje „projekt” – słownik z liczbami, kolorami i tekstami (design). Robi go lokalny model językowy
   (Ollama na komputerze z serwerem; wystarczy mały, np. qwen2.5:3b) z wymuszonym schematem JSON, a bez modelu –
   prosty analizator słów kluczowych (działa zawsze, także w trybie offline w telefonie).
2. Design jest czyszczony: tylko znane pola, liczby w zakresach, kolory #rrggbb, krótkie napisy.
3. Grę składa szablon silnika VX (engine/assets/vx/szablony/<szablon>.vx, przetestowany w CI) + design zapisany jako
   napis JSON (`CONFIG = json.loads("...")`). Tekst od modelu nigdy nie staje się kodem – to tylko dane.

Ten sam skład robi telefon offline (local/StudioAi.kt) z szablonów w APK.
"""
from __future__ import annotations

import json
import os
import re
import threading
import time
import urllib.request
from pathlib import Path

TEMPLATE_DIR = Path(os.environ.get("VE_VX_TEMPLATES") or Path(__file__).resolve().parents[2] / "engine" / "assets" / "vx" / "szablony")

GAME_TEMPLATES = {"platformer": "platformer", "shooter": "shooter", "racing": "racing", "puzzle": "puzzle",
                  "tower": "tower", "dungeon": "dungeon", "rhythm": "rhythm"}
HEADER = "import json\nCONFIG = json.loads("
MAX_PROMPT = 600
PLACES = ["forest", "city", "space", "beach", "home", "castle", "night", "snow"]
ACTIONS = ["talk", "walk", "run", "jump", "dance", "wave", "surprise", "fall", "idle"]
CAMERAS = ["wide", "close", "orbit", "low"]
KINDS = ["kid", "animal", "robot"]
HEX = re.compile(r"^#[0-9a-fA-F]{6}$")
TEXT_BAD = re.compile(r"[\x00-\x1f\x7f<>{}\[\]\\`$]")

# Motywy (słowa w opisie → kolory i miejsce)
THEMES = [
    (("kosm", "gwiazd", "planet", "space", "rakiet", "galakt", "ufo"), "space",
     {"bg": "#070b1a", "sky": "#0b1230", "sky2": "#36406b", "main": "#4fc3f7", "accent": "#ffd54f", "enemy": "#ef5350", "ground": "#4b4f63"}),
    (("las", "drzew", "forest", "lis", "grzyb", "przyrod"), "forest",
     {"bg": "#13241a", "sky": "#5aa0e6", "sky2": "#d8ecd0", "main": "#ff7043", "accent": "#ffd54f", "enemy": "#8e24aa", "ground": "#6d9f58"}),
    (("miast", "ulic", "city", "neon", "cyber"), "city",
     {"bg": "#14121f", "sky": "#7fa7d6", "sky2": "#e9eef5", "main": "#00e5ff", "accent": "#ff4081", "enemy": "#ffab00", "ground": "#8c8f96"}),
    (("plaż", "morz", "ocean", "wysp", "beach", "pirat", "wod"), "beach",
     {"bg": "#062a3a", "sky": "#4fb3ff", "sky2": "#fff3d6", "main": "#ff8a65", "accent": "#ffee58", "enemy": "#26a69a", "ground": "#e8d39b"}),
    (("zim", "śnieg", "snieg", "lód", "lod", "snow", "ice", "mróz"), "snow",
     {"bg": "#0d1b2a", "sky": "#9cc3e6", "sky2": "#f5fbff", "main": "#1e88e5", "accent": "#e1f5fe", "enemy": "#d81b60", "ground": "#f2f6fa"}),
    (("zamek", "zamk", "rycer", "smok", "castle", "król", "krol", "magi", "czarodz"), "castle",
     {"bg": "#1a1330", "sky": "#6d6fb0", "sky2": "#e2d6f0", "main": "#ffca28", "accent": "#ce93d8", "enemy": "#e53935", "ground": "#7d7f86"}),
    (("noc", "ciemn", "horror", "duch", "straszn", "night", "zombi"), "night",
     {"bg": "#05070d", "sky": "#0b1230", "sky2": "#36406b", "main": "#b2ff59", "accent": "#ffab40", "enemy": "#ff1744", "ground": "#2f4a3a"}),
    (("dom", "kuchn", "pokój", "pokoj", "szkoł", "szkol", "home"), "home",
     {"bg": "#2a1d14", "sky": "#c9a27e", "sky2": "#f3e3cf", "main": "#42a5f5", "accent": "#ffd54f", "enemy": "#ef5350", "ground": "#a47552"}),
    (("lawa", "ogień", "ogien", "wulkan", "piekł", "fire", "lava"), "night",
     {"bg": "#1a0800", "sky": "#5d1a0b", "sky2": "#ff8a50", "main": "#ffd54f", "accent": "#ff6d00", "enemy": "#b71c1c", "ground": "#4e342e"}),
    (("cukier", "słodk", "slodk", "candy", "tęcz", "tecz", "jednoroż"), "home",
     {"bg": "#2b1030", "sky": "#f48fb1", "sky2": "#fff0f6", "main": "#ec407a", "accent": "#80deea", "enemy": "#7e57c2", "ground": "#f8bbd0"}),
]
DEFAULT_THEME = ("forest", THEMES[1][2])
NAMES_KIND = [(("robot", "android", "maszyn"), "robot"), (("lis", "kot", "pies", "zając", "zajac", "miś", "mis", "smok", "ptak", "żab", "zab", "mysz", "wilk"), "animal")]


def _lc(s: str) -> str:
    return s.lower()


def _clean_text(s, n: int) -> str:
    s = TEXT_BAD.sub("", str(s or "")).strip()
    return s[:n]


def _num(v, lo, hi, default):
    try:
        x = int(round(float(v)))
    except (TypeError, ValueError):
        return default
    return max(lo, min(hi, x))


def _color(v, default: str) -> str:
    return v if isinstance(v, str) and HEX.match(v) else default


def theme_of(prompt: str):
    p = _lc(prompt)
    for words, place, pal in THEMES:
        if any(w in p for w in words):
            return place, pal
    return DEFAULT_THEME


def _level_from(p: str, base: int) -> int:
    if any(w in p for w in ("bardzo trudn", "hardcore", "ekstremaln", "piekielnie trudn")):
        return 5
    if any(w in p for w in ("trudn", "wyzwan", "hard")):
        return 4
    if any(w in p for w in ("łatw", "latw", "prost", "dla dzieci", "spokojn", "easy")):
        return 2
    return base


def _speed_from(p: str) -> int:
    if any(w in p for w in ("bardzo szybk", "turbo", "błyskawic")):
        return 5
    if any(w in p for w in ("szybk", "dynamiczn", "fast")):
        return 4
    if any(w in p for w in ("woln", "spokojn", "relaks", "slow")):
        return 2
    return 3


UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZĄĆĘŁŃÓŚŹŻ"
WORD_RE = re.compile(r"[A-Za-zĄĆĘŁŃÓŚŹŻąćęłńóśźż]+|[.!?]")


def _names_from(prompt: str) -> list[str]:
    """Imiona z opisu: słowa z wielkiej litery, które nie zaczynają zdania (bez wyrażeń \\b – tak samo w Kotlinie)."""
    out = []
    start = True
    for tok in WORD_RE.findall(prompt):
        if tok in ".!?":
            start = True
            continue
        if not start and 3 <= len(tok) <= 15 and tok[0] in UPPER and tok[1:] == tok[1:].lower() and tok not in out:
            out.append(tok)
        start = False
    return out[:3]


def heuristic_design(kind: str, genre: str, prompt: str, title: str, seed: int) -> dict:
    """Projekt bez modelu: motyw, trudność, tempo, długość z opisu. Ten sam algorytm jest w telefonie (StudioAi.kt)."""
    p = _lc(prompt)
    place, pal = theme_of(prompt)
    d = {"title": title, "intro": _clean_text(prompt, 90), "palette": dict(pal), "difficulty": _level_from(p, 3),
         "speed": _speed_from(p), "seed": seed, "place": place}
    if any(w in p for w in ("dług", "dlug", "dużo poziom", "duzo poziom", "epick")):
        d["levels"] = 5
    elif any(w in p for w in ("krótk", "krotk", "mini", "szybka partia")):
        d["levels"] = 2
    else:
        d["levels"] = 3
    if kind == "anim":
        d["cast"], d["shots"] = _story(prompt, place, seed)
    return d


def _story(prompt: str, place: str, seed: int):
    names = _names_from(prompt)
    p = _lc(prompt)
    kind0 = "kid"
    for words, k in NAMES_KIND:
        if any(w in p for w in words):
            kind0 = k
            break
    hero = names[0] if names else {"robot": "Robo", "animal": "Futrzak", "kid": "Ala"}[kind0]
    friend = names[1] if len(names) > 1 else ("Bzyk" if kind0 != "robot" else "Iskra")
    cast = [{"name": hero, "color": "#ff7043" if kind0 == "animal" else "#42a5f5", "kind": kind0},
            {"name": friend, "color": "#90a4ae" if kind0 == "robot" else "#ffd54f", "kind": "robot" if kind0 == "robot" else "animal"}]
    goal = _clean_text(prompt, 60) or "wielka przygoda"
    other = PLACES[(seed // 7) % len(PLACES)]
    if other == place:
        other = PLACES[(PLACES.index(place) + 3) % len(PLACES)]
    shots = [
        {"place": place, "who": 0, "line": f"Cześć, jestem {hero}! Dziś zaczyna się coś niezwykłego.", "action": "wave", "camera": "wide"},
        {"place": place, "who": 1, "line": f"{hero}, słyszałeś? {goal[:1].upper() + goal[1:]}!", "action": "jump", "camera": "close"},
        {"place": place, "who": 0, "line": "To brzmi jak zadanie dla nas. Ruszamy!", "action": "walk", "camera": "low"},
        {"place": other, "who": 1, "line": "Uważaj, tu jest dziwnie… i trochę strasznie.", "action": "surprise", "camera": "orbit"},
        {"place": other, "who": 0, "line": "Nie ma się czego bać, jesteśmy razem.", "action": "talk", "camera": "close"},
        {"place": other, "who": 1, "line": "Udało się! Wiedziałem, że damy radę.", "action": "dance", "camera": "wide"},
        {"place": place, "who": 0, "line": "Wracamy do domu – ale to dopiero początek.", "action": "walk", "camera": "wide"},
    ]
    return cast, shots


# ------------------------------------------------------------------ model językowy

def llm_info() -> dict:
    url = os.environ.get("VE_AI_URL") or os.environ.get("VE_OLLAMA_URL") or ""
    return {"llm": bool(url), "model": os.environ.get("VE_AI_MODEL") or os.environ.get("VE_OLLAMA_MODEL") or "qwen2.5:3b"}


def _schema(kind: str) -> dict:
    pal = {"type": "object", "properties": {k: {"type": "string"} for k in ("bg", "sky", "main", "accent", "enemy", "ground")}}
    props = {"title": {"type": "string"}, "intro": {"type": "string"}, "place": {"type": "string", "enum": PLACES},
             "difficulty": {"type": "integer"}, "speed": {"type": "integer"}, "levels": {"type": "integer"}, "palette": pal}
    req = ["title", "intro", "place", "difficulty", "speed"]
    if kind == "anim":
        props["cast"] = {"type": "array", "items": {"type": "object", "properties": {
            "name": {"type": "string"}, "color": {"type": "string"}, "kind": {"type": "string", "enum": KINDS}}, "required": ["name", "kind"]}}
        props["shots"] = {"type": "array", "items": {"type": "object", "properties": {
            "place": {"type": "string", "enum": PLACES}, "who": {"type": "integer"}, "line": {"type": "string"},
            "action": {"type": "string", "enum": ACTIONS}, "camera": {"type": "string", "enum": CAMERAS}},
            "required": ["place", "who", "line", "action", "camera"]}}
        req += ["cast", "shots"]
    else:
        props["enemy_names"] = {"type": "array", "items": {"type": "string"}}
    return {"type": "object", "properties": props, "required": req}


def _prompt(kind: str, genre: str, prompt: str, title: str) -> str:
    what = "krótkiego filmu animowanego 3D" if kind == "anim" else f"gry ({genre})"
    extra = ("Wymyśl 2–3 postacie (cast: name, kind: kid/animal/robot, color #rrggbb) i 6–10 ujęć (shots): każde ma "
             "place, who (numer postaci od 0), line (kwestia po polsku, max 120 znaków), action, camera. "
             "Historia ma mieć początek, problem i szczęśliwe zakończenie.") if kind == "anim" else \
        "Dobierz trudność (difficulty 1–5), tempo (speed 1–5), liczbę poziomów (levels 1–5) i nazwy wrogów (enemy_names)."
    return (f"Projektujesz {what} na podstawie opisu gracza. Tytuł: „{title}”. Opis: „{prompt}”.\n"
            f"Odpowiedz wyłącznie JSON. Podaj: title, intro (1 zdanie po polsku, max 80 znaków), place (jedno z: {', '.join(PLACES)}), "
            f"palette (bg, sky, main, accent, enemy, ground jako #rrggbb pasujące do klimatu). {extra}")


def llm_design(kind: str, genre: str, prompt: str, title: str, timeout: float = 120) -> dict | None:
    info = llm_info()
    url = os.environ.get("VE_AI_URL") or os.environ.get("VE_OLLAMA_URL")
    if not url:
        return None
    body = {"model": info["model"], "stream": False, "format": _schema(kind),
            "messages": [{"role": "user", "content": _prompt(kind, genre, prompt, title)}],
            "options": {"temperature": 0.8, "num_predict": 1400}}
    try:
        req = urllib.request.Request(url.rstrip("/") + "/api/chat", method="POST", data=json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            data = json.loads(resp.read(1 << 20))
        text = (data.get("message") or {}).get("content") or data.get("response") or ""
        d = json.loads(text)
        return d if isinstance(d, dict) else None
    except Exception:
        return None


# ------------------------------------------------------------------ czyszczenie i skład

def sanitize(kind: str, genre: str, d: dict, base: dict) -> dict:
    """Łączy projekt od modelu z bazowym (heurystyka): tylko znane pola, wartości w zakresach."""
    out = dict(base)
    out["title"] = base["title"]                      # tytuł zostaje ten z projektu studia
    if isinstance(d.get("intro"), str) and d["intro"].strip():
        out["intro"] = _clean_text(d["intro"], 90)
    if d.get("place") in PLACES:
        out["place"] = d["place"]
    out["difficulty"] = _num(d.get("difficulty"), 1, 5, base["difficulty"])
    out["speed"] = _num(d.get("speed"), 1, 5, base["speed"])
    out["levels"] = _num(d.get("levels"), 1, 5, base.get("levels", 3))
    pal = dict(base["palette"])
    for k, v in (d.get("palette") or {}).items() if isinstance(d.get("palette"), dict) else []:
        if k in pal:
            pal[k] = _color(v, pal[k])
    out["palette"] = pal
    if kind == "game":
        names = [_clean_text(n, 20) for n in (d.get("enemy_names") or []) if isinstance(n, str) and n.strip()][:3]
        if names:
            out["enemy_names"] = names
    else:
        cast = []
        for c in (d.get("cast") or [])[:3]:
            if isinstance(c, dict) and isinstance(c.get("name"), str) and c["name"].strip():
                cast.append({"name": _clean_text(c["name"], 16), "color": _color(c.get("color"), "#42a5f5"),
                             "kind": c.get("kind") if c.get("kind") in KINDS else "kid"})
        shots = []
        for s in (d.get("shots") or [])[:12]:
            if not isinstance(s, dict):
                continue
            line = _clean_text(s.get("line"), 140)
            if not line:
                continue
            shots.append({"place": s.get("place") if s.get("place") in PLACES else out["place"],
                          "who": _num(s.get("who"), 0, 2, 0), "line": line,
                          "action": s.get("action") if s.get("action") in ACTIONS else "talk",
                          "camera": s.get("camera") if s.get("camera") in CAMERAS else "wide"})
        for sh in shots:
            sh["who"] = min(sh["who"], max(0, len(cast or base.get("cast", [])) - 1))
        if len(cast) >= 1 and len(shots) >= 3:
            out["cast"] = cast
            out["shots"] = shots
    return out


def template_for(kind: str, genre: str) -> str:
    return "film" if kind == "anim" else GAME_TEMPLATES.get(genre, "platformer")


def assemble(template: str, design: dict, extra: dict | None = None) -> str:
    """Pełny skrypt gry/filmu: CONFIG (dane) + wspólna część + szablon."""
    cfg = dict(design)
    if extra:
        cfg.update(extra)
    try:
        common = (TEMPLATE_DIR / "wspolne.vx").read_text(encoding="utf-8")
        body = (TEMPLATE_DIR / f"{template}.vx").read_text(encoding="utf-8")
    except OSError:
        raise RuntimeError(f"Brak szablonów silnika VX w {TEMPLATE_DIR} (ustaw VE_VX_TEMPLATES)")
    return HEADER + json.dumps(json.dumps(cfg, ensure_ascii=True)) + ")\n" + common + "\n" + body


def quality_extra(spec: dict, studio_name: str) -> dict:
    """Jakość działów, błędy i postęp z projektu studia – wpływają na wygląd i „poluzowanie” gry."""
    return {"q": spec.get("q", {}), "bugs": spec.get("bugs", 0), "progress": spec.get("progress", 1), "studio": studio_name}


def build(kind: str, genre: str, prompt: str, title: str, seed: int, use_llm: bool = True) -> tuple[dict, str]:
    """Zwraca (design, źródło: "ai" albo "auto")."""
    base = heuristic_design(kind, genre, prompt, title, seed)
    if use_llm:
        d = llm_design(kind, genre, prompt, title)
        if d:
            return sanitize(kind, genre, d, base), "ai"
    return base, "auto"


# ------------------------------------------------------------------ zadania w tle (model może myśleć dłużej)

_lock = threading.Lock()
_running: dict[int, float] = {}


def start_job(account_id: int, fn) -> bool:
    """Jedno zadanie AI na gracza naraz; wynik zapisuje fn (sama otwiera transakcję)."""
    with _lock:
        t = _running.get(account_id)
        if t and time.time() - t < 600:
            return False
        _running[account_id] = time.time()

    def run():
        try:
            fn()
        finally:
            with _lock:
                _running.pop(account_id, None)
    threading.Thread(target=run, daemon=True, name=f"studio-ai-{account_id}").start()
    return True


def busy(account_id: int) -> bool:
    with _lock:
        t = _running.get(account_id)
        return bool(t and time.time() - t < 600)
