"""Dane dla FoundingTest (zakładanie firmy offline = serwer).

    cd backend && python ../tools/founding_expected.py > ../android/app/src/test/resources/founding_expected.json

Plik zawiera wejścia (wnioski, skrypty godzin z decyzjami gracza) i wyniki z backend/app/founding.py.
Test w Kotlinie wykonuje te same skrypty na local/Founding.kt i porównuje każdy wynik.
"""
import copy
import json
import sys
from decimal import Decimal as D
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "backend"))
from app import founding as F  # noqa: E402

TAKEN = ["pl:zolw", "pl:nowafirma", "de:berlinbau"]
OK = dict(name="Nowa Firma 2", description="Sklep internetowy z elektroniką i serwis sprzętu dla firm", sector="services",
          legal_form="jdg", capital="5000")


def v(body):
    try:
        return dict(ok=F.validate(body, TAKEN))
    except F.FoundingError as e:
        return dict(error=str(e))


bodies = [OK, dict(OK, name="Żółw Sp. z o.o."), dict(OK, name="NOWA-FIRMA"), dict(OK, name="ab"), dict(OK, name="!!!"),
          dict(OK, description="x" * 501), dict(OK, sector="kosmos"), dict(OK, legal_form="sa"), dict(OK, seat="sse"),
          dict(OK, seat="sse", sector="industry", premises="hala"), dict(OK, seat="księżyc"), dict(OK, premises="hala"),
          dict(OK, premises="dom"), dict(OK, premises="dom", legal_form="sp_zoo", capital="6000"),
          dict(OK, tax_form="cit"), dict(OK, legal_form="sp_zoo", capital="6000", tax_form="ryczalt"),
          dict(OK, legal_form="sp_zoo", capital="6000", contract="kolega"), dict(OK, legal_form="sp_zoo", capital="6000"),
          dict(OK, legal_form="sp_zoo", capital="6000", contract=""), dict(OK, seat="", premises="", tax_form=""),
          dict(OK, seat="  "), dict(OK, capital="abc"), dict(OK, capital="NaN"), dict(OK, capital="-inf"), dict(OK, capital="0"),
          dict(OK, capital="1499.99"), dict(OK, capital="1500.001"), dict(OK, capital=" 5e3 "), dict(OK, capital="5_000.50"),
          dict(OK, capital="1e-9"), dict(OK, capital="2000000000"), dict(OK, capital="5000.000"), dict(OK, capital=".5e4"),
          dict(OK, capital=7000), dict(OK, capital=7000.5), dict(OK, capital="_5000"), dict(OK, name="  Trzy  "),
          dict(OK, country="atlantyda"), dict(OK, country="de"), dict(OK, country="de", name="Berlin Bau"),
          dict(OK, country="pl", name="Berlin Bau"), dict(OK, country="de", seat="sse"), dict(OK, country="uk", seat="freeport"),
          dict(OK, country="uk", seat="freeport", sector="consumer", premises="lokal"),
          dict(OK, country="de", legal_form="sp_zoo", capital="9999"), dict(OK, country="de", legal_form="sp_zoo", capital="10000"),
          dict(OK, country="de", legal_form="sp_zoo", capital="10000", contract="notariusz"),
          dict(OK, country="us", tax_form="liniowy"), dict(OK, country="ee", tax_form="ettevotluskonto"),
          dict(OK, country="ee", legal_form="sp_zoo", tax_form="ee_distributed"), dict(OK, country=None),
          dict(OK, country="", legal_form="sp_zoo", capital="6000")]
validate = [dict(body=b, out=v(b)) for b in bodies]

APPS = [
    dict(OK, name="Dom Usług", premises="dom", tax_form="ryczalt"),
    dict(OK, name="Metro Skala", seat="metropolia", premises="lokal", tax_form="skala", sector="consumer", capital="9000"),
    dict(OK, name="Krótki Opis", description="IT", legal_form="sp_zoo", capital="6000", sector="technology", premises="coworking"),
    dict(OK, name="Strefa", description="Produkcja części do maszyn rolniczych i serwis", legal_form="sp_zoo", capital="20000",
         sector="industry", seat="sse", premises="hala", contract="notariusz"),
    dict(OK, name="Małe Miasto", seat="male_miasto", premises="biuro", tax_form="liniowy", sector="food"),
    dict(OK, name="Berliner Werk", country="de", legal_form="sp_zoo", capital="15000", sector="industry", premises="hala",
         seat="metropolia"),
    dict(OK, name="London Studio", country="uk", premises="coworking", sector="technology"),
    dict(OK, name="Austin Shop", country="us", premises="lokal", sector="consumer", seat="metropolia"),
    dict(OK, name="Tallinn Code", country="ee", legal_form="sp_zoo", sector="technology", premises="biuro"),
    dict(OK, name="Tartu Konto", country="ee", tax_form="ettevotluskonto", premises="dom", sector="services"),
    dict(OK, name="Kölner Laden", country="de", premises="lokal", sector="food", seat="male_miasto"),
]
apps = [F.validate(a, TAKEN) for a in APPS]
previews = [F.preview(a) for a in apps]


