"""Kopanie kryptowalut na serwerze: wspólne sieci monet dla wszystkich graczy.

Model jak w trybie offline aplikacji (local/Mining.kt), ale wieloosobowy:
  - każda moneta (BTC, VXC, KRN) ma jedną sieć z wysokością, trudnością, nagrodą i halvingiem,
  - moc wszystkich graczy + reszty sieci (NPC) dzieli nagrody za bloki (pula albo solo),
  - prąd, czynsz i sprzęt to prawdziwe przelewy USD do kont systemowych (pieniądz nie znika),
  - nowe monety są emitowane na konta górników, a NPC sprzedają część na giełdzie.
Czas gry płynie szybciej niż prawdziwy (VE_MINING_TIME_SCALE, domyślnie 60: minuta = godzina gry).
"""
from __future__ import annotations

import asyncio
import json
import logging
import math
import os
import random
import secrets
import time
from decimal import Decimal, ROUND_DOWN, ROUND_HALF_UP

from .db import connect, transaction
from . import supply, compute
from .engine import D, get_balance, set_balance, place_order
from .schemas import OrderIn

log = logging.getLogger("virtualexchange.mining")
_rnd = random.Random()


class MiningError(Exception):
    pass


# ---------------------------------------------------------------- katalog

COINS = [
    # symbol, nazwa, algorytm, jednostka, minuty bloku, nagroda, halving, retarget, moc NPC, koszt NPC/jedn./dobę
    dict(symbol="BTC", name="Bitcoin", algo="SHA-256", unit="TH/s", block_minutes=10.0, reward=0.00175,
         halving=52_560, retarget=144, npc_start=60_000.0, npc_cost=0.16),
    dict(symbol="VXC", name="VirtualCoin", algo="VexHash", unit="MH/s", block_minutes=2.5, reward=0.04,
         halving=210_240, retarget=288, npc_start=14_000.0, npc_cost=0.032),
    dict(symbol="KRN", name="Kryon", algo="KryoHash", unit="MH/s", block_minutes=1.0, reward=6.0,
         halving=525_600, retarget=720, npc_start=90_000.0, npc_cost=0.045),
]
COIN = {c["symbol"]: c for c in COINS}

HARDWARE = [
    # Karty konsumenckie (NX): tanie, dobre do kopania, mało pamięci do AI.
    # vram w GB, tflops = FP16/BF16 (gęste), bw = przepustowość pamięci w TB/s (decyduje o szybkości serwowania modeli),
    # fp8 = sprzętowe FP8 (przyspiesza trening po badaniu „Trening w FP8”), sxm = moduł tylko do serwera HGX.
    dict(id="nx2060", kind="gpu", segment="consumer", name="Nerovia NX 2060", price=280.0, watts=130.0, vram=6, tflops=26.0, bw=0.34,
         hash={"VexHash": 28.0, "KryoHash": 18.0}, note="Tania na start, słaba sprawność."),
    dict(id="nx3070", kind="gpu", segment="consumer", name="Nerovia NX 3070", price=520.0, watts=140.0, vram=8, tflops=40.0, bw=0.45,
         hash={"VexHash": 62.0, "KryoHash": 40.0}, note="Najlepszy stosunek mocy do prądu na VexHash."),
    dict(id="nx3080", kind="gpu", segment="consumer", name="Nerovia NX 3080", price=780.0, watts=230.0, vram=10, tflops=60.0, bw=0.76,
         hash={"VexHash": 98.0, "KryoHash": 70.0}, note="Mocna, ale grzeje i ciągnie prąd."),
    dict(id="nx4080", kind="gpu", segment="consumer", name="Nerovia NX 4080 (16 GB)", price=1150.0, watts=280.0, vram=16, tflops=98.0,
         bw=0.72, fp8=True, hash={"VexHash": 112.0, "KryoHash": 98.0},
         note="Dużo pamięci jak na kartę do gier; sensowna pod małe modele AI."),
    dict(id="nx4090", kind="gpu", segment="consumer", name="Nerovia NX 4090", price=1650.0, watts=320.0, vram=24, tflops=165.0, bw=1.0,
         fp8=True, hash={"VexHash": 135.0, "KryoHash": 128.0},
         note="Flagowiec; najlepsza na KryoHash i najlepsza konsumencka do AI."),
    # Karty profesjonalne: dużo pamięci i mocy do AI, drogie, kopanie się nimi nie zwraca, małe dostawy.
    dict(id="nv_l20", kind="gpu", segment="pro", name="Nerovia L20 (24 GB)", price=2400.0, watts=75.0, vram=24, tflops=120.0, bw=0.3,
         fp8=True, hash={"VexHash": 40.0, "KryoHash": 30.0}, stock_cap=16,
         note="Mała karta do serwowania modeli: 75 W, ale wolna pamięć."),
    dict(id="nv_v40", kind="gpu", segment="pro", name="Nerovia V40 (48 GB)", price=5200.0, watts=300.0, vram=48, tflops=150.0, bw=0.86,
         hash={"VexHash": 110.0, "KryoHash": 95.0}, stock_cap=12, note="Karta stacji roboczej: 48 GB pamięci, pasywne chłodzenie."),
    dict(id="nv_v80", kind="gpu", segment="pro", name="Nerovia V80 (80 GB)", price=12500.0, watts=400.0, vram=80, tflops=312.0, bw=2.0,
         hash={"VexHash": 150.0, "KryoHash": 140.0}, stock_cap=8, note="Akcelerator centrum danych, 80 GB HBM."),
    dict(id="nv_h90", kind="gpu", segment="pro", name="Nerovia H90 SXM (94 GB)", price=28000.0, watts=700.0, vram=94, tflops=990.0,
         bw=3.35, fp8=True, sxm=True, hash={"VexHash": 190.0, "KryoHash": 180.0}, stock_cap=8,
         note="Akcelerator AI w module SXM – tylko w serwerze HGX z NVLink."),
    dict(id="nv_b100", kind="gpu", segment="pro", name="Nerovia B100 SXM (180 GB)", price=52000.0, watts=1000.0, vram=180, tflops=2250.0,
         bw=8.0, fp8=True, sxm=True, hash={"VexHash": 240.0, "KryoHash": 230.0}, stock_cap=4,
         note="Najnowsza generacja: ponad dwa razy więcej mocy i pamięci niż H90. Moduł SXM."),
    dict(id="hf_s9", kind="asic", name="Hashforge S9", price=180.0, watts=1350.0, hash={"SHA-256": 14.0},
         note="Stary ASIC z drugiej ręki. Opłaca się tylko przy bardzo tanim prądzie."),
    dict(id="hf_s19", kind="asic", name="Hashforge S19", price=1900.0, watts=3250.0, hash={"SHA-256": 95.0},
         note="Standard kopalni Bitcoina."),
    dict(id="hf_s21", kind="asic", name="Hashforge S21", price=4800.0, watts=3550.0, hash={"SHA-256": 200.0},
         note="Najnowszy ASIC, najniższe zużycie na TH."),
    dict(id="rig6", kind="rig", name="Rama 6×GPU + zasilacz 1000 W", price=140.0, watts=0.0, hash={}, slots=6, psu=1000.0,
         note="Otwarta rama, riser-y, zasilacz 80+ Gold."),
    dict(id="rig6p", kind="rig", name="Rama 6×GPU + zasilacz 1600 W", price=260.0, watts=0.0, hash={}, slots=6, psu=1600.0,
         note="Mocniejszy zasilacz pod NX 3080/4090."),
    # Serwery CPU (farma obliczeń albo hosting): procesory od Coretexu, pamięć od Memory – zajmują gniazdo jak ASIC.
    dict(id="cpu1u", kind="cpu", name="Serwer 1U · 32 rdzenie", price=2400.0, watts=350.0, hash={}, cores=32, stock_cap=12,
         parts={"cpu": 1.0, "ram": 4.0}, note="Mały serwer do szafy – dobry na pierwsze zlecenia."),
    dict(id="cpu2u", kind="cpu", name="Serwer 2U · 128 rdzeni", price=8200.0, watts=950.0, hash={}, cores=128, stock_cap=8,
         parts={"cpu": 2.0, "ram": 16.0}, note="Dwa procesory po 64 rdzenie – najlepsza cena za rdzeń."),
    dict(id="cpublade", kind="cpu", name="Kaseta blade · 384 rdzenie", price=23000.0, watts=2600.0, hash={}, cores=384, stock_cap=4,
         parts={"cpu": 6.0, "ram": 48.0}, note="Sześć procesorów w jednej obudowie; dużo ciepła na jedno gniazdo."),
    # Obudowy serwerów AI (stoją w serwerowni, nie w kopalni). Procesor, pamięć, sieć i dyski wybiera się osobno (SERVER_PARTS).
    dict(id="ws4", kind="server", segment="pro", name="Stacja robocza AI (4× PCIe)", price=1800.0, watts=0.0, hash={}, slots=4,
         psu=2200.0, base_watts=120.0, fabric="pcie", stock_cap=20,
         note="Wieża na biurko: 4 karty PCIe (do gier albo profesjonalne). Dobra na start."),
    dict(id="srv4u8", kind="server", segment="pro", name="Serwer 4U 8× PCIe", price=6500.0, watts=0.0, hash={}, slots=8,
         psu=5500.0, base_watts=250.0, fabric="pcie", stock_cap=10,
         note="Serwer do szafy: 8 kart PCIe połączonych przez magistralę PCIe 4.0."),
    dict(id="hgx8", kind="server", segment="pro", name="Serwer HGX 8× SXM z NVLink", price=24000.0, watts=0.0, hash={}, slots=8,
         psu=10500.0, base_watts=500.0, fabric="nvlink", sxm_host=True, stock_cap=5,
         note="Płyta HGX: 8 modułów SXM (H90/B100) spiętych NVLink – trening skaluje się prawie liniowo."),
]
HW = {h["id"]: h for h in HARDWARE}

