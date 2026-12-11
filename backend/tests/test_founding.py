"""Zakładanie firmy jako proces: wybory z konsekwencjami, formalności w czasie gry, podatki, ZUS, CRBR, wypłaty."""
import json
from decimal import Decimal as D

import pytest

from app import founding, production
from app.db import connect, transaction
from app.engine import get_balance
from test_production import _player, register

LONG = "Sklep internetowy z elektroniką i serwis sprzętu dla firm"


def _found(client, h, **kw):
    body = dict(name="Nowa Firma", description=LONG, sector="services", legal_form="jdg", capital="5000")
    body.update(kw)
    return client.post("/companies/private", json=body, headers=h)


def _state(key):
    with connect() as db:
        return json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (int(key.split("-")[1]),)).fetchone()["state"])


def _put(key, **kw):
    with transaction() as db:
        cid = int(key.split("-")[1])
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        for k, v in kw.items():
            if isinstance(v, dict) and isinstance(st.get(k), dict):
                st[k].update(v)
            else:
                st[k] = v
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))


def _total_usd():
    with transaction() as db:
        production.init_tables(db)
        production.households(db)                                      # konto gospodarstw (pula startowa) już istnieje
    with connect() as db:
        acc = sum(D(r[0]) + D(r[1]) for r in db.execute("SELECT available,locked FROM balances WHERE symbol='USD'"))
        cash = sum(D(json.loads(r[0]).get("cash", "0")) for r in db.execute("SELECT state FROM player_companies"))
    return acc + cash


def test_options_and_preview(client):
    _, h = _player(client, "Planista")
    o = client.get("/founding/options").json()
    assert [c["id"] for c in o["countries"]][:5] == ["pl", "de", "uk", "us", "ee"] and len(o["countries"]) == 15
    assert {c["region"] for c in o["countries"]} == {"Europa", "Ameryka Północna", "Azja i Pacyfik", "Bliski Wschód"}
    pl = o["countries"][0]
    assert {s["id"] for s in pl["seats"]} == {"metropolia", "miasto", "male_miasto", "sse"} and pl["seats"][0]["label"] == "Metropolia (Warszawa)"
    assert {t["id"] for t in pl["tax_forms"]} == {"skala", "liniowy", "ryczalt", "cit"}
    p = client.post("/founding/preview", json=dict(name="Plan", description="krótki", sector="technology", legal_form="sp_zoo",
                                                   capital="6000", seat="sse", premises="hala", contract="s24"), headers=h).json()
    assert p["fees"] == "348.00" and p["hours"] == 7 and p["max_employees"] == 200       # 50 + 250 + 12 h czynszu hali w SSE (4 USD/h)
    assert any("wezwie" in w for w in p["warnings"]) and any("CRBR" in w for w in p["warnings"])
    assert client.post("/founding/preview", json={"name": "x"}).status_code == 401


@pytest.mark.parametrize("kw,msg", [
    (dict(seat="sse"), "tylko przemysł i technologia"),                 # usługi w SSE
    (dict(country="atlantyda"), "kraj"),
    (dict(country="de", seat="sse"), "siedziba"),                       # Niemcy nie mają SSE
    (dict(premises="dom", legal_form="sp_zoo", capital="6000"), "nie pasuje"),
    (dict(premises="hala"), "nie pasuje"),                              # usługi w hali
    (dict(tax_form="cit"), "opodatkowania"),                            # CIT dla JDG
    (dict(legal_form="sp_zoo", capital="6000", tax_form="ryczalt"), "opodatkowania"),
    (dict(legal_form="sp_zoo", capital="6000", contract="kolega"), "umowy"),
    (dict(country="de", legal_form="sp_zoo", capital="6000"), "Minimalny"),   # GmbH: 10 000
    (dict(capital="1000"), "Minimalny"),
    (dict(name="!!!"), "litery"),
])
def test_bad_choices_are_rejected(client, kw, msg):
    _, h = _player(client, "Wybredny")
    r = _found(client, h, **kw)
    assert r.status_code == 400 and msg in r.json()["detail"], r.text


