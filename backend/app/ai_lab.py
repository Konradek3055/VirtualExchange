"""Laboratorium AI: trening modeli językowych na kartach z kopalni i sprzedaż dostępu do nich (API).

Model jest uproszczony, ale oparty na prawdziwych zależnościach:
  - Koszt treningu: C ≈ 6·N·D operacji (N – parametry, D – tokeny danych).
  - Jakość: prawo skalowania Chinchilla (Hoffmann i in. 2022): L(N, D) = E + A/N^α + B/D^β.
    Optimum przy danym budżecie to ok. 20 tokenów na parametr – za mały albo za duży model marnuje moc.
  - Pamięć: trening z pełnym shardowaniem (ZeRO-3/FSDP) potrzebuje ok. 16 B na parametr (wagi, gradienty,
    stan Adama); z VRAM-u ok. 20% idzie na aktywacje. To pamięć kart ogranicza rozmiar modelu, nie tylko moc.
  - Wydajność: realnie wykorzystana moc (MFU) 30% na kartach konsumenckich, 42% na profesjonalnych.
    W ramie górniczej karty siedzą na riserach PCIe x1 – każda kolejna karta wnosi coraz mniej; w serwerze
    z NVLink skalowanie jest prawie liniowe. Kilka ram/serwerów łączy wolniejsza sieć (−15%).
  - Rynek: klienci wybierają model według jakości i ceny (model logitowy), konkurują z laboratoriami spoza gry,
    które z czasem się poprawiają, i z modelami innych graczy. Płacą gospodarstwa domowe (pieniądz krąży).
  - Prąd i ciepło kart liczy kopalnia (ramy w trybie „AI”); bezczynne karty pobierają ok. 15% mocy.
"""
from __future__ import annotations

import json
import math
from decimal import ROUND_DOWN, Decimal

from fastapi import HTTPException

from .db import connect, transaction

E, A, B, ALPHA, BETA = 1.69, 406.4, 410.7, 0.34, 0.28
TRAIN_BYTES_PER_PARAM = 16.0
SERVE_BYTES_PER_PARAM = 2.0
VRAM_USABLE = 0.8
MFU = {"consumer": 0.30, "pro": 0.42}
FABRIC_PENALTY = {"risers": 0.45, "nvlink": 0.03}
MULTI_NODE = 0.85
MIN_PARAMS, MAX_PARAMS = 1e7, 5e11
MIN_TOKENS = 1e8
MAX_MODELS = 8
IDLE_POWER = 0.15

DATASETS = [
    dict(id="web", name="Korpus z internetu (filtrowany)", usd_per_b=25.0, quality=1.0, max_b=15000.0,
         note="Dużo i tanio, sporo szumu."),
    dict(id="code", name="Kod i matematyka", usd_per_b=90.0, quality=1.25, max_b=3000.0,
         note="Uczy rozumowania – każdy token wart więcej."),
    dict(id="licensed", name="Licencjonowane książki i prasa", usd_per_b=320.0, quality=1.45, max_b=800.0,
         note="Najlepsza jakość, drogo i mało."),
]
DATA = {d["id"]: d for d in DATASETS}

# Laboratoria spoza gry: jakość rośnie z czasem gry (punkty na dobę), więc stary model traci klientów.
NPC_LABS = [
    dict(name="Otwarte modele społeczności", score=52.0, price=0.4, growth=0.15),
    dict(name="Średnie laboratorium", score=70.0, price=2.0, growth=0.25),
    dict(name="Czołowe laboratorium", score=84.0, price=9.0, growth=0.3),
]
MARKET_TOKENS_PER_HOUR = 3e8      # cały rynek zapytań do modeli (tokeny na godzinę gry)
OUTSIDE_UTILITY = 5.0             # klienci, którzy wolą nie płacić za AI
QUALITY_WEIGHT, PRICE_WEIGHT = 0.08, 1.2


class AiError(HTTPException):
    def __init__(self, msg: str, code: int = 400):
        super().__init__(code, msg)


# ------------------------------------------------------------------ fizyka modelu

def loss(params: float, tokens_eff: float) -> float:
    return E + A / params ** ALPHA + B / tokens_eff ** BETA


def score(l: float) -> float:
    """Wynik w benchmarku 0–100 z błędu modelu (strata 3,5 → 0, 1,85 → 100)."""
    return round(max(0.0, min(100.0, 100.0 * (3.5 - l) / (3.5 - 1.85))), 1)