# Ile sztuk towaru producenta zużywa jedno urządzenie (jak Hardware.units offline): karty – „gpu” Nerovii,
# ASIC-e – „chips” Sileki. Ramy i obudowy serwerów AI to stal i blacha – bez ograniczeń dostaw.
UNITS = {"nx2060": 0.15, "nx3070": 0.28, "nx3080": 0.42, "nx4080": 0.63, "nx4090": 0.9, "nv_l20": 1.3, "nv_v40": 2.8,
         "nv_v80": 6.8, "nv_h90": 15.0, "nv_b100": 28.0, "hf_s9": 2.0, "hf_s19": 12.0, "hf_s21": 25.0}
GOOD_OF = {"gpu": "gpu", "asic": "chips"}


def goods_needed(hw: dict) -> dict[str, float]:
    """Towary z łańcucha dostaw na jedną sztukę sprzętu ({} = bez ograniczeń)."""
    if hw.get("parts"):
        return dict(hw["parts"])
    good = GOOD_OF.get(hw["kind"])
    return {good: UNITS.get(hw["id"], 1.0)} if good else {}

# Części serwera AI. feed = ile kart procesor nadąży karmić danymi; ram_gb – pamięć na offload; scale – skalowanie
# między serwerami; disk_tb – miejsce na zbiory danych.
SERVER_PARTS = {
    "cpu": [dict(id="c16", name="1× 16 rdzeni", price=600.0, watts=120.0, feed=4),
            dict(id="c64", name="1× 64 rdzenie", price=2400.0, watts=280.0, feed=8),
            dict(id="c2x96", name="2× 96 rdzeni", price=8500.0, watts=700.0, feed=16)],
    "ram": [dict(id="r128", name="128 GB RAM", price=450.0, watts=40.0, ram_gb=128),
            dict(id="r512", name="512 GB RAM", price=1700.0, watts=100.0, ram_gb=512),
            dict(id="r2t", name="2 TB RAM", price=7000.0, watts=300.0, ram_gb=2048)],
    "net": [dict(id="e25", name="Ethernet 25 Gb/s", price=300.0, watts=15.0, scale=0.55),
            dict(id="e100", name="Ethernet 100 Gb/s", price=1400.0, watts=25.0, scale=0.8),
            dict(id="ib400", name="InfiniBand 400 Gb/s", price=6500.0, watts=60.0, scale=0.95)],
    "disk": [dict(id="d4", name="NVMe 4 TB", price=350.0, watts=10.0, disk_tb=4),
             dict(id="d30", name="NVMe 30 TB", price=2400.0, watts=30.0, disk_tb=30),
             dict(id="d120", name="NVMe 120 TB", price=9000.0, watts=80.0, disk_tb=120)],
}
PART = {p["id"]: dict(p, slot=slot) for slot, parts in SERVER_PARTS.items() for p in parts}
DEFAULT_CFG = {"ws4": dict(cpu="c16", ram="r128", net="e25", disk="d4"),
               "srv4u8": dict(cpu="c64", ram="r512", net="e100", disk="d30"),
               "hgx8": dict(cpu="c2x96", ram="r2t", net="ib400", disk="d30")}


def cfg_value(cfg: dict, unpaid: list | None = None) -> float:
    """Wartość części serwera; części, za które gracz nie zapłacił (migracja starych zapisów), się nie liczą."""
    return sum(PART[pid]["price"] for slot, pid in (cfg or {}).items() if pid in PART and slot not in (unpaid or []))

LOCATIONS = [
    dict(id="room", name="Pokój", slots=2, max_kw=1.8, cooling_kw=1.4, power=0.24, rent_day=0.0, price=0.0, ambient=23.0,
         description="Gniazdko w mieszkaniu i otwarte okno. Taryfa domowa."),
    dict(id="garage", name="Garaż", slots=6, max_kw=7.0, cooling_kw=5.0, power=0.19, rent_day=4.0, price=1500.0, ambient=18.0,
         description="Osobne przyłącze 7 kW i wentylatory w ścianie."),
    dict(id="warehouse", name="Hala magazynowa", slots=16, max_kw=30.0, cooling_kw=20.0, power=0.13, rent_day=25.0, price=9000.0,
         ambient=20.0, description="Taryfa przemysłowa i klimatyzacja."),
    dict(id="hydro", name="Kontener przy elektrowni wodnej", slots=40, max_kw=120.0, cooling_kw=90.0, power=0.06, rent_day=120.0,
         price=45000.0, ambient=12.0, description="Prąd prosto z turbiny. Najtaniej na świecie, ale trzeba mieć skalę."),
]
LOC = {l["id"]: l for l in LOCATIONS}
COOLING_NAMES = ["Standard", "Wentylatory przemysłowe", "Klimatyzacja precyzyjna", "Chłodzenie zanurzeniowe"]

# Hurtownia: ograniczony magazyn, dostawa co dobę gry, ceny zależne od braków i od koniunktury na kryptowalutach.
SHOP_STOCK = {"gpu": 40, "asic": 20, "rig": 60, "server": 8}
SHOP_RESTOCK_SHARE = 0.25          # jedna dostawa uzupełnia ćwierć pełnego magazynu
SHOP_DELIVERY_MINUTES = 24 * 60    # co dobę gry
IMPORT_PREMIUM = 1.35
IMPORT_ETA_MINUTES = 12 * 60
START_PRICE = {"BTC": 65000.0, "VXC": 40.0, "KRN": 0.85}

MODE_HASH = {"eco": 0.82, "std": 1.0, "oc": 1.14}
MODE_WATTS = {"eco": 0.66, "std": 1.0, "oc": 1.32}
MODE_WEAR = {"eco": 0.7, "std": 1.0, "oc": 1.7}

# Konta systemowe: dokąd płyną pieniądze za prąd/sprzęt i kto dostaje nagrody reszty sieci.
POWER_ACCOUNT = "Sieć energetyczna"
SHOP_ACCOUNT = "Hurtownia sprzętu"
MINERS_ACCOUNT = "Górnicy sieci"


def stock_cap(hw: dict) -> int:
    """Pełny magazyn hurtowni dla modelu (sprzęt profesjonalny przychodzi w małych partiach)."""
    return int(hw.get("stock_cap") or SHOP_STOCK[hw["kind"]])


def cooling_mult(level: int) -> float:
    return 1.0 + 0.35 * level


def cooling_cost(loc: dict, level: int) -> float:
    return max(300.0, loc["cooling_kw"] * 260.0 * (level + 1))


def time_scale() -> float:
    try:
        from .social import setting
        custom = setting("mining_time_scale")
        if custom:
            return max(1.0, float(custom))
    except Exception:
        pass
    try:
        return max(1.0, float(os.environ.get("VE_MINING_TIME_SCALE", "60")))
    except ValueError:
        return 60.0


def mining_enabled() -> bool:
    explicit = os.environ.get("VE_MINING_ENABLED")
    if explicit is not None:
        return explicit == "1"
    return "PYTEST_CURRENT_TEST" not in os.environ


# ---------------------------------------------------------------- baza

def init_tables(db) -> None:
    db.executescript("""
    CREATE TABLE IF NOT EXISTS mining_networks(
        symbol TEXT PRIMARY KEY,
        state TEXT NOT NULL
    );
    CREATE TABLE IF NOT EXISTS mining_farms(
        account_id INTEGER PRIMARY KEY REFERENCES accounts(id),
        state TEXT NOT NULL,
        updated_at INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS mining_meta(
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
    );
    """)


def _meta(db, key: str, default: str) -> str:
    row = db.execute("SELECT value FROM mining_meta WHERE key=?", (key,)).fetchone()
    return row["value"] if row else default


def _set_meta(db, key: str, value: str) -> None:
    db.execute("INSERT INTO mining_meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", (key, value))


def _system_account(db, name: str) -> int:
    row = db.execute("SELECT id FROM accounts WHERE username=?", (name,)).fetchone()
    if row:
        return row["id"]
    cur = db.execute("INSERT INTO accounts(username,api_key) VALUES(?,?)", (name, f"sys-{secrets.token_hex(12)}"))
    return cur.lastrowid


def _supply(db) -> dict:
    return supply.load(_meta(db, "supply", ""))


def _save_supply(db, st: dict) -> None:
    _set_meta(db, "supply", json.dumps(st))


