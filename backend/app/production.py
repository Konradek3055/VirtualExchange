"""Firmy graczy na serwerze: rejestracja, zakłady i łańcuchy produkcji, drzewa rozwoju, rynek towarów, IPO.

Port ekonomii z trybu offline aplikacji (local/OfflineMarket.kt + Production.kt). Katalog towarów,
zakładów i drzew rozwoju jest wspólny: app/data/catalog.json (wygenerowany z kodu Kotlin).

Pieniądze nie powstają z niczego:
  - gracz → kasa firmy (kapitał), firma → "Gospodarstwa domowe" (płace, prąd, import, budowy, badania),
  - gospodarstwa domowe kupują towary konsumpcyjne w sklepach firm (sprzedaż detaliczna),
  - firmy kupują półprodukty od siebie nawzajem po cenie hurtowej.
Czas gry płynie razem z kopalnią (VE_MINING_TIME_SCALE): godzina gry = jedna godzina produkcji.
"""
from __future__ import annotations

import copy
import json
import logging
import math
import random
import re
import secrets
import time
from decimal import Decimal, ROUND_DOWN, ROUND_HALF_UP
from pathlib import Path

from fastapi import HTTPException

from . import founding
from .db import connect, transaction
from .engine import D, get_balance, set_balance

CATALOG = json.loads((Path(__file__).parent / "data" / "catalog.json").read_text(encoding="utf-8"))
GOODS = {g["id"]: g for g in CATALOG["goods"]}
FACILITIES = {f["id"]: f for f in CATALOG["facilities"]}
TREES = CATALOG["research"]
SECTOR_NAMES = CATALOG["sector_names"]
GRID_PRICE = D(CATALOG["constants"]["grid_price"])
IMPORT_PREMIUM = D(CATALOG["constants"]["import_premium"])
WAGE = D(CATALOG["constants"]["wage"])
MAX_LEVEL = int(CATALOG["constants"]["max_level"])
ENERGY = "energy"

REGISTRATION_HOURS = 4
CONVERSION_HOURS = 6
IPO_MIN_OPERATING_HOURS = 72
IPO_REVIEW_HOURS = 12
IPO_FEE = D("500")
CONVERSION_FEE = D("1200")
HOUSEHOLDS = "Gospodarstwa domowe"
HOUSEHOLD_START = D("2000000")
MAX_COMPANIES = 5
_rnd = random.Random()
log = logging.getLogger("virtualexchange.production")


def _money(v) -> Decimal:
    return D(str(v)).quantize(D("0.01"), rounding=ROUND_HALF_UP)


def _dec(state: dict, key: str) -> Decimal:
    try:
        return D(str(state.get(key, "0") or "0"))
    except Exception:
        return D("0")


def _add(state: dict, key: str, amount: Decimal) -> None:
    state[key] = str((_dec(state, key) + amount).quantize(D("0.01"), rounding=ROUND_HALF_UP))


# ---------------------------------------------------------------- baza

def init_tables(db) -> None:
    db.executescript("""
    CREATE TABLE IF NOT EXISTS player_companies(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        owner_id INTEGER NOT NULL REFERENCES accounts(id),
        name TEXT NOT NULL,
        state TEXT NOT NULL,
        created_at INTEGER NOT NULL
    );
    CREATE INDEX IF NOT EXISTS idx_player_companies_owner ON player_companies(owner_id);
    CREATE TABLE IF NOT EXISTS company_contracts(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        seller INTEGER NOT NULL,
        buyer INTEGER NOT NULL,
        good TEXT NOT NULL,
        qty_per_hour REAL NOT NULL,
        price TEXT NOT NULL,
        hours_total INTEGER NOT NULL,
        hours_left INTEGER NOT NULL,
        delivered_total REAL NOT NULL DEFAULT 0,
        failed_total REAL NOT NULL DEFAULT 0,
        penalties TEXT NOT NULL DEFAULT '0',
        hour_delivered REAL NOT NULL DEFAULT 0,
        status TEXT NOT NULL,
        awaiting INTEGER,
        proposer INTEGER NOT NULL,
        created_at INTEGER NOT NULL
    );
    CREATE INDEX IF NOT EXISTS idx_contracts_status ON company_contracts(status);
    CREATE TABLE IF NOT EXISTS production_meta(
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
    );
    """)


def _meta(db, key: str, default: str = "") -> str:
    row = db.execute("SELECT value FROM production_meta WHERE key=?", (key,)).fetchone()
    return row["value"] if row else default


def _set_meta(db, key: str, value: str) -> None:
    db.execute("INSERT INTO production_meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", (key, value))


def households(db) -> int:
    """Konto gospodarstw domowych: odbiorca płac i wydatków firm, kupujący w sklepach."""
    row = db.execute("SELECT id FROM accounts WHERE username=?", (HOUSEHOLDS,)).fetchone()
    if row:
        return row["id"]
    cur = db.execute("INSERT INTO accounts(username,api_key) VALUES(?,?)", (HOUSEHOLDS, f"sys-{secrets.token_hex(12)}"))
    # Jednorazowa emisja: siła nabywcza ludności na start gospodarki serwera.
    set_balance(db, cur.lastrowid, "USD", HOUSEHOLD_START, D("0"))
    return cur.lastrowid


COIN = "VXC"
# 1 jednostka „hashrate” zakładu = 150 MH/s VexHash. Koparka poziomu 1 (15 000 MH/s) ma koszt prądu z sieci
# zbliżony do przychodu przy równowadze sieci – opłaca się dopiero z własną elektrownią albo po badaniach energii.
FARM_HASH_PER_UNIT = 150.0


def treasury(db, cid: int, st: dict) -> int:
    """Rachunek giełdowy firmy: tu trafiają wykopane monety i stąd są sprzedawane na rynku."""
    acc = st.get("treasury_account")
    if acc and db.execute("SELECT 1 FROM accounts WHERE id=?", (acc,)).fetchone():
        return int(acc)
    cur = db.execute("INSERT INTO accounts(username,api_key) VALUES(?,?)",
                     (f"Firma BIZ-{cid}", f"sys-biz-{secrets.token_hex(12)}"))
    st["treasury_account"] = cur.lastrowid
    return cur.lastrowid


def _sweep_treasury(db, st: dict) -> Decimal:
    """USD ze sprzedaży monet: z rachunku giełdowego do kasy firmy (pełne centy)."""
    acc = st.get("treasury_account")
    if not acc:
        return D("0")
    av, lk = get_balance(db, acc, "USD")
    usd = av.quantize(D("0.01"), rounding=ROUND_DOWN)
    if usd > 0:
        set_balance(db, acc, "USD", av - usd, lk)
        _add(st, "cash", usd)
        _add(st, "revenue_total", usd)
        _add(st, "mining_revenue_total", usd)
    return usd


def mining_farms(db) -> list[tuple[int, int, float]]:
    """(id firmy, rachunek skarbca, moc MH/s) koparek firm, których właściciel może grać."""
    init_tables(db)
    if _meta(db, "economy_error"):
        # Gospodarka firm stoi (nie płacą prądu ani płac) – ich koparki nie mogą w tym czasie dostawać nagród.
        return []
    out = []
    for r in db.execute("SELECT c.id, c.state, a.banned, a.deleted FROM player_companies c JOIN accounts a ON a.id=c.owner_id"):
        try:
            st = json.loads(r["state"])
            if not _runs(st, r["banned"], r["deleted"]):
                continue
            h = float(st.get("farm_hash", 0.0) or 0.0)
            if h > 0 and math.isfinite(h) and st.get("stage") in ("OPERATING", "IPO_REVIEW", "PUBLIC"):
                had = st.get("treasury_account")
                acc = treasury(db, r["id"], st)
                if had != acc:
                    db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), r["id"]))
                out.append((r["id"], acc, h))
        except Exception:
            # Jedna uszkodzona firma nie może zatrzymać kopania wszystkim graczom.
            log.exception("Pomijam koparkę firmy BIZ-%s", r["id"])
    return out


def _pay_households(db, amount: Decimal) -> None:
    if amount <= 0:
        return
    hid = households(db)
    av, lk = get_balance(db, hid, "USD")
    set_balance(db, hid, "USD", av + amount, lk)


def _from_households(db, amount: Decimal) -> bool:
    hid = households(db)
    av, lk = get_balance(db, hid, "USD")
    if av < amount:
        return False
    set_balance(db, hid, "USD", av - amount, lk)
    return True


def _company_id(db, key: str) -> int | None:
    """Firma gracza po kluczu BIZ-n albo po tickerze, pod którym zadebiutowała."""
    m = re.fullmatch(r"BIZ-(\d{1,18})", (key or "").upper())
    if m:
        return int(m.group(1))
    if (key or "").upper().startswith("BIZ-"):
        return None
    # Ticker wskazuje firmę dopiero po udanym debiucie – zgłoszony lub odrzucony ticker nie przejmuje cudzych tras.
    for r in db.execute("SELECT id,state FROM player_companies"):
        st = json.loads(r["state"])
        if key and st.get("stage") == "PUBLIC" and (st.get("ipo_symbol") or "").upper() == key.upper():
            return r["id"]
    return None


def _int(body: dict, key: str, default: int = 0) -> int:
    try:
        return int(body.get(key, default) if body.get(key) is not None else default)
    except (TypeError, ValueError):
        raise HTTPException(400, f"Pole {key} musi być liczbą całkowitą")


def _float(body: dict, key: str, default: float = 0.0) -> float:
    try:
        v = float(body.get(key, default) if body.get(key) is not None else default)
    except (TypeError, ValueError):
        raise HTTPException(400, f"Pole {key} musi być liczbą")
    if not math.isfinite(v):
        raise HTTPException(400, f"Pole {key} musi być liczbą skończoną")
    return v


def is_player_company(key: str) -> bool:
    with connect() as db:
        init_tables(db)
        return _company_id(db, key) is not None


def _load(db, key: str) -> tuple[int, dict]:
    cid = _company_id(db, key)
    if cid is None:
        raise HTTPException(404, "Nie znaleziono firmy")
    row = db.execute("SELECT id,owner_id,state FROM player_companies WHERE id=?", (cid,)).fetchone()
    if row is None:
        raise HTTPException(404, "Nie znaleziono firmy")
    st = json.loads(row["state"])
    st["owner_id"] = row["owner_id"]
    founding.ensure(st)
    return row["id"], st


def _owned(db, key: str, account_id: int, operating: bool = False) -> tuple[int, dict]:
    cid, st = _load(db, key)
    if st["owner_id"] != account_id:
        raise HTTPException(403, "Nie jesteś właścicielem firmy")
    if operating and st.get("stage") not in ("OPERATING", "IPO_REVIEW", "PUBLIC"):
        raise HTTPException(400, "Firma musi zakończyć rejestrację, zanim zbuduje zakłady")
    return cid, st


def _save(db, cid: int, st: dict) -> None:
    db.execute("UPDATE player_companies SET state=?, name=? WHERE id=?", (json.dumps(st), st.get("name", ""), cid))


# ---------------------------------------------------------------- rynek towarów

def _market(db) -> dict:
    raw = _meta(db, "commodities")
    m = json.loads(raw) if raw else {}
    for gid, g in GOODS.items():
        m.setdefault(gid, {"price": g["base_price"], "supply": 0.0, "demand": 0.0, "sold": 0.0, "history": []})
    m.setdefault("_hour", {"supply": {}, "demand": {}, "sold": {}})
    return m


def _price(m: dict, good: str) -> Decimal:
    return D(str(m.get(good, {}).get("price") or GOODS.get(good, {}).get("base_price", "1")))


def _track(m: dict, kind: str, good: str, qty: float) -> None:
    if qty > 0:
        h = m["_hour"][kind]
        h[good] = h.get(good, 0.0) + qty


