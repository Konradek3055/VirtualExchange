"""Studia gier i animacji na serwerze: baza, przelewy, lista wydanych gier, oceny graczy.

Logika godziny jest w studio_core.py (wspólna z telefonem). Tu: zapis stanu, pensje do gospodarstw,
przychody od gospodarstw, zakupy gier między graczami (cena idzie do autora, 30% prowizji do gospodarstw),
oceny 1–5 tylko od kupujących i opcjonalne „AI tekstów” (Ollama na komputerze z serwerem, za darmo).

Bezpieczeństwo: gracz nie przesyła żadnego kodu – tylko nazwę, gatunek, skalę i cenę; tytuł jest czyszczony.
Grę buduje aplikacja z liczb (spec), więc nic z serwera nie uruchamia się na telefonie jako program.
"""
from __future__ import annotations

import json
import os
import re
import urllib.request

from fastapi import HTTPException

from . import studio_ai
from . import studio_core as core
from .db import connect, transaction
from .engine import get_balance

TITLE_RE = re.compile(r"[^0-9A-Za-zĄĆĘŁŃÓŚŹŻąćęłńóśźż .,!?:'&+\-]")


def init_tables(db) -> None:
    db.executescript("""
    CREATE TABLE IF NOT EXISTS studios(account_id INTEGER PRIMARY KEY, state TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS studio_store(
        id INTEGER PRIMARY KEY AUTOINCREMENT, account_id INTEGER NOT NULL, release_id INTEGER NOT NULL,
        kind TEXT NOT NULL, title TEXT NOT NULL, studio TEXT NOT NULL, genre TEXT NOT NULL, scope TEXT NOT NULL,
        score INTEGER NOT NULL, price_cents INTEGER NOT NULL, spec TEXT NOT NULL, about TEXT NOT NULL DEFAULT '',
        released_min REAL NOT NULL, rating_sum INTEGER NOT NULL DEFAULT 0, rating_n INTEGER NOT NULL DEFAULT 0,
        sales INTEGER NOT NULL DEFAULT 0, plays INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS studio_owned(
        store_id INTEGER NOT NULL, account_id INTEGER NOT NULL, stars INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY(store_id, account_id)
    );
    """)


def clean_title(raw) -> str:
    t = TITLE_RE.sub("", str(raw or "")).strip()
    t = re.sub(r"\s+", " ", t)[:40]
    if len(t) < 2:
        raise HTTPException(400, "Podaj nazwę (2–40 znaków: litery, cyfry, spacje)")
    return t


def _now() -> float:
    from . import mining
    with connect() as db:
        mining.init_tables(db)
        return mining._game_minutes(db)


def _load(db, account_id: int) -> dict | None:
    row = db.execute("SELECT state FROM studios WHERE account_id=?", (account_id,)).fetchone()
    return json.loads(row["state"]) if row else None


def _save(db, account_id: int, st: dict) -> None:
    db.execute("INSERT INTO studios(account_id,state) VALUES(?,?) ON CONFLICT(account_id) DO UPDATE SET state=excluded.state",
               (account_id, json.dumps(st)))


def _cash_cents(db, account_id: int) -> int:
    return int(get_balance(db, account_id, "USD")[0] * 100)


def _pay(db, src: int, dst: int, cents: int) -> int:
    from . import mining
    return int(mining._pay_cents(db, src, dst, cents) * 100)


def _households(db) -> int:
    from . import production
    return production.households(db)


# ------------------------------------------------------------------ godzina gry (z mining.step)

