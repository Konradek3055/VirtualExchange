"""Serwerownia AI: budowa serwerów, trening, dostrajanie, badania i używanie modeli językowych.

Wszystko liczy serwer gry w pętli kopalni – także gdy gracz ma wyłączoną aplikację.

Model jest uproszczony, ale oparty na prawdziwych zależnościach:
  - Koszt treningu: C ≈ 6·N·D operacji (N – parametry, D – tokeny). LoRA ≈ 4·N·D (bez gradientów wag).
  - Jakość: prawo skalowania Chinchilla (Hoffmann i in. 2022): L(N, D) = E + A/N^α + B/D^β; optimum ok. 20 tokenów/parametr.
  - Pamięć: pełny trening ok. 16 B/parametr w pamięci kart (wagi, gradienty, stan Adama, shardowane między kartami).
    Offload (ZeRO-Offload) trzyma stan optymalizatora w RAM serwera: 4 B/parametr na kartach + 12 B w RAM, ale wolniej.
    LoRA: zamrożone wagi w FP16 ≈ 2,2 B/parametr. Serwowanie: 2 B/parametr, po kwantyzacji int4 ≈ 0,6 B.
  - Wydajność: realnie wykorzystana moc (MFU) 30% na kartach do gier, 42% na profesjonalnych. Procesor musi nadążyć
    z danymi, karty w serwerze PCIe tracą na komunikacji, w HGX z NVLink prawie nie. Kilka serwerów łączy sieć
    (25/100 GbE, InfiniBand) – im wolniejsza, tym gorzej się to skaluje.
  - Serwowanie: generowanie tokenów ogranicza moc albo (częściej) przepustowość pamięci kart przy paczce 32 zapytań.
  - Serwerownia: limit mocy, PUE (narzut chłodzenia), cena prądu i czynsz. Bezczynne karty biorą ok. 15% mocy.
  - Rynek: trzy segmenty (czat, kod, biznes). Klienci wybierają model według jakości w segmencie i ceny (model
    logitowy) – spośród modeli graczy i laboratoriów spoza gry, które z czasem się poprawiają. Płacą gospodarstwa
    domowe; dane, licencje i pensje badaczy też trafiają do gospodarstw – pieniądze krążą, nie biorą się znikąd.
  - Asystent w firmach: własny model obsługuje pracowników firm gracza i obniża koszt płac (do 20%).
"""
from __future__ import annotations

import json
import math
from decimal import ROUND_DOWN, Decimal

from fastapi import HTTPException

from .db import transaction

E, A, B, ALPHA, BETA = 1.69, 406.4, 410.7, 0.34, 0.28
TRAIN_BPP = 16.0
OFFLOAD_GPU_BPP, OFFLOAD_RAM_BPP, OFFLOAD_SPEED = 4.0, 12.0, 0.55
LORA_BPP = 2.2
SERVE_BPP, QUANT_BPP = 2.0, 0.6
VRAM_USABLE, RAM_USABLE = 0.8, 0.85
DISK_BYTES_PER_TOKEN = 6.0
MFU = {"consumer": 0.30, "pro": 0.42}
FABRIC_PENALTY = {"pcie": 0.12, "nvlink": 0.03}
SERVE_BATCH = 32
IDLE_LOAD = 0.15
MAX_MODELS = 10
MAX_DEPLOYED = 3
MIN_PARAMS, MAX_PARAMS = 1e7, 1e12

DC_LOCATIONS = [
    dict(id="office", name="Szafa serwerowa w biurze", servers=2, max_kw=4.0, power=0.22, pue=1.7, rent_day=0.0, price=0.0,
         description="Gniazdka biurowe i klimatyzator. Na start i do testów."),
    dict(id="colo", name="Kolokacja w centrum danych", servers=8, max_kw=45.0, power=0.15, pue=1.4, rent_day=90.0, price=8000.0,
         description="Wynajęta klatka z zasilaniem awaryjnym i chłodzeniem. Opłata za podłączenie i czynsz."),
    dict(id="hall", name="Własna hala z chłodzeniem cieczą", servers=48, max_kw=600.0, power=0.075, pue=1.12, rent_day=450.0,
         price=150000.0, description="Przyłącze średniego napięcia, chłodzenie cieczą, tani prąd przemysłowy."),
]
DC = {l["id"]: l for l in DC_LOCATIONS}

DATASETS = [
    dict(id="web", name="Korpus z internetu (filtrowany)", usd_per_b=25.0, quality=1.0, max_b=15000.0,
         note="Dużo i tanio, sporo szumu."),
    dict(id="code", name="Kod i matematyka", usd_per_b=90.0, quality=1.25, max_b=3000.0,
         note="Uczy rozumowania – każdy token wart więcej."),
    dict(id="licensed", name="Licencjonowane książki i prasa", usd_per_b=320.0, quality=1.45, max_b=800.0,
         note="Najlepsza jakość, drogo i mało."),
]
DATA = {d["id"]: d for d in DATASETS}

SEGMENTS = [
    dict(id="chat", name="Czat i asystenci", demand=0.5),
    dict(id="code", name="Programowanie", demand=0.3),
    dict(id="business", name="Biznes, finanse i prawo", demand=0.2),
]
SEG_IDS = [s["id"] for s in SEGMENTS]

FT_DATA = {
    "chat": dict(name="Rozmowy i instrukcje pisane przez ludzi", usd_per_b=500.0, max_b=20.0),
    "code": dict(name="Zadania programistyczne z testami", usd_per_b=250.0, max_b=50.0),
    "business": dict(name="Dokumenty finansowe i prawne (licencja)", usd_per_b=900.0, max_b=10.0),
}
FT_CAP = {"full": 15.0, "lora": 12.0}
RLHF_CHAT_BONUS = 5.0

OPEN_MODELS = [
    dict(id="open1b", name="Otwarty model 1B", params=1e9, tokens=1e11, license=0.0),
    dict(id="open3b", name="Otwarty model 3B", params=3e9, tokens=3e11, license=4000.0),
    dict(id="open8b", name="Otwarty model 8B", params=8e9, tokens=1e12, license=18000.0),
]
OPEN = {m["id"]: m for m in OPEN_MODELS}

RESEARCH = [
    dict(id="data_filter", name="Filtrowanie danych", flops=3e19, usd=12000.0, requires="",
         effect="Dane do pretreningu warte o 15% więcej."),
    dict(id="quant", name="Kwantyzacja do serwowania (int4)", flops=2e19, usd=9000.0, requires="",
         effect="Serwowany model zajmuje ok. 3× mniej pamięci kart; wynik −0,5."),
    dict(id="fp8", name="Trening w FP8", flops=8e19, usd=25000.0, requires="",
         effect="Trening 1,6× szybszy na kartach z FP8 (NX 4080/4090, L20, H90, B100)."),
    dict(id="spec", name="Dekodowanie spekulatywne", flops=5e19, usd=18000.0, requires="quant",
         effect="Serwowanie 1,7× szybsze."),
    dict(id="rlhf", name="Uczenie ze wzmocnieniem z ocen ludzi (RLHF)", flops=1.5e20, usd=40000.0, requires="",
         effect="Dostrajanie czatu sięga 5 punktów wyżej."),
    dict(id="moe", name="Mieszanka ekspertów (MoE)", flops=6e20, usd=90000.0, requires="data_filter",
         effect="Pretrening zużywa 35% mniej obliczeń przy tej samej jakości."),
]
RES = {r["id"]: r for r in RESEARCH}