def test_name_must_be_unique_in_registry(client):
    _, h = _player(client, "Pierwszy")
    assert _found(client, h, name="Żółw Sp. z o.o.").status_code == 200
    _, h2 = _player(client, "Drugi")
    r = _found(client, h2, name="ZOLW")
    assert r.status_code == 400 and "rejestrze" in r.json()["detail"]
    assert _found(client, h2, name="ZOLW", country="de").status_code == 200    # rejestry są krajowe


def test_fees_paid_upfront_and_money_conserved(client):
    p, h = _player(client, "Liczacy", usd="20000")
    before = _total_usd()
    r = _found(client, h, legal_form="sp_zoo", capital="6000", contract="notariusz", premises="biuro", seat="metropolia")
    assert r.status_code == 200, r.text
    c = r.json()
    fees = D("600") + D("350") + D("2") * D("1.6") * 12                   # notariusz + KRS + kaucja za biuro w metropolii
    with connect() as db:
        assert get_balance(db, p["id"], "USD")[0] == D("20000") - D("6000") - fees
    assert c["stage"] == "REGISTERING" and c["registration_hours_left"] == 13 and c["contract_label"].startswith("Umowa u notariusza")
    for _ in range(40):
        production.economy_hour()
    assert _total_usd() == before                                          # opłaty, czynsz, płace – nic nie znika


def test_s24_short_description_gets_court_notice_then_amend(client):
    _, h = _player(client, "Pospieszny")
    key = _found(client, h, name="Szybka Sp", description="IT", legal_form="sp_zoo", capital="6000", sector="technology").json()["business_id"]
    for _ in range(7):
        production.economy_hour()
    c = client.get(f"/companies/{key}/development", headers=h).json()
    krs = next(s for s in c["obligations"] if s["id"] == "krs")
    assert c["stage"] == "REGISTERING" and krs["status"] == "notice" and c["registration_hours_left"] == -1
    production.economy_hour()
    assert _state(key)["stage"] == "REGISTERING"                           # bez poprawki stoi
    assert client.post(f"/companies/{key}/amend", json={"description": "za krótko"}, headers=h).status_code == 400
    _, h2 = _player(client, "Obcy")
    assert client.post(f"/companies/{key}/amend", json={"description": LONG}, headers=h2).status_code == 403
    assert client.post(f"/companies/{key}/amend", json={"description": LONG}, headers=h).status_code == 200
    c = register(client, h, key)
    assert c["description"] == LONG
    crbr = next(s for s in c["obligations"] if s["id"] == "crbr")
    assert crbr["status"] == "todo" and crbr["deadline"] == 48


def test_late_crbr_costs_a_fine(client):
    _, h = _player(client, "Zapominalski")
    key = _found(client, h, legal_form="sp_zoo", capital="6000").json()["business_id"]
    register(client, h, key)
    fines = []
    for _ in range(48 + 2):
        production.economy_hour()
        fines.append(_state(key)["fines_total"])
    assert fines[-1] == "500.00" and fines.count("500.00") >= 1
    c = client.get(f"/companies/{key}/development", headers=h).json()
    assert any("CRBR" in b for b in c["ipo_blockers"])
    assert client.post(f"/companies/{key}/submit", json={"step": "crbr"}, headers=h).status_code == 200
    production.economy_hour()
    assert not client.get(f"/companies/{key}/development", headers=h).json()["ipo_blockers"]


def test_jdg_pays_rent_insurance_and_tax(client):
    _, h = _player(client, "Jednoosobowy")
    key = _found(client, h, tax_form="ryczalt", premises="biuro").json()["business_id"]
    c = register(client, h, key)
    assert c["insurance_hour"] == "0.35" and c["rent_hour"] == "2.00" and c["insurance_label"] == "ZUS"   # ulga na start
    _put(key, operating_hours=144)
    assert client.get(f"/companies/{key}/development", headers=h).json()["insurance_hour"] == "0.90"
    before = _state(key)
    for _ in range(founding.TAX_PERIOD):
        production.economy_hour()
    st = _state(key)
    assert D(st["rent_paid_total"]) - D(before["rent_paid_total"]) == D("2") * founding.TAX_PERIOD
    assert D(st["insurance_paid_total"]) - D(before["insurance_paid_total"]) == D("0.90") * founding.TAX_PERIOD
    assert D(st["tax"]["last_tax"]) > 0 and st["tax"]["period_hours"] == before["tax"]["period_hours"]