def step(db, hours: float, now_min: float, label: str) -> None:
    init_tables(db)
    hh = None
    rows = db.execute("SELECT s.account_id, s.state FROM studios s JOIN accounts a ON a.id=s.account_id WHERE a.banned=0").fetchall()
    for row in rows:
        acc = row["account_id"]
        st = json.loads(row["state"])
        if hh is None:
            hh = _households(db)
        wages, income = core.step(st, hours, now_min, _cash_cents(db, acc))
        if wages:
            _pay(db, acc, hh, wages)
        if income:
            got = _pay(db, hh, acc, income)
            if got < income:
                st["earned_cents"] -= income - got
        for r in st["released"]:
            if r.get("store_id"):
                db.execute("UPDATE studio_store SET sales=? WHERE id=?", (int(r["units"]) + r["player_sales"], r["store_id"]))
        _save(db, acc, st)


# ------------------------------------------------------------------ widok

def _staff_view(st: dict) -> list[dict]:
    return [{**e, "skill": round(e["skill"], 1), "role_label": dict(core.ROLES)[e["role"]]} for e in st["staff"]]


def _project_view(st: dict, p: dict) -> dict:
    q = core.quality(p)
    team = [e["id"] for e in st["staff"] if e["project"] == p["id"]]
    return {"id": p["id"], "kind": p["kind"], "genre": p["genre"], "scope": p["scope"], "title": p["title"],
            "progress": round(core.progress(p), 4), "score": core.score_of(p), "team": team,
            "bugs": round(p["bugs"], 1),
            "script": p.get("script", ""),
            "ai": {k: v for k, v in (p.get("ai") or {}).items() if k in ("status", "source", "prompt", "error", "template")},
            "areas": [{"id": a, "role": r, "need": p["need"][a], "done": round(p["done"][a], 1), "q": round(q[a], 1)}
                      for a, r, _ in core.AREAS[p["kind"]]],
            "offers": core.publisher_offers(p) if core.progress(p) >= 0.6 else []}


def _released_view(r: dict) -> dict:
    out = {k: v for k, v in r.items() if k != "spec"}
    out["effective"] = round(core.effective_score(r), 1)
    out["units"] = int(r["units"])
    out["views"] = int(r["views"])
    out["fans"] = int(r["fans"])
    out["heat"] = round(r["heat"], 3)
    out["spec"] = r["spec"]
    return out


def catalog() -> dict:
    return {"roles": [{"id": i, "name": n} for i, n in core.ROLES],
            "game_genres": [{"id": i, "name": n} for i, n in core.GAME_GENRES],
            "anim_genres": [{"id": i, "name": n} for i, n in core.ANIM_GENRES],
            "scopes": [{"id": i, "name": core.SCOPES[i]["label"], "anim_name": core.ANIM_SCOPE_LABEL[i],
                        "work": core.SCOPES[i]["work"]} for i in core.SCOPE_IDS],
            "levels": core.LEVELS, "found_cost": core.FOUND_COST,
            "merch": [{"id": m[0], "name": m[1], "cost": m[2], "price": m[3]} for m in core.MERCH],
            "platforms": core.PLATFORMS, "ai_texts": bool(os.environ.get("VE_OLLAMA_URL")), "ai": studio_ai.llm_info()}


def view_state(st: dict | None) -> dict:
    out = {"catalog": catalog(), "studio": None}
    if st is None:
        return out
    lvl = core.level(st)
    nxt = core.LEVELS[st["level"] + 1] if st["level"] + 1 < len(core.LEVELS) else None
    out["studio"] = {
        "name": st["name"], "level": st["level"], "level_name": lvl["name"], "max_staff": lvl["staff"],
        "max_projects": lvl["projects"], "reach": lvl["reach"], "next_level": nxt, "strike": st["strike"],
        "earned_cents": st["earned_cents"], "wages_cents": st["wages_cents"], "merch_cents": st["merch_cents"],
        "wages_hour_cents": sum(e["wage_cents"] for e in st["staff"]),
        "staff": _staff_view(st), "candidates": st["candidates"],
        "projects": [_project_view(st, p) for p in st["projects"]],
        "released": [_released_view(r) for r in st["released"]],
        "merch": st["merch"], "events": st["events"],
        "fans": int(sum(r["fans"] for r in st["released"])),
    }
    return out