def optimal_tokens(params: float) -> float:
    return 20.0 * params


def cluster(farm: dict, ai_units: list, throttle: float) -> dict:
    """Klaster z ram/serwerów w trybie AI, które pracowały w tej godzinie: moc efektywna i pamięć."""
    from . import mining
    nodes = []
    for u in ai_units:
        rig = mining.HW[u["device"]["model"]]
        mode = u["device"].get("mode", "std")
        cards = [c for c in mining._gpus_on(farm, u["device"]["id"]) if not c.get("broken")]
        if not cards:
            continue
        flops = sum(mining.HW[c["model"]].get("tflops", 0.0) * mining._cond_mult(c["condition"]) * mining.MODE_HASH[mode]
                    * MFU[mining.HW[c["model"]].get("segment", "consumer")] for c in cards)
        fabric = rig.get("fabric", "risers")
        scale = 1.0 / (1.0 + FABRIC_PENALTY[fabric] * (len(cards) - 1))
        nodes.append(dict(cards=len(cards), flops=flops * scale, peak=sum(mining.HW[c["model"]].get("tflops", 0.0) for c in cards),
                          vram=sum(mining.HW[c["model"]].get("vram", 0) for c in cards), fabric=fabric,
                          pro=sum(1 for c in cards if mining.HW[c["model"]].get("segment") == "pro")))
    if not nodes:
        return {}
    eff = sum(n["flops"] for n in nodes) * (MULTI_NODE if len(nodes) > 1 else 1.0) * throttle
    vram = sum(n["vram"] for n in nodes)
    return dict(cards=sum(n["cards"] for n in nodes), nodes=len(nodes), tflops_peak=round(sum(n["peak"] for n in nodes), 1),
                tflops_eff=round(eff, 2), vram_gb=vram, pro_cards=sum(n["pro"] for n in nodes),
                fabric="nvlink" if all(n["fabric"] == "nvlink" for n in nodes) else "risers",
                max_params=max_train_params(vram), throttle=round(throttle, 3))


def max_train_params(vram_gb: float) -> float:
    return vram_gb * 1e9 * VRAM_USABLE / TRAIN_BYTES_PER_PARAM


def max_serve_params(vram_gb: float) -> float:
    return vram_gb * 1e9 * VRAM_USABLE / SERVE_BYTES_PER_PARAM


def estimate(params: float, tokens: float, dataset: str, cl: dict) -> dict:
    ds = DATA[dataset]
    flops = 6.0 * params * tokens
    l = loss(params, tokens * ds["quality"])
    eff = (cl or {}).get("tflops_eff", 0.0)
    hours = flops / (eff * 1e12 * 3600.0) if eff > 0 else None
    return dict(params=params, tokens=tokens, dataset=dataset, flops=flops, loss=round(l, 4), score=score(l),
                data_cost=round(tokens / 1e9 * ds["usd_per_b"], 2), hours=round(hours, 2) if hours is not None else None,
                memory_gb=round(params * TRAIN_BYTES_PER_PARAM / VRAM_USABLE / 1e9, 1),
                fits=bool(cl) and params <= cl.get("max_params", 0.0),
                tokens_per_param=round(tokens / params, 1), optimal_tokens=optimal_tokens(params))


# ------------------------------------------------------------------ stan

def farm_cluster(farm: dict | None) -> dict:
    """Klaster z ostatniej godziny farmy; pusta farma (sprzedany sprzęt) nie ma klastra."""
    if not farm or not farm.get("devices"):
        return {}
    return farm.get("ai_cluster") or {}


def _serving(lab: dict, m: dict) -> bool:
    return bool(m.get("deployed")) and not lab.get("job") and not m.get("serving_note")


def init_tables(db) -> None:
    db.execute("CREATE TABLE IF NOT EXISTS ai_labs(account_id INTEGER PRIMARY KEY, state TEXT NOT NULL)")


def _new() -> dict:
    return dict(seq=0, job=None, models=[], revenue_total=0.0, last_hour=None, events=[])


def _lab(db, account_id: int) -> dict:
    row = db.execute("SELECT state FROM ai_labs WHERE account_id=?", (account_id,)).fetchone()
    return json.loads(row["state"]) if row else _new()