def test_period_tax_rules():
    base = dict(sector="technology", seat="miasto")
    def tax(form, revenue, expense, **kw):
        st = dict(base, tax_form=form, **kw)
        t = dict(founding._tax0(), period_revenue=str(revenue), period_expense=str(expense))
        t.update(kw.pop("t", {}))
        return founding._period_tax(st, t), t
    assert tax("ryczalt", 1000, 5000)[0] == D("120.00")                        # ryczałt także przy stracie
    assert tax("liniowy", 1000, 400)[0] == D("114.00")
    assert tax("cit", 1000, 400)[0] == D("54.00")
    assert tax("cit", 1000, 400, seat="sse")[0] == D("27.00")                  # ulga w strefie
    t0 = dict(founding._tax0(), period_revenue="100", period_expense="300")
    assert founding._period_tax(dict(base, tax_form="liniowy"), t0) == 0 and t0["loss_carry"] == "200.00"
    t1 = dict(t0, period_revenue="1000", period_expense="600")                 # dochód 400, odliczenie do 200 (połowa)
    assert founding._period_tax(dict(base, tax_form="liniowy"), t1) == D("38.00") and t1["loss_carry"] == "0.00"
    t2 = dict(founding._tax0(), period_revenue="2000", period_expense="0", year_profit="11000")
    assert founding._period_tax(dict(base, tax_form="skala"), t2) == D("440.00")   # 1000×12% + 1000×32%


def test_tax_debt_blocks_withdraw_and_ipo_and_hurts_reputation():
    st = dict(sector="services", seat="miasto", tax_form="liniowy", legal_form="jdg", reputation=50.0, tax=founding._tax0())
    for _ in range(founding.TAX_PERIOD - 1):
        assert founding.tax_hour(st, D("100"), D("0"), D("0")) == 0
    assert founding.tax_hour(st, D("100"), D("0"), D("0")) == 0               # brak gotówki → zaległość
    assert st["tax"]["debt"] == "456.00" and founding.has_tax_debt(st)
    for _ in range(founding.TAX_PERIOD):
        founding.tax_hour(st, D("0"), D("0"), D("0"))
    assert st["tax"]["debt"] == "460.56" and st["reputation"] == 48.0 and st["tax"]["periods_overdue"] == 1
    assert founding.tax_hour(st, D("0"), D("0"), D("100")) == D("100")        # spłata częściowa z kasy
    assert st["tax"]["debt"] == "360.56"


def test_withdraw_jdg_free_spzoo_dividend_tax(client):
    p, h = _player(client, "Wyplacajacy", usd="50000")
    jdg = _found(client, h, name="Jot De Gie").json()["business_id"]
    spz = _found(client, h, name="Spolka Wyplat", legal_form="sp_zoo", capital="6000", contract="notariusz").json()["business_id"]
    assert client.post(f"/companies/{jdg}/withdraw", json={"amount": "100"}, headers=h).status_code == 400   # w rejestracji
    register(client, h, jdg)
    register(client, h, spz)
    with connect() as db:
        usd = get_balance(db, p["id"], "USD")[0]
    assert client.post(f"/companies/{jdg}/withdraw", json={"amount": "1000"}, headers=h).status_code == 200
    assert client.post(f"/companies/{spz}/withdraw", json={"amount": "1000"}, headers=h).status_code == 200
    with connect() as db:
        assert get_balance(db, p["id"], "USD")[0] == usd + D("1000") + D("810")
    _, h2 = _player(client, "Zlodziej")
    assert client.post(f"/companies/{jdg}/withdraw", json={"amount": "1"}, headers=h2).status_code == 403
    assert client.post(f"/companies/{jdg}/withdraw", json={"amount": "999999"}, headers=h).status_code == 400
    _put(jdg, tax={"debt": "10"})
    r = client.post(f"/companies/{jdg}/withdraw", json={"amount": "1"}, headers=h)
    assert r.status_code == 400 and "podatek" in r.json()["detail"]


