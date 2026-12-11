"""Zakładanie i prowadzenie firmy gracza w wybranym kraju: formy prawne, siedziba, lokal, opodatkowanie,
formalności, ubezpieczenie właściciela, rejestr beneficjentów, podatki i wypłaty.

Prawo każdego kraju to dane: app/data/countries.json (Polska, Niemcy, Wielka Brytania, USA, Estonia – uproszczone,
stan na 2026). Tu tylko mechanika – czyste funkcje na słowniku stanu firmy (bez bazy i bez przelewów); zwracają kwoty,
a pieniądze przenosi wywołujący (production.py na serwerze, OfflineMarket w grze offline).
Port 1:1: android/.../local/Founding.kt (dane: FoundingData.kt z tools/gen_founding_data.py),
zgodność sprawdza FoundingTest (tools/founding_expected.py → android/app/src/test/resources/founding_expected.json).

Kwoty: Decimal, 2 miejsca, ROUND_HALF_UP, zapisywane w stanie jako tekst. Czas: godziny gry.
"""
from __future__ import annotations

import json
import re
from decimal import Decimal as D, ROUND_HALF_UP
from pathlib import Path


class FoundingError(ValueError):
    pass


def money(v) -> D:
    return D(str(v)).quantize(D("0.01"), rounding=ROUND_HALF_UP)


def _dec(d: dict, key: str) -> D:
    try:
        return D(str(d.get(key, "0") or "0"))
    except Exception:
        return D("0")


DATA_TEXT = (Path(__file__).parent / "data" / "countries.json").read_text(encoding="utf-8")
DATA = json.loads(DATA_TEXT)
COUNTRIES = {c["id"]: c for c in DATA["countries"]}
PREMISES = {p["id"]: p for p in DATA["premises"]}
DEFAULT_COUNTRY = "pl"
SECTORS = ("technology", "industry", "consumer", "food", "services")
SECTOR_PL = {"technology": "technologia", "industry": "przemysł", "consumer": "handel", "food": "żywność", "services": "usługi"}
FORM_IDS = ("jdg", "sp_zoo")

TAX_PERIOD = 24            # rozliczenie co 24 h działalności („miesiąc”)
TAX_YEAR = 288             # 12 okresów
DEBT_INTEREST = D("0.01")  # za okres
LOSS_SHARE = D("0.5")      # strata pomniejsza najwyżej połowę dochodu okresu
KRS_MIN_DESCRIPTION = 40
LEASE_DEPOSIT_HOURS = 12   # kaucja / pierwsza płatność za lokal = 12 h czynszu


def country(x: dict) -> dict:
    return COUNTRIES.get(x.get("country") or DEFAULT_COUNTRY, COUNTRIES[DEFAULT_COUNTRY])


def _join_pl(items: list[str]) -> str:
    return items[0] if len(items) == 1 else ", ".join(items[:-1]) + " i " + items[-1]


def _build_seats(c: dict) -> list[dict]:
    out = []
    for s in DATA["seats"]:
        city = c["cities"].get(s["id"], "")
        out.append(dict(id=s["id"], label=f"{s['label']} ({city})" if city else s["label"], wage=s["wage"], rent=s["rent"],
                        demand=s["demand"], sectors=list(SECTORS), relief="0", note=s["note"]))
    z = c.get("zone")
    if z:
        out.append(dict(id=z["id"], label=z["label"], wage=z["wage"], rent=z["rent"], demand=z["demand"],
                        sectors=list(z["sectors"]), relief=z["relief"], note=z["note"]))
    return out


# Liczone raz na kraj (dane są stałe) – bez przebudowy słowników w każdej godzinie gry. Tylko do odczytu.
_SEATS = {c["id"]: _build_seats(c) for c in DATA["countries"]}
_TAXES = {c["id"]: {t["id"]: t for t in c["taxes"]} for c in DATA["countries"]}
_CONTRACTS = {c["id"]: {k["id"]: k for k in c["contracts"]} for c in DATA["countries"]}


def seats(c: dict) -> list[dict]:
    """Siedziby w kraju: metropolia, duże i małe miasto (z przykładowym miastem) oraz strefa, jeśli kraj ją ma."""
    return _SEATS[c["id"]]


def _seat(c: dict, sid: str) -> dict | None:
    return next((s for s in _SEATS[c["id"]] if s["id"] == sid), None)


def _taxes(c: dict) -> dict:
    return _TAXES[c["id"]]


def _contracts(c: dict) -> dict:
    return _CONTRACTS[c["id"]]


PL_FOLD = str.maketrans("ąćęłńóśźż", "acelnoszz")