def _close_market_hour(m: dict) -> None:
    hour = m["_hour"]
    for gid, g in GOODS.items():
        s, d = hour["supply"].get(gid, 0.0), hour["demand"].get(gid, 0.0)
        p = _price(m, gid)
        if s > 0 or d > 0:
            imbalance = (d - s) / max(d, s, 1.0)
            factor = min(1.12, max(0.88, 1.0 + 0.10 * imbalance))
            base = D(g["base_price"])
            cap = base * (D("1.5") if g["consumer"] else D("3"))
            p = max(base * D("0.3"), min(cap, (p * D(str(factor))).quantize(D("0.01"), rounding=ROUND_HALF_UP)))
        row = m[gid]
        row["price"] = str(p)
        row["supply"], row["demand"], row["sold"] = s, d, hour["sold"].get(gid, 0.0)
        row["history"] = (row.get("history", []) + [float(p)])[-168:]
    m["_hour"] = {"supply": {}, "demand": {}, "sold": {}}


def _market_view(m: dict) -> dict:
    return {gid: {k: v for k, v in row.items()} for gid, row in m.items() if not gid.startswith("_")}


# ---------------------------------------------------------------- drzewa rozwoju

def _all_nodes():
    for tree in TREES.values():
        for n in tree["nodes"]:
            yield n


def _node(nid: str, sector: str | None = None):
    trees = [TREES.get(sector, TREES["industry"]), TREES["management"]] if sector else list(TREES.values())
    for t in trees:
        for n in t["nodes"]:
            if n["id"] == nid:
                return n
    return None


def _cost(n: dict, level: int) -> float:
    if n.get("field"):
        return 500.0 * (level + 1) * (level + 1)
    return n["base_cost"] * (n.get("cost_growth", 1.7) ** level)


def _hours(n: dict, level: int) -> float:
    return n["hours"] * (1.0 + 0.6 * level)


def _effect_text(n: dict, level: int) -> str:
    v = n["per_level"] * level
    pct = lambda x: f"{round(x * 100)}%"
    e = n["effect"]
    if e == "unlock":
        return "Podstawa drzewa" if not n["unlocks"] else "Odblokowuje: " + ", ".join(FACILITIES.get(u, {}).get("name", u) for u in n["unlocks"])
    return {
        "output": f"+{pct(v)} produkcji zakładów", "raw": f"+{pct(v)} wydobycia i upraw", "energy": f"−{pct(v)} zużycia energii",
        "workers": f"−{pct(v)} potrzebnych pracowników", "storage": f"+{pct(v)} pojemności magazynu",
        "retail": f"+{pct(v)} sprzedaży w sklepach", "penalty": f"−{pct(v)} kar umownych", "speed": f"+{pct(v)} tempa badań",
        "costs": f"−{pct(v)} kosztów płac", "valuation": f"+{pct(v)} wyceny giełdowej",
        "diversify": "Zakłady podstawowe z innych branż", "office": "Większe biuro: więcej klientów i zarządzanie",
    }.get(e, "")


def _levels(st: dict) -> dict:
    r = st.setdefault("research", {"levels": {"base": 1}})
    lv = dict(r.get("levels", {}))
    for n in TREES["management"]["nodes"]:
        if n.get("field"):
            lv[n["id"]] = int(st.get(n["field"], 0))
    return lv


def _set_level(st: dict, n: dict, level: int) -> None:
    if n.get("field"):
        st[n["field"]] = level
    else:
        st.setdefault("research", {"levels": {"base": 1}}).setdefault("levels", {})[n["id"]] = level


def effects(st: dict) -> dict:
    lv = _levels(st)
    fx = dict(output=1.0, raw=1.0, energy=1.0, workers=1.0, storage=1.0, retail=1.0, penalty=1.0, speed=1.0, costs=1.0,
              valuation=1.0, diversify=False)
    seen = set()
    sector = st.get("sector", "industry")
    for n in list(TREES.get(sector, TREES["industry"])["nodes"]) + list(TREES["management"]["nodes"]):
        if n["id"] in seen:
            continue
        seen.add(n["id"])
        l = min(lv.get(n["id"], 0), n["max"])
        if l <= 0:
            continue
        v = n["per_level"] * l
        e = n["effect"]
        if e in ("output", "raw", "storage", "retail", "speed", "valuation"):
            fx[e] *= 1 + v
        elif e in ("energy", "workers"):
            fx[e] *= max(0.4, 1 - v)
        elif e == "penalty":
            fx[e] *= max(0.1, 1 - v)
        elif e == "costs":
            fx[e] *= max(0.5, 1 - v)
        elif e == "diversify":
            fx["diversify"] = True
    return fx


def _unlockers(ftype: str) -> list:
    return [n for n in _all_nodes() if ftype in n.get("unlocks", [])]


def facility_lock(st: dict, ftype: str) -> str | None:
    lv = _levels(st)
    unlockers = _unlockers(ftype)
    if not unlockers or any(lv.get(n["id"], 0) >= 1 for n in unlockers):
        return None
    if FACILITIES.get(ftype, {}).get("tier", 9) <= 1 and effects(st)["diversify"]:
        return None
    own = next((n for n in TREES.get(st.get("sector", "industry"), TREES["industry"])["nodes"] if ftype in n.get("unlocks", [])), None)
    return own["name"] if own else "Dywersyfikacja (spoza branży)"


def tech_view(key: str, account_id: int) -> dict:
    with transaction() as db:
        cid, st = _owned(db, key, account_id)
        return _tech_payload(key, st)


def _tech_payload(key: str, st: dict) -> dict:
    lv = _levels(st)
    active = st.get("research", {}).get("active")
    employees = int(st.get("employees", 1))
    reputation = float(st.get("reputation", 50.0))
    cash = _dec(st, "cash")
    built = {n["type"] for n in st.get("network", {}).get("nodes", [])}
    fx = effects(st)
    sector = st.get("sector", "industry")
    trees = []
    for tree in (TREES.get(sector, TREES["industry"]), TREES["management"]):
        nodes = []
        for n in tree["nodes"]:
            level = lv.get(n["id"], 0)
            checks = [{"label": f"{(_node(r) or {}).get('name', r)} poz. {l}", "ok": lv.get(r, 0) >= l} for r, l in n["requires"]]
            if n["min_employees"] > 0:
                checks.append({"label": f"{n['min_employees']} pracowników (masz {employees})", "ok": employees >= n["min_employees"]})
            if n["min_reputation"] > 0:
                checks.append({"label": f"Reputacja {int(n['min_reputation'])} (masz {int(reputation)})", "ok": reputation >= n["min_reputation"]})
            cost = _cost(n, level)
            if level < n["max"] and cost > 0:
                checks.append({"label": f"{cost:,.0f} USD w kasie".replace(",", " "), "ok": float(cash) >= cost})
            is_active = bool(active) and active.get("id") == n["id"]
            prereq = all(lv.get(r, 0) >= l for r, l in n["requires"]) and employees >= n["min_employees"] and reputation >= n["min_reputation"]
            status = "active" if is_active else "done" if level >= n["max"] else "available" if prereq else "done" if level > 0 else "locked"
            total = (active or {}).get("total", 1.0) or 1.0
            left = (active or {}).get("left", 0.0)
            nodes.append(dict(
                id=n["id"], name=n["name"], icon=n["icon"], level=level, max=n["max"], cost=cost, hours=_hours(n, level) / fx["speed"],
                effect=_effect_text(n, max(1, level)), next_effect=_effect_text(n, level + 1) if level < n["max"] else "",
                description=n["description"], col=n["col"], row=n["row"], requires=[r for r, _ in n["requires"]],
                unlocks=[{"id": u, "name": FACILITIES.get(u, {}).get("name", u), "icon": FACILITIES.get(u, {}).get("icon", ""), "built": u in built}
                         for u in n.get("unlocks", [])],
                checks=checks, status=status, can_upgrade=prereq and level < n["max"],
                progress=(1.0 - left / total) if is_active else (1.0 if level >= n["max"] else level / n["max"]),
                hours_left=(left / fx["speed"]) if is_active else _hours(n, level) / fx["speed"],
                speedup_cost=float(_speedup_cost(n, active)) if is_active else 0.0,
            ))
        trees.append({"id": tree["id"], "name": tree["name"], "icon": tree["icon"], "nodes": nodes})
    return {"key": key, "name": st.get("name", key), "cash": str(cash), "sector": SECTOR_NAMES.get(sector, sector),
            "employees": employees, "reputation": reputation, "speed": fx["speed"],
            "active": active["id"] if active else None, "trees": trees, "nodes": trees[0]["nodes"]}


def _speedup_cost(n: dict, active: dict) -> Decimal:
    share = active.get("left", 0.0) / max(1e-9, active.get("total", 1.0))
    base = max(_cost(n, int(active.get("to", 1)) - 1), 200.0)
    return _money(base * 0.5 * share)


def start_research(key: str, account_id: int, node_id: str, speedup: bool = False) -> dict:
    with transaction() as db:
        cid, st = _owned(db, key, account_id, operating=True)
        sector = st.get("sector", "industry")
        n = _node(node_id, sector)
        if n is None:
            raise HTTPException(400, "Nieznany węzeł drzewa")
        lv = _levels(st)
        r = st.setdefault("research", {"levels": {"base": 1}})
        active = r.get("active")
        if active:
            if speedup and active.get("id") == node_id:
                cost = _speedup_cost(n, active)
                _spend(st, cost, "przyspieszenie badań")
                _pay_households(db, cost)
                _set_level(st, n, int(active["to"]))
                r.pop("active", None)
                _save(db, cid, st)
                return _tech_payload(key, st)
            raise HTTPException(400, f"Trwa już badanie: {(_node(active.get('id')) or {}).get('name', '')}")
        level = lv.get(node_id, 0)
        if level >= n["max"]:
            raise HTTPException(400, "Maksymalny poziom")
        missing = [f"{(_node(q) or {}).get('name', q)} poz. {l}" for q, l in n["requires"] if lv.get(q, 0) < l]
        if missing:
            raise HTTPException(400, "Najpierw: " + ", ".join(missing))
        if int(st.get("employees", 1)) < n["min_employees"]:
            raise HTTPException(400, f"Potrzeba {n['min_employees']} pracowników")
        if float(st.get("reputation", 50.0)) < n["min_reputation"]:
            raise HTTPException(400, f"Potrzeba reputacji {int(n['min_reputation'])}")
        cost = _money(_cost(n, level))
        if cost > 0:
            _spend(st, cost, f"badania: {n['name']}")
            _pay_households(db, cost)
            _add(st, "invested", cost)
        hours = _hours(n, level)
        r["active"] = {"id": node_id, "to": level + 1, "left": hours, "total": hours}
        if hours <= 0:
            _set_level(st, n, level + 1)
            r.pop("active", None)
        _save(db, cid, st)
        return _tech_payload(key, st)


def _research_hour(st: dict) -> None:
    r = st.get("research") or {}
    active = r.get("active")
    if not active:
        return
    active["left"] = active.get("left", 0.0) - effects(st)["speed"]
    if active["left"] <= 0:
        n = _node(active["id"])
        if n:
            _set_level(st, n, int(active["to"]))
        r.pop("active", None)
        st.setdefault("events", []).insert(0, f"Ukończono badanie: {n['name'] if n else active['id']}")


def _spend(st: dict, amount: Decimal, what: str) -> None:
    cash = _dec(st, "cash")
    if cash < amount:
        raise HTTPException(400, f"Firma potrzebuje {amount} USD na: {what} (kasa: {cash} USD)")
    _add(st, "cash", -amount)


# ---------------------------------------------------------------- firmy prywatne

def _hourly_rates(st: dict) -> tuple[Decimal, Decimal]:
    """Uproszczony model firmy bez zakładów (usługi): przychód z pracy ludzi i działów, koszty stałe."""
    o, r, m, p, l = (int(st.get(k, 0)) for k in ("office_level", "research_level", "marketing_level", "production_level", "logistics_level"))
    employees = max(1, int(st.get("employees", 3)))
    reputation = min(100.0, max(0.0, float(st.get("reputation", 50.0))))
    productivity = 1 + o * 0.035 + r * 0.09 + p * 0.16 + l * 0.06
    demand = (1 + m * 0.11) * (0.5 + reputation / 100.0)
    place = founding.modifiers(st)                 # siedziba i lokal: klienci w okolicy i poziom płac
    revenue = (10 + employees * 1.4 + p * 5 + r * 1.8) * productivity * demand * float(place["demand"])
    sector = {"technology": 1.16, "industry": 1.04, "consumer": 1.08, "food": 0.98, "services": 1.10}.get(st.get("sector"), 1.0)
    costs = (employees * 1.1 * float(place["wage"]) + o * 1.3 + r * 2.2 + m * 1.5 + p * 2.5 + l * 1.4 + 2) * (1.08 if st.get("sector") == "industry" else 1.0)
    return _money(revenue * sector), _money(costs)


