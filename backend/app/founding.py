"""Zakładanie i prowadzenie firmy gracza: siedziba, lokal, forma opodatkowania, formalności, ZUS, podatki, wypłaty.

Czyste funkcje na słowniku stanu firmy (bez bazy i bez przelewów). Zwracają kwoty do zapłaty; pieniądze przenosi
wywołujący (production.py na serwerze, OfflineMarket w grze offline). Port 1:1: android/.../local/Founding.kt,
zgodność sprawdza test (tools/founding_expected.py → android/app/src/test/resources/founding_expected.json).

Kwoty: Decimal, 2 miejsca, ROUND_HALF_UP, zapisywane w stanie jako tekst. Czas: godziny gry.
Błędy decyzji gracza: FoundingError z komunikatem dla gracza.
"""
from __future__ import annotations

import re
from decimal import Decimal as D, ROUND_HALF_UP


class FoundingError(ValueError):
    pass


def money(v) -> D:
    return D(str(v)).quantize(D("0.01"), rounding=ROUND_HALF_UP)


def _dec(d: dict, key: str) -> D:
    try:
        return D(str(d.get(key, "0") or "0"))
    except Exception:
        return D("0")


SECTORS = ("technology", "industry", "consumer", "food", "services")

FORMS = {
    "jdg": dict(label="Jednoosobowa działalność (JDG)", min_capital=D("1500"),
                note="Szybki start, bez kapitału zakładowego w KRS. Właściciel płaci ZUS. Bez IPO – najpierw przekształcenie."),
    "sp_zoo": dict(label="Spółka z o.o.", min_capital=D("5000"),
                   note="Rejestracja w KRS, bez ZUS właściciela, CIT. Wypłata zysku to dywidenda z podatkiem 19%. Droga do IPO."),
}

# Siedziba: płace, czynsz, popyt (klienci w okolicy).
SEATS = {
    "metropolia": dict(label="Metropolia", wage=D("1.25"), rent=D("1.6"), demand=D("1.2"), sectors=SECTORS,
                       note="Najwięcej klientów, ale najdroższe płace i lokale."),
    "miasto": dict(label="Miasto wojewódzkie", wage=D("1"), rent=D("1"), demand=D("1"), sectors=SECTORS,
                   note="Wariant zrównoważony."),
    "male_miasto": dict(label="Małe miasto", wage=D("0.85"), rent=D("0.6"), demand=D("0.85"), sectors=SECTORS,
                        note="Tanio, ale mniej klientów."),
    "sse": dict(label="Specjalna strefa ekonomiczna", wage=D("0.95"), rent=D("0.8"), demand=D("0.9"),
                sectors=("industry", "technology"),
                note="Tylko przemysł i technologia. Ulga 50% w podatku dochodowym (nie dotyczy ryczałtu)."),
}

# Lokal: czynsz za godzinę (przed mnożnikiem siedziby), limit pracowników, wpływ na popyt.
PREMISES = {
    "dom": dict(label="Mieszkanie (home office)", rent=D("0"), max_employees=3, demand=D("0.9"),
                forms=("jdg",), sectors=("services", "technology"),
                note="Bez czynszu. Tylko JDG w usługach i technologii, do 3 osób."),
    "coworking": dict(label="Coworking", rent=D("0.8"), max_employees=8, demand=D("1"),
                      forms=("jdg", "sp_zoo"), sectors=("services", "technology", "consumer"),
                      note="Tanie biurko na start, do 8 osób."),
    "biuro": dict(label="Biuro", rent=D("2"), max_employees=40, demand=D("1"),
                  forms=("jdg", "sp_zoo"), sectors=SECTORS, note="Do 40 osób."),
    "lokal": dict(label="Lokal z witryną", rent=D("3"), max_employees=25, demand=D("1.15"),
                  forms=("jdg", "sp_zoo"), sectors=("consumer", "food", "services"),
                  note="Klienci z ulicy: +15% popytu. Do 25 osób."),
    "hala": dict(label="Hala produkcyjna", rent=D("5"), max_employees=200, demand=D("1"),
                 forms=("jdg", "sp_zoo"), sectors=("industry", "food", "technology", "consumer"),
                 note="Duże zakłady, do 200 osób."),
}