def normalize_name(name: str) -> str:
    """Nazwa do porównań w rejestrze: małe litery bez polskich znaków i interpunkcji, bez końcówki „sp. z o.o.”."""
    s = re.sub(r"[^a-z0-9]", "", name.lower().translate(PL_FOLD))
    return s[:-5] if s.endswith("spzoo") and len(s) > 5 else s


def register_key(country_id: str, name: str) -> str:
    """Rejestry firm są krajowe: ta sama nazwa może istnieć w dwóch krajach."""
    return f"{country_id}:{normalize_name(name)}"


# ------------------------------------------------------------------ wniosek

def _choice(body: dict, key: str, default: str) -> str:
    v = body.get(key)
    return str(v).strip() if v not in (None, "") else default


def validate(body: dict, taken_names=()) -> dict:
    """Sprawdza wniosek o założenie firmy. Zwraca znormalizowany wniosek albo rzuca FoundingError."""
    name = str(body.get("name", "")).strip()
    description = str(body.get("description", "")).strip()
    cid = _choice(body, "country", DEFAULT_COUNTRY)
    sector = _choice(body, "sector", "services")
    form = _choice(body, "legal_form", "jdg")
    if cid not in COUNTRIES:
        raise FoundingError("Nieznany kraj rejestracji")
    c = COUNTRIES[cid]
    if not 3 <= len(name) <= 60:
        raise FoundingError("Nazwa firmy musi mieć 3–60 znaków")
    if not normalize_name(name):
        raise FoundingError("Nazwa firmy musi zawierać litery lub cyfry")
    if len(description) > 500:
        raise FoundingError("Opis może mieć maksymalnie 500 znaków")
    if sector not in SECTORS:
        raise FoundingError("Nieznana branża firmy")
    if form not in FORM_IDS:
        raise FoundingError("Wybierz działalność jednoosobową albo spółkę")
    f = c["forms"][form]
    seat = _choice(body, "seat", "miasto")
    premises = _choice(body, "premises", "biuro")
    tax = _choice(body, "tax_form", f["tax"])
    contract = _choice(body, "contract", c["contracts"][0]["id"]) if form == "sp_zoo" and c["contracts"] else ""
    s = _seat(c, seat)
    if s is None:
        raise FoundingError("Nieznana siedziba w tym kraju")
    if sector not in s["sectors"]:
        raise FoundingError(f"{s['label']}: tylko {_join_pl([SECTOR_PL[x] for x in s['sectors']])}")
    if premises not in PREMISES:
        raise FoundingError("Nieznany rodzaj lokalu")
    p = PREMISES[premises]
    if form not in p["forms"] or sector not in p["sectors"]:
        raise FoundingError(f"{p['label']} nie pasuje do tej formy lub branży: {p['note']}")
    t = _taxes(c).get(tax)
    if t is None or form not in t["forms"]:
        raise FoundingError("Ta forma opodatkowania nie jest dostępna dla tej formy prawnej w tym kraju")
    if form == "sp_zoo" and c["contracts"] and contract not in _contracts(c):
        raise FoundingError("Wybierz sposób zawarcia umowy spółki")
    raw = str(body.get("capital", "0"))
    try:
        if "_" in raw:                                    # Decimal przyjmuje „5_000”, aplikacja i Kotlin nie
            raise ValueError(raw)
        capital = D(raw)
    except Exception:
        raise FoundingError("Nieprawidłowy kapitał")
    if not capital.is_finite() or capital <= 0 or capital > D("1000000000") or capital != capital.quantize(D("0.01")):
        raise FoundingError("Kapitał startowy: od 0,01 do 1 000 000 000 USD, maks. 2 miejsca po przecinku")
    minimum = D(f["min_capital"])
    if capital < minimum:
        raise FoundingError(f"Minimalny kapitał dla tej formy działalności to {minimum} USD")
    if register_key(cid, name) in set(taken_names):
        raise FoundingError("Taka nazwa jest już w rejestrze tego kraju – wybierz inną")
    return dict(name=name, description=description, country=cid, sector=sector, legal_form=form, seat=seat,
                premises=premises, tax_form=tax, contract=contract, capital=format(capital, "f"))


def rent(c: dict, seat: str, premises: str) -> D:
    s = _seat(c, seat) or _seat(c, "miasto")
    p = PREMISES.get(premises, PREMISES["biuro"])
    return money(D(p["rent"]) * D(s["rent"]) * D(c["rent"]))