def _shop_state(db, now_min: float) -> dict:
    """Stan magazynu hurtowni. Dostawy co dobę gry, ale tylko z tego, co wyprodukował łańcuch dostaw
    (giganci i firmy graczy) – gdy brakuje wafli, karty i procesory nie dojeżdżają."""
    st = json.loads(_meta(db, "shop", "{}") or "{}")
    nxt = float(st.get("next_delivery", now_min + SHOP_DELIVERY_MINUTES))
    stock = st.get("stock", {})
    for h in HARDWARE:
        stock.setdefault(h["id"], stock_cap(h))
    short = set(st.get("short", []))
    if now_min >= nxt:
        sup = _supply(db)
        while now_min >= nxt:
            short = set()
            for h in HARDWARE:
                full = stock_cap(h)
                want = min(full - int(stock[h["id"]]), max(1, int(full * SHOP_RESTOCK_SHARE)))
                need = goods_needed(h)
                if want <= 0:
                    continue
                if need:
                    possible = min(int(sup["pool"].get(g, 0.0) // q) for g, q in need.items())
                    got = min(want, possible)
                    for g, q in need.items():
                        supply.take(sup, g, got * q)
                    if got < want:
                        short.add(h["id"])
                else:
                    got = want
                stock[h["id"]] = int(stock[h["id"]]) + got
            nxt += SHOP_DELIVERY_MINUTES
        _save_supply(db, sup)
    st.update(stock=stock, next_delivery=nxt, short=sorted(short))
    return st


def _save_shop(db, st: dict) -> None:
    _set_meta(db, "shop", json.dumps(st))


def _shop_price(db, hw: dict, stock: int) -> float:
    """Cena katalogowa × braki w magazynie (do +60%) × koniunktura (drożeje, gdy kopanie się opłaca)."""
    full = stock_cap(hw)
    scarcity = 1.0 + 0.6 * max(0.0, 1.0 - stock / full)
    coins = [c["symbol"] for c in COINS if c["algo"] in hw["hash"]]
    if coins:
        ratio = sum(_price(db, s) / START_PRICE.get(s, _price(db, s) or 1.0) for s in coins) / len(coins)
        market = min(1.6, max(0.75, ratio ** 0.35))
    else:
        market = 1.0
    return round(hw["price"] * scarcity * market, 2)


def _ensure_coin_assets(db) -> None:
    for c in COINS:
        db.execute("INSERT OR IGNORE INTO assets(symbol,name,last_price,description) VALUES(?,?,?,?)",
                   (c["symbol"], c["name"], {"BTC": "65000", "VXC": "40", "KRN": "0.85"}[c["symbol"]],
                    "Kryptowaluta kopana przez graczy"))


def _networks(db) -> dict:
    nets = {}
    for c in COINS:
        row = db.execute("SELECT state FROM mining_networks WHERE symbol=?", (c["symbol"],)).fetchone()
        if row:
            nets[c["symbol"]] = json.loads(row["state"])
        else:
            nets[c["symbol"]] = dict(height=0, difficulty_hash=c["npc_start"], npc_hash=c["npc_start"], reward=c["reward"],
                                     window_blocks=0, window_minutes=0.0, minted=0.0, player_hash=0.0, log=[])
    return nets


def _save_networks(db, nets: dict) -> None:
    for sym, st in nets.items():
        db.execute("INSERT INTO mining_networks(symbol,state) VALUES(?,?) ON CONFLICT(symbol) DO UPDATE SET state=excluded.state",
                   (sym, json.dumps(st)))


def _new_farm() -> dict:
    return dict(devices=[], seq=0, location="room", owned=["room"], cooling={}, pool={c["symbol"]: "pool" for c in COINS},
                temperature=23.0, tripped=False, no_power=False, mined_usd_total=0.0, power_cost_total=0.0, mined_total={},
                history=[], events=[], hour_acc={"revenue": 0.0, "cost": 0.0}, hour_minutes=0.0, started_at=0)


def _farm(db, account_id: int) -> dict:
    row = db.execute("SELECT state FROM mining_farms WHERE account_id=?", (account_id,)).fetchone()
    return _migrate(json.loads(row["state"])) if row else _new_farm()


def _migrate(farm: dict) -> dict:
    """Zapisy sprzed serwerowni: rama w trybie „AI” wraca do kopania, dawny serwer srv8 staje się serwerem HGX."""
    for d in farm.get("devices", []):
        if d.get("model") == "srv8":
            # Dawny srv8 kosztował 9000 USD z częściami – odsprzedaż i odkup części nie mogą dać więcej, niż zapłacono.
            d.update(model="hgx8", dc=True, installed=False, coin="", cfg=dict(DEFAULT_CFG["hgx8"]), role="train",
                     chassis_value=9000.0, unpaid_parts=["cpu", "ram", "net", "disk"])
            for c in farm["devices"]:
                if c.get("rig") == d["id"] and c["model"] in HW and not HW[c["model"]].get("sxm"):
                    c["rig"] = 0
        elif d.get("coin") == "AI":
            d["coin"] = ""
    farm.pop("ai_cluster", None)
    farm.pop("ai_busy", None)
    return farm


def _save_farm(db, account_id: int, farm: dict) -> None:
    db.execute("INSERT INTO mining_farms(account_id,state,updated_at) VALUES(?,?,?) "
               "ON CONFLICT(account_id) DO UPDATE SET state=excluded.state, updated_at=excluded.updated_at",
               (account_id, json.dumps(farm), int(time.time())))


def _game_minutes(db) -> float:
    return float(_meta(db, "game_minutes", "0"))


def _time_label(minutes: float) -> str:
    day = int(minutes // 1440) + 1
    m = int(minutes % 1440)
    return f"dzień {day}, {m // 60:02d}:{m % 60:02d}"


def _event(farm: dict, minutes: float, text: str, tone: str = "info", db=None, account_id: int | None = None) -> None:
    farm["events"].insert(0, {"t": _time_label(minutes), "text": text, "tone": tone})
    del farm["events"][40:]
    if db is not None and account_id is not None and tone == "bad":
        from .social import notify
        notify(db, account_id, "Kopalnia: " + text, "mining")


def _price(db, symbol: str) -> float:
    row = db.execute("SELECT last_price FROM assets WHERE symbol=?", (symbol,)).fetchone()
    return float(row["last_price"] or 0) if row else 0.0


def _usd(db, account_id: int) -> Decimal:
    return get_balance(db, account_id, "USD")[0]


def _transfer_usd(db, src: int, dst: int, amount: Decimal) -> None:
    amount = amount.quantize(D("0.01"), rounding=ROUND_HALF_UP)
    if amount <= 0:
        return
    av, lk = get_balance(db, src, "USD")
    if av < amount:
        raise MiningError(f"Potrzebujesz {amount} USD")
    set_balance(db, src, "USD", av - amount, lk)
    dav, dlk = get_balance(db, dst, "USD")
    set_balance(db, dst, "USD", dav + amount, dlk)


def _mint(db, account_id: int, symbol: str, amount: float) -> float:
    q = Decimal(str(amount)).quantize(D("0.00000001"), rounding=ROUND_DOWN)
    if q <= 0:
        return 0.0
    av, lk = get_balance(db, account_id, symbol)
    set_balance(db, account_id, symbol, av + q, lk)
    row = db.execute("SELECT total_supply FROM assets WHERE symbol=?", (symbol,)).fetchone()
    if row is not None:
        db.execute("UPDATE assets SET total_supply=? WHERE symbol=?", (str(D(row["total_supply"] or "0") + q), symbol))
    return float(q)


# ---------------------------------------------------------------- symulacja farmy

def _cond_mult(c: float) -> float:
    return 1.0 if c >= 60.0 else 0.7 + 0.5 * c / 100.0


def _loc(farm: dict) -> dict:
    return LOC.get(farm["location"], LOCATIONS[0])


def _cooling_kw(farm: dict) -> float:
    loc = _loc(farm)
    return loc["cooling_kw"] * cooling_mult(int(farm["cooling"].get(loc["id"], 0)))


def _gpus_on(farm: dict, rig_id: int) -> list:
    return [d for d in farm["devices"] if d.get("rig") == rig_id and HW[d["model"]]["kind"] == "gpu" and "eta" not in d]


def _units(farm: dict) -> list:
    """Jednostki w gniazdach (rama z kartami albo ASIC): pobór, moc, algorytm, moneta, status."""
    out = []
    for d in farm["devices"]:
        if not d.get("installed") or "eta" in d:
            continue
        hw = HW[d["model"]]
        coin = COIN.get(d.get("coin", ""))
        mode = d.get("mode", "std")
        if hw["kind"] == "cpu":
            ok = not d.get("broken")
            out.append(dict(device=d, watts=hw["watts"] * MODE_WATTS[mode] if ok else 0.0, hash=0.0, algo="", coin="",
                            cpu=True, cores=hw["cores"] * MODE_HASH[mode] * _cond_mult(d["condition"]) if ok else 0.0,
                            role=d.get("role", "compute"),
                            status="Uszkodzony" if d.get("broken") else ("Hosting" if d.get("role") == "hosting" else "Obliczenia")))
            continue
        if hw["kind"] == "asic":
            ok = not d.get("broken") and coin is not None and coin["algo"] == "SHA-256"
            h = hw["hash"]["SHA-256"] * MODE_HASH[mode] * _cond_mult(d["condition"]) if ok else 0.0
            status = "Uszkodzony" if d.get("broken") else ("Wybierz monetę" if coin is None else "Pracuje")
            out.append(dict(device=d, watts=hw["watts"] * MODE_WATTS[mode] if ok else 0.0, hash=h, algo="SHA-256",
                            coin=d.get("coin", ""), status=status))
        else:
            cards = [c for c in _gpus_on(farm, d["id"]) if not c.get("broken")]
            algo = coin["algo"] if coin else ""
            watts = sum(HW[c["model"]]["watts"] * MODE_WATTS[mode] for c in cards)
            supported = all(algo in HW[c["model"]]["hash"] for c in cards)
            if coin is None:
                status = "Wybierz monetę"
            elif not cards:
                status = "Brak kart"
            elif not supported:
                status = f"Karty nie obsługują {coin['algo']}"
            elif watts > hw["psu"]:
                status = f"Za słaby zasilacz ({int(watts)} W > {int(hw['psu'])} W)"
            else:
                status = "Pracuje"
            if status != "Pracuje":
                out.append(dict(device=d, watts=0.0, hash=0.0, algo=algo, coin=d.get("coin", ""), status=status))
            else:
                h = sum(HW[c["model"]]["hash"].get(algo, 0.0) * _cond_mult(c["condition"]) for c in cards) * MODE_HASH[mode]
                out.append(dict(device=d, watts=watts + hw.get("base_watts", 35.0), hash=h, algo=algo, coin=d["coin"], status=status))
    return out


def hardware_outlook(h: dict, per_unit_day: dict, coin_of_algo: dict, power_price: float, price: float) -> dict:
    """Opłacalność sprzętu TERAZ: najlepsza moneta, przychód, prąd, zysk, zwrot i próg ceny prądu.

    Liczone z bieżącej trudności sieci, ceny monet i ceny prądu w lokalizacji gracza – opis w sklepie zmienia się
    razem z rynkiem zamiast stałego „opłaca się / nie opłaca”."""
    if not h["hash"]:
        return {}
    best = max(h["hash"], key=lambda a: h["hash"][a] * per_unit_day.get(a, 0.0))
    revenue = h["hash"][best] * per_unit_day.get(best, 0.0)
    kwh_day = h["watts"] / 1000.0 * 24.0
    power = kwh_day * power_price
    profit = revenue - power
    return dict(best_algo=best, best_coin=coin_of_algo.get(best, ""), revenue_day=round(revenue, 2),
                power_day=round(power, 2), profit_day=round(profit, 2),
                payback_days=round(price / profit, 1) if profit > 0 else None,
                breakeven_power=round(revenue / kwh_day, 3) if kwh_day > 0 else None,
                watts_per_unit=round(h["watts"] / h["hash"][best], 2) if h["hash"][best] > 0 else None)


def _pl(x: float, digits: int = 2) -> str:
    return f"{x:,.{digits}f}".replace(",", " ").replace(".", ",")


def _outlook_note(h: dict, o: dict, rank: int, peers: int, power_price: float) -> str:
    if not o:
        return f"{h.get('slots', 0)} gniazd na karty, zasilacz {int(h.get('psu', 0))} W. " + (
            "Wystarczy na mocne karty (NX 3080/4090)." if h.get("psu", 0) >= 1500 else "Na NX 4090/3080 może zabraknąć mocy zasilacza.")
    unit = "TH/s" if o["best_algo"] == "SHA-256" else "MH/s"
    if o["profit_day"] <= 0:
        head = "Teraz się nie opłaca."
    elif rank == 0:
        head = "Teraz najszybszy zwrot w swojej klasie."
    elif rank == peers - 1:
        head = "Teraz najwolniejszy zwrot w swojej klasie."
    else:
        head = f"Zwrot: miejsce {rank + 1} z {peers} w swojej klasie."
    parts = [head, f"Najlepiej kopie {o['best_coin']} ({_pl(o['watts_per_unit'])} W na 1 {unit})."]
    if o["profit_day"] > 0:
        parts.append(f"Przy Twoim prądzie ({_pl(power_price)} USD/kWh) zysk ok. {_pl(o['profit_day'])} USD na dobę gry"
                     + (f", zwrot po ~{o['payback_days']:.0f} dniach." if o["payback_days"] else "."))
    else:
        parts.append(f"Przy Twoim prądzie ({_pl(power_price)} USD/kWh) strata {_pl(abs(o['profit_day']))} USD na dobę gry.")
    if o["breakeven_power"] is not None:
        parts.append(f"Na plusie, dopóki prąd jest tańszy niż {_pl(o['breakeven_power'])} USD/kWh.")
    return " ".join(parts)


def _place(farm: dict, d: dict, loc: dict) -> int:
    """Ustawia nowy sprzęt: rama/ASIC do wolnego gniazda, karta do ramy z wolnym miejscem. Zwraca zajęte gniazda."""
    hw = HW[d["model"]]
    if hw["kind"] == "server":
        d.update(dc=True, installed=False, coin="")
        return 0
    target_id = d.pop("target", 0)
    target = next((x for x in farm["devices"] if x["id"] == target_id and HW[x["model"]]["kind"] == "server"
                   and "eta" not in x), None) if hw["kind"] == "gpu" and target_id else None
    if target is not None and len(_gpus_on(farm, target["id"])) < HW[target["model"]]["slots"] and fits(hw, HW[target["model"]]):
        d["rig"] = target["id"]
        return 0
    if target_id and hw["kind"] == "gpu":
        return 0        # karta zamówiona do serwera, którego już nie ma albo jest pełny – zostaje w magazynie
    if d.pop("storage", False):
        return 0
    if hw["kind"] in ("rig", "asic", "cpu"):
        if sum(1 for x in farm["devices"] if x.get("installed")) >= loc["slots"]:
            return 0
        d.update(installed=True, coin={"rig": "VXC", "asic": "BTC"}.get(hw["kind"], ""))
        if hw["kind"] == "cpu":
            d.setdefault("role", "compute")
        return 1
    for r in farm["devices"]:
        if HW[r["model"]]["kind"] == "rig" and r.get("installed") and len(_gpus_on(farm, r["id"])) < HW[r["model"]]["slots"] \
                and fits(hw, HW[r["model"]]):
            d["rig"] = r["id"]
            break
    return 0


def fits(card: dict, host: dict) -> bool:
    """Moduł SXM (H90, B100) wchodzi tylko do serwera HGX, a HGX przyjmuje tylko moduły SXM; karty PCIe – do ram i serwerów PCIe."""
    return bool(card.get("sxm")) == bool(host.get("sxm_host"))


def fit_error(card: dict, host: dict) -> str:
    if card.get("sxm"):
        return f"{card['name']} to moduł SXM – zamontujesz go tylko w serwerze HGX"
    return f"{host['name']} przyjmuje tylko moduły SXM (H90, B100)"


def server_ids(farm: dict) -> set:
    return {d["id"] for d in farm["devices"] if HW[d["model"]]["kind"] == "server"}


def in_datacenter(farm: dict, d: dict, servers: set | None = None) -> bool:
    """Serwer AI albo karta zamontowana w serwerze AI – tym sprzętem zarządza serwerownia, nie kopalnia."""
    if HW[d["model"]]["kind"] == "server":
        return True
    return HW[d["model"]]["kind"] == "gpu" and bool(d.get("rig")) and d["rig"] in (servers if servers is not None else server_ids(farm))


def _deliver(farm: dict, now_min: float) -> None:
    for d in farm["devices"]:
        if "eta" in d and d["eta"] <= now_min:
            del d["eta"]
            _place(farm, d, _loc(farm))
            if HW[d["model"]]["kind"] in ("rig", "asic", "cpu") and not d.get("installed"):
                _event(farm, now_min, f"Dostawa: {HW[d['model']]['name']} czeka w magazynie – brak wolnego gniazda. "
                                      "Zwolnij miejsce albo przenieś farmę i zamontuj sprzęt.", "bad")
            else:
                _event(farm, now_min, f"Dostawa z importu: {HW[d['model']]['name']}.")


def _throttle(t: float) -> float:
    return 1.0 if t <= 80.0 else max(0.3, 1.0 - (t - 80.0) * 0.04)


def _wear(t: float, mode: str) -> float:
    heat = 1.0 + ((t - 65.0) / 10.0) ** 2 if t > 65.0 else 1.0
    return 0.004 * heat * MODE_WEAR.get(mode, 1.0)


def _poisson(mean: float) -> int:
    if mean <= 0:
        return 0
    if mean > 30:
        return max(0, int(mean + math.sqrt(mean) * _rnd.gauss(0, 1)))
    l, k, p = math.exp(-mean), 0, 1.0
    while True:
        k += 1
        p *= _rnd.random()
        if p <= l:
            return k - 1


def _farm_hour(db, account_id: int, farm: dict, hours: float, now_min: float, power_acc: int) -> dict:
    """Prąd, temperatura i zużycie jednej farmy; zwraca moc gracza na monetę."""
    loc = _loc(farm)
    units = _units(farm)
    heat = sum(u["watts"] for u in units) / 1000.0
    was = farm["tripped"]
    farm["tripped"] = heat > loc["max_kw"] + 1e-9
    if farm["tripped"] and not was:
        _event(farm, now_min, f"Wybiło bezpiecznik: {heat:.1f} kW > {loc['max_kw']} kW przyłącza.", "bad", db, account_id)
    running = [] if farm["tripped"] else [u for u in units if u["watts"] > 0]
    heat = sum(u["watts"] for u in running) / 1000.0
    bill = Decimal(str(round(heat * hours * loc["power"] + loc["rent_day"] * hours / 24.0, 2)))
    was_np = farm["no_power"]
    farm["no_power"] = bill > 0 and _usd(db, account_id) < bill
    if farm["no_power"]:
        if not was_np:
            _event(farm, now_min, f"Brak środków na prąd ({bill} USD) – koparki stoją.", "bad", db, account_id)
    elif bill > 0:
        _transfer_usd(db, account_id, power_acc, bill)
        farm["power_cost_total"] += float(bill)
    active = [] if farm["no_power"] else running
    active_heat = sum(u["watts"] for u in active) / 1000.0
    target = loc["ambient"] + 58.0 * active_heat / max(0.1, _cooling_kw(farm))
    farm["temperature"] += (target - farm["temperature"]) * min(1.0, hours * 2.0)
    thr = _throttle(farm["temperature"])
    for u in active:
        parts = [c for c in _gpus_on(farm, u["device"]["id"]) if not c.get("broken")] if HW[u["device"]["model"]]["kind"] == "rig" else [u["device"]]
        for d in parts:
            d["hours"] = d.get("hours", 0.0) + hours
            d["condition"] = max(0.0, d["condition"] - _wear(farm["temperature"], u["device"].get("mode", "std")) * hours)
            if d["condition"] < 25.0 and _rnd.random() < (25.0 - d["condition"]) * 0.0006 * hours:
                d["broken"] = True
                _event(farm, now_min, f"Awaria: {HW[d['model']]['name']} (stan {int(d['condition'])}%).", "bad", db, account_id)
    farm["hour_acc"]["cost"] = farm["hour_acc"].get("cost", 0.0) + (0.0 if farm["no_power"] else float(bill))
    hashes: dict[str, float] = {}
    for u in active:
        if not u.get("ai") and not u.get("cpu"):
            hashes[u["coin"]] = hashes.get(u["coin"], 0.0) + u["hash"] * thr
    # Serwery CPU: rdzenie, które w tej porcji czasu naprawdę liczyły (z dławieniem temperatury).
    farm["cpu_cores"] = {role: sum(u["cores"] * thr for u in active if u.get("cpu") and u["role"] == role)
                         for role in ("compute", "hosting")}
    hosting = [u for u in units if u.get("cpu") and u["role"] == "hosting"]
    farm["hosting_up"] = bool(hosting) and all(u in active for u in hosting) and thr > 0.6
    # Klaster AI z ram/serwerów, które w tej godzinie faktycznie miały prąd (laboratorium liczy na nim trening).
    # Model cieplny po stronie serwera: każda pracująca karta/ASIC grzeje się ponad temperaturę farmy.
    running_ids = set()
    for u in active:
        dev = u["device"]
        mode = dev.get("mode", "std")
        parts = [c for c in _gpus_on(farm, dev["id"]) if not c.get("broken")] if HW[dev["model"]]["kind"] == "rig" else [dev]
        for d in parts:
            running_ids.add(d["id"])
            watts = HW[d["model"]]["watts"] * MODE_WATTS.get(mode, 1.0)
            d["temp"] = round(min(105.0, farm["temperature"] + 4.0 + watts * 0.035 + (100.0 - d["condition"]) * 0.05), 1)
    for d in farm["devices"]:
        if d["id"] not in running_ids:
            d["temp"] = round(farm["temperature"], 1)
    farm["active_hash"] = hashes
    farm["active_kw"] = active_heat
    return hashes


def _cpu_cores(farm: dict, role: str) -> int:
    """Rdzenie zainstalowanych serwerów CPU w danej roli (nominalnie, bez dławienia)."""
    return sum(HW[d["model"]]["cores"] for d in farm["devices"]
               if HW[d["model"]]["kind"] == "cpu" and d.get("installed") and "eta" not in d and d.get("role", "compute") == role)


def _pay_cents(db, src: int, dst: int, cents: int, partial: bool = True) -> Decimal:
    """Przelew z kasy (gospodarstwa domowe ↔ gracz); przy braku środków – tyle, ile jest (partial)."""
    amount = (Decimal(cents) / 100).quantize(D("0.01"))
    if amount <= 0:
        return Decimal("0")
    have = get_balance(db, src, "USD")[0]
    if have < amount:
        if not partial:
            return Decimal("0")
        amount = max(Decimal("0"), have)
    if amount > 0:
        _transfer_usd(db, src, dst, amount)
    return amount


def _compute_hour(db, account_id: int, farm: dict, hours: float, now_min: float) -> float:
    """Farma obliczeń i hosting jednej farmy w tej porcji czasu. Pieniądze płacą firmy z gospodarki
    (konto gospodarstw domowych), kary wracają tam samo – suma USD na serwerze się nie zmienia."""
    has_cpu = any(HW[d["model"]]["kind"] == "cpu" for d in farm["devices"])
    if not has_cpu and not farm.get("compute"):
        return 0.0
    from . import production
    st = compute.load(farm.get("compute"))
    compute.refresh_offers(st, account_id, now_min, _cpu_cores(farm, "compute"))
    stopped = farm["tripped"] or farm["no_power"]
    cores = farm.get("cpu_cores", {})
    done, failed = compute.work(st, 0.0 if stopped else cores.get("compute", 0.0) * hours, now_min)
    hh = production.households(db)
    earned = Decimal("0")
    for job in done:
        got = _pay_cents(db, hh, account_id, job["reward_cents"])
        earned += got
        _event(farm, now_min, f"Ukończono zlecenie „{job['title']}” dla {job['client']}: +{got} USD.", "good", db, account_id)
    for job in failed:
        paid = _pay_cents(db, account_id, hh, job["penalty_cents"])
        st["penalties_cents"] += int(paid * 100)
        _event(farm, now_min, f"Minął termin zlecenia „{job['title']}” – kara {paid} USD dla {job['client']}.", "bad", db, account_id)
    cents = compute.hosting_hour(st, 0.0 if stopped else cores.get("hosting", 0.0), bool(farm.get("hosting_up")) and not stopped, hours)
    if cents:
        earned += _pay_cents(db, hh, account_id, cents)
    farm["compute"] = st
    return float(earned)


def _compute_view(farm: dict, now_min: float, account_id: int) -> dict:
    st = compute.load(farm.get("compute"))
    nominal = {r: _cpu_cores(farm, r) for r in ("compute", "hosting")}
    compute.refresh_offers(st, account_id, now_min, nominal["compute"])
    per_hour = nominal["compute"]
    offers = [dict(o, reward=o["reward_cents"] / 100, penalty=o["penalty_cents"] / 100,
                   need_hours=round(o["core_hours"] / per_hour, 1) if per_hour else None) for o in st["offers"]]
    active = [dict(j, reward=j["reward_cents"] / 100, penalty=j["penalty_cents"] / 100,
                   hours_left=round(max(0.0, j["deadline"] - now_min) / 60.0, 1),
                   pct=round(100.0 * j["progress"] / j["core_hours"], 1)) for j in st["active"]]
    h = st["hosting"]
    return dict(cores=nominal, active_cores=farm.get("cpu_cores", {}), offers=offers, active=active,
                max_active=compute.MAX_ACTIVE, done=st["done"], failed=st["failed"], earned=st["earned_cents"] / 100,
                penalties=st["penalties_cents"] / 100,
                refresh_hours=round(compute.REFRESH_HOURS - (now_min / 60.0) % compute.REFRESH_HOURS, 1),
                hosting=dict(plan_price=h["plan_cents"] / 100, market_price=compute.MARKET_PLAN_CENTS / 100,
                             plans=int(nominal["hosting"] // compute.PLAN_CORES), occupied=round(h["occupied"], 1),
                             reputation=round(h["reputation"], 1), earned=h["earned_cents"] / 100,
                             last_hour=h["last_hour_cents"] / 100, plan_cores=compute.PLAN_CORES, up=bool(farm.get("hosting_up"))))


def _supply_hours(db, now_min: float, game_minutes: float) -> None:
    """Pełne godziny gry łańcucha dostaw (giganci produkują, psują się i wracają)."""
    sup = _supply(db)
    clock = float(sup.get("clock", now_min - game_minutes))
    while now_min - clock >= 60.0:
        for text in supply.hour(sup):
            sup.setdefault("news", []).insert(0, {"t": _time_label(clock + 60.0), "text": text})
            del sup["news"][10:]
        clock += 60.0
    sup["clock"] = clock
    _save_supply(db, sup)


def step(game_minutes: float) -> None:
    """Jeden krok kopalni dla całego serwera ([game_minutes] minut gry)."""
    hours = game_minutes / 60.0
    if hours <= 0:
        return
    with transaction() as db:
        init_tables(db)
        _ensure_coin_assets(db)
        now_min = _game_minutes(db) + game_minutes
        _set_meta(db, "game_minutes", str(now_min))
        power_acc = _system_account(db, POWER_ACCOUNT)
        miners = _system_account(db, MINERS_ACCOUNT)
        nets = _networks(db)
        _supply_hours(db, now_min, game_minutes)
        # Zablokowane konta nie kopią (ich farmy stoją, nie płacą i nie dostają nagród).
        farms = {r["account_id"]: _migrate(json.loads(r["state"])) for r in db.execute(
            "SELECT f.account_id, f.state FROM mining_farms f JOIN accounts a ON a.id=f.account_id WHERE a.banned=0")}
        player_hash: dict[int, dict[str, float]] = {}
        for acc, farm in farms.items():
            if not farm["devices"]:
                continue
            _deliver(farm, now_min)
            farm["last_step"] = time.time()
            player_hash[acc] = _farm_hour(db, acc, farm, hours, now_min, power_acc)
            cpu_usd = _compute_hour(db, acc, farm, hours, now_min)
            if cpu_usd:
                farm["hour_acc"]["revenue"] = farm["hour_acc"].get("revenue", 0.0) + cpu_usd
        mined_usd: dict[int, float] = {}
        # Koparki firm graczy (zakład „Koparka VXC”) kopią w tej samej sieci co gracze i reszta świata.
        from . import production
        company_farms = production.mining_farms(db)
        for c in COINS:
            sym = c["symbol"]
            net = nets[sym]
            mine_by = {acc: h.get(sym, 0.0) for acc, h in player_hash.items() if h.get(sym, 0.0) > 0}
            players = sum(mine_by.values())
            net["player_hash"] = players
            farms_here = [(cid, acc, h) for cid, acc, h in company_farms if sym == production.COIN]
            companies = sum(h for _, _, h in farms_here)
            net["company_hash"] = companies
            to_company: dict[int, float] = {}
            total = net["npc_hash"] + players + companies
            blocks = _poisson(game_minutes / c["block_minutes"] * total / max(1e-9, net["difficulty_hash"]))
            payout: dict[int, float] = {}
            to_npc = 0.0
            pool_by = {a: h for a, h in mine_by.items() if farms[a]["pool"].get(sym, "pool") != "solo"}
            solo_by = {a: h for a, h in mine_by.items() if a not in pool_by}
            pool_share = sum(pool_by.values()) / total if total > 0 else 0.0
            for _ in range(blocks):
                net["height"] += 1
                r = net["reward"]
                who = "sieć"
                # Pula graczy: wypłata proporcjonalna do mocy co blok, 2% prowizji operatora.
                for acc, h in pool_by.items():
                    payout[acc] = payout.get(acc, 0.0) + r * h / total * 0.98
                # Firmy dostają udział proporcjonalny do mocy (własna pula, bez prowizji).
                for _, tacc, h in farms_here:
                    to_company[tacc] = to_company.get(tacc, 0.0) + r * h / total
                company_share = companies / total if total > 0 else 0.0
                rest = r * (1.0 - pool_share - company_share) + r * pool_share * 0.02
                if farms_here and who == "sieć" and _rnd.random() < company_share / max(1e-9, 1.0 - pool_share):
                    who = "firmy"
                if pool_by and _rnd.random() < pool_share:
                    who = "pula graczy"
                # Reszta nagrody: blok znalazł ktoś z sieci albo gracz kopiący solo.
                u = _rnd.random() * (net["npc_hash"] + sum(solo_by.values()))
                winner = None
                for acc, h in solo_by.items():
                    if u < h:
                        winner = acc
                        break
                    u -= h
                if winner is not None:
                    payout[winner] = payout.get(winner, 0.0) + rest
                    who = "gracz (solo)"
                else:
                    to_npc += rest
                net["log"].insert(0, {"height": net["height"], "t": _time_label(now_min), "who": who, "reward": r})
                del net["log"][25:]
                net["window_blocks"] += 1
                if net["height"] % c["halving"] == 0:
                    net["reward"] /= 2.0
            net["window_minutes"] += game_minutes
            if net["window_blocks"] >= c["retarget"]:
                ratio = min(4.0, max(0.25, net["window_blocks"] * c["block_minutes"] / max(1e-9, net["window_minutes"])))
                net["difficulty_hash"] *= ratio
                net["window_blocks"], net["window_minutes"] = 0, 0.0
            price = _price(db, sym)
            rev_unit_day = net["reward"] * (1440.0 / c["block_minutes"]) * price / total if total > 0 else 0.0
            growth = min(0.015, max(-0.02, 0.02 * (rev_unit_day / c["npc_cost"] - 1.1)))
            net["npc_hash"] = max(c["npc_start"] * 0.05, net["npc_hash"] * math.exp(growth * hours / 24.0))
            for acc, amt in payout.items():
                got = _mint(db, acc, sym, amt)
                if got > 0:
                    f = farms[acc]
                    f.setdefault("last_mined", {})[sym] = f.get("last_mined", {}).get(sym, 0.0) + got
                    f["mined_total"][sym] = f["mined_total"].get(sym, 0.0) + got
                    mined_usd[acc] = mined_usd.get(acc, 0.0) + got * price
                    net["minted"] += got
            if to_npc > 0:
                net["minted"] += _mint(db, miners, sym, to_npc)
            for tacc, amt in to_company.items():
                net["minted"] += _mint(db, tacc, sym, amt)
        # Laboratoria AI: postęp treningów na klastrach z tej godziny i sprzedaż dostępu do modeli.
        from . import ai_lab
        ai_lab.step(db, farms, hours, now_min, _time_label(now_min))     # ma własne rozliczenie (przychód, prąd, czynsz)
        # Studia gier i animacji: praca zespołów, pensje, sprzedaż i merch.
        from . import studios
        studios.step(db, hours, now_min, _time_label(now_min))
        # Godzinowe podsumowania farm
        for acc, farm in farms.items():
            if acc not in player_hash and not farm["devices"]:
                continue
            usd = mined_usd.get(acc, 0.0)
            farm["mined_usd_total"] += usd
            farm["hour_acc"]["mined"] = farm["hour_acc"].get("mined", 0.0) + usd
            farm["hour_acc"]["revenue"] = farm["hour_acc"].get("revenue", 0.0) + usd
            farm["hour_minutes"] += game_minutes
            if farm["hour_minutes"] >= 60.0:
                farm["last_hour_mined"] = farm.get("last_mined", {})
                farm["last_mined"] = {}
                farm["history"].append({"t": _time_label(now_min), "revenue": farm["hour_acc"].get("revenue", 0.0),
                                        "cost": farm["hour_acc"].get("cost", 0.0), "temp": farm["temperature"]})
                del farm["history"][:-48]
                farm["hour_acc"] = {"revenue": 0.0, "cost": 0.0}
                farm["hour_minutes"] = 0.0
            _save_farm(db, acc, farm)
        _save_networks(db, nets)
    _miners_sell()


def _miners_sell() -> None:
    """Górnicy sieci sprzedają ok. 25% świeżych monet (prąd trzeba opłacić) – realna podaż na giełdzie."""
    with connect() as db:
        row = db.execute("SELECT id FROM accounts WHERE username=?", (MINERS_ACCOUNT,)).fetchone()
        if row is None:
            return
        miners = row["id"]
        holdings = {c["symbol"]: get_balance(db, miners, c["symbol"])[0] for c in COINS}
    for sym, qty in holdings.items():
        sell = (qty * D("0.25")).quantize(D("0.0001"), rounding=ROUND_DOWN)
        if sell <= 0:
            continue
        try:
            place_order(miners, OrderIn(symbol=sym, side="sell", order_type="market", quantity=str(sell)))
        except Exception:
            pass


# ---------------------------------------------------------------- widok i akcje gracza

def active_miners(db) -> int:
    """Gracze, których sprzęt faktycznie kopał w ostatnim kroku (nie samo posiadanie rekordu farmy)."""
    n = 0
    for r in db.execute("SELECT f.state FROM mining_farms f JOIN accounts a ON a.id=f.account_id WHERE a.banned=0 AND a.deleted=0"):
        st = json.loads(r["state"])
        fresh = not st.get("last_step") or time.time() - float(st["last_step"]) <= 90.0
        if fresh and any(v > 0 for v in st.get("active_hash", {}).values()) and not st.get("tripped") and not st.get("no_power"):
            n += 1
    return n


def buy_units(db, account_id: int, farm: dict, hw: dict, qty: int, imported: bool, now_min: float,
              extra: dict | None = None, target: int = 0) -> list[dict]:
    """Zakup z hurtowni (albo import): płatność, magazyn, ustawienie sprzętu. Wspólne dla kopalni i serwerowni AI."""
    loc = _loc(farm)
    shop = _system_account(db, SHOP_ACCOUNT)
    used = sum(1 for d in farm["devices"] if d.get("installed"))
    sst = _shop_state(db, now_min)
    stock = int(sst["stock"][hw["id"]])
    if not imported and stock < qty:
        hrs = max(0.0, sst["next_delivery"] - now_min) / 60.0
        raise MiningError(f"W hurtowni zostało {stock} szt. Dostawa za {hrs:.0f} h gry – albo zamów import "
                          f"(+{int((IMPORT_PREMIUM - 1) * 100)}%, {IMPORT_ETA_MINUTES // 60} h).")
    bought = []
    for _ in range(qty):
        if not imported:
            # Cena rośnie z każdą sztuką zabraną z magazynu – hurtowe wykupienie nie jest za darmo.
            unit_price = _shop_price(db, hw, stock)
            stock -= 1
        else:
            unit_price = _shop_price(db, hw, stock) * IMPORT_PREMIUM
        # Sprzęt w drodze też zajmie gniazdo po dostawie – liczymy go od razu, żeby import nie przyjechał „donikąd”.
        in_transit = sum(1 for x in farm["devices"] if "eta" in x and HW[x["model"]]["kind"] in ("rig", "asic", "cpu"))
        if hw["kind"] in ("rig", "asic", "cpu") and used + (in_transit if imported else 0) >= loc["slots"]:
            raise MiningError(f"{loc['name']}: brak wolnych miejsc ({loc['slots']}). Kup większą lokalizację.")
        _transfer_usd(db, account_id, shop, Decimal(str(round(unit_price, 2))))
        farm["seq"] += 1
        d = dict(id=farm["seq"], model=hw["id"], rig=0, installed=False, condition=100.0, mode="std", coin="", broken=False, hours=0.0)
        d.update(extra or {})
        if target:
            d["target"] = target
        if imported:
            d["eta"] = now_min + IMPORT_ETA_MINUTES
        elif hw["kind"] in ("rig", "asic", "cpu"):
            used += _place(farm, d, loc)
        else:
            _place(farm, d, loc)
        farm["devices"].append(d)
        bought.append(d)
    sst["stock"][hw["id"]] = stock
    _save_shop(db, sst)
    _event(farm, now_min, f"{'Zamówiono import' if imported else 'Kupiono'}: {hw['name']}{' ×' + str(qty) if qty > 1 else ''}"
                          f"{' – dostawa za ' + str(IMPORT_ETA_MINUTES // 60) + ' h gry' if imported else ''}.")
    return bought


def _resale(d: dict) -> float:
    value = float(d.get("chassis_value", HW[d["model"]]["price"])) + cfg_value(d.get("cfg"), d.get("unpaid_parts"))
    return round(value * 0.5 * (0.2 if d.get("broken") else d["condition"] / 100.0), 2)


def _repair(d: dict) -> float:
    return round(HW[d["model"]]["price"] * (0.35 if d.get("broken") else 0.06), 2)


def view(account_id: int) -> dict:
    with transaction() as db:
        init_tables(db)
        _ensure_coin_assets(db)
        farm = _farm(db, account_id)
        nets = _networks(db)
        now_min = _game_minutes(db)
        return _view(db, account_id, farm, nets, now_min)


def _view(db, account_id: int, farm: dict, nets: dict, now_min: float) -> dict:
    loc = _loc(farm)
    units = _units(farm)
    thr = _throttle(farm["temperature"])
    stopped = farm["tripped"] or farm["no_power"]
    # Moc zainstalowana (co sprzęt potrafi) vs aktywna (co serwer faktycznie policzył w ostatnim kroku).
    installed_hash: dict[str, float] = {}
    for u in units:
        installed_hash[u["coin"]] = installed_hash.get(u["coin"], 0.0) + u["hash"]
    my_hash: dict[str, float] = {} if stopped else dict(farm.get("active_hash", {}))
    power_kw = 0.0 if stopped else float(farm.get("active_kw", 0.0))
    coins = []
    hour_revenue = 0.0
    for c in COINS:
        net = nets[c["symbol"]]
        price = _price(db, c["symbol"])
        total = net["npc_hash"] + net.get("player_hash", 0.0) + net.get("company_hash", 0.0)
        per_unit_day = net["reward"] * (1440.0 / c["block_minutes"]) * price / total if total > 0 else 0.0
        mine = my_hash.get(c["symbol"], 0.0)
        if total > 0:
            hour_revenue += net["reward"] * (60.0 / c["block_minutes"]) * price * mine / total * (
                1.0 if farm["pool"].get(c["symbol"]) == "solo" else 0.98)
        coins.append(dict(symbol=c["symbol"], name=c["name"], algo=c["algo"], unit=c["unit"], price=price,
                          block_minutes=c["block_minutes"], reward=net["reward"], height=net["height"],
                          next_halving=c["halving"] - net["height"] % c["halving"], network_hash=total,
                          npc_hash=net["npc_hash"], player_hash=mine, installed_hash=installed_hash.get(c["symbol"], 0.0),
                          last_hour_mined=farm.get("last_hour_mined", {}).get(c["symbol"], 0.0),
                          company_hash=net.get("company_hash", 0.0),
                          others_hash=max(0.0, net.get("player_hash", 0.0) - mine),
                          difficulty_hash=net["difficulty_hash"], usd_per_unit_day=per_unit_day,
                          mode=farm["pool"].get(c["symbol"], "pool"), mined_total=farm["mined_total"].get(c["symbol"], 0.0),
                          blocks=net["log"]))
    devices = []
    by_id = {u["device"]["id"]: u for u in units}
    dc_ids = server_ids(farm)
    for d in farm["devices"]:
        if in_datacenter(farm, d, dc_ids):
            continue        # serwery AI i ich karty pokazuje serwerownia
        hw = HW[d["model"]]
        unit = by_id.get(d["id"])
        rig_unit = by_id.get(d.get("rig")) if hw["kind"] == "gpu" and d.get("rig") else None
        rated = (hw["hash"].get(rig_unit["algo"], 0.0) * _cond_mult(d["condition"]) * MODE_HASH[rig_unit["device"].get("mode", "std")]
                 if rig_unit and rig_unit["hash"] > 0 and not d.get("broken") else 0.0)
        gpu_hash = 0.0 if stopped else rated * thr
        status = (f"W drodze ({max(0.0, d['eta'] - now_min) / 60.0:.0f} h)" if "eta" in d else
                  "Uszkodzony" if d.get("broken") else unit["status"] if unit else
                  "W magazynie" if hw["kind"] == "gpu" and not d.get("rig") else rig_unit["status"] if rig_unit else "Nie zainstalowano")
        devices.append(dict(d, kind=hw["kind"], name=hw["name"], watts=hw["watts"], hash=hw["hash"], psu=hw.get("psu", 0.0),
                            segment=hw.get("segment", "consumer"), vram=hw.get("vram", 0), tflops=hw.get("tflops", 0.0),
                            bw=hw.get("bw", 0.0), fp8=bool(hw.get("fp8")), sxm=bool(hw.get("sxm")),
                            slots=hw.get("slots", 0), status=status, cores=hw.get("cores", 0),
                            unit_watts=unit["watts"] if unit else (hw["watts"] * MODE_WATTS[rig_unit["device"].get("mode", "std")]
                                                                   if rig_unit and (rig_unit["hash"] > 0 or rig_unit.get("ai")) else 0.0),
                            unit_hash=gpu_hash if hw["kind"] == "gpu" else (0.0 if stopped else (unit["hash"] if unit else 0.0) * thr),
                            rated_hash=rated if hw["kind"] == "gpu" else (unit["hash"] if unit else 0.0),
                            temp=d.get("temp", farm["temperature"]), temp_source="server",
                            algo=(rig_unit or unit or {}).get("algo", ""), resale=_resale(d), repair_cost=_repair(d)))
    sst = _shop_state(db, now_min)
    per_algo = {}
    for cv in coins:
        per_algo[cv["algo"]] = max(per_algo.get(cv["algo"], 0.0), cv["usd_per_unit_day"])
    coin_of_algo = {a: max((cv for cv in coins if cv["algo"] == a), key=lambda cv: cv["usd_per_unit_day"])["symbol"] for a in per_algo}
    prices = {h["id"]: _shop_price(db, h, int(sst["stock"][h["id"]])) for h in HARDWARE}
    outlooks = {h["id"]: hardware_outlook(h, per_algo, coin_of_algo, loc["power"], prices[h["id"]]) for h in HARDWARE}
    shop = []
    for h in HARDWARE:
        if h["kind"] == "server":
            continue        # serwery AI kupuje się w serwerowni (z wyborem części)
        stock = int(sst["stock"][h["id"]])
        price = prices[h["id"]]
        o = outlooks[h["id"]]
        # Ranking po czasie zwrotu (strata = na końcu): zmienia się z trudnością, kursem i ceną sprzętu.
        peers = sorted((x for x in HARDWARE if x["kind"] == h["kind"] and outlooks[x["id"]]),
                       key=lambda x: outlooks[x["id"]]["payback_days"] or float("inf"))
        rank = next((i for i, x in enumerate(peers) if x["id"] == h["id"]), 0)
        shop.append(dict(id=h["id"], kind=h["kind"], name=h["name"], watts=h["watts"], price=price, list_price=h["price"],
                         note=_outlook_note(h, o, rank, len(peers), loc["power"]), outlook=o,
                         slots=h.get("slots", 0), psu=h.get("psu", 0.0), hash=h["hash"],
                         segment=h.get("segment", "consumer"), vram=h.get("vram", 0), tflops=h.get("tflops", 0.0),
                         fabric=h.get("fabric", "risers" if h["kind"] == "rig" else ""), server_only=bool(h.get("sxm")),
                         sxm=bool(h.get("sxm")), bw=h.get("bw", 0.0), fp8=bool(h.get("fp8")),
                         vendor={"gpu": "NRVA", "asic": "SLCA", "cpu": "CRTX"}.get(h["kind"], ""), in_stock=stock > 0, stock=stock,
                         short=h["id"] in sst.get("short", []),
                         stock_max=stock_cap(h), import_price=round(price * IMPORT_PREMIUM, 2),
                         import_hours=IMPORT_ETA_MINUTES / 60.0))
    sup = _supply(db)
    shop_info = dict(next_delivery_hours=round(max(0.0, sst["next_delivery"] - now_min) / 60.0, 1),
                     restock=SHOP_RESTOCK_SHARE, chain=supply.view(sup), chain_news=sup.get("news", [])[:5],
                     litho_hours=round(supply.litho_hours_left(sup)))
    locations = [dict(id=l["id"], name=l["name"], slots=l["slots"], max_kw=l["max_kw"],
                      cooling_kw=l["cooling_kw"] * cooling_mult(int(farm["cooling"].get(l["id"], 0))), power_price=l["power"],
                      rent_day=l["rent_day"], price=l["price"], description=l["description"], owned=l["id"] in farm["owned"],
                      current=l["id"] == farm["location"], cooling_level=int(farm["cooling"].get(l["id"], 0)),
                      cooling_next_cost=0.0 if int(farm["cooling"].get(l["id"], 0)) >= 3 else cooling_cost(l, int(farm["cooling"].get(l["id"], 0))))
                 for l in LOCATIONS]
    level = int(farm["cooling"].get(loc["id"], 0))
    # Pętla serwera nie liczy kroków (awaria albo wyłączona kopalnia) – nie udajemy, że farma pracuje.
    stale = bool(farm.get("last_step")) and time.time() - float(farm["last_step"]) > 90.0
    return dict(
        stale=stale,
        game_time=_time_label(now_min), game_day=int(now_min // 1440) + 1,
        location=dict(id=loc["id"], name=loc["name"], slots=loc["slots"], used_slots=sum(1 for d in farm["devices"] if d.get("installed")),
                      max_kw=loc["max_kw"], power_kw=power_kw, cooling_kw=_cooling_kw(farm), cooling_level=level,
                      cooling_name=COOLING_NAMES[level], power_price=loc["power"], rent_day=loc["rent_day"], ambient=loc["ambient"]),
        temperature=farm["temperature"], throttle=thr, tripped=farm["tripped"], no_power=farm["no_power"],
        hour_cost=power_kw * loc["power"] + loc["rent_day"] / 24.0, hour_revenue=hour_revenue,
        mined_usd_total=farm["mined_usd_total"], power_cost_total=farm["power_cost_total"],
        cash=float(_usd(db, account_id)), coins=coins, devices=devices, shop=shop, shop_info=shop_info, locations=locations,
        compute=_compute_view(farm, now_min, account_id),
        history=farm["history"], events=farm["events"], cooling_names=COOLING_NAMES,
        installed_kw=sum(u["watts"] for u in units) / 1000.0,
        running=not stopped and bool(my_hash) and not stale,
        status=("Serwer kopalni nie odpowiada" if stale else "Wybity bezpiecznik" if farm["tripped"] else
                "Brak środków na prąd" if farm["no_power"] else ("Pracuje" if my_hash else
                                                                  "Stoi")),
        players=active_miners(db),
    )


def action(account_id: int, op: str, body: dict) -> dict:
    with transaction() as db:
        init_tables(db)
        _ensure_coin_assets(db)
        farm = _farm(db, account_id)
        now_min = _game_minutes(db)
        loc = _loc(farm)
        shop = _system_account(db, SHOP_ACCOUNT)

        def device() -> dict:
            did = int(body.get("device", 0) or 0)
            for d in farm["devices"]:
                if d["id"] == did:
                    if "eta" in d:
                        raise MiningError("Sprzęt jest jeszcze w drodze")
                    if in_datacenter(farm, d):
                        raise MiningError("Tym sprzętem zarządzasz w Serwerowni AI")
                    return d
            raise MiningError("Nie ma takiego urządzenia")

        used = sum(1 for d in farm["devices"] if d.get("installed"))
        if op == "buy":
            hw = HW.get(str(body.get("model", "")))
            if hw is None:
                raise MiningError("Nieznany sprzęt")
            if hw["kind"] == "server":
                raise MiningError("Serwery AI kupisz w Serwerowni AI – tam wybierasz procesor, pamięć, sieć i dyski")
            qty = max(1, min(20, int(body.get("qty", 1) or 1)))
            buy_units(db, account_id, farm, hw, qty, bool(body.get("import")), now_min)
        elif op == "install":
            d = device()
            if HW[d["model"]]["kind"] in ("rig", "asic", "cpu"):
                # Rama lub ASIC z magazynu (np. dostarczony, gdy nie było miejsca) – do wolnego gniazda.
                if d.get("installed"):
                    raise MiningError("Ten sprzęt już pracuje")
                if not _place(farm, d, loc):
                    raise MiningError(f"{loc['name']}: brak wolnych miejsc ({loc['slots']}).")
                _save_farm(db, account_id, farm)
                return _view(db, account_id, farm, _networks(db), now_min)
            rig = next((r for r in farm["devices"] if r["id"] == int(body.get("rig", 0) or 0) and HW[r["model"]]["kind"] == "rig"), None)
            if rig is None:
                raise MiningError("Wybierz ramę")
            if len(_gpus_on(farm, rig["id"])) >= HW[rig["model"]]["slots"]:
                raise MiningError("Rama jest pełna")
            if not fits(HW[d["model"]], HW[rig["model"]]):
                raise MiningError(fit_error(HW[d["model"]], HW[rig["model"]]))
            d["rig"] = rig["id"]
        elif op == "uninstall":
            device()["rig"] = 0
        elif op == "mode":
            mode = str(body.get("mode", ""))
            if mode not in MODE_HASH:
                raise MiningError("Nieznany tryb")
            device()["mode"] = mode
        elif op == "coin":
            d = device()
            coin = COIN.get(str(body.get("coin", "")))
            if coin is None:
                raise MiningError("Nieznana moneta")
            kind = HW[d["model"]]["kind"]
            if kind == "cpu":
                raise MiningError("Serwer CPU nie kopie – ustaw mu rolę: obliczenia albo hosting")
            if kind == "asic" and coin["algo"] != "SHA-256":
                raise MiningError("ASIC kopie tylko SHA-256")
            if kind == "rig" and coin["algo"] == "SHA-256":
                raise MiningError("Karty graficzne nie kopią opłacalnie SHA-256 – do Bitcoina potrzebny jest ASIC")
            d["coin"] = coin["symbol"]
        elif op == "repair":
            d = device()
            _transfer_usd(db, account_id, shop, Decimal(str(_repair(d))))
            if d.get("broken"):
                d["broken"] = False
                d["condition"] = max(d["condition"], 85.0)
            else:
                d["condition"] = min(100.0, d["condition"] + 15.0)
        elif op == "sell":
            d = device()
            if HW[d["model"]]["kind"] == "rig":
                for c in _gpus_on(farm, d["id"]):
                    c["rig"] = 0
            value = Decimal(str(_resale(d)))
            if _usd(db, shop) < value:
                raise MiningError("Rynek wtórny nie ma teraz kupców")
            _transfer_usd(db, shop, account_id, value)
            farm["devices"].remove(d)
            if not d.get("broken") and d["condition"] >= 60.0:
                # Sprawny sprzęt wraca do hurtowni jako odnowiony i zwiększa podaż.
                sst = _shop_state(db, now_min)
                sst["stock"][d["model"]] = min(stock_cap(HW[d["model"]]), int(sst["stock"][d["model"]]) + 1)
                _save_shop(db, sst)
        elif op == "pool":
            coin = COIN.get(str(body.get("coin", "")))
            mode = str(body.get("mode", ""))
            if coin is None or mode not in ("pool", "solo"):
                raise MiningError("Tryb: pool albo solo")
            farm["pool"][coin["symbol"]] = mode
        elif op == "location":
            target = LOC.get(str(body.get("location", "")))
            if target is None:
                raise MiningError("Nieznana lokalizacja")
            if target["id"] not in farm["owned"]:
                _transfer_usd(db, account_id, _system_account(db, POWER_ACCOUNT), Decimal(str(target["price"])))
                farm["owned"].append(target["id"])
            if used > target["slots"]:
                raise MiningError(f"{target['name']} ma tylko {target['slots']} miejsc")
            farm["location"] = target["id"]
            _event(farm, now_min, f"Przeprowadzka: {target['name']}. Prąd {target['power']} USD/kWh.")
        elif op == "cooling":
            level = int(farm["cooling"].get(loc["id"], 0))
            if level >= 3:
                raise MiningError("Maksymalne chłodzenie")
            _transfer_usd(db, account_id, shop, Decimal(str(round(cooling_cost(loc, level), 2))))
            farm["cooling"][loc["id"]] = level + 1
            _event(farm, now_min, f"{loc['name']}: {COOLING_NAMES[level + 1]}.")
        elif op == "reset_breaker":
            farm["tripped"] = False
        elif op == "cpu_role":
            d = device()
            role = str(body.get("role", ""))
            if HW[d["model"]]["kind"] != "cpu" or role not in ("compute", "hosting"):
                raise MiningError("Rola dotyczy serwerów CPU: obliczenia albo hosting")
            d["role"] = role
        elif op in ("job_accept", "job_drop", "hosting_price"):
            st = compute.load(farm.get("compute"))
            compute.refresh_offers(st, account_id, now_min, _cpu_cores(farm, "compute"))
            if op == "job_accept":
                if not _cpu_cores(farm, "compute"):
                    raise MiningError("Najpierw kup serwer CPU i ustaw go na obliczenia")
                try:
                    job = compute.accept(st, int(body.get("id", -1)), now_min)
                except ValueError as e:
                    raise MiningError(str(e))
                _event(farm, now_min, f"Przyjęto zlecenie „{job['title']}” dla {job['client']} (termin {job['hours']} h gry).")
            elif op == "job_drop":
                job = next((j for j in st["active"] if j["id"] == int(body.get("id", -1))), None)
                if job is None:
                    raise MiningError("Nie ma takiego zlecenia w toku")
                from . import production
                paid = _pay_cents(db, account_id, production.households(db), job["penalty_cents"])
                st["active"].remove(job)
                st["failed"] += 1
                st["penalties_cents"] += int(paid * 100)
                _event(farm, now_min, f"Zerwano zlecenie „{job['title']}” – kara {paid} USD.", "bad")
            else:
                try:
                    cents = int(round(float(body.get("price", 0)) * 100))
                except (TypeError, ValueError):
                    raise MiningError("Podaj cenę abonamentu")
                if not 5 <= cents <= compute.MAX_PLAN_CENTS:
                    raise MiningError(f"Cena abonamentu: od 0,05 do {compute.MAX_PLAN_CENTS / 100:.2f} USD za godzinę")
                st["hosting"]["plan_cents"] = cents
            farm["compute"] = st
        else:
            raise MiningError("Nieznana operacja kopalni")
        _save_farm(db, account_id, farm)
        return _view(db, account_id, farm, _networks(db), now_min)


async def run_loop(interval: float = 5.0) -> None:
    """Pętla serwera: co [interval] s mija interval × skala minut gry."""
    while True:
        await asyncio.sleep(interval)
        minutes = interval * time_scale() / 60.0
        try:
            # Najpierw gospodarka firm (ustala moc koparek firmowych), potem bloki w sieciach.
            from . import production
            await asyncio.to_thread(production.tick, minutes)
        except asyncio.CancelledError:
            raise
        except Exception:
            log.exception("Production tick failed")
        try:
            await asyncio.to_thread(step, minutes)
        except asyncio.CancelledError:
            raise
        except Exception:
            log.exception("Mining step failed")