def _required_workers(st: dict) -> int:
    total = 0
    for n in st.get("network", {}).get("nodes", []):
        f = FACILITIES.get(n["type"])
        if f:
            total += math.ceil(f["workers"] * (1.0 + 0.5 * (n.get("level", 1) - 1)))
    return math.ceil(total * effects(st)["workers"])


def _eligible(st: dict) -> bool:
    return (st.get("legal_form") == "sp_zoo" and _dec(st, "revenue_total") >= 500
            and _dec(st, "revenue_total") - _dec(st, "expense_total") >= 200 and _dec(st, "cash") >= 1000
            and float(st.get("reputation", 0)) >= 45 and st.get("stage") == "OPERATING"
            and int(st.get("operating_hours", 0)) >= IPO_MIN_OPERATING_HOURS and st.get("ipo_status") not in ("REVIEW", "PUBLIC")
            and not founding.has_tax_debt(st) and not _open_obligations(st))


def _ipo_missing(st: dict) -> list[str]:
    """Czego brakuje do IPO – po kolei, z liczbami (karta firmy pokazuje to zamiast ogólnego komunikatu)."""
    out = []
    if st.get("legal_form") != "sp_zoo":
        out.append("forma spółki (przekształć działalność jednoosobową)")
    hours = int(st.get("operating_hours", 0))
    if hours < IPO_MIN_OPERATING_HOURS:
        out.append(f"historia działalności {hours}/{IPO_MIN_OPERATING_HOURS} h")
    revenue, profit = _dec(st, "revenue_total"), _dec(st, "revenue_total") - _dec(st, "expense_total")
    if revenue < 500:
        out.append(f"przychody {_money(revenue)}/500 USD")
    if profit < 200:
        out.append(f"zysk łącznie {_money(profit)}/200 USD")
    if _dec(st, "cash") < 1000:
        out.append(f"kasa firmy {_money(_dec(st, 'cash'))}/1000 USD")
    if float(st.get("reputation", 0)) < 45:
        out.append(f"reputacja {float(st.get('reputation', 0)):.0f}/45")
    if founding.has_tax_debt(st):
        out.append("zaległy podatek")
    return out + _open_obligations(st)


def _open_obligations(st: dict) -> list[str]:
    """Niezałatwione obowiązki urzędowe (np. CRBR) – blokują IPO."""
    return [s["label"] for s in st.get("formalities", []) if s["status"] != "done"]


def _payload(cid: int, st: dict) -> dict:
    revenue, costs = _hourly_rates(st)
    o, r, m, p, l = (int(st.get(k, 0)) for k in ("office_level", "research_level", "marketing_level", "production_level", "logistics_level"))
    nxt = lambda lvl: 0 if lvl >= 10 else 500 * (lvl + 1) * (lvl + 1)
    out = {k: v for k, v in st.items() if k not in ("network", "research")}
    key = f"BIZ-{cid}"
    fixed = sum(founding.fixed_hour(st), D("0"))
    out.update(founding.view(st))
    out.update(business_id=key, symbol=st.get("ipo_symbol") or key, company_level=1 + o + r + m + p + l,
               development_index=100 + o * 18 + r * 28 + m * 22 + p * 32 + l * 16,
               hourly_revenue=str(revenue), hourly_expenses=str(costs + fixed), hourly_profit=str(revenue - costs - fixed),
               product_quality=min(100, 40 + r * 4 + p * 6),
               registration_hours_left=founding.registration_hours_left(st) if st.get("formalities") and st.get("stage") == "REGISTERING"
               else int(st.get("registration_hours", 0)),
               operating_hours=int(st.get("operating_hours", 0)), ipo_hours_left=int(st.get("ipo_review_hours", 0)),
               ipo_eligible=_eligible(st), can_convert_to_sp_zoo=st.get("legal_form") == "jdg",
               next_costs={"office": nxt(o), "research": nxt(r), "marketing": nxt(m), "production": nxt(p), "logistics": nxt(l)},
               max_level=10, max_employees=founding.modifiers(st)["max_employees"], facilities=len(st.get("network", {}).get("nodes", [])),
               ipo_blockers=(["zaległy podatek"] if founding.has_tax_debt(st) else []) + _open_obligations(st),
               ipo_missing=_ipo_missing(st))
    return out


def company_view(key: str, account_id: int) -> dict:
    with transaction() as db:
        init_tables(db)
        cid, st = _owned(db, key, account_id)
        return _payload(cid, st)


def list_companies(account_id: int) -> list:
    with transaction() as db:
        init_tables(db)
        rows = db.execute("SELECT id,state FROM player_companies WHERE owner_id=? ORDER BY id", (account_id,)).fetchall()
    # Po debiucie firma jest spółką notowaną (lista „Twoje spółki”, pod tickerem) – nie dublujemy jej tutaj.
    out = []
    for r in rows:
        st = json.loads(r["state"])
        founding.ensure(st)
        if st.get("stage") != "PUBLIC":
            out.append(_payload(r["id"], st))
    return out


def _taken_names(db) -> set[str]:
    names = set()
    for r in db.execute("SELECT name,state FROM player_companies").fetchall():
        st = json.loads(r["state"])
        if st.get("stage") != "LIQUIDATED":
            names.add(founding.register_key(st.get("country") or founding.DEFAULT_COUNTRY, r["name"] or ""))
    return names


def founding_preview(body: dict) -> dict:
    with transaction() as db:
        init_tables(db)
        try:
            app = founding.validate(body, _taken_names(db))
        except founding.FoundingError as e:
            raise HTTPException(400, str(e))
    return founding.preview(app)


def founding_compare(body: dict) -> list[dict]:
    try:
        return founding.compare(body)
    except founding.FoundingError as e:
        raise HTTPException(400, str(e))


def found_company(account_id: int, owner_name: str, body: dict) -> dict:
    """Wniosek o założenie firmy: wybory gracza (siedziba, lokal, podatki, umowa), opłaty z góry, potem formalności
    trwające godziny gry (founding.py). Kapitał trafia do kasy firmy, opłaty do gospodarki."""
    with transaction() as db:
        init_tables(db)
        try:
            app = founding.validate(body, _taken_names(db))
        except founding.FoundingError as e:
            raise HTTPException(400, str(e))
        owned = db.execute("SELECT COUNT(*) FROM player_companies WHERE owner_id=?", (account_id,)).fetchone()[0]
        if owned >= MAX_COMPANIES:
            raise HTTPException(400, f"Limit {MAX_COMPANIES} firm na gracza")
        capital, fee = D(app["capital"]), founding.fees_due(app)
        av, lk = get_balance(db, account_id, "USD")
        if av < capital + fee:
            raise HTTPException(400, f"Potrzebujesz {capital + fee} USD na kapitał startowy i opłaty rejestracyjne")
        set_balance(db, account_id, "USD", av - capital - fee, lk)
        if fee > 0:
            _pay_households(db, fee)
        legal = app["legal_form"]
        st = {
            "name": app["name"], "description": app["description"], "owner_name": owner_name, "sector": app["sector"],
            "legal_form": legal, "stage": "REGISTERING", "ipo_status": "PRIVATE", "registered_at": int(time.time()),
            "registration_hours": 0, "operating_hours": 0, "ipo_review_hours": 0, "ipo_symbol": "", "ipo_supply": "",
            "employees": 2 if legal == "sp_zoo" else 1, "office_level": 0, "research_level": 0, "marketing_level": 0,
            "production_level": 0, "logistics_level": 0, "invested": str(capital), "cash": str(capital), "revenue_total": "0",
            "expense_total": "0", "dividends_total": "0", "last_revenue": "0", "last_expense": "0", "reputation": 50.0,
            "customers": 0, "network": {"seq": 0, "nodes": [], "links": [], "stock": {}}, "research": {"levels": {"base": 1}},
            "events": [f"Złożono wniosek o rejestrację (opłaty {fee} USD)"],
        }
        st.update(founding.init(app))
        cur = db.execute("INSERT INTO player_companies(owner_id,name,state,created_at) VALUES(?,?,?,?)",
                         (account_id, app["name"], json.dumps(st), int(time.time())))
        return _payload(cur.lastrowid, st)


def company_action(key: str, account_id: int, op: str, body: dict) -> dict:
    """Kapitał, kadry, dawne działy (upgrade), przekształcenie w sp. z o.o. i wniosek IPO."""
    with transaction() as db:
        cid, st = _owned(db, key, account_id)
        if op == "capital":
            try:
                amount = D(str(body.get("amount", "0")))
            except Exception:
                raise HTTPException(400, "Nieprawidłowa kwota")
            if not amount.is_finite() or amount <= 0 or amount > D("1000000000") or amount != amount.quantize(D("0.01")):
                raise HTTPException(400, "Kwota: od 0,01 do 1 000 000 000 USD, maks. 2 miejsca po przecinku")
            av, lk = get_balance(db, account_id, "USD")
            if av < amount:
                raise HTTPException(400, "Za mało USD na koncie")
            set_balance(db, account_id, "USD", av - amount, lk)
            _add(st, "cash", amount)
            _add(st, "invested", amount)
        elif op == "staff":
            if st.get("stage") not in ("OPERATING", "IPO_REVIEW", "PUBLIC"):
                raise HTTPException(400, "Firma musi zakończyć rejestrację")
            action, count = str(body.get("action", "")), _int(body, "count", 1)
            if action not in ("hire", "fire") or not 1 <= count <= 20:
                raise HTTPException(400, "Nieprawidłowa operacja kadrowa")
            emp = int(st.get("employees", 1))
            if action == "hire":
                cap = founding.modifiers(st)["max_employees"]
                if emp + count > cap:
                    raise HTTPException(400, f"Lokal mieści {cap} osób – przenieś firmę do większego (Formalności → Lokal)")
                fee = D(count * 75)
                _spend(st, fee, "rekrutacja")
                st["employees"] = emp + count
            else:
                if emp - count < 1:
                    raise HTTPException(400, "Firma musi mieć co najmniej jednego pracownika")
                fee = D(count * 35)
                _spend(st, fee, "odprawy")
                st["employees"] = emp - count
            _pay_households(db, fee)
        elif op == "upgrade":
            branch = str(body.get("branch", ""))
            if branch not in ("office", "research", "marketing", "production", "logistics"):
                raise HTTPException(400, "Nieznany dział rozwoju")
            if st.get("stage") != "OPERATING":
                raise HTTPException(400, "Firma musi działać, żeby rozwijać działy")
            k = branch + "_level"
            lvl = int(st.get(k, 0))
            if lvl >= 10:
                raise HTTPException(400, "Ten dział osiągnął maksymalny poziom")
            cost = D(500 * (lvl + 1) * (lvl + 1))
            _spend(st, cost, "rozwój działu")
            _pay_households(db, cost)
            _add(st, "invested", cost)
            st[k] = lvl + 1
        elif op == "dividend":
            _pay_dividend(db, st, body)
        elif op in ("amend", "submit", "premises", "tax_form"):
            try:
                fee = founding.act(copy.deepcopy(st), op, body)   # najpierw sprawdzenie na kopii (bez zmian przy błędzie)
            except founding.FoundingError as e:
                raise HTTPException(400, str(e))
            if fee > _dec(st, "cash"):
                raise HTTPException(400, f"Firma potrzebuje {fee} USD na przeprowadzkę (kasa: {_dec(st, 'cash')} USD)")
            fee = founding.act(st, op, body)
            if fee > 0:
                _add(st, "cash", -fee)
                _add(st, "expense_total", fee)
                _pay_households(db, fee)
        elif op == "withdraw":
            _withdraw(db, st, body)
        elif op == "convert":
            if st.get("legal_form") != "jdg" or st.get("stage") != "OPERATING":
                raise HTTPException(400, "Przekształcić można tylko działającą działalność jednoosobową")
            if founding.has_tax_debt(st):
                raise HTTPException(400, "Najpierw spłać zaległy podatek")
            minimum, label = founding.conversion_capital(st)
            if _dec(st, "cash") < minimum + CONVERSION_FEE:
                raise HTTPException(400, f"Przekształcenie w {label} wymaga co najmniej {minimum + CONVERSION_FEE} USD w kasie "
                                         f"(kapitał zakładowy {minimum} USD i opłata {CONVERSION_FEE} USD)")
            _spend(st, CONVERSION_FEE, "przekształcenie")
            _pay_households(db, CONVERSION_FEE)
            st["stage"], st["registration_hours"] = "CONVERTING", CONVERSION_HOURS
        elif op == "ipo":
            if not _eligible(st):
                raise HTTPException(400, "Firma nie spełnia jeszcze warunków IPO: historia, przychody, kapitał i reputacja")
            ticker = str(body.get("symbol", "")).strip().upper()
            if not re.fullmatch(r"[A-Z][A-Z0-9]{1,9}", ticker) or ticker == "USD":
                raise HTTPException(400, "Ticker musi mieć 2–10 znaków A-Z/0-9")
            if db.execute("SELECT 1 FROM assets WHERE symbol=?", (ticker,)).fetchone() or ticker.startswith("BIZ-"):
                raise HTTPException(409, "Ticker jest już zajęty")
            for r in db.execute("SELECT id,state FROM player_companies WHERE id<>?", (cid,)):
                o = json.loads(r["state"])
                if o.get("stage") in ("IPO_REVIEW", "PUBLIC") and (o.get("ipo_symbol") or "").upper() == ticker:
                    raise HTTPException(409, "Ten ticker zarezerwowała już inna firma w trakcie debiutu")
            try:
                supply = D(str(body.get("total_supply", "0")))
            except Exception:
                raise HTTPException(400, "Nieprawidłowa podaż akcji")
            if not supply.is_finite() or supply <= 0 or supply > D("1000000000000") or (supply * D("0.25")).quantize(D("0.0001"), rounding=ROUND_DOWN) <= 0:
                raise HTTPException(400, "Podaż akcji jest zbyt mała")
            _spend(st, IPO_FEE, "przygotowanie debiutu")
            _pay_households(db, IPO_FEE)
            st.update(ipo_symbol=ticker, ipo_supply=str(supply), ipo_status="REVIEW", stage="IPO_REVIEW", ipo_review_hours=IPO_REVIEW_HOURS)
        else:
            raise HTTPException(404, "Nieznana operacja")
        _save(db, cid, st)
        return _payload(cid, st)