def _steps(app: dict) -> list[dict]:
    """Formalności kraju dla formy prawnej: id, nazwa, godziny, opłata, po czym, czy wymagane, czy sąd sprawdza opis."""
    c = country(app)
    k = _contracts(c).get(app.get("contract", ""))
    out = []
    for s in c["forms"][app["legal_form"]]["steps"]:
        over = (k or {}).get("steps", {}).get(s["id"], {})
        out.append(dict(id=s["id"], label=over.get("label", s["label"]), hours=int(over.get("hours", s["hours"])),
                        fee=D(over.get("fee", s["fee"])), after=list(s["after"]), required=True,
                        court_check=bool(s.get("court_check")) and bool(k and k.get("court_check"))))
    lease = rent(c, app["seat"], app["premises"]) * LEASE_DEPOSIT_HOURS
    if app["premises"] == "dom":
        out.append(dict(id="lokal", label="Siedziba w mieszkaniu (bez najmu)", hours=0, fee=D("0"), after=[], required=True,
                        court_check=False))
    else:
        out.append(dict(id="lokal", label=f"Umowa najmu: {PREMISES[app['premises']]['label']}", hours=2, fee=money(lease),
                        after=[], required=True, court_check=False))
    u = c.get("ubo")
    if u and app["legal_form"] == "sp_zoo":
        out.append(dict(id=u["id"], label=u["label"], hours=1, fee=D("0"), after=[u["after"]], required=False, court_check=False))
    return out


def _notice() -> str:
    return f"Wezwanie sądu: opisz przedmiot działalności (min. {KRS_MIN_DESCRIPTION} znaków) i złóż poprawkę"


def _timeline(steps: list[dict]) -> int:
    end: dict[str, int] = {}
    for s in steps:
        if s["required"]:
            end[s["id"]] = max([end.get(a, 0) for a in s["after"]] or [0]) + s["hours"]
    return max(end.values() or [0])


def insurance_hour(cid: str, form: str, operating_hours: int) -> D:
    """Stała godzinowa składka właściciela działalności jednoosobowej (PL ZUS, DE ubezpieczenie zdrowotne)."""
    if form != "jdg":
        return D("0")
    ins = COUNTRIES.get(cid, COUNTRIES[DEFAULT_COUNTRY])["insurance"]
    if ins["kind"] == "flat":
        return D(ins["rate"])
    if ins["kind"] == "stages":
        social = D("0")
        for limit, rate in ins["stages"]:
            social = D(rate)
            if limit is not None and operating_hours < limit:
                break
        return D(ins["health"]) + social
    return D("0")


def _pct(v: D) -> str:
    """Procent do tekstu: 0.085 → „8.5”, 0.12 → „12”, 0.153 → „15.3” (tak samo w Kotlinie)."""
    return format((v * 100).normalize(), "f")


def preview(app: dict) -> dict:
    """Podgląd przed rejestracją: opłaty, czas, stałe koszty, skutki wyborów i ostrzeżenia."""
    c = country(app)
    steps = _steps(app)
    fees = sum((s["fee"] for s in steps), D("0"))
    t = _taxes(c)[app["tax_form"]]
    ins = c["insurance"]
    jdg = app["legal_form"] == "jdg"
    warnings = []
    if any(s["court_check"] for s in steps) and len(app.get("description", "")) < KRS_MIN_DESCRIPTION:
        warnings.append(f"Opis krótszy niż {KRS_MIN_DESCRIPTION} znaków – sąd wezwie do uzupełnienia, co wydłuży rejestrację")
    u = c.get("ubo")
    if u and not jdg:
        warnings.append(f"Po rejestracji masz {u['deadline']} h gry na zgłoszenie do {u['register']}, inaczej kara {u['fine']} USD")
    if t["kind"] == "revenue":
        rate = D(t["rates"][app["sector"]]) if "rates" in t else D(t["rate"])
        warnings.append(f"{t['label']}: {_pct(rate)}% od każdego przychodu, także gdy firma jest na minusie")
    if t["kind"] == "distributed":
        warnings.append(f"Zysk zostawiony w spółce nie jest opodatkowany; przy wypłacie urząd pobiera {_pct(D(c['dividend_tax']))}%")
    if jdg and ins["kind"] in ("profit", "profit_bands") and not t.get("no_insurance"):
        warnings.append(f"{ins['label']}: {ins['note']}")
    s = _seat(c, app["seat"])
    p = PREMISES[app["premises"]]
    return dict(
        country=c["id"], country_label=c["label"],
        steps=[dict(id=x["id"], label=x["label"], hours=x["hours"], fee=str(x["fee"]), required=x["required"]) for x in steps],
        fees=str(fees), capital=str(money(app["capital"])), total=str(money(D(app["capital"]) + fees)),
        hours=_timeline(steps), rent_hour=str(rent(c, app["seat"], app["premises"])),
        insurance_label=ins["label"] if jdg else "", insurance_note=ins["note"] if jdg else "",
        insurance_hour=str(insurance_hour(c["id"], app["legal_form"], 0)),
        insurance_hour_full=str(insurance_hour(c["id"], app["legal_form"], 100000)),
        wage_mult=str(D(c["wage"]) * D(s["wage"])), demand_mult=str(D(c["demand"]) * D(s["demand"]) * D(p["demand"])),
        max_employees=p["max_employees"], tax_label=t["label"], tax_note=t["note"],
        dividend_label=c["dividend_label"] if not jdg else "wypłata bez dodatkowego podatku", warnings=warnings)