# Laboratoria spoza gry: jakość rośnie z czasem gry (punkty na dobę), więc stary model traci klientów.
NPC_LABS = [
    dict(name="Otwarte modele społeczności", score=74.0, price=0.3, growth=0.08, skills=dict(chat=3.0, code=3.0, business=0.0)),
    dict(name="Średnie laboratorium", score=82.0, price=1.5, growth=0.12, skills=dict(chat=6.0, code=5.0, business=3.0)),
    dict(name="Czołowe laboratorium", score=88.0, price=8.0, growth=0.15, skills=dict(chat=9.0, code=8.0, business=6.0)),
]
MARKET_TOKENS_PER_HOUR = 1.2e8     # cały rynek zapytań do modeli (tokeny na godzinę gry)
OUTSIDE_UTILITY = 5.5
QUALITY_WEIGHT, PRICE_WEIGHT = 0.08, 1.2
ASSIST_TOKENS_PER_EMPLOYEE = 1.5e5      # tokeny na pracownika na godzinę gry
ASSIST_MAX_DISCOUNT = 0.2
ROLES = ("train", "serve", "off")


class AiError(HTTPException):
    def __init__(self, msg: str, code: int = 400):
        super().__init__(code, msg)


# ------------------------------------------------------------------ fizyka modelu

def loss(params: float, tokens_eff: float) -> float:
    return E + A / params ** ALPHA + B / tokens_eff ** BETA


def score(l: float) -> float:
    """Wynik ogólny 0–100 z błędu modelu (strata 3,5 → 0, 1,85 → 100)."""
    return round(max(0.0, min(100.0, 100.0 * (3.5 - l) / (3.5 - 1.85))), 1)


def ft_scale(params: float) -> float:
    """Ile tokenów dostrajania daje ok. 63% możliwego zysku (większy model potrzebuje więcej)."""
    return 4e8 * (params / 1e9) ** 0.5


def ft_gain(skill: float, cap: float, tokens: float, params: float) -> float:
    return round(skill + max(0.0, cap - skill) * (1.0 - math.exp(-tokens / ft_scale(params))), 2)


def quality(m: dict, seg: str, quant: bool) -> float:
    return m["score"] + m.get("skills", {}).get(seg, 0.0) - (0.5 if quant else 0.0)


# ------------------------------------------------------------------ stan

def init_tables(db) -> None:
    db.execute("CREATE TABLE IF NOT EXISTS ai_labs(account_id INTEGER PRIMARY KEY, state TEXT NOT NULL)")


def _new() -> dict:
    return dict(seq=0, job=None, models=[], revenue_total=0.0, revenue_carry="0", last_hour=None, events=[],
                dc=dict(location="office", owned=["office"], no_power=False, it_kw=0.0, bill_hour=0.0, power_cost_total=0.0),
                research=[], assist=dict(model=0, discount=0.0, coverage=0.0, employees=0))


def _fix(lab: dict) -> dict:
    """Uzupełnia stan zapisany przez starszą wersję serwerowni."""
    base = _new()
    for k, v in base.items():
        lab.setdefault(k, v)
    if not isinstance(lab.get("dc"), dict):
        lab["dc"] = base["dc"]
    for k, v in base["dc"].items():
        lab["dc"].setdefault(k, v)
    if lab["dc"]["location"] not in DC:
        lab["dc"]["location"] = "office"
    job = lab.get("job")
    if job and "kind" not in job:
        # Zadanie ze starszej wersji (sam pretrening).
        job.update(kind="pretrain", method="full", offload=False,
                   tokens_eff=job["tokens"] * DATA.get(job.get("dataset", "web"), DATA["web"])["quality"])
    for m in lab["models"]:
        m.setdefault("skills", {s: 0.0 for s in SEG_IDS})
        m.setdefault("origin", "pretrain")
    return lab


def _lab(db, account_id: int) -> dict:
    row = db.execute("SELECT state FROM ai_labs WHERE account_id=?", (account_id,)).fetchone()
    return _fix(json.loads(row["state"])) if row else _new()


def _save(db, account_id: int, lab: dict) -> None:
    db.execute("INSERT INTO ai_labs(account_id,state) VALUES(?,?) ON CONFLICT(account_id) DO UPDATE SET state=excluded.state",
               (account_id, json.dumps(lab)))


def _event(lab: dict, label: str, text: str, tone: str = "info") -> None:
    lab["events"].insert(0, dict(t=label, text=text, tone=tone))
    del lab["events"][20:]


def _npc_offers(now_min: float) -> list[dict]:
    days = now_min / 1440.0
    return [dict(name=n["name"], owner="", npc=True, price=n["price"],
                 score=round(min(97.0, n["score"] + n["growth"] * days), 1), skills=n["skills"]) for n in NPC_LABS]


def _utility(q: float, price: float) -> float:
    return QUALITY_WEIGHT * q - PRICE_WEIGHT * math.log(max(0.01, price))


NEST_MU = 0.15      # podobieństwo modeli jednego dostawcy (0 = klient widzi tylko najlepszy, 1 = zwykły logit)


def _shares(qualities: list[float], prices: list[float], groups: list | None = None) -> list[float]:
    """Udziały w rynku z zagnieżdżonego logitu: klient wybiera dostawcę, potem jego model. Kilka kopii tego samego
    modelu u jednego gracza prawie nie zwiększa jego udziału (bez tego „czerwony i niebieski autobus” mnożyłby popyt)."""
    us = [_utility(q, p) for q, p in zip(qualities, prices)]
    if not us:
        return []
    groups = groups if groups is not None else list(range(len(us)))
    members: dict = {}
    for i, g in enumerate(groups):
        members.setdefault(g, []).append(i)
    nest_v = {}
    for g, idx in members.items():
        m = max(us[i] for i in idx)
        nest_v[g] = m + NEST_MU * math.log(sum(math.exp((us[i] - m) / NEST_MU) for i in idx))
    top = max(list(nest_v.values()) + [OUTSIDE_UTILITY])
    denom = sum(math.exp(v - top) for v in nest_v.values()) + math.exp(OUTSIDE_UTILITY - top)
    out = [0.0] * len(us)
    for g, idx in members.items():
        p_nest = math.exp(nest_v[g] - top) / denom
        m = max(us[i] for i in idx)
        w = [math.exp((us[i] - m) / NEST_MU) for i in idx]
        for i, wi in zip(idx, w):
            out[i] = p_nest * wi / sum(w)
    return out


# ------------------------------------------------------------------ sprzęt

def _servers(farm: dict) -> list[dict]:
    from . import mining
    return sorted((d for d in farm.get("devices", []) if mining.HW[d["model"]]["kind"] == "server" and "eta" not in d),
                  key=lambda d: d["id"])


def _cards(farm: dict, server_id: int) -> list[dict]:
    from . import mining
    return [c for c in mining._gpus_on(farm, server_id) if not c.get("broken")]


def _part(d: dict, slot: str) -> dict:
    from . import mining
    cfg = d.get("cfg") or mining.DEFAULT_CFG[d["model"]]
    return mining.PART.get(cfg.get(slot), mining.PART[mining.DEFAULT_CFG[d["model"]][slot]])


def _server_power(farm: dict, d: dict, load: float) -> float:
    """Pobór serwera w W przy danym obciążeniu kart (1.0 = pełna moc)."""
    from . import mining
    hw = mining.HW[d["model"]]
    parts = sum(_part(d, s)["watts"] for s in ("cpu", "ram", "net", "disk"))
    return hw["base_watts"] + parts + sum(mining.HW[c["model"]]["watts"] for c in _cards(farm, d["id"])) * load


