package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Zakładanie i prowadzenie firmy gracza – port 1:1 z backend/app/founding.py (te same wybory, formalności,
 * podatki, ZUS, CRBR, wypłaty i teksty). Czyste funkcje na stanie firmy (JSONObject); pieniądze przenosi
 * OfflineMarket. Zgodność z serwerem sprawdza FoundingTest (dane z tools/founding_expected.py).
 */
object Founding {
    class Error(message: String) : Exception(message)

    private fun d(s: String) = BigDecimal(s)
    fun money(v: BigDecimal): BigDecimal = v.setScale(2, RoundingMode.HALF_UP)
    fun dec(o: JSONObject?, key: String): BigDecimal = try {
        val raw = o?.opt(key)
        if (raw == null || raw == JSONObject.NULL || raw.toString().isEmpty()) BigDecimal.ZERO else BigDecimal(raw.toString())
    } catch (_: Exception) { BigDecimal.ZERO }

    val SECTORS = listOf("technology", "industry", "consumer", "food", "services")

    class Form(val label: String, val minCapital: BigDecimal, val note: String)
    val FORMS = linkedMapOf(
        "jdg" to Form("Jednoosobowa działalność (JDG)", d("1500"),
            "Szybki start, bez kapitału zakładowego w KRS. Właściciel płaci ZUS. Bez IPO – najpierw przekształcenie."),
        "sp_zoo" to Form("Spółka z o.o.", d("5000"),
            "Rejestracja w KRS, bez ZUS właściciela, CIT. Wypłata zysku to dywidenda z podatkiem 19%. Droga do IPO."),
    )

    class Seat(val label: String, val wage: BigDecimal, val rent: BigDecimal, val demand: BigDecimal,
               val sectors: List<String>, val note: String)
    val SEATS = linkedMapOf(
        "metropolia" to Seat("Metropolia", d("1.25"), d("1.6"), d("1.2"), SECTORS,
            "Najwięcej klientów, ale najdroższe płace i lokale."),
        "miasto" to Seat("Miasto wojewódzkie", d("1"), d("1"), d("1"), SECTORS, "Wariant zrównoważony."),
        "male_miasto" to Seat("Małe miasto", d("0.85"), d("0.6"), d("0.85"), SECTORS, "Tanio, ale mniej klientów."),
        "sse" to Seat("Specjalna strefa ekonomiczna", d("0.95"), d("0.8"), d("0.9"), listOf("industry", "technology"),
            "Tylko przemysł i technologia. Ulga 50% w podatku dochodowym (nie dotyczy ryczałtu)."),
    )

    class Premises(val label: String, val rent: BigDecimal, val maxEmployees: Int, val demand: BigDecimal,
                   val forms: List<String>, val sectors: List<String>, val note: String)
    val PREMISES = linkedMapOf(
        "dom" to Premises("Mieszkanie (home office)", d("0"), 3, d("0.9"), listOf("jdg"), listOf("services", "technology"),
            "Bez czynszu. Tylko JDG w usługach i technologii, do 3 osób."),
        "coworking" to Premises("Coworking", d("0.8"), 8, d("1"), listOf("jdg", "sp_zoo"), listOf("services", "technology", "consumer"),
            "Tanie biurko na start, do 8 osób."),
        "biuro" to Premises("Biuro", d("2"), 40, d("1"), listOf("jdg", "sp_zoo"), SECTORS, "Do 40 osób."),
        "lokal" to Premises("Lokal z witryną", d("3"), 25, d("1.15"), listOf("jdg", "sp_zoo"), listOf("consumer", "food", "services"),
            "Klienci z ulicy: +15% popytu. Do 25 osób."),
        "hala" to Premises("Hala produkcyjna", d("5"), 200, d("1"), listOf("jdg", "sp_zoo"),
            listOf("industry", "food", "technology", "consumer"), "Duże zakłady, do 200 osób."),
    )