def _tax0() -> dict:
    return dict(period_hours=0, period_revenue="0", period_expense="0", year_hours=0, year_revenue="0", year_profit="0",
                year_ins_profit="0", loss_carry="0", debt="0", paid_total="0", last_tax="0", last_insurance="0",
                periods_overdue=0)


def init(app: dict) -> dict:
    """Pola stanu nowej firmy: kraj, wybory, formalności (pierwsze kroki już w toku), księga podatkowa."""
    steps = []
    for s in _steps(app):
        steps.append(dict(id=s["id"], label=s["label"], hours_left=s["hours"], fee=str(s["fee"]), after=s["after"],
                          required=s["required"], court_check=s["court_check"], status="waiting", note="", deadline=-1))
    st = dict(country=app["country"], seat=app["seat"], premises=app["premises"], tax_form=app["tax_form"],
              contract=app["contract"], formalities=steps, tax=_tax0(), rent_paid_total="0", insurance_paid_total="0",
              fines_total="0", withdrawn_total="0")
    _start_ready(st)
    return st


def fees_due(app: dict) -> D:
    """Opłaty formalności płacone przy złożeniu wniosku (z konta założyciela)."""
    return sum((s["fee"] for s in _steps(app)), D("0"))


def ensure(st: dict) -> None:
    """Firmy sprzed wyboru kraju (Polska) i sprzed nowego zakładania (domyślne wybory, bez formalności)."""
    if "country" not in st:
        st["country"] = DEFAULT_COUNTRY
    if "zus_paid_total" in st and "insurance_paid_total" not in st:
        st["insurance_paid_total"] = st.pop("zus_paid_total")
    if "formalities" in st:
        return
    big = int(st.get("employees", 1)) > 40 or bool(st.get("network", {}).get("nodes"))
    form = st.get("legal_form") if st.get("legal_form") in FORM_IDS else "sp_zoo"
    st.update(seat="miasto", premises="hala" if big else "biuro", tax_form=country(st)["forms"][form]["tax"], contract="",
              formalities=[], tax=_tax0(), rent_paid_total="0", insurance_paid_total="0", fines_total="0", withdrawn_total="0")


def _by_id(st: dict) -> dict:
    return {s["id"]: s for s in st.get("formalities", [])}


def _start_ready(st: dict) -> None:
    steps = _by_id(st)
    for s in st.get("formalities", []):
        if s["status"] == "waiting" and s["required"] and all(steps[a]["status"] == "done" for a in s["after"] if a in steps):
            s["status"] = "in_progress"
            if s["hours_left"] <= 0:
                s["status"] = "done"


def _event(st: dict, text: str) -> None:
    st.setdefault("events", []).insert(0, text)


def _court_check(st: dict, s: dict) -> bool:
    # Firmy założone przed wyborem kraju nie mają tego pola: sąd sprawdzał tylko KRS przy S24.
    return bool(s.get("court_check", s["id"] == "krs" and st.get("contract") == "s24"))


def _ubo(st: dict) -> dict | None:
    return country(st).get("ubo")


def hour(st: dict) -> D:
    """Godzina formalności (rejestracja i obowiązki po starcie). Zwraca karę do zapłaty z kasy firmy."""
    fine = D("0")
    u = _ubo(st)
    for s in st.get("formalities", []):
        if s["status"] == "in_progress":
            s["hours_left"] = max(0, int(s["hours_left"]) - 1)
            if s["hours_left"] == 0:
                short = len(st.get("description", "")) < KRS_MIN_DESCRIPTION
                if _court_check(st, s) and not s.get("amended") and short:
                    s["status"], s["note"] = "notice", _notice()
                    _event(st, _notice())
                else:
                    s["status"], s["note"] = "done", ""
                    _event(st, f"Załatwione: {s['label']}")
        elif s["status"] == "todo" and s["deadline"] >= 0:
            s["deadline"] -= 1
            if s["deadline"] < 0:
                amount = D(u["fine"]) if u else D("0")
                register = u["register"] if u else s["label"]
                s["status"], s["note"] = "late", f"Po terminie – kara {amount} USD, zgłoś jak najszybciej"
                fine += amount
                _event(st, f"Kara {amount} USD: spóźnione zgłoszenie do {register}")
    _start_ready(st)
    if st.get("stage") == "REGISTERING" and all(s["status"] == "done" for s in st.get("formalities", []) if s["required"]):
        st["stage"] = "OPERATING"
        _event(st, "Firma zarejestrowana – rozpoczyna działalność")
        _open_ubo(st)
    if fine > 0:
        st["fines_total"] = str(money(_dec(st, "fines_total") + fine))
    return fine


