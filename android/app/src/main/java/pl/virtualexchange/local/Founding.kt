package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Zakładanie i prowadzenie firmy gracza w wybranym kraju – port 1:1 z backend/app/founding.py.
 * Prawo krajów (formy, urzędy, podatki, składki, dywidendy, rejestry beneficjentów) to te same dane:
 * FoundingData.kt jest wygenerowany z backend/app/data/countries.json. Czyste funkcje na stanie firmy (JSONObject);
 * pieniądze przenosi OfflineMarket. Zgodność z serwerem sprawdza FoundingTest (tools/founding_expected.py).
 */
object Founding {
    class Error(message: String) : Exception(message)

    private fun d(s: String) = BigDecimal(s)
    fun money(v: BigDecimal): BigDecimal = v.setScale(2, RoundingMode.HALF_UP)
    fun dec(o: JSONObject?, key: String): BigDecimal = try {
        val raw = o?.opt(key)
        if (raw == null || raw == JSONObject.NULL || raw.toString().isEmpty()) BigDecimal.ZERO else BigDecimal(raw.toString())
    } catch (_: Exception) { BigDecimal.ZERO }

    private fun JSONArray?.strings(): List<String> = this?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
    private fun JSONArray?.objs(): List<JSONObject> = this?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()

    private val DATA = JSONObject(FoundingData.JSON)
    private val COUNTRY_LIST: List<JSONObject> = DATA.getJSONArray("countries").objs()
    private val COUNTRIES: Map<String, JSONObject> = COUNTRY_LIST.associateBy { it.getString("id") }
    private val PREMISES: Map<String, JSONObject> = DATA.getJSONArray("premises").objs().associateBy { it.getString("id") }
    const val DEFAULT_COUNTRY = "pl"
    val SECTORS = listOf("technology", "industry", "consumer", "food", "services")
    private val SECTOR_PL = mapOf("technology" to "technologia", "industry" to "przemysł", "consumer" to "handel",
        "food" to "żywność", "services" to "usługi")
    private val FORM_IDS = listOf("jdg", "sp_zoo")

    const val TAX_PERIOD = 24
    const val TAX_YEAR = 288
    private val DEBT_INTEREST = d("0.01")
    private val LOSS_SHARE = d("0.5")
    const val KRS_MIN_DESCRIPTION = 40
    const val LEASE_DEPOSIT_HOURS = 12

    private fun len(s: String) = s.codePointCount(0, s.length)
    private fun plain(v: BigDecimal) = v.toPlainString()

    // Siedziby, podatki i umowy liczone raz na kraj (dane są stałe) – bez przebudowy JSON-ów w każdej godzinie gry.
    private val SEATS: Map<String, List<JSONObject>> = COUNTRY_LIST.associate { it.getString("id") to buildSeats(it) }
    private val TAXES: Map<String, Map<String, JSONObject>> =
        COUNTRY_LIST.associate { c -> c.getString("id") to c.getJSONArray("taxes").objs().associateBy { it.getString("id") } }
    private val CONTRACTS: Map<String, Map<String, JSONObject>> =
        COUNTRY_LIST.associate { c -> c.getString("id") to c.getJSONArray("contracts").objs().associateBy { it.getString("id") } }

    fun country(x: JSONObject): JSONObject = COUNTRIES[x.optString("country", "").ifEmpty { DEFAULT_COUNTRY }]
        ?: COUNTRIES.getValue(DEFAULT_COUNTRY)

    private fun countryOf(id: String): JSONObject = COUNTRIES[id] ?: COUNTRIES.getValue(DEFAULT_COUNTRY)

    private fun joinPl(items: List<String>): String =
        if (items.size == 1) items[0] else items.dropLast(1).joinToString(", ") + " i " + items.last()

