package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.min
import java.util.Random

/**
 * Tryb offline: symulowany rynek z botami. Boty to zwykli uczestnicy - składają zlecenia przez TEN SAM silnik,
 * a transakcje powstają wyłącznie z dopasowania zleceń (nikt nie rysuje świec ani nie ustawia ceny).
 *  - maker-boty stawiają drabinki zleceń kupna/sprzedaży wokół ostatniej ceny,
 *  - trader-boty wysyłają zlecenia market o różnej wielkości (zdarzają się duże).
 */
class OfflineMarket(
    seed: Long = System.nanoTime(),
    restoredState: JSONObject? = null,
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val consumerSpendRatePerHour: BigDecimal = BigDecimal("0.00001"),
    householdSpendRatePerHour: BigDecimal? = null,
) {
    /**
     * Gospodarstwa domowe wydają co godzinę część dochodów (pensje, zapłaty od firm) na zakupy.
     * Dzięki temu pieniądz krąży: firma płaci koszty → gospodarstwa → zakupy → przychód firm.
     * Gdy wydatki konsumentów są wyłączone (testy), gospodarstwa również nie wydają.
     */
    private val householdRatePerHour: BigDecimal = householdSpendRatePerHour
        ?: if (consumerSpendRatePerHour.signum() > 0) BigDecimal("0.05") else BigDecimal.ZERO

    val engine = LocalEngine()
    val rnd = Random(seed)
    val playerId: Int
    private val makers = ArrayList<Int>()
    private val traders = ArrayList<Int>()
    private val refPrices = LinkedHashMap<String, BigDecimal>()
    private val companyDevelopment = LinkedHashMap<String, JSONObject>()
    private val privateBusinesses = LinkedHashMap<String, JSONObject>()
    private var privateBusinessSeq = 0
    private var simNow = wallClock()
    /** Pula popytu finansowana z opłat, wydatków botów i kosztów firm. */
    private var economyPool = BigDecimal.ZERO
    /** Dochody gospodarstw domowych, wydawane stopniowo; nie są natychmiastowym popytem. */
    private var householdPool = BigDecimal.ZERO
    /** Skarb państwa: opłaty i podatki nie są popytem klientów. */
    private var governmentTreasury = BigDecimal.ZERO
    /** Rynek hurtowy towarów (ceny z popytu i podaży). Musi powstać przed blokiem init. */
    private val commodities = CommodityMarket()
    private class GiantSpec(
        val symbol: String, val name: String, val description: String,
        val plan: List<Pair<String, Int>>, val links: List<Pair<Int, Int>>,
        val cash: String, val stock: Map<String, Double>,
    )
    /** Fikcyjne odpowiedniki gigantów łańcucha półprzewodników i przemysłu. */
    private val giants = listOf(
        GiantSpec("FERR", "Ferrum Steelworks", "Kopalnie rudy i huty; główny dostawca stali.",
            listOf("ore_mine" to 3, "smelter" to 2), listOf(0 to 1), "80000", mapOf("steel" to 40.0)),
        GiantSpec("SLCA", "Sileca Semiconductors", "Krzem i chipy logiczne dla przemysłu.",
            listOf("silicon_pit" to 3, "chip_fab" to 2), listOf(0 to 1), "90000", mapOf("chips" to 40.0)),
        GiantSpec("LTHV", "Lithova Systems", "Jedyny producent maszyn litograficznych EUV na świecie.",
            listOf("power_plant" to 1, "litho_factory" to 1), listOf(0 to 1), "300000", mapOf("litho" to 0.05, "steel" to 30.0, "chips" to 20.0, "oil" to 60.0)),
        GiantSpec("FRMS", "Formosa Foundry", "Kontraktowa odlewnia wafli 3 nm; zależna od maszyn Lithova.",
            listOf("silicon_pit" to 3, "silicon_pit" to 3, "foundry" to 2), listOf(0 to 2, 1 to 2), "350000", mapOf("litho" to 0.2, "wafers" to 30.0)),
        GiantSpec("NRVA", "Nerovia", "Akceleratory AI dla centrów danych; bez wafli Formosy staje.",
            listOf("gpu_lab" to 2, "store" to 2), listOf(0 to 1), "250000", mapOf("wafers" to 20.0)),
    )
    private val giantSymbols = giants.map { it.symbol }.toSet()
    private val contracts = ArrayList<JSONObject>()
    private var contractSeq = 0
    private var lastEconomyTick = simNow

    private class Seed(val symbol: String, val name: String, val supply: String, val price: String)

    private val starterSeeds = listOf(
        Seed("BTC", "Bitcoin (symulacja)", "1000", "65000"),
        Seed("ETH", "Ethereum (symulacja)", "10000", "3200"),
        Seed("NVDA", "NVIDIA (symulacja)", "100000", "140"),
        Seed("AAPL", "Apple (symulacja)", "100000", "230"),
        Seed("MSFT", "Microsoft (symulacja)", "100000", "425"),
        Seed("GOOGL", "Alphabet (symulacja)", "100000", "175"),
        Seed("AMZN", "Amazon (symulacja)", "100000", "185"),
        Seed("META", "Meta Platforms (symulacja)", "100000", "520"),
        Seed("TSLA", "Tesla (symulacja)", "100000", "250"),
        Seed("AMD", "AMD (symulacja)", "100000", "160"),
        Seed("VXC", "VirtualCoin (kopany)", "21000", "40"),
        Seed("FERR", "Ferrum Steelworks", "4000", "22"),
        Seed("SLCA", "Sileca Semiconductors", "3500", "45"),
        Seed("LTHV", "Lithova Systems", "500", "680"),
        Seed("FRMS", "Formosa Foundry", "2400", "180"),
        Seed("NRVA", "Nerovia", "9500", "140"),
        Seed("INTC", "Intel (symulacja)", "100000", "30"),
        Seed("JPM", "JPMorgan Chase (symulacja)", "100000", "225"),
        Seed("KO", "Coca-Cola (symulacja)", "100000", "63"),
        Seed("DIS", "Disney (symulacja)", "100000", "105"),
        Seed("NFLX", "Netflix (symulacja)", "100000", "900"),
        Seed("ORCL", "Oracle (symulacja)", "100000", "170"),
    )

    /** Dodaje brakujące instrumenty bez wyzerowania istniejącego portfela i historii. */
    private fun ensureStarterAssets(): List<String> {
        val added = ArrayList<String>()
        for (seed in starterSeeds) {
            if (engine.assets.containsKey(seed.symbol)) continue
            val supply = BigDecimal(seed.supply)
            val reference = BigDecimal(seed.price)
            engine.createAsset(null, seed.symbol, seed.name,
                "Aktywo startowe (symulacja z botami)", supply, reference)
            refPrices[seed.symbol] = reference
            val makerShare = supply.multiply(BigDecimal("0.4"))
            val traderShare = supply.multiply(BigDecimal("0.2"))
                .divide(BigDecimal(traders.size), 8, RoundingMode.DOWN)
            makers.forEach { engine.grantAsset(it, seed.symbol, makerShare) }
            traders.forEach { engine.grantAsset(it, seed.symbol, traderShare) }
            added.add(seed.symbol)
        }
        return added
    }

    init {
        if (restoredState == null) {
            playerId = engine.createAccount("Gracz", false, BigDecimal("10000")).id
        listOf("MM-Alfa", "MM-Beta").forEach { makers.add(engine.createAccount(it, true, BigDecimal("5000000")).id) }
        listOf("Kuba", "Ola", "Wieloryb", "Marek").forEach { traders.add(engine.createAccount(it, true, BigDecimal("1000000")).id) }
        ensureStarterAssets()
        ensureGiants()
        warmUp(WARMUP_STEPS)
        ensureTradeHistory()
        lastEconomyTick = simNow
        syncClock()
        } else {
            require(restoredState.optInt("version") == 1) {
                "Nieobsługiwana wersja zapisu offline"
            }

            // Stare wersje przyspieszały zegar gry; przesuwamy ich oś czasu bez zmiany odstępów.
            val savedClock = restoredState.optLong("simNow", 0L)
            val drift = savedClock - wallClock()
            if (restoredState.has("simNow") && drift > MAX_CLOCK_DRIFT_MS) {
                rebaseSnapshotTimes(restoredState, drift)
            }

            engine.restore(restoredState.getJSONObject("engine"))
            playerId = restoredState.getInt("playerId")

            val makerRows = restoredState.getJSONArray("makers")
            for (i in 0 until makerRows.length()) makers.add(makerRows.getInt(i))

            val traderRows = restoredState.getJSONArray("traders")
            for (i in 0 until traderRows.length()) traders.add(traderRows.getInt(i))
            // Migracja starszych zapisów: zachowaj konto, jeśli istnieje, lub utwórz czwarty profil.
            if (traders.size < 4) {
                val analyst = engine.accounts.values.firstOrNull { it.isBot && it.name == "Marek" }
                val analystId = analyst?.id ?: engine.createAccount("Marek", true, BigDecimal("1000000")).id
                traders.add(analystId)
            }

            val refs = restoredState.getJSONObject("refPrices")
            val keys = refs.keys()

            while (keys.hasNext()) {
                val symbol = keys.next()
                refPrices[symbol] = BigDecimal(refs.getString(symbol))
            }

            simNow = restoredState.optLong("simNow", wallClock())
            engine.clock = { simNow }

            require(makers.isNotEmpty() && traders.isNotEmpty() && refPrices.isNotEmpty()) {
                "Zapis offline nie zawiera konfiguracji botów"
            }
            val savedDevelopment = restoredState.optJSONObject("companyDevelopment")
            if (savedDevelopment != null) {
                val keys = savedDevelopment.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    companyDevelopment[key] = savedDevelopment.getJSONObject(key)
                }
            }
            val savedPrivate = restoredState.optJSONObject("privateBusinesses")
            if (savedPrivate != null) {
                val keys = savedPrivate.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    privateBusinesses[key] = savedPrivate.getJSONObject(key)
                }
            }
            privateBusinessSeq = restoredState.optInt("privateBusinessSeq", privateBusinesses.size)
            commodities.load(restoredState.optJSONObject("commodities"))
            restoredState.optJSONArray("contracts")?.let { arr -> for (i in 0 until arr.length()) contracts.add(arr.getJSONObject(i)) }
            contractSeq = restoredState.optInt("contractSeq", contracts.size)
            economyPool = restoredState.optString("economyPool", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
            householdPool = restoredState.optString("householdPool", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
            governmentTreasury = restoredState.optString("governmentTreasury", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO
            lastEconomyTick = if (restoredState.has("lastEconomyTick")) {
                restoredState.getLong("lastEconomyTick")
            } else {
                companyDevelopment.values.maxOfOrNull { it.optLong("last_settlement", simNow) } ?: simNow
            }
            // Wycofaj stare oferty oparte na sztucznej cenie 10 USD.
            dropLegacyUserReferencePrices()
            val added = ensureStarterAssets()
            ensureGiants()
            added.forEach { symbol ->
                makers.forEach { requote(it, symbol) }
                repeat(10) { traderAction(symbol, alwaysAct = true) }
            }
            syncClock()
            settleEconomy()
        }
    }

    /** Stan do trwałego zapisu na telefonie. */
    @Synchronized
    fun snapshot(): JSONObject {
        val makerRows = JSONArray()
        makers.forEach { makerRows.put(it) }

        val traderRows = JSONArray()
        traders.forEach { traderRows.put(it) }

        val refs = JSONObject()
        refPrices.forEach { (symbol, price) ->
            refs.put(symbol, price.toPlainString())
        }
        val development = JSONObject()
        companyDevelopment.forEach { (symbol, state) -> development.put(symbol, state) }
        val privateRows = JSONObject()
        privateBusinesses.forEach { (id, state) -> privateRows.put(id, state) }

        return JSONObject()
            .put("version", 1)
            .put("playerId", playerId)
            .put("makers", makerRows)
            .put("traders", traderRows)
            .put("refPrices", refs)
            .put("simNow", simNow)
            .put("lastEconomyTick", lastEconomyTick)
            .put("economyPool", economyPool.toPlainString())
            .put("householdPool", householdPool.toPlainString())
            .put("governmentTreasury", governmentTreasury.toPlainString())
            .put("savedAt", wallClock())
            .put("companyDevelopment", development)
            .put("privateBusinesses", privateRows)
            .put("privateBusinessSeq", privateBusinessSeq)
            .put("commodities", commodities.toJson())
            .put("contracts", JSONArray().also { a -> contracts.forEach { a.put(it) } })
            .put("contractSeq", contractSeq)
            .put("engine", engine.snapshot())
    }

    /** Symulowana historia: boty handlują "w przyspieszonym czasie", żeby wykres nie był pusty po starcie. */
    private fun warmUp(steps: Int) {
        val stepMs = 20_000L
        simNow = wallClock() - steps * stepMs
        engine.clock = { simNow }
        refPrices.keys.forEach { sym -> makers.forEach { requote(it, sym) } }
        repeat(steps) { step(stepMs) }
        engine.clock = { simNow }
    }

    private fun companyState(symbol: String): JSONObject {
        val state = companyDevelopment.getOrPut(symbol) {
            JSONObject().put("office_level", 0).put("research_level", 0)
                .put("marketing_level", 0).put("production_level", 0).put("logistics_level", 0)
                .put("invested", "0").put("cash", "0").put("revenue_total", "0")
                .put("expense_total", "0").put("dividends_total", "0")
                .put("last_revenue", "0").put("last_expense", "0")
                .put("employees", 3).put("reputation", 50.0).put("customers", 0)
                .put("last_settlement", simNow)
        }
        // Migracja zapisów offline z wcześniejszej wersji, bez kasowania portfela ani historii.
        if (!state.has("production_level")) state.put("production_level", 0)
        if (!state.has("logistics_level")) state.put("logistics_level", 0)
        if (!state.has("employees")) state.put("employees", 3)
        if (!state.has("cash")) state.put("cash", "0")
        if (!state.has("revenue_total")) state.put("revenue_total", "0")
        if (!state.has("expense_total")) state.put("expense_total", "0")
        if (!state.has("dividends_total")) state.put("dividends_total", "0")
        if (!state.has("last_revenue")) state.put("last_revenue", "0")
        if (!state.has("last_expense")) state.put("last_expense", "0")
        if (!state.has("reputation")) state.put("reputation", 50.0)
        if (!state.has("customers")) state.put("customers", 0)
        if (!state.has("last_settlement")) state.put("last_settlement", simNow)
        return state
    }

    private fun stateDecimal(state: JSONObject, key: String): BigDecimal =
        state.optString(key, "0").toBigDecimalOrNull() ?: BigDecimal.ZERO

    private fun companyHourlyRates(state: JSONObject): Pair<BigDecimal, BigDecimal> {
        val office = state.optInt("office_level")
        val research = state.optInt("research_level")
        val marketing = state.optInt("marketing_level")
        val production = state.optInt("production_level")
        val logistics = state.optInt("logistics_level")
        val employees = state.optInt("employees", 3).coerceAtLeast(1)
        val reputation = state.optDouble("reputation", 50.0).coerceIn(0.0, 100.0)
        val productivity = BigDecimal.ONE
            .add(BigDecimal(office).multiply(BigDecimal("0.035")))
            .add(BigDecimal(research).multiply(BigDecimal("0.09")))
            .add(BigDecimal(production).multiply(BigDecimal("0.16")))
            .add(BigDecimal(logistics).multiply(BigDecimal("0.06")))
        val demand = BigDecimal.ONE.add(BigDecimal(marketing).multiply(BigDecimal("0.11")))
            .add(BigDecimal.valueOf((reputation - 50.0) / 1000.0))
        val revenue = (BigDecimal("10").add(BigDecimal(employees).multiply(BigDecimal("1.4")))
            .add(BigDecimal(production).multiply(BigDecimal("5")))
            .add(BigDecimal(research).multiply(BigDecimal("1.8"))))
            .multiply(productivity).multiply(demand).setScale(2, RoundingMode.HALF_UP)
        val sector = when (state.optString("sector", "general")) {
            "technology" -> BigDecimal("1.16")
            "industry" -> BigDecimal("1.04")
            "consumer" -> BigDecimal("1.08")
            "food" -> BigDecimal("0.98")
            "services" -> BigDecimal("1.10")
            else -> BigDecimal.ONE
        }
        val costs = (BigDecimal(employees).multiply(BigDecimal("1.1"))
            .add(BigDecimal(office).multiply(BigDecimal("1.3")))
            .add(BigDecimal(research).multiply(BigDecimal("2.2")))
            .add(BigDecimal(marketing).multiply(BigDecimal("1.5")))
            .add(BigDecimal(production).multiply(BigDecimal("2.5")))
            .add(BigDecimal(logistics).multiply(BigDecimal("1.4")))
            .add(BigDecimal("2")))
            .multiply(if (state.optString("sector") == "industry") BigDecimal("1.08") else BigDecimal.ONE)
            .setScale(2, RoundingMode.HALF_UP)
        return Pair(revenue.multiply(sector).setScale(2, RoundingMode.HALF_UP), costs)
    }


    private fun privateBusinessFinancialsEligible(state: JSONObject): Boolean {
        return state.optString("legal_form") == "sp_zoo" &&
            stateDecimal(state, "revenue_total") >= IPO_MIN_REVENUE &&
            stateDecimal(state, "revenue_total").subtract(stateDecimal(state, "expense_total")) >= IPO_MIN_PROFIT &&
            stateDecimal(state, "cash") >= IPO_MIN_CASH &&
            state.optDouble("reputation", 0.0) >= 45.0
    }

    private fun privateBusinessEligible(state: JSONObject): Boolean {
        return state.optString("stage") == "OPERATING" &&
            state.optInt("operating_hours") >= IPO_MIN_OPERATING_HOURS &&
            privateBusinessFinancialsEligible(state) &&
            state.optString("ipo_status", "PRIVATE") != "REVIEW" &&
            state.optString("ipo_status", "PRIVATE") != "PUBLIC"
    }

    private fun privateBusinessPayload(id: String, state: JSONObject): JSONObject {
        val (revenue, costs) = companyHourlyRates(state)
        val stage = state.optString("stage", "REGISTERING")
        val office = state.optInt("office_level")
        val research = state.optInt("research_level")
        val marketing = state.optInt("marketing_level")
        val production = state.optInt("production_level")
        val logistics = state.optInt("logistics_level")
        val levels = office + research + marketing + production + logistics
        fun next(level: Int) = if (level >= 10) 0L else 500L * (level + 1) * (level + 1)
        return JSONObject(state.toString())
            .put("business_id", id)
            .put("symbol", id)
            .put("company_level", 1 + levels)
            .put("development_index", 100 + office * 18 + research * 28 + marketing * 22 + production * 32 + logistics * 16)
            .put("hourly_revenue", revenue.toPlainString())
            .put("hourly_expenses", costs.toPlainString())
            .put("hourly_profit", revenue.subtract(costs).toPlainString())
            .put("product_quality", (40 + research * 4 + production * 6).coerceAtMost(100))
            .put("registration_hours_left", state.optInt("registration_hours"))
            .put("operating_hours", state.optInt("operating_hours"))
            .put("ipo_hours_left", state.optInt("ipo_review_hours"))
            .put("ipo_eligible", privateBusinessEligible(state))
            .put("can_convert_to_sp_zoo", state.optString("legal_form") == "jdg")
            .put("next_costs", JSONObject().put("office", next(office)).put("research", next(research))
                .put("marketing", next(marketing)).put("production", next(production)).put("logistics", next(logistics)))
            .put("max_level", 10)
            .put("max_employees", 200)
            .put("stage", stage)
    }

    @Synchronized
    fun listPrivateCompanies(): JSONArray {
        val out = JSONArray()
        privateBusinesses.entries
            .filter { it.value.optInt("owner_id", -1) == playerId }
            .sortedBy { it.value.optLong("registered_at") }
            .forEach { (id, state) -> out.put(privateBusinessPayload(id, state)) }
        return out
    }

    @Synchronized
    fun foundPrivateCompany(
        rawName: String,
        rawDescription: String,
        sector: String,
        legalForm: String,
        capital: BigDecimal,
        ownerId: Int = playerId,
    ): JSONObject {
        val name = rawName.trim()
        val description = rawDescription.trim()
        if (name.length !in 3..60) throw EngineError("Nazwa firmy musi mieć 3–60 znaków")
        if (description.length > 500) throw EngineError("Opis może mieć maksymalnie 500 znaków")
        if (sector !in setOf("technology", "industry", "consumer", "food", "services"))
            throw EngineError("Nieznana branża firmy")
        if (legalForm !in setOf("jdg", "sp_zoo")) throw EngineError("Wybierz JDG albo spółkę z o.o.")
        if (capital.scale().coerceAtLeast(0) > 2 || capital.signum() <= 0 || capital > BigDecimal("1000000000"))
            throw EngineError("Kapitał startowy musi wynosić od 0,01 do 1 000 000 000 USD")
        val minimum = if (legalForm == "sp_zoo") BigDecimal("5000") else BigDecimal("1500")
        val fee = if (legalForm == "sp_zoo") BigDecimal("400") else BigDecimal("150")
        if (capital < minimum) throw EngineError("Minimalny kapitał dla tej formy działalności to $minimum USD")
        val account = engine.accounts[ownerId] ?: throw EngineError("Konto właściciela nie istnieje")
        val ownedPrivate = privateBusinesses.values.count { it.optInt("owner_id", -1) == ownerId }
        val ownedPublic = engine.assets.values.count { it.creatorId == ownerId }
        val maxCompanies = if (account.isBot) 3 else 5
        if (ownedPrivate + ownedPublic >= maxCompanies)
            throw EngineError("Limit firm tego właściciela został wykorzystany")

        val total = capital.add(fee)
        if (account.bal(LocalEngine.USD).available < total)
            throw EngineError("Potrzebujesz $total USD na kapitał startowy i rejestrację")
        engine.spendUsd(ownerId, total)
        governmentTreasury = governmentTreasury.add(fee)

        val id = "BIZ-${++privateBusinessSeq}"
        val employees = if (legalForm == "sp_zoo") 2 else 1
        val state = JSONObject()
            .put("name", name)
            .put("description", description)
            .put("owner_id", ownerId)
            .put("owner_name", account.name)
            .put("sector", sector)
            .put("legal_form", legalForm)
            .put("stage", "REGISTERING")
            .put("ipo_status", "PRIVATE")
            .put("registered_at", simNow)
            .put("registration_hours", REGISTRATION_HOURS)
            .put("operating_since", 0L)
            .put("operating_hours", 0)
            .put("ipo_review_hours", 0)
            .put("ipo_due_at", 0L)
            .put("ipo_symbol", "")
            .put("ipo_supply", "")
            .put("employees", employees)
            .put("office_level", 0)
            .put("research_level", 0)
            .put("marketing_level", 0)
            .put("production_level", 0)
            .put("logistics_level", 0)
            .put("invested", capital.toPlainString())
            .put("cash", capital.toPlainString())
            .put("revenue_total", "0")
            .put("expense_total", "0")
            .put("dividends_total", "0")
            .put("last_revenue", "0")
            .put("last_expense", "0")
            .put("reputation", 50.0)
            .put("customers", 0)
            .put("last_settlement", simNow)
        privateBusinesses[id] = state
        return privateBusinessPayload(id, state)
    }

    private fun privateBusinessForOwner(id: String, ownerId: Int): JSONObject {
        val state = privateBusinesses[id] ?: throw EngineError("Nie znaleziono prywatnej firmy")
        if (state.optInt("owner_id", -1) != ownerId) throw EngineError("Nie jesteś właścicielem firmy")
        if (state.optString("stage") != "OPERATING")
            throw EngineError("Firma musi zakończyć rejestrację i procesy formalne, zanim zmienisz jej strukturę")
        return state
    }

    private fun upgradePrivateBusiness(id: String, ownerId: Int, branch: String): JSONObject {
        if (branch !in listOf("office", "research", "marketing", "production", "logistics"))
            throw EngineError("Nieznany dział rozwoju")
        val state = privateBusinessForOwner(id, ownerId)
        val key = branch + "_level"
        val level = state.optInt(key)
        if (level >= 10) throw EngineError("Ten dział osiągnął maksymalny poziom")
        val cost = BigDecimal(500L * (level + 1) * (level + 1))
        val cash = stateDecimal(state, "cash")
        if (cash < cost) throw EngineError("Firma potrzebuje $cost USD na tę inwestycję")
        state.put(key, level + 1)
            .put("cash", cash.subtract(cost).toPlainString())
            .put("invested", stateDecimal(state, "invested").add(cost).toPlainString())
        householdPool = householdPool.add(cost)
        return privateBusinessPayload(id, state)
    }

    private fun fundPrivateBusiness(id: String, ownerId: Int, rawAmount: String): JSONObject {
        val state = privateBusinesses[id] ?: throw EngineError("Nie znaleziono prywatnej firmy")
        if (state.optInt("owner_id", -1) != ownerId) throw EngineError("Nie jesteś właścicielem firmy")
        val amount = rawAmount.toBigDecimalOrNull() ?: throw EngineError("Nieprawidłowa kwota")
        if (amount.signum() <= 0 || amount > BigDecimal("1000000000") ||
            amount.stripTrailingZeros().scale().coerceAtLeast(0) > 2)
            throw EngineError("Kwota musi wynosić od 0,01 do 1 000 000 000 USD i mieć maksymalnie 2 miejsca po przecinku")
        engine.spendUsd(ownerId, amount)
        state.put("cash", stateDecimal(state, "cash").add(amount).toPlainString())
            .put("invested", stateDecimal(state, "invested").add(amount).toPlainString())
        return privateBusinessPayload(id, state)
    }

    private fun managePrivateBusinessStaff(id: String, ownerId: Int, action: String, count: Int): JSONObject {
        val state = privateBusinessForOwner(id, ownerId)
        if (action !in listOf("hire", "fire") || count !in 1..20)
            throw EngineError("Nieprawidłowa operacja kadrowa")
        val employees = state.optInt("employees", 1)
        val cash = stateDecimal(state, "cash")
        if (action == "hire") {
            if (employees + count > 200) throw EngineError("Limit zatrudnienia to 200 osób")
            val fee = BigDecimal(count * 75)
            if (cash < fee) throw EngineError("Firma potrzebuje $fee USD na rekrutację")
            state.put("employees", employees + count).put("cash", cash.subtract(fee).toPlainString())
            householdPool = householdPool.add(fee)
        } else {
            if (employees - count < 1) throw EngineError("Firma musi mieć co najmniej jednego pracownika")
            val severance = BigDecimal(count * 35)
            if (cash < severance) throw EngineError("Firma potrzebuje $severance USD na odprawy")
            state.put("employees", employees - count).put("cash", cash.subtract(severance).toPlainString())
            householdPool = householdPool.add(severance)
        }
        return privateBusinessPayload(id, state)
    }

    @Synchronized
    fun convertPrivateCompany(id: String): JSONObject {
        val state = privateBusinessForOwner(id, playerId)
        if (state.optString("legal_form") != "jdg") throw EngineError("Firma ma już formę spółki z o.o.")
        if (stateDecimal(state, "cash") < CONVERSION_FEE)
            throw EngineError("Firma potrzebuje $CONVERSION_FEE USD na przekształcenie")
        state.put("cash", stateDecimal(state, "cash").subtract(CONVERSION_FEE).toPlainString())
            .put("stage", "CONVERTING")
            .put("registration_hours", CONVERSION_HOURS)
        governmentTreasury = governmentTreasury.add(CONVERSION_FEE)
        return privateBusinessPayload(id, state)
    }

    private fun submitPrivateIpo(id: String, ownerId: Int, rawSymbol: String, supply: BigDecimal): JSONObject {
        val state = privateBusinesses[id] ?: throw EngineError("Nie znaleziono prywatnej firmy")
        if (state.optInt("owner_id", -1) != ownerId) throw EngineError("Tylko właściciel może złożyć wniosek IPO")
        if (!privateBusinessEligible(state))
            throw EngineError("Firma nie spełnia jeszcze warunków IPO: potrzebuje historii działalności, przychodów, kapitału i dobrej reputacji")
        val ticker = rawSymbol.trim().uppercase()
        if (!Regex("[A-Z][A-Z0-9]{1,9}").matches(ticker) || ticker == LocalEngine.USD)
            throw EngineError("Ticker musi mieć 2–10 znaków A-Z/0-9")
        if (engine.assets.containsKey(ticker) || privateBusinesses.values.any {
                it !== state && it.optString("ipo_symbol").equals(ticker, ignoreCase = true) &&
                    it.optString("ipo_status") == "REVIEW"
            }) throw EngineError("Ticker jest już zajęty albo zarezerwowany")
        if (supply.signum() <= 0 || supply > BigDecimal("1000000000000") ||
            supply.stripTrailingZeros().scale().coerceAtLeast(0) > 4 ||
            supply.multiply(BigDecimal("0.25")).setScale(4, RoundingMode.DOWN).signum() <= 0)
            throw EngineError("Podaż akcji jest zbyt mała albo ma więcej niż 4 miejsca po przecinku")
        val cash = stateDecimal(state, "cash")
        if (cash < IPO_FEE) throw EngineError("Firma potrzebuje $IPO_FEE USD na przygotowanie debiutu")
        state.put("cash", cash.subtract(IPO_FEE).toPlainString())
            .put("ipo_symbol", ticker)
            .put("ipo_supply", supply.stripTrailingZeros().toPlainString())
            .put("ipo_status", "REVIEW")
            .put("stage", "IPO_REVIEW")
            .put("ipo_review_hours", IPO_REVIEW_HOURS)
            .put("ipo_due_at", simNow + IPO_REVIEW_HOURS * HOUR_MS)
        governmentTreasury = governmentTreasury.add(IPO_FEE)
        return privateBusinessPayload(id, state)
    }

    @Synchronized
    fun requestPrivateIpo(id: String, symbol: String, supply: BigDecimal): JSONObject =
        submitPrivateIpo(id, playerId, symbol, supply)

    private fun completePrivateIpo(id: String) {
        val state = privateBusinesses[id] ?: return
        val ownerId = state.optInt("owner_id", -1)
        val ticker = state.optString("ipo_symbol")
        val supply = state.optString("ipo_supply").toBigDecimalOrNull() ?: return
        if (!privateBusinessFinancialsEligible(state)) {
            state.put("stage", "OPERATING")
                .put("ipo_status", "REJECTED")
                .put("ipo_review_hours", 0)
                .put("ipo_due_at", 0L)
            return
        }
        try {
            engine.createAsset(ownerId, ticker, state.optString("name"), state.optString("description"), supply)
        } catch (_: Exception) {
            state.put("stage", "OPERATING")
                .put("ipo_status", "REJECTED")
                .put("ipo_review_hours", 0)
                .put("ipo_due_at", 0L)
            return
        }
        val estimatedValue = stateDecimal(state, "cash")
            .add(stateDecimal(state, "invested"))
            .add(stateDecimal(state, "revenue_total").multiply(BigDecimal("2")))
            .max(BigDecimal("1000"))
        val price = px(estimatedValue.divide(supply, 8, RoundingMode.HALF_UP).max(BigDecimal("0.01")))
        refPrices[ticker] = price

        // Rachunek emitenta przechowuje akcje oferty pierwotnej. Wpływy z ich sprzedaży
        // są potem przenoszone do kasy firmy, a nie do prywatnego portfela założyciela.
        val issuer = engine.createAccount("IPO-$ticker", false, BigDecimal.ZERO)
        val publicFloat = supply.multiply(BigDecimal("0.25")).setScale(4, RoundingMode.DOWN)
        engine.transferAsset(ownerId, issuer.id, ticker, publicFloat)

        val publicState = JSONObject(state.toString())
            .put("symbol", ticker)
            .put("ipo_completed", true)
            .put("ipo_status", "PUBLIC")
            .put("stage", "PUBLIC")
            .put("ipo_escrow_account_id", issuer.id)
            .put("ipo_capital_raised", "0")
            .put("public_since", simNow)
            .put("last_settlement", simNow)
        companyDevelopment[ticker] = publicState
        privateBusinesses.remove(id)
        // 25% akcji trafia do oferty pierwotnej, założyciel zachowuje 75%.
        try { engine.placeOrder(issuer.id, ticker, "sell", "limit", publicFloat, price) }
        catch (_: EngineError) { /* Spółka pozostaje notowana; niedoszły float nie cofa debiutu. */ }
        try {
            makers.forEach { requote(it, ticker) }
            repeat(8) { traderAction(ticker, alwaysAct = true) }
        } catch (_: Exception) {
            // Listing został zakończony. Problem płynności nie cofa debiutu.
        }
    }

    private fun botBusinessDecisions() {
        val prefixes = listOf("KUB", "OLA", "WIEL", "MRK")
        val names = listOf("Kuba Foods", "Ola Logistics", "Wieloryb Systems", "Marek Robotics")
        val sectors = listOf("food", "services", "industry", "technology")
        traders.forEachIndexed { index, botId ->
            val owned = privateBusinesses.filter { it.value.optInt("owner_id", -1) == botId }
            if (owned.isEmpty()) {
                val bot = engine.accounts[botId] ?: return@forEachIndexed
                if (bot.bal(LocalEngine.USD).available >= BigDecimal("6000") && rnd.nextDouble() < 0.025) {
                    try {
                        foundPrivateCompany(
                            names[index % names.size],
                            "Przedsiębiorstwo prowadzone autonomicznie przez ${bot.name}.",
                            sectors[index % sectors.size],
                            "sp_zoo",
                            BigDecimal("5500"),
                            botId,
                        )
                    } catch (_: EngineError) { }
                }
                return@forEachIndexed
            }

            owned.forEach { (id, state) ->
                if (state.optString("stage") != "OPERATING") return@forEach
                botBuildChain(state)
                val cash = stateDecimal(state, "cash")
                val chosen = when (state.optString("sector")) {
                    "technology" -> "research_level"
                    "industry" -> "production_level"
                    "consumer", "food" -> "marketing_level"
                    else -> "logistics_level"
                }
                val level = state.optInt(chosen)
                val cost = BigDecimal(500L * (level + 1) * (level + 1))
                if (cash > cost.add(BigDecimal("1500")) && level < 10 && rnd.nextDouble() < 0.08) {
                    state.put(chosen, level + 1)
                        .put("cash", cash.subtract(cost).toPlainString())
                        .put("invested", stateDecimal(state, "invested").add(cost).toPlainString())
                    householdPool = householdPool.add(cost)   // wykonawcy inwestycji
                } else if (cash > BigDecimal("8000") && state.optInt("employees") < 40 && rnd.nextDouble() < 0.05) {
                    state.put("employees", state.optInt("employees") + 1)
                        .put("cash", cash.subtract(BigDecimal("75")).toPlainString())
                    householdPool = householdPool.add(BigDecimal("75"))   // koszt rekrutacji
                }
                if (privateBusinessEligible(state) && rnd.nextDouble() < 0.05) {
                    val candidate = prefixes[index % prefixes.size] + (privateBusinessSeq + index + 1).toString()
                    try { submitPrivateIpo(id, botId, candidate.take(10), BigDecimal("1000000")) }
                    catch (_: EngineError) { }
                }
            }
        }
    }

    /**
     * Rozliczenie całej gospodarki co godzinę czasu gry. Przychód firm jest ograniczony
     * realną pulą wydatków uczestników, a nie samym upływem czasu.
     */
    private fun settleEconomy() {
        val elapsedHours = (simNow - lastEconomyTick) / HOUR_MS
        if (elapsedHours <= 0L) return
        val hours = elapsedHours.coerceAtMost(MAX_CATCHUP_HOURS)
        repeat(hours.toInt()) { economyHour() }
        // Nie nadrabiamy bez limitu długiej nieobecności; przesuwamy zegar do teraz.
        lastEconomyTick = if (elapsedHours > MAX_CATCHUP_HOURS) simNow else lastEconomyTick + hours * HOUR_MS
        companyDevelopment.values.forEach { it.put("last_settlement", lastEconomyTick) }
        privateBusinesses.values.forEach { it.put("last_settlement", lastEconomyTick) }
    }

    private fun economyHour() {
        // Rejestracja trwa kilka godzin symulacji. W tym czasie firma nie sprzedaje.
        privateBusinesses.values.toList().forEach { state ->
            if (state.optString("stage") == "REGISTERING" || state.optString("stage") == "CONVERTING") {
                val previousStage = state.optString("stage")
                val left = (state.optInt("registration_hours", REGISTRATION_HOURS) - 1).coerceAtLeast(0)
                state.put("registration_hours", left)
                if (left == 0) {
                    if (previousStage == "CONVERTING") state.put("legal_form", "sp_zoo")
                    state.put("stage", "OPERATING").put("operating_since", simNow)
                }
            }
        }

        // Popyt i przychody są dzielone między wszystkie działające firmy.
        val publicKeys = companyDevelopment.keys.map { "P:$it" }
        val privateKeys = privateBusinesses.filter {
            it.value.optString("stage") == "OPERATING" || it.value.optString("stage") == "IPO_REVIEW"
        }.keys.map { "B:$it" }
        val keys = publicKeys + privateKeys
        if (keys.isEmpty()) {
            botBusinessDecisions()
            return
        }

        if (consumerSpendRatePerHour.signum() > 0) {
            engine.accounts.values.toList().filter { it.isBot }.forEach { bot ->
                val spend = bot.bal(LocalEngine.USD).available
                    .multiply(consumerSpendRatePerHour).setScale(2, RoundingMode.DOWN)
                if (spend.signum() > 0) {
                    engine.spendUsd(bot.id, spend)
                    economyPool = economyPool.add(spend)
                }
            }
        }
        if (householdRatePerHour.signum() > 0) {
            val householdSpend = householdPool.multiply(householdRatePerHour).setScale(2, RoundingMode.DOWN)
            if (householdSpend.signum() > 0) {
                householdPool = householdPool.subtract(householdSpend)
                economyPool = economyPool.add(householdSpend)
            }
        }

        fun stateFor(key: String): JSONObject =
            if (key.startsWith("P:")) companyState(key.substring(2))
            else privateBusinesses[key.substring(2)] ?: JSONObject()

        val states = keys.associateWith { stateFor(it) }
        val capacities = states.mapValues { if (hasProduction(it.value)) BigDecimal.ZERO else companyHourlyRates(it.value).first }
        val totalCapacity = capacities.values.fold(BigDecimal.ZERO) { a, b -> a.add(b) }
        val demand = economyPool.max(BigDecimal.ZERO).min(totalCapacity)
        val revenues = keys.associateWith { key ->
            if (demand.signum() <= 0 || totalCapacity.signum() <= 0) BigDecimal.ZERO
            else demand.multiply(capacities.getValue(key)).divide(totalCapacity, 2, RoundingMode.DOWN)
        }
        economyPool = economyPool.subtract(revenues.values.fold(BigDecimal.ZERO) { a, b -> a.add(b) })

        keys.forEach { key ->
            val state = states.getValue(key)
            if (key.startsWith("P:")) {
                val issuerId = state.optInt("ipo_escrow_account_id", -1)
                val issuerCash = engine.accounts[issuerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO
                if (issuerCash.signum() > 0) {
                    engine.spendUsd(issuerId, issuerCash)
                    state.put("cash", stateDecimal(state, "cash").add(issuerCash).toPlainString())
                    state.put("ipo_capital_raised", stateDecimal(state, "ipo_capital_raised").add(issuerCash).toPlainString())
                }
            }
            val expectedCost = if (hasProduction(state)) BigDecimal.ZERO else companyHourlyRates(state).second
            val earned = revenues.getValue(key)
            val available = stateDecimal(state, "cash").add(earned)
            val paidCost = expectedCost.min(available.max(BigDecimal.ZERO))
            householdPool = householdPool.add(paidCost)
            val reputationDelta = when {
                earned >= expectedCost -> 0.04
                paidCost < expectedCost -> -0.12
                else -> -0.04
            }
            val reputation = (state.optDouble("reputation", 50.0) + reputationDelta).coerceIn(0.0, 100.0)
            val employees = state.optInt("employees", 3)
            val customers = ((25 + employees * 10 + state.optInt("marketing_level") * 12
                + state.optInt("production_level") * 8) * (0.5 + reputation / 100.0)).toInt().coerceAtLeast(0)
            state.put("cash", available.subtract(paidCost).setScale(2, RoundingMode.HALF_UP)
                    .stripTrailingZeros().toPlainString())
                .put("revenue_total", stateDecimal(state, "revenue_total").add(earned).stripTrailingZeros().toPlainString())
                .put("expense_total", stateDecimal(state, "expense_total").add(paidCost).stripTrailingZeros().toPlainString())
                .put("last_revenue", earned.stripTrailingZeros().toPlainString())
                .put("last_expense", paidCost.stripTrailingZeros().toPlainString())
                .put("reputation", reputation)
                .put("customers", customers)

            if (key.startsWith("B:")) {
                val id = key.substring(2)
                state.put("operating_hours", state.optInt("operating_hours") + 1)
                if (state.optString("stage") == "IPO_REVIEW") {
                    val left = (state.optInt("ipo_review_hours") - 1).coerceAtLeast(0)
                    state.put("ipo_review_hours", left)
                    if (left == 0) completePrivateIpo(id)
                }
            }
        }
        productionHour()
        giantDecisions()
        botBusinessDecisions()
    }

    /** Publiczny zegar rynku, wspólny dla wykresów, statystyk i rozliczeń. */
    val clockMs: Long get() = simNow

    /** Synchronizacja do zegara telefonu. Nigdy nie cofa historii transakcji. */
    @Synchronized
    fun syncClock() {
        val realNow = wallClock()
        if (realNow > simNow) simNow = realNow
        engine.clock = { simNow }
    }

    /** Suma USD w kontach, puli gospodarki i kasach wszystkich spółek. */
    @Synchronized
    fun economyTotal(): BigDecimal {
        var total = engine.issuedUsd().add(economyPool).add(householdPool).add(governmentTreasury)
        companyDevelopment.values.forEach { total = total.add(stateDecimal(it, "cash")) }
        privateBusinesses.values.forEach { total = total.add(stateDecimal(it, "cash")) }
        return total
    }

    @Synchronized
    fun demandPool(): BigDecimal = economyPool

    @Synchronized
    fun householdIncomePool(): BigDecimal = householdPool

    /** Cena odniesienia: tylko aktywa startowe albo wartość gotówki spółki / podaż akcji. */
    private fun referencePrice(symbol: String): BigDecimal? {
        refPrices[symbol]?.let { return it }
        val asset = engine.assets[symbol] ?: return null
        if (asset.creatorId == null || asset.supply.signum() <= 0) return null
        val state = companyDevelopment[symbol] ?: return null
        val cash = stateDecimal(state, "cash")
        if (cash.signum() <= 0) return null
        return cash.divide(asset.supply, 8, RoundingMode.DOWN).takeIf { it.signum() > 0 }
    }

    /** Boty działają tylko na rynku z ceną odniesienia albo realną transakcją. */
    private fun botUniverse(): List<String> = engine.assets.keys.filter { symbol ->
        referencePrice(symbol) != null || (engine.assets[symbol]?.lastPrice?.signum() ?: 0) > 0
    }

    private fun hasLiquidity(symbol: String): Boolean =
        engine.orderBook(symbol, 1).let { it.first.isNotEmpty() || it.second.isNotEmpty() }

    /** Uzupełnia startową historię realnymi transakcjami, nie ręcznie generowanymi świecami. */
    private fun ensureTradeHistory(minTrades: Int = 8, attempts: Int = 80) {
        botUniverse().forEach { symbol ->
            var left = attempts
            while (left-- > 0 && engine.recentTrades(symbol, minTrades).size < minTrades) {
                traderAction(symbol, alwaysAct = true)
            }
        }
    }

    /** Usuwa stare oferty makerów dla spółek o sztucznej cenie 10 USD. */
    private fun dropLegacyUserReferencePrices() {
        val legacy = engine.assets.values.filter { asset ->
            asset.creatorId != null && refPrices.containsKey(asset.symbol) &&
                companyDevelopment[asset.symbol]?.optBoolean("ipo_completed", false) != true
        }
        legacy.forEach { asset ->
            refPrices.remove(asset.symbol)
            makers.forEach { maker ->
                engine.openOrdersOf(maker, asset.symbol).forEach { engine.cancelOrder(maker, it.id) }
            }
        }
    }

    /** Przesuwa stare znaczniki czasu, jeśli poprzednia wersja przyspieszała simNow względem zegara telefonu. */
    private fun rebaseSnapshotTimes(state: JSONObject, delta: Long) {
        val eng = state.getJSONObject("engine")
        fun shift(rows: JSONArray?, key: String) {
            if (rows == null) return
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (row.has(key)) row.put(key, row.getLong(key) - delta)
            }
        }
        shift(eng.optJSONArray("trades"), "ts")
        shift(eng.optJSONArray("orders"), "createdAt")
        shift(eng.optJSONArray("assets"), "createdAt")
        // Świece zostaną odbudowane z przesuniętych transakcji.
        eng.remove("candles")
        state.put("simNow", state.getLong("simNow") - delta)
        if (state.has("lastEconomyTick")) state.put("lastEconomyTick", state.getLong("lastEconomyTick") - delta)
        val development = state.optJSONObject("companyDevelopment")
        if (development != null) {
            val keys = development.keys()
            while (keys.hasNext()) {
                val company = development.getJSONObject(keys.next())
                if (company.has("last_settlement")) {
                    company.put("last_settlement", company.getLong("last_settlement") - delta)
                }
            }
        }
        val privateRows = state.optJSONObject("privateBusinesses")
        if (privateRows != null) {
            val keys = privateRows.keys()
            while (keys.hasNext()) {
                val company = privateRows.getJSONObject(keys.next())
                listOf("registered_at", "registration_due_at", "operating_since", "ipo_due_at", "last_settlement")
                    .forEach { key -> if (company.has(key)) company.put(key, company.getLong(key) - delta) }
            }
        }
    }

    private fun companyPayload(symbol: String, state: JSONObject): JSONObject {
        val office = state.optInt("office_level")
        val research = state.optInt("research_level")
        val marketing = state.optInt("marketing_level")
        val production = state.optInt("production_level")
        val logistics = state.optInt("logistics_level")
        val levels = office + research + marketing + production + logistics
        val (revenue, costs) = companyHourlyRates(state)
        fun next(level: Int) = if (level >= 10) 0L else 500L * (level + 1) * (level + 1)
        val cash = stateDecimal(state, "cash")
        return JSONObject().put("symbol", symbol)
            .put("office_level", office).put("research_level", research)
            .put("marketing_level", marketing).put("production_level", production)
            .put("logistics_level", logistics)
            .put("company_level", 1 + levels)
            .put("development_index", 100 + office * 18 + research * 28 + marketing * 22 + production * 32 + logistics * 16)
            .put("invested", state.optString("invested", "0"))
            .put("cash", cash.stripTrailingZeros().toPlainString())
            .put("revenue_total", state.optString("revenue_total", "0"))
            .put("expense_total", state.optString("expense_total", "0"))
            .put("dividends_total", state.optString("dividends_total", "0"))
            .put("last_revenue", state.optString("last_revenue", "0"))
            .put("last_expense", state.optString("last_expense", "0"))
            .put("hourly_revenue", revenue.toPlainString())
            .put("hourly_expenses", costs.toPlainString())
            .put("hourly_profit", revenue.subtract(costs).toPlainString())
            .put("employees", state.optInt("employees", 3))
            .put("reputation", state.optDouble("reputation", 50.0))
            .put("customers", state.optInt("customers"))
            .put("product_quality", (40 + research * 4 + production * 6).coerceAtMost(100))
            .put("status", if (cash.signum() > 0) "OPERATING" else "LOW_CAPITAL")
            .put("next_costs", JSONObject().put("office", next(office)).put("research", next(research))
                .put("marketing", next(marketing)).put("production", next(production)).put("logistics", next(logistics)))
            .put("max_level", 10).put("max_employees", 200)
            .put("demand_pool", economyPool.toPlainString())
    }

    @Synchronized
    fun getCompanyDevelopment(symbolInput: String): JSONObject {
        val symbol = symbolInput.uppercase()
        privateBusinesses[symbol]?.let { state ->
            if (state.optInt("owner_id", -1) != playerId) throw EngineError("Nie jesteś właścicielem firmy")
            settleEconomy()
            return privateBusinessPayload(symbol, state)
        }
        val asset = engine.assets[symbol] ?: throw EngineError("Nie znaleziono spółki")
        if (asset.creatorId != playerId) throw EngineError("Rozwijać możesz tylko własną spółkę")
        settleEconomy()
        return companyPayload(symbol, companyState(symbol))
    }

    @Synchronized
    fun upgradeCompany(symbolInput: String, branch: String): JSONObject {
        val symbol = symbolInput.uppercase()
        if (privateBusinesses.containsKey(symbol)) return upgradePrivateBusiness(symbol, playerId, branch)
        val asset = engine.assets[symbol] ?: throw EngineError("Nie znaleziono spółki")
        if (asset.creatorId != playerId) throw EngineError("Rozwijać możesz tylko własną spółkę")
        if (branch !in listOf("office", "research", "marketing", "production", "logistics"))
            throw EngineError("Nieznana gałąź rozwoju")
        settleEconomy()
        val state = companyState(symbol)
        val key = branch + "_level"
        val level = state.optInt(key)
        if (level >= 10) throw EngineError("Ta gałąź osiągnęła maksymalny poziom")
        val cost = BigDecimal(500L * (level + 1) * (level + 1))
        val cash = stateDecimal(state, "cash")
        if (cash < cost) throw EngineError("Spółka potrzebuje $cost USD w kasie na tę inwestycję")
        val invested = stateDecimal(state, "invested").add(cost)
        state.put(key, level + 1)
            .put("cash", cash.subtract(cost).stripTrailingZeros().toPlainString())
            .put("invested", invested.stripTrailingZeros().toPlainString())
        householdPool = householdPool.add(cost)
        return companyPayload(symbol, state)
    }

    @Synchronized
    fun fundCompany(symbolInput: String, rawAmount: String): JSONObject {
        val symbol = symbolInput.uppercase()
        if (privateBusinesses.containsKey(symbol)) return fundPrivateBusiness(symbol, playerId, rawAmount)
        val asset = engine.assets[symbol] ?: throw EngineError("Nie znaleziono spółki")
        if (asset.creatorId != playerId) throw EngineError("Nie jesteś właścicielem spółki")
        val state = companyState(symbol)
        val amount = rawAmount.toBigDecimalOrNull() ?: throw EngineError("Nieprawidłowa kwota")
        if (amount.signum() <= 0 || amount > BigDecimal("1000000000") || amount.stripTrailingZeros().scale().coerceAtLeast(0) > 2)
            throw EngineError("Kwota musi wynosić od 0,01 do 1 000 000 000 USD i mieć maksymalnie 2 miejsca po przecinku")
        settleEconomy()
        engine.spendUsd(playerId, amount)
        state.put("cash", stateDecimal(state, "cash").add(amount).stripTrailingZeros().toPlainString())
        return companyPayload(symbol, state)
    }

    @Synchronized
    fun withdrawCompany(symbolInput: String, rawAmount: String): JSONObject {
        val symbol = symbolInput.uppercase()
        if (privateBusinesses.containsKey(symbol)) throw EngineError("Prywatna firma nie wypłaca dywidendy giełdowej")
        val asset = engine.assets[symbol] ?: throw EngineError("Nie znaleziono spółki")
        if (asset.creatorId != playerId) throw EngineError("Nie jesteś właścicielem spółki")
        val state = companyState(symbol)
        val amount = rawAmount.toBigDecimalOrNull() ?: throw EngineError("Nieprawidłowa kwota")
        if (amount.signum() <= 0 || amount > BigDecimal("1000000000") || amount.stripTrailingZeros().scale().coerceAtLeast(0) > 2)
            throw EngineError("Kwota musi wynosić od 0,01 do 1 000 000 000 USD i mieć maksymalnie 2 miejsca po przecinku")
        settleEconomy()
        val cash = stateDecimal(state, "cash")
        if (cash < amount) throw EngineError("Za mało środków w kasie spółki")
        val issuerId = state.optInt("ipo_escrow_account_id", -1)
        val holders = engine.accounts.values.filter { it.id != issuerId }.mapNotNull { holder ->
            val balance = holder.bal(symbol)
            val shares = balance.available.add(balance.locked)
            if (shares.signum() > 0) holder.id to shares else null
        }
        val totalShares = holders.fold(BigDecimal.ZERO) { sum, item -> sum.add(item.second) }
        if (totalShares.signum() <= 0) throw EngineError("Spółka nie ma akcjonariuszy")
        val totalCents = amount.movePointRight(2).toBigIntegerExact()
        val allocations = holders.map { (holderId, shares) ->
            val exact = BigDecimal(totalCents).multiply(shares).divide(totalShares, 16, RoundingMode.DOWN)
            val base = exact.setScale(0, RoundingMode.DOWN).toBigInteger()
            Triple(holderId, base, exact.subtract(BigDecimal(base)))
        }
        val baseSum = allocations.fold(java.math.BigInteger.ZERO) { sum, item -> sum.add(item.second) }
        val centsLeft = totalCents.subtract(baseSum).toInt()
        val extraIds = allocations.sortedWith(
            compareByDescending<Triple<Int, java.math.BigInteger, BigDecimal>> { it.third }.thenBy { it.first }
        ).take(centsLeft).map { it.first }.toSet()
        allocations.forEach { (holderId, base, _) ->
            val cents = base.add(if (holderId in extraIds) java.math.BigInteger.ONE else java.math.BigInteger.ZERO)
            val payout = BigDecimal(cents).movePointLeft(2)
            if (payout.signum() > 0) engine.grantAsset(holderId, LocalEngine.USD, payout)
        }
        val dividends = stateDecimal(state, "dividends_total").add(amount)
        state.put("cash", cash.subtract(amount).stripTrailingZeros().toPlainString())
            .put("dividends_total", dividends.stripTrailingZeros().toPlainString())
        return companyPayload(symbol, state)
    }

    @Synchronized
    fun manageCompanyStaff(symbolInput: String, action: String, count: Int): JSONObject {
        val symbol = symbolInput.uppercase()
        if (privateBusinesses.containsKey(symbol)) return managePrivateBusinessStaff(symbol, playerId, action, count)
        val asset = engine.assets[symbol] ?: throw EngineError("Nie znaleziono spółki")
        if (asset.creatorId != playerId) throw EngineError("Nie jesteś właścicielem spółki")
        if (action !in listOf("hire", "fire") || count !in 1..20) throw EngineError("Nieprawidłowa operacja kadrowa")
        settleEconomy()
        val state = companyState(symbol)
        val employees = state.optInt("employees", 3)
        var cash = stateDecimal(state, "cash")
        if (action == "hire") {
            if (employees + count > 200) throw EngineError("Limit zatrudnienia to 200 osób")
            val fee = BigDecimal(count * 75)
            if (cash < fee) throw EngineError("Kasa spółki potrzebuje ${fee} USD na rekrutację")
            cash = cash.subtract(fee)
            householdPool = householdPool.add(fee)
            state.put("employees", employees + count)
        } else {
            if (employees - count < 1) throw EngineError("Firma musi zatrudniać co najmniej jedną osobę")
            val severance = BigDecimal(count * 35)
            if (cash < severance) throw EngineError("Kasa spółki potrzebuje ${severance} USD na odprawy")
            cash = cash.subtract(severance)
            householdPool = householdPool.add(severance)
            state.put("employees", employees - count)
        }
        state.put("cash", cash.stripTrailingZeros().toPlainString())
        return companyPayload(symbol, state)
    }

    @Synchronized
    fun registerCreatedCompany(asset: Asset) {
        // Opłata została już pobrana przez LocalEngine.createUserAsset; trafia do skarbu, nie do popytu klientów.
        if (!companyDevelopment.containsKey(asset.symbol)) governmentTreasury = governmentTreasury.add(LocalEngine.LISTING_FEE)
        companyState(asset.symbol)
    }

    /** Krok botów przesuwa zegar symulacji o 15 minut; jawny argument pozwala ustawić inny krok. */
    @Synchronized
    fun step(simulatedMs: Long = 0L) {
        if (simulatedMs > 0L) {
            simNow += simulatedMs
            engine.clock = { simNow }
        } else {
            simNow += GAME_STEP_MS
            engine.clock = { simNow }
        }
        val universe = botUniverse()
        if (rnd.nextDouble() < 0.62 && universe.isNotEmpty()) {
            val symbol = universe[rnd.nextInt(universe.size)]
            requote(makers[rnd.nextInt(makers.size)], symbol)
        }
        repeat(1 + rnd.nextInt(2)) { traderAction() }
        settleEconomy()
        engine.prune()
    }


    private fun px(v: BigDecimal): BigDecimal = v.setScale(if (v >= BigDecimal.ONE) 2 else 6, RoundingMode.HALF_UP)

    private fun requote(maker: Int, symbol: String) {
        engine.openOrdersOf(maker, symbol).forEach { engine.cancelOrder(maker, it.id) }
        val asset = engine.assets[symbol] ?: return
        val ref = referencePrice(symbol) ?: return
        val history = engine.recentTrades(symbol, 32).asReversed()
        val last = if (asset.lastPrice.signum() > 0) asset.lastPrice else ref
        val prices = history.map { it.price.toDouble() }.filter { it > 0.0 }
        val momentum = if (prices.size >= 2) (prices.last() / prices.first() - 1.0).coerceIn(-0.08, 0.08) else 0.0
        val volatility = if (prices.size >= 3) prices.zipWithNext().mapNotNull { (a, b) ->
            if (a > 0.0) kotlin.math.abs(b / a - 1.0) else null
        }.average().takeIf { it.isFinite() } ?: 0.0 else 0.0
        val held = engine.accounts[maker]?.bal(symbol)?.available ?: BigDecimal.ZERO
        val inventoryShare = if (asset.supply.signum() > 0) held.divide(asset.supply, 8, RoundingMode.DOWN).toDouble() else 0.0
        val inventorySkew = ((0.08 - inventoryShare) * 0.004).coerceIn(-0.003, 0.003)
        // Ceny spółek z produkcją ciąży ku wartości godziwej z wyników (zysk, gotówka).
        val fairValue = companyDevelopment[symbol]?.optDouble("fair_value", 0.0) ?: 0.0
        val fundamental = if (fairValue > 0.0 && last.signum() > 0)
            ((fairValue / last.toDouble()) - 1.0).coerceIn(-0.25, 0.25) * 0.02 else 0.0
        val adjustment = (1.0 + momentum * 0.18 + inventorySkew + fundamental + rnd.nextGaussian() * 0.00015).coerceIn(0.90, 1.10)
        val fair = last.multiply(BigDecimal.valueOf(adjustment)).max(BigDecimal("0.000001"))
        val spreadBase = (0.0012 + volatility * 1.35).coerceIn(0.0012, 0.010)
        val levelQty = asset.supply.multiply(BigDecimal("0.003")).setScale(4, RoundingMode.DOWN)
        if (levelQty.signum() <= 0) return
        for (i in 1..4) {
            val spread = BigDecimal.valueOf(spreadBase * i)
            val bid = px(fair.multiply(BigDecimal.ONE.subtract(spread)))
            val ask = px(fair.multiply(BigDecimal.ONE.add(spread)))
            if (bid.signum() > 0) try { engine.placeOrder(maker, symbol, "buy", "limit", levelQty, bid) } catch (_: EngineError) { }
            try { engine.placeOrder(maker, symbol, "sell", "limit", levelQty, ask) } catch (_: EngineError) { }
        }
    }

    private data class BotSignal(val value: Double, val shortTrend: Double, val longTrend: Double,
                                 val valueGap: Double, val bookImbalance: Double)

    private fun signalFor(traderId: Int, symbol: String): BotSignal {
        val asset = engine.assets[symbol] ?: return BotSignal(0.0, 0.0, 0.0, 0.0, 0.0)
        val history = engine.recentTrades(symbol, 64).asReversed()
        val prices = history.map { it.price.toDouble() }.filter { it.isFinite() && it > 0.0 }
        val reference = (referencePrice(symbol) ?: asset.lastPrice.takeIf { it.signum() > 0 }
            ?: return BotSignal(0.0, 0.0, 0.0, 0.0, 0.0)).toDouble()
        val last = asset.lastPrice.takeIf { it.signum() > 0 }?.toDouble() ?: prices.lastOrNull() ?: reference
        fun trend(window: Int): Double {
            if (prices.size < 2) return 0.0
            val start = prices[(prices.size - window).coerceAtLeast(0)]
            return if (start > 0.0) (last / start - 1.0).coerceIn(-0.5, 0.5) else 0.0
        }
        val short = trend(8)
        val long = trend(32)
        val gap = if (reference > 0.0) ((reference - last) / reference).coerceIn(-0.5, 0.5) else 0.0
        val (bids, asks) = engine.orderBook(symbol, 8)
        val bidQty = bids.sumOf { it.quantity.toDouble() }
        val askQty = asks.sumOf { it.quantity.toDouble() }
        val total = bidQty + askQty
        val imbalance = if (total > 0.0) ((bidQty - askQty) / total).coerceIn(-1.0, 1.0) else 0.0
        val profile = traders.indexOf(traderId).coerceAtLeast(0)
        val signal = when (profile) {
            0 -> gap * 0.85 - long * 0.25 + imbalance * 0.15
            1 -> short * 0.95 + long * 0.45 + imbalance * 0.10
            2 -> -short * 0.90 - gap * 0.20 + imbalance * 0.08
            else -> gap * 0.35 + long * 0.55 + imbalance * 0.55
        }
        return BotSignal(signal.coerceIn(-0.25, 0.25), short, long, gap, imbalance)
    }

    @Synchronized
    fun botOverview(): JSONArray {
        val out = JSONArray()
        traders.forEachIndexed { index, id ->
            val best = botUniverse().map { it to signalFor(id, it) }
                .maxByOrNull { kotlin.math.abs(it.second.value) }
            val symbol = best?.first ?: "BTC"
            val signal = best?.second ?: BotSignal(0.0, 0.0, 0.0, 0.0, 0.0)
            val decision = when { signal.value > 0.001 -> "KUPUJ"; signal.value < -0.001 -> "SPRZEDAJ"; else -> "OBSERWUJ" }
            val strategy = when (index) {
                0 -> "Inwestor wartościowy"
                1 -> "Momentum / trend"
                2 -> "Kontrarianin"
                else -> "Fundusz / przepływ zleceń"
            }
            val reason = when (index) {
                0 -> "Porównuje kurs z wartością odniesienia i długim trendem"
                1 -> "Szuka potwierdzenia krótkiego i średniego momentum"
                2 -> "Reaguje przeciwnie do mocnych ruchów ceny"
                else -> "Ocenia trend, przewagę kupujących i płynność księgi"
            }
            out.put(JSONObject().put("name", engine.accounts[id]?.name ?: "Bot ${index + 1}")
                .put("strategy", strategy).put("symbol", symbol).put("decision", decision)
                .put("signal", signal.value).put("confidence", (kotlin.math.abs(signal.value) / 0.02 * 100.0).coerceIn(0.0, 100.0))
                .put("short_trend", signal.shortTrend).put("long_trend", signal.longTrend)
                .put("value_gap", signal.valueGap).put("book_imbalance", signal.bookImbalance).put("reason", reason))
        }
        return out
    }

    private fun traderAction(forcedSymbol: String? = null, alwaysAct: Boolean = false) {
        if (traders.isEmpty()) return
        val trader = traders[rnd.nextInt(traders.size)]
        val universe = botUniverse()
        if (universe.isEmpty()) return

        // Kontrolowana eksploracja zapobiega pomijaniu rynków o słabszym sygnale.
        val explore = forcedSymbol == null && rnd.nextDouble() < EXPLORE_PROBABILITY
        val chosen: Pair<String, BotSignal>
        if (explore) {
            val liquid = universe.filter { hasLiquidity(it) }
            if (liquid.isEmpty()) return
            val symbol = liquid[rnd.nextInt(liquid.size)]
            chosen = symbol to signalFor(trader, symbol)
        } else {
            val symbols = if (forcedSymbol != null) universe.filter { it == forcedSymbol } else {
                val sample = linkedSetOf<String>()
                repeat(minOf(6, universe.size)) { sample.add(universe[rnd.nextInt(universe.size)]) }
                sample.toList()
            }
            if (symbols.isEmpty()) return
            val ranked = symbols.map { it to signalFor(trader, it) }
                .sortedByDescending { kotlin.math.abs(it.second.value) }
            chosen = ranked.firstOrNull { hasLiquidity(it.first) } ?: return
        }

        val symbol = chosen.first
        val profile = traders.indexOf(trader)
        val signal = chosen.second.value
        val mustAct = explore || alwaysAct
        val effectiveSignal = if (kotlin.math.abs(signal) < 0.0008) {
            if (!mustAct && rnd.nextDouble() > 0.16) return
            if (rnd.nextBoolean()) 0.001 else -0.001
        } else signal
        val side = if (effectiveSignal >= 0.0) "buy" else "sell"
        val account = engine.accounts[trader] ?: return
        val asset = engine.assets[symbol] ?: return
        val price = asset.lastPrice.takeIf { it.signum() > 0 }
            ?: engine.orderBook(symbol, 1).let { it.second.firstOrNull()?.price ?: it.first.firstOrNull()?.price }
            ?: referencePrice(symbol) ?: return
        if (price.signum() <= 0) return

        val risk = if (profile == 3) 0.04 else 0.015
        val notional = BigDecimal.valueOf((300.0 + kotlin.math.abs(effectiveSignal) * 100_000.0)
            .coerceIn(250.0, if (profile == 3) 40_000.0 else 12_000.0))
        val quantity = if (side == "buy") {
            val budget = notional.min(account.bal(LocalEngine.USD).available.multiply(BigDecimal.valueOf(risk)))
            budget.divide(price, 4, RoundingMode.DOWN)
        } else {
            val holding = account.bal(symbol).available
            notional.divide(price, 4, RoundingMode.DOWN)
                .min(holding.multiply(BigDecimal.valueOf(risk)).setScale(4, RoundingMode.DOWN))
        }
        if (quantity.signum() <= 0) return
        try {
            engine.placeOrder(trader, symbol, side, "market", quantity, null)
        } catch (_: EngineError) {
            // Brak płynności lub środków nie tworzy sztucznego obrotu.
        }
    }

    // ================================================================ gospodarka produkcyjna

    private fun networkOf(state: JSONObject): ProdNetwork {
        val json = state.optJSONObject("network") ?: JSONObject().also { state.put("network", it) }
        return ProdNetwork(json)
    }

    private fun hasProduction(state: JSONObject): Boolean =
        (state.optJSONObject("network")?.optJSONArray("nodes")?.length() ?: 0) > 0

    /** Stan firmy gracza: prywatnej (BIZ-…) albo publicznej (ticker). */
    private fun ownedCompanyState(key: String, requireOperating: Boolean): JSONObject {
        privateBusinesses[key]?.let { st ->
            if (st.optInt("owner_id", -1) != playerId) throw EngineError("Nie jesteś właścicielem firmy")
            if (requireOperating && st.optString("stage") != "OPERATING" && st.optString("stage") != "IPO_REVIEW")
                throw EngineError("Firma musi zakończyć rejestrację, zanim zbuduje zakłady")
            return st
        }
        val symbol = key.uppercase()
        val asset = engine.assets[symbol] ?: throw EngineError("Nie znaleziono firmy")
        if (asset.creatorId != playerId) throw EngineError("Nie jesteś właścicielem tej spółki")
        return companyState(symbol)
    }

    /** Rachunek firmy na giełdzie (np. na wydobyte VXC); tworzony przy pierwszym użyciu. */
    private fun companyAccount(state: JSONObject): Int {
        val existing = state.optInt("treasury_account_id", -1)
        if (existing > 0 && engine.accounts.containsKey(existing)) return existing
        val acc = engine.createAccount("FIRMA-" + state.optString("name", "spółka").take(24), false, BigDecimal.ZERO)
        state.put("treasury_account_id", acc.id)
        return acc.id
    }

    private fun addCash(state: JSONObject, amount: BigDecimal) {
        state.put("cash", stateDecimal(state, "cash").add(amount).setScale(2, RoundingMode.HALF_UP)
            .stripTrailingZeros().toPlainString())
    }

    private fun spendCash(state: JSONObject, amount: BigDecimal, what: String) {
        val cash = stateDecimal(state, "cash")
        if (cash < amount) throw EngineError("Firma potrzebuje $amount USD na: $what (kasa: $cash USD)")
        addCash(state, amount.negate())
    }

    @Synchronized
    fun productionView(key: String): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val net = networkOf(state)
        val coinAcc = state.optInt("treasury_account_id", -1)
        val coins = engine.accounts[coinAcc]?.bal(ProdCatalog.COIN)?.available ?: BigDecimal.ZERO
        return JSONObject()
            .put("key", key)
            .put("name", state.optString("name", key))
            .put("stage", state.optString("stage", "PUBLIC"))
            .put("cash", state.optString("cash", "0"))
            .put("employees", state.optInt("employees", 1))
            .put("required_workers", net.requiredWorkers())
            .put("reputation", state.optDouble("reputation", 50.0))
            .put("last_revenue", state.optString("last_revenue", "0"))
            .put("last_expense", state.optString("last_expense", "0"))
            .put("research_level", state.optInt("research_level"))
            .put("marketing_level", state.optInt("marketing_level"))
            .put("logistics_level", state.optInt("logistics_level"))
            .put("office_level", state.optInt("office_level"))
            .put("network", JSONObject(net.json.toString()))
            .put("coins", coins.stripTrailingZeros().toPlainString())
            .put("coin_price", (engine.assets[ProdCatalog.COIN]?.lastPrice ?: BigDecimal.ZERO).toPlainString())
            .put("grid_price", ProdCatalog.GRID_PRICE.toPlainString())
            .put("wage", ProdCatalog.WAGE.toPlainString())
            .put("market", commodities.toJson())
            .put("catalog", ProdCatalog.catalogJson())
    }

    @Synchronized
    fun commodityMarket(): JSONObject = commodities.toJson()

    @Synchronized
    fun buildFacility(key: String, type: String, x: Double, y: Double): JSONObject {
        val state = ownedCompanyState(key, requireOperating = true)
        val f = ProdCatalog.facility(type) ?: throw EngineError("Nieznany typ zakładu")
        val net = networkOf(state)
        if (net.nodes.size >= 24) throw EngineError("Limit 24 zakładów na firmę")
        spendCash(state, f.buildCost, "budowa: ${f.name}")
        // Budowę wykonują lokalni wykonawcy: pieniądze trafiają do gospodarstw domowych.
        householdPool = householdPool.add(f.buildCost)
        state.put("invested", stateDecimal(state, "invested").add(f.buildCost).toPlainString())
        net.seq += 1
        net.nodes.add(ProdNode(net.seq, type, 1, x.coerceIn(0.0, 4000.0), y.coerceIn(0.0, 4000.0), true))
        net.save()
        return productionView(key)
    }

    @Synchronized
    fun upgradeFacility(key: String, nodeId: Int): JSONObject {
        val state = ownedCompanyState(key, requireOperating = true)
        val net = networkOf(state)
        val node = net.nodes.firstOrNull { it.id == nodeId } ?: throw EngineError("Nie ma takiego zakładu")
        val f = ProdCatalog.facility(node.type) ?: throw EngineError("Nieznany typ zakładu")
        if (node.level >= ProdCatalog.MAX_LEVEL) throw EngineError("Zakład ma maksymalny poziom")
        val cost = ProdCatalog.upgradeCost(f, node.level)
        spendCash(state, cost, "rozbudowa: ${f.name}")
        householdPool = householdPool.add(cost)
        state.put("invested", stateDecimal(state, "invested").add(cost).toPlainString())
        node.level += 1
        net.save()
        return productionView(key)
    }

    @Synchronized
    fun removeFacility(key: String, nodeId: Int): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val net = networkOf(state)
        val node = net.nodes.firstOrNull { it.id == nodeId } ?: throw EngineError("Nie ma takiego zakładu")
        val f = ProdCatalog.facility(node.type)
        // Sprzedaż majątku: kupiec płaci 25% wartości budowy, o ile w gospodarce są na to środki.
        val salvage = (f?.buildCost ?: BigDecimal.ZERO).multiply(BigDecimal("0.25")).setScale(2, RoundingMode.DOWN)
            .min(householdPool.max(BigDecimal.ZERO))
        if (salvage.signum() > 0) {
            householdPool = householdPool.subtract(salvage)
            addCash(state, salvage)
        }
        net.nodes.remove(node)
        net.links.removeAll { it.from == nodeId || it.to == nodeId }
        net.save()
        return productionView(key)
    }

    @Synchronized
    fun linkFacilities(key: String, from: Int, to: Int): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val net = networkOf(state)
        val a = net.nodes.firstOrNull { it.id == from } ?: throw EngineError("Nie ma zakładu źródłowego")
        val b = net.nodes.firstOrNull { it.id == to } ?: throw EngineError("Nie ma zakładu docelowego")
        val common = ProdNetwork.outputsOf(a.type).intersect(ProdNetwork.inputsOf(b.type))
        if (common.isEmpty()) {
            val fa = ProdCatalog.facility(a.type)?.name ?: a.type
            val fb = ProdCatalog.facility(b.type)?.name ?: b.type
            throw EngineError("$fa nie produkuje niczego, czego potrzebuje $fb")
        }
        if (net.wouldCycle(from, to)) throw EngineError("To połączenie utworzyłoby pętlę")
        var added = 0
        common.forEach { good ->
            if (net.links.none { it.from == from && it.to == to && it.good == good }) {
                net.links.add(ProdLink(from, to, good)); added++
            }
        }
        if (added == 0) throw EngineError("Te zakłady są już połączone")
        net.save()
        return productionView(key)
    }

    @Synchronized
    fun unlinkFacilities(key: String, from: Int, to: Int): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val net = networkOf(state)
        if (!net.links.removeAll { it.from == from && it.to == to }) throw EngineError("Nie ma takiego połączenia")
        net.save()
        return productionView(key)
    }

    @Synchronized
    fun moveFacility(key: String, nodeId: Int, x: Double, y: Double): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val net = networkOf(state)
        val node = net.nodes.firstOrNull { it.id == nodeId } ?: throw EngineError("Nie ma takiego zakładu")
        node.x = x.coerceIn(0.0, 4000.0); node.y = y.coerceIn(0.0, 4000.0)
        net.save()
        return JSONObject().put("ok", true)
    }

    @Synchronized
    fun setFacilityAutoBuy(key: String, nodeId: Int, enabled: Boolean): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val net = networkOf(state)
        val node = net.nodes.firstOrNull { it.id == nodeId } ?: throw EngineError("Nie ma takiego zakładu")
        node.autoBuy = enabled
        net.save()
        return productionView(key)
    }

    /** Sprzedaż wydobytych VXC na giełdzie (zlecenie rynkowe z rachunku firmy). */
    @Synchronized
    fun sellMinedCoins(key: String, rawQty: String): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val qty = rawQty.toBigDecimalOrNull() ?: throw EngineError("Nieprawidłowa ilość")
        val acc = companyAccount(state)
        val have = engine.accounts[acc]?.bal(ProdCatalog.COIN)?.available ?: BigDecimal.ZERO
        if (qty.signum() <= 0 || qty > have) throw EngineError("Firma ma tylko ${have.stripTrailingZeros().toPlainString()} VXC")
        engine.placeOrder(acc, ProdCatalog.COIN, "sell", "market", qty.setScale(8, RoundingMode.DOWN), null)
        sweepCompanyAccount(state)
        return productionView(key)
    }

    /** USD z rachunku giełdowego firmy trafia do jej kasy. */
    private fun sweepCompanyAccount(state: JSONObject) {
        val acc = state.optInt("treasury_account_id", -1)
        val usd = engine.accounts[acc]?.bal(LocalEngine.USD)?.available ?: return
        if (usd.signum() > 0) {
            engine.spendUsd(acc, usd)
            addCash(state, usd)
            state.put("revenue_total", stateDecimal(state, "revenue_total").add(usd).stripTrailingZeros().toPlainString())
        }
    }

    private class HourBook {
        var revenue = BigDecimal.ZERO
        var expense = BigDecimal.ZERO
        var unitsSold = 0.0
        var shortage = false
        var retailCapacity = 0.0
        var hashrate = 0.0
    }

    /** Zakup towaru: najpierw z własnego magazynu, potem od innych firm, na końcu import (surowce). */
    private fun acquire(
        buyer: JSONObject, buyerNet: ProdNetwork, book: HourBook, good: String, need: Double,
        sellers: List<Pair<JSONObject, ProdNetwork>>, sellerBooks: Map<JSONObject, HourBook>,
    ): Double {
        if (need <= 1e-9) return 0.0
        var got = 0.0
        val own = buyerNet.stock[good] ?: 0.0
        if (own > 0) {
            val take = min(own, need)
            buyerNet.stock[good] = own - take
            got += take
        }
        if (got >= need - 1e-9) return got
        got += contractSupply(buyer, book, good, need - got, sellers, sellerBooks)
        if (got >= need - 1e-9) return got
        commodities.addDemand(good, need - got)
        val price = commodities.priceOf(good)
        for ((sellerState, sellerNet) in sellers) {
            if (sellerState === buyer) continue
            val available = sellerNet.stock[good] ?: 0.0
            if (available <= 1e-9) continue
            val cash = stateDecimal(buyer, "cash")
            val affordable = if (price.signum() > 0) cash.divide(price, 6, RoundingMode.DOWN).toDouble() else 0.0
            val take = minOf(available, need - got, affordable)
            if (take <= 1e-9) break
            val cost = price.multiply(BigDecimal.valueOf(take)).setScale(2, RoundingMode.HALF_UP)
            if (cost.signum() <= 0) continue
            addCash(buyer, cost.negate()); addCash(sellerState, cost)
            book.expense = book.expense.add(cost)
            sellerBooks[sellerState]?.let { it.revenue = it.revenue.add(cost) }
            sellerNet.stock[good] = available - take
            commodities.addSold(good, take)
            got += take
            if (got >= need - 1e-9) return got
        }
        val g = ProdCatalog.good(good)
        if (g != null && g.importable) {
            val importPrice = commodities.importPrice(good)
            val cash = stateDecimal(buyer, "cash")
            val affordable = if (importPrice.signum() > 0) cash.divide(importPrice, 6, RoundingMode.DOWN).toDouble() else 0.0
            val take = min(need - got, affordable)
            if (take > 1e-9) {
                val cost = importPrice.multiply(BigDecimal.valueOf(take)).setScale(2, RoundingMode.HALF_UP)
                if (cost.signum() > 0 && cost <= stateDecimal(buyer, "cash")) {
                    addCash(buyer, cost.negate())
                    householdPool = householdPool.add(cost)   // dostawcy, przewoźnicy, cło
                    book.expense = book.expense.add(cost)
                    got += take
                }
            }
        }
        return got
    }

    /** Godzina produkcji wszystkich firm, które mają zakłady. */
    private fun productionHour() {
        val active = ArrayList<Pair<JSONObject, ProdNetwork>>()
        companyDevelopment.forEach { (k, st) -> if (hasProduction(st)) { st.put("key", k); active.add(Pair(st, networkOf(st))) } }
        privateBusinesses.forEach { (k, st) ->
            val stage = st.optString("stage")
            if ((stage == "OPERATING" || stage == "IPO_REVIEW") && hasProduction(st)) { st.put("key", k); active.add(Pair(st, networkOf(st))) }
        }
        if (active.isEmpty()) {
            commodities.closeHour()
            return
        }
        active.shuffle(rnd)
        val books = active.associate { it.first to HourBook() }
        val farmShares = ArrayList<Pair<JSONObject, Double>>()

        // Faza 1: produkcja w kolejności łańcucha.
        for ((state, net) in active) {
            val book = books.getValue(state)
            val reports = JSONObject()
            val employees = state.optInt("employees", 1)
            val required = net.requiredWorkers().coerceAtLeast(1)
            val staffing = min(1.0, employees.toDouble() / required)
            val research = 1.0 + 0.03 * state.optInt("research_level")
            val logistics = 1.0 + 0.05 * state.optInt("logistics_level")
            val inbox = HashMap<Int, HashMap<String, Double>>()
            val byId = net.nodes.associateBy { it.id }

            fun nodeNeed(n: ProdNode, good: String): Double {
                val f = ProdCatalog.facility(n.type) ?: return 0.0
                val mult = ProdCatalog.levelMult(n.level) * staffing
                return when {
                    good == ProdCatalog.ENERGY -> f.energy * ProdCatalog.levelMult(n.level)
                    f.storeCapacity > 0 && ProdCatalog.good(good)?.consumer == true ->
                        f.storeCapacity * mult * logistics
                    else -> (f.inputs[good] ?: 0.0) * mult * research
                }
            }

            for (node in net.processingOrder()) {
                val f = ProdCatalog.facility(node.type) ?: continue
                val rep = NodeReport()
                val box = inbox.getOrPut(node.id) { HashMap() }
                val mult = ProdCatalog.levelMult(node.level) * staffing

                // Energia: z połączonej elektrowni, a brakująca część z sieci.
                val energyNeed = f.energy * ProdCatalog.levelMult(node.level)
                var energyGot = min(box[ProdCatalog.ENERGY] ?: 0.0, energyNeed)
                box.remove(ProdCatalog.ENERGY)
                if (energyGot < energyNeed - 1e-9) {
                    val missing = energyNeed - energyGot
                    val cash = stateDecimal(state, "cash")
                    val affordable = cash.divide(ProdCatalog.GRID_PRICE, 6, RoundingMode.DOWN).toDouble()
                    val buy = min(missing, affordable)
                    val cost = ProdCatalog.GRID_PRICE.multiply(BigDecimal.valueOf(buy)).setScale(2, RoundingMode.HALF_UP)
                    if (buy > 1e-9 && cost.signum() > 0 && cost <= cash) {
                        addCash(state, cost.negate())
                        householdPool = householdPool.add(cost)
                        book.expense = book.expense.add(cost)
                        energyGot += buy
                    }
                }
                val energyRatio = if (energyNeed <= 1e-9) 1.0 else energyGot / energyNeed
                if (energyGot > 0) rep.consumed[ProdCatalog.ENERGY] = energyGot.r3()

                when {
                    f.storeCapacity > 0 -> {
                        // Towary dostarczone do sklepu trafiają na półki (magazyn), sklep określa moc sprzedaży.
                        box.forEach { (g, q) -> net.stock[g] = (net.stock[g] ?: 0.0) + q }
                        box.clear()
                        val cap = f.storeCapacity * mult * logistics * energyRatio
                        book.retailCapacity += cap
                        rep.efficiency = min(1.0, staffing * energyRatio)
                        rep.status = if (cap > 0) "Sprzedaż do ${cap.r3()} szt./h" else "Brak personelu lub prądu"
                    }
                    f.hashrate > 0 -> {
                        val hash = f.hashrate * ProdCatalog.levelMult(node.level) * min(1.0, energyRatio) * min(1.0, staffing)
                        book.hashrate += hash
                        rep.efficiency = min(1.0, energyRatio) * min(1.0, staffing)
                        rep.status = if (hash > 0) "Moc ${hash.r3()} TH/s" else "Brak prądu"
                    }
                    else -> {
                        // Wejścia: z połączeń, potem własny magazyn, rynek hurtowy i import (jeśli autozakup).
                        var ratio = min(1.0, energyRatio)
                        val needs = f.inputs.mapValues { it.value * mult * research }
                        val got = HashMap<String, Double>()
                        needs.forEach { (g, need) ->
                            var have = min(box[g] ?: 0.0, need)
                            if (have < need - 1e-9 && node.autoBuy) {
                                have += acquire(state, net, book, g, need - have, active, books)
                            }
                            got[g] = have
                            if (need > 1e-9) ratio = min(ratio, have / need)
                        }
                        // Niezużyte dostawy wracają do magazynu.
                        needs.forEach { (g, need) ->
                            val used = need * ratio
                            val delivered = box[g] ?: 0.0
                            val bought = (got[g] ?: 0.0) - min(delivered, need)
                            val leftover = (delivered + bought) - used
                            if (leftover > 1e-9) net.stock[g] = (net.stock[g] ?: 0.0) + leftover
                            if (used > 1e-9) rep.consumed[g] = used.r3()
                        }
                        box.keys.filter { it !in needs.keys }.forEach { g ->
                            net.stock[g] = (net.stock[g] ?: 0.0) + (box[g] ?: 0.0)
                        }
                        box.clear()
                        val scale = mult * research * ratio
                        val outputs = HashMap<String, Double>()
                        f.outputs.forEach { (g, q) -> outputs[g] = q * scale }
                        if (f.makesEnergy > 0) outputs[ProdCatalog.ENERGY] = f.makesEnergy * scale
                        rep.efficiency = (ratio * min(1.0, staffing)).coerceIn(0.0, 1.0)
                        val missing = needs.filter { (g, n) -> n > 1e-9 && (got[g] ?: 0.0) < n * 0.999 }.keys
                        rep.status = when {
                            staffing < 0.999 && ratio > 0.0 -> "Za mało pracowników"
                            energyRatio < 0.999 -> "Brak prądu (zbyt mało gotówki)"
                            missing.isNotEmpty() -> "Brak: " + missing.joinToString { ProdCatalog.good(it)?.name ?: it }
                            else -> "Pełna produkcja"
                        }
                        if (missing.isNotEmpty() || energyRatio < 0.999) book.shortage = true
                        // Rozdział wyrobów: najpierw połączeni odbiorcy, reszta do magazynu.
                        outputs.forEach { (g, qty) ->
                            if (qty <= 1e-9) return@forEach
                            rep.produced[g] = qty.r3()
                            if (g != ProdCatalog.ENERGY) commodities.addSupply(g, qty)
                            var left = qty
                            net.links.filter { it.from == node.id && it.good == g }.forEach { l ->
                                val target = byId[l.to] ?: return@forEach
                                val tbox = inbox.getOrPut(target.id) { HashMap() }
                                val want = (nodeNeed(target, g) - (tbox[g] ?: 0.0)).coerceAtLeast(0.0)
                                val give = min(left, want)
                                if (give > 1e-9) { tbox[g] = (tbox[g] ?: 0.0) + give; left -= give }
                            }
                            if (left > 1e-9 && g != ProdCatalog.ENERGY) net.stock[g] = (net.stock[g] ?: 0.0) + left
                        }
                    }
                }
                reports.put(node.id.toString(), rep.toJson())
            }
            net.json.put("report", reports)
            if (book.hashrate > 0) farmShares.add(Pair(state, book.hashrate))
            // Magazyn ma ograniczoną pojemność; nadwyżka się marnuje (koszt złego planowania).
            net.stock.keys.toList().forEach { g -> net.stock[g] = min(net.stock[g] ?: 0.0, 5000.0) }
        }


        // Faza 2: wydobycie VXC dzielone proporcjonalnie do mocy (trudność rośnie z liczbą koparek).
        if (farmShares.isNotEmpty() && engine.assets.containsKey(ProdCatalog.COIN)) {
            val total = ProdCatalog.BASE_NETWORK_HASHRATE + farmShares.sumOf { it.second }
            farmShares.forEach { (state, hash) ->
                val reward = ProdCatalog.BLOCK_REWARD_PER_HOUR.multiply(BigDecimal.valueOf(hash / total))
                    .setScale(8, RoundingMode.DOWN)
                if (reward.signum() > 0) {
                    engine.grantAsset(companyAccount(state), ProdCatalog.COIN, reward)
                    state.put("mined_total", (state.optString("mined_total", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO)
                        .add(reward).stripTrailingZeros().toPlainString())
                }
            }
        }

        // Faza 3: sprzedaż detaliczna - gospodarstwa domowe kupują koszyk z puli popytu.
        val budget = economyPool.max(BigDecimal.ZERO).multiply(BigDecimal("0.5")).setScale(2, RoundingMode.DOWN)
        val capLeft = HashMap<JSONObject, Double>()
        active.forEach { (st, _) -> capLeft[st] = books.getValue(st).retailCapacity }
        ProdCatalog.goods.filter { it.consumer }.forEach { g ->
            val price = commodities.priceOf(g.id)
            if (price.signum() <= 0) return@forEach
            val goodBudget = budget.multiply(BigDecimal.valueOf(g.basket)).setScale(2, RoundingMode.DOWN)
            val demandUnits = goodBudget.divide(price, 6, RoundingMode.DOWN).toDouble()
            commodities.addDemand(g.id, demandUnits)
            val offers = active.mapNotNull { (st, net) ->
                val q = min(net.stock[g.id] ?: 0.0, capLeft[st] ?: 0.0)
                if (q > 1e-9) Triple(st, net, q) else null
            }
            val offered = offers.sumOf { it.third }
            if (offered <= 1e-9 || demandUnits <= 1e-9) return@forEach
            val sold = min(offered, demandUnits)
            val weights = offers.map { (st, _, q) -> q * (1.0 + 0.04 * st.optInt("marketing_level")) *
                (0.5 + st.optDouble("reputation", 50.0) / 100.0) }
            val wSum = weights.sum()
            offers.forEachIndexed { i, (st, net, q) ->
                val units = min(q, sold * weights[i] / wSum)
                val revenue = price.multiply(BigDecimal.valueOf(units)).setScale(2, RoundingMode.DOWN)
                if (units <= 1e-9 || revenue.signum() <= 0 || revenue > economyPool) return@forEachIndexed
                economyPool = economyPool.subtract(revenue)
                addCash(st, revenue)
                val b = books.getValue(st)
                b.revenue = b.revenue.add(revenue)
                b.unitsSold += units
                net.stock[g.id] = (net.stock[g.id] ?: 0.0) - units
                capLeft[st] = (capLeft[st] ?: 0.0) - units
                commodities.addSold(g.id, units)
            }
        }

        settleContracts(active, books)

        // Faza 3b: eksport nadwyżek półproduktów za granicę po 70% ceny (ogranicza spadki cen przy nadprodukcji).
        active.forEach { (st, net) ->
            net.stock.keys.toList().forEach { g ->
                val good = ProdCatalog.good(g) ?: return@forEach
                if (good.consumer) return@forEach
                val excess = (net.stock[g] ?: 0.0) - 30.0
                if (excess <= 1e-6) return@forEach
                val qty = excess * 0.2
                val value = commodities.priceOf(g).multiply(BigDecimal("0.7")).multiply(BigDecimal.valueOf(qty))
                    .setScale(2, RoundingMode.DOWN)
                if (value.signum() <= 0 || value > economyPool) return@forEach
                economyPool = economyPool.subtract(value)
                addCash(st, value)
                books[st]?.let { it.revenue = it.revenue.add(value) }
                net.stock[g] = (net.stock[g] ?: 0.0) - qty
                commodities.addDemand(g, qty)
                commodities.addSold(g, qty)
            }
        }

        // Faza 4: płace, księgowość, reputacja.
        for ((state, net) in active) {
            val book = books.getValue(state)
            val officeDiscount = (1.0 - 0.02 * state.optInt("office_level")).coerceAtLeast(0.8)
            val wages = ProdCatalog.WAGE.multiply(BigDecimal(state.optInt("employees", 1)))
                .multiply(BigDecimal.valueOf(officeDiscount)).setScale(2, RoundingMode.HALF_UP)
            val cash = stateDecimal(state, "cash")
            val paid = wages.min(cash.max(BigDecimal.ZERO))
            if (paid.signum() > 0) {
                addCash(state, paid.negate())
                householdPool = householdPool.add(paid)
            }
            book.expense = book.expense.add(paid)
            sweepCompanyAccount(state)
            val repDelta = when {
                paid < wages -> -0.6                      // zaległe pensje
                book.unitsSold > 0 && !book.shortage -> 0.08
                book.shortage -> -0.05
                else -> 0.0
            }
            state.put("reputation", (state.optDouble("reputation", 50.0) + repDelta).coerceIn(0.0, 100.0))
            val prevRevenue = stateDecimal(state, "last_revenue")
            val prevExpense = stateDecimal(state, "last_expense")
            state.put("revenue_total", stateDecimal(state, "revenue_total").add(book.revenue).stripTrailingZeros().toPlainString())
                .put("expense_total", stateDecimal(state, "expense_total").add(book.expense).stripTrailingZeros().toPlainString())
                .put("last_revenue", prevRevenue.add(book.revenue).stripTrailingZeros().toPlainString())
                .put("last_expense", prevExpense.add(book.expense).stripTrailingZeros().toPlainString())
                .put("customers", (state.optInt("customers") * 0.7 + book.unitsSold).toInt())
            val profit = book.revenue.subtract(book.expense).toDouble()
            val ema = state.optDouble("profit_ema", profit) * 0.92 + profit * 0.08
            state.put("profit_ema", ema)
            val symbol = state.optString("key").uppercase()
            val shares = engine.assets[symbol]?.supply?.toDouble() ?: 0.0
            if (shares > 0) {
                // Wartość godziwa: gotówka + 30 dni gry obecnego zysku (zysk szybko zmienia wycenę), na akcję.
                val fair = (stateDecimal(state, "cash").toDouble() + kotlin.math.max(0.0, ema) * 720.0) / shares
                state.put("fair_value", fair)
            }
            net.save()
        }
        commodities.closeHour()
    }

    /** Plany botów: kompletny łańcuch budowany dopiero, gdy firmę na niego stać. */
    private fun botProductionPlan(sector: String): List<String> = when (sector) {
        "food" -> listOf("farm", "food_plant", "store")
        "industry" -> listOf("ore_mine", "smelter")
        "technology" -> listOf("silicon_pit", "chip_fab")
        else -> listOf("oil_well", "refinery", "store")
    }

    private fun botBuildChain(state: JSONObject) {
        if (hasProduction(state) || state.optString("stage") != "OPERATING") return
        val plan = botProductionPlan(state.optString("sector"))
        val total = plan.fold(BigDecimal.ZERO) { a, t -> a.add(ProdCatalog.facility(t)!!.buildCost) }
        if (stateDecimal(state, "cash") < total.add(BigDecimal("2500")) || rnd.nextDouble() > 0.15) return
        val net = networkOf(state)
        var prev: ProdNode? = null
        plan.forEachIndexed { i, type ->
            val f = ProdCatalog.facility(type)!!
            addCash(state, f.buildCost.negate())
            householdPool = householdPool.add(f.buildCost)
            net.seq += 1
            val node = ProdNode(net.seq, type, 1, 40.0 + i * 260.0, 120.0, true)
            net.nodes.add(node)
            prev?.let { p ->
                ProdNetwork.outputsOf(p.type).intersect(ProdNetwork.inputsOf(type)).forEach { g ->
                    net.links.add(ProdLink(p.id, node.id, g))
                }
            }
            prev = node
        }
        val needed = net.requiredWorkers()
        if (state.optInt("employees", 1) < needed) state.put("employees", needed)
        net.save()
    }

    // ================================================================ giganci i umowy dostaw


    private fun stateByKey(key: String): JSONObject? = privateBusinesses[key] ?: companyDevelopment[key.uppercase()]

    private fun companyName(key: String): String =
        stateByKey(key)?.optString("name")?.takeIf { it.isNotBlank() } ?: engine.assets[key.uppercase()]?.name ?: key

    /** Tworzy brakujących gigantów (nowa gra albo starszy zapis). Ich kapitał to majątek świata gry. */
    private fun ensureGiants() {
        giants.forEach { g ->
            if (!engine.assets.containsKey(g.symbol) || companyDevelopment[g.symbol]?.optBoolean("giant") == true) return@forEach
            val state = companyState(g.symbol)
            state.put("name", g.name).put("description", g.description).put("giant", true).put("sector", "technology")
                .put("cash", g.cash).put("key", g.symbol).put("ipo_completed", true).put("reputation", 70.0)
            val net = networkOf(state)
            val ids = ArrayList<Int>()
            g.plan.forEachIndexed { i, (type, level) ->
                net.seq += 1
                net.nodes.add(ProdNode(net.seq, type, level, 30.0 + (i % 3) * 190.0, 30.0 + (i / 3) * 120.0, true))
                ids.add(net.seq)
            }
            g.links.forEach { (a, b) ->
                val na = net.nodes.first { it.id == ids[a] }; val nb = net.nodes.first { it.id == ids[b] }
                ProdNetwork.outputsOf(na.type).intersect(ProdNetwork.inputsOf(nb.type)).forEach { good ->
                    net.links.add(ProdLink(na.id, nb.id, good))
                }
            }
            g.stock.forEach { (good, q) -> net.stock[good] = q }
            state.put("employees", net.requiredWorkers())
            net.save()
        }
        // Stałe kontrakty między gigantami: realna zależność łańcucha dostaw.
        fun seed(seller: String, buyer: String, good: String, qty: Double) {
            if (contracts.any { it.optString("seller") == seller && it.optString("buyer") == buyer && it.optString("good") == good &&
                    it.optString("status") == "active" }) return
            if (!companyDevelopment.containsKey(seller) || !companyDevelopment.containsKey(buyer)) return
            contracts.add(newContract(seller, buyer, good, qty, commodities.priceOf(good), 720, autoRenew = true))
        }
        seed("FERR", "LTHV", "steel", 2.0)
        seed("SLCA", "LTHV", "chips", 1.0)
        seed("LTHV", "FRMS", "litho", 0.004)
        seed("FRMS", "NRVA", "wafers", 3.0)
    }

    private fun newContract(seller: String, buyer: String, good: String, qty: Double, price: BigDecimal,
                            hours: Int, autoRenew: Boolean = false): JSONObject {
        contractSeq += 1
        return JSONObject().put("id", contractSeq).put("seller", seller).put("buyer", buyer).put("good", good)
            .put("qty_per_hour", qty).put("price", price.setScale(2, RoundingMode.HALF_UP).toPlainString())
            .put("hours_total", hours).put("hours_left", hours).put("delivered_total", 0.0).put("failed_total", 0.0)
            .put("penalties", "0").put("hour_delivered", 0.0).put("status", "active").put("auto_renew", autoRenew)
            .put("created_at", simNow)
    }

    /** Szacunkowa godzinowa produkcja lub zapotrzebowanie firmy na dany towar (z receptur). */
    private fun hourlyCapacity(state: JSONObject, good: String, produce: Boolean): Double {
        val net = ProdNetwork(state.optJSONObject("network") ?: return 0.0)
        return net.nodes.sumOf { n ->
            val f = ProdCatalog.facility(n.type) ?: return@sumOf 0.0
            val m = ProdCatalog.levelMult(n.level)
            if (produce) (f.outputs[good] ?: 0.0) * m else (f.inputs[good] ?: 0.0) * m
        }
    }

    /** Publiczne dane fundamentalne spółki (dla każdego gracza): wyniki, zakłady, umowy. */
    @Synchronized
    fun companyFundamentals(symbolInput: String): JSONObject {
        val symbol = symbolInput.uppercase()
        val asset = engine.assets[symbol] ?: throw EngineError("Nie znaleziono spółki")
        val st = companyDevelopment[symbol]
        val out = JSONObject().put("symbol", symbol).put("name", st?.optString("name")?.takeIf { it.isNotBlank() } ?: asset.name)
            .put("supply", asset.supply.toPlainString()).put("last_price", asset.lastPrice.toPlainString())
        if (st == null) return out.put("has_company", false)
        val nodes = JSONArray()
        ProdNetwork(st.optJSONObject("network") ?: JSONObject()).nodes.forEach { n ->
            val f = ProdCatalog.facility(n.type)
            nodes.put(JSONObject().put("type", n.type).put("name", f?.name ?: n.type).put("icon", f?.icon ?: "").put("level", n.level)
                .put("status", st.optJSONObject("network")?.optJSONObject("report")?.optJSONObject(n.id.toString())?.optString("status") ?: ""))
        }
        val links = JSONArray()
        contracts.filter { it.optString("status") == "active" && (it.optString("seller") == symbol || it.optString("buyer") == symbol) }.forEach {
            links.put(JSONObject(it.toString()).put("seller_name", companyName(it.optString("seller"))).put("buyer_name", companyName(it.optString("buyer"))))
        }
        return out.put("has_company", true).put("description", st.optString("description"))
            .put("giant", st.optBoolean("giant")).put("cash", st.optString("cash", "0"))
            .put("last_revenue", st.optString("last_revenue", "0")).put("last_expense", st.optString("last_expense", "0"))
            .put("revenue_total", st.optString("revenue_total", "0")).put("expense_total", st.optString("expense_total", "0"))
            .put("profit_ema", st.optDouble("profit_ema", 0.0)).put("fair_value", st.optDouble("fair_value", 0.0))
            .put("employees", st.optInt("employees")).put("reputation", st.optDouble("reputation", 50.0))
            .put("facilities", nodes).put("contracts", links)
    }

    @Synchronized
    fun contractsView(key: String): JSONObject {
        ownedCompanyState(key, requireOperating = false)
        val mine = JSONArray()
        contracts.filter { it.optString("seller") == key || it.optString("buyer") == key }.forEach { c ->
            mine.put(JSONObject(c.toString()).put("seller_name", companyName(c.optString("seller")))
                .put("buyer_name", companyName(c.optString("buyer"))))
        }
        val partners = JSONArray()
        val all = companyDevelopment.keys.map { it } + privateBusinesses.keys.map { it }
        all.distinct().filter { it != key }.forEach { k ->
            val st = stateByKey(k) ?: return@forEach
            if (!hasProduction(st)) return@forEach
            val produces = JSONArray(); val needs = JSONArray()
            ProdCatalog.goods.forEach { g ->
                val out = hourlyCapacity(st, g.id, true)
                val inp = hourlyCapacity(st, g.id, false)
                if (out > 0) produces.put(JSONObject().put("good", g.id).put("per_hour", out))
                if (inp > 0) needs.put(JSONObject().put("good", g.id).put("per_hour", inp))
            }
            partners.put(JSONObject().put("key", k).put("name", companyName(k)).put("giant", st.optBoolean("giant"))
                .put("description", st.optString("description")).put("produces", produces).put("needs", needs)
                .put("reputation", st.optDouble("reputation", 50.0)))
        }
        return JSONObject().put("contracts", mine).put("partners", partners).put("market", commodities.toJson())
    }

    /**
     * Gracz proponuje umowę. Druga strona przyjmuje ją tylko wtedy, gdy ma sens ekonomiczny:
     * sprzedawca naprawdę produkuje towar, kupujący go zużywa, cena nie odbiega od rynku.
     */
    @Synchronized
    fun proposeContract(key: String, partner: String, good: String, side: String, qty: Double, rawPrice: String, hours: Int): JSONObject {
        val me = ownedCompanyState(key, requireOperating = false)
        val other = stateByKey(partner) ?: throw EngineError("Nie znaleziono partnera")
        if (partner == key) throw EngineError("Nie można zawrzeć umowy z samym sobą")
        val g = ProdCatalog.good(good) ?: throw EngineError("Nieznany towar")
        val price = rawPrice.toBigDecimalOrNull() ?: throw EngineError("Nieprawidłowa cena")
        if (qty <= 0.0 || price.signum() <= 0 || hours !in 1..720) throw EngineError("Ilość, cena i czas (1–720 h) muszą być dodatnie")
        val market = commodities.priceOf(good)
        val partnerIsMine = other.optInt("owner_id", -1) == playerId ||
            (engine.assets[partner.uppercase()]?.creatorId == playerId)
        me.put("key", key); other.put("key", partner)
        if (!partnerIsMine) {
            if (side == "buy") {
                val cap = hourlyCapacity(other, good, true)
                if (cap <= 0.0) throw EngineError("${companyName(partner)} nie produkuje: ${g.name}")
                if (qty > cap * 0.8) throw EngineError("${companyName(partner)} może zakontraktować najwyżej ${"%.2f".format(cap * 0.8)} /h")
                if (price < market.multiply(BigDecimal("0.97"))) throw EngineError("Odrzucono: cena poniżej rynku (${market} USD)")
            } else {
                val need = hourlyCapacity(other, good, false)
                if (need <= 0.0) throw EngineError("${companyName(partner)} nie potrzebuje: ${g.name}")
                if (qty > need * 1.1) throw EngineError("${companyName(partner)} zużywa najwyżej ${"%.2f".format(need)} /h")
                if (price > market.multiply(BigDecimal("1.03"))) throw EngineError("Odrzucono: cena powyżej rynku (${market} USD)")
            }
            if (other.optDouble("reputation", 50.0) < 20.0) throw EngineError("Partner jest w złej kondycji i nie podpisuje umów")
            if (me.optDouble("reputation", 50.0) < 25.0) throw EngineError("Twoja reputacja jest zbyt niska")
        }
        val c = if (side == "buy") newContract(partner, key, good, qty, price, hours) else newContract(key, partner, good, qty, price, hours)
        contracts.add(c)
        return contractsView(key)
    }

    @Synchronized
    fun cancelContract(key: String, id: Int): JSONObject {
        val me = ownedCompanyState(key, requireOperating = false)
        val c = contracts.firstOrNull { it.optInt("id") == id && it.optString("status") == "active" &&
            (it.optString("seller") == key || it.optString("buyer") == key) } ?: throw EngineError("Nie ma takiej aktywnej umowy")
        val other = stateByKey(if (c.optString("seller") == key) c.optString("buyer") else c.optString("seller"))
        // Kara umowna: 10% wartości dostaw z najbliższej doby.
        val fee = BigDecimal(c.optString("price")).multiply(BigDecimal.valueOf(c.optDouble("qty_per_hour") * min(24, c.optInt("hours_left"))))
            .multiply(BigDecimal("0.10")).setScale(2, RoundingMode.HALF_UP).min(stateDecimal(me, "cash").max(BigDecimal.ZERO))
        if (fee.signum() > 0 && other != null) { addCash(me, fee.negate()); addCash(other, fee) }
        c.put("status", "cancelled").put("cancel_fee", fee.toPlainString())
        return contractsView(key)
    }

    /** Dostawy umowne w ramach zakupu (przed rynkiem hurtowym). */
    private fun contractSupply(buyer: JSONObject, book: HourBook, good: String, need: Double,
                               sellers: List<Pair<JSONObject, ProdNetwork>>, sellerBooks: Map<JSONObject, HourBook>): Double {
        val key = buyer.optString("key")
        if (key.isEmpty()) return 0.0
        var got = 0.0
        contracts.filter { it.optString("status") == "active" && it.optString("buyer") == key && it.optString("good") == good }.forEach { c ->
            if (got >= need - 1e-9) return@forEach
            val pair = sellers.firstOrNull { it.first.optString("key") == c.optString("seller") } ?: return@forEach
            val price = BigDecimal(c.optString("price"))
            val quota = c.optDouble("qty_per_hour") - c.optDouble("hour_delivered")
            val stock = pair.second.stock[good] ?: 0.0
            val affordable = stateDecimal(buyer, "cash").divide(price, 6, RoundingMode.DOWN).toDouble()
            val take = minOf(quota, need - got, stock, affordable)
            if (take <= 1e-9) return@forEach
            val cost = price.multiply(BigDecimal.valueOf(take)).setScale(2, RoundingMode.HALF_UP)
            addCash(buyer, cost.negate()); addCash(pair.first, cost)
            book.expense = book.expense.add(cost)
            sellerBooks[pair.first]?.let { it.revenue = it.revenue.add(cost) }
            pair.second.stock[good] = stock - take
            c.put("hour_delivered", c.optDouble("hour_delivered") + take)
            commodities.addDemand(good, take); commodities.addSold(good, take)
            got += take
        }
        return got
    }

    /** Rozliczenie godziny umów: dostawa reszty kwoty do magazynu (take-or-pay) albo kara za niedostarczenie. */
    private fun settleContracts(active: List<Pair<JSONObject, ProdNetwork>>, books: Map<JSONObject, HourBook>) {
        contracts.filter { it.optString("status") == "active" }.forEach { c ->
            val sellerPair = active.firstOrNull { it.first.optString("key") == c.optString("seller") }
            val buyerPair = active.firstOrNull { it.first.optString("key") == c.optString("buyer") }
            val buyerState = buyerPair?.first ?: stateByKey(c.optString("buyer"))
            val sellerState = sellerPair?.first ?: stateByKey(c.optString("seller"))
            if (buyerState == null || sellerState == null) { c.put("status", "terminated"); return@forEach }
            val good = c.optString("good")
            val price = BigDecimal(c.optString("price"))
            var remaining = c.optDouble("qty_per_hour") - c.optDouble("hour_delivered")
            if (remaining > 1e-9 && sellerPair != null && buyerPair != null) {
                val stock = sellerPair.second.stock[good] ?: 0.0
                val affordable = stateDecimal(buyerState, "cash").divide(price, 6, RoundingMode.DOWN).toDouble()
                val take = minOf(remaining, stock, affordable)
                if (take > 1e-9) {
                    val cost = price.multiply(BigDecimal.valueOf(take)).setScale(2, RoundingMode.HALF_UP)
                    addCash(buyerState, cost.negate()); addCash(sellerState, cost)
                    books[buyerState]?.let { it.expense = it.expense.add(cost) }
                    books[sellerState]?.let { it.revenue = it.revenue.add(cost) }
                    sellerPair.second.stock[good] = stock - take
                    buyerPair.second.stock[good] = (buyerPair.second.stock[good] ?: 0.0) + take
                    c.put("hour_delivered", c.optDouble("hour_delivered") + take)
                    commodities.addDemand(good, take); commodities.addSold(good, take)
                    remaining -= take
                }
            }
            val delivered = c.optDouble("hour_delivered")
            c.put("delivered_total", c.optDouble("delivered_total") + delivered)
            if (remaining > 1e-9) {
                // Niedostarczona część: kara 20% jej wartości dla kupującego (o ile sprzedawca ma środki).
                c.put("failed_total", c.optDouble("failed_total") + remaining)
                val penalty = price.multiply(BigDecimal.valueOf(remaining)).multiply(BigDecimal("0.20"))
                    .setScale(2, RoundingMode.HALF_UP).min(stateDecimal(sellerState, "cash").max(BigDecimal.ZERO))
                if (penalty.signum() > 0) {
                    addCash(sellerState, penalty.negate()); addCash(buyerState, penalty)
                    c.put("penalties", BigDecimal(c.optString("penalties", "0")).add(penalty).toPlainString())
                }
                sellerState.put("reputation", (sellerState.optDouble("reputation", 50.0) - 0.15).coerceIn(0.0, 100.0))
            }
            c.put("hour_delivered", 0.0)
            val left = c.optInt("hours_left") - 1
            c.put("hours_left", left)
            if (left <= 0) {
                if (c.optBoolean("auto_renew")) {
                    // Odnowienie po aktualnej cenie rynkowej.
                    c.put("hours_left", c.optInt("hours_total")).put("price", commodities.priceOf(good).toPlainString())
                } else c.put("status", "completed")
            }
        }
        while (contracts.size > 200) {
            val idx = contracts.indexOfFirst { it.optString("status") != "active" }
            if (idx < 0) break
            contracts.removeAt(idx)
        }
    }

    /** Giganci: zatrudnienie pod moc zakładów i rozbudowa wąskiego gardła, gdy ich na to stać. */
    private fun giantDecisions() {
        giantSymbols.forEach { sym ->
            val state = companyDevelopment[sym] ?: return@forEach
            val net = networkOf(state)
            val required = net.requiredWorkers()
            if (state.optInt("employees") != required) state.put("employees", required)
            if (rnd.nextDouble() > 0.03) return@forEach
            val report = net.json.optJSONObject("report") ?: return@forEach
            val best = net.nodes.filter { it.level < ProdCatalog.MAX_LEVEL }
                .maxByOrNull { report.optJSONObject(it.id.toString())?.optDouble("efficiency", 0.0) ?: 0.0 } ?: return@forEach
            val eff = report.optJSONObject(best.id.toString())?.optDouble("efficiency", 0.0) ?: 0.0
            val f = ProdCatalog.facility(best.type) ?: return@forEach
            val cost = ProdCatalog.upgradeCost(f, best.level)
            if (eff > 0.9 && stateDecimal(state, "cash") > cost.multiply(BigDecimal("4"))) {
                addCash(state, cost.negate())
                householdPool = householdPool.add(cost)
                best.level += 1
                state.put("employees", net.requiredWorkers())
                net.save()
            }
        }
    }

    companion object {
        const val WARMUP_STEPS = 400
        const val HOUR_MS = 3_600_000L
        const val GAME_STEP_MS = 15 * 60 * 1000L
        const val REGISTRATION_HOURS = 4
        const val CONVERSION_HOURS = 6
        const val IPO_MIN_OPERATING_HOURS = 72
        const val IPO_REVIEW_HOURS = 12
        val IPO_FEE = BigDecimal("500")
        val CONVERSION_FEE = BigDecimal("1200")
        val IPO_MIN_REVENUE = BigDecimal("500")
        val IPO_MIN_PROFIT = BigDecimal("200")
        val IPO_MIN_CASH = BigDecimal("1000")
        const val MAX_CATCHUP_HOURS = 168L
        const val MAX_CLOCK_DRIFT_MS = 300_000L
        const val EXPLORE_PROBABILITY = 0.30
        val DEFAULT_CONSUMER_SPEND_RATE = BigDecimal("0.00001")
    }
}