def _open_ubo(st: dict) -> None:
    u = _ubo(st)
    s = _by_id(st).get(u["id"]) if u else None
    if s and s["status"] == "waiting":
        s.update(status="todo", deadline=int(u["deadline"]), note=f"Zgłoś beneficjenta w ciągu {u['deadline']} h gry")


def registration_hours_left(st: dict) -> int:
    steps = [dict(id=s["id"], hours=int(s["hours_left"]) if s["status"] in ("waiting", "in_progress") else 0,
                  after=s["after"], required=s["required"]) for s in st.get("formalities", [])]
    if any(s["status"] == "notice" for s in st.get("formalities", [])):
        return -1
    return _timeline(steps)


# ------------------------------------------------------------------ działalność

def modifiers(st: dict) -> dict:
    c = country(st)
    s = _seat(c, st.get("seat", "miasto")) or _seat(c, "miasto")
    p = PREMISES.get(st.get("premises", "biuro"), PREMISES["biuro"])
    return dict(wage=D(c["wage"]) * D(s["wage"]), demand=D(c["demand"]) * D(s["demand"]) * D(p["demand"]),
                max_employees=p["max_employees"])


def fixed_hour(st: dict) -> tuple[D, D]:
    """Czynsz i stała składka właściciela za godzinę działalności."""
    c = country(st)
    return (rent(c, st.get("seat", "miasto"), st.get("premises", "biuro")),
            insurance_hour(c["id"], st.get("legal_form", "jdg"), int(st.get("operating_hours", 0))))


def _bracketed(brackets, before: D, base: D) -> D:
    """Podatek progresywny od przyrostu [before, before + base] rocznego dochodu."""
    tax, low = D("0"), D("0")
    for limit, rate in brackets:
        high = D(limit) if limit is not None else None
        a = max(before, low)
        b = before + base if high is None else min(before + base, high)
        if b > a:
            tax += (b - a) * D(rate)
        if high is not None:
            low = high
    return tax


def _period_tax(st: dict, t: dict) -> D:
    c = country(st)
    tf = _taxes(c).get(st.get("tax_form", "")) or _taxes(c)[c["forms"].get(st.get("legal_form"), c["forms"]["sp_zoo"])["tax"]]
    revenue, expense = _dec(t, "period_revenue"), _dec(t, "period_expense")
    if tf["kind"] == "revenue":
        rate = D(tf["rates"].get(st.get("sector", "services"), "0.085")) if "rates" in tf else D(tf["rate"])
        return money(revenue * rate)
    if tf["kind"] == "distributed":
        return D("0")
    if "zero_below_revenue" in tf and _dec(t, "year_revenue") <= D(tf["zero_below_revenue"]):
        return D("0")                                     # ulga dla małych firm (np. ZEA do 3 mln AED przychodu)
    profit = revenue - expense
    loss = _dec(t, "loss_carry")
    if profit <= 0:
        t["loss_carry"] = str(money(loss - profit))
        return D("0")
    deduct = min(loss, money(profit * LOSS_SHARE))
    base = profit - deduct
    t["loss_carry"] = str(money(loss - deduct))
    before = _dec(t, "year_profit")
    t["year_profit"] = str(money(before + base))
    if tf["kind"] == "progressive":
        tax = _bracketed(tf["brackets"], before, base)
    elif tf["kind"] == "small_revenue":
        tax = base * (D(tf["small_rate"]) if _dec(t, "year_revenue") <= D(tf["limit"]) else D(tf["rate"]))
    else:
        tax = base * D(tf["rate"])
    s = _seat(c, st.get("seat", "miasto"))
    if s and D(s["relief"]) > 0:
        tax *= 1 - D(s["relief"])
    return money(tax)


def _period_insurance(st: dict, t: dict) -> D:
    """Składki od zysku (UK National Insurance, USA self-employment tax, Estonia podatek socjalny)."""
    c = country(st)
    ins = c["insurance"]
    tf = _taxes(c).get(st.get("tax_form", ""), {})
    if st.get("legal_form") != "jdg" or tf.get("no_insurance") or ins["kind"] not in ("profit", "profit_bands"):
        return D("0")
    profit = _dec(t, "period_revenue") - _dec(t, "period_expense")
    if profit <= 0:
        return D("0")
    if ins["kind"] == "profit":
        return money(profit * D(ins["rate"]))
    before = _dec(t, "year_ins_profit")
    t["year_ins_profit"] = str(money(before + profit))
    return money(_bracketed(ins["brackets"], before, profit))