    class TaxForm(val label: String, val forms: List<String>, val note: String)
    val TAX_FORMS = linkedMapOf(
        "skala" to TaxForm("Skala podatkowa", listOf("jdg"),
            "12% dochodu, powyżej 12 000 USD dochodu w roku 32%. Straty odliczasz."),
        "liniowy" to TaxForm("Podatek liniowy", listOf("jdg"), "19% dochodu bez progów. Straty odliczasz."),
        "ryczalt" to TaxForm("Ryczałt od przychodu", listOf("jdg"),
            "Procent od przychodu bez odliczania kosztów: technologia 12%, usługi 8,5%, przemysł 5,5%, handel i żywność 3%."),
        "cit" to TaxForm("CIT", listOf("sp_zoo"), "9% dochodu, gdy przychód w roku do 100 000 USD, potem 19%. Straty odliczasz."),
    )
    val RYCZALT = mapOf("technology" to d("0.12"), "services" to d("0.085"), "industry" to d("0.055"),
        "consumer" to d("0.03"), "food" to d("0.03"))

    class Contract(val label: String, val fee: BigDecimal, val hours: Int, val krsFee: BigDecimal, val krsHours: Int, val note: String)
    val CONTRACTS = linkedMapOf(
        "s24" to Contract("Umowa przez S24 (wzorzec online)", d("50"), 1, d("250"), 4,
            "Tanio i szybko, ale sąd sam sprawdza wniosek – za krótki opis działalności to wezwanie do uzupełnienia."),
        "notariusz" to Contract("Umowa u notariusza", d("600"), 3, d("350"), 8,
            "Drożej i dłużej, ale notariusz przygotowuje dokumenty – bez wezwań z sądu."),
    )

    const val TAX_PERIOD = 24
    const val TAX_YEAR = 288
    val SKALA_THRESHOLD = d("12000")
    val CIT_SMALL_LIMIT = d("100000")
    val DEBT_INTEREST = d("0.01")
    val LOSS_SHARE = d("0.5")
    val SSE_RELIEF = d("0.5")
    val ZUS_HEALTH = d("0.35")
    const val ZUS_START_HOURS = 144
    const val ZUS_PREF_HOURS = 720
    val ZUS_PREF = d("0.55")
    val ZUS_FULL = d("1.40")
    const val CRBR_DEADLINE = 48
    val CRBR_FINE = d("500")
    const val KRS_MIN_DESCRIPTION = 40
    val DIVIDEND_TAX = d("0.19")
    const val LEASE_DEPOSIT_HOURS = 12

    private fun len(s: String) = s.codePointCount(0, s.length)
    private fun plain(v: BigDecimal) = v.toPlainString()

    fun normalizeName(name: String): String {
        val folded = name.lowercase(Locale.ROOT).map { c ->
            when (c) { 'ą' -> 'a'; 'ć' -> 'c'; 'ę' -> 'e'; 'ł' -> 'l'; 'ń' -> 'n'; 'ó' -> 'o'; 'ś' -> 's'; 'ź', 'ż' -> 'z'; else -> c }
        }.joinToString("")
        val s = folded.filter { it in 'a'..'z' || it in '0'..'9' }
        return if (s.endsWith("spzoo") && s.length > 5) s.dropLast(5) else s
    }

    // ------------------------------------------------------------------ wniosek

    class App(val name: String, val description: String, val sector: String, val legalForm: String, val seat: String,
              val premises: String, val taxForm: String, val contract: String, val capital: String) {
        fun toJson(): JSONObject = JSONObject().put("name", name).put("description", description).put("sector", sector)
            .put("legal_form", legalForm).put("seat", seat).put("premises", premises).put("tax_form", taxForm)
            .put("contract", contract).put("capital", capital)
    }

    private fun choice(body: JSONObject, key: String, default: String): String {
        if (!body.has(key) || body.isNull(key)) return default
        val v = body.get(key).toString()
        return if (v.isEmpty()) default else v.trim()
    }

    private val PY_DECIMAL = Regex("^[+-]?\\d*(\\.\\d*)?([eE][+-]?\\d+)?$")
    private val PY_SPECIAL = Regex("^[+-]?(nan|snan|inf|infinity)$", RegexOption.IGNORE_CASE)

    /** Decimal(str) z Pythona (bez podkreśleń – serwer też je odrzuca): spacje na brzegach, nan/inf → null. */
    private fun pyDecimal(raw: String): BigDecimal? {
        val s = raw.trim()
        if (PY_SPECIAL.matches(s)) return null
        if (!PY_DECIMAL.matches(s) || s.none { it.isDigit() }) throw NumberFormatException(raw)
        return BigDecimal(s)
    }

