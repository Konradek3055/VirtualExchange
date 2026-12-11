"""Łańcuch dostaw sprzętu na serwerze: z niego hurtownia w kopalni bierze karty, ASIC-e i serwery CPU.

Giganci istnieją od startu gry (jak w trybie offline): Lithova robi maszyny EUV, Formosa naświetla nimi wafle,
a z wafli Nerovia robi karty, Coretex procesory, Memora pamięć RAM; Sileca robi chipy do ASIC-ów z własnego krzemu.
Każdy może mieć awarię. Gdy Lithova stoi, Formosie kończą się sprawne maszyny i po kilku dniach gry brakuje wafli –
a za nimi kart, procesorów i pamięci. Firmy graczy z fabrykami tych towarów sprzedają je hurtowni (economy_hour),
więc gracz może załatać lukę w dostawach i na tym zarobić.

Stan jest w mining_meta["supply"]: pula towarów hurtowni (sztuki), zapasy gigantów i ich awarie.
"""
from __future__ import annotations

import random

# Produkcja na godzinę gry przy pełnej sprawności.
LITHO_PER_HOUR = 0.005           # Lithova: maszyny EUV
LITHO_WEAR_PER_HOUR = 0.004      # Formosa eksploatuje maszyny
LITHO_NEEDED = 0.05              # tyle maszyn trzeba do pełnej wydajności Formosy
LITHO_CAP = 1.0
WAFERS_PER_HOUR = 30.0
CHAIN = [
    # (symbol, nazwa, towar, sztuk na godzinę, wafli na sztukę)
    ("NRVA", "Nerovia", "gpu", 6.0, 2.0),
    ("CRTX", "Coretex", "cpu", 9.0, 2.0 / 3.0),
    ("MMRA", "Memora", "ram", 30.0, 1.0 / 6.0),
]
SILECA_CHIPS_PER_HOUR = 20.0     # chipy do ASIC-ów, z krzemu (bez wafli 3 nm)
POOL_CAP_HOURS = 96              # hurtownia trzyma najwyżej 4 doby produkcji
OUTAGE_CHANCE = 0.0015           # na godzinę na giganta (średnio raz na ~4 tygodnie gry)
OUTAGE_HOURS = (12, 72)
GOODS = ("gpu", "cpu", "ram", "chips")

GIANTS = {
    "LTHV": ("Lithova Systems", "Maszyny litograficzne EUV – jedyny producent na świecie."),
    "FRMS": ("Formosa Foundry", "Wafle 3 nm; potrzebuje sprawnych maszyn Lithovy."),
    "NRVA": ("Nerovia", "Karty graficzne i akceleratory AI z wafli Formosy."),
    "CRTX": ("Coretex", "Procesory do komputerów i serwerów z wafli Formosy."),
    "MMRA": ("Memora", "Pamięć RAM z wafli Formosy."),
    "SLCA": ("Sileca Semiconductors", "Chipy do koparek ASIC z własnego krzemu."),
}


def new_state() -> dict:
    return {
        "litho": 0.5,                                   # pół roku pracy Formosy w zapasie (125 h gry bez Lithovy)
        "pool": {"gpu": 120.0, "cpu": 150.0, "ram": 400.0, "chips": 600.0},
        "outage": {},                                   # symbol -> godzin awarii do końca
        "made": {g: 0.0 for g in GOODS},                # produkcja ostatniej godziny (do widoku)
        "wafers": 0.0,
        "bought": {g: 0.0 for g in GOODS},              # kupione od graczy w ostatniej godzinie
    }


def load(raw: str | None) -> dict:
    import json
    st = new_state()
    if raw:
        try:
            st.update(json.loads(raw))
        except ValueError:
            pass
    for g in GOODS:
        st["pool"].setdefault(g, 0.0)
        st["made"].setdefault(g, 0.0)
        st.setdefault("bought", {}).setdefault(g, 0.0)
    return st


def pool_cap(good: str) -> float:
    per_hour = {"chips": SILECA_CHIPS_PER_HOUR}.get(good) or next(r[3] for r in CHAIN if r[2] == good)
    return per_hour * POOL_CAP_HOURS