def tax_hour(st: dict, revenue: D, expense: D, cash: D) -> D:
    """Księga podatkowa za godzinę działalności. Co TAX_PERIOD h rozliczenie (podatek i składki od zysku);
    zaległość rośnie o odsetki. Zwraca kwotę do zapłaty teraz (najwyżej `cash`)."""
    t = st.setdefault("tax", _tax0())
    t["period_revenue"] = str(money(_dec(t, "period_revenue") + revenue))
    t["period_expense"] = str(money(_dec(t, "period_expense") + expense))
    t["year_revenue"] = str(money(_dec(t, "year_revenue") + revenue))
    t["period_hours"] = int(t.get("period_hours", 0)) + 1
    t["year_hours"] = int(t.get("year_hours", 0)) + 1
    if t["period_hours"] >= TAX_PERIOD:
        debt = _dec(t, "debt")
        if debt > 0:
            t["periods_overdue"] = int(t.get("periods_overdue", 0)) + 1
            st["reputation"] = max(0.0, float(st.get("reputation", 50.0)) - 2.0)
        insurance = _period_insurance(st, t)
        due = _period_tax(st, t)
        interest = money(debt * DEBT_INTEREST)
        t["debt"] = str(money(debt + interest + due + insurance))
        t["last_tax"], t["last_insurance"] = str(due), str(insurance)
        t.update(period_hours=0, period_revenue="0", period_expense="0")
        c = country(st)
        label = (_taxes(c).get(st.get("tax_form", "")) or {"label": "podatek"})["label"]
        _event(st, f"Rozliczenie podatku ({label}): {due} USD"
               + (f", {c['insurance']['label']}: {insurance} USD" if insurance > 0 else "")
               + (f", odsetki od zaległości {interest} USD" if interest > 0 else ""))
        if t["year_hours"] >= TAX_YEAR:
            t.update(year_hours=0, year_revenue="0", year_profit="0", year_ins_profit="0")
            _event(st, "Nowy rok podatkowy – możesz zmienić formę opodatkowania")
    debt = _dec(t, "debt")
    pay = min(debt, max(D("0"), cash)) if debt > 0 else D("0")
    if pay > 0:
        t["debt"] = str(money(debt - pay))
        t["paid_total"] = str(money(_dec(t, "paid_total") + pay))
        if _dec(t, "debt") == 0:
            t["periods_overdue"] = 0
    return pay


def withdraw_tax(st: dict, amount: D) -> D:
    """Wypłata dla właściciela: z działalności jednoosobowej bez podatku (dochód rozlicza się w podatku firmy),
    ze spółki – dywidenda albo (Estonia) podatek od wypłaconego zysku, według kraju."""
    return money(amount * D(country(st)["dividend_tax"])) if st.get("legal_form") == "sp_zoo" else D("0")


def has_tax_debt(st: dict) -> bool:
    return _dec(st.get("tax", {}), "debt") > 0


# ------------------------------------------------------------------ decyzje gracza

def act(st: dict, op: str, body: dict) -> D:
    """Decyzje po założeniu. Zwraca opłatę do pobrania z kasy firmy (przed zmianą stanu wywołujący sprawdza kasę)."""
    c = country(st)
    if op == "amend":
        text = str(body.get("description", "")).strip()
        if len(text) > 500:
            raise FoundingError("Opis może mieć maksymalnie 500 znaków")
        step = next((s for s in st.get("formalities", []) if s["status"] == "notice"), None)
        if step is None:
            raise FoundingError("Nie ma wezwania do uzupełnienia")
        if len(text) < KRS_MIN_DESCRIPTION:
            raise FoundingError(f"Opis działalności musi mieć co najmniej {KRS_MIN_DESCRIPTION} znaków")
        st["description"] = text
        step.update(status="in_progress", hours_left=2, note="Poprawka złożona – sąd ponownie rozpatruje wniosek", amended=True)
        return D("0")
    if op == "submit":
        sid = str(body.get("step", ""))
        s = _by_id(st).get(sid)
        if not s or s["status"] not in ("todo", "late"):
            raise FoundingError("Tego zgłoszenia nie trzeba teraz składać")
        s.update(status="in_progress", hours_left=1, note="Zgłoszenie złożone", deadline=-1)
        return D("0")
    if op == "premises":
        if st.get("stage") not in ("OPERATING", "IPO_REVIEW", "PUBLIC"):
            raise FoundingError("Lokal zmienisz po zakończeniu rejestracji")
        new = str(body.get("premises", ""))
        p = PREMISES.get(new)
        if not p:
            raise FoundingError("Nieznany rodzaj lokalu")
        if new == st.get("premises"):
            raise FoundingError("Firma już działa w tym lokalu")
        if st.get("legal_form") not in p["forms"] or st.get("sector") not in p["sectors"]:
            raise FoundingError(f"{p['label']} nie pasuje do tej firmy: {p['note']}")
        if int(st.get("employees", 1)) > p["max_employees"]:
            raise FoundingError(f"{p['label']} mieści {p['max_employees']} osób – najpierw zmniejsz zatrudnienie")
        st["premises"] = new
        fee = money(rent(c, st.get("seat", "miasto"), new) * LEASE_DEPOSIT_HOURS)
        _event(st, f"Przeprowadzka: {p['label']} (kaucja i przeprowadzka {fee} USD)")
        return fee
    if op == "tax_form":
        new = str(body.get("tax_form", ""))
        f = _taxes(c).get(new)
        if not f or st.get("legal_form") not in f["forms"]:
            raise FoundingError("Ta forma opodatkowania nie jest dostępna dla tej formy prawnej w tym kraju")
        if new == st.get("tax_form"):
            raise FoundingError("Firma już rozlicza się w tej formie")
        year_hours = int(st.get("tax", {}).get("year_hours", 0))
        if year_hours >= TAX_PERIOD:
            raise FoundingError(f"Formę opodatkowania zmienisz na początku roku podatkowego (za {TAX_YEAR - year_hours} h gry)")
        st["tax_form"] = new
        _event(st, f"Nowa forma opodatkowania: {f['label']}")
        return D("0")
    raise FoundingError("Nieznana operacja")