    fun validate(body: JSONObject, takenNames: Set<String> = emptySet()): App {
        val name = body.optString("name", "").let { if (body.isNull("name")) "None" else it }.trim()
        val description = (if (body.has("description") && !body.isNull("description")) body.get("description").toString() else
            if (body.has("description")) "None" else "").trim()
        val sector = choice(body, "sector", "services")
        val form = choice(body, "legal_form", "jdg")
        if (len(name) !in 3..60) throw Error("Nazwa firmy musi mieć 3–60 znaków")
        if (normalizeName(name).isEmpty()) throw Error("Nazwa firmy musi zawierać litery lub cyfry")
        if (len(description) > 500) throw Error("Opis może mieć maksymalnie 500 znaków")
        if (sector !in SECTORS) throw Error("Nieznana branża firmy")
        if (form !in FORMS) throw Error("Wybierz JDG albo spółkę z o.o.")
        val seat = choice(body, "seat", "miasto")
        val premises = choice(body, "premises", "biuro")
        val tax = choice(body, "tax_form", if (form == "jdg") "liniowy" else "cit")
        val contract = if (form == "sp_zoo") choice(body, "contract", "s24") else ""
        val s = SEATS[seat] ?: throw Error("Nieznana siedziba")
        if (sector !in s.sectors) throw Error("${s.label}: tylko przemysł i technologia")
        val p = PREMISES[premises] ?: throw Error("Nieznany rodzaj lokalu")
        if (form !in p.forms || sector !in p.sectors) throw Error("${p.label} nie pasuje do tej formy lub branży: ${p.note}")
        if (TAX_FORMS[tax]?.forms?.contains(form) != true) throw Error("Ta forma opodatkowania nie jest dostępna dla tej formy prawnej")
        if (form == "sp_zoo" && contract !in CONTRACTS) throw Error("Wybierz umowę spółki: S24 albo notariusz")
        val capital = try {
            pyDecimal(if (body.has("capital") && !body.isNull("capital")) body.get("capital").toString() else
                if (body.has("capital")) "None" else "0")
        } catch (_: NumberFormatException) { throw Error("Nieprawidłowy kapitał") }
        if (capital == null || capital.signum() <= 0 || capital > d("1000000000") || capital.stripTrailingZeros().scale() > 2)
            throw Error("Kapitał startowy: od 0,01 do 1 000 000 000 USD, maks. 2 miejsca po przecinku")
        val min = FORMS.getValue(form).minCapital
        if (capital < min) throw Error("Minimalny kapitał dla tej formy działalności to ${plain(min)} USD")
        if (normalizeName(name) in takenNames) throw Error("Taka nazwa jest już w rejestrze – wybierz inną")
        return App(name, description, sector, form, seat, premises, tax, contract, plain(capital))
    }

    fun rent(seat: String, premises: String): BigDecimal =
        money(PREMISES.getValue(premises).rent.multiply(SEATS.getValue(seat).rent))

    private class Step(val id: String, val label: String, val hours: Int, val fee: BigDecimal, val after: List<String>, val required: Boolean)

    private fun steps(app: App): List<Step> {
        val lease = rent(app.seat, app.premises).multiply(BigDecimal(LEASE_DEPOSIT_HOURS))
        val lokal = if (app.premises == "dom") Step("lokal", "Siedziba w mieszkaniu (bez najmu)", 0, d("0"), emptyList(), true)
        else Step("lokal", "Umowa najmu: ${PREMISES.getValue(app.premises).label}", 2, money(lease), emptyList(), true)
        if (app.legalForm == "jdg") return listOf(
            Step("ceidg", "Wpis do CEIDG (NIP, REGON)", 1, d("0"), emptyList(), true),
            Step("zus", "Zgłoszenie do ZUS", 1, d("0"), listOf("ceidg"), true),
            Step("bank", "Konto firmowe i wpłata kapitału", 2, d("0"), listOf("ceidg"), true),
            lokal)
        val c = CONTRACTS.getValue(app.contract)
        return listOf(
            Step("umowa", c.label, c.hours, c.fee, emptyList(), true),
            Step("bank", "Konto spółki i wpłata kapitału zakładowego", 2, d("0"), listOf("umowa"), true),
            Step("krs", "Wniosek o wpis do KRS", c.krsHours, c.krsFee, listOf("bank"), true),
            lokal,
            Step("crbr", "Zgłoszenie beneficjenta (CRBR)", 1, d("0"), listOf("krs"), false))
    }