    private fun buildSeats(c: JSONObject): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        val cities = c.getJSONObject("cities")
        for (s in DATA.getJSONArray("seats").objs()) {
            val city = cities.optString(s.getString("id"), "")
            out += JSONObject().put("id", s.getString("id"))
                .put("label", if (city.isNotEmpty()) "${s.getString("label")} ($city)" else s.getString("label"))
                .put("wage", s.getString("wage")).put("rent", s.getString("rent")).put("demand", s.getString("demand"))
                .put("sectors", JSONArray(SECTORS)).put("relief", "0").put("note", s.getString("note"))
        }
        c.optJSONObject("zone")?.let { z ->
            out += JSONObject().put("id", z.getString("id")).put("label", z.getString("label")).put("wage", z.getString("wage"))
                .put("rent", z.getString("rent")).put("demand", z.getString("demand"))
                .put("sectors", JSONArray(z.getJSONArray("sectors").strings())).put("relief", z.getString("relief"))
                .put("note", z.getString("note"))
        }
        return out
    }

    fun seats(c: JSONObject): List<JSONObject> = SEATS.getValue(c.getString("id"))
    private fun seat(c: JSONObject, sid: String): JSONObject? = seats(c).firstOrNull { it.getString("id") == sid }
    private fun taxes(c: JSONObject): Map<String, JSONObject> = TAXES.getValue(c.getString("id"))
    private fun contracts(c: JSONObject): Map<String, JSONObject> = CONTRACTS.getValue(c.getString("id"))
    private fun forms(c: JSONObject): JSONObject = c.getJSONObject("forms")

    fun normalizeName(name: String): String {
        val folded = name.lowercase(Locale.ROOT).map { ch ->
            when (ch) { 'ą' -> 'a'; 'ć' -> 'c'; 'ę' -> 'e'; 'ł' -> 'l'; 'ń' -> 'n'; 'ó' -> 'o'; 'ś' -> 's'; 'ź', 'ż' -> 'z'; else -> ch }
        }.joinToString("")
        val s = folded.filter { it in 'a'..'z' || it in '0'..'9' }
        return if (s.endsWith("spzoo") && s.length > 5) s.dropLast(5) else s
    }

    /** Rejestry firm są krajowe: ta sama nazwa może istnieć w dwóch krajach. */
    fun registerKey(countryId: String, name: String) = "$countryId:${normalizeName(name)}"

    // ------------------------------------------------------------------ wniosek

    class App(val name: String, val description: String, val country: String, val sector: String, val legalForm: String,
              val seat: String, val premises: String, val taxForm: String, val contract: String, val capital: String) {
        fun toJson(): JSONObject = JSONObject().put("name", name).put("description", description).put("country", country)
            .put("sector", sector).put("legal_form", legalForm).put("seat", seat).put("premises", premises)
            .put("tax_form", taxForm).put("contract", contract).put("capital", capital)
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

    /** str(body.get(key, "")) z Pythona: brak → "", null → "None". */
    private fun str(body: JSONObject, key: String, missing: String = ""): String =
        if (!body.has(key)) missing else if (body.isNull(key)) "None" else body.get(key).toString()

    fun validate(body: JSONObject, takenNames: Set<String> = emptySet()): App {
        val name = str(body, "name").trim()
        val description = str(body, "description").trim()
        val cid = choice(body, "country", DEFAULT_COUNTRY)
        val sector = choice(body, "sector", "services")
        val form = choice(body, "legal_form", "jdg")
        val c = COUNTRIES[cid] ?: throw Error("Nieznany kraj rejestracji")
        if (len(name) !in 3..60) throw Error("Nazwa firmy musi mieć 3–60 znaków")
        if (normalizeName(name).isEmpty()) throw Error("Nazwa firmy musi zawierać litery lub cyfry")
        if (len(description) > 500) throw Error("Opis może mieć maksymalnie 500 znaków")
        if (sector !in SECTORS) throw Error("Nieznana branża firmy")
        if (form !in FORM_IDS) throw Error("Wybierz działalność jednoosobową albo spółkę")
        val f = forms(c).getJSONObject(form)
        val seatId = choice(body, "seat", "miasto")
        val premises = choice(body, "premises", "biuro")
        val tax = choice(body, "tax_form", f.getString("tax"))
        val cl = c.getJSONArray("contracts")
        val contract = if (form == "sp_zoo" && cl.length() > 0) choice(body, "contract", cl.getJSONObject(0).getString("id")) else ""
        val s = seat(c, seatId) ?: throw Error("Nieznana siedziba w tym kraju")
        val seatSectors = s.getJSONArray("sectors").strings()
        if (sector !in seatSectors) throw Error("${s.getString("label")}: tylko ${joinPl(seatSectors.map { SECTOR_PL.getValue(it) })}")
        val p = PREMISES[premises] ?: throw Error("Nieznany rodzaj lokalu")
        if (form !in p.getJSONArray("forms").strings() || sector !in p.getJSONArray("sectors").strings())
            throw Error("${p.getString("label")} nie pasuje do tej formy lub branży: ${p.getString("note")}")
        val t = taxes(c)[tax]
        if (t == null || form !in t.getJSONArray("forms").strings())
            throw Error("Ta forma opodatkowania nie jest dostępna dla tej formy prawnej w tym kraju")
        if (form == "sp_zoo" && cl.length() > 0 && contract !in contracts(c)) throw Error("Wybierz sposób zawarcia umowy spółki")
        val capital = try {
            val raw = str(body, "capital", "0")
            if (raw.contains('_')) throw NumberFormatException(raw)
            pyDecimal(raw)
        } catch (_: NumberFormatException) { throw Error("Nieprawidłowy kapitał") }
        if (capital == null || capital.signum() <= 0 || capital > d("1000000000") || capital.stripTrailingZeros().scale() > 2)
            throw Error("Kapitał startowy: od 0,01 do 1 000 000 000 USD, maks. 2 miejsca po przecinku")
        val min = d(f.getString("min_capital"))
        if (capital < min) throw Error("Minimalny kapitał dla tej formy działalności to ${plain(min)} USD")
        if (registerKey(cid, name) in takenNames) throw Error("Taka nazwa jest już w rejestrze tego kraju – wybierz inną")
        return App(name, description, cid, sector, form, seatId, premises, tax, contract, plain(capital))
    }

    fun rent(c: JSONObject, seatId: String, premises: String): BigDecimal {
        val s = seat(c, seatId) ?: seat(c, "miasto")!!
        val p = PREMISES[premises] ?: PREMISES.getValue("biuro")
        return money(d(p.getString("rent")).multiply(d(s.getString("rent"))).multiply(d(c.getString("rent"))))
    }

    private class Step(val id: String, val label: String, val hours: Int, val fee: BigDecimal, val after: List<String>,
                       val required: Boolean, val courtCheck: Boolean)

    private fun steps(app: App): List<Step> {
        val c = countryOf(app.country)
        val k = contracts(c)[app.contract]
        val out = ArrayList<Step>()
        for (s in forms(c).getJSONObject(app.legalForm).getJSONArray("steps").objs()) {
            val over = k?.optJSONObject("steps")?.optJSONObject(s.getString("id")) ?: JSONObject()
            out += Step(s.getString("id"), over.optString("label", s.getString("label")),
                if (over.has("hours")) over.getInt("hours") else s.getInt("hours"),
                d(if (over.has("fee")) over.getString("fee") else s.getString("fee")), s.getJSONArray("after").strings(), true,
                s.optBoolean("court_check", false) && (k?.optBoolean("court_check", false) ?: false))
        }
        val lease = rent(c, app.seat, app.premises).multiply(BigDecimal(LEASE_DEPOSIT_HOURS))
        out += if (app.premises == "dom") Step("lokal", "Siedziba w mieszkaniu (bez najmu)", 0, d("0"), emptyList(), true, false)
        else Step("lokal", "Umowa najmu: ${PREMISES.getValue(app.premises).getString("label")}", 2, money(lease), emptyList(), true, false)
        val u = c.optJSONObject("ubo")
        if (u != null && app.legalForm == "sp_zoo")
            out += Step(u.getString("id"), u.getString("label"), 1, d("0"), listOf(u.getString("after")), false, false)
        return out
    }

    private fun notice() = "Wezwanie sądu: opisz przedmiot działalności (min. $KRS_MIN_DESCRIPTION znaków) i złóż poprawkę"

    private class T(val id: String, val hours: Int, val after: List<String>, val required: Boolean)

    private fun timeline(steps: List<T>): Int {
        val end = LinkedHashMap<String, Int>()
        for (s in steps) if (s.required) end[s.id] = (s.after.map { end[it] ?: 0 }.maxOrNull() ?: 0) + s.hours
        return end.values.maxOrNull() ?: 0
    }

    /** Stała godzinowa składka właściciela działalności jednoosobowej (PL ZUS, DE ubezpieczenie zdrowotne). */
    fun insuranceHour(cid: String, form: String, operatingHours: Int): BigDecimal {
        if (form != "jdg") return d("0")
        val ins = countryOf(cid).getJSONObject("insurance")
        when (ins.getString("kind")) {
            "flat" -> return d(ins.getString("rate"))
            "stages" -> {
                var social = d("0")
                val st = ins.getJSONArray("stages")
                for (i in 0 until st.length()) {
                    val e = st.getJSONArray(i)
                    social = d(e.getString(1))
                    if (!e.isNull(0) && operatingHours < e.getInt(0)) break
                }
                return d(ins.getString("health")).add(social)
            }
        }
        return d("0")
    }

    private fun pct(v: BigDecimal): String = v.multiply(d("100")).stripTrailingZeros().toPlainString()

    fun preview(app: App): JSONObject {
        val c = countryOf(app.country)
        val st = steps(app)
        val fees = st.fold(d("0")) { a, s -> a.add(s.fee) }
        val t = taxes(c).getValue(app.taxForm)
        val ins = c.getJSONObject("insurance")
        val jdg = app.legalForm == "jdg"
        val warnings = JSONArray()
        if (st.any { it.courtCheck } && len(app.description) < KRS_MIN_DESCRIPTION)
            warnings.put("Opis krótszy niż $KRS_MIN_DESCRIPTION znaków – sąd wezwie do uzupełnienia, co wydłuży rejestrację")
        val u = c.optJSONObject("ubo")
        if (u != null && !jdg)
            warnings.put("Po rejestracji masz ${u.getInt("deadline")} h gry na zgłoszenie do ${u.getString("register")}, inaczej kara ${u.getString("fine")} USD")
        if (t.getString("kind") == "revenue") {
            val rate = if (t.has("rates")) d(t.getJSONObject("rates").getString(app.sector)) else d(t.getString("rate"))
            warnings.put("${t.getString("label")}: ${pct(rate)}% od każdego przychodu, także gdy firma jest na minusie")
        }
        if (t.getString("kind") == "distributed")
            warnings.put("Zysk zostawiony w spółce nie jest opodatkowany; przy wypłacie urząd pobiera ${pct(d(c.getString("dividend_tax")))}%")
        if (jdg && ins.getString("kind") in listOf("profit", "profit_bands") && !t.optBoolean("no_insurance", false))
            warnings.put("${ins.getString("label")}: ${ins.getString("note")}")
        val s = seat(c, app.seat)!!
        val p = PREMISES.getValue(app.premises)
        val stepsJson = JSONArray()
        st.forEach { stepsJson.put(JSONObject().put("id", it.id).put("label", it.label).put("hours", it.hours)
            .put("fee", plain(it.fee)).put("required", it.required)) }
        return JSONObject().put("country", c.getString("id")).put("country_label", c.getString("label"))
            .put("steps", stepsJson).put("fees", plain(fees))
            .put("capital", plain(money(BigDecimal(app.capital))))
            .put("total", plain(money(BigDecimal(app.capital).add(fees))))
            .put("hours", timeline(st.map { T(it.id, it.hours, it.after, it.required) }))
            .put("rent_hour", plain(rent(c, app.seat, app.premises)))
            .put("insurance_label", if (jdg) ins.getString("label") else "")
            .put("insurance_note", if (jdg) ins.getString("note") else "")
            .put("insurance_hour", plain(insuranceHour(c.getString("id"), app.legalForm, 0)))
            .put("insurance_hour_full", plain(insuranceHour(c.getString("id"), app.legalForm, 100000)))
            .put("wage_mult", plain(d(c.getString("wage")).multiply(d(s.getString("wage")))))
            .put("demand_mult", plain(d(c.getString("demand")).multiply(d(s.getString("demand"))).multiply(d(p.getString("demand")))))
            .put("max_employees", p.getInt("max_employees"))
            .put("tax_label", t.getString("label")).put("tax_note", t.getString("note"))
            .put("dividend_label", if (!jdg) c.getString("dividend_label") else "wypłata bez dodatkowego podatku")
            .put("warnings", warnings)
    }

    fun tax0(): JSONObject = JSONObject().put("period_hours", 0).put("period_revenue", "0").put("period_expense", "0")
        .put("year_hours", 0).put("year_revenue", "0").put("year_profit", "0").put("year_ins_profit", "0").put("loss_carry", "0")
        .put("debt", "0").put("paid_total", "0").put("last_tax", "0").put("last_insurance", "0").put("periods_overdue", 0)

    /** Pola stanu nowej firmy (dopisywane do stanu przez OfflineMarket). */
    fun init(app: App): JSONObject {
        val arr = JSONArray()
        steps(app).forEach {
            arr.put(JSONObject().put("id", it.id).put("label", it.label).put("hours_left", it.hours).put("fee", plain(it.fee))
                .put("after", JSONArray(it.after)).put("required", it.required).put("court_check", it.courtCheck)
                .put("status", "waiting").put("note", "").put("deadline", -1))
        }
        val st = JSONObject().put("country", app.country).put("seat", app.seat).put("premises", app.premises)
            .put("tax_form", app.taxForm).put("contract", app.contract).put("formalities", arr).put("tax", tax0())
            .put("rent_paid_total", "0").put("insurance_paid_total", "0").put("fines_total", "0").put("withdrawn_total", "0")
        startReady(st)
        return st
    }

    fun feesDue(app: App): BigDecimal = steps(app).fold(d("0")) { a, s -> a.add(s.fee) }

    fun ensure(st: JSONObject) {
        if (!st.has("country")) st.put("country", DEFAULT_COUNTRY)
        if (st.has("zus_paid_total") && !st.has("insurance_paid_total")) st.put("insurance_paid_total", st.remove("zus_paid_total"))
        if (st.has("formalities")) return
        val big = st.optInt("employees", 1) > 40 || (st.optJSONObject("network")?.optJSONArray("nodes")?.length() ?: 0) > 0
        val form = st.optString("legal_form").takeIf { it in FORM_IDS } ?: "sp_zoo"
        st.put("seat", "miasto").put("premises", if (big) "hala" else "biuro")
            .put("tax_form", forms(country(st)).getJSONObject(form).getString("tax")).put("contract", "")
            .put("formalities", JSONArray()).put("tax", tax0()).put("rent_paid_total", "0").put("insurance_paid_total", "0")
            .put("fines_total", "0").put("withdrawn_total", "0")
    }

    private fun list(st: JSONObject): List<JSONObject> = st.optJSONArray("formalities").objs()
    private fun byId(st: JSONObject): Map<String, JSONObject> = list(st).associateBy { it.getString("id") }
    private fun after(s: JSONObject): List<String> = s.optJSONArray("after").strings()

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

    // Firmy założone przed wyborem kraju nie mają tego pola: sąd sprawdzał tylko KRS przy S24.
    private fun courtCheck(st: JSONObject, s: JSONObject): Boolean =
        if (s.has("court_check")) s.getBoolean("court_check") else s.getString("id") == "krs" && st.optString("contract") == "s24"

    private fun ubo(st: JSONObject): JSONObject? = country(st).optJSONObject("ubo")

    /** Godzina formalności i obowiązków po starcie. Zwraca karę do pobrania z kasy firmy. */
    fun hour(st: JSONObject): BigDecimal {
        var fine = d("0")
        val u = ubo(st)
        for (s in list(st)) {
            val status = s.getString("status")
            if (status == "in_progress") {
                s.put("hours_left", (s.getInt("hours_left") - 1).coerceAtLeast(0))
                if (s.getInt("hours_left") == 0) {
                    val short = len(st.optString("description", "")) < KRS_MIN_DESCRIPTION
                    if (courtCheck(st, s) && !s.optBoolean("amended", false) && short) {
                        s.put("status", "notice").put("note", notice())
                        event(st, notice())
                    } else {
                        s.put("status", "done").put("note", "")
                        event(st, "Załatwione: ${s.getString("label")}")
                    }
                }
            } else if (status == "todo" && s.getInt("deadline") >= 0) {
                s.put("deadline", s.getInt("deadline") - 1)
                if (s.getInt("deadline") < 0) {
                    val amount = if (u != null) d(u.getString("fine")) else d("0")
                    val register = u?.getString("register") ?: s.getString("label")
                    s.put("status", "late").put("note", "Po terminie – kara ${plain(amount)} USD, zgłoś jak najszybciej")
                    fine = fine.add(amount)
                    event(st, "Kara ${plain(amount)} USD: spóźnione zgłoszenie do $register")
                }
            }
        }
        startReady(st)
        if (st.optString("stage") == "REGISTERING" && list(st).filter { it.getBoolean("required") }.all { it.getString("status") == "done" }) {
            st.put("stage", "OPERATING")
            event(st, "Firma zarejestrowana – rozpoczyna działalność")
            openUbo(st)
        }
        if (fine.signum() > 0) st.put("fines_total", plain(money(dec(st, "fines_total").add(fine))))
        return fine
    }

    private fun openUbo(st: JSONObject) {
        val u = ubo(st) ?: return
        val s = byId(st)[u.getString("id")] ?: return
        if (s.getString("status") == "waiting")
            s.put("status", "todo").put("deadline", u.getInt("deadline")).put("note", "Zgłoś beneficjenta w ciągu ${u.getInt("deadline")} h gry")
    }

    fun registrationHoursLeft(st: JSONObject): Int {
        val all = list(st)
        if (all.any { it.getString("status") == "notice" }) return -1
        return timeline(all.map {
            val s2 = it.getString("status")
            T(it.getString("id"), if (s2 == "waiting" || s2 == "in_progress") it.getInt("hours_left") else 0, after(it), it.getBoolean("required"))
        })
    }

    // ------------------------------------------------------------------ działalność

    class Mods(val wage: BigDecimal, val demand: BigDecimal, val maxEmployees: Int)

    fun modifiers(st: JSONObject): Mods {
        val c = country(st)
        val s = seat(c, st.optString("seat", "miasto")) ?: seat(c, "miasto")!!
        val p = PREMISES[st.optString("premises", "biuro")] ?: PREMISES.getValue("biuro")
        return Mods(d(c.getString("wage")).multiply(d(s.getString("wage"))),
            d(c.getString("demand")).multiply(d(s.getString("demand"))).multiply(d(p.getString("demand"))), p.getInt("max_employees"))
    }

    fun fixedHour(st: JSONObject): Pair<BigDecimal, BigDecimal> {
        val c = country(st)
        return rent(c, st.optString("seat", "miasto"), st.optString("premises", "biuro")) to
            insuranceHour(c.getString("id"), st.optString("legal_form", "jdg"), st.optInt("operating_hours", 0))
    }

    private fun bracketed(brackets: JSONArray, before: BigDecimal, base: BigDecimal): BigDecimal {
        var tax = d("0")
        var low = d("0")
        for (i in 0 until brackets.length()) {
            val e = brackets.getJSONArray(i)
            val high = if (e.isNull(0)) null else d(e.getString(0))
            val a = before.max(low)
            val b = if (high == null) before.add(base) else before.add(base).min(high)
            if (b > a) tax = tax.add(b.subtract(a).multiply(d(e.getString(1))))
            if (high != null) low = high
        }
        return tax
    }

    internal fun periodTax(st: JSONObject, t: JSONObject): BigDecimal {
        val c = country(st)
        val all = taxes(c)
        val tf = all[st.optString("tax_form", "")]
            ?: all.getValue((forms(c).optJSONObject(st.optString("legal_form")) ?: forms(c).getJSONObject("sp_zoo")).getString("tax"))
        val revenue = dec(t, "period_revenue")
        val expense = dec(t, "period_expense")
        when (tf.getString("kind")) {
            "revenue" -> {
                val rate = if (tf.has("rates")) d(tf.getJSONObject("rates").optString(st.optString("sector", "services"), "0.085"))
                    else d(tf.getString("rate"))
                return money(revenue.multiply(rate))
            }
            "distributed" -> return d("0")
        }
        if (tf.has("zero_below_revenue") && dec(t, "year_revenue") <= d(tf.getString("zero_below_revenue")))
            return d("0")                                 // ulga dla małych firm (np. ZEA do 3 mln AED przychodu)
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
        var tax = when (tf.getString("kind")) {
            "progressive" -> bracketed(tf.getJSONArray("brackets"), before, base)
            "small_revenue" -> base.multiply(
                if (dec(t, "year_revenue") <= d(tf.getString("limit"))) d(tf.getString("small_rate")) else d(tf.getString("rate")))
            else -> base.multiply(d(tf.getString("rate")))
        }
        val s = seat(c, st.optString("seat", "miasto"))
        if (s != null && d(s.getString("relief")).signum() > 0) tax = tax.multiply(BigDecimal.ONE.subtract(d(s.getString("relief"))))
        return money(tax)
    }

    internal fun periodInsurance(st: JSONObject, t: JSONObject): BigDecimal {
        val c = country(st)
        val ins = c.getJSONObject("insurance")
        val tf = taxes(c)[st.optString("tax_form", "")]
        if (st.optString("legal_form") != "jdg" || tf?.optBoolean("no_insurance", false) == true ||
            ins.getString("kind") !in listOf("profit", "profit_bands")) return d("0")
        val profit = dec(t, "period_revenue").subtract(dec(t, "period_expense"))
        if (profit.signum() <= 0) return d("0")
        if (ins.getString("kind") == "profit") return money(profit.multiply(d(ins.getString("rate"))))
        val before = dec(t, "year_ins_profit")
        t.put("year_ins_profit", plain(money(before.add(profit))))
        return money(bracketed(ins.getJSONArray("brackets"), before, profit))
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
            val insurance = periodInsurance(st, t)
            val due = periodTax(st, t)
            val interest = money(debt.multiply(DEBT_INTEREST))
            t.put("debt", plain(money(debt.add(interest).add(due).add(insurance))))
            t.put("last_tax", plain(due)).put("last_insurance", plain(insurance))
            t.put("period_hours", 0).put("period_revenue", "0").put("period_expense", "0")
            val c = country(st)
            val label = taxes(c)[st.optString("tax_form", "")]?.getString("label") ?: "podatek"
            event(st, "Rozliczenie podatku ($label): ${plain(due)} USD" +
                (if (insurance.signum() > 0) ", ${c.getJSONObject("insurance").getString("label")}: ${plain(insurance)} USD" else "") +
                (if (interest.signum() > 0) ", odsetki od zaległości ${plain(interest)} USD" else ""))
            if (t.getInt("year_hours") >= TAX_YEAR) {
                t.put("year_hours", 0).put("year_revenue", "0").put("year_profit", "0").put("year_ins_profit", "0")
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
        if (st.optString("legal_form") == "sp_zoo") money(amount.multiply(d(country(st).getString("dividend_tax")))) else d("0")

    fun hasTaxDebt(st: JSONObject): Boolean = dec(st.optJSONObject("tax"), "debt").signum() > 0

    fun openObligations(st: JSONObject): List<String> = list(st).filter { it.getString("status") != "done" }.map { it.getString("label") }

    // ------------------------------------------------------------------ decyzje gracza

    fun act(st: JSONObject, op: String, body: JSONObject): BigDecimal {
        val c = country(st)
        when (op) {
            "amend" -> {
                val text = body.optString("description", "").trim()
                if (len(text) > 500) throw Error("Opis może mieć maksymalnie 500 znaków")
                val step = list(st).firstOrNull { it.getString("status") == "notice" } ?: throw Error("Nie ma wezwania do uzupełnienia")
                if (len(text) < KRS_MIN_DESCRIPTION) throw Error("Opis działalności musi mieć co najmniej $KRS_MIN_DESCRIPTION znaków")
                st.put("description", text)
                step.put("status", "in_progress").put("hours_left", 2)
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
                if (st.optString("legal_form") !in p.getJSONArray("forms").strings() || st.optString("sector") !in p.getJSONArray("sectors").strings())
                    throw Error("${p.getString("label")} nie pasuje do tej firmy: ${p.getString("note")}")
                if (st.optInt("employees", 1) > p.getInt("max_employees"))
                    throw Error("${p.getString("label")} mieści ${p.getInt("max_employees")} osób – najpierw zmniejsz zatrudnienie")
                st.put("premises", new)
                val fee = money(rent(c, st.optString("seat", "miasto"), new).multiply(BigDecimal(LEASE_DEPOSIT_HOURS)))
                event(st, "Przeprowadzka: ${p.getString("label")} (kaucja i przeprowadzka ${plain(fee)} USD)")
                return fee
            }
            "tax_form" -> {
                val new = body.optString("tax_form", "")
                val f = taxes(c)[new]
                if (f == null || st.optString("legal_form") !in f.getJSONArray("forms").strings())
                    throw Error("Ta forma opodatkowania nie jest dostępna dla tej formy prawnej w tym kraju")
                if (new == st.optString("tax_form")) throw Error("Firma już rozlicza się w tej formie")
                val yearHours = st.optJSONObject("tax")?.optInt("year_hours", 0) ?: 0
                if (yearHours >= TAX_PERIOD)
                    throw Error("Formę opodatkowania zmienisz na początku roku podatkowego (za ${TAX_YEAR - yearHours} h gry)")
                st.put("tax_form", new)
                event(st, "Nowa forma opodatkowania: ${f.getString("label")}")
                return d("0")
            }
        }
        throw Error("Nieznana operacja")
    }

    /** Kapitał zakładowy spółki w kraju firmy – tyle musi zostać w kasie po przekształceniu (np. GmbH 10 000 USD). */
    fun conversionCapital(st: JSONObject): Pair<BigDecimal, String> {
        val f = forms(country(st)).getJSONObject("sp_zoo")
        return d(f.getString("min_capital")) to f.getString("label")
    }

    fun onConverted(st: JSONObject) {
        val c = country(st)
        st.put("tax_form", forms(c).getJSONObject("sp_zoo").getString("tax"))
        val u = c.optJSONObject("ubo")
        val arr = st.optJSONArray("formalities") ?: JSONArray().also { st.put("formalities", it) }
        if (u != null && list(st).none { it.getString("id") == u.getString("id") }) {
            arr.put(JSONObject().put("id", u.getString("id")).put("label", u.getString("label")).put("hours_left", 1).put("fee", "0")
                .put("after", JSONArray()).put("required", false).put("court_check", false).put("status", "todo")
                .put("note", "Zgłoś beneficjenta w ciągu ${u.getInt("deadline")} h gry").put("deadline", u.getInt("deadline")))
        }
    }

    fun view(st: JSONObject): JSONObject {
        val c = country(st)
        val (rentH, insH) = fixedHour(st)
        val t = st.optJSONObject("tax") ?: tax0()
        val m = modifiers(st)
        val yearHours = t.optInt("year_hours", 0)
        val jdg = st.optString("legal_form") == "jdg"
        val s = seat(c, st.optString("seat", "miasto")) ?: seat(c, "miasto")!!
        val obligations = JSONArray()
        list(st).forEach {
            obligations.put(JSONObject().put("id", it.getString("id")).put("label", it.getString("label"))
                .put("status", it.getString("status")).put("hours_left", it.getInt("hours_left")).put("fee", it.getString("fee"))
                .put("note", it.getString("note")).put("deadline", it.getInt("deadline")).put("required", it.getBoolean("required")))
        }
        return JSONObject()
            .put("country", c.getString("id")).put("country_label", c.getString("label")).put("country_flag", c.getString("flag"))
            .put("seat_label", s.getString("label"))
            .put("premises_label", (PREMISES[st.optString("premises")] ?: PREMISES.getValue("biuro")).getString("label"))
            .put("tax_label", taxes(c)[st.optString("tax_form")]?.getString("label") ?: "")
            .put("contract_label", contracts(c)[st.optString("contract")]?.getString("label") ?: "")
            .put("rent_hour", plain(rentH))
            .put("insurance_label", if (jdg) c.getJSONObject("insurance").getString("label") else "")
            .put("insurance_hour", plain(insH)).put("fixed_hour", plain(rentH.add(insH)))
            .put("wage_mult", plain(m.wage)).put("demand_mult", plain(m.demand)).put("max_employees", m.maxEmployees)
            .put("tax_debt", plain(dec(t, "debt"))).put("tax_paid_total", plain(dec(t, "paid_total")))
            .put("tax_last", plain(dec(t, "last_tax"))).put("tax_last_insurance", plain(dec(t, "last_insurance")))
            .put("tax_loss_carry", plain(dec(t, "loss_carry")))
            .put("tax_next_in", TAX_PERIOD - t.optInt("period_hours", 0))
            .put("tax_period_profit", plain(money(dec(t, "period_revenue").subtract(dec(t, "period_expense")))))
            .put("tax_year_left", TAX_YEAR - yearHours).put("tax_change_open", yearHours < TAX_PERIOD)
            .put("tax_periods_overdue", t.optInt("periods_overdue", 0))
            .put("withdraw_tax_rate", if (!jdg) c.getString("dividend_tax") else "0")
            .put("registration_eta", if (st.optString("stage") == "REGISTERING") registrationHoursLeft(st) else 0)
            .put("obligations", obligations)
    }

    fun options(): JSONObject {
        val countries = JSONArray()
        for (c in COUNTRY_LIST) {
            val formsJson = JSONArray()
            FORM_IDS.forEach { k ->
                val f = forms(c).getJSONObject(k)
                formsJson.put(JSONObject().put("id", k).put("label", f.getString("label")).put("min_capital", f.getString("min_capital"))
                    .put("note", f.getString("note")).put("tax", f.getString("tax")))
            }
            val taxesJson = JSONArray()
            c.getJSONArray("taxes").objs().forEach { t ->
                taxesJson.put(JSONObject().put("id", t.getString("id")).put("label", t.getString("label")).put("note", t.getString("note"))
                    .put("forms", JSONArray(t.getJSONArray("forms").strings())))
            }
            val contractsJson = JSONArray()
            c.getJSONArray("contracts").objs().forEach { k ->
                val stepsObj = k.getJSONObject("steps")
                var fee = d("0")
                var hours = 0
                stepsObj.keys().forEach { id ->
                    val v = stepsObj.getJSONObject(id)
                    fee = fee.add(d(v.getString("fee")))
                    hours += v.getInt("hours")
                }
                contractsJson.put(JSONObject().put("id", k.getString("id")).put("label", k.getString("label"))
                    .put("note", k.getString("note")).put("fee", plain(fee)).put("hours", hours))
            }
            val u = c.optJSONObject("ubo")
            val ins = c.getJSONObject("insurance")
            countries.put(JSONObject().put("id", c.getString("id")).put("label", c.getString("label")).put("flag", c.getString("flag"))
                .put("region", c.getString("region")).put("note", c.getString("note")).put("wage", c.getString("wage")).put("rent", c.getString("rent"))
                .put("demand", c.getString("demand")).put("forms", formsJson).put("seats", JSONArray(seats(c)))
                .put("tax_forms", taxesJson).put("contracts", contractsJson)
                .put("insurance", JSONObject().put("label", ins.getString("label")).put("note", ins.getString("note")))
                .put("ubo", if (u != null) JSONObject().put("register", u.getString("register")).put("deadline", u.getInt("deadline"))
                    .put("fine", u.getString("fine")) else JSONObject.NULL)
                .put("dividend_tax", c.getString("dividend_tax")).put("dividend_label", c.getString("dividend_label")))
        }
        return JSONObject().put("countries", countries).put("premises", JSONArray(DATA.getJSONArray("premises").toString()))
    }

    private val SAMPLE_LIMIT = d("1000000000")

    /**
     * Ten sam biznes w każdym kraju: opłaty, czas rejestracji, koszty stałe roku i podatek od przykładowego roku
     * (jak founding.compare na serwerze).
     */
    fun compare(body: JSONObject): JSONArray {
        val revenue: BigDecimal
        val expense: BigDecimal
        try {
            revenue = pyDecimal(str(body, "sample_revenue", "30000")) ?: throw Error("Przykładowy przychód i koszt: od 0 do 1 000 000 000 USD")
            expense = pyDecimal(str(body, "sample_expense", "20000")) ?: throw Error("Przykładowy przychód i koszt: od 0 do 1 000 000 000 USD")
        } catch (_: NumberFormatException) { throw Error("Nieprawidłowy przykładowy przychód lub koszt") }
        for (v in listOf(revenue, expense))
            if (v.signum() < 0 || v > SAMPLE_LIMIT) throw Error("Przykładowy przychód i koszt: od 0 do 1 000 000 000 USD")
        val rev = money(revenue)
        val exp = money(expense)
        val out = JSONArray()
        for (c in COUNTRY_LIST) {
            val form = choice(body, "legal_form", "jdg")
            val b = JSONObject().put("name", "Porównanie").put("description", str(body, "description")).put("country", c.getString("id"))
                .put("sector", choice(body, "sector", "services")).put("legal_form", form)
                .put("premises", choice(body, "premises", "biuro")).put("seat", choice(body, "seat", "miasto"))
            if (form in FORM_IDS) {
                if (seat(c, b.getString("seat")) == null) b.put("seat", "miasto")
                b.put("capital", forms(c).getJSONObject(form).getString("min_capital"))
            }
            val row = JSONObject().put("country", c.getString("id")).put("country_label", c.getString("label"))
                .put("flag", c.getString("flag")).put("region", c.getString("region"))
            val app = try { validate(b) } catch (e: Error) { out.put(row.put("error", e.message)); continue }
            val pv = preview(app)
            val st = JSONObject().put("country", c.getString("id")).put("sector", app.sector).put("legal_form", form)
                .put("seat", app.seat).put("tax_form", app.taxForm)
            val t = tax0().put("period_revenue", plain(rev)).put("period_expense", plain(exp)).put("year_revenue", plain(rev))
            val insurance = periodInsurance(st, t)
            val tax = periodTax(st, t)
            val fixed = money(d(pv.getString("rent_hour")).add(d(pv.getString("insurance_hour"))).multiply(BigDecimal(TAX_YEAR)))
            val u = c.optJSONObject("ubo")
            out.put(row.put("legal_label", forms(c).getJSONObject(form).getString("label"))
                .put("min_capital", forms(c).getJSONObject(form).getString("min_capital"))
                .put("fees", pv.getString("fees")).put("hours", pv.getInt("hours")).put("rent_hour", pv.getString("rent_hour"))
                .put("insurance_hour", pv.getString("insurance_hour")).put("insurance_label", pv.getString("insurance_label"))
                .put("wage_mult", pv.getString("wage_mult")).put("demand_mult", pv.getString("demand_mult"))
                .put("tax_label", pv.getString("tax_label")).put("sample_tax", plain(tax)).put("sample_insurance", plain(insurance))
                .put("fixed_year", plain(fixed))
                .put("first_year", plain(money(d(pv.getString("fees")).add(fixed).add(tax).add(insurance))))
                .put("withdraw_tax", if (form == "sp_zoo") c.getString("dividend_tax") else "0")
                .put("dividend_label", pv.getString("dividend_label"))
                .put("ubo", if (u != null && form == "sp_zoo") u.getString("register") else ""))
        }
        return out
    }
}