def _save(db, account_id: int, lab: dict) -> None:
    db.execute("INSERT INTO ai_labs(account_id,state) VALUES(?,?) ON CONFLICT(account_id) DO UPDATE SET state=excluded.state",
               (account_id, json.dumps(lab)))


def _event(lab: dict, label: str, text: str, tone: str = "info") -> None:
    lab["events"].insert(0, dict(t=label, text=text, tone=tone))
    del lab["events"][20:]


def _npc_offers(now_min: float) -> list[dict]:
    days = now_min / 1440.0
    return [dict(name=n["name"], owner="", score=round(min(97.0, n["score"] + n["growth"] * days), 1), price=n["price"], npc=True)
            for n in NPC_LABS]


def _utility(sc: float, price: float) -> float:
    return QUALITY_WEIGHT * sc - PRICE_WEIGHT * math.log(max(0.01, price))


def _shares(offers: list[dict]) -> list[float]:
    us = [_utility(o["score"], o["price"]) for o in offers]
    top = max(us + [OUTSIDE_UTILITY])
    ex = [math.exp(u - top) for u in us]
    denom = sum(ex) + math.exp(OUTSIDE_UTILITY - top)
    return [x / denom for x in ex]


# ------------------------------------------------------------------ krok symulacji

def step(db, farms: dict, hours: float, now_min: float, time_label: str) -> dict[int, float]:
    """Godzina laboratoriów: postęp treningów i sprzedaż API. Zwraca przychód USD na konto (do podsumowań farmy)."""
    from . import mining, production
    init_tables(db)
    labs = {r["account_id"]: json.loads(r["state"]) for r in db.execute(
        "SELECT l.account_id, l.state FROM ai_labs l JOIN accounts a ON a.id=l.account_id WHERE a.banned=0 AND a.deleted=0")}
    # 1) trening
    for acc, lab in labs.items():
        job = lab.get("job")
        cl = farm_cluster(farms.get(acc))
        if not job:
            continue
        if not cl or cl.get("tflops_eff", 0.0) <= 0:
            job["stalled"] = "Klaster nie liczy: brak prądu, wybity bezpiecznik albo żadna rama nie jest w trybie AI."
            continue
        if job["params"] > cl["max_params"]:
            job["stalled"] = f"Za mało pamięci kart: model potrzebuje {job['params'] * TRAIN_BYTES_PER_PARAM / VRAM_USABLE / 1e9:.0f} GB, klaster ma {cl['vram_gb']} GB."
            continue
        job.pop("stalled", None)
        job["flops_done"] = min(job["flops"], job["flops_done"] + cl["tflops_eff"] * 1e12 * 3600.0 * hours)
        job["hours"] = job.get("hours", 0.0) + hours
        if job["flops_done"] >= job["flops"]:
            l = loss(job["params"], job["tokens"] * DATA[job["dataset"]]["quality"])
            lab["seq"] += 1
            model = dict(id=lab["seq"], name=job["name"], params=job["params"], tokens=job["tokens"], dataset=job["dataset"],
                         loss=round(l, 4), score=score(l), trained_hours=round(job["hours"], 1), created=time_label,
                         deployed=False, price=1.0, served_tokens=0.0, revenue=0.0)
            lab["models"].insert(0, model)
            # Przy limicie znika najstarszy model, który nie obsługuje klientów.
            while len(lab["models"]) > MAX_MODELS:
                old = next((x for x in reversed(lab["models"]) if not x.get("deployed")), lab["models"][-1])
                lab["models"].remove(old)
            lab["job"] = None
            _event(lab, time_label, f"Trening zakończony: {model['name']} – wynik {model['score']}/100.", "good")
    # 2) rynek API: laboratoria spoza gry + modele graczy, których klaster nie trenuje i mieści model
    offers = _npc_offers(now_min)
    serving = []
    for acc, lab in labs.items():
        cl = farm_cluster(farms.get(acc))
        for m in lab["models"]:
            if not m.get("deployed"):
                continue
            if lab.get("job") or not cl or cl.get("tflops_eff", 0.0) <= 0 or m["params"] > max_serve_params(cl.get("vram_gb", 0)):
                m["serving_note"] = ("Klaster trenuje – model nie obsługuje klientów." if lab.get("job") else
                                     "Za mało pamięci albo klaster nie pracuje.")
                continue
            m.pop("serving_note", None)
            capacity = cl["tflops_eff"] * 1e12 * 3600.0 / (2.0 * m["params"])     # tokeny na godzinę
            offers.append(dict(name=m["name"], owner_id=acc, score=m["score"], price=m["price"], npc=False))
            serving.append((acc, m, capacity))
    shares = _shares(offers)
    due: dict[int, tuple[float, float, float, dict]] = {}
    for (acc, m, capacity), share in zip(serving, shares[len(NPC_LABS):]):
        demand = MARKET_TOKENS_PER_HOUR * share * hours
        served = min(demand, capacity * hours)
        due[acc] = (served, served / 1e6 * m["price"], share, m)
    revenue: dict[int, float] = {}
    if due:
        hh = production.households(db)
        remaining = mining._usd(db, hh)
        total = sum(v[1] for v in due.values())
        scale = min(1.0, float(remaining) / total) if total > 0 else 0.0      # klienci nie zapłacą więcej, niż mają
        for acc, (served, usd, share, m) in due.items():
            lab = labs[acc]
            # Grosze poniżej 0,01 USD przechodzą na następną godzinę zamiast znikać; wypłata nigdy nie przekracza kasy.
            owed = Decimal(repr(usd * scale)) + Decimal(str(lab.get("revenue_carry", "0")))
            pay = min(owed.quantize(Decimal("0.01"), rounding=ROUND_DOWN), remaining)
            lab["revenue_carry"] = str(max(Decimal("0"), owed - pay))
            if pay > 0:
                mining._transfer_usd(db, hh, acc, pay)
                remaining -= pay
            m["served_tokens"] = m.get("served_tokens", 0.0) + served * scale
            m["revenue"] = round(m.get("revenue", 0.0) + float(pay), 2)
            lab["revenue_total"] = round(lab.get("revenue_total", 0.0) + float(pay), 2)
            lab["last_hour"] = dict(share=round(share, 4), tokens=served * scale / max(hours, 1e-9), revenue=float(pay) / max(hours, 1e-9))
            revenue[acc] = float(pay)
    for acc, lab in labs.items():
        if acc not in due:
            lab["last_hour"] = None
        farm = farms.get(acc)
        if farm is not None:
            # Karty w trybie AI pracują pełną mocą tylko przy treningu albo obsłudze klientów.
            farm["ai_busy"] = bool(lab.get("job")) or acc in due
        _save(db, acc, lab)
    return revenue