    private fun krsNotice(contract: String, description: String): String =
        if (contract == "s24" && len(description) < KRS_MIN_DESCRIPTION)
            "Wezwanie sądu: opisz przedmiot działalności (min. $KRS_MIN_DESCRIPTION znaków) i złóż poprawkę"
        else ""

    private class T(val id: String, val hours: Int, val after: List<String>, val required: Boolean)

    private fun timeline(steps: List<T>): Int {
        val end = LinkedHashMap<String, Int>()
        for (s in steps) if (s.required) end[s.id] = (s.after.map { end[it] ?: 0 }.maxOrNull() ?: 0) + s.hours
        return end.values.maxOrNull() ?: 0
    }

    fun zusHour(form: String, operatingHours: Int): BigDecimal {
        if (form != "jdg") return d("0")
        val social = if (operatingHours < ZUS_START_HOURS) d("0") else if (operatingHours < ZUS_PREF_HOURS) ZUS_PREF else ZUS_FULL
        return ZUS_HEALTH.add(social)
    }

    fun preview(app: App): JSONObject {
        val st = steps(app)
        val fees = st.fold(d("0")) { a, s -> a.add(s.fee) }
        val warnings = JSONArray()
        if (krsNotice(app.contract, app.description).isNotEmpty())
            warnings.put("Opis krótszy niż 40 znaków – przy S24 sąd wezwie do uzupełnienia, co wydłuży rejestrację")
        if (app.legalForm == "sp_zoo")
            warnings.put("Po wpisie do KRS masz $CRBR_DEADLINE h gry na zgłoszenie do CRBR, inaczej kara ${plain(CRBR_FINE)} USD")
        if (app.taxForm == "ryczalt")
            warnings.put("Ryczałt: ${String.format(Locale.ROOT, "%.1f", RYCZALT.getValue(app.sector).multiply(d("100")).toDouble())}% " +
                "od każdego przychodu, także gdy firma jest na minusie")
        val s = SEATS.getValue(app.seat)
        val p = PREMISES.getValue(app.premises)
        val stepsJson = JSONArray()
        st.forEach { stepsJson.put(JSONObject().put("id", it.id).put("label", it.label).put("hours", it.hours)
            .put("fee", plain(it.fee)).put("required", it.required)) }
        return JSONObject().put("steps", stepsJson).put("fees", plain(fees))
            .put("capital", plain(money(BigDecimal(app.capital))))
            .put("total", plain(money(BigDecimal(app.capital).add(fees))))
            .put("hours", timeline(st.map { T(it.id, it.hours, it.after, it.required) }))
            .put("rent_hour", plain(rent(app.seat, app.premises)))
            .put("zus_hour", plain(zusHour(app.legalForm, 0)))
            .put("zus_hour_full", plain(zusHour(app.legalForm, ZUS_PREF_HOURS)))
            .put("wage_mult", plain(s.wage)).put("demand_mult", plain(s.demand.multiply(p.demand)))
            .put("max_employees", p.maxEmployees)
            .put("tax_label", TAX_FORMS.getValue(app.taxForm).label).put("tax_note", TAX_FORMS.getValue(app.taxForm).note)
            .put("warnings", warnings)
    }

    fun tax0(): JSONObject = JSONObject().put("period_hours", 0).put("period_revenue", "0").put("period_expense", "0")
        .put("year_hours", 0).put("year_revenue", "0").put("year_profit", "0").put("loss_carry", "0").put("debt", "0")
        .put("paid_total", "0").put("last_tax", "0").put("periods_overdue", 0)

    /** Pola stanu nowej firmy (dopisywane do stanu przez OfflineMarket). */
    fun init(app: App): JSONObject {
        val arr = JSONArray()
        steps(app).forEach {
            arr.put(JSONObject().put("id", it.id).put("label", it.label).put("hours_left", it.hours).put("fee", plain(it.fee))
                .put("after", JSONArray(it.after)).put("required", it.required).put("status", "waiting").put("note", "")
                .put("deadline", -1))
        }
        val st = JSONObject().put("seat", app.seat).put("premises", app.premises).put("tax_form", app.taxForm)
            .put("contract", app.contract).put("formalities", arr).put("tax", tax0()).put("rent_paid_total", "0")
            .put("zus_paid_total", "0").put("fines_total", "0").put("withdrawn_total", "0")
        startReady(st)
        return st
    }