def conversion_capital(st: dict) -> tuple[D, str]:
    """Kapitał zakładowy spółki w kraju firmy – tyle musi zostać w kasie po przekształceniu (np. GmbH 10 000 USD)."""
    f = country(st)["forms"]["sp_zoo"]
    return D(f["min_capital"]), f["label"]


def on_converted(st: dict) -> None:
    """Po przekształceniu w spółkę: podatek spółki, bez składek właściciela, obowiązek zgłoszenia beneficjenta (jeśli kraj go ma)."""
    c = country(st)
    st["tax_form"] = c["forms"]["sp_zoo"]["tax"]
    u = c.get("ubo")
    steps = st.setdefault("formalities", [])
    if u and not any(s["id"] == u["id"] for s in steps):
        steps.append(dict(id=u["id"], label=u["label"], hours_left=1, fee="0", after=[], required=False, court_check=False,
                          status="todo", note=f"Zgłoś beneficjenta w ciągu {u['deadline']} h gry", deadline=int(u["deadline"])))


def view(st: dict) -> dict:
    """Dane dla aplikacji: kraj, wybory, formalności, podatki, stałe koszty."""
    c = country(st)
    rent_h, ins_h = fixed_hour(st)
    t = st.get("tax", _tax0())
    m = modifiers(st)
    year_hours = int(t.get("year_hours", 0))
    jdg = st.get("legal_form") == "jdg"
    s = _seat(c, st.get("seat", "miasto")) or _seat(c, "miasto")
    return dict(
        country=c["id"], country_label=c["label"], country_flag=c["flag"],
        seat_label=s["label"], premises_label=PREMISES.get(st.get("premises"), PREMISES["biuro"])["label"],
        tax_label=(_taxes(c).get(st.get("tax_form", "")) or {"label": ""})["label"],
        contract_label=_contracts(c)[st["contract"]]["label"] if st.get("contract") in _contracts(c) else "",
        rent_hour=str(rent_h), insurance_label=c["insurance"]["label"] if jdg else "", insurance_hour=str(ins_h),
        fixed_hour=str(rent_h + ins_h),
        wage_mult=str(m["wage"]), demand_mult=str(m["demand"]), max_employees=m["max_employees"],
        tax_debt=str(_dec(t, "debt")), tax_paid_total=str(_dec(t, "paid_total")), tax_last=str(_dec(t, "last_tax")),
        tax_last_insurance=str(_dec(t, "last_insurance")),
        tax_loss_carry=str(_dec(t, "loss_carry")), tax_next_in=TAX_PERIOD - int(t.get("period_hours", 0)),
        tax_period_profit=str(money(_dec(t, "period_revenue") - _dec(t, "period_expense"))),
        tax_year_left=TAX_YEAR - year_hours, tax_change_open=year_hours < TAX_PERIOD,
        tax_periods_overdue=int(t.get("periods_overdue", 0)),
        withdraw_tax_rate=c["dividend_tax"] if not jdg else "0",
        registration_eta=registration_hours_left(st) if st.get("stage") == "REGISTERING" else 0,
        obligations=[dict(id=s["id"], label=s["label"], status=s["status"], hours_left=int(s["hours_left"]),
                          fee=s["fee"], note=s["note"], deadline=s["deadline"], required=s["required"])
                     for s in st.get("formalities", [])],
    )