TAX_FORMS = {
    "skala": dict(label="Skala podatkowa", forms=("jdg",),
                  note="12% dochodu, powyżej 12 000 USD dochodu w roku 32%. Straty odliczasz."),
    "liniowy": dict(label="Podatek liniowy", forms=("jdg",),
                    note="19% dochodu bez progów. Straty odliczasz."),
    "ryczalt": dict(label="Ryczałt od przychodu", forms=("jdg",),
                    note="Procent od przychodu bez odliczania kosztów: technologia 12%, usługi 8,5%, przemysł 5,5%, handel i żywność 3%."),
    "cit": dict(label="CIT", forms=("sp_zoo",),
                note="9% dochodu, gdy przychód w roku do 100 000 USD, potem 19%. Straty odliczasz."),
}
RYCZALT = {"technology": D("0.12"), "services": D("0.085"), "industry": D("0.055"), "consumer": D("0.03"), "food": D("0.03")}

CONTRACTS = {
    "s24": dict(label="Umowa przez S24 (wzorzec online)", fee=D("50"), hours=1, krs_fee=D("250"), krs_hours=4,
                note="Tanio i szybko, ale sąd sam sprawdza wniosek – za krótki opis działalności to wezwanie do uzupełnienia."),
    "notariusz": dict(label="Umowa u notariusza", fee=D("600"), hours=3, krs_fee=D("350"), krs_hours=8,
                      note="Drożej i dłużej, ale notariusz przygotowuje dokumenty – bez wezwań z sądu."),
}

TAX_PERIOD = 24            # rozliczenie co 24 h działalności („miesiąc”)
TAX_YEAR = 288             # 12 okresów
SKALA_THRESHOLD = D("12000")
CIT_SMALL_LIMIT = D("100000")
DEBT_INTEREST = D("0.01")  # za okres
LOSS_SHARE = D("0.5")      # strata pomniejsza najwyżej połowę dochodu okresu
SSE_RELIEF = D("0.5")
ZUS_HEALTH = D("0.35")
ZUS_START_HOURS, ZUS_PREF_HOURS = 144, 720
ZUS_PREF, ZUS_FULL = D("0.55"), D("1.40")
CRBR_DEADLINE, CRBR_FINE = 48, D("500")
KRS_MIN_DESCRIPTION = 40
DIVIDEND_TAX = D("0.19")
LEASE_DEPOSIT_HOURS = 12   # kaucja / pierwsza płatność za lokal = 12 h czynszu


PL_FOLD = str.maketrans("ąćęłńóśźż", "acelnoszz")


def normalize_name(name: str) -> str:
    """Nazwa do porównań w rejestrze: małe litery bez polskich znaków i interpunkcji, bez końcówki „sp. z o.o.”."""
    s = re.sub(r"[^a-z0-9]", "", name.lower().translate(PL_FOLD))
    return s[:-5] if s.endswith("spzoo") and len(s) > 5 else s


# ------------------------------------------------------------------ wniosek

def _choice(body: dict, key: str, default: str) -> str:
    v = body.get(key)
    return str(v).strip() if v not in (None, "") else default