def view(account_id: int) -> dict:
    now = _now()
    with transaction() as db:
        init_tables(db)
        st = _load(db, account_id)
        if st is not None:
            core.refresh_candidates(st, now)
            _save(db, account_id, st)
        return view_state(st)


# ------------------------------------------------------------------ akcje

def _int(body: dict, key: str, lo: int, hi: int) -> int:
    try:
        v = int(body.get(key))
    except (TypeError, ValueError):
        raise HTTPException(400, f"Brak liczby: {key}")
    if v < lo or v > hi:
        raise HTTPException(400, f"Wartość {key} poza zakresem {lo}–{hi}")
    return v


def apply(st: dict | None, op: str, body: dict, now: float, cash_cents: int) -> tuple[dict, int, int, str]:
    """Akcja na stanie (wspólna logika walidacji). Zwraca (stan, płatność gracza do gospodarstw w centach,
    wpływ od gospodarstw w centach, komunikat)."""
    if op == "found":
        if st is not None:
            raise HTTPException(400, "Masz już studio")
        if cash_cents < core.FOUND_COST:
            raise HTTPException(400, "Za mało pieniędzy na założenie studia (20 000 USD)")
        name = clean_title(body.get("name"))
        seed = abs(hash(name)) % 2147483647 if body.get("seed") is None else int(body["seed"])
        st = core.new_state(seed, name, now)
        core.refresh_candidates(st, now)
        core.event(st, "", f"Założono studio „{name}”.", "good")
        return st, core.FOUND_COST, 0, "Studio założone"
    if st is None:
        raise HTTPException(400, "Najpierw załóż studio")
    lvl = core.level(st)
    if op == "hire":
        cid = _int(body, "cid", 0, 10**9)
        cand = next((c for c in st["candidates"] if c["cid"] == cid), None)
        if cand is None:
            raise HTTPException(400, "Ten kandydat już szuka gdzie indziej")
        if len(st["staff"]) >= lvl["staff"]:
            raise HTTPException(400, f"Limit pracowników: {lvl['staff']} (rozwiń studio)")
        core.hire(st, cid)
        core.event(st, "", f"Zatrudniono: {cand['name']} ({dict(core.ROLES)[cand['role']]}).")
        return st, 0, 0, "Zatrudniono"
    if op == "fire":
        eid = _int(body, "id", 0, 10**9)
        e = next((e for e in st["staff"] if e["id"] == eid), None)
        if e is None:
            raise HTTPException(404, "Nie ma takiego pracownika")
        st["staff"] = [x for x in st["staff"] if x["id"] != eid]
        core.event(st, "", f"{e['name']} odchodzi ze studia.")
        return st, 0, 0, "Zwolniono"
    if op == "assign":
        eid = _int(body, "id", 0, 10**9)
        pid = _int(body, "project", 0, 10**9)
        e = next((e for e in st["staff"] if e["id"] == eid), None)
        if e is None:
            raise HTTPException(404, "Nie ma takiego pracownika")
        if pid and not any(p["id"] == pid for p in st["projects"]):
            raise HTTPException(404, "Nie ma takiego projektu")
        e["project"] = pid
        return st, 0, 0, "Przydzielono" if pid else "Pracownik bez projektu"
    if op == "new_project":
        kind = body.get("kind")
        if kind not in core.AREAS:
            raise HTTPException(400, "Rodzaj: game albo anim")
        genres = core.GAME_GENRES if kind == "game" else core.ANIM_GENRES
        genre = body.get("genre")
        if genre not in [g[0] for g in genres]:
            raise HTTPException(400, "Nieznany gatunek")
        scope = body.get("scope")
        if scope not in core.SCOPES:
            raise HTTPException(400, "Skala: small, medium albo large")
        if len(st["projects"]) >= lvl["projects"]:
            raise HTTPException(400, f"Limit projektów naraz: {lvl['projects']} (rozwiń studio)")
        title = clean_title(body.get("title"))
        p = core.new_project(st, kind, genre, scope, title, now)
        core.event(st, "", f"Start projektu „{title}”.")
        return st, 0, 0, f"Projekt „{p['title']}” rozpoczęty"
    if op == "cancel_project":
        pid = _int(body, "id", 0, 10**9)
        if not any(p["id"] == pid for p in st["projects"]):
            raise HTTPException(404, "Nie ma takiego projektu")
        st["projects"] = [p for p in st["projects"] if p["id"] != pid]
        for e in st["staff"]:
            if e["project"] == pid:
                e["project"] = 0
        return st, 0, 0, "Projekt porzucony"
    if op == "release":
        pid = _int(body, "id", 0, 10**9)
        p = next((p for p in st["projects"] if p["id"] == pid), None)
        if p is None:
            raise HTTPException(404, "Nie ma takiego projektu")
        if core.progress(p) < 0.6:
            raise HTTPException(400, "Wydać można od 60% postępu (niedokończone obniża ocenę)")
        if not p.get("script", "").strip():
            raise HTTPException(400, "Najpierw zrób grę w silniku (AI studia albo edytor)" if p["kind"] == "game"
                                else "Najpierw zrób film w silniku (AI studia albo edytor)")
        if (p.get("ai") or {}).get("design"):
            # gra z AI: przy wydaniu dostaje aktualną jakość działów i błędy z projektu
            p["script"] = studio_ai.assemble(p["ai"]["template"], p["ai"]["design"], studio_ai.quality_extra(core.spec_of(p), st["name"]))
        how = str(body.get("how") or core.PLATFORMS[p["kind"]]["id"])
        allowed = [core.PLATFORMS[p["kind"]]["id"]] + [o["id"] for o in core.publisher_offers(p)]
        if how not in allowed:
            raise HTTPException(400, "Nieznana platforma albo wydawca")
        price = _int(body, "price_cents", 0, core.MAX_PRICE) if p["kind"] == "game" else 0
        r, advance = core.release(st, p, how, price, now)
        who = r["publisher"] or core.PLATFORMS[p["kind"]]["name"]
        core.event(st, "", f"Wydano „{r['title']}” ({who}) – ocena {r['score']}/100.", "good")
        return st, 0, advance, f"Wydano – ocena krytyków {r['score']}/100"
    if op == "merch":
        gid = _int(body, "game", 0, 10**9)
        kind = body.get("kind")
        m = next((m for m in core.MERCH if m[0] == kind), None)
        if m is None:
            raise HTTPException(400, "Nieznany rodzaj merchu")
        if not any(r["id"] == gid for r in st["released"]):
            raise HTTPException(404, "Merch tylko do wydanych produkcji")
        qty = _int(body, "qty", 10, core.MERCH_MAX)
        cost = qty * m[2]
        if cost > cash_cents:
            raise HTTPException(400, "Za mało pieniędzy na tę partię")
        line = next((x for x in st["merch"] if x["game"] == gid and x["kind"] == kind), None)
        if line is not None and line["stock"] + qty > core.MERCH_MAX:
            raise HTTPException(400, f"Magazyn mieści {core.MERCH_MAX} szt. jednego rodzaju")
        core.add_merch(st, gid, kind, qty)
        return st, cost, 0, f"Zamówiono {qty} szt. ({m[1].lower()})"
    if op == "ai_build":
        pid = _int(body, "id", 0, 10**9)
        p = next((p for p in st["projects"] if p["id"] == pid), None)
        if p is None:
            raise HTTPException(404, "Nie ma takiego projektu")
        prompt = studio_ai._clean_text(body.get("prompt"), studio_ai.MAX_PROMPT)
        if len(prompt) < 3:
            raise HTTPException(400, "Opisz grę albo film (kilka słów)")
        design, source = studio_ai.build(p["kind"], p["genre"], prompt, p["title"], p["seed"], use_llm=False,
                                         lang=studio_ai.lang_of(body.get("lang")))
        _set_ai(st, p, prompt, design, source)
        return st, 0, 0, ("Gra gotowa – zagraj w test albo dopracuj opis" if p["kind"] == "game"
                          else "Film gotowy – obejrzyj test albo dopracuj opis")
    if op == "set_script":
        pid = _int(body, "id", 0, 10**9)
        p = next((p for p in st["projects"] if p["id"] == pid), None)
        if p is None:
            raise HTTPException(404, "Nie ma takiego projektu")
        code = body.get("code")
        if not isinstance(code, str) or len(code.encode()) > core.MAX_SCRIPT:
            raise HTTPException(400, "Kod gry: napis do 64 KB")
        p["script"] = code.replace("\r\n", "\n")
        return st, 0, 0, "Kod gry zapisany" if code.strip() else "Kod gry usunięty"
    if op == "price":
        gid = _int(body, "game", 0, 10**9)
        r = next((r for r in st["released"] if r["id"] == gid), None)
        if r is None or r["kind"] != "game":
            raise HTTPException(404, "Nie ma takiej gry")
        r["price_cents"] = _int(body, "price_cents", 0, core.MAX_PRICE)
        return st, 0, 0, "Nowa cena ustawiona"
    if op == "upgrade":
        if st["level"] + 1 >= len(core.LEVELS):
            raise HTTPException(400, "Studio ma już najwyższy poziom")
        nxt = core.LEVELS[st["level"] + 1]
        if cash_cents < nxt["cost"]:
            raise HTTPException(400, "Za mało pieniędzy na rozwój studia")
        st["level"] += 1
        core.event(st, "", f"Studio awansuje: {nxt['name']}.", "good")
        return st, nxt["cost"], 0, f"Awans: {nxt['name']}"
    raise HTTPException(404, "Nieznana operacja studia")