def _nameplate_w(farm: dict, d: dict) -> float:
    return _server_power(farm, d, 1.0)


def pool(farm: dict, servers: list[dict], fp8: bool, serving: bool = False) -> dict:
    """Moc, pamięć i dyski grupy serwerów pracujących razem (trening albo serwowanie).

    Przy treningu największy serwer liczy pełną mocą, a każdy kolejny dokłada tyle, na ile pozwala wolniejsza z dwóch
    sieci (jego i największego) – dołożenie słabego serwera nigdy nie zmniejsza mocy. Serwowanie to niezależne kopie
    modelu, więc sieć między serwerami go nie spowalnia."""
    from . import mining
    nodes = []
    for d in servers:
        cards = _cards(farm, d["id"])
        if not cards:
            continue
        hw = mining.HW[d["model"]]
        flops = 0.0
        for c in cards:
            ch = mining.HW[c["model"]]
            boost = 1.6 if fp8 and ch.get("fp8") else 1.0
            flops += ch.get("tflops", 0.0) * MFU[ch.get("segment", "consumer")] * mining._cond_mult(c["condition"]) * boost
        n = len(cards)
        feed = _part(d, "cpu")["feed"]
        util = min(1.0, feed / n) ** 0.5
        scale = 1.0 / (1.0 + FABRIC_PENALTY[hw["fabric"]] * (n - 1))
        nodes.append(dict(cards=n, flops=flops * util * scale, peak=sum(mining.HW[c["model"]]["tflops"] for c in cards),
                          vram=sum(mining.HW[c["model"]]["vram"] for c in cards),
                          bw=sum(mining.HW[c["model"]].get("bw", 0.0) * mining._cond_mult(c["condition"]) for c in cards),
                          ram=_part(d, "ram")["ram_gb"], disk=_part(d, "disk")["disk_tb"], net=_part(d, "net"),
                          fabric=hw["fabric"], cpu_limited=n > feed))
    if not nodes:
        return {}
    nodes.sort(key=lambda n: -n["flops"])
    raw = sum(n["flops"] for n in nodes)
    if serving or len(nodes) == 1:
        eff = raw
    else:
        top = nodes[0]
        eff = top["flops"] + sum(n["flops"] * min(n["net"]["scale"], top["net"]["scale"]) for n in nodes[1:])
    multi = eff / raw if raw > 0 else 1.0
    vram = sum(n["vram"] for n in nodes)
    ram = sum(n["ram"] for n in nodes)
    return dict(servers=len(nodes), cards=sum(n["cards"] for n in nodes), tflops_peak=round(sum(n["peak"] for n in nodes), 1),
                tflops_eff=round(eff, 2), vram_gb=vram, ram_gb=ram,
                disk_tb=sum(n["disk"] for n in nodes), bw_tbs=round(sum(n["bw"] for n in nodes), 2), net_scale=round(multi, 3),
                cpu_limited=any(n["cpu_limited"] for n in nodes),
                fabric="nvlink" if all(n["fabric"] == "nvlink" for n in nodes) else "pcie",
                max_params=vram * 1e9 * VRAM_USABLE / TRAIN_BPP,
                max_params_offload=min(vram * 1e9 * VRAM_USABLE / OFFLOAD_GPU_BPP, ram * 1e9 * RAM_USABLE / OFFLOAD_RAM_BPP),
                max_params_lora=vram * 1e9 * VRAM_USABLE / LORA_BPP)


def train_memory_ok(cl: dict, params: float, method: str, offload: bool) -> tuple[bool, str]:
    if not cl:
        return False, "Brak serwerów z kartami w roli „trening”"
    if method == "lora":
        need = params * LORA_BPP / VRAM_USABLE / 1e9
        return (params <= cl["max_params_lora"],
                f"LoRA potrzebuje ok. {need:.0f} GB pamięci kart, serwery treningowe mają {cl['vram_gb']} GB")
    if offload:
        gpu = params * OFFLOAD_GPU_BPP / VRAM_USABLE / 1e9
        ram = params * OFFLOAD_RAM_BPP / RAM_USABLE / 1e9
        return (params <= cl["max_params_offload"],
                f"Z offloadem potrzeba ok. {gpu:.0f} GB pamięci kart i {ram:.0f} GB RAM, "
                f"serwery mają {cl['vram_gb']} GB i {cl['ram_gb']} GB")
    need = params * TRAIN_BPP / VRAM_USABLE / 1e9
    return (params <= cl["max_params"],
            f"Model potrzebuje ok. {need:.0f} GB pamięci kart, serwery treningowe mają {cl['vram_gb']} GB – "
            "zmniejsz model, dołóż karty albo włącz offload do RAM")


def serve_capacity(cl: dict, params: float, research: list) -> tuple[float, str]:
    """Tokeny na godzinę, które grupa serwerów do serwowania wygeneruje dla modelu (0 i powód, gdy się nie mieści)."""
    if not cl:
        return 0.0, "Brak serwerów z kartami w roli „serwowanie”"
    bpp = QUANT_BPP if "quant" in research else SERVE_BPP
    if params * bpp > cl["vram_gb"] * 1e9 * VRAM_USABLE:
        return 0.0, (f"Model nie mieści się w pamięci kart do serwowania "
                     f"({params * bpp / VRAM_USABLE / 1e9:.0f} GB > {cl['vram_gb']} GB)")
    compute = cl["tflops_eff"] * 1e12 / (2.0 * params)
    memory = cl["bw_tbs"] * 1e12 * SERVE_BATCH / (bpp * params)
    spec = 1.7 if "spec" in research else 1.0
    return min(compute, memory) * spec * 3600.0, ""


def servable(lab: dict, cl: dict) -> dict[int, tuple[float, str]]:
    """Modele, które serwery do serwowania mają naraz w pamięci: najpierw asystent, potem udostępnione (od najstarszego).
    Zwraca {id modelu: (tokeny na godzinę, powód gdy 0)}."""
    order = [m for m in lab["models"] if m["id"] == lab["assist"].get("model")]
    order += sorted((m for m in lab["models"] if m.get("deployed") and m not in order), key=lambda m: m["id"])
    bpp = QUANT_BPP if "quant" in lab["research"] else SERVE_BPP
    free = (cl or {}).get("vram_gb", 0) * 1e9 * VRAM_USABLE
    out = {}
    for m in order:
        cap, why = serve_capacity(cl, m["params"], lab["research"])
        if cap > 0 and m["params"] * bpp > free:
            cap, why = 0.0, "Za mało pamięci kart na wszystkie serwowane modele naraz – wycofaj któryś albo dołóż karty"
        if cap > 0:
            free -= m["params"] * bpp
        out[m["id"]] = (cap, why)
    return out


# ------------------------------------------------------------------ krok symulacji

def _lab_rows(db) -> dict[int, dict]:
    return {r["account_id"]: _fix(json.loads(r["state"])) for r in db.execute(
        "SELECT l.account_id, l.state FROM ai_labs l JOIN accounts a ON a.id=l.account_id WHERE a.banned=0 AND a.deleted=0")}