# ------------------------------------------------------------------ API

def _cluster_of(db, account_id: int) -> dict:
    from . import mining
    return farm_cluster(mining._farm(db, account_id))


def view(account_id: int) -> dict:
    from . import mining
    with transaction() as db:
        init_tables(db)
        return _view(db, account_id, mining._game_minutes(db))


def _view(db, account_id: int, now_min: float) -> dict:
    lab = _lab(db, account_id)
    cl = _cluster_of(db, account_id)
    job = lab.get("job")
    if job:
        left = job["flops"] - job["flops_done"]
        eff = cl.get("tflops_eff", 0.0)
        job = dict(job, progress=round(job["flops_done"] / job["flops"], 4),
                   hours_left=round(left / (eff * 1e12 * 3600.0), 1) if eff > 0 else None)
    # Rynek do podglądu: laboratoria spoza gry i udostępnione modele wszystkich graczy.
    offers = _npc_offers(now_min)
    names = {r["id"]: r["username"] for r in db.execute("SELECT id, username FROM accounts")}
    # Te same warunki co przy rozliczeniu: konto aktywne, model udostępniony i faktycznie obsługuje klientów.
    for r in db.execute("SELECT l.account_id, l.state FROM ai_labs l JOIN accounts a ON a.id=l.account_id "
                        "WHERE a.banned=0 AND a.deleted=0"):
        other = json.loads(r["state"])
        for m in other.get("models", []):
            if _serving(other, m):
                offers.append(dict(name=m["name"], owner=names.get(r["account_id"], "?"), score=m["score"], price=m["price"],
                                   npc=False, mine=r["account_id"] == account_id))
    for o, sh in zip(offers, _shares(offers)):
        o["share"] = round(sh, 4)
    offers.sort(key=lambda o: -o["score"])
    return dict(cluster=cl, datasets=DATASETS, job=job, models=lab["models"], revenue_total=lab.get("revenue_total", 0.0),
                last_hour=lab.get("last_hour"), events=lab["events"], market=offers,
                constants=dict(train_bytes_per_param=TRAIN_BYTES_PER_PARAM, vram_usable=VRAM_USABLE, mfu=MFU,
                               market_tokens_per_hour=MARKET_TOKENS_PER_HOUR))