def _withdraw(db, st: dict, body: dict) -> None:
    """Wypłata dla właściciela prywatnej firmy: z JDG bez podatku, ze spółki dywidenda z 19% podatku."""
    if st.get("stage") not in ("OPERATING", "IPO_REVIEW"):
        raise HTTPException(400, "Wypłaty są możliwe, gdy firma działa (spółka notowana wypłaca dywidendę akcjonariuszom)")
    try:
        amount = D(str(body.get("amount", "0")))
    except Exception:
        raise HTTPException(400, "Nieprawidłowa kwota")
    if not amount.is_finite() or amount <= 0 or amount > D("1000000000") or amount != amount.quantize(D("0.01")):
        raise HTTPException(400, "Kwota: od 0,01 do 1 000 000 000 USD, maks. 2 miejsca po przecinku")
    if founding.has_tax_debt(st):
        raise HTTPException(400, "Najpierw spłać zaległy podatek – urząd zablokował wypłaty")
    if _dec(st, "cash") < amount:
        raise HTTPException(400, "Za mało środków w kasie firmy")
    tax = founding.withdraw_tax(st, amount)
    _add(st, "cash", -amount)
    _add(st, "withdrawn_total", amount)
    if tax > 0:
        _pay_households(db, tax)
        _add(st, "tax_dividend_total", tax)
    av, lk = get_balance(db, st["owner_id"], "USD")
    set_balance(db, st["owner_id"], "USD", av + amount - tax, lk)
    st.setdefault("events", []).insert(0, f"Wypłata dla właściciela {amount} USD" + (f" (podatek od dywidendy {tax} USD)" if tax > 0 else ""))


def _pay_dividend(db, st: dict, body: dict) -> None:
    """Dywidenda spółki notowanej: kasa firmy → wszyscy akcjonariusze proporcjonalnie (co do centa)."""
    if st.get("stage") != "PUBLIC":
        raise HTTPException(400, "Prywatna firma nie wypłaca dywidendy giełdowej – najpierw IPO")
    try:
        amount = D(str(body.get("amount", "0")))
    except Exception:
        raise HTTPException(400, "Nieprawidłowa kwota")
    if not amount.is_finite() or amount <= 0 or amount > D("1000000000") or amount != amount.quantize(D("0.01")):
        raise HTTPException(400, "Kwota: od 0,01 do 1 000 000 000 USD, maks. 2 miejsca po przecinku")
    if _dec(st, "cash") < amount:
        raise HTTPException(400, "Za mało środków w kasie spółki")
    ticker, escrow = st.get("ipo_symbol"), st.get("ipo_escrow_account")
    holders = []
    for r in db.execute("SELECT b.account_id, b.available, b.locked FROM balances b JOIN accounts a ON a.id=b.account_id "
                        "WHERE b.symbol=? AND a.deleted=0", (ticker,)):
        shares = D(r["available"]) + D(r["locked"])
        if shares > 0 and r["account_id"] != escrow:
            holders.append((r["account_id"], shares))
    total = sum((s for _, s in holders), D("0"))
    if total <= 0:
        raise HTTPException(400, "Spółka nie ma akcjonariuszy")
    cents = int(amount * 100)
    alloc = [(a, int(D(cents) * s / total), D(cents) * s / total % 1) for a, s in holders]
    left = cents - sum(c for _, c, _ in alloc)
    extra = {a for a, _, _ in sorted(alloc, key=lambda x: (-x[2], x[0]))[:left]}
    for a, c, _ in alloc:
        pay = D(c + (1 if a in extra else 0)) / 100
        if pay > 0:
            av, lk = get_balance(db, a, "USD")
            set_balance(db, a, "USD", av + pay, lk)
    _add(st, "cash", -amount)
    _add(st, "dividends_total", amount)
    st.setdefault("events", []).insert(0, f"Dywidenda {amount} USD dla {len(holders)} akcjonariuszy")


OWNERLESS_DIVIDEND_EVERY = 24      # h gry
OWNERLESS_RESERVE_HOURS = 72       # rezerwa kasy na koszty
OWNERLESS_PAYOUT = D("0.5")        # połowa nadwyżki ponad rezerwę


def _runs(st: dict, banned, deleted) -> bool:
    """Czy firma bierze udział w godzinie gospodarki (produkcja, płace, kopanie, umowy)."""
    if st.get("stage") == "LIQUIDATED":
        return False
    if st.get("stage") == "PUBLIC":
        return True
    return not banned and not deleted


def _ownerless_dividend(db, st: dict, hour_expense: Decimal) -> None:
    """Spółka giełdowa bez właściciela (konto usunięte) raz na dobę gry oddaje akcjonariuszom połowę
    nadwyżki gotówki ponad rezerwę na koszty – pieniądze nie zastygają w kasie, której nikt nie prowadzi."""
    left = int(st.get("ownerless_dividend_in", OWNERLESS_DIVIDEND_EVERY)) - 1
    if left > 0:
        st["ownerless_dividend_in"] = left
        return
    st["ownerless_dividend_in"] = OWNERLESS_DIVIDEND_EVERY
    reserve = max(D("1000"), hour_expense * OWNERLESS_RESERVE_HOURS)
    amount = _money((_dec(st, "cash") - reserve) * OWNERLESS_PAYOUT)
    if amount < D("1"):
        return
    try:
        _pay_dividend(db, st, {"amount": str(amount)})
    except HTTPException:
        pass   # brak akcjonariuszy – gotówka zostaje w kasie spółki


def _end_contracts(db, cid: int, reason: str) -> int:
    """Kończy aktywne i oczekujące umowy firmy bez kar; druga strona dostaje powiadomienie."""
    from .social import notify
    rows = db.execute("SELECT * FROM company_contracts WHERE status IN ('active','pending') AND (seller=? OR buyer=?)",
                      (cid, cid)).fetchall()
    for c in rows:
        db.execute("UPDATE company_contracts SET status=?, awaiting=NULL WHERE id=?",
                   ("terminated" if c["status"] == "active" else "rejected", c["id"]))
        other = c["buyer"] if c["seller"] == cid else c["seller"]
        row = db.execute("SELECT c.owner_id, c.state, a.deleted FROM player_companies c JOIN accounts a ON a.id=c.owner_id "
                         "WHERE c.id=?", (other,)).fetchone()
        if row and not row["deleted"]:
            name = json.loads(row["state"]).get("name", f"BIZ-{other}")
            notify(db, row["owner_id"], f"Umowa #{c['id']} firmy {name} wygasła bez kar: {reason}.", "contract")
    return len(rows)


def _liquidate(db, cid: int, st: dict) -> dict:
    """Likwidacja prywatnej firmy: umowy kończą się bez kar, gotówka (kasa i rachunek giełdowy) wraca do
    gospodarki przez konto ludności, wykopane monety są umarzane (podaż maleje razem z saldami),
    zapasy towarów są spisywane. Historia firmy zostaje w bazie."""
    from .social import cancel_open_orders
    summary = {"contracts_ended": _end_contracts(db, cid, "druga firma została zlikwidowana"),
               "cash_returned": "0", "coins_burned": {}, "goods_written_off": {}}
    returned = max(D("0"), _dec(st, "cash"))
    acc = st.get("treasury_account")
    if acc and db.execute("SELECT 1 FROM accounts WHERE id=?", (acc,)).fetchone():
        cancel_open_orders(db, acc)
        for r in db.execute("SELECT symbol, available, locked FROM balances WHERE account_id=?", (acc,)).fetchall():
            qty = D(r["available"]) + D(r["locked"])
            if qty <= 0:
                continue
            set_balance(db, acc, r["symbol"], D("0"), D("0"))
            if r["symbol"] == "USD":
                returned += qty.quantize(D("0.01"), rounding=ROUND_DOWN)
            else:
                row = db.execute("SELECT total_supply FROM assets WHERE symbol=?", (r["symbol"],)).fetchone()
                if row:
                    supply = max(D("0"), D(row["total_supply"] or "0") - qty)
                    db.execute("UPDATE assets SET total_supply=? WHERE symbol=?", (str(supply), r["symbol"]))
                summary["coins_burned"][r["symbol"]] = str(qty)
    _pay_households(db, returned)
    summary["cash_returned"] = str(returned)
    stock = st.get("network", {}).get("stock", {})
    summary["goods_written_off"] = {g: round(q, 3) for g, q in stock.items() if q > 1e-9}
    if "network" in st:
        st["network"]["stock"] = {}
        st["network"]["report"] = {}
    previous = st.get("stage")
    st.update(stage="LIQUIDATED", previous_stage=previous, cash="0", farm_hash=0.0, liquidated_at=int(time.time()),
              liquidation=summary, ipo_status="" if previous == "IPO_REVIEW" else st.get("ipo_status", ""),
              ipo_symbol="" if previous == "IPO_REVIEW" else st.get("ipo_symbol", ""))
    if isinstance(st.get("research"), dict):
        st["research"].pop("active", None)
    st.setdefault("events", []).insert(0, f"Likwidacja: {returned} USD wróciło do gospodarki, "
                                          f"umowy zakończone bez kar ({summary['contracts_ended']})")
    return summary


def close_owner_companies(db, account_id: int) -> dict:
    """Konto usunięte (nieodwracalne): prywatne firmy są likwidowane, spółki giełdowe działają dalej bez
    właściciela, z akcjonariatem bez zmian. Bezpieczne przy wielokrotnym wywołaniu."""
    init_tables(db)
    out = {"liquidated": [], "ownerless": []}
    for r in db.execute("SELECT id, state FROM player_companies WHERE owner_id=?", (account_id,)).fetchall():
        st = json.loads(r["state"])
        stage = st.get("stage")
        if stage == "LIQUIDATED":
            continue
        if stage == "PUBLIC":
            if not st.get("ownerless"):
                # Nowych umów nikt nie przyjmie: oczekujące propozycje wygasają, trwające umowy biegną dalej.
                db.execute("UPDATE company_contracts SET status='rejected', awaiting=NULL WHERE status='pending' "
                           "AND (seller=? OR buyer=?)", (r["id"], r["id"]))
                st["ownerless"] = True
                st.setdefault("events", []).insert(0, "Właściciel usunął konto – spółka działa dalej, "
                                                      "nadwyżki trafiają do akcjonariuszy jako dywidenda")
                out["ownerless"].append(f"BIZ-{r['id']}")
        else:
            _liquidate(db, r["id"], st)
            out["liquidated"].append(f"BIZ-{r['id']}")
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), r["id"]))
    return out