def _employees(db) -> dict[int, int]:
    """Pracownicy działających firm każdego gracza (tylko firmy z zakładami płacą pensje)."""
    out: dict[int, int] = {}
    try:
        rows = db.execute("SELECT owner_id, state FROM player_companies").fetchall()
    except Exception:
        return out
    for r in rows:
        st = json.loads(r["state"])
        if st.get("network", {}).get("nodes"):
            out[r["owner_id"]] = out.get(r["owner_id"], 0) + int(st.get("employees", 1))
    return out


def step(db, farms: dict, hours: float, now_min: float, time_label: str) -> dict[int, float]:
    """Godzina serwerowni dla wszystkich graczy: prąd, trening, serwowanie, rynek, asystent. Zwraca przychód USD na konto."""
    from . import mining, production
    init_tables(db)
    labs = _lab_rows(db)
    if not labs:
        return {}
    power_acc = mining._system_account(db, mining.POWER_ACCOUNT)
    state: dict[int, dict] = {}
    # 1) Zasilanie: serwery włączają się po kolei do limitu mocy serwerowni; bez pieniędzy na prąd wszystko stoi.
    for acc, lab in labs.items():
        farm = farms.get(acc) or {"devices": []}
        loc = DC[lab["dc"]["location"]]
        powered, statuses, budget_w = [], {}, loc["max_kw"] * 1000.0
        for d in _servers(farm):
            role = d.get("role", "train")
            if role == "off":
                statuses[d["id"]] = "Wyłączony"
                continue
            w = _nameplate_w(farm, d)
            if w > budget_w:
                statuses[d["id"]] = "Za mało mocy w serwerowni"
                continue
            budget_w -= w
            powered.append(d)
        worst = (sum(_nameplate_w(farm, d) for d in powered) / 1000.0 * loc["pue"] * loc["power"] * hours
                 + loc["rent_day"] * hours / 24.0)
        was = lab["dc"].get("no_power", False)
        lab["dc"]["no_power"] = bool(powered) and float(mining._usd(db, acc)) < worst
        if lab["dc"]["no_power"]:
            if not was:
                _event(lab, time_label, "Brak środków na prąd – serwery wyłączone.", "bad")
            for d in powered:
                statuses[d["id"]] = "Brak środków na prąd"
            powered = []
        research = lab["research"]
        train = [d for d in powered if d.get("role", "train") == "train"]
        serve = [d for d in powered if d.get("role") == "serve"]
        state[acc] = dict(farm=farm, loc=loc, statuses=statuses, train=train, serve=serve,
                          train_pool=pool(farm, train, "fp8" in research), serve_pool=pool(farm, serve, False, serving=True),
                          train_load=IDLE_LOAD, serve_load=IDLE_LOAD)
    # 2) Zadania na serwerach treningowych.
    for acc, lab in labs.items():
        job, st = lab.get("job"), state[acc]
        cl = st["train_pool"]
        if not job:
            continue
        if not cl or cl.get("tflops_eff", 0.0) <= 0:
            job["stalled"] = "Serwery treningowe nie liczą: brak kart, prądu albo żaden serwer nie ma roli „trening”."
            continue
        ok, why = (True, "") if job["kind"] == "research" else train_memory_ok(cl, job["params"], job.get("method", "full"),
                                                                              job.get("offload", False))
        if ok and job["kind"] == "pretrain" and job["tokens"] * DISK_BYTES_PER_TOKEN / 1e12 > cl["disk_tb"]:
            ok, why = False, (f"Dane zajmą ok. {job['tokens'] * DISK_BYTES_PER_TOKEN / 1e12:.1f} TB, "
                              f"a dyski serwerów treningowych mają {cl['disk_tb']} TB")
        if not ok:
            job["stalled"] = why
            continue
        job.pop("stalled", None)
        speed = cl["tflops_eff"] * 1e12 * 3600.0 * hours * (OFFLOAD_SPEED if job.get("offload") else 1.0)
        job["flops_done"] = min(job["flops"], job["flops_done"] + speed)
        job["hours"] = job.get("hours", 0.0) + hours
        st["train_load"] = 1.0
        if job["flops_done"] >= job["flops"]:
            _finish(lab, job, time_label)
            lab["job"] = None
    # 3) Rynek API i asystent w firmach (serwery do serwowania).
    employees = _employees(db)
    offers = _npc_offers(now_min)
    npc_n = len(offers)
    mine: list[tuple[int, dict, float]] = []
    for acc, lab in labs.items():
        fit = servable(lab, state[acc]["serve_pool"])
        state[acc]["fit"] = fit
        for m in lab["models"]:
            if not m.get("deployed"):
                m.pop("serving_note", None)
                continue
            cap, why = fit[m["id"]]
            m["serving_note"] = why
            if cap <= 0:
                continue
            offers.append(dict(name=m["name"], owner_id=acc, npc=False, price=m["price"], group=f"p{acc}",
                               score=m["score"] - (0.5 if "quant" in lab["research"] else 0.0), skills=m["skills"]))
            mine.append((acc, m, cap))
    demand: dict[tuple[int, int], float] = {}
    shares_by_model: dict[tuple[int, int], dict] = {}
    for seg in SEGMENTS:
        q = [o["score"] + o["skills"].get(seg["id"], 0.0) for o in offers]
        sh = _shares(q, [o["price"] for o in offers], [o.get("group", f"n{i}") for i, o in enumerate(offers)])
        for (acc, m, cap), share in zip(mine, sh[npc_n:]):
            key = (acc, m["id"])
            demand[key] = demand.get(key, 0.0) + MARKET_TOKENS_PER_HOUR * seg["demand"] * share * hours
            shares_by_model.setdefault(key, {})[seg["id"]] = round(share, 4)
    served: dict[tuple[int, int], float] = {}
    for acc, lab in labs.items():
        cl = state[acc]["serve_pool"]
        lab_items = [(m, cap) for a, m, cap in mine if a == acc]
        # Asystent: model obsługujący pracowników firm gracza (pierwszeństwo przed klientami API).
        a = lab["assist"]
        am = next((m for m in lab["models"] if m["id"] == a.get("model")), None)
        need = employees.get(acc, 0) * ASSIST_TOKENS_PER_EMPLOYEE * hours
        a_cap = state[acc]["fit"].get(am["id"], (0.0, ""))[0] if am else 0.0
        a_frac = need / (a_cap * hours) if a_cap > 0 and need > 0 else 0.0
        coverage = min(1.0, 1.0 / a_frac) if a_frac > 0 else 0.0
        api_frac = sum(demand.get((acc, m["id"]), 0.0) / (cap * hours) for m, cap in lab_items)
        left = max(0.0, 1.0 - min(1.0, a_frac))
        scale = min(1.0, left / api_frac) if api_frac > 0 else 1.0
        frac = min(1.0, a_frac) + api_frac * scale
        if am and need > 0 and a_cap > 0:
            qbiz = quality(am, "business", "quant" in lab["research"])
            a.update(discount=round(ASSIST_MAX_DISCOUNT * coverage * max(0.0, min(1.0, (qbiz - 70.0) / 25.0)), 4),
                     coverage=round(coverage, 3), employees=employees.get(acc, 0))
        else:
            a.update(discount=0.0, coverage=0.0, employees=employees.get(acc, 0))
        for m, cap in lab_items:
            served[(acc, m["id"])] = demand.get((acc, m["id"]), 0.0) * scale
        state[acc]["serve_load"] = IDLE_LOAD + (1.0 - IDLE_LOAD) * min(1.0, frac) if frac > 0 else IDLE_LOAD
    # 4) Płatności klientów API z kasy gospodarstw domowych (nigdy ponad to, co mają).
    revenue: dict[int, float] = {}
    due = {(acc, m["id"]): served.get((acc, m["id"]), 0.0) / 1e6 * m["price"] for acc, m, _ in mine}
    last: dict[int, dict] = {}
    if mine:
        hh = production.households(db)
        remaining = mining._usd(db, hh)
        total = sum(due.values())
        pay_scale = min(1.0, float(remaining) / total) if total > 0 else 0.0
        for acc, m, cap in mine:
            key = (acc, m["id"])
            lab = labs[acc]
            owed = Decimal(repr(due[key] * pay_scale)) + Decimal(str(lab.get("revenue_carry", "0")))
            pay = max(Decimal("0"), min(owed.quantize(Decimal("0.01"), rounding=ROUND_DOWN), remaining))
            lab["revenue_carry"] = str(max(Decimal("0"), owed - pay))
            if pay > 0:
                mining._transfer_usd(db, hh, acc, pay)
                remaining -= pay
            tokens = served.get(key, 0.0) * pay_scale
            m["served_tokens"] = m.get("served_tokens", 0.0) + tokens
            m["revenue"] = round(m.get("revenue", 0.0) + float(pay), 2)
            m["last_share"] = shares_by_model.get(key, {})
            lab["revenue_total"] = round(lab.get("revenue_total", 0.0) + float(pay), 2)
            lh = last.setdefault(acc, dict(tokens=0.0, revenue=0.0))
            lh["tokens"] += tokens / max(hours, 1e-9)
            lh["revenue"] += float(pay) / max(hours, 1e-9)
            revenue[acc] = revenue.get(acc, 0.0) + float(pay)
    # 5) Rachunek za prąd: faktyczne obciążenie × PUE × cena + czynsz.
    for acc, lab in labs.items():
        st = state[acc]
        lab["last_hour"] = last.get(acc)
        it_w = sum(_server_power(st["farm"], d, st["train_load"]) for d in st["train"]) + \
            sum(_server_power(st["farm"], d, st["serve_load"]) for d in st["serve"])
        loc = st["loc"]
        bill = 0.0 if lab["dc"]["no_power"] else (it_w / 1000.0 * loc["pue"] * loc["power"] * hours
                                                   + loc["rent_day"] * hours / 24.0)
        paid = max(Decimal("0"), min(Decimal(str(round(bill, 2))), mining._usd(db, acc)))
        if paid > 0:
            mining._transfer_usd(db, acc, power_acc, paid)
        lab["dc"].update(it_kw=round(it_w / 1000.0, 3), bill_hour=round(bill / max(hours, 1e-9), 2),
                         power_cost_total=round(lab["dc"].get("power_cost_total", 0.0) + float(paid), 2),
                         statuses={str(k): v for k, v in st["statuses"].items()})
        _save(db, acc, lab)
    return revenue