def validate(body: dict, taken_names=()) -> dict:
    """Sprawdza wniosek o założenie firmy. Zwraca znormalizowany wniosek albo rzuca FoundingError."""
    name = str(body.get("name", "")).strip()
    description = str(body.get("description", "")).strip()
    sector = _choice(body, "sector", "services")
    form = _choice(body, "legal_form", "jdg")
    if not 3 <= len(name) <= 60:
        raise FoundingError("Nazwa firmy musi mieć 3–60 znaków")
    if not normalize_name(name):
        raise FoundingError("Nazwa firmy musi zawierać litery lub cyfry")
    if len(description) > 500:
        raise FoundingError("Opis może mieć maksymalnie 500 znaków")
    if sector not in SECTORS:
        raise FoundingError("Nieznana branża firmy")
    if form not in FORMS:
        raise FoundingError("Wybierz JDG albo spółkę z o.o.")
    seat = _choice(body, "seat", "miasto")
    premises = _choice(body, "premises", "biuro")
    tax = _choice(body, "tax_form", "liniowy" if form == "jdg" else "cit")
    contract = _choice(body, "contract", "s24") if form == "sp_zoo" else ""
    if seat not in SEATS:
        raise FoundingError("Nieznana siedziba")
    if sector not in SEATS[seat]["sectors"]:
        raise FoundingError(f"{SEATS[seat]['label']}: tylko przemysł i technologia")
    if premises not in PREMISES:
        raise FoundingError("Nieznany rodzaj lokalu")
    p = PREMISES[premises]
    if form not in p["forms"] or sector not in p["sectors"]:
        raise FoundingError(f"{p['label']} nie pasuje do tej formy lub branży: {p['note']}")
    if tax not in TAX_FORMS or form not in TAX_FORMS[tax]["forms"]:
        raise FoundingError("Ta forma opodatkowania nie jest dostępna dla tej formy prawnej")
    if form == "sp_zoo" and contract not in CONTRACTS:
        raise FoundingError("Wybierz umowę spółki: S24 albo notariusz")
    raw = str(body.get("capital", "0"))
    try:
        if "_" in raw:                                    # Decimal przyjmuje „5_000”, aplikacja i Kotlin nie
            raise ValueError(raw)
        capital = D(raw)
    except Exception:
        raise FoundingError("Nieprawidłowy kapitał")
    if not capital.is_finite() or capital <= 0 or capital > D("1000000000") or capital != capital.quantize(D("0.01")):
        raise FoundingError("Kapitał startowy: od 0,01 do 1 000 000 000 USD, maks. 2 miejsca po przecinku")
    if capital < FORMS[form]["min_capital"]:
        raise FoundingError(f"Minimalny kapitał dla tej formy działalności to {FORMS[form]['min_capital']} USD")
    if normalize_name(name) in set(taken_names):
        raise FoundingError("Taka nazwa jest już w rejestrze – wybierz inną")
    return dict(name=name, description=description, sector=sector, legal_form=form, seat=seat, premises=premises,
                tax_form=tax, contract=contract, capital=format(capital, "f"))


def rent(seat: str, premises: str) -> D:
    return money(PREMISES[premises]["rent"] * SEATS[seat]["rent"])


def _steps(app: dict) -> list[dict]:
    """Formalności: id, nazwa, godziny, opłata, po czym (kolejność), czy wymagane do startu."""
    lease = rent(app["seat"], app["premises"]) * LEASE_DEPOSIT_HOURS
    lokal = dict(id="lokal", label=f"Umowa najmu: {PREMISES[app['premises']]['label']}", hours=2,
                 fee=money(lease), after=[], required=True)
    if app["premises"] == "dom":
        lokal = dict(id="lokal", label="Siedziba w mieszkaniu (bez najmu)", hours=0, fee=D("0"), after=[], required=True)
    if app["legal_form"] == "jdg":
        return [dict(id="ceidg", label="Wpis do CEIDG (NIP, REGON)", hours=1, fee=D("0"), after=[], required=True),
                dict(id="zus", label="Zgłoszenie do ZUS", hours=1, fee=D("0"), after=["ceidg"], required=True),
                dict(id="bank", label="Konto firmowe i wpłata kapitału", hours=2, fee=D("0"), after=["ceidg"], required=True),
                lokal]
    c = CONTRACTS[app["contract"]]
    return [dict(id="umowa", label=c["label"], hours=c["hours"], fee=c["fee"], after=[], required=True),
            dict(id="bank", label="Konto spółki i wpłata kapitału zakładowego", hours=2, fee=D("0"), after=["umowa"], required=True),
            dict(id="krs", label="Wniosek o wpis do KRS", hours=c["krs_hours"], fee=c["krs_fee"], after=["bank"], required=True),
            lokal,
            dict(id="crbr", label="Zgłoszenie beneficjenta (CRBR)", hours=1, fee=D("0"), after=["krs"], required=False)]