def _complete_ipo(db, cid: int, st: dict) -> None:
    ticker, supply = st.get("ipo_symbol", ""), D(str(st.get("ipo_supply") or "0"))
    owner = st["owner_id"]
    if supply <= 0 or db.execute("SELECT 1 FROM assets WHERE symbol=?", (ticker,)).fetchone():
        # Ticker zajęła w międzyczasie inna emisja: opłata wraca, a rezerwacja tickera wygasa.
        _add(st, "cash", IPO_FEE)
        st.update(stage="OPERATING", ipo_status="REJECTED", ipo_review_hours=0, ipo_symbol="", ipo_supply="",
                  ipo_reject_reason=f"Ticker {ticker} został zajęty przed debiutem. Opłata wróciła do kasy firmy.")
        return
    value = max(D("1000"), _dec(st, "cash") + _dec(st, "invested") + _dec(st, "revenue_total") * 2)
    price = max(D("0.01"), (value / supply).quantize(D("0.01") if value / supply >= 1 else D("0.000001"), rounding=ROUND_HALF_UP))
    db.execute("INSERT INTO assets(symbol,name,last_price,description,creator_id,total_supply) VALUES(?,?,?,?,?,?)",
               (ticker, st.get("name", ticker), str(price), st.get("description", ""), owner, str(supply)))
    float_qty = (supply * D("0.25")).quantize(D("0.0001"), rounding=ROUND_DOWN)
    set_balance(db, owner, ticker, supply - float_qty, D("0"))
    # Akcje oferty publicznej na koncie emitenta; wpływy z ich sprzedaży trafiają do kasy firmy.
    cur = db.execute("INSERT INTO accounts(username,api_key) VALUES(?,?)", (f"IPO-{ticker}", f"sys-ipo-{secrets.token_hex(10)}"))
    st.update(stage="PUBLIC", ipo_status="PUBLIC", ipo_review_hours=0, ipo_escrow_account=cur.lastrowid, ipo_price=str(price),
              ipo_float=str(float_qty))
    st.setdefault("events", []).insert(0, f"Debiut giełdowy {ticker} po {price} USD")
    st["_pending_float"] = str(float_qty)
    set_balance(db, cur.lastrowid, ticker, float_qty, D("0"))


def _sweep_escrow(db, st: dict) -> None:
    acc = st.get("ipo_escrow_account")
    if not acc:
        return
    av, lk = get_balance(db, acc, "USD")
    usd = av.quantize(D("0.01"), rounding=ROUND_DOWN)
    if usd > 0:
        set_balance(db, acc, "USD", av - usd, lk)
        _add(st, "cash", usd)
        _add(st, "ipo_capital_raised", usd)


# ---------------------------------------------------------------- sieć produkcji

def _outputs_of(ftype: str) -> set:
    f = FACILITIES.get(ftype, {})
    out = set(f.get("outputs", {}).keys())
    if f.get("makes_energy", 0) > 0:
        out.add(ENERGY)
    return out


def _inputs_of(ftype: str) -> set:
    f = FACILITIES.get(ftype, {})
    inp = set(f.get("inputs", {}).keys())
    if f.get("energy", 0) > 0:
        inp.add(ENERGY)
    if f.get("store_capacity", 0) > 0:
        inp |= {g for g, v in GOODS.items() if v["consumer"]}
    return inp


def _would_cycle(net: dict, a: int, b: int) -> bool:
    if a == b:
        return True
    stack, seen = [b], set()
    while stack:
        cur = stack.pop()
        if cur == a:
            return True
        if cur in seen:
            continue
        seen.add(cur)
        stack.extend(l["to"] for l in net["links"] if l["from"] == cur)
    return False


def _order(net: dict) -> list:
    nodes = {n["id"]: n for n in net["nodes"]}
    indeg = {i: 0 for i in nodes}
    for l in net["links"]:
        if l["from"] in nodes and l["to"] in nodes:
            indeg[l["to"]] += 1
    queue = sorted([n for n in net["nodes"] if indeg[n["id"]] == 0], key=lambda n: FACILITIES.get(n["type"], {}).get("tier", 9))
    out = []
    while queue:
        n = queue.pop(0)
        out.append(n)
        for l in net["links"]:
            if l["from"] == n["id"] and l["to"] in indeg:
                indeg[l["to"]] -= 1
                if indeg[l["to"]] == 0:
                    queue.append(nodes[l["to"]])
    out += [n for n in net["nodes"] if n not in out]
    return out


def production_view(key: str, account_id: int) -> dict:
    with transaction() as db:
        cid, st = _owned(db, key, account_id)
        return _production_payload(db, key, st)


def _production_payload(db, key: str, st: dict) -> dict:
    m = _market(db)
    acc = st.get("treasury_account")
    coins = str(get_balance(db, acc, COIN)[0].normalize()) if acc else "0"
    row = db.execute("SELECT last_price FROM assets WHERE symbol=?", (COIN,)).fetchone()
    coin_price = row["last_price"] if row else "0"
    net = st.setdefault("network", {"seq": 0, "nodes": [], "links": [], "stock": {}})
    return {
        "key": key, "name": st.get("name", key), "stage": st.get("stage"), "cash": st.get("cash", "0"),
        "employees": int(st.get("employees", 1)), "required_workers": _required_workers(st),
        "locked": {fid: lock for fid in FACILITIES if (lock := facility_lock(st, fid))},
        "reputation": float(st.get("reputation", 50.0)), "last_revenue": st.get("last_revenue", "0"),
        "last_expense": st.get("last_expense", "0"),
        **{k: int(st.get(k, 0)) for k in ("research_level", "marketing_level", "logistics_level", "office_level")},
        "economy_error": _meta(db, "economy_error"),
        "network": net, "coins": coins, "coin_price": coin_price, "coin": COIN, "farm_hash": float(st.get("farm_hash", 0.0) or 0.0),
        "mining_revenue_total": st.get("mining_revenue_total", "0"), "grid_price": str(GRID_PRICE), "wage": str(WAGE),
        "market": _market_view(m),
        "catalog": {"goods": [{k: v for k, v in g.items() if k != "basket"} for g in CATALOG["goods"]], "facilities": CATALOG["facilities"]},
    }


def sell_coins(key: str, account_id: int, body: dict) -> dict:
    """Sprzedaż wykopanych monet firmy zleceniem rynkowym; wpływ trafia do kasy firmy."""
    from .engine import place_order
    from .schemas import OrderIn
    try:
        qty = D(str(body.get("quantity", "0")))
    except Exception:
        raise HTTPException(400, "Nieprawidłowa ilość")
    if not qty.is_finite() or qty <= 0:
        raise HTTPException(400, "Ilość musi być dodatnia")
    qty = qty.quantize(D("0.00000001"), rounding=ROUND_DOWN)
    if qty <= 0:
        raise HTTPException(400, "Ilość jest zbyt mała (min. 0,00000001)")
    with transaction() as db:
        cid, st = _owned(db, key, account_id)
        acc = st.get("treasury_account")
        have = get_balance(db, acc, COIN)[0] if acc else D("0")
        if qty > have:
            raise HTTPException(400, f"Firma ma tylko {have.normalize()} {COIN}")
    res = place_order(acc, OrderIn(symbol=COIN, side="sell", order_type="market", quantity=str(qty)))
    sold = qty - D(str(res.get("remaining", "0") or "0"))
    with transaction() as db:
        cid, st = _owned(db, key, account_id)
        got = _sweep_treasury(db, st)
        if sold <= 0:
            _save(db, cid, st)
            raise HTTPException(409, f"Brak kupujących {COIN} na rynku – nic nie sprzedano")
        st.setdefault("events", []).insert(0, f"Sprzedano {sold.normalize()} z {qty.normalize()} {COIN} za {got} USD")
        _save(db, cid, st)
        out = _production_payload(db, key, st)
        out["sale"] = {"sold": str(sold.normalize()), "unsold": str((qty - sold).normalize()), "usd": str(got)}
        return out


def production_action(key: str, account_id: int, op: str, body: dict) -> dict:
    if op == "sell-coins":
        return sell_coins(key, account_id, body)
    with transaction() as db:
        cid, st = _owned(db, key, account_id, operating=op in ("build", "upgrade"))
        net = st.setdefault("network", {"seq": 0, "nodes": [], "links": [], "stock": {}})
        nodes = {n["id"]: n for n in net["nodes"]}

        def node(field="node") -> dict:
            n = nodes.get(_int(body, field, -1))
            if n is None:
                raise HTTPException(404, "Nie ma takiego zakładu")
            return n

        clamp = lambda field, dflt=0.0: max(0.0, min(4000.0, _float(body, field, dflt)))
        if op == "build":
            ftype = str(body.get("type", ""))
            f = FACILITIES.get(ftype)
            if f is None:
                raise HTTPException(400, "Nieznany typ zakładu")
            if len(net["nodes"]) >= 24:
                raise HTTPException(400, "Limit 24 zakładów na firmę")
            lock = facility_lock(st, ftype)
            if lock:
                raise HTTPException(400, f"Ten zakład wymaga badania: {lock} (zakładka Drzewo)")
            cost = D(f["build_cost"])
            _spend(st, cost, f"budowa: {f['name']}")
            _pay_households(db, cost)
            _add(st, "invested", cost)
            net["seq"] = int(net.get("seq", 0)) + 1
            net["nodes"].append({"id": net["seq"], "type": ftype, "level": 1, "x": clamp("x", 40.0), "y": clamp("y", 40.0), "auto_buy": True})
        elif op == "upgrade":
            n = node()
            f = FACILITIES[n["type"]]
            if n["level"] >= MAX_LEVEL:
                raise HTTPException(400, "Zakład ma maksymalny poziom")
            cost = _money(D(f["build_cost"]) * D("0.8") * n["level"])
            _spend(st, cost, f"rozbudowa: {f['name']}")
            _pay_households(db, cost)
            _add(st, "invested", cost)
            n["level"] += 1
        elif op == "remove":
            n = node()
            salvage = _money(D(FACILITIES.get(n["type"], {}).get("build_cost", "0")) * D("0.25"))
            if salvage > 0 and _from_households(db, salvage):
                _add(st, "cash", salvage)
            net["nodes"] = [x for x in net["nodes"] if x["id"] != n["id"]]
            net["links"] = [l for l in net["links"] if n["id"] not in (l["from"], l["to"])]
        elif op == "link":
            a, b = node("from"), node("to")
            common = _outputs_of(a["type"]) & _inputs_of(b["type"])
            if not common:
                raise HTTPException(400, f"{FACILITIES[a['type']]['name']} nie produkuje niczego, czego potrzebuje {FACILITIES[b['type']]['name']}")
            if _would_cycle(net, a["id"], b["id"]):
                raise HTTPException(400, "To połączenie utworzyłoby pętlę")
            added = 0
            for g in sorted(common):
                if not any(l["from"] == a["id"] and l["to"] == b["id"] and l["good"] == g for l in net["links"]):
                    net["links"].append({"from": a["id"], "to": b["id"], "good": g})
                    added += 1
            if not added:
                raise HTTPException(400, "Te zakłady są już połączone")
        elif op == "unlink":
            fr, to = _int(body, "from", -1), _int(body, "to", -1)
            before = len(net["links"])
            net["links"] = [l for l in net["links"] if not (l["from"] == fr and l["to"] == to)]
            if len(net["links"]) == before:
                raise HTTPException(400, "Nie ma takiego połączenia")
        elif op == "move":
            n = node()
            n["x"], n["y"] = clamp("x"), clamp("y")
            _save(db, cid, st)
            return {"ok": True}
        elif op == "autobuy":
            node()["auto_buy"] = bool(body.get("enabled", True))
        elif op == "layout":
            depth = {}
            for n in _order(net):
                parents = [depth[l["from"]] for l in net["links"] if l["to"] == n["id"] and l["from"] in depth]
                depth[n["id"]] = max(parents) + 1 if parents else 0
            cols: dict[int, list] = {}
            for n in net["nodes"]:
                cols.setdefault(depth.get(n["id"], 0), []).append(n)
            for c, ns in cols.items():
                for i, n in enumerate(sorted(ns, key=lambda x: x["y"])):
                    n["x"], n["y"] = 24.0 + c * 240.0, 24.0 + i * 150.0
        else:
            raise HTTPException(404, "Nieznana operacja produkcji")
        _save(db, cid, st)
        return _production_payload(db, key, st)