def _finish(lab: dict, job: dict, label: str) -> None:
    kind = job["kind"]
    if kind == "research":
        if job["research"] not in lab["research"]:
            lab["research"].append(job["research"])
        _event(lab, label, f"Badanie zakończone: {RES[job['research']]['name']}.", "good")
        return
    lab["seq"] += 1
    if kind == "pretrain":
        l = loss(job["params"], job["tokens_eff"])
        model = dict(id=lab["seq"], name=job["name"], params=job["params"], tokens=job["tokens"], origin="pretrain",
                     dataset=job["dataset"], loss=round(l, 4), score=score(l), skills={s: 0.0 for s in SEG_IDS})
    else:
        base = job["base"]
        skills = dict(base["skills"])
        skills[job["domain"]] = job["result_skill"]
        model = dict(id=lab["seq"], name=job["name"], params=base["params"], tokens=base["tokens"], origin="finetune",
                     dataset=f"{base['name']} + {job['domain']}", loss=base["loss"], score=base["score"], skills=skills)
    model.update(trained_hours=round(job.get("hours", 0.0), 1), created=label, deployed=False, price=1.0,
                 served_tokens=0.0, revenue=0.0)
    _add_model(lab, model)
    _event(lab, label, f"Trening zakończony: {model['name']} – wynik {model['score']}/100.", "good")


def _add_model(lab: dict, model: dict) -> None:
    lab["models"].insert(0, model)
    # Przy limicie znika najstarszy model, który nie pracuje (nie jest udostępniony ani asystentem).
    while len(lab["models"]) > MAX_MODELS:
        busy = {lab["assist"].get("model")}
        old = next((x for x in reversed(lab["models"]) if not x.get("deployed") and x["id"] not in busy), lab["models"][-1])
        lab["models"].remove(old)


def wage_discounts(db) -> dict[int, float]:
    """Rabat na płace w firmach gracza od asystenta AI (liczony w ostatniej godzinie serwerowni)."""
    try:
        rows = db.execute("SELECT l.account_id, l.state FROM ai_labs l JOIN accounts a ON a.id=l.account_id "
                          "WHERE a.banned=0 AND a.deleted=0").fetchall()
    except Exception:
        return {}
    out = {}
    for r in rows:
        try:
            d = float(json.loads(r["state"]).get("assist", {}).get("discount", 0.0) or 0.0)
        except (TypeError, ValueError):
            continue
        if math.isfinite(d) and d > 0:
            out[r["account_id"]] = min(ASSIST_MAX_DISCOUNT, d)
    return out


# ------------------------------------------------------------------ widok

def _hw_card(c: dict) -> dict:
    from . import mining
    h = mining.HW[c["model"]]
    return dict(id=c["id"], model=c["model"], name=h["name"], vram=h.get("vram", 0), tflops=h.get("tflops", 0.0),
                bw=h.get("bw", 0.0), fp8=bool(h.get("fp8")), sxm=bool(h.get("sxm")), watts=h["watts"],
                segment=h.get("segment", "consumer"), condition=round(c["condition"], 1), broken=bool(c.get("broken")),
                resale=mining._resale(c))


def view(account_id: int) -> dict:
    from . import mining
    with transaction() as db:
        init_tables(db)
        mining.init_tables(db)
        return _view(db, account_id, mining._game_minutes(db))