def test_premises_caps_staff_and_move_costs(client):
    _, h = _player(client, "Rosnacy", usd="50000")
    key = _found(client, h, name="Mala Firma", sector="technology", premises="dom").json()["business_id"]
    register(client, h, key)
    assert client.post(f"/companies/{key}/staff", json={"action": "hire", "count": 2}, headers=h).status_code == 200
    r = client.post(f"/companies/{key}/staff", json={"action": "hire", "count": 1}, headers=h)
    assert r.status_code == 400 and "mieści 3" in r.json()["detail"]
    cash = D(_state(key)["cash"])
    assert client.post(f"/companies/{key}/premises", json={"premises": "lokal"}, headers=h).status_code == 400   # nie dla tech
    c = client.post(f"/companies/{key}/premises", json={"premises": "biuro"}, headers=h).json()
    assert c["premises"] == "biuro" and c["max_employees"] == 40 and D(c["cash"]) == cash - D("24")
    assert client.post(f"/companies/{key}/staff", json={"action": "hire", "count": 6}, headers=h).status_code == 200
    r = client.post(f"/companies/{key}/premises", json={"premises": "coworking"}, headers=h)
    assert r.status_code == 400 and "zatrudnienie" in r.json()["detail"]


def test_tax_form_change_only_at_year_start(client):
    _, h = _player(client, "Podatnik")
    key = _found(client, h, name="Zmienna").json()["business_id"]
    register(client, h, key)
    assert client.post(f"/companies/{key}/tax_form", json={"tax_form": "cit"}, headers=h).status_code == 400
    assert client.post(f"/companies/{key}/tax_form", json={"tax_form": "skala"}, headers=h).json()["tax_form"] == "skala"
    _put(key, tax={"year_hours": 30})
    r = client.post(f"/companies/{key}/tax_form", json={"tax_form": "ryczalt"}, headers=h)
    assert r.status_code == 400 and "początku roku" in r.json()["detail"]


def test_legacy_company_gets_defaults(client):
    _, h = _player(client, "Weteran")
    key = _found(client, h, name="Stara Firma").json()["business_id"]
    with transaction() as db:
        cid = int(key.split("-")[1])
        st = json.loads(db.execute("SELECT state FROM player_companies WHERE id=?", (cid,)).fetchone()["state"])
        for k in ("seat", "premises", "tax_form", "contract", "formalities", "tax"):
            st.pop(k)
        st.update(stage="OPERATING", employees=60)
        db.execute("UPDATE player_companies SET state=? WHERE id=?", (json.dumps(st), cid))
    production.economy_hour()
    c = client.get(f"/companies/{key}/development", headers=h).json()
    assert c["premises"] == "hala" and c["tax_form"] == "liniowy" and c["obligations"] == [] and c["stage"] == "OPERATING"


def test_countries_have_their_own_law(client):
    """Ten sam biznes w różnych krajach: inne urzędy, koszty, podatki, składki i wypłaty."""
    _, h = _player(client, "Globtroter", usd="200000")
    pv = lambda **kw: client.post("/founding/preview", json=dict(name="Plan", description=LONG, sector="technology",
                                                                  capital="20000", **kw), headers=h).json()
    de = pv(country="de", legal_form="sp_zoo")
    assert [s["id"] for s in de["steps"]] == ["notar", "bank", "hr", "gewerbe", "finanzamt", "lokal", "transparenz"]
    assert de["fees"] == "713.60" and de["hours"] == 15                       # notariusz 500 + HR 150 + Gewerbe 30 + kaucja 33,60
    uk = pv(country="uk", legal_form="sp_zoo")
    assert uk["fees"] == "88.40" and uk["hours"] == 3 and not any("beneficjenta" in w or "Po rejestracji" in w for w in uk["warnings"])
    us = pv(country="us", legal_form="jdg", tax_form="us_income")
    assert us["insurance_label"] == "Self-employment tax" and any("15,3%" in w for w in us["warnings"])
    ee = pv(country="ee", legal_form="sp_zoo")
    assert any("22%" in w for w in ee["warnings"]) and ee["dividend_label"] == "wypłata z podatkiem 22%"
    assert pv(country="de", legal_form="jdg")["insurance_hour"] == "0.75"
    assert pv(country="de", legal_form="jdg")["wage_mult"] == "1.6"
    # Estońska OÜ: zysk w spółce bez podatku, przy wypłacie 22%.
    key = client.post("/companies/private", json=dict(name="Tallinn Soft", description=LONG, sector="technology",
                                                       legal_form="sp_zoo", capital="20000", country="ee"), headers=h).json()["business_id"]
    c = register(client, h, key)
    assert c["country_label"] == "Estonia" and c["seat_label"] == "Duże miasto (Tartu)" and c["obligations"][-1]["id"] == "lokal"
    for _ in range(founding.TAX_PERIOD):
        production.economy_hour()
    c = client.get(f"/companies/{key}/development", headers=h).json()
    assert c["tax_last"] == "0" and c["tax_label"] == "Podatek od wypłaconego zysku" and c["withdraw_tax_rate"] == "0.22"