def _krs_notice(app: dict) -> str:
    if app.get("contract") == "s24" and len(app.get("description", "")) < KRS_MIN_DESCRIPTION:
        return f"Wezwanie sądu: opisz przedmiot działalności (min. {KRS_MIN_DESCRIPTION} znaków) i złóż poprawkę"
    return ""


def _timeline(steps: list[dict]) -> int:
    end: dict[str, int] = {}
    for s in steps:
        if s["required"]:
            end[s["id"]] = max([end.get(a, 0) for a in s["after"]] or [0]) + s["hours"]
    return max(end.values() or [0])


def zus_hour(form: str, operating_hours: int) -> D:
    if form != "jdg":
        return D("0")
    social = D("0") if operating_hours < ZUS_START_HOURS else ZUS_PREF if operating_hours < ZUS_PREF_HOURS else ZUS_FULL
    return ZUS_HEALTH + social


def preview(app: dict) -> dict:
    """Podgląd przed rejestracją: opłaty, czas, stałe koszty, skutki wyborów i ostrzeżenia."""
    steps = _steps(app)
    fees = sum((s["fee"] for s in steps), D("0"))
    warnings = []
    notice = _krs_notice(app)
    if notice:
        warnings.append("Opis krótszy niż 40 znaków – przy S24 sąd wezwie do uzupełnienia, co wydłuży rejestrację")
    if app["legal_form"] == "sp_zoo":
        warnings.append(f"Po wpisie do KRS masz {CRBR_DEADLINE} h gry na zgłoszenie do CRBR, inaczej kara {CRBR_FINE} USD")
    if app["tax_form"] == "ryczalt":
        warnings.append(f"Ryczałt: {RYCZALT[app['sector']] * 100:.1f}% od każdego przychodu, także gdy firma jest na minusie")
    s, p = SEATS[app["seat"]], PREMISES[app["premises"]]
    return dict(
        steps=[dict(id=x["id"], label=x["label"], hours=x["hours"], fee=str(x["fee"]), required=x["required"]) for x in steps],
        fees=str(fees), capital=str(money(app["capital"])), total=str(money(D(app["capital"]) + fees)),
        hours=_timeline(steps), rent_hour=str(rent(app["seat"], app["premises"])),
        zus_hour=str(zus_hour(app["legal_form"], 0)), zus_hour_full=str(zus_hour(app["legal_form"], ZUS_PREF_HOURS)),
        wage_mult=str(s["wage"]), demand_mult=str(s["demand"] * p["demand"]), max_employees=p["max_employees"],
        tax_label=TAX_FORMS[app["tax_form"]]["label"], tax_note=TAX_FORMS[app["tax_form"]]["note"], warnings=warnings)


def _tax0() -> dict:
    return dict(period_hours=0, period_revenue="0", period_expense="0", year_hours=0, year_revenue="0", year_profit="0",
                loss_carry="0", debt="0", paid_total="0", last_tax="0", periods_overdue=0)


def init(app: dict) -> dict:
    """Pola stanu nowej firmy: wybory, formalności (pierwsze kroki już w toku), księga podatkowa."""
    steps = []
    for s in _steps(app):
        steps.append(dict(id=s["id"], label=s["label"], hours_left=s["hours"], fee=str(s["fee"]), after=s["after"],
                          required=s["required"], status="waiting", note="", deadline=-1))
    st = dict(seat=app["seat"], premises=app["premises"], tax_form=app["tax_form"], contract=app["contract"],
              formalities=steps, tax=_tax0(), rent_paid_total="0", zus_paid_total="0", fines_total="0",
              withdrawn_total="0")
    _start_ready(st)
    return st