def _set_ai(st: dict, p: dict, prompt: str, design: dict, source: str) -> None:
    tpl = studio_ai.template_for(p["kind"], p["genre"])
    p["script"] = studio_ai.assemble(tpl, design, studio_ai.quality_extra(core.spec_of(p), st["name"]))
    p["ai"] = {"status": "done", "source": source, "prompt": prompt, "template": tpl, "design": design,
               "builds": (p.get("ai") or {}).get("builds", 0) + 1}


def _ai_job(account_id: int, pid: int, prompt: str, lang: str = "en") -> None:
    """Zadanie w tle: model językowy projektuje, potem zapis do projektu (stan wczytany na nowo)."""
    with connect() as db:
        st = _load(db, account_id)
    p = next((p for p in (st or {}).get("projects", []) if p["id"] == pid), None)
    if p is None:
        return
    try:
        design, source = studio_ai.build(p["kind"], p["genre"], prompt, p["title"], p["seed"], use_llm=True, lang=lang)
        err = ""
    except Exception as e:                       # noqa: BLE001 – zadanie w tle nie może zabić serwera
        design, source, err = None, "", str(e)[:200]
    with transaction() as db:
        st = _load(db, account_id)
        p = next((p for p in (st or {}).get("projects", []) if p["id"] == pid), None)
        if p is None:
            return
        try:
            if design is None:
                raise RuntimeError(err or "AI nie odpowiedziało")
            _set_ai(st, p, prompt, design, source)
            core.event(st, "", f"AI skończyło grę „{p['title']}”." if p["kind"] == "game" else f"AI skończyło film „{p['title']}”.", "good")
        except Exception as e:                   # noqa: BLE001
            p["ai"] = {**(p.get("ai") or {}), "status": "error", "error": str(e)[:200]}
        _save(db, account_id, st)