def _view(db, account_id: int, now_min: float) -> dict:
    from . import mining
    lab = _lab(db, account_id)
    farm = mining._farm(db, account_id)
    research = lab["research"]
    loc = DC[lab["dc"]["location"]]
    statuses = lab["dc"].get("statuses", {})
    servers, train, serve = [], [], []
    for d in _servers(farm):
        hw = mining.HW[d["model"]]
        role = d.get("role", "train")
        cfg = {slot: _part(d, slot)["id"] for slot in ("cpu", "ram", "net", "disk")}
        one = pool(farm, [d], "fp8" in research)
        servers.append(dict(id=d["id"], model=d["model"], name=hw["name"], slots=hw["slots"], fabric=hw["fabric"],
                            sxm_host=bool(hw.get("sxm_host")), role=role, cfg=cfg,
                            status=statuses.get(str(d["id"]), "Wyłączony" if role == "off" else
                                                "Brak kart" if not _cards(farm, d["id"]) else
                                                "Trening" if role == "train" else "Serwowanie"),
                            cards=[_hw_card(c) for c in mining._gpus_on(farm, d["id"])],
                            nameplate_kw=round(_nameplate_w(farm, d) / 1000.0, 2),
                            tflops_eff=one.get("tflops_eff", 0.0), vram_gb=one.get("vram_gb", 0), cpu_limited=one.get("cpu_limited", False),
                            ram_gb=_part(d, "ram")["ram_gb"], disk_tb=_part(d, "disk")["disk_tb"], resale=mining._resale(d)))
        if not statuses.get(str(d["id"])):
            (train if role == "train" else serve if role == "serve" else []).append(d)
    in_transit = [dict(model=d["model"], name=mining.HW[d["model"]]["name"], hours=round(max(0.0, d["eta"] - now_min) / 60.0, 1))
                  for d in farm["devices"] if "eta" in d and mining.HW[d["model"]]["kind"] in ("server", "gpu")]
    dc_ids = mining.server_ids(farm)
    storage = [_hw_card(c) for c in farm["devices"]
               if mining.HW[c["model"]]["kind"] == "gpu" and "eta" not in c and not c.get("rig")]
    in_rigs = sum(1 for c in farm["devices"] if mining.HW[c["model"]]["kind"] == "gpu" and c.get("rig") and c["rig"] not in dc_ids)
    sst = mining._shop_state(db, now_min)

    def shop_item(h: dict) -> dict:
        stock = int(sst["stock"][h["id"]])
        price = mining._shop_price(db, h, stock)
        return dict(id=h["id"], kind=h["kind"], name=h["name"], price=price, import_price=round(price * mining.IMPORT_PREMIUM, 2),
                    stock=stock, stock_max=mining.stock_cap(h), note=h.get("note", ""), segment=h.get("segment", "consumer"),
                    vram=h.get("vram", 0), tflops=h.get("tflops", 0.0), bw=h.get("bw", 0.0), fp8=bool(h.get("fp8")),
                    sxm=bool(h.get("sxm")), watts=h["watts"], slots=h.get("slots", 0), fabric=h.get("fabric", ""),
                    sxm_host=bool(h.get("sxm_host")), base_watts=h.get("base_watts", 0.0),
                    default_cfg=mining.DEFAULT_CFG.get(h["id"], {}))
    job = lab.get("job")
    tp = pool(farm, train, "fp8" in research)
    sp = pool(farm, serve, False, serving=True)
    if job:
        left = job["flops"] - job["flops_done"]
        eff = tp.get("tflops_eff", 0.0) * (OFFLOAD_SPEED if job.get("offload") else 1.0)
        job = {k: v for k, v in job.items() if k != "base"}
        job.update(progress=round(job["flops_done"] / job["flops"], 4),
                   hours_left=round(left / (eff * 1e12 * 3600.0), 1) if eff > 0 else None)
    models = []
    fit = servable(lab, sp)
    for m in lab["models"]:
        cap, why = fit.get(m["id"]) or serve_capacity(sp, m["params"], research)
        models.append(dict(m, capacity_tokens_hour=cap, serve_note=why, assist=lab["assist"].get("model") == m["id"],
                           quality={s: round(quality(m, s, "quant" in research), 1) for s in SEG_IDS}))
    # Rynek: te same warunki co przy rozliczeniu (konto aktywne, model udostępniony i obsługiwany).
    offers = _npc_offers(now_min)
    names = {r["id"]: r["username"] for r in db.execute("SELECT id, username FROM accounts")}
    for acc, other in _lab_rows(db).items():
        for m in other["models"]:
            if m.get("deployed") and not m.get("serving_note"):
                offers.append(dict(name=m["name"], owner=names.get(acc, "?"), npc=False, price=m["price"], mine=acc == account_id,
                                   group=f"p{acc}", score=m["score"] - (0.5 if "quant" in other["research"] else 0.0),
                                   skills=m["skills"]))
    market = []
    for seg in SEGMENTS:
        q = [o["score"] + o["skills"].get(seg["id"], 0.0) for o in offers]
        sh = _shares(q, [o["price"] for o in offers], [o.get("group", f"n{i}") for i, o in enumerate(offers)])
        rows = sorted((dict(name=o["name"], owner=o["owner"], npc=o["npc"], mine=o.get("mine", False), price=o["price"],
                            quality=round(qq, 1), share=round(s, 4)) for o, qq, s in zip(offers, q, sh)),
                      key=lambda r: -r["share"])
        market.append(dict(id=seg["id"], name=seg["name"], demand=seg["demand"], offers=rows))
    return dict(
        dc=dict(lab["dc"], name=loc["name"], max_kw=loc["max_kw"], pue=loc["pue"], power_price=loc["power"], rent_day=loc["rent_day"],
                servers_max=loc["servers"], servers=len(servers)),
        locations=[dict(l, owned=l["id"] in lab["dc"]["owned"], current=l["id"] == loc["id"]) for l in DC_LOCATIONS],
        servers=servers, storage_cards=storage, cards_in_rigs=in_rigs, in_transit=in_transit,
        shop=dict(servers=[shop_item(h) for h in mining.HARDWARE if h["kind"] == "server"],
                  cards=[shop_item(h) for h in mining.HARDWARE if h["kind"] == "gpu"],
                  parts=mining.SERVER_PARTS, next_delivery_hours=round(max(0.0, sst["next_delivery"] - now_min) / 60.0, 1)),
        train_pool=tp, serve_pool=sp, job=job, models=models,
        open_models=[dict(o, score=score(loss(o["params"], o["tokens"]))) for o in OPEN_MODELS],
        datasets=DATASETS, ft_data=[dict(v, id=k) for k, v in FT_DATA.items()], segments=SEGMENTS,
        research=[dict(r, done=r["id"] in research, available=not r["requires"] or r["requires"] in research) for r in RESEARCH],
        market=market, assist=lab["assist"], revenue_total=lab["revenue_total"], last_hour=lab.get("last_hour"),
        events=lab["events"], cash=float(mining._usd(db, account_id)),
        limits=dict(max_models=MAX_MODELS, max_deployed=MAX_DEPLOYED, roles=list(ROLES)),
    )


# ------------------------------------------------------------------ akcje

def _num(body: dict, key: str, lo: float, hi: float) -> float:
    try:
        v = float(body.get(key))
    except (TypeError, ValueError, OverflowError):
        raise AiError(f"Nieprawidłowa wartość: {key}")
    if not math.isfinite(v) or v < lo or v > hi:
        raise AiError(f"{key}: dozwolone od {lo:g} do {hi:g}")
    return v


def _int(body: dict, key: str) -> int:
    return int(_num(body, key, 0, 2 ** 31))


def _name(body: dict) -> str:
    name = str(body.get("name", "")).strip()
    if not 2 <= len(name) <= 40:
        raise AiError("Nazwa modelu: 2–40 znaków")
    return name


