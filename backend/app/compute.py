"""Serwery CPU w kopalni: farma obliczeń (zlecenia firm z gry) i hosting (abonamenty firm).

Czyste funkcje na słowniku farm["compute"] – pieniądze rozlicza wywołujący (serwer: mining.step,
offline: OfflineMarket). Ten sam kod jest w local/Compute.kt; generator zleceń to prosty LCG na liczbach
całkowitych, więc na serwerze i w telefonie powstają identyczne oferty (test zgodności: tools/compute_expected.py).
"""
from __future__ import annotations

# Zlecenia: rodzaj, tytuł, mnożnik stawki (USD za rdzeniogodzinę = BASE_RATE_MILLI / 1000 × mnożnik / 100).
JOB_KINDS = [
    ("render", "Render reklamy", 90),
    ("sim", "Symulacja crash-testu", 110),
    ("build", "Kompilacja gry", 80),
    ("data", "Analiza danych giełdowych", 100),
    ("weather", "Prognoza pogody", 120),
    ("science", "Obliczenia naukowe", 130),
]
CLIENTS = ["Nerovia", "Coretex", "Formosa Foundry", "Lithova Systems", "Memora", "Studio Pixelforge",
           "Instytut Klimatu", "Bank Centralny Gry"]
BASE_RATE_MILLI = 60           # 0,06 USD za rdzeniogodzinę przy mnożniku 100
OFFERS = 5
REFRESH_HOURS = 6
MAX_ACTIVE = 3
PENALTY_PCT = 25               # kara za niedotrzymany termin: % nagrody
MIN_CORES = 32                 # oferty liczone co najmniej dla jednego serwera 1U

# Hosting: abonament = PLAN_CORES rdzeni; cena rynkowa za abonament na godzinę (USD × 100).
PLAN_CORES = 4
MARKET_PLAN_CENTS = 20
DEFAULT_PLAN_CENTS = 20
MAX_OCCUPANCY = 0.85            # część klientów zawsze jest u konkurencji
MAX_PLAN_CENTS = 300


class Lcg:
    """Generator liczb pseudolosowych identyczny w Pythonie i Kotlinie (31-bitowy LCG)."""

    def __init__(self, seed: int):
        self.state = seed % 2147483648

    def next(self, bound: int) -> int:
        self.state = (self.state * 1103515245 + 12345) % 2147483648
        return (self.state >> 8) % bound


def new_state() -> dict:
    return {"offers": [], "slot": -1, "active": [], "done": 0, "failed": 0, "earned_cents": 0, "penalties_cents": 0,
            "hosting": {"plan_cents": DEFAULT_PLAN_CENTS, "occupied": 0.0, "reputation": 70.0, "earned_cents": 0,
                        "last_hour_cents": 0, "plans": 0},
            "last_hour_core_h": 0.0}


def load(raw: dict | None) -> dict:
    st = new_state()
    if raw:
        st.update({k: v for k, v in raw.items() if k != "hosting"})
        st["hosting"].update(raw.get("hosting", {}))
    return st