def money_seq(i, h):
    """Deterministyczne przychody/koszty/kasa: zysk, strata, brak gotówki (zaległość), spłata."""
    rev = D(str((h * 37 + i * 11) % 90 + (0 if 30 <= h < 54 else 40)))
    exp = D(str((h * 13 + i * 7) % 60 + 20))
    cash = D("0") if 60 <= h < 100 else D(str(500 + h))
    return rev, exp, cash


def ops_for(i, app):
    o = {3: [dict(op="premises", body=dict(premises="biuro")), dict(op="withdraw_tax", body=dict(amount="1000"))],
         5: [dict(op="tax_form", body=dict(tax_form="skala")), dict(op="tax_form", body=dict(tax_form="cit"))],
         9: [dict(op="amend", body=dict(description="za krótko")),
             dict(op="amend", body=dict(description="Oprogramowanie dla sklepów internetowych i wdrożenia"))],
         20: [dict(op="premises", body=dict(premises="hala")), dict(op="premises", body=dict(premises="dom")),
              dict(op="premises", body=dict(premises="coworking"))],
         30: [dict(op="tax_form", body=dict(tax_form="liniowy"))],
         70: [dict(op="submit", body=dict(step="crbr")), dict(op="submit", body=dict(step="transparenz")), dict(op="bogus", body={})],
         120: [dict(op="submit", body=dict(step="crbr"))],
         300: [dict(op="tax_form", body=dict(tax_form="skala")), dict(op="tax_form", body=dict(tax_form="liniowy")),
               dict(op="tax_form", body=dict(tax_form="fie_income")), dict(op="tax_form", body=dict(tax_form="income_tax"))],
         301: [dict(op="tax_form", body=dict(tax_form="ettevotluskonto")), dict(op="withdraw_tax", body=dict(amount="777.77"))]}
    return o


def run(i, app):
    st = dict(name=app["name"], description=app["description"], sector=app["sector"], legal_form=app["legal_form"],
              country=app["country"],
              stage="REGISTERING", employees=5 if i == 3 else 1, reputation=50.0, operating_hours=0, cash="1000")
    st.update(F.init(app))
    out = dict(init=copy.deepcopy(st), hours=[])
    ops = ops_for(i, app)
    for h in range(330):
        rec = dict(ops=[])
        for o in ops.get(h, []):
            if o["op"] == "withdraw_tax":
                rec["ops"].append(dict(ok=str(F.withdraw_tax(st, D(o["body"]["amount"])))))
                continue
            try:
                rec["ops"].append(dict(ok=str(F.act(st, o["op"], o["body"]))))
            except F.FoundingError as e:
                rec["ops"].append(dict(error=str(e)))
        rec["fine"] = str(F.hour(st))
        if st["stage"] == "OPERATING":
            st["operating_hours"] += 1
            rev, exp, cash = money_seq(i, h)
            rent, zus = F.fixed_hour(st)
            rec["fixed"] = [str(rent), str(zus)]
            rec["pay"] = str(F.tax_hour(st, rev, exp + rent + zus, cash))
        rec["eta"] = F.registration_hours_left(st)
        if h % 24 == 0 or rec["ops"] or rec["fine"] != "0":
            rec["view"] = F.view(st)
        out["hours"].append(rec)
    out["final"] = st
    return out


sims = [dict(app=a, ops={str(k): v for k, v in ops_for(i, a).items()}, out=run(i, a)) for i, a in enumerate(apps)]

legacy = []
for st in [dict(legal_form="jdg", employees=3), dict(legal_form="sp_zoo", employees=41),
           dict(legal_form="sp_zoo", employees=2, network=dict(nodes=[dict(id=1)])),
           dict(legal_form="jdg", employees=2, country="de"), dict(legal_form="jdg", country="uk"),
           dict(legal_form="jdg", country="pl", zus_paid_total="12.50", formalities=[], tax=F._tax0())]:
    before = copy.deepcopy(st)
    F.ensure(st)
    conv = copy.deepcopy(st)
    F.on_converted(conv)
    legacy.append(dict(before=before, ensured=st, converted=conv, view=F.view(st)))

names = [[n, F.normalize_name(n)] for n in ["Żółw Sp. z o.o.", "ĄĆĘŁŃÓŚŹŻ", "spzoo", "Ala ma kota SP Z O O", "x-1_y"]]
zus = [[c, f, h, str(F.insurance_hour(c, f, h))] for c in F.COUNTRIES for f in ("jdg", "sp_zoo") for h in (0, 143, 144, 719, 720)]

print(json.dumps(dict(taken=TAKEN, validate=validate, previews=list(zip([a for a in apps], previews)), options=F.options(),
                      sims=sims, legacy=legacy, names=names, zus=zus), ensure_ascii=False, default=str))