def fees_due(app: dict) -> D:
    """Opłaty formalności płacone przy złożeniu wniosku (z konta założyciela)."""
    return sum((s["fee"] for s in _steps(app)), D("0"))


def ensure(st: dict) -> None:
    """Firmy sprzed nowego zakładania: bez formalności, typowe miasto, lokal według wielkości, domyślny podatek."""
    if "formalities" in st:
        return
    big = int(st.get("employees", 1)) > 40 or bool(st.get("network", {}).get("nodes"))
    st.update(seat="miasto", premises="hala" if big else "biuro",
              tax_form="liniowy" if st.get("legal_form") == "jdg" else "cit", contract="", formalities=[], tax=_tax0(),
              rent_paid_total="0", zus_paid_total="0", fines_total="0", withdrawn_total="0")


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


def hour(st: dict) -> D:
    """Godzina formalności (rejestracja i obowiązki po starcie). Zwraca karę do zapłaty z kasy firmy."""
    fine = D("0")
    app = dict(contract=st.get("contract", ""), description=st.get("description", ""))
    for s in st.get("formalities", []):
        if s["status"] == "in_progress":
            s["hours_left"] = max(0, int(s["hours_left"]) - 1)
            if s["hours_left"] == 0:
                notice = _krs_notice(app) if s["id"] == "krs" and not s.get("amended") else ""
                if notice:
                    s["status"], s["note"] = "notice", notice
                    _event(st, notice)
                else:
                    s["status"], s["note"] = "done", ""
                    _event(st, f"Załatwione: {s['label']}")
        elif s["status"] == "todo" and s["deadline"] >= 0:
            s["deadline"] -= 1
            if s["deadline"] < 0:
                s["status"], s["note"] = "late", f"Po terminie – kara {CRBR_FINE} USD, zgłoś jak najszybciej"
                fine += CRBR_FINE
                _event(st, f"Kara {CRBR_FINE} USD: spóźnione zgłoszenie do CRBR")
    _start_ready(st)
    if st.get("stage") == "REGISTERING" and all(s["status"] == "done" for s in st.get("formalities", []) if s["required"]):
        st["stage"] = "OPERATING"
        _event(st, "Firma zarejestrowana – rozpoczyna działalność")
        crbr = _by_id(st).get("crbr")
        if crbr and crbr["status"] == "waiting":
            crbr["status"], crbr["deadline"] = "todo", CRBR_DEADLINE
            crbr["note"] = f"Zgłoś beneficjenta w ciągu {CRBR_DEADLINE} h gry"
    if fine > 0:
        st["fines_total"] = str(money(_dec(st, "fines_total") + fine))
    return fine


def registration_hours_left(st: dict) -> int:
    steps = [dict(id=s["id"], hours=int(s["hours_left"]) if s["status"] in ("waiting", "in_progress") else 0,
                  after=s["after"], required=s["required"]) for s in st.get("formalities", [])]
    if any(s["status"] == "notice" for s in st.get("formalities", [])):
        return -1
    return _timeline(steps)


# ------------------------------------------------------------------ działalność

def modifiers(st: dict) -> dict:
    s = SEATS.get(st.get("seat", "miasto"), SEATS["miasto"])
    p = PREMISES.get(st.get("premises", "biuro"), PREMISES["biuro"])
    return dict(wage=s["wage"], demand=s["demand"] * p["demand"], max_employees=p["max_employees"])


def fixed_hour(st: dict) -> tuple[D, D]:
    """Czynsz i ZUS właściciela za godzinę działalności."""
    seat = st.get("seat", "miasto") if st.get("seat") in SEATS else "miasto"
    prem = st.get("premises", "biuro") if st.get("premises") in PREMISES else "biuro"
    return rent(seat, prem), zus_hour(st.get("legal_form", "jdg"), int(st.get("operating_hours", 0)))