def options() -> dict:
    """Katalog wyborów do kreatora: kraje (z ich formami, siedzibami, podatkami, umowami) i rodzaje lokali."""
    out = []
    for c in DATA["countries"]:
        u = c.get("ubo")
        out.append(dict(
            id=c["id"], label=c["label"], flag=c["flag"], region=c["region"], note=c["note"], wage=c["wage"], rent=c["rent"],
            demand=c["demand"],
            forms=[dict(id=k, label=f["label"], min_capital=f["min_capital"], note=f["note"], tax=f["tax"])
                   for k, f in c["forms"].items()],
            seats=[dict(s, sectors=list(s["sectors"])) for s in seats(c)],
            tax_forms=[dict(id=t["id"], label=t["label"], note=t["note"], forms=list(t["forms"])) for t in c["taxes"]],
            contracts=[dict(id=k["id"], label=k["label"], note=k["note"],
                            fee=str(sum((D(v["fee"]) for v in k["steps"].values()), D("0"))),
                            hours=sum(int(v["hours"]) for v in k["steps"].values())) for k in c["contracts"]],
            insurance=dict(label=c["insurance"]["label"], note=c["insurance"]["note"]),
            ubo=dict(register=u["register"], deadline=u["deadline"], fine=u["fine"]) if u else None,
            dividend_tax=c["dividend_tax"], dividend_label=c["dividend_label"]))
    return dict(countries=out, premises=DATA["premises"])


def compare(body: dict) -> list[dict]:
    """Ten sam biznes w każdym kraju: opłaty, czas rejestracji, koszty stałe roku i podatek od przykładowego roku.

    Z wniosku brane są branża, forma, lokal i siedziba (gdy kraj jej nie ma – duże miasto); forma opodatkowania
    i umowa są domyślne dla kraju, kapitał co najmniej minimalny. Przykładowy rok: sample_revenue / sample_expense."""
    try:
        raw = [str(body.get("sample_revenue", "30000")), str(body.get("sample_expense", "20000"))]
        if any("_" in r for r in raw):                   # jak przy kapitale: bez „1_000” (Kotlin też odrzuca)
            raise ValueError(raw)
        revenue, expense = D(raw[0]), D(raw[1])
    except Exception:
        raise FoundingError("Nieprawidłowy przykładowy przychód lub koszt")
    for v in (revenue, expense):
        if not v.is_finite() or v < 0 or v > D("1000000000"):
            raise FoundingError("Przykładowy przychód i koszt: od 0 do 1 000 000 000 USD")
    revenue, expense = money(revenue), money(expense)
    out = []
    for c in DATA["countries"]:
        form = _choice(body, "legal_form", "jdg")
        b = dict(name="Porównanie", description=str(body.get("description", "")), country=c["id"],
                 sector=_choice(body, "sector", "services"), legal_form=form, premises=_choice(body, "premises", "biuro"),
                 seat=_choice(body, "seat", "miasto"))
        if form in FORM_IDS:
            if _seat(c, b["seat"]) is None:
                b["seat"] = "miasto"
            b["capital"] = c["forms"][form]["min_capital"]
        row = dict(country=c["id"], country_label=c["label"], flag=c["flag"], region=c["region"])
        try:
            app = validate(b)
        except FoundingError as e:
            out.append(dict(row, error=str(e)))
            continue
        pv = preview(app)
        st = dict(country=c["id"], sector=app["sector"], legal_form=form, seat=app["seat"], tax_form=app["tax_form"])
        t = dict(_tax0(), period_revenue=str(revenue), period_expense=str(expense), year_revenue=str(revenue))
        insurance = _period_insurance(st, t)
        tax = _period_tax(st, t)
        fixed = money((D(pv["rent_hour"]) + D(pv["insurance_hour"])) * TAX_YEAR)
        u = c.get("ubo")
        out.append(dict(row, legal_label=c["forms"][form]["label"], min_capital=c["forms"][form]["min_capital"],
                        fees=pv["fees"], hours=pv["hours"], rent_hour=pv["rent_hour"], insurance_hour=pv["insurance_hour"],
                        insurance_label=pv["insurance_label"], wage_mult=pv["wage_mult"], demand_mult=pv["demand_mult"],
                        tax_label=pv["tax_label"], sample_tax=str(tax), sample_insurance=str(insurance), fixed_year=str(fixed),
                        first_year=str(money(D(pv["fees"]) + fixed + tax + insurance)),
                        withdraw_tax=c["dividend_tax"] if form == "sp_zoo" else "0", dividend_label=pv["dividend_label"],
                        ubo=u["register"] if u and form == "sp_zoo" else ""))
    return out