def estimate_pretrain(body: dict, cl: dict, research: list) -> dict:
    params = _num(body, "params_b", MIN_PARAMS / 1e9, MAX_PARAMS / 1e9) * 1e9
    tokens = _num(body, "tokens_b", 0.1, 20000.0) * 1e9
    dataset = str(body.get("dataset", "web"))
    if dataset not in DATA:
        raise AiError("Nieznany zbiór danych")
    offload = bool(body.get("offload"))
    ds = DATA[dataset]
    tokens_eff = tokens * ds["quality"] * (1.15 if "data_filter" in research else 1.0)
    flops = 6.0 * params * tokens * (0.65 if "moe" in research else 1.0)
    l = loss(params, tokens_eff)
    ok, why = train_memory_ok(cl, params, "full", offload)
    eff = (cl or {}).get("tflops_eff", 0.0) * (OFFLOAD_SPEED if offload else 1.0)
    disk_tb = tokens * DISK_BYTES_PER_TOKEN / 1e12
    problems = [] if ok else [why]
    if tokens / 1e9 > ds["max_b"]:
        problems.append(f"Ten zbiór ma najwyżej {ds['max_b']:g} mld tokenów")
    if cl and disk_tb > cl["disk_tb"]:
        problems.append(f"Dane zajmą ok. {disk_tb:.1f} TB, a dyski serwerów treningowych mają {cl['disk_tb']} TB")
    return dict(kind="pretrain", params=params, tokens=tokens, tokens_eff=tokens_eff, dataset=dataset, offload=offload,
                flops=flops, loss=round(l, 4), score=score(l), data_cost=round(tokens / 1e9 * ds["usd_per_b"], 2),
                hours=round(flops / (eff * 1e12 * 3600.0), 2) if eff > 0 else None, disk_tb=round(disk_tb, 2),
                tokens_per_param=round(tokens / params, 1), problems=problems, ok=not problems)


def estimate_finetune(body: dict, cl: dict, lab: dict) -> dict:
    base = next((m for m in lab["models"] if m["id"] == _int(body, "base")), None)
    if base is None:
        raise AiError("Wybierz model bazowy z listy swoich modeli", 404)
    domain = str(body.get("domain", ""))
    if domain not in FT_DATA:
        raise AiError("Nieznana dziedzina dostrajania")
    method = str(body.get("method", "lora"))
    if method not in FT_CAP:
        raise AiError("Metoda: lora albo full")
    offload = bool(body.get("offload")) and method == "full"
    fd = FT_DATA[domain]
    tokens = _num(body, "tokens_b", 0.01, fd["max_b"]) * 1e9
    params = base["params"]
    cap = FT_CAP[method] + (RLHF_CHAT_BONUS if domain == "chat" and "rlhf" in lab["research"] else 0.0)
    skill = base["skills"].get(domain, 0.0)
    new_skill = ft_gain(skill, cap, tokens, params)
    flops = (4.0 if method == "lora" else 6.0) * params * tokens
    ok, why = train_memory_ok(cl, params, method, offload)
    eff = (cl or {}).get("tflops_eff", 0.0) * (OFFLOAD_SPEED if offload else 1.0)
    return dict(kind="finetune", base_id=base["id"], base_name=base["name"], params=params, tokens=tokens, domain=domain,
                method=method, offload=offload, flops=flops, skill_before=skill, skill_after=new_skill, cap=cap,
                data_cost=round(tokens / 1e9 * fd["usd_per_b"], 2),
                hours=round(flops / (eff * 1e12 * 3600.0), 2) if eff > 0 else None, problems=[] if ok else [why], ok=ok)