def offers_for(seed: int, slot: int, capacity: int) -> list[dict]:
    """Oferty na dany przedział czasu (slot = numer 6-godzinnego okna gry), dopasowane do mocy gracza."""
    rng = Lcg(seed * 7919 + slot * 104729 + 17)
    cap = max(MIN_CORES, capacity)
    out = []
    for i in range(OFFERS):
        kind, title, mult = JOB_KINDS[rng.next(len(JOB_KINDS))]
        client = CLIENTS[rng.next(len(CLIENTS))]
        hours = 12 + rng.next(61)                          # termin 12–72 h gry
        load_pct = 30 + rng.next(111)                      # 30–140% mocy przez cały termin
        core_hours = max(500, cap * hours * load_pct // 100 // 100 * 100)
        # Pilne zlecenia (dużo pracy na krótki termin) płacą więcej.
        urgency = 100 + max(0, load_pct - 80) // 2
        reward_cents = core_hours * BASE_RATE_MILLI * mult * urgency // 100_000
        out.append({"id": slot * 10 + i, "kind": kind, "title": title, "client": client, "core_hours": core_hours,
                    "hours": hours, "reward_cents": reward_cents, "penalty_cents": reward_cents * PENALTY_PCT // 100})
    return out


def refresh_offers(st: dict, seed: int, now_min: float, capacity: int) -> None:
    slot = int(now_min // (REFRESH_HOURS * 60))
    if slot != st.get("slot"):
        taken = {j["id"] for j in st["active"]}
        st["offers"] = [o for o in offers_for(seed, slot, capacity) if o["id"] not in taken]
        st["slot"] = slot


def accept(st: dict, job_id: int, now_min: float) -> dict:
    if len(st["active"]) >= MAX_ACTIVE:
        raise ValueError(f"Najwyżej {MAX_ACTIVE} zlecenia naraz – dokończ któreś")
    job = next((o for o in st["offers"] if o["id"] == job_id), None)
    if job is None:
        raise ValueError("Tego zlecenia już nie ma – odśwież listę")
    st["offers"].remove(job)
    active = dict(job, progress=0.0, deadline=now_min + job["hours"] * 60.0)
    st["active"].append(active)
    return active


def work(st: dict, core_hours: float, now_min: float) -> tuple[list[dict], list[dict]]:
    """Rozdziela moc (rdzeniogodziny z tej porcji czasu) na zlecenia od najbliższego terminu.
    Zwraca (ukończone, przeterminowane) – nagrody i kary rozlicza wywołujący."""
    left = core_hours
    done, failed = [], []
    for job in sorted(st["active"], key=lambda j: (j["deadline"], j["id"])):
        if left > 0:
            take = min(left, job["core_hours"] - job["progress"])
            job["progress"] += take
            left -= take
        if job["progress"] >= job["core_hours"] - 1e-6:
            done.append(job)
        elif now_min >= job["deadline"]:
            failed.append(job)
    for job in done + failed:
        st["active"].remove(job)
    st["done"] += len(done)
    st["failed"] += len(failed)
    st["earned_cents"] += sum(j["reward_cents"] for j in done)
    st["last_hour_core_h"] = core_hours - left
    return done, failed


def hosting_hour(st: dict, cores: float, up: bool, hours: float) -> int:
    """Godzina hostingu: abonenci przychodzą przy uczciwej cenie i dobrej opinii, odchodzą po awariach.
    Zwraca przychód w centach (rozlicza wywołujący)."""
    h = st["hosting"]
    plans = int(cores // PLAN_CORES)
    h["plans"] = plans
    if up and plans > 0:
        h["reputation"] = min(100.0, h["reputation"] + 0.5 * hours)
    elif plans > 0 or h["occupied"] > 0:
        h["reputation"] = max(0.0, h["reputation"] - 5.0 * hours)
    price = max(1, int(h["plan_cents"]))
    # Popyt: cena rynkowa / Twoja cena (do kwadratu) × opinia; zajętość dochodzi do celu ok. 10% na godzinę.
    target = min(MAX_OCCUPANCY, (MARKET_PLAN_CENTS / price) ** 2 * (0.3 + 0.7 * h["reputation"] / 100.0)) if up else 0.0
    occ = h["occupied"] / plans if plans else 0.0
    if up:
        occ += (target - occ) * min(1.0, 0.1 * hours)
    else:
        occ *= max(0.0, 1.0 - 0.3 * hours)            # przy awarii klienci uciekają szybko
    h["occupied"] = max(0.0, min(float(plans), occ * plans))
    cents = int(h["occupied"] * price * hours) if up else 0
    h["earned_cents"] += cents
    h["last_hour_cents"] = int(cents / hours) if hours > 0 else 0
    return cents