def _period_tax(st: dict, t: dict) -> D:
    form = st.get("tax_form", "cit")
    revenue, expense = _dec(t, "period_revenue"), _dec(t, "period_expense")
    if form == "ryczalt":
        return money(revenue * RYCZALT.get(st.get("sector", "services"), D("0.085")))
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
    if form == "skala":
        low = max(D("0"), min(base, SKALA_THRESHOLD - before))
        tax = low * D("0.12") + (base - low) * D("0.32")
    elif form == "liniowy":
        tax = base * D("0.19")
    else:
        tax = base * (D("0.09") if _dec(t, "year_revenue") <= CIT_SMALL_LIMIT else D("0.19"))
    if st.get("seat") == "sse":
        tax *= SSE_RELIEF
    return money(tax)


def tax_hour(st: dict, revenue: D, expense: D, cash: D) -> D:
    """Księga podatkowa za godzinę działalności. Co TAX_PERIOD h rozliczenie; zaległość rośnie o odsetki.
    Zwraca kwotę do zapłaty teraz (najwyżej `cash`)."""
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
        due = _period_tax(st, t)
        interest = money(debt * DEBT_INTEREST)
        t["debt"] = str(money(debt + interest + due))
        t["last_tax"] = str(due)
        t.update(period_hours=0, period_revenue="0", period_expense="0")
        label = TAX_FORMS.get(st.get("tax_form", "cit"), TAX_FORMS["cit"])["label"]
        _event(st, f"Rozliczenie podatku ({label}): {due} USD" + (f", odsetki od zaległości {interest} USD" if interest > 0 else ""))
        if t["year_hours"] >= TAX_YEAR:
            t.update(year_hours=0, year_revenue="0", year_profit="0")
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
    """Wypłata dla właściciela: z JDG bez podatku (dochód rozlicza się w PIT firmy), ze spółki dywidenda 19%."""
    return money(amount * DIVIDEND_TAX) if st.get("legal_form") == "sp_zoo" else D("0")


def has_tax_debt(st: dict) -> bool:
    return _dec(st.get("tax", {}), "debt") > 0


# ------------------------------------------------------------------ decyzje gracza

def act(st: dict, op: str, body: dict) -> D:
    """Decyzje po założeniu. Zwraca opłatę do pobrania z kasy firmy (przed zmianą stanu wywołujący sprawdza kasę)."""
    if op == "amend":
        text = str(body.get("description", "")).strip()
        if len(text) > 500:
            raise FoundingError("Opis może mieć maksymalnie 500 znaków")
        krs = _by_id(st).get("krs")
        if not krs or krs["status"] != "notice":
            raise FoundingError("Nie ma wezwania do uzupełnienia")
        if len(text) < KRS_MIN_DESCRIPTION:
            raise FoundingError(f"Opis działalności musi mieć co najmniej {KRS_MIN_DESCRIPTION} znaków")
        st["description"] = text
        krs.update(status="in_progress", hours_left=2, note="Poprawka złożona – sąd ponownie rozpatruje wniosek", amended=True)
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
        fee = money(rent(st.get("seat", "miasto"), new) * LEASE_DEPOSIT_HOURS)
        _event(st, f"Przeprowadzka: {p['label']} (kaucja i przeprowadzka {fee} USD)")
        return fee
    if op == "tax_form":
        new = str(body.get("tax_form", ""))
        f = TAX_FORMS.get(new)
        if not f or st.get("legal_form") not in f["forms"]:
            raise FoundingError("Ta forma opodatkowania nie jest dostępna dla tej formy prawnej")
        if new == st.get("tax_form"):
            raise FoundingError("Firma już rozlicza się w tej formie")
        year_hours = int(st.get("tax", {}).get("year_hours", 0))
        if year_hours >= TAX_PERIOD:
            raise FoundingError(f"Formę opodatkowania zmienisz na początku roku podatkowego (za {TAX_YEAR - year_hours} h gry)")
        st["tax_form"] = new
        _event(st, f"Nowa forma opodatkowania: {f['label']}")
        return D("0")
    raise FoundingError("Nieznana operacja")