def action(account_id: int, op: str, body: dict) -> dict:
    from . import mining, production
    with transaction() as db:
        init_tables(db)
        mining.init_tables(db)
        now_min = mining._game_minutes(db)
        lab = _lab(db, account_id)
        farm = mining._farm(db, account_id)
        label = mining._time_label(now_min)
        loc = DC[lab["dc"]["location"]]
        shop = mining._system_account(db, mining.SHOP_ACCOUNT)
        hh = production.households(db)

        def server() -> dict:
            sid = _int(body, "server")
            d = next((x for x in farm["devices"] if x["id"] == sid and mining.HW[x["model"]]["kind"] == "server"), None)
            if d is None:
                raise AiError("Nie ma takiego serwera", 404)
            if "eta" in d:
                raise AiError("Serwer jest jeszcze w drodze")
            return d

        def card() -> dict:
            cid = _int(body, "card")
            d = next((x for x in farm["devices"] if x["id"] == cid and mining.HW[x["model"]]["kind"] == "gpu"), None)
            if d is None:
                raise AiError("Nie ma takiej karty", 404)
            if "eta" in d:
                raise AiError("Karta jest jeszcze w drodze")
            return d

        def model() -> dict:
            mid = _int(body, "model")
            m = next((x for x in lab["models"] if x["id"] == mid), None)
            if m is None:
                raise AiError("Nie ma takiego modelu", 404)
            return m

        def pools() -> tuple[dict, dict]:
            st = lab["dc"].get("statuses", {})
            srv = [d for d in _servers(farm) if not st.get(str(d["id"]))]
            return (pool(farm, [d for d in srv if d.get("role", "train") == "train"], "fp8" in lab["research"]),
                    pool(farm, [d for d in srv if d.get("role") == "serve"], False, serving=True))

        def pay(dst: int, amount: float, what: str) -> None:
            amt = Decimal(str(round(amount, 2)))
            if amt <= 0:
                return
            if mining._usd(db, account_id) < amt:
                raise AiError(f"{what} kosztuje {amt} USD – za mało środków")
            mining._transfer_usd(db, account_id, dst, amt)

        n_servers = len([d for d in farm["devices"] if mining.HW[d["model"]]["kind"] == "server"])
        if op == "estimate":
            return estimate_pretrain(body, pools()[0], lab["research"])
        if op == "estimate_ft":
            return estimate_finetune(body, pools()[0], lab)
        if op == "location":
            target = DC.get(str(body.get("location", "")))
            if target is None:
                raise AiError("Nieznana serwerownia")
            if n_servers > target["servers"]:
                raise AiError(f"{target['name']} mieści {target['servers']} serwerów, a masz {n_servers}")
            if target["id"] not in lab["dc"]["owned"]:
                pay(mining._system_account(db, mining.POWER_ACCOUNT), target["price"], target["name"])
                lab["dc"]["owned"].append(target["id"])
            lab["dc"]["location"] = target["id"]
            lab["dc"]["statuses"] = {}
            _event(lab, label, f"Przeprowadzka serwerowni: {target['name']}.")
        elif op == "buy_server":
            hw = mining.HW.get(str(body.get("model", "")))
            if hw is None or hw["kind"] != "server":
                raise AiError("Nieznany serwer")
            if n_servers >= loc["servers"]:
                raise AiError(f"{loc['name']} mieści {loc['servers']} serwerów – przenieś serwerownię")
            cfg = dict(mining.DEFAULT_CFG[hw["id"]])
            for slot in ("cpu", "ram", "net", "disk"):
                if body.get(slot):
                    p = mining.PART.get(str(body[slot]))
                    if p is None or p["slot"] != slot:
                        raise AiError(f"Nieznana część: {slot}")
                    cfg[slot] = p["id"]
            parts = mining.cfg_value(cfg)
            try:
                mining.buy_units(db, account_id, farm, hw, 1, bool(body.get("import")), now_min,
                                 extra=dict(cfg=cfg, role="train"))
            except mining.MiningError as e:
                raise AiError(str(e))
            pay(shop, parts, "Części")       # brak środków cofa całą transakcję razem z zakupem obudowy
        elif op == "configure":
            d = server()
            slot = str(body.get("slot", ""))
            p = mining.PART.get(str(body.get("part", "")))
            if slot not in ("cpu", "ram", "net", "disk") or p is None or p["slot"] != slot:
                raise AiError("Nieznana część")
            old = _part(d, slot)
            if old["id"] == p["id"]:
                raise AiError("Ta część już jest w serwerze")
            unpaid = d.get("unpaid_parts") or []
            refund = Decimal("0") if slot in unpaid else Decimal(str(round(old["price"] * 0.4, 2)))
            if refund > 0 and mining._usd(db, shop) < refund:
                raise AiError("Hurtownia nie ma teraz pieniędzy na odkup starej części – spróbuj później")
            pay(shop, p["price"], p["name"])
            if refund > 0:
                mining._transfer_usd(db, shop, account_id, refund)
            d["cfg"] = dict(d.get("cfg") or mining.DEFAULT_CFG[d["model"]], **{slot: p["id"]})
            if slot in unpaid:
                d["unpaid_parts"] = [x for x in unpaid if x != slot]
            _event(lab, label, f"Serwer #{d['id']}: {old['name']} → {p['name']}.")
        elif op == "role":
            d = server()
            role = str(body.get("role", ""))
            if role not in ROLES:
                raise AiError("Rola: train, serve albo off")
            d["role"] = role
            lab["dc"]["statuses"] = {}
        elif op == "sell_server":
            d = server()
            value = Decimal(str(mining._resale(d)))
            if mining._usd(db, shop) < value:
                raise AiError("Rynek wtórny nie ma teraz kupców")
            for c in mining._gpus_on(farm, d["id"]):
                c["rig"] = 0
            mining._transfer_usd(db, shop, account_id, value)
            farm["devices"].remove(d)
            lab["dc"]["statuses"] = {}
            _event(lab, label, f"Sprzedano {mining.HW[d['model']]['name']} (karty wróciły do magazynu).")
        elif op == "buy_cards":
            hw = mining.HW.get(str(body.get("model", "")))
            if hw is None or hw["kind"] != "gpu":
                raise AiError("Nieznana karta")
            qty = int(_num(body, "qty", 1, 20))
            target = _int(body, "server") if body.get("server") else 0
            if target:
                d = server()
                waiting = sum(1 for x in farm["devices"] if x.get("target") == d["id"])
                free = mining.HW[d["model"]]["slots"] - len(mining._gpus_on(farm, d["id"])) - waiting
                if not mining.fits(hw, mining.HW[d["model"]]):
                    raise AiError(mining.fit_error(hw, mining.HW[d["model"]]))
                if qty > free:
                    raise AiError(f"Wolne gniazda w serwerze: {max(0, free)}")
            try:
                # Bez wybranego serwera karty trafiają do magazynu, nie do ram górniczych.
                mining.buy_units(db, account_id, farm, hw, qty, bool(body.get("import")), now_min, target=target,
                                 extra=None if target else dict(storage=True))
            except mining.MiningError as e:
                raise AiError(str(e))
        elif op == "install":
            c, d = card(), server()
            hw, sh = mining.HW[c["model"]], mining.HW[d["model"]]
            if c.get("rig") == d["id"]:
                raise AiError("Karta już jest w tym serwerze")
            if not mining.fits(hw, sh):
                raise AiError(mining.fit_error(hw, sh))
            waiting = sum(1 for x in farm["devices"] if x.get("target") == d["id"])
            if len(mining._gpus_on(farm, d["id"])) + waiting >= sh["slots"]:
                raise AiError("Serwer jest pełny (wliczając karty w drodze)")
            c["rig"] = d["id"]
        elif op == "uninstall":
            c = card()
            if not c.get("rig") or c["rig"] not in mining.server_ids(farm):
                raise AiError("Ta karta nie jest w serwerze AI")
            c["rig"] = 0
        elif op in ("train", "finetune", "research"):
            if lab.get("job"):
                raise AiError("Serwery treningowe już pracują – poczekaj albo przerwij zadanie")
            tp = pools()[0]
            if op == "research":
                r = RES.get(str(body.get("research", "")))
                if r is None:
                    raise AiError("Nieznane badanie")
                if r["id"] in lab["research"]:
                    raise AiError("To badanie już zakończono")
                if r["requires"] and r["requires"] not in lab["research"]:
                    raise AiError(f"Najpierw badanie: {RES[r['requires']]['name']}")
                if not tp:
                    raise AiError("Brak serwerów z kartami w roli „trening”")
                pay(hh, r["usd"], "Zespół badawczy")
                lab["job"] = dict(kind="research", research=r["id"], name=r["name"], flops=r["flops"], flops_done=0.0,
                                  hours=0.0, started=label, cost=r["usd"])
            else:
                est = estimate_pretrain(body, tp, lab["research"]) if op == "train" else estimate_finetune(body, tp, lab)
                if not est["ok"]:
                    raise AiError(est["problems"][0])
                name = _name(body)
                pay(hh, est["data_cost"], "Zbiór danych")
                job = dict(kind="pretrain" if op == "train" else "finetune", name=name, params=est["params"], tokens=est["tokens"],
                           flops=est["flops"], flops_done=0.0, hours=0.0, started=label, offload=est["offload"],
                           cost=est["data_cost"])
                if op == "train":
                    job.update(dataset=est["dataset"], tokens_eff=est["tokens_eff"], method="full")
                else:
                    base = next(m for m in lab["models"] if m["id"] == est["base_id"])
                    job.update(method=est["method"], domain=est["domain"], result_skill=est["skill_after"],
                               base={k: base[k] for k in ("name", "params", "tokens", "loss", "score", "skills")})
                lab["job"] = job
            _event(lab, label, f"Start: {lab['job']['name']}.")
        elif op == "cancel":
            if not lab.get("job"):
                raise AiError("Nic się nie liczy")
            _event(lab, label, f"Przerwano: {lab['job']['name']} (koszty przepadły).", "bad")
            lab["job"] = None
        elif op == "license":
            o = OPEN.get(str(body.get("open", "")))
            if o is None:
                raise AiError("Nieznany model otwarty")
            if len(lab["models"]) >= MAX_MODELS:
                raise AiError(f"Masz już {MAX_MODELS} modeli – usuń któryś")
            pay(hh, o["license"], "Licencja")
            l = loss(o["params"], o["tokens"])
            lab["seq"] += 1
            _add_model(lab, dict(id=lab["seq"], name=o["name"], params=o["params"], tokens=o["tokens"], origin="open",
                                 dataset="licencja", loss=round(l, 4), score=score(l), skills={s: 0.0 for s in SEG_IDS},
                                 trained_hours=0.0, created=label, deployed=False, price=1.0, served_tokens=0.0, revenue=0.0))
            _event(lab, label, f"Licencja: {o['name']}.", "good")
        elif op == "deploy":
            m = model()
            price = round(_num(body, "price", 0.05, 100.0), 2)
            if not m.get("deployed") and sum(1 for x in lab["models"] if x.get("deployed")) >= MAX_DEPLOYED:
                raise AiError(f"Naraz udostępnisz najwyżej {MAX_DEPLOYED} modele")
            m.update(deployed=True, price=price)
            m.pop("serving_note", None)
            _event(lab, label, f"Udostępniono {m['name']} po {price} USD za 1 mln tokenów.", "good")
        elif op == "undeploy":
            m = model()
            m["deployed"] = False
            m.pop("serving_note", None)
        elif op == "assist":
            mid = int(_num(body, "model", 0, 2 ** 31)) if body.get("model") else 0
            if mid:
                model()
            lab["assist"].update(model=mid, discount=0.0, coverage=0.0)
        elif op == "delete":
            m = model()
            if lab["assist"].get("model") == m["id"]:
                lab["assist"].update(model=0, discount=0.0, coverage=0.0)
            lab["models"].remove(m)
        else:
            raise AiError("Nieznana operacja serwerowni", 404)
        mining._save_farm(db, account_id, farm)
        _save(db, account_id, lab)
        return _view(db, account_id, now_min)