# ---------------------------------------------------------------- umowy dostaw między firmami
#
# Umowa: sprzedawca dostarcza qty_per_hour towaru co godzinę po stałej cenie, kupujący płaci przy dostawie.
# Niedostarczona część kosztuje sprzedawcę 20% jej wartości (kara dla kupującego) i trochę reputacji.
# Umowa z firmą INNEGO gracza zaczyna się jako propozycja – wiąże dopiero po akceptacji przez jej właściciela,
# żeby nikt nie mógł nałożyć obowiązków (i kar) na cudzą firmę. Umowa między własnymi firmami działa od razu.

CONTRACT_PENALTY = D("0.20")
CANCEL_FEE = D("0.10")


def _lvl(n: dict) -> float:
    return 1.0 + 0.6 * (int(n.get("level", 1)) - 1)


def hourly_capacity(st: dict, good: str, produce: bool) -> float:
    """Szacunkowa produkcja (produce) albo zużycie towaru na godzinę z receptur zakładów firmy."""
    total = 0.0
    for n in st.get("network", {}).get("nodes", []):
        f = FACILITIES.get(n["type"])
        if not f:
            continue
        table = f.get("outputs", {}) if produce else f.get("inputs", {})
        total += float(table.get(good, 0.0)) * _lvl(n)
    return round(total, 3)


def _contract_row(db, r, names: dict) -> dict:
    out = dict(r)
    out["seller"], out["buyer"] = f"BIZ-{r['seller']}", f"BIZ-{r['buyer']}"
    out["seller_name"], out["buyer_name"] = names.get(r["seller"], "?"), names.get(r["buyer"], "?")
    out["awaiting"] = f"BIZ-{r['awaiting']}" if r["awaiting"] else ""
    out["auto_renew"] = False
    return out


def contracts_view(key: str, account_id: int) -> dict:
    with transaction() as db:
        init_tables(db)
        cid, st = _owned(db, key, account_id)
        return _contracts_payload(db, cid)


def _contracts_payload(db, cid: int) -> dict:
    names, partners = {}, []
    for r in db.execute("SELECT c.id, c.owner_id, c.state FROM player_companies c JOIN accounts a ON a.id=c.owner_id "
                        "WHERE a.banned=0 AND a.deleted=0"):
        o = json.loads(r["state"])
        names[r["id"]] = o.get("name", f"BIZ-{r['id']}")
        if r["id"] == cid or o.get("stage") not in ("OPERATING", "IPO_REVIEW", "PUBLIC"):
            continue
        produces = [{"good": g, "per_hour": q} for g in GOODS if (q := hourly_capacity(o, g, True)) > 0]
        needs = [{"good": g, "per_hour": q} for g in GOODS if (q := hourly_capacity(o, g, False)) > 0]
        if produces or needs:
            partners.append({"key": f"BIZ-{r['id']}", "name": names[r["id"]], "giant": False,
                             "description": o.get("description", ""), "produces": produces, "needs": needs,
                             "reputation": float(o.get("reputation", 50.0))})
    for r in db.execute("SELECT id,state FROM player_companies"):
        names.setdefault(r["id"], json.loads(r["state"]).get("name", f"BIZ-{r['id']}"))
    rows = db.execute("SELECT * FROM company_contracts WHERE seller=? OR buyer=? ORDER BY id", (cid, cid)).fetchall()
    return {"self": f"BIZ-{cid}", "contracts": [_contract_row(db, r, names) for r in rows], "partners": partners,
            "market": _market_view(_market(db))}


def propose_contract(key: str, account_id: int, body: dict) -> dict:
    with transaction() as db:
        init_tables(db)
        cid, me = _owned(db, key, account_id, operating=True)
        pid = _company_id(db, str(body.get("partner", "")))
        if pid is None:
            raise HTTPException(404, "Nie znaleziono partnera")
        if pid == cid:
            raise HTTPException(400, "Nie można zawrzeć umowy z samym sobą")
        _, other = _load(db, f"BIZ-{pid}")
        if other.get("stage") not in ("OPERATING", "IPO_REVIEW", "PUBLIC"):
            raise HTTPException(400, "Partner jeszcze nie działa")
        owner_row = db.execute("SELECT banned, deleted FROM accounts WHERE id=?", (other["owner_id"],)).fetchone()
        if owner_row is None or owner_row["banned"] or owner_row["deleted"]:
            raise HTTPException(400, "Partner nie może zawierać umów")
        good = str(body.get("good", ""))
        if good not in GOODS:
            raise HTTPException(400, "Nieznany towar")
        side = str(body.get("side", "buy"))
        if side not in ("buy", "sell"):
            raise HTTPException(400, "Strona umowy: buy albo sell")
        qty = _float(body, "qty")
        hours = _int(body, "hours", 24)
        try:
            price = D(str(body.get("price", "0"))).quantize(D("0.01"), rounding=ROUND_HALF_UP)
        except Exception:
            raise HTTPException(400, "Nieprawidłowa cena")
        if not price.is_finite() or price <= 0 or price > D("1000000") or not 0 < qty <= 100000 or not 1 <= hours <= 720:
            raise HTTPException(400, "Ilość, cena i czas (1–720 h) muszą być dodatnie i rozsądne")
        seller, buyer = (pid, cid) if side == "buy" else (cid, pid)
        sst = other if seller == pid else me
        bst = other if buyer == pid else me
        # Sens ekonomiczny: sprzedawca naprawdę to produkuje, kupujący zużywa, cena blisko rynku.
        cap = hourly_capacity(sst, good, True)
        if cap <= 0:
            raise HTTPException(400, f"{sst.get('name')} nie produkuje: {GOODS[good]['name']}")
        if qty > cap * 0.8 + 1e-9:
            raise HTTPException(400, f"{sst.get('name')} może zakontraktować najwyżej {cap * 0.8:.2f} na godzinę")
        need = hourly_capacity(bst, good, False) + (1e9 if any(FACILITIES.get(n['type'], {}).get('store_capacity', 0) > 0
                                                              for n in bst.get('network', {}).get('nodes', [])) and GOODS[good]['consumer'] else 0)
        if need <= 0:
            raise HTTPException(400, f"{bst.get('name')} nie zużywa: {GOODS[good]['name']}")
        market = _price(_market(db), good)
        if not market * D("0.5") <= price <= market * D("2"):
            raise HTTPException(400, f"Cena za daleko od rynku ({market} USD) – dopuszczalne 50–200%")
        if float(me.get("reputation", 50)) < 25:
            raise HTTPException(400, "Reputacja Twojej firmy jest zbyt niska na umowy")
        same_owner = other["owner_id"] == account_id
        db.execute("INSERT INTO company_contracts(seller,buyer,good,qty_per_hour,price,hours_total,hours_left,status,awaiting,"
                   "proposer,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                   (seller, buyer, good, qty, str(price), hours, hours, "active" if same_owner else "pending",
                    None if same_owner else pid, cid, int(time.time())))
        if not same_owner:
            from .social import notify
            notify(db, other["owner_id"],
                   f"{me.get('name')} proponuje umowę: {'kupno' if side == 'buy' else 'sprzedaż'} {qty:g}/h {GOODS[good]['name']} "
                   f"po {price} USD przez {hours} h. Przyjmij w firmie {other.get('name')} → Umowy.", "contract")
        out = _contracts_payload(db, cid)
        out["pending"] = not same_owner
        return out


def contract_action(key: str, account_id: int, contract_id: int, op: str) -> dict:
    with transaction() as db:
        init_tables(db)
        cid, me = _owned(db, key, account_id)
        c = db.execute("SELECT * FROM company_contracts WHERE id=? AND (seller=? OR buyer=?)", (contract_id, cid, cid)).fetchone()
        if c is None:
            raise HTTPException(404, "Nie ma takiej umowy")
        if op in ("accept", "reject"):
            if c["status"] != "pending" or c["awaiting"] != cid:
                raise HTTPException(400, "Ta umowa nie czeka na Twoją decyzję")
            db.execute("UPDATE company_contracts SET status=?, awaiting=NULL WHERE id=?",
                       ("active" if op == "accept" else "rejected", contract_id))
        elif op == "cancel":
            if c["status"] == "pending":
                db.execute("UPDATE company_contracts SET status='withdrawn', awaiting=NULL WHERE id=?", (contract_id,))
            elif c["status"] == "active":
                # Kara za zerwanie: 10% wartości dostaw z najbliższej doby, dla drugiej strony.
                other_id = c["buyer"] if c["seller"] == cid else c["seller"]
                fee = _money(D(c["price"]) * D(str(c["qty_per_hour"] * min(24, c["hours_left"]))) * CANCEL_FEE)
                fee = min(fee, max(D("0"), _dec(me, "cash")))
                if fee > 0:
                    ocid, other = _load(db, f"BIZ-{other_id}")
                    _add(me, "cash", -fee)
                    _add(other, "cash", fee)
                    _save(db, ocid, other)
                    _save(db, cid, me)
                db.execute("UPDATE company_contracts SET status='cancelled', penalties=? WHERE id=?",
                           (str(D(c["penalties"]) + fee), contract_id))
            else:
                raise HTTPException(400, "Umowa nie jest aktywna")
        else:
            raise HTTPException(404, "Nieznana operacja")
        return _contracts_payload(db, cid)


def _contracts_by_buyer(db) -> dict:
    out: dict = {}
    for r in db.execute("SELECT * FROM company_contracts WHERE status='active' ORDER BY id"):
        out.setdefault((r["buyer"], r["good"]), []).append(dict(r))
    return out


def _deliver_contract(c: dict, seller: dict, buyer: dict, good: str, want: float, books) -> float:
    """Dostawa z magazynu sprzedawcy po cenie z umowy (do limitu godzinowego, w granicach gotówki kupującego)."""
    price = D(str(c["price"]))
    quota = c["qty_per_hour"] - c["hour_delivered"]
    stock = seller["network"].setdefault("stock", {})
    affordable = float(_dec(buyer, "cash") / price) if price > 0 else 0.0
    take = min(quota, want, stock.get(good, 0.0), affordable)
    if take <= 1e-9:
        return 0.0
    cost = _money(price * D(str(take)))
    if cost <= 0 or cost > _dec(buyer, "cash"):
        return 0.0
    _add(buyer, "cash", -cost)
    _add(seller, "cash", cost)
    if id(buyer) in books:
        books[id(buyer)]["expense"] += cost
    if id(seller) in books:
        books[id(seller)]["revenue"] += cost
    stock[good] = stock.get(good, 0.0) - take
    c["hour_delivered"] += take
    return take