def up(st: dict, symbol: str) -> bool:
    return st["outage"].get(symbol, 0) <= 0


def hour(st: dict, rnd: random.Random | None = None) -> list[str]:
    """Jedna godzina gry łańcucha. Zwraca komunikaty o awariach i powrotach (do dziennika kopalni)."""
    rnd = rnd or random.Random()
    news = []
    for sym in GIANTS:
        left = st["outage"].get(sym, 0)
        if left > 0:
            st["outage"][sym] = left - 1
            if left - 1 <= 0:
                st["outage"].pop(sym, None)
                news.append(f"{GIANTS[sym][0]} wznawia produkcję.")
        elif rnd.random() < OUTAGE_CHANCE:
            hours = rnd.randint(*OUTAGE_HOURS)
            st["outage"][sym] = hours
            news.append(f"Awaria w {GIANTS[sym][0]} – produkcja stoi ok. {hours} h gry.")
    # Lithova dokłada maszyny, Formosa je zużywa.
    if up(st, "LTHV"):
        st["litho"] = min(LITHO_CAP, st["litho"] + LITHO_PER_HOUR)
    wafers = 0.0
    if up(st, "FRMS") and st["litho"] > 0:
        wafers = WAFERS_PER_HOUR * min(1.0, st["litho"] / LITHO_NEEDED)
        st["litho"] = max(0.0, st["litho"] - LITHO_WEAR_PER_HOUR)
    st["wafers"] = round(wafers, 3)
    # Wafle dzielone po równo według zapotrzebowania odbiorców, którzy działają.
    need = {sym: per_hour * per_unit for sym, _, _, per_hour, per_unit in CHAIN if up(st, sym)}
    share = min(1.0, wafers / sum(need.values())) if need else 0.0
    for sym, _, good, per_hour, _ in CHAIN:
        made = per_hour * share if sym in need else 0.0
        st["made"][good] = round(made, 3)
        st["pool"][good] = min(pool_cap(good), st["pool"][good] + made)
    chips = SILECA_CHIPS_PER_HOUR if up(st, "SLCA") else 0.0
    st["made"]["chips"] = chips
    st["pool"]["chips"] = min(pool_cap("chips"), st["pool"]["chips"] + chips)
    return news


def room(st: dict, good: str) -> float:
    """Ile sztuk hurtownia dokupi od graczy (do pełnej puli)."""
    return max(0.0, pool_cap(good) - st["pool"].get(good, 0.0))


def take(st: dict, good: str, qty: float) -> bool:
    if st["pool"].get(good, 0.0) + 1e-9 < qty:
        return False
    st["pool"][good] = st["pool"][good] - qty
    return True


def view(st: dict) -> list[dict]:
    """Łańcuch do pokazania w sklepie: kto działa, co produkuje i ile jest w hurtowni."""
    rows = []
    for sym, (name, desc) in GIANTS.items():
        made, good = _made(st, sym)
        rows.append({
            "symbol": sym, "name": name, "description": desc, "good": good,
            "status": "awaria" if not up(st, sym) else "działa",
            "outage_hours": int(st["outage"].get(sym, 0)),
            "per_hour": round(made or 0.0, 3),
            "pool": round(st["pool"].get(good, 0.0), 1) if good in GOODS else None,
        })
    return rows


def _made(st: dict, sym: str) -> tuple[float, str]:
    if sym == "LTHV":
        return (LITHO_PER_HOUR if up(st, "LTHV") else 0.0), "litho"
    if sym == "FRMS":
        return st.get("wafers", 0.0), "wafers"
    if sym == "SLCA":
        return st["made"].get("chips", 0.0), "chips"
    good = _good(sym)
    return st["made"].get(good, 0.0), good


def _good(sym: str) -> str:
    return next(r[2] for r in CHAIN if r[0] == sym)


def litho_hours_left(st: dict) -> float:
    """Na ile godzin gry Formosie wystarczy maszyn, gdyby Lithova stanęła."""
    return st["litho"] / LITHO_WEAR_PER_HOUR