    fun feesDue(app: App): BigDecimal = steps(app).fold(d("0")) { a, s -> a.add(s.fee) }

    fun ensure(st: JSONObject) {
        if (st.has("formalities")) return
        val big = st.optInt("employees", 1) > 40 || (st.optJSONObject("network")?.optJSONArray("nodes")?.length() ?: 0) > 0
        st.put("seat", "miasto").put("premises", if (big) "hala" else "biuro")
            .put("tax_form", if (st.optString("legal_form") == "jdg") "liniowy" else "cit").put("contract", "")
            .put("formalities", JSONArray()).put("tax", tax0()).put("rent_paid_total", "0").put("zus_paid_total", "0")
            .put("fines_total", "0").put("withdrawn_total", "0")
    }

    private fun list(st: JSONObject): List<JSONObject> {
        val a = st.optJSONArray("formalities") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    private fun byId(st: JSONObject): Map<String, JSONObject> = list(st).associateBy { it.getString("id") }

    private fun after(s: JSONObject): List<String> = s.optJSONArray("after")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

    private fun startReady(st: JSONObject) {
        val steps = byId(st)
        for (s in list(st)) {
            if (s.getString("status") == "waiting" && s.getBoolean("required") &&
                after(s).filter { it in steps }.all { steps.getValue(it).getString("status") == "done" }) {
                s.put("status", "in_progress")
                if (s.getInt("hours_left") <= 0) s.put("status", "done")
            }
        }
    }

    fun event(st: JSONObject, text: String) {
        val old = st.optJSONArray("events") ?: JSONArray()
        val arr = JSONArray().put(text)
        for (i in 0 until old.length()) arr.put(old.get(i))
        st.put("events", arr)
    }

    /** Godzina formalności i obowiązków po starcie. Zwraca karę do pobrania z kasy firmy. */
    fun hour(st: JSONObject): BigDecimal {
        var fine = d("0")
        val contract = st.optString("contract", "")
        val description = st.optString("description", "")
        for (s in list(st)) {
            val status = s.getString("status")
            if (status == "in_progress") {
                s.put("hours_left", (s.getInt("hours_left") - 1).coerceAtLeast(0))
                if (s.getInt("hours_left") == 0) {
                    val notice = if (s.getString("id") == "krs" && !s.optBoolean("amended", false)) krsNotice(contract, description) else ""
                    if (notice.isNotEmpty()) {
                        s.put("status", "notice").put("note", notice)
                        event(st, notice)
                    } else {
                        s.put("status", "done").put("note", "")
                        event(st, "Załatwione: ${s.getString("label")}")
                    }
                }
            } else if (status == "todo" && s.getInt("deadline") >= 0) {
                s.put("deadline", s.getInt("deadline") - 1)
                if (s.getInt("deadline") < 0) {
                    s.put("status", "late").put("note", "Po terminie – kara ${plain(CRBR_FINE)} USD, zgłoś jak najszybciej")
                    fine = fine.add(CRBR_FINE)
                    event(st, "Kara ${plain(CRBR_FINE)} USD: spóźnione zgłoszenie do CRBR")
                }
            }
        }
        startReady(st)
        if (st.optString("stage") == "REGISTERING" && list(st).filter { it.getBoolean("required") }.all { it.getString("status") == "done" }) {
            st.put("stage", "OPERATING")
            event(st, "Firma zarejestrowana – rozpoczyna działalność")
            val crbr = byId(st)["crbr"]
            if (crbr != null && crbr.getString("status") == "waiting") {
                crbr.put("status", "todo").put("deadline", CRBR_DEADLINE).put("note", "Zgłoś beneficjenta w ciągu $CRBR_DEADLINE h gry")
            }
        }
        if (fine.signum() > 0) st.put("fines_total", plain(money(dec(st, "fines_total").add(fine))))
        return fine
    }

    fun registrationHoursLeft(st: JSONObject): Int {
        val all = list(st)
        if (all.any { it.getString("status") == "notice" }) return -1
        return timeline(all.map {
            val st2 = it.getString("status")
            T(it.getString("id"), if (st2 == "waiting" || st2 == "in_progress") it.getInt("hours_left") else 0, after(it), it.getBoolean("required"))
        })
    }

    // ------------------------------------------------------------------ działalność

    class Mods(val wage: BigDecimal, val demand: BigDecimal, val maxEmployees: Int)

    fun modifiers(st: JSONObject): Mods {
        val s = SEATS[st.optString("seat", "miasto")] ?: SEATS.getValue("miasto")
        val p = PREMISES[st.optString("premises", "biuro")] ?: PREMISES.getValue("biuro")
        return Mods(s.wage, s.demand.multiply(p.demand), p.maxEmployees)
    }

    fun fixedHour(st: JSONObject): Pair<BigDecimal, BigDecimal> {
        val seat = st.optString("seat", "miasto").takeIf { it in SEATS } ?: "miasto"
        val prem = st.optString("premises", "biuro").takeIf { it in PREMISES } ?: "biuro"
        return rent(seat, prem) to zusHour(st.optString("legal_form", "jdg"), st.optInt("operating_hours", 0))
    }

    internal fun periodTax(st: JSONObject, t: JSONObject): BigDecimal {
        val form = st.optString("tax_form", "cit")
        val revenue = dec(t, "period_revenue")
        val expense = dec(t, "period_expense")
        if (form == "ryczalt") return money(revenue.multiply(RYCZALT[st.optString("sector", "services")] ?: d("0.085")))
        val profit = revenue.subtract(expense)
        val loss = dec(t, "loss_carry")
        if (profit.signum() <= 0) {
            t.put("loss_carry", plain(money(loss.subtract(profit))))
            return d("0")
        }
        val deduct = loss.min(money(profit.multiply(LOSS_SHARE)))
        val base = profit.subtract(deduct)
        t.put("loss_carry", plain(money(loss.subtract(deduct))))
        val before = dec(t, "year_profit")
        t.put("year_profit", plain(money(before.add(base))))
        var tax = when (form) {
            "skala" -> {
                val low = d("0").max(base.min(SKALA_THRESHOLD.subtract(before)))
                low.multiply(d("0.12")).add(base.subtract(low).multiply(d("0.32")))
            }
            "liniowy" -> base.multiply(d("0.19"))
            else -> base.multiply(if (dec(t, "year_revenue") <= CIT_SMALL_LIMIT) d("0.09") else d("0.19"))
        }
        if (st.optString("seat") == "sse") tax = tax.multiply(SSE_RELIEF)
        return money(tax)
    }

    /** Księga podatkowa za godzinę działalności; zwraca kwotę do zapłaty teraz (najwyżej `cash`). */
    fun taxHour(st: JSONObject, revenue: BigDecimal, expense: BigDecimal, cash: BigDecimal): BigDecimal {
        val t = st.optJSONObject("tax") ?: tax0().also { st.put("tax", it) }
        t.put("period_revenue", plain(money(dec(t, "period_revenue").add(revenue))))
        t.put("period_expense", plain(money(dec(t, "period_expense").add(expense))))
        t.put("year_revenue", plain(money(dec(t, "year_revenue").add(revenue))))
        t.put("period_hours", t.optInt("period_hours", 0) + 1)
        t.put("year_hours", t.optInt("year_hours", 0) + 1)
        if (t.getInt("period_hours") >= TAX_PERIOD) {
            val debt = dec(t, "debt")
            if (debt.signum() > 0) {
                t.put("periods_overdue", t.optInt("periods_overdue", 0) + 1)
                st.put("reputation", (st.optDouble("reputation", 50.0) - 2.0).coerceAtLeast(0.0))
            }
            val due = periodTax(st, t)
            val interest = money(debt.multiply(DEBT_INTEREST))
            t.put("debt", plain(money(debt.add(interest).add(due))))
            t.put("last_tax", plain(due))
            t.put("period_hours", 0).put("period_revenue", "0").put("period_expense", "0")
            val label = (TAX_FORMS[st.optString("tax_form", "cit")] ?: TAX_FORMS.getValue("cit")).label
            event(st, "Rozliczenie podatku ($label): ${plain(due)} USD" +
                if (interest.signum() > 0) ", odsetki od zaległości ${plain(interest)} USD" else "")
            if (t.getInt("year_hours") >= TAX_YEAR) {
                t.put("year_hours", 0).put("year_revenue", "0").put("year_profit", "0")
                event(st, "Nowy rok podatkowy – możesz zmienić formę opodatkowania")
            }
        }
        val debt = dec(t, "debt")
        val pay = if (debt.signum() > 0) debt.min(cash.max(d("0"))) else d("0")
        if (pay.signum() > 0) {
            t.put("debt", plain(money(debt.subtract(pay))))
            t.put("paid_total", plain(money(dec(t, "paid_total").add(pay))))
            if (dec(t, "debt").signum() == 0) t.put("periods_overdue", 0)
        }
        return pay
    }

    fun withdrawTax(st: JSONObject, amount: BigDecimal): BigDecimal =
        if (st.optString("legal_form") == "sp_zoo") money(amount.multiply(DIVIDEND_TAX)) else d("0")

    fun hasTaxDebt(st: JSONObject): Boolean = dec(st.optJSONObject("tax"), "debt").signum() > 0

    fun openObligations(st: JSONObject): List<String> = list(st).filter { it.getString("status") != "done" }.map { it.getString("label") }

    // ------------------------------------------------------------------ decyzje gracza

    fun act(st: JSONObject, op: String, body: JSONObject): BigDecimal {
        when (op) {
            "amend" -> {
                val text = body.optString("description", "").trim()
                if (len(text) > 500) throw Error("Opis może mieć maksymalnie 500 znaków")
                val krs = byId(st)["krs"]
                if (krs == null || krs.getString("status") != "notice") throw Error("Nie ma wezwania do uzupełnienia")
                if (len(text) < KRS_MIN_DESCRIPTION) throw Error("Opis działalności musi mieć co najmniej $KRS_MIN_DESCRIPTION znaków")
                st.put("description", text)
                krs.put("status", "in_progress").put("hours_left", 2)
                    .put("note", "Poprawka złożona – sąd ponownie rozpatruje wniosek").put("amended", true)
                return d("0")
            }
            "submit" -> {
                val s = byId(st)[body.optString("step", "")]
                if (s == null || s.getString("status") !in listOf("todo", "late")) throw Error("Tego zgłoszenia nie trzeba teraz składać")
                s.put("status", "in_progress").put("hours_left", 1).put("note", "Zgłoszenie złożone").put("deadline", -1)
                return d("0")
            }
            "premises" -> {
                if (st.optString("stage") !in listOf("OPERATING", "IPO_REVIEW", "PUBLIC")) throw Error("Lokal zmienisz po zakończeniu rejestracji")
                val new = body.optString("premises", "")
                val p = PREMISES[new] ?: throw Error("Nieznany rodzaj lokalu")
                if (new == st.optString("premises")) throw Error("Firma już działa w tym lokalu")
                if (st.optString("legal_form") !in p.forms || st.optString("sector") !in p.sectors)
                    throw Error("${p.label} nie pasuje do tej firmy: ${p.note}")
                if (st.optInt("employees", 1) > p.maxEmployees)
                    throw Error("${p.label} mieści ${p.maxEmployees} osób – najpierw zmniejsz zatrudnienie")
                st.put("premises", new)
                val fee = money(rent(st.optString("seat", "miasto").takeIf { it in SEATS } ?: "miasto", new)
                    .multiply(BigDecimal(LEASE_DEPOSIT_HOURS)))
                event(st, "Przeprowadzka: ${p.label} (kaucja i przeprowadzka ${plain(fee)} USD)")
                return fee
            }
            "tax_form" -> {
                val new = body.optString("tax_form", "")
                val f = TAX_FORMS[new]
                if (f == null || st.optString("legal_form") !in f.forms) throw Error("Ta forma opodatkowania nie jest dostępna dla tej formy prawnej")
                if (new == st.optString("tax_form")) throw Error("Firma już rozlicza się w tej formie")
                val yearHours = st.optJSONObject("tax")?.optInt("year_hours", 0) ?: 0
                if (yearHours >= TAX_PERIOD)
                    throw Error("Formę opodatkowania zmienisz na początku roku podatkowego (za ${TAX_YEAR - yearHours} h gry)")
                st.put("tax_form", new)
                event(st, "Nowa forma opodatkowania: ${f.label}")
                return d("0")
            }
        }
        throw Error("Nieznana operacja")
    }

    fun onConverted(st: JSONObject) {
        st.put("tax_form", "cit")
        val arr = st.optJSONArray("formalities") ?: JSONArray().also { st.put("formalities", it) }
        if (list(st).none { it.getString("id") == "crbr" }) {
            arr.put(JSONObject().put("id", "crbr").put("label", "Zgłoszenie beneficjenta (CRBR)").put("hours_left", 1).put("fee", "0")
                .put("after", JSONArray()).put("required", false).put("status", "todo")
                .put("note", "Zgłoś beneficjenta w ciągu $CRBR_DEADLINE h gry").put("deadline", CRBR_DEADLINE))
        }
    }

    fun view(st: JSONObject): JSONObject {
        val (rentH, zusH) = fixedHour(st)
        val t = st.optJSONObject("tax") ?: tax0()
        val m = modifiers(st)
        val yearHours = t.optInt("year_hours", 0)
        val obligations = JSONArray()
        list(st).forEach {
            obligations.put(JSONObject().put("id", it.getString("id")).put("label", it.getString("label"))
                .put("status", it.getString("status")).put("hours_left", it.getInt("hours_left")).put("fee", it.getString("fee"))
                .put("note", it.getString("note")).put("deadline", it.getInt("deadline")).put("required", it.getBoolean("required")))
        }
        return JSONObject()
            .put("seat_label", (SEATS[st.optString("seat")] ?: SEATS.getValue("miasto")).label)
            .put("premises_label", (PREMISES[st.optString("premises")] ?: PREMISES.getValue("biuro")).label)
            .put("tax_label", (TAX_FORMS[st.optString("tax_form")] ?: TAX_FORMS.getValue("cit")).label)
            .put("contract_label", CONTRACTS[st.optString("contract")]?.label ?: "")
            .put("rent_hour", plain(rentH)).put("zus_hour", plain(zusH)).put("fixed_hour", plain(rentH.add(zusH)))
            .put("wage_mult", plain(m.wage)).put("demand_mult", plain(m.demand)).put("max_employees", m.maxEmployees)
            .put("tax_debt", plain(dec(t, "debt"))).put("tax_paid_total", plain(dec(t, "paid_total")))
            .put("tax_last", plain(dec(t, "last_tax"))).put("tax_loss_carry", plain(dec(t, "loss_carry")))
            .put("tax_next_in", TAX_PERIOD - t.optInt("period_hours", 0))
            .put("tax_period_profit", plain(money(dec(t, "period_revenue").subtract(dec(t, "period_expense")))))
            .put("tax_year_left", TAX_YEAR - yearHours).put("tax_change_open", yearHours < TAX_PERIOD)
            .put("tax_periods_overdue", t.optInt("periods_overdue", 0))
            .put("withdraw_tax_rate", if (st.optString("legal_form") == "sp_zoo") plain(DIVIDEND_TAX) else "0")
            .put("registration_eta", if (st.optString("stage") == "REGISTERING") registrationHoursLeft(st) else 0)
            .put("obligations", obligations)
    }

    fun options(): JSONObject {
        fun arr(l: List<String>) = JSONArray(l)
        val forms = JSONArray(); FORMS.forEach { (k, v) -> forms.put(JSONObject().put("id", k).put("label", v.label)
            .put("min_capital", plain(v.minCapital)).put("note", v.note)) }
        val seats = JSONArray(); SEATS.forEach { (k, v) -> seats.put(JSONObject().put("id", k).put("label", v.label).put("note", v.note)
            .put("wage", plain(v.wage)).put("rent", plain(v.rent)).put("demand", plain(v.demand)).put("sectors", arr(v.sectors))) }
        val prem = JSONArray(); PREMISES.forEach { (k, v) -> prem.put(JSONObject().put("id", k).put("label", v.label).put("note", v.note)
            .put("rent", plain(v.rent)).put("max_employees", v.maxEmployees).put("demand", plain(v.demand))
            .put("forms", arr(v.forms)).put("sectors", arr(v.sectors))) }
        val taxes = JSONArray(); TAX_FORMS.forEach { (k, v) -> taxes.put(JSONObject().put("id", k).put("label", v.label)
            .put("note", v.note).put("forms", arr(v.forms))) }
        val contracts = JSONArray(); CONTRACTS.forEach { (k, v) -> contracts.put(JSONObject().put("id", k).put("label", v.label)
            .put("note", v.note).put("fee", plain(v.fee.add(v.krsFee))).put("hours", v.hours + v.krsHours)) }
        return JSONObject().put("forms", forms).put("seats", seats).put("premises", prem).put("tax_forms", taxes)
            .put("contracts", contracts)
    }
}