def _settle_contracts(db, by_buyer: dict, by_id: dict, books) -> None:
    """Koniec godziny: reszta kwoty z magazynu sprzedawcy do magazynu kupującego, kary za braki, odliczanie czasu."""
    for (buyer_id, good), lst in by_buyer.items():
        for c in lst:
            seller, buyer = by_id.get(c["seller"]), by_id.get(c["buyer"])
            if seller is None or buyer is None:
                # Firma stoi (np. zablokowany właściciel) – umowa wygasa bez kar.
                db.execute("UPDATE company_contracts SET status='terminated' WHERE id=?", (c["id"],))
                continue
            got = _deliver_contract(c, seller, buyer, good, float("inf"), books)
            if got > 0:
                bstock = buyer["network"].setdefault("stock", {})
                bstock[good] = bstock.get(good, 0.0) + got
            missing = c["qty_per_hour"] - c["hour_delivered"]
            penalties = D(c["penalties"])
            failed = c["failed_total"]
            if missing > 1e-6:
                failed += missing
                # Kto zawinił: brak towaru u sprzedawcy, czy brak pieniędzy u kupującego (towar leżał, ale nie było czym zapłacić).
                left_in_stock = seller["network"].get("stock", {}).get(good, 0.0)
                seller_short = max(0.0, missing - left_in_stock)
                buyer_short = missing - seller_short
                for qty_short, payer, payee in ((seller_short, seller, buyer), (buyer_short, buyer, seller)):
                    if qty_short <= 1e-6:
                        continue
                    pen = _money(D(c["price"]) * D(str(qty_short)) * CONTRACT_PENALTY *
                                 D(str(effects(seller)["penalty"] if payer is seller else 1.0)))
                    pen = min(pen, max(D("0"), _dec(payer, "cash")))
                    if pen > 0:
                        _add(payer, "cash", -pen)
                        _add(payee, "cash", pen)
                        penalties += pen
                    payer["reputation"] = max(0.0, float(payer.get("reputation", 50.0)) - 0.15)
            left = c["hours_left"] - 1
            db.execute("UPDATE company_contracts SET delivered_total=delivered_total+?, failed_total=?, penalties=?, "
                       "hour_delivered=0, hours_left=?, status=? WHERE id=?",
                       (c["hour_delivered"], failed, str(penalties), left, "active" if left > 0 else "completed", c["id"]))
    # Historia: trzymamy najwyżej 500 zakończonych umów.
    db.execute("DELETE FROM company_contracts WHERE status NOT IN ('active','pending') AND id NOT IN "
               "(SELECT id FROM company_contracts WHERE status NOT IN ('active','pending') ORDER BY id DESC LIMIT 500)")


def commodity_market() -> dict:
    with connect() as db:
        return _market_view(_market(db))


# ---------------------------------------------------------------- godzina gospodarki

def _acquire(db, m, buyer, book, good, need, active, books, contracts=None, by_id=None) -> float:
    """Najpierw własny magazyn, potem dostawy z umów, potem inne firmy po cenie hurtowej, na końcu import (surowce)."""
    if need <= 1e-9:
        return 0.0
    got = 0.0
    stock = buyer["network"].setdefault("stock", {})
    own = stock.get(good, 0.0)
    if own > 0:
        take = min(own, need)
        stock[good] = own - take
        got += take
    if got >= need - 1e-9:
        return got
    for c in (contracts or {}).get((buyer.get("_id"), good), []):
        seller = (by_id or {}).get(c["seller"])
        if seller is not None:
            got += _deliver_contract(c, seller, buyer, good, need - got, books)
        if got >= need - 1e-9:
            return got
    _track(m, "demand", good, need - got)
    price = _price(m, good)
    for seller in active:
        if seller is buyer:
            continue
        sstock = seller["network"].setdefault("stock", {})
        avail = sstock.get(good, 0.0)
        if avail <= 1e-9 or price <= 0:
            continue
        affordable = float(_dec(buyer, "cash") / price)
        take = min(avail, need - got, affordable)
        if take <= 1e-9:
            break
        cost = _money(price * D(str(take)))
        if cost <= 0:
            continue
        _add(buyer, "cash", -cost)
        _add(seller, "cash", cost)
        book[id(buyer)]["expense"] += cost
        books[id(seller)]["revenue"] += cost
        sstock[good] = avail - take
        _track(m, "sold", good, take)
        got += take
        if got >= need - 1e-9:
            return got
    if GOODS.get(good, {}).get("importable"):
        ip = (price * IMPORT_PREMIUM).quantize(D("0.01"))
        affordable = float(_dec(buyer, "cash") / ip) if ip > 0 else 0.0
        take = min(need - got, affordable)
        if take > 1e-9:
            cost = _money(ip * D(str(take)))
            if 0 < cost <= _dec(buyer, "cash"):
                _add(buyer, "cash", -cost)
                _pay_households(db, cost)
                book[id(buyer)]["expense"] += cost
                got += take
    return got


def _sell_to_hardware_shop(db, m: dict, active: list, books: dict) -> None:
    """Hurtownia sprzętu (kopalnia) dokupuje od firm graczy karty, procesory, RAM i chipy, których zabrakło po
    sprzedaży w sklepach – po cenie hurtowej, z własnej kasy, do pełnej puli dostaw. Tak gracz z fabryką
    może zapełnić lukę, gdy giganci mają awarię."""
    from . import mining, supply
    mining.init_tables(db)
    sup = mining._supply(db)
    shop = mining._system_account(db, mining.SHOP_ACCOUNT)
    bought_any = False
    for good in supply.GOODS:
        sup["bought"][good] = 0.0
        room = supply.room(sup, good)
        price = _price(m, good)
        if room <= 1e-9 or price <= 0:
            continue
        for st in active:
            stock = st["network"].get("stock", {})
            have = stock.get(good, 0.0)
            if have <= 1e-9:
                continue
            cash = get_balance(db, shop, "USD")[0]
            qty = min(have, room, float(cash / price))
            cost = (price * D(str(qty))).quantize(D("0.01"), rounding=ROUND_DOWN)
            if qty <= 1e-9 or cost <= 0:
                break
            avail, locked = get_balance(db, shop, "USD")
            set_balance(db, shop, "USD", avail - cost, locked)
            _add(st, "cash", cost)
            books[id(st)]["revenue"] += cost
            books[id(st)]["sold"] += qty
            stock[good] = have - qty
            sup["pool"][good] = sup["pool"].get(good, 0.0) + qty
            sup["bought"][good] += qty
            room -= qty
            _track(m, "sold", good, qty)
            bought_any = True
            if room <= 1e-9:
                break
    mining._save_supply(db, sup)
    if bought_any:
        log.info("Hurtownia sprzętu kupiła od firm graczy: %s", {g: round(q, 2) for g, q in sup["bought"].items() if q})