def on_converted(st: dict) -> None:
    """Po przekształceniu JDG w spółkę: CIT, bez ZUS właściciela, obowiązek CRBR."""
    st["tax_form"] = "cit"
    steps = st.setdefault("formalities", [])
    if not any(s["id"] == "crbr" for s in steps):
        steps.append(dict(id="crbr", label="Zgłoszenie beneficjenta (CRBR)", hours_left=1, fee="0", after=[],
                          required=False, status="todo", note=f"Zgłoś beneficjenta w ciągu {CRBR_DEADLINE} h gry",
                          deadline=CRBR_DEADLINE))


def view(st: dict) -> dict:
    """Dane dla aplikacji: wybory z opisami, formalności, podatki, stałe koszty."""
    rent_h, zus_h = fixed_hour(st)
    t = st.get("tax", _tax0())
    m = modifiers(st)
    year_hours = int(t.get("year_hours", 0))
    return dict(
        seat_label=SEATS.get(st.get("seat"), SEATS["miasto"])["label"],
        premises_label=PREMISES.get(st.get("premises"), PREMISES["biuro"])["label"],
        tax_label=TAX_FORMS.get(st.get("tax_form"), TAX_FORMS["cit"])["label"],
        contract_label=CONTRACTS[st["contract"]]["label"] if st.get("contract") in CONTRACTS else "",
        rent_hour=str(rent_h), zus_hour=str(zus_h), fixed_hour=str(rent_h + zus_h),
        wage_mult=str(m["wage"]), demand_mult=str(m["demand"]), max_employees=m["max_employees"],
        tax_debt=str(_dec(t, "debt")), tax_paid_total=str(_dec(t, "paid_total")), tax_last=str(_dec(t, "last_tax")),
        tax_loss_carry=str(_dec(t, "loss_carry")), tax_next_in=TAX_PERIOD - int(t.get("period_hours", 0)),
        tax_period_profit=str(money(_dec(t, "period_revenue") - _dec(t, "period_expense"))),
        tax_year_left=TAX_YEAR - year_hours, tax_change_open=year_hours < TAX_PERIOD,
        tax_periods_overdue=int(t.get("periods_overdue", 0)),
        withdraw_tax_rate=str(DIVIDEND_TAX if st.get("legal_form") == "sp_zoo" else D("0")),
        registration_eta=registration_hours_left(st) if st.get("stage") == "REGISTERING" else 0,
        obligations=[dict(id=s["id"], label=s["label"], status=s["status"], hours_left=int(s["hours_left"]),
                          fee=s["fee"], note=s["note"], deadline=s["deadline"], required=s["required"])
                     for s in st.get("formalities", [])],
    )


def options() -> dict:
    """Katalog wyborów do kreatora w aplikacji."""
    def dec(x):
        return str(x) if isinstance(x, D) else x
    return dict(
        forms=[dict(id=k, label=v["label"], min_capital=str(v["min_capital"]), note=v["note"]) for k, v in FORMS.items()],
        seats=[dict(id=k, label=v["label"], note=v["note"], wage=dec(v["wage"]), rent=dec(v["rent"]),
                    demand=dec(v["demand"]), sectors=list(v["sectors"])) for k, v in SEATS.items()],
        premises=[dict(id=k, label=v["label"], note=v["note"], rent=dec(v["rent"]), max_employees=v["max_employees"],
                       demand=dec(v["demand"]), forms=list(v["forms"]), sectors=list(v["sectors"])) for k, v in PREMISES.items()],
        tax_forms=[dict(id=k, label=v["label"], note=v["note"], forms=list(v["forms"])) for k, v in TAX_FORMS.items()],
        contracts=[dict(id=k, label=v["label"], note=v["note"], fee=str(v["fee"] + v["krs_fee"]),
                        hours=v["hours"] + v["krs_hours"]) for k, v in CONTRACTS.items()],
    )