def action(account_id: int, op: str, body: dict, role: str = "player") -> dict:
    if op == "suggest":
        return {"title": suggest_title(body.get("kind"), body.get("genre"))}
    if op == "set_script" and role not in ("owner", "admin", "developer"):
        raise HTTPException(403, "Kod gry w edytorze może zmieniać tylko administrator lub deweloper")
    if op == "ai_build" and studio_ai.llm_info()["llm"]:
        # z modelem: w tle (może trwać kilkadziesiąt sekund), postęp widać w projekcie
        pid = _int(body, "id", 0, 10**9)
        prompt = studio_ai._clean_text(body.get("prompt"), studio_ai.MAX_PROMPT)
        if len(prompt) < 3:
            raise HTTPException(400, "Opisz grę albo film (kilka słów)")
        with transaction() as db:
            init_tables(db)
            st = _load(db, account_id)
            p = next((p for p in (st or {}).get("projects", []) if p["id"] == pid), None)
            if p is None:
                raise HTTPException(404, "Nie ma takiego projektu")
            if studio_ai.busy(account_id):
                raise HTTPException(429, "AI pracuje już nad Twoim projektem – poczekaj chwilę")
            p["ai"] = {**{k: v for k, v in (p.get("ai") or {}).items() if k in ("design", "template", "builds", "source")},
                       "status": "working", "prompt": prompt}
            _save(db, account_id, st)
            out = view_state(st)
        lang = studio_ai.lang_of(body.get("lang"))
        studio_ai.start_job(account_id, lambda: _ai_job(account_id, pid, prompt, lang))
        out["message"] = f"AI ({studio_ai.llm_info()['model']}) projektuje – to może potrwać do minuty"
        return out
    now = _now()
    with transaction() as db:
        init_tables(db)
        st = _load(db, account_id)
        if st is not None:
            core.refresh_candidates(st, now)
        st, pay, income, msg = apply(st, op, body, now, _cash_cents(db, account_id))
        hh = _households(db)
        if pay:
            if _pay(db, account_id, hh, pay) < pay:
                raise HTTPException(400, "Za mało pieniędzy")
        if income:
            _pay(db, hh, account_id, income)
        if op == "release":
            r = st["released"][0]
            cur = db.execute(
                "INSERT INTO studio_store(account_id,release_id,kind,title,studio,genre,scope,score,price_cents,spec,about,released_min) "
                "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                (account_id, r["id"], r["kind"], r["title"], st["name"], r["genre"], r["scope"], r["score"],
                 r["price_cents"], json.dumps(r["spec"]), review_text(r), now))
            r["store_id"] = cur.lastrowid
            released = dict(r)
        if op == "price":
            r = next(r for r in st["released"] if r["id"] == int(body["game"]))
            if r.get("store_id"):
                db.execute("UPDATE studio_store SET price_cents=? WHERE id=?", (r["price_cents"], r["store_id"]))
        _save(db, account_id, st)
        out = view_state(st)
        out["message"] = msg
    if op == "release" and os.environ.get("VE_OLLAMA_URL"):
        # Recenzja z lokalnego modelu – poza transakcją (model może myśleć kilka sekund).
        text = _ollama(f"Napisz jedno krótkie zdanie recenzji (po polsku, max 20 słów) produkcji „{released['title']}”, "
                       f"gatunek {released['genre']}, ocena {released['score']}/100. Bez cudzysłowów.")
        if text:
            with transaction() as db:
                db.execute("UPDATE studio_store SET about=? WHERE id=?", (text, released["store_id"]))
    return out