def _num(body: dict, key: str, lo: float, hi: float) -> float:
    try:
        v = float(body.get(key))
    except (TypeError, ValueError, OverflowError):
        raise AiError(f"Nieprawidłowa wartość: {key}")
    if not math.isfinite(v) or v < lo or v > hi:
        raise AiError(f"{key}: dozwolone od {lo:g} do {hi:g}")
    return v


def action(account_id: int, op: str, body: dict) -> dict:
    from . import mining, production
    with transaction() as db:
        init_tables(db)
        now_min = mining._game_minutes(db)
        lab = _lab(db, account_id)
        cl = _cluster_of(db, account_id)
        label = mining._time_label(now_min)
        if op in ("estimate", "train"):
            params = _num(body, "params_b", MIN_PARAMS / 1e9, MAX_PARAMS / 1e9) * 1e9
            tokens = _num(body, "tokens_b", MIN_TOKENS / 1e9, 20000.0) * 1e9
            dataset = str(body.get("dataset", "web"))
            if dataset not in DATA:
                raise AiError("Nieznany zbiór danych")
            est = estimate(params, tokens, dataset, cl)
            if op == "estimate":
                return est
            if lab.get("job"):
                raise AiError("Klaster już trenuje model – poczekaj albo przerwij trening")
            if not cl:
                raise AiError("Brak klastra AI: w Kopalni przełącz ramę albo serwer z kartami na tryb „AI”")
            if not est["fits"]:
                raise AiError(f"Model nie zmieści się w pamięci kart: potrzeba ok. {est['memory_gb']:.0f} GB, "
                              f"klaster ma {cl['vram_gb']} GB (maks. {cl['max_params'] / 1e9:.2f} mld parametrów)")
            if tokens / 1e9 > DATA[dataset]["max_b"]:
                raise AiError(f"Ten zbiór ma najwyżej {DATA[dataset]['max_b']:g} mld tokenów")
            name = str(body.get("name", "")).strip()
            if not 2 <= len(name) <= 40:
                raise AiError("Nazwa modelu: 2–40 znaków")
            cost = Decimal(str(est["data_cost"]))
            if mining._usd(db, account_id) < cost:
                raise AiError(f"Dane kosztują {cost} USD – za mało środków")
            if cost > 0:
                mining._transfer_usd(db, account_id, production.households(db), cost)
            lab["job"] = dict(name=name, params=params, tokens=tokens, dataset=dataset, flops=est["flops"], flops_done=0.0,
                              hours=0.0, started=label, data_cost=float(cost))
            _event(lab, label, f"Start treningu: {name} ({params / 1e9:.2f} mld parametrów, {tokens / 1e9:.0f} mld tokenów).")
        elif op == "cancel":
            if not lab.get("job"):
                raise AiError("Nic się nie trenuje")
            _event(lab, label, f"Przerwano trening: {lab['job']['name']} (koszt danych przepadł).", "bad")
            lab["job"] = None
        elif op in ("deploy", "undeploy", "delete"):
            mid = int(_num(body, "model", 1, 2 ** 31))
            m = next((x for x in lab["models"] if x["id"] == mid), None)
            if m is None:
                raise AiError("Nie ma takiego modelu", 404)
            if op == "deploy":
                price = round(_num(body, "price", 0.05, 100.0), 2)
                for x in lab["models"]:
                    x["deployed"] = False        # jeden model naraz obsługuje klientów
                m.update(deployed=True, price=price)
                _event(lab, label, f"Udostępniono {m['name']} po {price} USD za 1 mln tokenów.", "good")
            elif op == "undeploy":
                m["deployed"] = False
            else:
                lab["models"].remove(m)
        else:
            raise AiError("Nieznana operacja laboratorium", 404)
        _save(db, account_id, lab)
        # Prąd kart w trybie AI liczy kopalnia: od razu pełny pobór przy treningu albo obsłudze klientów, inaczej bieg jałowy.
        farm = mining._farm(db, account_id)
        if farm.get("devices"):
            busy = bool(lab.get("job")) or any(m.get("deployed") for m in lab["models"])
            if farm.get("ai_busy") != busy:
                farm["ai_busy"] = busy
                mining._save_farm(db, account_id, farm)
        return _view(db, account_id, now_min)
