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

LANGS = ("pl", "en", "de", "es", "fr")
LANG_NAMES = {"pl": "Polish", "en": "English", "de": "German", "es": "Spanish", "fr": "French"}
UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZĄĆĘŁŃÓŚŹŻÄÖÜÁÉÍÓÚÑÀÂÇÈÊËÎÏÔÙÛŒ"
WORD_RE = re.compile(r"[A-Za-zĄĆĘŁŃÓŚŹŻąćęłńóśźżÄÖÜäöüßÁÉÍÓÚÑáéíóúñÀÂÇÈÊËÎÏÔÙÛŒàâçèêëîïôùûœ]+|[.!?]")
_data: dict | None = None


def data() -> dict:
    """Słowa kluczowe, motywy, imiona i historia w kilku językach – wspólne z telefonem (ai_dane.json)."""
    global _data
    if _data is None:
        _data = json.loads((TEMPLATE_DIR / "ai_dane.json").read_text(encoding="utf-8"))
    return _data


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


def lang_of(v) -> str:
    return v if v in LANGS else "en"


def theme_of(prompt: str):
    p = _lc(prompt)
    d = data()
    keys = d["palette_keys"]
    for t in d["themes"]:
        if any(w in p for w in t["words"]):
            return t["place"], dict(zip(keys, t["palette"]))
    t = d["themes"][d["default_theme"]]
    return t["place"], dict(zip(keys, t["palette"]))


def _graded(p: str, table: list, default: int) -> int:
    for value, words in table:
        if any(w in p for w in words):
            return value
    return default


def _names_from(prompt: str) -> list[str]:
    """Imiona z opisu: słowa z wielkiej litery, które nie zaczynają zdania (bez wyrażeń \\b – tak samo w Kotlinie)."""
    out = []
    start = True
    prev = ""
    articles = set(data()["articles"])
    for tok in WORD_RE.findall(prompt):
        if tok in ".!?":
            start = True
            continue
        if not start and prev not in articles and 3 <= len(tok) <= 15 and tok[0] in UPPER and tok[1:] == tok[1:].lower() and tok not in out:
            out.append(tok)                     # po rodzajniku to rzeczownik (niemiecki pisze je wielką literą), nie imię
        start = False
        prev = tok.lower()
    return out[:3]


def heuristic_design(kind: str, genre: str, prompt: str, title: str, seed: int, lang: str = "en") -> dict:
    """Projekt bez modelu: motyw, trudność, tempo, długość z opisu. Ten sam algorytm jest w telefonie (StudioAi.kt)."""
    lang = lang_of(lang)
    p = _lc(prompt)
    place, pal = theme_of(prompt)
    d = data()
    out = {"title": title, "intro": _clean_text(prompt, 90), "palette": pal, "difficulty": _graded(p, d["difficulty"], 3),
           "speed": _graded(p, d["speed"], 3), "seed": seed, "place": place, "lang": lang,
           "levels": _graded(p, d["length"], 3)}
    if kind == "anim":
        out["cast"], out["shots"] = _story(prompt, place, seed, lang)
    return out


def _story(prompt: str, place: str, seed: int, lang: str):
    d = data()
    names = _names_from(prompt)
    p = _lc(prompt)
    kind0 = "kid"
    for k, words in d["kinds"]:
        if any(w in p for w in words):
            kind0 = k
            break
    nm = d["names"][lang]
    hero = names[0] if names else nm[kind0]
    friend = names[1] if len(names) > 1 else (nm["friend"] if kind0 != "robot" else nm["friend_robot"])
    cast = [{"name": hero, "color": "#ff7043" if kind0 == "animal" else "#42a5f5", "kind": kind0},
            {"name": friend, "color": "#90a4ae" if kind0 == "robot" else "#ffd54f", "kind": "robot" if kind0 == "robot" else "animal"}]
    goal = _clean_text(prompt, 60) or nm["goal"]
    goal = goal[:1].upper() + goal[1:]
    places = d["places"] if "places" in d else PLACES
    other = places[(seed // 7) % len(places)]
    if other == place:
        other = places[(places.index(place) + 3) % len(places)]
    lines = [ln.replace("{hero}", hero).replace("{goal}", goal) for ln in d["story"][lang]]
    plan = [(place, 0, "wave", "wide"), (place, 1, "jump", "close"), (place, 0, "walk", "low"), (other, 1, "surprise", "orbit"),
            (other, 0, "talk", "close"), (other, 1, "dance", "wide"), (place, 0, "walk", "wide")]
    shots = [{"place": pl, "who": who, "line": lines[i], "action": act, "camera": cam} for i, (pl, who, act, cam) in enumerate(plan)]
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


def _prompt(kind: str, genre: str, prompt: str, title: str, lang: str) -> str:
    language = LANG_NAMES[lang_of(lang)]
    what = "a short 3D animated film" if kind == "anim" else f"a {genre} video game"
    extra = ("Invent 2-3 characters (cast: name, kind: kid/animal/robot, color #rrggbb) and 6-10 shots: each has place, "
             "who (character index from 0), line (dialogue, max 120 characters), action, camera. "
             "The story needs a beginning, a problem and a happy ending.") if kind == "anim" else \
        "Choose difficulty (1-5), speed (1-5), levels (1-5) and enemy_names (up to 3)."
    return (f"You design {what} from the player's description. Title: \"{title}\". Description: \"{prompt}\".\n"
            f"Answer with JSON only. Give: title, intro (one sentence, max 80 characters), place (one of: {', '.join(PLACES)}), "
            f"palette (bg, sky, main, accent, enemy, ground as #rrggbb matching the mood). {extra}\n"
            f"Write every text for players (intro, names, dialogue lines, enemy names) in {language}.")


def llm_design(kind: str, genre: str, prompt: str, title: str, lang: str = "en", timeout: float = 120) -> dict | None:
    info = llm_info()
    url = os.environ.get("VE_AI_URL") or os.environ.get("VE_OLLAMA_URL")
    if not url:
        return None
    body = {"model": info["model"], "stream": False, "format": _schema(kind),
            "messages": [{"role": "user", "content": _prompt(kind, genre, prompt, title, lang)}],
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


def build(kind: str, genre: str, prompt: str, title: str, seed: int, use_llm: bool = True, lang: str = "en") -> tuple[dict, str]:
    """Zwraca (design, źródło: "ai" albo "auto")."""
    base = heuristic_design(kind, genre, prompt, title, seed, lang)
    if use_llm:
        d = llm_design(kind, genre, prompt, title, lang)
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