def test_profit_insurance_and_progressive_brackets():
    uk = dict(country="uk", sector="services", seat="miasto", tax_form="income_tax", legal_form="jdg", reputation=50.0, tax=founding._tax0())
    t = dict(founding._tax0(), period_revenue="10000", period_expense="0")
    assert founding._period_tax(uk, t) == D("800.00")                        # 6000 wolne, 4000 × 20%
    t = dict(founding._tax0(), period_revenue="10000", period_expense="0")
    assert founding._period_insurance(uk, t) == D("240.00") and t["year_ins_profit"] == "10000.00"   # 4000 × 6%
    t2 = dict(t, period_revenue="20000")                                     # rok: 10 000 → 30 000
    assert founding._period_insurance(uk, t2) == D("960.00")                 # 14000 × 6% + 6000 × 2%
    us = dict(uk, country="us", tax_form="us_income")
    assert founding._period_insurance(us, dict(founding._tax0(), period_revenue="1000")) == D("153.00")
    ee = dict(uk, country="ee", tax_form="ettevotluskonto")
    assert founding._period_insurance(ee, dict(founding._tax0(), period_revenue="1000")) == 0   # konto przedsiębiorcy bez sotsiaalmaks
    assert founding._period_tax(ee, dict(founding._tax0(), period_revenue="1000", period_expense="5000")) == D("200.00")
    spz = dict(uk, legal_form="sp_zoo", tax_form="corporation_tax")
    assert founding._period_insurance(spz, dict(founding._tax0(), period_revenue="1000")) == 0
    assert founding._period_tax(spz, dict(founding._tax0(), period_revenue="30000")) == D("6060.00")  # 24000×19% + 6000×25%
    # Rozliczenie: podatek i składka od zysku razem w zaległości, gdy brak gotówki.
    st = dict(uk, tax=founding._tax0())
    for _ in range(founding.TAX_PERIOD):
        founding.tax_hour(st, D("500"), D("0"), D("0"))
    assert st["tax"]["last_tax"] == "1200.00" and st["tax"]["last_insurance"] == "360.00" and st["tax"]["debt"] == "1560.00"


def test_offline_game_uses_same_country_data():
    """Gra offline ma wbudowaną kopię countries.json – musi być aktualna (python tools/gen_founding_data.py)."""
    import subprocess
    import sys
    from pathlib import Path
    tool = Path(__file__).resolve().parents[2] / "tools" / "gen_founding_data.py"
    assert subprocess.run([sys.executable, str(tool), "--check"]).returncode == 0