def economy_hour() -> None:
    """Godzina gry dla wszystkich firm graczy: rejestracje, produkcja, sprzedaż, płace, IPO."""
    with transaction() as db:
        init_tables(db)
        if _meta(db, "deleted_owners_closed") != "1":
            # Konta usunięte przed wprowadzeniem likwidacji: jednorazowo porządkujemy ich firmy tak samo.
            for r in db.execute("SELECT id FROM accounts WHERE deleted=1").fetchall():
                close_owner_companies(db, r["id"])
            _set_meta(db, "deleted_owners_closed", "1")
        m = _market(db)
        # Prywatne firmy zablokowanych graczy stoją (ban można cofnąć), firmy usuniętych są zlikwidowane.
        # Spółki giełdowe działają dalej bez aktywnego właściciela – ich akcjonariusze nie tracą firmy.
        rows = db.execute("SELECT c.id,c.owner_id,c.state,a.banned,a.deleted FROM player_companies c "
                          "JOIN accounts a ON a.id=c.owner_id").fetchall()
        comps = []
        for r in rows:
            st = json.loads(r["state"])
            if not _runs(st, r["banned"], r["deleted"]):
                continue
            st["owner_id"] = r["owner_id"]
            st["_id"] = r["id"]
            st["_ownerless"] = bool(r["deleted"])
            comps.append(st)
        for st in comps:
            founding.ensure(st)
            if st.get("stage") == "CONVERTING" or (st.get("stage") == "REGISTERING" and not st.get("formalities")):
                left = max(0, int(st.get("registration_hours", REGISTRATION_HOURS)) - 1)
                st["registration_hours"] = left
                if left == 0:
                    if st["stage"] == "CONVERTING":
                        st["legal_form"] = "sp_zoo"
                        founding.on_converted(st)
                    st["stage"] = "OPERATING"
            # Formalności (rejestracja) i obowiązki po starcie; kara za spóźnienie z kasy firmy.
            fine = min(founding.hour(st), max(D("0"), _dec(st, "cash")))
            if fine > 0:
                _add(st, "cash", -fine)
                _add(st, "expense_total", fine)
                _pay_households(db, fine)
        active = [st for st in comps if st.get("stage") in ("OPERATING", "IPO_REVIEW", "PUBLIC")]
        _rnd.shuffle(active)
        books = {id(st): {"revenue": D("0"), "expense": D("0"), "sold": 0.0, "shortage": False, "retail": 0.0, "hashrate": 0.0}
                 for st in active}
        active_ids = {id(s) for s in active}
        for st in comps:
            if id(st) not in active_ids:
                st["farm_hash"] = 0.0
        hid = households(db)

        # Firmy bez zakładów: uproszczony model usług (przychód z budżetu ludności).
        service = [st for st in active if not st.get("network", {}).get("nodes")]
        for st in service:
            st["farm_hash"] = 0.0
        hh_usd = get_balance(db, hid, "USD")[0]
        service_budget = (hh_usd * D("0.002")).quantize(D("0.01"), rounding=ROUND_DOWN)
        capacity = {id(st): _hourly_rates(st)[0] for st in service}
        total_cap = sum(capacity.values(), D("0"))
        demand = min(service_budget, total_cap)
        for st in service:
            earned = (demand * capacity[id(st)] / total_cap).quantize(D("0.01"), rounding=ROUND_DOWN) if total_cap > 0 else D("0")
            if earned > 0 and _from_households(db, earned):
                _add(st, "cash", earned)
                books[id(st)]["revenue"] += earned
            cost = min(_hourly_rates(st)[1], max(D("0"), _dec(st, "cash")))
            _add(st, "cash", -cost)
            _pay_households(db, cost)
            books[id(st)]["expense"] += cost

        contracts = _contracts_by_buyer(db)
        company_by_id = {s["_id"]: s for s in active}

        # Produkcja w kolejności łańcucha.
        for st in [s for s in active if s.get("network", {}).get("nodes")]:
            _research_hour(st)
            net = st["network"]
            stock = net.setdefault("stock", {})
            book = books[id(st)]
            fx = effects(st)
            staffing = min(1.0, int(st.get("employees", 1)) / max(1, _required_workers(st)))
            research = 1.0 + 0.03 * int(st.get("research_level", 0))
            logistics = 1.0 + 0.05 * int(st.get("logistics_level", 0))
            inbox: dict[int, dict] = {}
            by_id = {n["id"]: n for n in net["nodes"]}
            reports = {}

            def node_need(n, good):
                f = FACILITIES.get(n["type"], {})
                mult = (1.0 + 0.6 * (n["level"] - 1)) * staffing
                if good == ENERGY:
                    return f.get("energy", 0) * (1.0 + 0.6 * (n["level"] - 1)) * fx["energy"]
                if f.get("store_capacity", 0) > 0 and GOODS.get(good, {}).get("consumer"):
                    return f["store_capacity"] * mult * logistics * fx["retail"]
                return f.get("inputs", {}).get(good, 0.0) * mult * research

            for n in _order(net):
                f = FACILITIES.get(n["type"])
                if not f:
                    continue
                rep = {"efficiency": 0.0, "status": "Bezczynny", "produced": {}, "consumed": {}}
                box = inbox.setdefault(n["id"], {})
                lvl_mult = 1.0 + 0.6 * (n["level"] - 1)
                mult = lvl_mult * staffing
                e_need = f.get("energy", 0) * lvl_mult * fx["energy"]
                e_got = min(box.pop(ENERGY, 0.0), e_need)
                if e_got < e_need - 1e-9:
                    cash = _dec(st, "cash")
                    buy = min(e_need - e_got, float(cash / GRID_PRICE))
                    cost = _money(GRID_PRICE * D(str(buy)))
                    if buy > 1e-9 and 0 < cost <= cash:
                        _add(st, "cash", -cost)
                        _pay_households(db, cost)
                        book["expense"] += cost
                        e_got += buy
                e_ratio = 1.0 if e_need <= 1e-9 else e_got / e_need
                if e_got > 0:
                    rep["consumed"][ENERGY] = round(e_got, 3)
                if f.get("store_capacity", 0) > 0:
                    for g, q in box.items():
                        stock[g] = stock.get(g, 0.0) + q
                    box.clear()
                    cap = f["store_capacity"] * mult * logistics * e_ratio * fx["retail"] * float(founding.modifiers(st)["demand"])
                    book["retail"] += cap
                    rep["efficiency"] = min(1.0, staffing * e_ratio)
                    rep["status"] = f"Sprzedaż do {round(cap, 1)} szt./h" if cap > 0 else "Brak personelu lub prądu"
                elif f.get("hashrate", 0) > 0:
                    # Koparka firmy zgłasza moc do wspólnej sieci VXC; bloki i nagrody liczy kopalnia serwera.
                    eff = min(1.0, e_ratio) * min(1.0, staffing)
                    h = f["hashrate"] * lvl_mult * eff * FARM_HASH_PER_UNIT
                    book["hashrate"] += h
                    rep["efficiency"] = eff
                    rep["status"] = f"Moc {round(h, 1)} MH/s w sieci {COIN}" if h > 0 else (
                        "Brak prądu (zbyt mało gotówki)" if e_ratio < 0.999 else "Za mało pracowników")
                else:
                    ratio = min(1.0, e_ratio)
                    needs = {g: q * mult * research for g, q in f.get("inputs", {}).items()}
                    got = {}
                    for g, need in needs.items():
                        have = min(box.get(g, 0.0), need)
                        if have < need - 1e-9 and n.get("auto_buy", True):
                            have += _acquire(db, m, st, books, g, need - have, active, books, contracts, company_by_id)
                        got[g] = have
                        if need > 1e-9:
                            ratio = min(ratio, have / need)
                    for g, need in needs.items():
                        used = need * ratio
                        delivered = box.get(g, 0.0)
                        bought = got[g] - min(delivered, need)
                        leftover = delivered + bought - used
                        if leftover > 1e-9:
                            stock[g] = stock.get(g, 0.0) + leftover
                        if used > 1e-9:
                            rep["consumed"][g] = round(used, 3)
                    for g in [g for g in box if g not in needs]:
                        stock[g] = stock.get(g, 0.0) + box[g]
                    box.clear()
                    scale = mult * research * ratio
                    boost = fx["output"] * (fx["raw"] if not f.get("inputs") else 1.0)
                    outputs = {g: q * scale * boost for g, q in f.get("outputs", {}).items()}
                    if f.get("makes_energy", 0) > 0:
                        outputs[ENERGY] = f["makes_energy"] * scale
                    rep["efficiency"] = max(0.0, min(1.0, ratio * min(1.0, staffing)))
                    missing = [g for g, need in needs.items() if need > 1e-9 and got[g] < need * 0.999]
                    rep["status"] = ("Za mało pracowników" if staffing < 0.999 and ratio > 0 else
                                     "Brak prądu (zbyt mało gotówki)" if e_ratio < 0.999 else
                                     "Brak: " + ", ".join(GOODS.get(g, {}).get("name", g) for g in missing) if missing else "Pełna produkcja")
                    if missing or e_ratio < 0.999:
                        book["shortage"] = True
                    for g, qty in outputs.items():
                        if qty <= 1e-9:
                            continue
                        rep["produced"][g] = round(qty, 3)
                        if g != ENERGY:
                            _track(m, "supply", g, qty)
                        left = qty
                        for l in [l for l in net["links"] if l["from"] == n["id"] and l["good"] == g]:
                            target = by_id.get(l["to"])
                            if not target:
                                continue
                            tbox = inbox.setdefault(target["id"], {})
                            give = min(left, max(0.0, node_need(target, g) - tbox.get(g, 0.0)))
                            if give > 1e-9:
                                tbox[g] = tbox.get(g, 0.0) + give
                                left -= give
                        if left > 1e-9 and g != ENERGY:
                            stock[g] = stock.get(g, 0.0) + left
                reports[str(n["id"])] = rep
            net["report"] = reports
            st["farm_hash"] = round(book["hashrate"], 3)
            for g in list(stock):
                stock[g] = min(stock[g], 5000.0 * fx["storage"])

        _settle_contracts(db, contracts, company_by_id, books)

        # Sprzedaż detaliczna: ludność kupuje koszyk w sklepach firm.
        budget = (get_balance(db, hid, "USD")[0] * D("0.01")).quantize(D("0.01"), rounding=ROUND_DOWN)
        cap_left = {id(st): books[id(st)]["retail"] for st in active}
        for gid, g in GOODS.items():
            if not g["consumer"]:
                continue
            price = _price(m, gid)
            goods_budget = (budget * D(str(g["basket"]))).quantize(D("0.01"), rounding=ROUND_DOWN)
            demand_units = float(goods_budget / price) if price > 0 else 0.0
            _track(m, "demand", gid, demand_units)
            offers = [(st, min(st["network"].get("stock", {}).get(gid, 0.0), cap_left[id(st)])) for st in active]
            offers = [(st, q) for st, q in offers if q > 1e-9]
            offered = sum(q for _, q in offers)
            if offered <= 1e-9 or demand_units <= 1e-9:
                continue
            sold = min(offered, demand_units)
            weights = [q * (1 + 0.04 * int(st.get("marketing_level", 0))) * (0.5 + float(st.get("reputation", 50)) / 100) for st, q in offers]
            wsum = sum(weights)
            for (st, q), w in zip(offers, weights):
                units = min(q, sold * w / wsum)
                revenue = (price * D(str(units))).quantize(D("0.01"), rounding=ROUND_DOWN)
                if units <= 1e-9 or revenue <= 0 or not _from_households(db, revenue):
                    continue
                _add(st, "cash", revenue)
                b = books[id(st)]
                b["revenue"] += revenue
                b["sold"] += units
                st["network"]["stock"][gid] -= units
                cap_left[id(st)] -= units
                _track(m, "sold", gid, units)

        _sell_to_hardware_shop(db, m, active, books)

        # Płace, reputacja, księgowość, IPO. Asystent AI gracza (Serwerownia AI) obniża płace jego firm.
        from . import ai_lab
        ai_discount = ai_lab.wage_discounts(db)
        for st in active:
            b = books[id(st)]
            if st.get("network", {}).get("nodes"):
                office_discount = max(0.8, 1.0 - 0.02 * int(st.get("office_level", 0)))
                ai_cut = 1.0 - ai_discount.get(st.get("owner_id"), 0.0)
                wages = _money(WAGE * int(st.get("employees", 1)) * D(str(office_discount * effects(st)["costs"] * ai_cut))
                               * founding.modifiers(st)["wage"])
                paid = min(wages, max(D("0"), _dec(st, "cash")))
                _add(st, "cash", -paid)
                _pay_households(db, paid)
                b["expense"] += paid
                delta = -0.6 if paid < wages else 0.08 if b["sold"] > 0 and not b["shortage"] else -0.05 if b["shortage"] else 0.0
            else:
                delta = 0.04 if b["revenue"] >= b["expense"] else -0.04
            st["reputation"] = min(100.0, max(0.0, float(st.get("reputation", 50.0)) + delta))
            # Czynsz i stała składka właściciela, potem księga podatkowa (podatek od przychodów i kosztów tej godziny).
            for kind, amount in zip(("rent_paid_total", "insurance_paid_total"), founding.fixed_hour(st)):
                paid = min(amount, max(D("0"), _dec(st, "cash")))
                if paid > 0:
                    _add(st, "cash", -paid)
                    _add(st, kind, paid)
                    _pay_households(db, paid)
                    b["expense"] += paid
            tax = founding.tax_hour(st, b["revenue"], b["expense"], _dec(st, "cash"))
            if tax > 0:
                _add(st, "cash", -tax)
                _pay_households(db, tax)
                b["expense"] += tax
            _add(st, "revenue_total", b["revenue"])
            _add(st, "expense_total", b["expense"])
            st["last_revenue"], st["last_expense"] = str(b["revenue"]), str(b["expense"])
            st["customers"] = int(int(st.get("customers", 0)) * 0.7 + b["sold"])
            st["operating_hours"] = int(st.get("operating_hours", 0)) + 1
            _sweep_escrow(db, st)
            if st.get("_ownerless") and st.get("stage") == "PUBLIC":
                _ownerless_dividend(db, st, b["expense"])
            if st.get("stage") == "IPO_REVIEW":
                st["ipo_review_hours"] = max(0, int(st.get("ipo_review_hours", 0)) - 1)
                if st["ipo_review_hours"] == 0:
                    _complete_ipo(db, st["_id"], st)
        _close_market_hour(m)
        _set_meta(db, "commodities", json.dumps(m))
        for st in comps:
            cid = st.pop("_id")
            st.pop("owner_id", None)
            st.pop("_ownerless", None)
            pending = st.pop("_pending_float", None)
            st.setdefault("events", [])
            del st["events"][20:]
            db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))
            if pending:
                st["_float_for"] = cid


def sell_ownerless_coins() -> int:
    """Spółka bez właściciela nie ma kto sprzedać urobku koparek: system wystawia monety z rachunku giełdowego
    zleceniem rynkowym, a wpływ trafia do kasy (stąd dywidendy dla akcjonariuszy). Zwraca liczbę spółek."""
    from .engine import place_order
    from .schemas import OrderIn
    with connect() as db:
        init_tables(db)
        rows = [(r["id"], r["deleted"], json.loads(r["state"])) for r in db.execute(
            "SELECT c.id, c.state, a.deleted FROM player_companies c JOIN accounts a ON a.id=c.owner_id")]
    done = 0
    for cid, deleted, st in rows:
        acc = st.get("treasury_account")
        if st.get("stage") != "PUBLIC" or not (deleted or st.get("ownerless")) or not acc:
            continue
        with connect() as db:
            qty = get_balance(db, acc, COIN)[0].quantize(D("0.00000001"), rounding=ROUND_DOWN)
        if qty <= 0:
            continue
        try:
            place_order(acc, OrderIn(symbol=COIN, side="sell", order_type="market", quantity=str(qty)))
        except HTTPException:
            continue   # brak rynku – monety poczekają do następnej godziny
        except Exception:
            log.exception("Sprzedaż urobku spółki BIZ-%s bez właściciela nie powiodła się", cid)
            continue
        with transaction() as db:
            row = db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()
            cur = json.loads(row["state"])
            got = _sweep_treasury(db, cur)
            if got > 0:
                cur.setdefault("events", []).insert(0, f"Sprzedaż urobku bez właściciela: +{got} USD")
                del cur["events"][20:]
            _save(db, cid, cur)
        done += 1
    return done


def ipo_float_orders() -> None:
    """Po debiucie: konto emitenta wystawia 25% akcji po cenie emisyjnej (prawdziwa księga zleceń)."""
    from .engine import place_order
    from .schemas import OrderIn
    with connect() as db:
        rows = db.execute("SELECT id,state FROM player_companies").fetchall()
    for r in rows:
        st = json.loads(r["state"])
        acc, ticker = st.get("ipo_escrow_account"), st.get("ipo_symbol")
        if not acc or st.get("ipo_float_listed"):
            continue
        with connect() as db:
            qty = get_balance(db, acc, ticker)[0]
        if qty > 0:
            try:
                place_order(acc, OrderIn(symbol=ticker, side="sell", order_type="limit", quantity=str(qty), price=st.get("ipo_price", "1")))
            except Exception:
                continue
        with transaction() as db:
            row = db.execute("SELECT state FROM player_companies WHERE id=?", (r["id"],)).fetchone()
            cur = json.loads(row["state"])
            cur["ipo_float_listed"] = True
            db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(cur), r["id"]))


def tick(game_minutes: float) -> None:
    """Wołane z pętli serwera: co pełną godzinę gry jedna godzina gospodarki firm.

    Licznik minut przesuwa się dopiero po udanej godzinie, więc awaria nie „zjada” czasu gry.
    Dopóki godzina się nie udaje, flaga economy_error wstrzymuje nagrody koparek firm i jest widoczna w aplikacji."""
    with transaction() as db:
        init_tables(db)
        acc = float(_meta(db, "minutes", "0")) + game_minutes
        _set_meta(db, "minutes", str(acc))
    hours = 0
    while acc >= 60 and hours < 48:
        try:
            economy_hour()
        except Exception as error:
            with transaction() as db:
                _set_meta(db, "economy_error", f"Gospodarka firm wstrzymana: {type(error).__name__}")
            raise
        hours += 1
        acc -= 60
        with transaction() as db:
            _set_meta(db, "minutes", str(acc))
            _set_meta(db, "economy_error", "")
    if hours:
        ipo_float_orders()
        sell_ownerless_coins()