# ------------------------------------------------------------------ lista wydanych produkcji

def _row(r, me: int, owned: dict) -> dict:
    stars = owned.get(r["id"])
    return {"id": r["id"], "npc": False, "kind": r["kind"], "title": r["title"], "studio": r["studio"],
            "genre": r["genre"], "scope": r["scope"], "score": r["score"], "price_cents": r["price_cents"],
            "about": r["about"], "released_min": r["released_min"], "sales": r["sales"], "plays": r["plays"],
            "rating": round(r["rating_sum"] / r["rating_n"], 2) if r["rating_n"] else None, "ratings": r["rating_n"],
            "mine": r["account_id"] == me, "owned": r["account_id"] == me or stars is not None or r["price_cents"] == 0,
            "my_stars": stars or 0}


def store(account_id: int, kind: str) -> dict:
    if kind not in core.AREAS:
        raise HTTPException(400, "Rodzaj: game albo anim")
    now = _now()
    with connect() as db:
        init_tables(db)
        owned = {r["store_id"]: r["stars"] for r in db.execute(
            "SELECT store_id, stars FROM studio_owned WHERE account_id=?", (account_id,))}
        rows = db.execute("SELECT * FROM studio_store WHERE kind=? ORDER BY id DESC LIMIT 60", (kind,)).fetchall()
        items = [_row(r, account_id, owned) for r in rows]
    npc = [{**{k: v for k, v in g.items() if k != "spec"}, "about": "", "sales": 0, "plays": 0, "rating": None,
            "ratings": 0, "mine": False, "owned": True, "my_stars": 0}
           for g in core.npc_catalog(now) if g["kind"] == kind]
    return {"kind": kind, "platform": core.PLATFORMS[kind]["name"], "players": items, "npc": npc}