def test_conversion_needs_country_share_capital(client):
    """Przekształcenie w spółkę wymaga kapitału zakładowego kraju; potem podatek spółki i rejestr beneficjentów."""
    _, h = _player(client, "Przeksztalcajacy", usd="100000")
    key = _found(client, h, name="Mala Werkstatt", country="de", capital="3000").json()["business_id"]
    register(client, h, key)
    cash = _state(key)["cash"]
    r = client.post(f"/companies/{key}/convert", json={}, headers=h)
    assert r.status_code == 400 and "GmbH" in r.json()["detail"] and "11200" in r.json()["detail"]
    assert _state(key)["cash"] == cash                                         # odrzucone przed pobraniem opłaty
    assert client.post(f"/companies/{key}/capital", json={"amount": "10000"}, headers=h).status_code == 200
    assert client.post(f"/companies/{key}/convert", json={}, headers=h).status_code == 200
    for _ in range(production.CONVERSION_HOURS):
        production.economy_hour()
    c = client.get(f"/companies/{key}/development", headers=h).json()
    assert c["legal_form"] == "sp_zoo" and c["tax_form"] == "gmbh" and c["insurance_hour"] == "0"
    assert any(o["id"] == "transparenz" and o["status"] == "todo" for o in c["obligations"])


def test_compare_countries_and_small_business_relief(client):
    """Porównanie krajów dla tego samego biznesu i ulga dla małych firm w ZEA."""
    _, h = _player(client, "Porownujacy")
    rows = client.post("/founding/compare", json=dict(legal_form="sp_zoo", sector="technology", premises="biuro",
                                                      sample_revenue="30000", sample_expense="20000"), headers=h).json()
    by = {r["country"]: r for r in rows}
    assert len(rows) == 15 and by["ee"]["sample_tax"] == "0" and by["ae"]["sample_tax"] == "0"
    assert by["pl"]["sample_tax"] == "900.00" and by["ie"]["sample_tax"] == "1250.00" and by["sg"]["withdraw_tax"] == "0"
    assert by["de"]["ubo"] == "Transparenzregister" and by["uk"]["ubo"] == ""
    assert D(by["ch"]["first_year"]) == D(by["ch"]["fees"]) + D(by["ch"]["fixed_year"]) + D(by["ch"]["sample_tax"])
    assert client.post("/founding/compare", json=dict(sample_revenue="abc"), headers=h).status_code == 400
    assert client.post("/founding/compare", json={}).status_code == 401
    # ZEA: do 3 mln AED przychodu (w grze ok. 302 000 USD) – 0%; powyżej 9% od zysku ponad próg.
    st = dict(country="ae", sector="technology", seat="miasto", tax_form="ae_ct", legal_form="sp_zoo")
    small = dict(founding._tax0(), period_revenue="300000", period_expense="0", year_revenue="300000")
    assert founding._period_tax(st, small) == 0
    big = dict(founding._tax0(), period_revenue="400000", period_expense="300000", year_revenue="400000")
    assert founding._period_tax(st, big) == D("5598.00")                    # (100 000 − 37 800) × 9%
    assert founding._period_tax(dict(st, seat="freezone"), dict(big)) == 0   # kwalifikowana firma ze strefy wolnej


def test_new_countries_register_and_pay_their_taxes(client):
    _, h = _player(client, "Swiatowy", usd="300000")
    for cid, form, sector, prem in [("fr", "jdg", "services", "coworking"), ("jp", "sp_zoo", "technology", "biuro"),
                                    ("ae", "jdg", "consumer", "lokal"), ("ie", "sp_zoo", "food", "lokal"), ("cz", "jdg", "industry", "hala")]:
        r = client.post("/companies/private", json=dict(name=f"Firma {cid}", description=LONG, sector=sector, legal_form=form,
                                                         capital="20000", country=cid, premises=prem), headers=h)
        assert r.status_code == 200, r.text
        c = register(client, h, r.json()["business_id"])
        assert c["country"] == cid and c["stage"] == "OPERATING"


def test_ipo_missing_lists_concrete_gaps(client):
    _, h = _player(client, "Debiutant2")
    key = _found(client, h, name="Mlody Start", legal_form="sp_zoo", capital="6000", contract="notariusz").json()["business_id"]
    c = register(client, h, key)
    missing = c["ipo_missing"]
    assert any(m.startswith("historia działalności") for m in missing) and any("przychody" in m for m in missing)
    assert any("CRBR" in m for m in missing)
    jdg = register(client, h, _found(client, h, name="Mala Jdg").json()["business_id"])
    assert jdg["ipo_missing"][0].startswith("forma spółki")