def play(account_id: int, store_id: int) -> dict:
    """Spec do zagrania/obejrzenia. Gry NPC i darmowe – dla każdego; płatne – po zakupie."""
    if store_id <= 0:
        now = _now()
        slot = -store_id
        if slot > int(now // core.NPC_SLOT_MIN):
            raise HTTPException(404, "Nie ma takiej produkcji")
        g = core.npc_release(slot)
        return {"title": g["title"], "studio": g["studio"], "spec": g["spec"]}
    with transaction() as db:
        init_tables(db)
        r = db.execute("SELECT * FROM studio_store WHERE id=?", (store_id,)).fetchone()
        if r is None:
            raise HTTPException(404, "Nie ma takiej produkcji")
        own = db.execute("SELECT 1 FROM studio_owned WHERE store_id=? AND account_id=?", (store_id, account_id)).fetchone()
        if r["account_id"] != account_id and own is None and r["price_cents"] > 0:
            raise HTTPException(403, "Najpierw kup tę grę")
        db.execute("UPDATE studio_store SET plays=plays+1 WHERE id=?", (store_id,))
        return {"title": r["title"], "studio": r["studio"], "spec": json.loads(r["spec"])}


def buy(account_id: int, store_id: int) -> dict:
    with transaction() as db:
        init_tables(db)
        r = db.execute("SELECT * FROM studio_store WHERE id=?", (store_id,)).fetchone()
        if r is None:
            raise HTTPException(404, "Nie ma takiej gry")
        if r["account_id"] == account_id:
            raise HTTPException(400, "To twoja gra")
        if db.execute("SELECT 1 FROM studio_owned WHERE store_id=? AND account_id=?", (store_id, account_id)).fetchone():
            raise HTTPException(400, "Masz już tę grę")
        price = r["price_cents"]
        if price > 0:
            if _cash_cents(db, account_id) < price:
                raise HTTPException(400, "Za mało pieniędzy")
            fee = price * core.PLATFORM_FEE // 100
            _pay(db, account_id, r["account_id"], price - fee)
            _pay(db, account_id, _households(db), fee)
        db.execute("INSERT INTO studio_owned(store_id,account_id) VALUES(?,?)", (store_id, account_id))
        st = _load(db, r["account_id"])
        if st is not None:
            for x in st["released"]:
                if x.get("store_id") == store_id:
                    x["player_sales"] += 1
                    x["revenue_cents"] += price - price * core.PLATFORM_FEE // 100
                    x["fans"] += 3.0
            _save(db, r["account_id"], st)
    return {"ok": True}


def rate(account_id: int, store_id: int, stars: int) -> dict:
    if stars < 1 or stars > 5:
        raise HTTPException(400, "Ocena 1–5")
    with transaction() as db:
        init_tables(db)
        r = db.execute("SELECT * FROM studio_store WHERE id=?", (store_id,)).fetchone()
        if r is None:
            raise HTTPException(404, "Nie ma takiej produkcji")
        if r["account_id"] == account_id:
            raise HTTPException(400, "Nie oceniasz własnej produkcji")
        own = db.execute("SELECT stars FROM studio_owned WHERE store_id=? AND account_id=?", (store_id, account_id)).fetchone()
        if own is None:
            if r["price_cents"] > 0:
                raise HTTPException(403, "Oceniać mogą tylko kupujący")
            db.execute("INSERT INTO studio_owned(store_id,account_id) VALUES(?,?)", (store_id, account_id))
            old = 0
        else:
            old = own["stars"]
        db.execute("UPDATE studio_owned SET stars=? WHERE store_id=? AND account_id=?", (stars, store_id, account_id))
        db.execute("UPDATE studio_store SET rating_sum=rating_sum-?+?, rating_n=rating_n+? WHERE id=?",
                   (old, stars, 0 if old else 1, store_id))
        st = _load(db, r["account_id"])
        if st is not None:
            for x in st["released"]:
                if x.get("store_id") == store_id:
                    x["rating_sum"] += stars - old
                    x["rating_n"] += 0 if old else 1
            _save(db, r["account_id"], st)
    return {"ok": True}


# ------------------------------------------------------------------ teksty (szablony albo Ollama za darmo)

REVIEW_GOOD = ["Świetnie dopracowana produkcja – trudno się oderwać.", "Studio pokazuje klasę: pomysł i wykonanie.",
               "Jedna z ciekawszych premier ostatnich dni."]
REVIEW_MID = ["Solidna rzecz, choć bez fajerwerków.", "Są dobre momenty, ale czuć pośpiech.",
              "Dla fanów gatunku – reszta może poczekać na promocję."]
REVIEW_BAD = ["Błędy psują zabawę – lepiej poczekać na łatki.", "Wydane za wcześnie, szkoda pomysłu.",
              "Ambicje większe niż wykonanie."]


def review_text(r: dict) -> str:
    pool = REVIEW_GOOD if r["score"] >= 75 else REVIEW_MID if r["score"] >= 50 else REVIEW_BAD
    return pool[r["id"] % len(pool)]


def suggest_title(kind, genre) -> str:
    seed = abs(hash((kind, genre, os.urandom(4)))) % 2147483647
    ai = _ollama(f"Wymyśl jeden krótki, oryginalny tytuł ({'gry' if kind == 'game' else 'filmu animowanego'}, "
                 f"gatunek {genre}), 2–4 słowa, po polsku. Odpowiedz samym tytułem.")
    if ai:
        try:
            return clean_title(ai.split("\n")[0].strip(' "„”'))
        except HTTPException:
            pass
    return core.title_for(seed)


def _ollama(prompt: str) -> str:
    """Opcjonalny lokalny model (VE_OLLAMA_URL, np. http://127.0.0.1:11434). Tylko tekst, krótki, czyszczony."""
    url = os.environ.get("VE_OLLAMA_URL")
    if not url:
        return ""
    model = os.environ.get("VE_OLLAMA_MODEL", "llama3.2")
    try:
        req = urllib.request.Request(url.rstrip("/") + "/api/generate", method="POST",
                                     data=json.dumps({"model": model, "prompt": prompt, "stream": False,
                                                      "options": {"num_predict": 60}}).encode(),
                                     headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=8) as resp:
            text = json.loads(resp.read(65536)).get("response", "")
    except Exception:
        return ""
    text = re.sub(r"[<>{}\[\]\\`$]", "", str(text)).strip()
    return text[:200]
