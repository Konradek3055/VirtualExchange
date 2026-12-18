package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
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
        GiantSpec("CRTX", "Coretex", "Procesory do komputerów i serwerów; tnie wafle Formosy.",
            listOf("cpu_fab" to 2, "store" to 1), listOf(0 to 1), "200000", mapOf("wafers" to 15.0)),
        GiantSpec("MMRA", "Memora", "Pamięć RAM z wafli Formosy i własnego krzemu.",
            listOf("silicon_pit" to 2, "ram_fab" to 2, "store" to 1), listOf(0 to 1, 1 to 2), "150000", mapOf("wafers" to 10.0)),
    )
    private val giantSymbols = giants.map { it.symbol }.toSet()
    private val contracts = ArrayList<JSONObject>()
    private var contractSeq = 0
    private var lastEconomyTick = simNow
    /**
     * Zegar giełdy = zegar telefonu. Transakcje, świece i statystyki 24 h żyją w prawdziwym czasie,
     * a gospodarka (produkcja, kopanie, umowy) w przyspieszonym czasie gry [simNow].
     */
    private var marketTs = wallClock()
    /** Ukryta „prawdziwa” wartość aktywa: boty obserwują ją z szumem, a cena za nią podąża. */
    private val fundamentals = HashMap<String, Double>()
    /** Wspólny szok rynku krypto na bieżący krok (losowany raz na krok dla wszystkich monet). */
    private var cryptoShock = 0.0
    private var cryptoJump = 0.0
    private val personas = listOf(
        Persona("Inwestor wartościowy", "Kupuje poniżej wartości, sprzedaje drogo; woli spółki", 0.15, 0.40),
        Persona("Swing / momentum", "Wsiada w trend i wychodzi, gdy słabnie", 0.30, 0.30),
        Persona("Wieloryb krypto", "Duże zlecenia na skrajnych nastrojach: kupuje strach, sprzedaje chciwość", 0.40, 0.05),
        Persona("Kwant / przepływ zleceń", "Gra na przewagę w księdze i powrót do średniej, zleceniami limit", 0.15, 0.25),
    )

    private class BotTrade(val at: Long, val symbol: String, val side: String, val usd: Double)
    private val botTrades = HashMap<Int, ArrayDeque<BotTrade>>()
    /** Średnia cena zakupu pozycji botów („konto:symbol”) i ostatnia decyzja z powodem (mózg botów). */
    private val botCost = HashMap<String, Double>()
    private val botQty = HashMap<String, Double>()
    private val botLastDecision = HashMap<Int, String>()

    /** Kopalnia gracza i sieci kryptowalut. Musi powstać przed blokiem init. */
    private val mining = MiningState()
    /** Serwerownia AI offline (logika 1:1 z serwerem, patrz AiLab.kt). */
    private val aiLab = AiLab().also { it.hardware = { mining.devices } }
    private val aiBank = object : AiBank {
        override fun cash() = (engine.accounts[playerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO).toDouble()
        override fun pay(amount: BigDecimal, to: String) = playerPays(amount, to)
        override fun householdsCash(): BigDecimal = householdPool.max(BigDecimal.ZERO)
        override fun fromHouseholds(amount: BigDecimal) {
            householdPool = householdPool.subtract(amount)
            engine.grantAsset(playerId, LocalEngine.USD, amount)
        }
        override fun sellToMarket(amount: BigDecimal): Boolean {
            if (amount > economyPool) return false
            economyPool = economyPool.subtract(amount)
            engine.grantAsset(playerId, LocalEngine.USD, amount)
            return true
        }
        override fun devices() = mining.devices
        override fun buy(hw: MiningCatalog.Hardware, qty: Int, target: Int, storage: Boolean, extra: (MiningDevice) -> Unit) =
            buyUnits(hw, qty, target, storage, extra)
        override fun price(hw: MiningCatalog.Hardware) = hardwarePrice(hw).toDouble()
        override fun stock(hw: MiningCatalog.Hardware): Int = when (hw.kind) {
            "gpu", "asic" -> if (hw.units > 0) floor(vendorStock(hw) / hw.units).toInt() else 0
            else -> 99                                   // obudowy serwerów i ramy: zawsze od ręki
        }
    }
    private fun aiNowMin(): Double = (simNow - (if (mining.startedAt == 0L) simNow else mining.startedAt)).coerceAtLeast(0L) / 60_000.0

    @Synchronized
    fun aiView(): JSONObject = aiLab.view(aiBank, aiNowMin())

    /** Studio gier i animacji offline (logika 1:1 z serwerem, patrz Studios.kt). */
    private val studio = OfflineStudio()
    private val studioBank = object : StudioBank {
        override fun cashCents(): Long =
            (engine.accounts[playerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO).movePointRight(2).toLong()
        override fun toHouseholds(cents: Long): Long {
            val amount = BigDecimal.valueOf(min(cents, cashCents()).coerceAtLeast(0L), 2)
            playerPays(amount, "households")
            return amount.movePointRight(2).toLong()
        }
        override fun fromHouseholds(cents: Long): Long {
            val amount = BigDecimal.valueOf(cents, 2).min(householdPool.max(BigDecimal.ZERO))
            if (amount.signum() <= 0) return 0L
            householdPool = householdPool.subtract(amount)
            engine.grantAsset(playerId, LocalEngine.USD, amount)
            return amount.movePointRight(2).toLong()
        }
    }

    private fun studioNowMin(): Double {
        if (mining.startedAt == 0L) mining.startedAt = simNow
        return aiNowMin()
    }

    @Synchronized
    fun studioView(): JSONObject = studio.view(studioNowMin())

    @Synchronized
    fun studioAction(op: String, body: JSONObject): JSONObject = studio.action(studioBank, op, body, studioNowMin())

    @Synchronized
    fun studioStore(kind: String): JSONObject = studio.store(kind, studioNowMin())

    @Synchronized
    fun studioStoreAction(id: Long, op: String): JSONObject = when (op) {
        "play" -> studio.play(id, studioNowMin())
        else -> throw pl.virtualexchange.data.ApiError("Kupowanie i oceny gier innych graczy działają w trybie online", 400)
    }

    @Synchronized
    fun aiAction(op: String, body: JSONObject): JSONObject {
        if (mining.startedAt == 0L) mining.startedAt = simNow
        return aiLab.action(aiBank, op, body, aiNowMin(), gameTimeLabel())
    }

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
        Seed("KRN", "Kryon (kopany GPU)", "5000000", "0.85"),
        Seed("FERR", "Ferrum Steelworks", "4000", "22"),
        Seed("SLCA", "Sileca Semiconductors", "3500", "45"),
        Seed("LTHV", "Lithova Systems", "500", "680"),
        Seed("FRMS", "Formosa Foundry", "2400", "180"),
        Seed("NRVA", "Nerovia", "9500", "140"),
        Seed("CRTX", "Coretex", "6000", "95"),
        Seed("MMRA", "Memora", "5000", "60"),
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
        lastEconomyTick = simNow
        mining.ensureNetworks(this::coinPrice)
        backfillMarket(BACKFILL_MS)
        } else {
            require(restoredState.optInt("version") == 1) {
                "Nieobsługiwana wersja zapisu offline"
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
            mining.load(restoredState.optJSONObject("mining"))
            studio.load(restoredState.optJSONObject("studio"))
            restoredState.optJSONObject("botCost")?.let { o -> o.keys().forEach { k -> botCost[k] = o.optDouble(k, 0.0) } }
            restoredState.optJSONObject("botQty")?.let { o -> o.keys().forEach { k -> botQty[k] = o.optDouble(k, 0.0) } }
            aiLab.load(restoredState.optJSONObject("ai_lab"))?.let { legacy ->
                // Zapis sprzed wspólnego magazynu: sprzęt serwerowni przechodzi do kopalni (nowe numery urządzeń).
                val ids = HashMap<Int, Int>()
                val moved = (0 until legacy.length()).map { legacy.getJSONObject(it) }
                for (o in moved) { mining.seq += 1; ids[o.optInt("id")] = mining.seq }
                for (o in moved) {
                    val d = MiningDevice.from(o.put("id", ids.getValue(o.optInt("id"))))
                    if (d.rig != 0) d.rig = ids[d.rig] ?: 0
                    mining.devices.add(d)
                }
            }
            mining.ensureNetworks(this::coinPrice)
            restoredState.optJSONObject("fundamentals")?.let { f ->
                val keys = f.keys()
                while (keys.hasNext()) { val k = keys.next(); fundamentals[k] = f.optDouble(k, 0.0) }
            }
            if (restoredState.optInt("marketVersion", 1) < MARKET_VERSION) {
                // Starsze zapisy miały zegar giełdy przyspieszony razem z grą (świece co 15 minut, czas
                // „z przyszłości”). Historię notowań budujemy od nowa w prawdziwym czasie; salda i zlecenia zostają.
                engine.clearHistory()
                backfillMarket(BACKFILL_MS)
            } else {
                marketTs = max(restoredState.optLong("marketTs", wallClock()), 0L)
                engine.clock = { marketTs }
                added.forEach { symbol -> makers.forEach { requote(it, symbol) } }
                catchUpMarket(max(marketTs, wallClock()))
            }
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
            .put("marketTs", marketTs)
            .put("marketVersion", MARKET_VERSION)
            .put("fundamentals", JSONObject().also { f -> fundamentals.forEach { (k, v) -> f.put(k, v) } })
            .put("mining", mining.toJson())
            .put("ai_lab", aiLab.toJson())
            .put("studio", studio.toJson() ?: JSONObject.NULL)
            .put("botCost", JSONObject().also { o -> botCost.forEach { (k, v) -> o.put(k, v) } })
            .put("botQty", JSONObject().also { o -> botQty.forEach { (k, v) -> o.put(k, v) } })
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
        val place = Founding.modifiers(state)               // siedziba i lokal: klienci w okolicy i poziom płac
        val revenue = (BigDecimal("10").add(BigDecimal(employees).multiply(BigDecimal("1.4")))
            .add(BigDecimal(production).multiply(BigDecimal("5")))
            .add(BigDecimal(research).multiply(BigDecimal("1.8"))))
            .multiply(productivity).multiply(demand).multiply(place.demand).setScale(2, RoundingMode.HALF_UP)
        val sector = when (state.optString("sector", "general")) {
            "technology" -> BigDecimal("1.16")
            "industry" -> BigDecimal("1.04")
            "consumer" -> BigDecimal("1.08")
            "food" -> BigDecimal("0.98")
            "services" -> BigDecimal("1.10")
            else -> BigDecimal.ONE
        }
        val costs = (BigDecimal(employees).multiply(BigDecimal("1.1")).multiply(place.wage)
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

    /** Czego brakuje do IPO – jak production._ipo_missing na serwerze. */
    private fun ipoMissing(state: JSONObject): List<String> {
        val out = ArrayList<String>()
        if (state.optString("legal_form") != "sp_zoo") out += "forma spółki (przekształć działalność jednoosobową)"
        val hours = state.optInt("operating_hours")
        if (hours < IPO_MIN_OPERATING_HOURS) out += "historia działalności $hours/$IPO_MIN_OPERATING_HOURS h"
        val revenue = stateDecimal(state, "revenue_total")
        val profit = revenue.subtract(stateDecimal(state, "expense_total"))
        fun m(v: BigDecimal) = v.setScale(2, RoundingMode.HALF_UP).toPlainString()
        if (revenue < IPO_MIN_REVENUE) out += "przychody ${m(revenue)}/${IPO_MIN_REVENUE.toPlainString()} USD"
        if (profit < IPO_MIN_PROFIT) out += "zysk łącznie ${m(profit)}/${IPO_MIN_PROFIT.toPlainString()} USD"
        if (stateDecimal(state, "cash") < IPO_MIN_CASH) out += "kasa firmy ${m(stateDecimal(state, "cash"))}/${IPO_MIN_CASH.toPlainString()} USD"
        val rep = state.optDouble("reputation", 0.0)
        if (rep < 45.0) out += "reputacja ${String.format(java.util.Locale.ROOT, "%.0f", rep)}/45"
        if (Founding.hasTaxDebt(state)) out += "zaległy podatek"
        return out + Founding.openObligations(state)
    }

    private fun privateBusinessEligible(state: JSONObject): Boolean {
        return state.optString("stage") == "OPERATING" &&
            !Founding.hasTaxDebt(state) && Founding.openObligations(state).isEmpty() &&
            state.optInt("operating_hours") >= IPO_MIN_OPERATING_HOURS &&
            privateBusinessFinancialsEligible(state) &&
            state.optString("ipo_status", "PRIVATE") != "REVIEW" &&
            state.optString("ipo_status", "PRIVATE") != "PUBLIC"
    }

    private fun privateBusinessPayload(id: String, state: JSONObject): JSONObject {
        Founding.ensure(state)
        val (revenue, baseCosts) = companyHourlyRates(state)
        val (rentH, insH) = Founding.fixedHour(state)
        val costs = baseCosts.add(rentH).add(insH)
        val stage = state.optString("stage", "REGISTERING")
        val office = state.optInt("office_level")
        val research = state.optInt("research_level")
        val marketing = state.optInt("marketing_level")
        val production = state.optInt("production_level")
        val logistics = state.optInt("logistics_level")
        val levels = office + research + marketing + production + logistics
        fun next(level: Int) = if (level >= 10) 0L else 500L * (level + 1) * (level + 1)
        val out = JSONObject(state.toString())
        val view = Founding.view(state)
        view.keys().forEach { out.put(it, view.get(it)) }
        val blockers = JSONArray()
        if (Founding.hasTaxDebt(state)) blockers.put("zaległy podatek")
        Founding.openObligations(state).forEach { blockers.put(it) }
        return out
            .put("business_id", id)
            .put("symbol", id)
            .put("company_level", 1 + levels)
            .put("development_index", 100 + office * 18 + research * 28 + marketing * 22 + production * 32 + logistics * 16)
            .put("hourly_revenue", revenue.toPlainString())
            .put("hourly_expenses", costs.toPlainString())
            .put("hourly_profit", revenue.subtract(costs).toPlainString())
            .put("product_quality", (40 + research * 4 + production * 6).coerceAtMost(100))
            .put("registration_hours_left",
                if ((state.optJSONArray("formalities")?.length() ?: 0) > 0 && stage == "REGISTERING") Founding.registrationHoursLeft(state)
                else state.optInt("registration_hours"))
            .put("operating_hours", state.optInt("operating_hours"))
            .put("ipo_hours_left", state.optInt("ipo_review_hours"))
            .put("ipo_eligible", privateBusinessEligible(state))
            .put("can_convert_to_sp_zoo", state.optString("legal_form") == "jdg")
            .put("next_costs", JSONObject().put("office", next(office)).put("research", next(research))
                .put("marketing", next(marketing)).put("production", next(production)).put("logistics", next(logistics)))
            .put("max_level", 10)
            .put("max_employees", Founding.modifiers(state).maxEmployees)
            .put("ipo_blockers", blockers)
            .put("ipo_missing", JSONArray(ipoMissing(state)))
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
    private fun takenCompanyNames(): Set<String> = privateBusinesses.values
        .filter { it.optString("stage") != "LIQUIDATED" }
        .map { Founding.registerKey(it.optString("country").ifEmpty { Founding.DEFAULT_COUNTRY }, it.optString("name")) }.toSet()

    @Synchronized
    fun foundingPreview(body: JSONObject): JSONObject = try {
        Founding.preview(Founding.validate(body, takenCompanyNames()))
    } catch (e: Founding.Error) { throw EngineError(e.message ?: "Błędny wniosek") }

    /**
     * Wniosek o założenie firmy (jak production.found_company): wybory gracza z konsekwencjami, opłaty z góry,
     * potem formalności trwające godziny gry (Founding.kt). Kapitał trafia do kasy firmy.
     */
    fun foundPrivateCompany(body: JSONObject, ownerId: Int = playerId): JSONObject {
        val app = try { Founding.validate(body, takenCompanyNames()) }
            catch (e: Founding.Error) { throw EngineError(e.message ?: "Błędny wniosek") }
        val account = engine.accounts[ownerId] ?: throw EngineError("Konto właściciela nie istnieje")
        val ownedPrivate = privateBusinesses.values.count { it.optInt("owner_id", -1) == ownerId }
        val ownedPublic = engine.assets.values.count { it.creatorId == ownerId }
        val maxCompanies = if (account.isBot) 3 else 5
        if (ownedPrivate + ownedPublic >= maxCompanies)
            throw EngineError("Limit firm tego właściciela został wykorzystany")
        val capital = BigDecimal(app.capital)
        val fee = Founding.feesDue(app)
        val total = capital.add(fee)
        if (account.bal(LocalEngine.USD).available < total)
            throw EngineError("Potrzebujesz ${total.toPlainString()} USD na kapitał startowy i opłaty rejestracyjne")
        engine.spendUsd(ownerId, total)
        governmentTreasury = governmentTreasury.add(fee)

        val id = "BIZ-${++privateBusinessSeq}"
        val employees = if (app.legalForm == "sp_zoo") 2 else 1
        val state = JSONObject()
            .put("name", app.name)
            .put("description", app.description)
            .put("owner_id", ownerId)
            .put("owner_name", account.name)
            .put("sector", app.sector)
            .put("legal_form", app.legalForm)
            .put("stage", "REGISTERING")
            .put("ipo_status", "PRIVATE")
            .put("registered_at", simNow)
            .put("registration_hours", 0)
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
            .put("events", JSONArray().put("Złożono wniosek o rejestrację (opłaty ${fee.toPlainString()} USD)"))
        val fields = Founding.init(app)
        fields.keys().forEach { state.put(it, fields.get(it)) }
        privateBusinesses[id] = state
        return privateBusinessPayload(id, state)
    }

    /** Testy i zrzuty ekranu: wniosek z typowymi wyborami (notariusz – bez wezwań sądu, hala dla produkcji). */
    internal fun foundPrivateCompany(name: String, description: String, sector: String, legalForm: String,
                                     capital: BigDecimal, ownerId: Int = playerId): JSONObject =
        foundPrivateCompany(JSONObject().put("name", name).put("description", description).put("sector", sector)
            .put("legal_form", legalForm).put("contract", "notariusz").put("capital", capital.toPlainString())
            .put("premises", if (sector == "services") "biuro" else "hala"), ownerId)

    /** Decyzje gracza w formalnościach i prowadzeniu firmy: poprawka, zgłoszenie, lokal, podatek, wypłata. */
    @Synchronized
    fun privateFoundingAction(id: String, op: String, body: JSONObject, ownerId: Int = playerId): JSONObject {
        val key = id.uppercase()
        val state = privateBusinesses[key] ?: throw EngineError("Nie znaleziono prywatnej firmy")
        if (state.optInt("owner_id", -1) != ownerId) throw EngineError("Nie jesteś właścicielem firmy")
        settleEconomy()
        Founding.ensure(state)
        if (op == "withdraw") {
            if (state.optString("stage") !in listOf("OPERATING", "IPO_REVIEW"))
                throw EngineError("Wypłaty są możliwe, gdy firma działa (spółka notowana wypłaca dywidendę akcjonariuszom)")
            val amount = body.optString("amount").toBigDecimalOrNull() ?: throw EngineError("Nieprawidłowa kwota")
            if (amount.signum() <= 0 || amount > BigDecimal("1000000000") || amount.stripTrailingZeros().scale().coerceAtLeast(0) > 2)
                throw EngineError("Kwota: od 0,01 do 1 000 000 000 USD, maks. 2 miejsca po przecinku")
            if (Founding.hasTaxDebt(state)) throw EngineError("Najpierw spłać zaległy podatek – urząd zablokował wypłaty")
            val cash = stateDecimal(state, "cash")
            if (cash < amount) throw EngineError("Za mało środków w kasie firmy")
            val tax = Founding.withdrawTax(state, amount)
            state.put("cash", cash.subtract(amount).toPlainString())
                .put("withdrawn_total", Founding.money(stateDecimal(state, "withdrawn_total").add(amount)).toPlainString())
            if (tax.signum() > 0) {
                householdPool = householdPool.add(tax)
                state.put("tax_dividend_total", Founding.money(stateDecimal(state, "tax_dividend_total").add(tax)).toPlainString())
            }
            engine.grantAsset(ownerId, LocalEngine.USD, amount.subtract(tax))
            Founding.event(state, "Wypłata dla właściciela ${amount.toPlainString()} USD" +
                if (tax.signum() > 0) " (podatek od dywidendy ${tax.toPlainString()} USD)" else "")
            return privateBusinessPayload(key, state)
        }
        if (op !in listOf("amend", "submit", "premises", "tax_form")) throw EngineError("Nieznana operacja")
        val fee = try { Founding.act(JSONObject(state.toString()), op, body) }   // najpierw na kopii
            catch (e: Founding.Error) { throw EngineError(e.message ?: "Błąd") }
        val cash = stateDecimal(state, "cash")
        if (fee > cash) throw EngineError("Firma potrzebuje ${fee.toPlainString()} USD na przeprowadzkę (kasa: ${cash.toPlainString()} USD)")
        Founding.act(state, op, body)
        if (fee.signum() > 0) {
            state.put("cash", cash.subtract(fee).toPlainString())
                .put("expense_total", stateDecimal(state, "expense_total").add(fee).stripTrailingZeros().toPlainString())
            householdPool = householdPool.add(fee)
        }
        return privateBusinessPayload(key, state)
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
            Founding.ensure(state)
            val cap = Founding.modifiers(state).maxEmployees
            if (employees + count > cap) throw EngineError("Lokal mieści $cap osób – przenieś firmę do większego (Formalności → Lokal)")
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
        if (Founding.hasTaxDebt(state)) throw EngineError("Najpierw spłać zaległy podatek")
        Founding.ensure(state)
        val (minimum, label) = Founding.conversionCapital(state)
        val need = minimum.add(CONVERSION_FEE)
        if (stateDecimal(state, "cash") < need)
            throw EngineError("Przekształcenie w $label wymaga co najmniej ${need.toPlainString()} USD w kasie " +
                "(kapitał zakładowy ${minimum.toPlainString()} USD i opłata ${CONVERSION_FEE.toPlainString()} USD)")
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
            // Wyniki pogorszyły się w trakcie przeglądu: opłata pokryła pracę audytora, więc nie wraca.
            state.put("stage", "OPERATING")
                .put("ipo_status", "REJECTED")
                .put("ipo_reject_reason", "Wyniki firmy spadły poniżej progów IPO w trakcie przeglądu. Opłata za przegląd nie podlega zwrotowi.")
                .put("ipo_review_hours", 0)
                .put("ipo_due_at", 0L)
            return
        }
        try {
            engine.createAsset(ownerId, ticker, state.optString("name"), state.optString("description"), supply)
        } catch (error: Exception) {
            // Debiut nie doszedł do skutku z przyczyn technicznych (np. zajęty symbol) – firma odzyskuje opłatę.
            state.put("stage", "OPERATING")
                .put("ipo_status", "REJECTED")
                .put("ipo_reject_reason", "Giełda odrzuciła debiut: ${error.message ?: "błąd rejestracji"}. Opłata wróciła do kasy firmy.")
                .put("ipo_review_hours", 0)
                .put("ipo_due_at", 0L)
                .put("cash", stateDecimal(state, "cash").add(IPO_FEE).toPlainString())
            governmentTreasury = governmentTreasury.subtract(IPO_FEE)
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
            repeat(8) { traderAction(ticker) }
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
                        val sector = sectors[index % sectors.size]
                        foundPrivateCompany(JSONObject()
                            .put("name", names[index % names.size])
                            .put("description", "Przedsiębiorstwo prowadzone autonomicznie przez ${bot.name}.")
                            .put("sector", sector)
                            .put("legal_form", "sp_zoo")
                            .put("premises", if (sector == "services") "biuro" else "hala")
                            .put("capital", "5500"), botId)
                    } catch (_: EngineError) { }
                }
                return@forEachIndexed
            }

            owned.forEach { (id, state) ->
                // Bot pilnuje obowiązków urzędowych (CRBR) jak gracz – zgłasza, gdy przyjdzie termin.
                Founding.ensure(state)
                state.optJSONArray("formalities")?.let { f ->
                    for (k in 0 until f.length()) {
                        val step = f.getJSONObject(k)
                        if (step.getString("status") in listOf("todo", "late"))
                            try { Founding.act(state, "submit", JSONObject().put("step", step.getString("id"))) } catch (_: Founding.Error) { }
                    }
                }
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
            if (state.optString("stage") == "LIQUIDATED" || state.optString("stage") == "PUBLIC") return@forEach
            Founding.ensure(state)
            val legacy = state.optString("stage") == "REGISTERING" && (state.optJSONArray("formalities")?.length() ?: 0) == 0
            if (legacy || state.optString("stage") == "CONVERTING") {
                val previousStage = state.optString("stage")
                val left = (state.optInt("registration_hours", REGISTRATION_HOURS) - 1).coerceAtLeast(0)
                state.put("registration_hours", left)
                if (left == 0) {
                    if (previousStage == "CONVERTING") {
                        state.put("legal_form", "sp_zoo")
                        Founding.onConverted(state)
                    }
                    state.put("stage", "OPERATING").put("operating_since", simNow)
                }
            }
            // Formalności (rejestracja) i obowiązki po starcie; kara za spóźnienie z kasy firmy.
            val wasRegistering = state.optString("stage") == "REGISTERING"
            val fine = Founding.hour(state).min(stateDecimal(state, "cash").max(BigDecimal.ZERO))
            if (wasRegistering && state.optString("stage") == "OPERATING") state.put("operating_since", simNow)
            if (fine.signum() > 0) {
                state.put("cash", stateDecimal(state, "cash").subtract(fine).toPlainString())
                    .put("expense_total", stateDecimal(state, "expense_total").add(fine).stripTrailingZeros().toPlainString())
                householdPool = householdPool.add(fine)
            }
        }
        // Księga godziny: przychody i koszty z usług i produkcji (różnica sum), potem czynsz, ZUS i podatek.
        // Także spółki po IPO założone przez graczy (jak na serwerze: notowana spółka dalej płaci czynsz i CIT).
        val taxBooks = (privateBusinesses.values.filter { it.optString("stage") in listOf("OPERATING", "IPO_REVIEW") } +
            companyDevelopment.values.filter { it.has("formalities") })
            .associateWith { stateDecimal(it, "revenue_total") to stateDecimal(it, "expense_total") }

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
        economyHourCompanies(keys)
        productionHour()
        settleFounding(taxBooks)
        giantDecisions()
        botBusinessDecisions()
    }

    /** Czynsz, ZUS właściciela i księga podatkowa prywatnych firm za mijającą godzinę (jak production.economy_hour). */
    private fun settleFounding(books: Map<JSONObject, Pair<BigDecimal, BigDecimal>>) {
        // Debiut kopiuje stan firmy do spółek giełdowych – rozliczamy tylko obiekty, które nadal są w grze.
        val live = (privateBusinesses.values + companyDevelopment.values).toSet()
        for ((state, start) in books) {
            if (state !in live || state.optString("stage") !in listOf("OPERATING", "IPO_REVIEW", "PUBLIC")) continue
            val revenue = stateDecimal(state, "revenue_total").subtract(start.first)
            var expense = stateDecimal(state, "expense_total").subtract(start.second)
            val (rentH, insH) = Founding.fixedHour(state)
            for ((kind, amount) in listOf("rent_paid_total" to rentH, "insurance_paid_total" to insH)) {
                val paid = amount.min(stateDecimal(state, "cash").max(BigDecimal.ZERO))
                if (paid.signum() <= 0) continue
                state.put("cash", stateDecimal(state, "cash").subtract(paid).toPlainString())
                    .put(kind, Founding.money(stateDecimal(state, kind).add(paid)).toPlainString())
                householdPool = householdPool.add(paid)
                expense = expense.add(paid)
            }
            val tax = Founding.taxHour(state, revenue, expense, stateDecimal(state, "cash"))
            if (tax.signum() > 0) {
                state.put("cash", stateDecimal(state, "cash").subtract(tax).toPlainString())
                householdPool = householdPool.add(tax)
                expense = expense.add(tax)
            }
            state.put("expense_total", start.second.add(expense).stripTrailingZeros().toPlainString())
        }
    }

    private fun economyHourCompanies(keys: List<String>) {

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
                val issuerCash = engine.accounts[issuerId]?.bal(LocalEngine.USD)?.available?.setScale(2, RoundingMode.DOWN) ?: BigDecimal.ZERO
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
    }

    /** Zegar giełdy (prawdziwy czas): wykresy, transakcje i statystyki 24 h. */
    val clockMs: Long get() = marketTs

    /** Zegar gry (przyspieszony): produkcja, kopanie, umowy, rejestracja firm. */
    val gameClockMs: Long get() = simNow

    /** Dogania zegar telefonu. Nigdy nie cofa historii transakcji. */
    @Synchronized
    fun syncClock() {
        val realNow = wallClock()
        if (realNow > marketTs) marketTs = realNow
        engine.clock = { marketTs }
    }

    /** Suma USD w kontach, puli gospodarki i kasach wszystkich spółek. */
    @Synchronized
    fun economyTotal(): BigDecimal {
        var total = engine.issuedUsd().add(economyPool).add(householdPool).add(governmentTreasury)
        companyDevelopment.values.forEach { total = total.add(stateDecimal(it, "cash")) }
        privateBusinesses.values.forEach { total = total.add(stateDecimal(it, "cash")) }
        return total
    }

    /** Rozbicie sumy USD (diagnostyka testów). */
    @Synchronized
    fun economyBreakdown(): String = "engine=${engine.issuedUsd()} pool=$economyPool hh=$householdPool gov=$governmentTreasury " +
        "companies=" + companyDevelopment.entries.joinToString(",") { it.key + ":" + it.value.optString("cash") } +
        " private=" + privateBusinesses.entries.joinToString(",") { it.key + ":" + it.value.optString("cash") }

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

    /**
     * Jeden krok symulacji (co ok. 1,5 s w aplikacji):
     *  - gospodarka przesuwa się o [GAME_STEP_MS] czasu gry (albo o jawne [simulatedMs]),
     *  - giełda dogania prawdziwy zegar: wartości fundamentalne, kwotowania makerów i zlecenia botów.
     */
    @Synchronized
    fun step(simulatedMs: Long = 0L) {
        simNow += if (simulatedMs > 0L) simulatedMs else GAME_STEP_MS
        // Na zamrożonym zegarze (testy) giełda i tak idzie naprzód o MIN_TICK_MS na krok.
        val target = max(marketTs + MIN_TICK_MS, wallClock())
        if (target - marketTs > CATCHUP_TICK_MS) catchUpMarket(target) else marketTick(target)
        settleEconomy()
        val stepMs = if (simulatedMs > 0L) simulatedMs else GAME_STEP_MS
        miningTick(stepMs)
        aiLab.step(aiBank, stepMs / HOUR_MS.toDouble(), aiNowMin(), gameTimeLabel(), playerEmployees())
        if (studio.state != null) studio.step(studioBank, stepMs / HOUR_MS.toDouble(), studioNowMin())
        engine.prune()
    }

    private fun px(v: BigDecimal): BigDecimal = v.setScale(if (v >= BigDecimal.ONE) 2 else 6, RoundingMode.HALF_UP)

    /** Parametry rynku instrumentu: dzienna zmienność, częstość transakcji (na sekundę) i głębokość poziomu w USD. */
    private class MarketProfile(val vol: Double, val rate: Double, val levelUsd: Double)

    private fun profile(symbol: String): MarketProfile = when {
        symbol == "BTC" -> MarketProfile(0.030, 0.55, 30000.0)
        symbol == "ETH" -> MarketProfile(0.038, 0.42, 16000.0)
        symbol in MiningCatalog.coinSymbols -> MarketProfile(0.060, 0.20, 2500.0)
        symbol in giantSymbols -> MarketProfile(0.024, 0.16, 2200.0)
        engine.assets[symbol]?.creatorId != null -> MarketProfile(0.040, 0.06, 700.0)
        else -> MarketProfile(0.017, 0.24, 9000.0)
    }

    /** Wartość, do której ciąży fundament: wycena z wyników spółki albo cena odniesienia. */
    private fun fundamentalTarget(symbol: String): Pair<Double, Double>? {
        val fair = companyDevelopment[symbol]?.optDouble("fair_value", 0.0) ?: 0.0
        if (fair > 0.0) return fair to ln(2.0) / (2 * 86400.0)         // spółki z wynikami: półokres 2 doby
        val ref = referencePrice(symbol)?.toDouble() ?: return null
        return ref to ln(2.0) / (20 * 86400.0)                          // pozostałe: bardzo słabe kotwiczenie
    }

    private fun fundamentalOf(symbol: String): Double {
        fundamentals[symbol]?.takeIf { it > 0.0 }?.let { return it }
        val start = engine.assets[symbol]?.lastPrice?.takeIf { it.signum() > 0 }?.toDouble()
            ?: referencePrice(symbol)?.toDouble() ?: return 0.0
        fundamentals[symbol] = start
        return start
    }

    /** Ewolucja wartości fundamentalnej: proces Ornsteina–Uhlenbecka w logarytmie + rzadkie „wiadomości” (skoki). */
    private fun evolveFundamental(symbol: String, dtSec: Double) {
        val f0 = fundamentalOf(symbol)
        if (f0 <= 0.0 || dtSec <= 0.0) return
        val p = profile(symbol)
        val sigma = p.vol / sqrt(86_400.0)
        var lf = ln(f0)
        fundamentalTarget(symbol)?.let { (target, kappa) ->
            if (target > 0.0) lf += min(1.0, kappa * dtSec) * (ln(target) - lf)
        }
        if (isCrypto(symbol)) {
            // Krypto porusza się razem: wspólny czynnik rynku (korelacja ~0,75) + własny szum monety,
            // a wiadomości dla całego rynku krypto uderzają we wszystkie monety (altcoiny mocniej).
            lf += sigma * sqrt(dtSec) * (CRYPTO_RHO * cryptoShock + sqrt(1 - CRYPTO_RHO * CRYPTO_RHO) * rnd.nextGaussian())
            lf += cryptoJump * (p.vol / profile("BTC").vol)
        } else {
            lf += sigma * sqrt(dtSec) * rnd.nextGaussian()
        }
        // Wiadomości: średnio ok. 2 na dobę na instrument, typowa skala ~1/3 dziennej zmienności.
        if (rnd.nextDouble() < 2.0 * dtSec / 86_400.0) lf += rnd.nextGaussian() * p.vol * 0.35
        fundamentals[symbol] = exp(lf)
    }

    private fun isCrypto(symbol: String) = symbol == "BTC" || symbol == "ETH" || symbol in MiningCatalog.coinSymbols


    private fun drawCryptoShock(dtSec: Double) {
        cryptoShock = rnd.nextGaussian()
        // Wiadomości z rynku krypto (regulacje, ETF, hakerzy): ok. 0,7 na dobę.
        cryptoJump = if (rnd.nextDouble() < 0.7 * dtSec / 86_400.0) rnd.nextGaussian() * profile("BTC").vol * 0.5 else 0.0
    }

    /**
     * Indeks nastrojów krypto 0–100 (strach ↔ chciwość): odchylenie BTC i koszyka monet od średniej
     * z ostatnich godzin, wygładzone. Wpływa na tłum (FOMO / panika) i decyzje wieloryba.
     */
    private fun updateSentiment(dtSec: Double) {
        val btc = fundamentalOf("BTC").takeIf { it > 0.0 } ?: return
        val basket = listOf("BTC", "ETH", "VXC", "KRN").mapNotNull { s -> fundamentalOf(s).takeIf { it > 0.0 }?.let { s to ln(it) } }
        val k = min(1.0, dtSec / (6 * 3600.0))
        var score = 0.0
        basket.forEach { (s, lv) ->
            val key = "~ema:$s"
            val ema = fundamentals[key] ?: lv
            fundamentals[key] = ema + k * (lv - ema)
            score += (lv - ema) / (profile(s).vol * 1.5)
        }
        if (basket.isEmpty() || btc <= 0.0) return
        val target = 50.0 + 50.0 * kotlin.math.tanh(score / basket.size)
        val prev = fundamentals["~sentiment"] ?: 50.0
        fundamentals["~sentiment"] = prev + min(1.0, dtSec / 900.0) * (target - prev)
    }

    private fun sentiment(): Double = fundamentals["~sentiment"] ?: 50.0

    @Synchronized
    fun cryptoSentiment(): JSONObject {
        val v = sentiment()
        val label = when {
            v < 20 -> "Skrajny strach"; v < 40 -> "Strach"; v < 60 -> "Neutralnie"; v < 80 -> "Chciwość"; else -> "Skrajna chciwość"
        }
        return JSONObject().put("value", v).put("label", label)
            .put("coins", JSONArray().also { a -> listOf("BTC", "ETH", "VXC", "KRN").forEach { s ->
                val ema = fundamentals["~ema:$s"]; val f = fundamentalOf(s)
                if (ema != null && f > 0.0) a.put(JSONObject().put("symbol", s).put("vs_avg", exp(ln(f) - ema) - 1.0))
            } })
    }

    /** Trwały wpływ zlecenia na wartość (duże zakupy gracza lub wyprzedaż górników przesuwają rynek na dłużej). */
    private fun permanentImpact(symbol: String, signedUsd: Double, strength: Double = 1.0) {
        val f = fundamentalOf(symbol)
        if (f <= 0.0 || signedUsd == 0.0) return
        val p = profile(symbol)
        val depth = p.levelUsd * 6.0
        val move = (0.30 * p.vol * strength * signedUsd / depth).coerceIn(-0.15, 0.15)
        fundamentals[symbol] = f * (1.0 + move)
    }

    /** Zlecenie gracza (z interfejsu) – po realizacji wpływa trwale na wartość aktywa. */
    @Synchronized
    fun playerOrder(symbol: String, side: String, type: String, quantity: BigDecimal, price: BigDecimal?): PlaceResult {
        val result = engine.placeOrder(playerId, symbol, side, type, quantity, price)
        val usd = result.fills.sumOf { it.price.multiply(it.quantity).toDouble() }
        if (usd > 0.0) permanentImpact(result.order.symbol, if (side == "buy") usd else -usd)
        return result
    }

    private fun marketTick(target: Long) {
        val dt = (target - marketTs) / 1000.0
        marketTs = target
        engine.clock = { marketTs }
        val universe = botUniverse()
        drawCryptoShock(dt)
        universe.forEach { evolveFundamental(it, dt) }
        updateSentiment(dt)
        cancelStaleTraderOrders()
        universe.forEach { symbol ->
            // Makerzy odświeżają kwotowania co kilka sekund albo gdy któraś strona księgi się wyczerpała.
            val (bids, asks) = engine.orderBook(symbol, 2)
            if (bids.size < 2 || asks.size < 2 || rnd.nextDouble() < min(1.0, dt / 4.0)) {
                requote(makers[rnd.nextInt(makers.size)], symbol)
            }
            val n = poisson(profile(symbol).rate * dt).coerceAtMost(8)
            repeat(n) { traderAction(symbol) }
        }
    }

    /** Nadrabianie przerwy (aplikacja była zamknięta): do [CATCHUP_MAX_MS] wstecz, krokiem minutowym. */
    private fun catchUpMarket(target: Long) {
        val from = max(marketTs, target - CATCHUP_MAX_MS)
        marketTs = from
        engine.clock = { marketTs }
        var t = from
        while (t < target) {
            val next = min(target, t + 60_000L)
            val dt = (next - t) / 1000.0
            marketTs = t + (next - t) / 2
            val universe = botUniverse()
            drawCryptoShock(dt)
            universe.forEach { evolveFundamental(it, dt) }
            updateSentiment(dt)
            universe.forEach { symbol ->
                requote(makers[rnd.nextInt(makers.size)], symbol)
                // W trybie nadrabiania kilka transakcji na minutę wystarcza na pełne świece z knotami.
                val n = poisson(profile(symbol).rate * dt).coerceAtMost(3)
                repeat(n) { traderAction(symbol) }
            }
            t = next
        }
        marketTs = target
        engine.clock = { marketTs }
        cancelStaleTraderOrders()
    }

    /** Historia notowań dla nowej gry: kilka godzin realnego handlu botów przed teraz. */
    private fun backfillMarket(spanMs: Long) {
        val now = wallClock()
        marketTs = now - spanMs
        engine.clock = { marketTs }
        botUniverse().forEach { symbol -> fundamentalOf(symbol); makers.forEach { requote(it, symbol) } }
        catchUpMarket(now)
    }

    private fun poisson(mean: Double): Int {
        if (mean <= 0.0) return 0
        if (mean > 30.0) return max(0, (mean + sqrt(mean) * rnd.nextGaussian()).toInt())
        val l = exp(-mean)
        var k = 0
        var p = 1.0
        do { k++; p *= rnd.nextDouble() } while (p > l)
        return k - 1
    }

    /** Zlecenia limit botów-traderów żyją krótko (jak prawdziwe zlecenia „przy cenie”). */
    private fun cancelStaleTraderOrders() {
        val cutoff = marketTs - 90_000L
        traders.forEach { id ->
            engine.ordersOf(id, 60).filter { (it.status == "OPEN" || it.status == "PARTIAL") && it.createdAt < cutoff }
                .forEach { try { engine.cancelOrder(id, it.id) } catch (_: EngineError) { } }
        }
    }

    /**
     * Market maker: drabinka 6 poziomów po obu stronach wokół własnej oceny ceny
     * (ostatnia cena + zaszumiona obserwacja fundamentu + korekta zapasu).
     */
    private fun requote(maker: Int, symbol: String) {
        engine.openOrdersOf(maker, symbol).forEach { engine.cancelOrder(maker, it.id) }
        val asset = engine.assets[symbol] ?: return
        val f = fundamentalOf(symbol)
        if (f <= 0.0) return
        val last = asset.lastPrice.takeIf { it.signum() > 0 }?.toDouble() ?: f
        val p = profile(symbol)
        val observed = f * (1.0 + rnd.nextGaussian() * 0.0015)
        val held = engine.accounts[maker]?.bal(symbol)?.let { it.available.add(it.locked) } ?: BigDecimal.ZERO
        val inventoryShare = if (asset.supply.signum() > 0) held.divide(asset.supply, 8, RoundingMode.DOWN).toDouble() else 0.0
        val sigmaMin = p.vol / sqrt(1440.0)
        // Za dużo akcji w zapasie → taniej, za mało → drożej (ochrona przed wyprzedaniem zapasu).
        val skew = ((0.35 - inventoryShare) * 0.6 * sigmaMin).coerceIn(-2 * sigmaMin, 2 * sigmaMin)
        val mid = (last * 0.55 + observed * 0.45) * (1.0 + skew)
        val tick = if (mid >= 1.0) 0.01 else 0.000001
        val half = max(tick / mid, sigmaMin * 0.22)
        val gap = max(tick / mid, sigmaMin * 0.45)
        val usd = engine.accounts[maker]?.bal(LocalEngine.USD)?.available?.toDouble() ?: 0.0
        val sellable = engine.accounts[maker]?.bal(symbol)?.available?.toDouble() ?: 0.0
        var usdLeft = usd * 0.02
        var qtyLeft = sellable * 0.05
        for (i in 0 until 6) {
            val off = half + i * gap * (0.8 + rnd.nextDouble() * 0.4)
            val size = p.levelUsd * (0.5 + 0.35 * i) * (0.7 + rnd.nextDouble() * 0.6)
            val bid = px(BigDecimal.valueOf(mid * (1.0 - off)))
            val ask = px(BigDecimal.valueOf(mid * (1.0 + off)))
            val bidQty = BigDecimal.valueOf(min(size, usdLeft) / bid.toDouble().coerceAtLeast(1e-9)).setScale(4, RoundingMode.DOWN)
            val askQty = BigDecimal.valueOf(min(size / ask.toDouble(), qtyLeft)).setScale(4, RoundingMode.DOWN)
            if (bid.signum() > 0 && bidQty.signum() > 0) try {
                engine.placeOrder(maker, symbol, "buy", "limit", bidQty, bid); usdLeft -= bidQty.toDouble() * bid.toDouble()
            } catch (_: EngineError) { }
            if (askQty.signum() > 0) try {
                engine.placeOrder(maker, symbol, "sell", "limit", askQty, ask); qtyLeft -= askQty.toDouble()
            } catch (_: EngineError) { }
        }
    }

    private data class BotSignal(val value: Double, val shortTrend: Double, val longTrend: Double,
                                 val valueGap: Double, val bookImbalance: Double)

    private fun signalFor(traderId: Int, symbol: String): BotSignal {
        val asset = engine.assets[symbol] ?: return BotSignal(0.0, 0.0, 0.0, 0.0, 0.0)
        val history = engine.recentTrades(symbol, 64).asReversed()
        val prices = history.map { it.price.toDouble() }.filter { it.isFinite() && it > 0.0 }
        val reference = fundamentalOf(symbol).takeIf { it > 0.0 } ?: asset.lastPrice.takeIf { it.signum() > 0 }?.toDouble()
            ?: return BotSignal(0.0, 0.0, 0.0, 0.0, 0.0)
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

    /** Osobowości botów-traderów (kolejność = kolejność kont w [traders]). */
    private class Persona(val strategy: String, val reason: String, val cryptoWeight: Double, val stockWeight: Double)

    private fun rememberBotTrade(trader: Int, symbol: String, side: String, usd: Double) {
        val q = botTrades.getOrPut(trader) { ArrayDeque() }
        q.addFirst(BotTrade(marketTs, symbol, side, usd))
        while (q.size > 6) q.removeLast()
    }

    private fun equityOf(id: Int): Double {
        val acct = engine.accounts[id] ?: return 0.0
        var total = 0.0
        engine.assets.keys.forEach { s ->
            val b = acct.bal(s)
            val q = b.available.add(b.locked).toDouble()
            if (q > 0.0) total += q * (engine.assets[s]?.lastPrice?.toDouble() ?: 0.0)
        }
        val usd = acct.bal(LocalEngine.USD)
        return total + usd.available.add(usd.locked).toDouble()
    }

    @Synchronized
    fun botOverview(): JSONArray {
        val out = JSONArray()
        val mood = sentiment()
        traders.forEachIndexed { index, id ->
            val persona = personas.getOrNull(index) ?: personas.last()
            val universe = botUniverse().filter { s -> if (index == 2) isCrypto(s) else true }
            val best = universe.map { it to signalFor(id, it) }.maxByOrNull { kotlin.math.abs(it.second.value) }
            val symbol = best?.first ?: "BTC"
            val signal = best?.second ?: BotSignal(0.0, 0.0, 0.0, 0.0, 0.0)
            val value = if (index == 2) ((50.0 - mood) / 250.0).coerceIn(-0.25, 0.25) else signal.value
            val decision = when { value > 0.001 -> "KUPUJ"; value < -0.001 -> "SPRZEDAJ"; else -> "OBSERWUJ" }
            val equity = equityOf(id)
            val baseKey = "~base:$id"
            val base = fundamentals[baseKey] ?: equity.also { fundamentals[baseKey] = it }
            val acct = engine.accounts[id]
            val top = engine.assets.keys.mapNotNull { s ->
                val b = acct?.bal(s) ?: return@mapNotNull null
                val q = b.available.add(b.locked).toDouble()
                val v = q * (engine.assets[s]?.lastPrice?.toDouble() ?: 0.0)
                if (v > 0.0) s to v else null
            }.sortedByDescending { it.second }.take(3)
            out.put(JSONObject().put("name", acct?.name ?: "Bot ${index + 1}")
                .put("strategy", persona.strategy).put("symbol", symbol).put("decision", decision)
                .put("signal", value).put("confidence", (kotlin.math.abs(value) / 0.02 * 100.0).coerceIn(0.0, 100.0))
                .put("short_trend", signal.shortTrend).put("long_trend", signal.longTrend)
                .put("value_gap", signal.valueGap).put("book_imbalance", signal.bookImbalance).put("reason", persona.reason)
                .put("equity", equity).put("pnl", equity - base).put("pnl_pct", if (base > 0) (equity / base - 1) * 100 else 0.0)
                .put("last_decision", botLastDecision[id] ?: "")
                .put("cash", acct?.bal(LocalEngine.USD)?.available?.toDouble() ?: 0.0)
                .put("top", JSONArray().also { a -> top.forEach { (s, v) -> a.put(JSONObject().put("symbol", s).put("usd", v)) } })
                .put("recent", JSONArray().also { a -> botTrades[id]?.forEach { tr ->
                    a.put(JSONObject().put("symbol", tr.symbol).put("side", tr.side).put("usd", tr.usd).put("at", tr.at)) } }))
        }
        return out
    }

    /**
     * Zlecenie na danym instrumencie. Połowa ruchu to tłum (szum, na krypto podatny na FOMO i panikę),
     * reszta to cztery boty z osobowościami: inwestor wartości, momentum, wieloryb krypto i kwant.
     */
    private fun traderAction(symbol: String) {
        if (traders.isEmpty()) return
        val asset = engine.assets[symbol] ?: return
        val f = fundamentalOf(symbol)
        val last = asset.lastPrice.takeIf { it.signum() > 0 }?.toDouble() ?: f
        if (last <= 0.0) return
        val p = profile(symbol)
        val sigmaMin = p.vol / sqrt(1440.0)
        val crypto = isCrypto(symbol)
        val mood = sentiment()
        var limitOffset: Double? = null
        var persona = -1
        val side: String
        var usd: Double
        if (rnd.nextDouble() < 0.5) {
            // Tłum: losowa strona (na krypto przechylona przez nastroje), gruby ogon wielkości.
            val buyProb = if (crypto) (0.5 + (mood - 50.0) / 220.0).coerceIn(0.3, 0.7) else 0.5
            side = if (rnd.nextDouble() < buyProb) "buy" else "sell"
            usd = p.levelUsd * min(3.0, 0.08 * exp(rnd.nextGaussian() * 1.0))
            if (rnd.nextDouble() < 0.35) limitOffset = sigmaMin * (rnd.nextDouble() * 1.2 - 0.3)
        } else {
            val weights = personas.map { if (crypto) it.cryptoWeight else it.stockWeight }
            var r = rnd.nextDouble() * weights.sum()
            persona = weights.indices.first { r -= weights[it]; r <= 0 || it == weights.size - 1 }
            if (persona >= traders.size) return
            when (persona) {
                0 -> {
                    val gap = (f * (1.0 + rnd.nextGaussian() * 0.003) - last) / last
                    if (kotlin.math.abs(gap) < sigmaMin * 0.6) return
                    side = if (gap > 0) "buy" else "sell"
                    usd = p.levelUsd * min(2.5, 0.3 + kotlin.math.abs(gap) / sigmaMin * 0.25)
                }
                1 -> {
                    val recent = engine.recentTrades(symbol, 30)
                    if (recent.size < 6) return
                    val trend = recent.first().price.toDouble() / recent.last().price.toDouble() - 1.0
                    if (kotlin.math.abs(trend) < sigmaMin * 0.5) return
                    side = if (trend > 0) "buy" else "sell"
                    usd = p.levelUsd * min(1.5, 0.2 + kotlin.math.abs(trend) / sigmaMin * 0.12)
                }
                2 -> {
                    if (crypto) {
                        // Wieloryb: rzadko, ale dużo – kupuje skrajny strach, sprzedaje skrajną chciwość.
                        when {
                            mood < 28 -> { side = "buy"; usd = p.levelUsd * (2.0 + rnd.nextDouble() * 3.0) }
                            mood > 74 -> { side = "sell"; usd = p.levelUsd * (2.0 + rnd.nextDouble() * 3.0) }
                            rnd.nextDouble() < 0.25 -> {
                                val gap = (f - last) / last
                                side = if (gap >= 0) "buy" else "sell"; usd = p.levelUsd * (0.6 + rnd.nextDouble())
                                limitOffset = sigmaMin * 0.4
                            }
                            else -> return
                        }
                    } else {
                        val gap = (f - last) / last
                        if (kotlin.math.abs(gap) < sigmaMin * 2) return
                        side = if (gap > 0) "buy" else "sell"; usd = p.levelUsd * 1.5
                    }
                }
                else -> {
                    // Kwant: przewaga w księdze + powrót krótkiego ruchu do średniej, zleceniem limit przy najlepszej cenie.
                    val (bids, asks) = engine.orderBook(symbol, 5)
                    val bq = bids.sumOf { it.quantity.toDouble() }; val aq = asks.sumOf { it.quantity.toDouble() }
                    val imb = if (bq + aq > 0) (bq - aq) / (bq + aq) else 0.0
                    val recent = engine.recentTrades(symbol, 12)
                    val short = if (recent.size >= 4) recent.first().price.toDouble() / recent.last().price.toDouble() - 1.0 else 0.0
                    val s = imb * 0.6 - (short / sigmaMin) * 0.4
                    if (kotlin.math.abs(s) < 0.15) return
                    side = if (s > 0) "buy" else "sell"
                    usd = p.levelUsd * (0.3 + min(1.0, kotlin.math.abs(s)) * 0.6)
                    limitOffset = sigmaMin * 0.05
                }
            }
        }
        if (usd <= 0.0) return
        val qty = BigDecimal.valueOf(usd / last).setScale(4, RoundingMode.DOWN)
        if (qty.signum() <= 0) return
        // Mózg (jak na serwerze, BotBrain = bot_brain.py): bot z osobowością najpierw pilnuje swojej pozycji –
        // realizuje zysk, ucina stratę, zmniejsza za duży udział – i nie dokupuje ponad limit portfela.
        var side2 = side; var qty2 = qty; var off2 = limitOffset
        var why = ""
        if (persona >= 0) {
            val me = traders[persona]
            val bal = engine.accounts[me]?.bal(symbol)
            val held = bal?.let { it.available.add(it.locked).toDouble() } ?: 0.0
            val equity = equityOf(me)
            val weight = if (equity > 0) held * last / equity else 0.0
            // Zlecenia z limitem wykonują się później – uzgadniamy zapamiętaną pozycję z saldem (jak serwer).
            val (avg, tracked) = BotBrain.reconcile(botCost["$me:$symbol"] ?: 0.0, botQty["$me:$symbol"] ?: 0.0, held, last)
            botCost["$me:$symbol"] = avg; botQty["$me:$symbol"] = tracked
            val recent = engine.recentTrades(symbol, 8)
            val shortTrend = if (recent.size >= 2) recent.first().price.toDouble() / recent.last().price.toDouble() - 1.0 else 0.0
            val d = BotBrain.manage(persona, last, avg, held, weight, f, shortTrend, if (crypto) mood else null)
            val free = bal?.available ?: BigDecimal.ZERO
            if (d != null && free.signum() > 0) {
                side2 = "sell"; off2 = null; why = d.text
                qty2 = free.multiply(BigDecimal.valueOf(d.fraction)).setScale(4, RoundingMode.DOWN)
                if (qty2.signum() <= 0) return
            } else if (side == "buy" && !BotBrain.allowBuy(persona, weight)) {
                botLastDecision[me] = "$symbol: pozycja to już ${"%.0f".format(weight * 100)}% portfela – nie dokupuję"
                return
            } else {
                why = "${if (side == "buy") "Kupuję" else "Sprzedaję"} $symbol (${personas.getOrNull(persona)?.strategy ?: "bot"})"
                // Cierpliwy inwestor wartościowy: zlecenie z limitem tuż przy kursie (kwant ma już własne).
                if (persona == 0 && off2 == null) {
                    off2 = BotBrain.limitOffset(0.5)
                    why += "; zlecenie z limitem"
                }
            }
        }
        fun affords(id: Int): Boolean {
            val acct = engine.accounts[id] ?: return false
            return if (side2 == "buy") acct.bal(LocalEngine.USD).available.toDouble() > usd * 1.05 else acct.bal(symbol).available >= qty2
        }
        // Bot z osobowością gra własnym kontem; tłum korzysta z dowolnego konta, które stać na zlecenie.
        val trader = if (persona >= 0) traders[persona].takeIf { affords(it) } ?: return
        else {
            val start = rnd.nextInt(traders.size)
            (0 until traders.size).map { traders[(start + it) % traders.size] }.firstOrNull { affords(it) } ?: return
        }
        try {
            val off = off2
            val heldBefore = engine.accounts[trader]?.bal(symbol)?.let { it.available.add(it.locked).toDouble() } ?: 0.0
            val res = if (off != null) {
                val price = px(BigDecimal.valueOf(if (side2 == "buy") last * (1.0 - off) else last * (1.0 + off)))
                if (price.signum() > 0) engine.placeOrder(trader, symbol, side2, "limit", qty2, price) else null
            } else {
                engine.placeOrder(trader, symbol, side2, "market", qty2, null)
            }
            if (persona >= 0) {
                val filled = res?.filled?.toDouble() ?: 0.0
                if (filled > 0) {
                    val key = "$trader:$symbol"
                    botCost[key] = BotBrain.updateCost(botCost[key] ?: last, heldBefore, side2, filled, res!!.avgPrice!!.toDouble())
                    botQty[key] = if (side2 == "buy") heldBefore + filled else max(0.0, heldBefore - filled)
                }
                if (filled > 0 || off2 != null) botLastDecision[trader] = why
                rememberBotTrade(trader, symbol, side2, if (filled > 0) res!!.value.toDouble() else usd)
            }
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

    /** Pracownicy firm gracza z zakładami – obsługuje ich asystent AI (jak ai_lab._employees). */
    private fun playerEmployees(): Int = (companyDevelopment.values + privateBusinesses.values)
        .filter { it.optInt("owner_id", -1) == playerId && hasProduction(it) }.sumOf { it.optInt("employees", 1) }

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

    // ---------------------------------------------------------------- drzewa rozwoju

    /** Czy to firma gracza (prywatna albo notowana spółka gracza). */
    private fun isPlayerCompany(state: JSONObject): Boolean {
        if (state.optInt("owner_id", -1) == playerId) return true
        val key = state.optString("key")
        if (key.isNotEmpty() && engine.assets[key.uppercase()]?.creatorId == playerId) return true
        return companyDevelopment.entries.any { it.value === state && engine.assets[it.key]?.creatorId == playerId }
    }

    private fun sectorOf(state: JSONObject) = state.optString("sector", "industry").ifBlank { "industry" }

    /** Poziomy węzłów firmy gracza (zarządzanie z pól *_level); stare zapisy zaliczają zbudowane zakłady. */
    private fun researchLevels(state: JSONObject): Map<String, Int> {
        if (!isPlayerCompany(state)) return emptyMap()
        val r = state.optJSONObject("research") ?: run {
            val tree = Research.sectorTree(sectorOf(state))
            val lv = LinkedHashMap<String, Int>(); lv["base"] = 1
            state.optJSONObject("tech")?.optJSONArray("done")?.let { a -> for (i in 0 until a.length()) lv[a.getString(i)] = 1 }
            networkOf(state).nodes.forEach { n ->
                val u = tree.nodes.firstOrNull { n.type in it.unlocks } ?: Research.unlockersOf(n.type).firstOrNull()
                if (u != null) Research.withPrerequisites(tree, u.id, lv)
            }
            val o = JSONObject().put("levels", JSONObject().also { j -> lv.forEach { (k, v) -> j.put(k, v) } })
            state.put("research", o); o
        }
        val out = HashMap<String, Int>()
        r.optJSONObject("levels")?.let { j -> val ks = j.keys(); while (ks.hasNext()) { val k = ks.next(); out[k] = j.optInt(k) } }
        Research.management.nodes.forEach { n -> n.field?.let { out[n.id] = state.optInt(it) } }
        return out
    }

    private fun setLevel(state: JSONObject, node: Research.Node, level: Int) {
        if (node.field != null) { state.put(node.field, level); return }
        researchLevels(state)
        state.getJSONObject("research").getJSONObject("levels").put(node.id, level)
    }

    private fun techEffects(state: JSONObject): Research.Effects = Research.effects(researchLevels(state), sectorOf(state))

    private fun requiredWorkersOf(state: JSONObject, net: ProdNetwork): Int =
        kotlin.math.ceil(net.requiredWorkers() * techEffects(state).workers).toInt()

    /** Czy firma może budować dany zakład (węzeł odblokowujący zbadany albo dywersyfikacja dla podstawowych). */
    private fun facilityLock(state: JSONObject, type: String): String? {
        if (!isPlayerCompany(state)) return null
        val lv = researchLevels(state)
        val unlockers = Research.unlockersOf(type)
        if (unlockers.isEmpty() || unlockers.any { (lv[it.id] ?: 0) >= 1 }) return null
        val tier = ProdCatalog.facility(type)?.tier ?: 9
        if (tier <= 1 && techEffects(state).diversify) return null
        val own = Research.sectorTree(sectorOf(state)).nodes.firstOrNull { type in it.unlocks }
        return own?.name ?: "Dywersyfikacja (spoza branży)"
    }

    /** Postęp badań co godzinę gry. */
    private fun researchHour(state: JSONObject) {
        val r = state.optJSONObject("research") ?: return
        val active = r.optJSONObject("active") ?: return
        val left = active.optDouble("left", 0.0) - techEffects(state).speed
        if (left > 0) { active.put("left", left); return }
        finishResearch(state, active)
    }

    private fun finishResearch(state: JSONObject, active: JSONObject) {
        val node = Research.anyNode(active.optString("id")) ?: return
        setLevel(state, node, active.optInt("to"))
        state.getJSONObject("research").remove("active")
    }

    @Synchronized
    fun techView(key: String): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val lv = researchLevels(state)
        val active = state.optJSONObject("research")?.optJSONObject("active")
        val employees = state.optInt("employees", 1)
        val reputation = state.optDouble("reputation", 50.0)
        val cash = stateDecimal(state, "cash")
        val built = networkOf(state).nodes.map { it.type }.toSet()
        val fx = techEffects(state)
        val trees = JSONArray()
        Research.treesFor(sectorOf(state)).forEach { tree ->
            val nodes = JSONArray()
            tree.nodes.forEach { n ->
                val level = lv[n.id] ?: 0
                val reqs = JSONArray()
                n.requires.forEach { (r, l) -> reqs.put(JSONObject().put("label", "${Research.anyNode(r)?.name ?: r} poz. $l").put("ok", (lv[r] ?: 0) >= l)) }
                if (n.minEmployees > 0) reqs.put(JSONObject().put("label", "${n.minEmployees} pracowników (masz $employees)").put("ok", employees >= n.minEmployees))
                if (n.minReputation > 0) reqs.put(JSONObject().put("label", "Reputacja ${n.minReputation.toInt()} (masz ${reputation.toInt()})").put("ok", reputation >= n.minReputation))
                val cost = n.cost(level)
                if (level < n.max && cost > 0) reqs.put(JSONObject().put("label", "${fmtInt(cost)} USD w kasie").put("ok", cash.toDouble() >= cost))
                val isActive = active?.optString("id") == n.id
                val prereqOk = n.requires.all { (r, l) -> (lv[r] ?: 0) >= l } && employees >= n.minEmployees && reputation >= n.minReputation
                val status = when {
                    isActive -> "active"
                    level >= n.max -> "done"
                    prereqOk -> "available"
                    level > 0 -> "done"
                    else -> "locked"
                }
                val total = active?.optDouble("total", 1.0) ?: 1.0
                nodes.put(JSONObject().put("id", n.id).put("name", n.name).put("icon", n.icon).put("level", level).put("max", n.max)
                    .put("cost", cost).put("hours", n.hoursFor(level) / fx.speed)
                    .put("effect", n.effectText(maxOf(1, level))).put("next_effect", if (level < n.max) n.effectText(level + 1) else "")
                    .put("description", n.description).put("col", n.col).put("row", n.row)
                    .put("requires", JSONArray().also { a -> n.requires.forEach { a.put(it.first) } })
                    .put("unlocks", JSONArray().also { a -> n.unlocks.forEach { u -> a.put(JSONObject().put("id", u)
                        .put("name", ProdCatalog.facility(u)?.name ?: u).put("icon", ProdCatalog.facility(u)?.icon ?: "").put("built", u in built)) } })
                    .put("checks", reqs).put("status", status).put("can_upgrade", prereqOk && level < n.max)
                    .put("progress", if (isActive) 1.0 - (active?.optDouble("left", 0.0) ?: 0.0) / total else if (level >= n.max) 1.0 else level.toDouble() / n.max)
                    .put("hours_left", if (isActive) (active?.optDouble("left", 0.0) ?: 0.0) / fx.speed else n.hoursFor(level) / fx.speed)
                    .put("speedup_cost", if (isActive) speedupCost(n, active!!).toDouble() else 0.0))
            }
            trees.put(JSONObject().put("id", tree.id).put("name", tree.name).put("icon", tree.icon).put("nodes", nodes))
        }
        return JSONObject().put("key", key).put("name", state.optString("name", key)).put("cash", cash.toPlainString())
            .put("sector", Research.sectorNames[sectorOf(state)] ?: sectorOf(state))
            .put("employees", employees).put("reputation", reputation).put("speed", fx.speed)
            .put("active", active?.optString("id") ?: JSONObject.NULL)
            .put("trees", trees).put("nodes", trees.getJSONObject(0).getJSONArray("nodes"))
    }

    private fun fmtInt(v: Double) = String.format(java.util.Locale.US, "%,.0f", v).replace(',', ' ')

    /** Natychmiastowe ukończenie: połowa kosztu poziomu za każdą pozostałą część czasu. */
    private fun speedupCost(n: Research.Node, active: JSONObject): BigDecimal {
        val share = active.optDouble("left", 0.0) / active.optDouble("total", 1.0).coerceAtLeast(1e-9)
        val base = maxOf(n.cost(active.optInt("to") - 1), 200.0)
        return BigDecimal.valueOf(base * 0.5 * share).setScale(2, RoundingMode.HALF_UP)
    }

    @Synchronized
    fun layoutNetwork(key: String): JSONObject {
        val state = ownedCompanyState(key, requireOperating = false)
        val net = networkOf(state)
        val depth = HashMap<Int, Int>()
        net.processingOrder().forEach { n ->
            val parents = net.links.filter { it.to == n.id }.mapNotNull { depth[it.from] }
            depth[n.id] = if (parents.isEmpty()) 0 else parents.max() + 1
        }
        val columns = net.nodes.groupBy { depth[it.id] ?: 0 }
        columns.forEach { (col, nodes) ->
            // Kolejność w kolumnie: według średniej pozycji dostawców, żeby linie się nie krzyżowały.
            nodes.sortedBy { n -> net.links.filter { it.to == n.id }.mapNotNull { l -> net.nodes.firstOrNull { it.id == l.from }?.y }.average().takeIf { !it.isNaN() } ?: n.y }
                .forEachIndexed { i, n -> n.x = 24.0 + col * 240.0; n.y = 24.0 + i * 150.0 }
        }
        net.save()
        return productionView(key)
    }

    /** Panel dewelopera: dodaje gotówkę graczowi (poza obiegiem gospodarki – tylko do testów). */
    @Synchronized
    fun devGrant(amount: java.math.BigDecimal): JSONObject {
        engine.grantAsset(playerId, LocalEngine.USD, amount)
        return JSONObject().put("ok", true).put("usd", engine.accounts[playerId]?.bal(LocalEngine.USD)?.available?.toPlainString())
    }

    /** Panel dewelopera: przewija czas gry o [hours] godzin (gospodarka, badania, kopalnia). */
    @Synchronized
    fun devAdvance(hours: Double): JSONObject {
        val steps = (hours.coerceIn(0.0, 168.0) * HOUR_MS / GAME_STEP_MS).toInt()
        repeat(steps) { step() }
        return JSONObject().put("ok", true).put("steps", steps)
    }

    /** Tylko testy: zalicza węzeł wraz z wymaganiami. */
    @Synchronized
    internal fun completeTechForTest(key: String, id: String) {
        val state = ownedCompanyState(key, requireOperating = false)
        val lv = HashMap(researchLevels(state))
        Research.withPrerequisites(Research.sectorTree(sectorOf(state)), id, lv)
        lv.forEach { (k, v) -> Research.anyNode(k)?.let { n -> if (v > 0) setLevel(state, n, maxOf(v, researchLevels(state)[k] ?: 0)) } }
    }

    /** Badanie kolejnego poziomu węzła; [speedup] kończy trwające badanie od razu (za opłatą). */
    @Synchronized
    fun startResearch(key: String, id: String, speedup: Boolean = false): JSONObject {
        val state = ownedCompanyState(key, requireOperating = true)
        val n = Research.treesFor(sectorOf(state)).firstNotNullOfOrNull { it.node(id) } ?: throw EngineError("Nieznany węzeł drzewa")
        val lv = researchLevels(state)
        val r = state.getJSONObject("research")
        r.optJSONObject("active")?.let { a ->
            if (speedup && a.optString("id") == id) {
                val cost = speedupCost(n, a)
                spendCash(state, cost, "przyspieszenie badań")
                householdPool = householdPool.add(cost)
                finishResearch(state, a)
                return techView(key)
            }
            throw EngineError("Trwa już badanie: ${Research.anyNode(a.optString("id"))?.name}")
        }
        val level = lv[id] ?: 0
        if (level >= n.max) throw EngineError("Maksymalny poziom")
        val missing = n.requires.filter { (q, l) -> (lv[q] ?: 0) < l }
        if (missing.isNotEmpty()) throw EngineError("Najpierw: " + missing.joinToString { (q, l) -> "${Research.anyNode(q)?.name} poz. $l" })
        if (state.optInt("employees", 1) < n.minEmployees) throw EngineError("Potrzeba ${n.minEmployees} pracowników")
        if (state.optDouble("reputation", 50.0) < n.minReputation) throw EngineError("Potrzeba reputacji ${n.minReputation.toInt()}")
        val cost = BigDecimal.valueOf(n.cost(level)).setScale(2, RoundingMode.HALF_UP)
        if (cost.signum() > 0) {
            spendCash(state, cost, "badania: ${n.name}")
            householdPool = householdPool.add(cost)
            state.put("invested", stateDecimal(state, "invested").add(cost).toPlainString())
        }
        val hours = n.hoursFor(level)
        r.put("active", JSONObject().put("id", id).put("to", level + 1).put("left", hours).put("total", hours))
        if (hours <= 0.0) finishResearch(state, r.getJSONObject("active"))
        return techView(key)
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
            .put("required_workers", requiredWorkersOf(state, net))
            .put("locked", JSONObject().also { o ->
                ProdCatalog.facilities.forEach { f -> facilityLock(state, f.id)?.let { o.put(f.id, it) } }
            })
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
        facilityLock(state, type)?.let { throw EngineError("Ten zakład wymaga badania: $it (zakładka Drzewo)") }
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
        // Tylko pełne centy: kasa firmy jest księgowana z dokładnością do 0,01 USD.
        val usd = engine.accounts[acc]?.bal(LocalEngine.USD)?.available?.setScale(2, RoundingMode.DOWN) ?: return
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

        // Faza 1: produkcja w kolejności łańcucha.
        for ((state, net) in active) {
            val book = books.getValue(state)
            val reports = JSONObject()
            val employees = state.optInt("employees", 1)
            val fx = techEffects(state)
            researchHour(state)
            val required = requiredWorkersOf(state, net).coerceAtLeast(1)
            val staffing = min(1.0, employees.toDouble() / required)
            val research = 1.0 + 0.03 * state.optInt("research_level")
            val logistics = 1.0 + 0.05 * state.optInt("logistics_level")
            val inbox = HashMap<Int, HashMap<String, Double>>()
            val byId = net.nodes.associateBy { it.id }

            fun nodeNeed(n: ProdNode, good: String): Double {
                val f = ProdCatalog.facility(n.type) ?: return 0.0
                val mult = ProdCatalog.levelMult(n.level) * staffing
                return when {
                    good == ProdCatalog.ENERGY -> f.energy * ProdCatalog.levelMult(n.level) * fx.energy
                    f.storeCapacity > 0 && ProdCatalog.good(good)?.consumer == true ->
                        f.storeCapacity * mult * logistics * fx.retail
                    else -> (f.inputs[good] ?: 0.0) * mult * research
                }
            }

            for (node in net.processingOrder()) {
                val f = ProdCatalog.facility(node.type) ?: continue
                val rep = NodeReport()
                val box = inbox.getOrPut(node.id) { HashMap() }
                val mult = ProdCatalog.levelMult(node.level) * staffing

                // Energia: z połączonej elektrowni, a brakująca część z sieci.
                val energyNeed = f.energy * ProdCatalog.levelMult(node.level) * fx.energy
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
                        val cap = f.storeCapacity * mult * logistics * energyRatio * fx.retail * Founding.modifiers(state).demand.toDouble()
                        book.retailCapacity += cap
                        rep.efficiency = min(1.0, staffing * energyRatio)
                        rep.status = if (cap > 0) "Sprzedaż do ${cap.r3()} szt./h" else "Brak personelu lub prądu"
                    }
                    f.hashrate > 0 -> {
                        val hash = f.hashrate * ProdCatalog.levelMult(node.level) * min(1.0, energyRatio) * min(1.0, staffing)
                        book.hashrate += hash
                        rep.efficiency = min(1.0, energyRatio) * min(1.0, staffing)
                        rep.status = if (hash > 0) "Moc ${(hash * COMPANY_FARM_MH).r3()} MH/s w sieci VXC" else "Brak prądu"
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
                        val boost = fx.output * (if (f.inputs.isEmpty()) fx.raw else 1.0)
                        f.outputs.forEach { (g, q) -> outputs[g] = q * scale * boost }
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
            // Koparki firm (VexHash) zgłaszają moc do sieci VXC; nagrody rozdziela sieć w miningTick.
            state.put("farm_hash", book.hashrate * COMPANY_FARM_MH)
            // Magazyn ma ograniczoną pojemność; nadwyżka się marnuje (koszt złego planowania).
            net.stock.keys.toList().forEach { g -> net.stock[g] = min(net.stock[g] ?: 0.0, 5000.0 * fx.storage) }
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
            // Asystent AI gracza obniża płace w jego firmach (jak production.py: ai_cut).
            val aiCut = if (state.optInt("owner_id", -1) == playerId) 1.0 - aiLab.wageDiscount() else 1.0
            val wages = ProdCatalog.WAGE.multiply(BigDecimal(state.optInt("employees", 1)))
                .multiply(BigDecimal.valueOf(officeDiscount * aiCut)).multiply(Founding.modifiers(state).wage)
                .setScale(2, RoundingMode.HALF_UP)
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
                // Wartość godziwa: gotówka + ok. 2000 h gry obecnego zysku (zdyskontowane przyszłe wyniki), na akcję.
                val fair = (stateDecimal(state, "cash").toDouble() + kotlin.math.max(0.0, ema) * 2000.0) / shares * techEffects(state).valuation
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
        seed("FRMS", "CRTX", "wafers", 2.0)
        seed("FRMS", "MMRA", "wafers", 1.0)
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
                    .multiply(BigDecimal.valueOf(techEffects(sellerState).penalty))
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

    // ================================================================ kopanie kryptowalut (gracz)

    private fun coinPrice(symbol: String): Double = engine.assets[symbol]?.lastPrice?.toDouble() ?: 0.0

    /** Konto reszty sieci górników (NPC): dostaje ich nagrody i sprzedaje część na giełdzie. */
    private fun minerAccount(): Int {
        engine.accounts.values.firstOrNull { it.isBot && it.name == MINERS_NAME }?.let { return it.id }
        return engine.createAccount(MINERS_NAME, true, BigDecimal.ZERO).id
    }

    private fun gameDay(): Long = (simNow - mining.startedAt).coerceAtLeast(0L) / (24 * HOUR_MS) + 1

    private fun gameTimeLabel(t: Long = simNow): String {
        val rel = (t - mining.startedAt).coerceAtLeast(0L)
        val day = rel / (24 * HOUR_MS) + 1
        val minutes = (rel % (24 * HOUR_MS)) / 60_000L
        return "dzień $day, %02d:%02d".format(minutes / 60, minutes % 60)
    }

    private fun gameMinutes(): Double = (simNow - mining.startedAt).coerceAtLeast(0L) / 60_000.0

    /** Wypłata z kasy gospodarstw domowych na konto gracza (tyle, ile jest). */
    private fun paidByHouseholds(cents: Long): BigDecimal {
        var amount = BigDecimal.valueOf(cents).movePointLeft(2)
        if (amount > householdPool) amount = householdPool.max(BigDecimal.ZERO)
        if (amount.signum() <= 0) return BigDecimal.ZERO
        householdPool = householdPool.subtract(amount)
        engine.grantAsset(playerId, LocalEngine.USD, amount)
        return amount
    }

    /** Kara gracza dla gospodarstw domowych (tyle, ile ma na koncie). */
    private fun penaltyToHouseholds(cents: Long): BigDecimal {
        val cash = engine.accounts[playerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO
        val amount = BigDecimal.valueOf(cents).movePointLeft(2).min(cash)
        if (amount.signum() <= 0) return BigDecimal.ZERO
        playerPays(amount, "households")
        return amount
    }

    /** Farma obliczeń i hosting (jak mining._compute_hour): płacą firmy z gospodarki, kary tam wracają. */
    private fun computeTick(hours: Double) {
        if (mining.devices.none { MiningCatalog.hw(it.model)?.kind == "cpu" } && mining.compute == null) return
        val st = Compute.load(mining.compute)
        val now = gameMinutes()
        Compute.refreshOffers(st, playerId.toLong(), now, mining.cpuCoresOf("compute"))
        val stopped = mining.tripped || mining.noPower
        val (done, failed) = Compute.work(st, if (stopped) 0.0 else (mining.cpuCores["compute"] ?: 0.0) * hours, now)
        var earned = 0.0
        done.forEach { j ->
            val got = paidByHouseholds(j.optLong("reward_cents"))
            earned += got.toDouble()
            mining.event(simNow, "Ukończono zlecenie „${j.optString("title")}” dla ${j.optString("client")}: +${fmt2(got)} USD.", "good")
        }
        failed.forEach { j ->
            val paid = penaltyToHouseholds(j.optLong("penalty_cents"))
            st.put("penalties_cents", st.optLong("penalties_cents") + paid.movePointRight(2).toLong())
            mining.event(simNow, "Minął termin zlecenia „${j.optString("title")}” – kara ${fmt2(paid)} USD dla ${j.optString("client")}.", "bad")
        }
        val cents = Compute.hostingHour(st, if (stopped) 0.0 else mining.cpuCores["hosting"] ?: 0.0, mining.hostingUp && !stopped, hours)
        if (cents > 0) earned += paidByHouseholds(cents).toDouble()
        if (earned > 0) mining.hourAcc.put("revenue", mining.hourAcc.optDouble("revenue", 0.0) + earned)
        mining.compute = st
    }

    /** Widok farmy obliczeń i hostingu (jak mining._compute_view). */
    private fun computeView(): JSONObject {
        val st = Compute.load(mining.compute)
        val now = gameMinutes()
        val compute = mining.cpuCoresOf("compute"); val hosting = mining.cpuCoresOf("hosting")
        Compute.refreshOffers(st, playerId.toLong(), now, compute)
        fun arr(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }
        val offers = JSONArray(arr(st.getJSONArray("offers")).map { o ->
            JSONObject(o.toString()).put("reward", o.optLong("reward_cents") / 100.0).put("penalty", o.optLong("penalty_cents") / 100.0)
                .put("need_hours", if (compute > 0) Math.round(o.optLong("core_hours").toDouble() / compute * 10) / 10.0 else JSONObject.NULL)
        })
        val active = JSONArray(arr(st.getJSONArray("active")).map { j ->
            JSONObject(j.toString()).put("reward", j.optLong("reward_cents") / 100.0).put("penalty", j.optLong("penalty_cents") / 100.0)
                .put("hours_left", Math.round(max(0.0, j.optDouble("deadline") - now) / 6.0) / 10.0)
                .put("pct", Math.round(1000.0 * j.optDouble("progress") / max(1L, j.optLong("core_hours"))) / 10.0)
        })
        val h = st.getJSONObject("hosting")
        return JSONObject().put("cores", JSONObject().put("compute", compute).put("hosting", hosting))
            .put("active_cores", JSONObject(mining.cpuCores as Map<*, *>)).put("offers", offers).put("active", active)
            .put("max_active", Compute.MAX_ACTIVE).put("done", st.optInt("done")).put("failed", st.optInt("failed"))
            .put("earned", st.optLong("earned_cents") / 100.0).put("penalties", st.optLong("penalties_cents") / 100.0)
            .put("refresh_hours", Math.round((Compute.REFRESH_HOURS - (now / 60.0) % Compute.REFRESH_HOURS) * 10) / 10.0)
            .put("hosting", JSONObject().put("plan_price", h.optInt("plan_cents") / 100.0)
                .put("market_price", Compute.MARKET_PLAN_CENTS / 100.0).put("plans", (hosting / Compute.PLAN_CORES).toInt())
                .put("occupied", Math.round(h.optDouble("occupied") * 10) / 10.0).put("reputation", Math.round(h.optDouble("reputation") * 10) / 10.0)
                .put("earned", h.optLong("earned_cents") / 100.0).put("last_hour", h.optLong("last_hour_cents") / 100.0)
                .put("plan_cores", Compute.PLAN_CORES).put("up", mining.hostingUp))
    }

    /** Wypłata z konta gracza na rzecz gospodarki (prąd, czynsz, sprzęt) – pieniądz nie znika. */
    private fun playerPays(amount: BigDecimal, to: String, seller: JSONObject? = null) {
        if (amount.signum() <= 0) return
        engine.spendUsd(playerId, amount)
        when {
            seller != null -> addCash(seller, amount)
            to == "households" -> householdPool = householdPool.add(amount)
            else -> economyPool = economyPool.add(amount)
        }
    }

    /**
     * Krok kopalni: [gameMs] czasu gry. Liczy moc, prąd, temperaturę i zużycie sprzętu,
     * potem bloki w każdej sieci (Poisson), nagrody, trudność, halving i reakcję reszty górników.
     */
    private fun miningTick(gameMs: Long) {
        if (mining.startedAt == 0L) mining.startedAt = simNow
        val hours = gameMs / HOUR_MS.toDouble()
        if (hours <= 0.0) return
        val loc = mining.loc()
        val all = mining.units()
        var heatKw = all.sumOf { it.watts } / 1000.0
        // Przekroczona moc przyłącza: bezpiecznik wyłącza całą lokalizację.
        val wasTripped = mining.tripped
        mining.tripped = heatKw > loc.maxKw + 1e-9
        if (mining.tripped && !wasTripped) mining.event(simNow, "Wybiło bezpiecznik: ${"%.1f".format(heatKw)} kW > ${loc.maxKw} kW przyłącza. Zdejmij część sprzętu albo przenieś się.", "bad")
        // Prąd + czynsz z konta gracza; gdy zabraknie pieniędzy, koparki stają.
        val running = if (mining.tripped) emptyList() else all.filter { it.watts > 0.0 }
        heatKw = running.sumOf { it.watts } / 1000.0
        val powerCost = BigDecimal.valueOf(heatKw * hours * loc.power).setScale(2, RoundingMode.HALF_UP)
        val rent = BigDecimal.valueOf(loc.rentPerDay * hours / 24.0).setScale(2, RoundingMode.HALF_UP)
        val bill = powerCost.add(rent)
        val cash = engine.accounts[playerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO
        val wasNoPower = mining.noPower
        mining.noPower = bill.signum() > 0 && cash < bill
        if (mining.noPower) {
            if (!wasNoPower) mining.event(simNow, "Brak środków na prąd (${fmt2(bill)} USD) – koparki stoją.", "bad")
        } else if (bill.signum() > 0) {
            playerPays(powerCost, "households")
            playerPays(rent, "households")
            mining.powerCostTotal += bill.toDouble()
        }
        val active = if (mining.noPower) emptyList() else running
        val activeHeat = active.sumOf { it.watts } / 1000.0
        // Temperatura dąży do stanu ustalonego (bezwładność cieplna ~30 min gry).
        val targetT = mining.computeTemperature(activeHeat)
        mining.temperature += (targetT - mining.temperature) * min(1.0, hours * 2.0)
        val throttle = mining.throttle(mining.temperature)
        // Zużycie i awarie.
        active.forEach { u ->
            val parts = if (MiningCatalog.hw(u.device.model)?.kind == "rig") mining.gpusOn(u.device.id).filter { !it.broken } else listOf(u.device)
            parts.forEach { d ->
                d.hours += hours
                d.condition = max(0.0, d.condition - mining.wear(mining.temperature, u.device.mode) * hours * 100.0 / 100.0)
                if (d.condition < 25.0 && rnd.nextDouble() < (25.0 - d.condition) * 0.0006 * hours) {
                    d.broken = true
                    mining.event(simNow, "Awaria: ${MiningCatalog.hw(d.model)?.name} (stan ${d.condition.toInt()}%). Naprawa przywróci sprzęt.", "bad")
                }
            }
        }
        val playerHash = HashMap<String, Double>()
        active.filter { !it.cpu }.forEach { u -> playerHash[u.coin] = (playerHash[u.coin] ?: 0.0) + u.hash * throttle }
        // Serwery CPU: rdzenie, które naprawdę liczyły, i czy hosting działał bez przerwy (jak mining._farm_hour).
        mining.cpuCores = listOf("compute", "hosting").associateWith { role ->
            active.filter { it.cpu && it.device.cpuRole() == role }.sumOf { it.cores * throttle }
        }
        val hostingUnits = all.filter { it.cpu && it.device.cpuRole() == "hosting" }
        mining.hostingUp = hostingUnits.isNotEmpty() && hostingUnits.all { u -> active.any { it.device === u.device } } && throttle > 0.6
        computeTick(hours)

        // Sieci: bloki, nagrody, trudność, halving.
        val companyFarms = companyDevelopment.values.filter { it.optDouble("farm_hash", 0.0) > 0.0 } +
            privateBusinesses.values.filter { it.optDouble("farm_hash", 0.0) > 0.0 }
        var minedUsd = 0.0
        MiningCatalog.coins.forEach { c ->
            val net = mining.networks[c.symbol] ?: return@forEach
            if (!engine.assets.containsKey(c.symbol)) return@forEach
            val mine = playerHash[c.symbol] ?: 0.0
            val companies = if (c.symbol == ProdCatalog.COIN) companyFarms.sumOf { it.optDouble("farm_hash", 0.0) } else 0.0
            net.playerHash = mine; net.companyHash = companies
            val total = net.npcHash + mine + companies
            val minutes = hours * 60.0
            val expected = minutes / c.blockMinutes * total / max(1e-9, net.difficultyHash)
            val blocks = MiningState.poisson(rnd, expected)
            val solo = mining.poolMode[c.symbol] == "solo"
            var toPlayer = 0.0; var toNpc = 0.0
            val toCompanies = HashMap<JSONObject, Double>()
            repeat(blocks) {
                net.height += 1
                val r = net.reward
                val shareMine = if (total > 0) mine / total else 0.0
                var who = "sieć"
                if (solo) {
                    if (rnd.nextDouble() < shareMine) { toPlayer += r; who = "Ty (solo)" } else toNpc += r
                } else {
                    // Pula: wypłata proporcjonalna do mocy, 2% prowizji operatora puli.
                    toPlayer += r * shareMine * 0.98
                    toNpc += r * (1.0 - shareMine) + r * shareMine * 0.02
                    if (rnd.nextDouble() < shareMine) who = "Twoja pula"
                }
                if (companies > 0 && total > 0) {
                    companyFarms.forEach { st ->
                        val part = r * st.optDouble("farm_hash", 0.0) / total
                        toCompanies[st] = (toCompanies[st] ?: 0.0) + part
                        toNpc -= part
                    }
                    if (who == "sieć" && rnd.nextDouble() < companies / max(1e-9, total - mine)) who = "Firmy"
                }
                if (net.log.size >= 25) net.log.removeLast()
                net.log.addFirst(JSONObject().put("height", net.height).put("t", gameTimeLabel()).put("who", who).put("reward", r))
                net.windowBlocks += 1
                // Halving: nagroda spada o połowę co [halvingBlocks] bloków.
                if (net.height % c.halvingBlocks == 0L) {
                    net.reward /= 2.0
                    mining.event(simNow, "Halving ${c.symbol}: nagroda za blok spada do ${"%.6f".format(net.reward)} ${c.symbol}.", "warn")
                }
            }
            net.windowMinutes += minutes
            // Dostrajanie trudności co [retargetBlocks] bloków (jak w Bitcoinie co 2016).
            if (net.windowBlocks >= c.retargetBlocks) {
                val ratio = (net.windowBlocks * c.blockMinutes / max(1e-9, net.windowMinutes)).coerceIn(0.25, 4.0)
                net.difficultyHash *= ratio
                net.windowBlocks = 0; net.windowMinutes = 0.0
            }
            // Reszta sieci reaguje na opłacalność: dokłada koparki przy zysku, wyłącza przy stracie.
            val price = coinPrice(c.symbol)
            val revenuePerUnitDay = if (total > 0) net.reward * (1440.0 / c.blockMinutes) * price / total else 0.0
            val ratio = revenuePerUnitDay / c.npcCostPerUnitDay
            // Równowaga, gdy przychód pokrywa prąd i amortyzację z ~10% marżą.
            net.npcHash *= exp(MiningState.clampGrowth(0.02 * (ratio - 1.1)) * hours / 24.0)
            net.npcHash = max(net.npcHash, c.npcStartHash * 0.05)
            // Emisja nowych monet.
            fun mint(account: Int, amount: Double): Double {
                val q = BigDecimal.valueOf(amount).setScale(8, RoundingMode.DOWN)
                if (q.signum() > 0) engine.mint(account, c.symbol, q)
                return q.toDouble()
            }
            val got = mint(playerId, toPlayer)
            if (got > 0) {
                mining.minedTotal[c.symbol] = (mining.minedTotal[c.symbol] ?: 0.0) + got
                minedUsd += got * price
                net.minted += got
            }
            toCompanies.forEach { (st, amt) ->
                val q = mint(companyAccount(st), amt)
                if (q > 0) st.put("mined_total", (st.optString("mined_total", "0").toBigDecimalOrNull() ?: BigDecimal.ZERO)
                    .add(BigDecimal.valueOf(q)).stripTrailingZeros().toPlainString())
                net.minted += q
            }
            if (toNpc > 0) {
                val miners = minerAccount()
                net.minted += mint(miners, toNpc)
                // Górnicy sprzedają część nowych nagród (na prąd); reszta zostaje w ich portfelach.
                val held = engine.accounts[miners]?.bal(c.symbol)?.available ?: BigDecimal.ZERO
                val sell = BigDecimal.valueOf(toNpc * 0.25).setScale(4, RoundingMode.DOWN).min(held)
                if (sell.signum() > 0 && engine.orderBook(c.symbol, 1).first.isNotEmpty()) {
                    try {
                        val r = engine.placeOrder(miners, c.symbol, "sell", "market", sell, null)
                        val usd = r.fills.sumOf { it.price.multiply(it.quantity).toDouble() }
                        permanentImpact(c.symbol, -usd, 0.15)
                    } catch (_: EngineError) { }
                }
            }
        }
        mining.minedUsdTotal += minedUsd
        // Podsumowanie godzinowe do wykresu opłacalności.
        mining.hourAcc.put("revenue", mining.hourAcc.optDouble("revenue", 0.0) + minedUsd)
            .put("cost", mining.hourAcc.optDouble("cost", 0.0) + if (mining.noPower) 0.0 else bill.toDouble())
        mining.hourMinutes += hours * 60.0
        if (mining.hourMinutes >= 60.0) {
            mining.history.addLast(JSONObject().put("t", gameTimeLabel()).put("revenue", mining.hourAcc.optDouble("revenue", 0.0))
                .put("cost", mining.hourAcc.optDouble("cost", 0.0)).put("temp", mining.temperature))
            while (mining.history.size > 48) mining.history.removeFirst()
            mining.hourAcc = JSONObject(); mining.hourMinutes = 0.0
        }
        if (mining.temperature > 85.0 && rnd.nextDouble() < 0.1) mining.event(simNow, "Za gorąco: ${mining.temperature.toInt()}°C. Sprzęt zwalnia i szybciej się zużywa – rozbuduj chłodzenie.", "warn")
    }

    private fun fmt2(v: BigDecimal) = v.setScale(2, RoundingMode.HALF_UP).toPlainString()

    /** Cena sprzętu: karty drożeją, gdy akceleratorów brakuje na rynku (i odwrotnie). */
    private fun hardwarePrice(hw: MiningCatalog.Hardware): BigDecimal {
        val factor = when (hw.kind) {
            "gpu" -> sqrt(commodities.priceOf("gpu").toDouble() / (ProdCatalog.good("gpu")?.basePrice?.toDouble() ?: 1800.0))
            "asic" -> sqrt(commodities.priceOf("chips").toDouble() / (ProdCatalog.good("chips")?.basePrice?.toDouble() ?: 55.0))
            "cpu" -> sqrt(commodities.priceOf("cpu").toDouble() / (ProdCatalog.good("cpu")?.basePrice?.toDouble() ?: 320.0))
            else -> 1.0
        }.coerceIn(0.7, 2.2)
        return BigDecimal.valueOf(hw.price * factor).setScale(2, RoundingMode.HALF_UP)
    }

    /** Dostawca sprzętu z gospodarki i to, czy ma towar na magazynie. */
    private fun vendorOf(hw: MiningCatalog.Hardware): Triple<String, JSONObject?, String> {
        val (symbol, good) = when (hw.kind) { "gpu" -> "NRVA" to "gpu"; "asic" -> "SLCA" to "chips"; else -> "" to "" }
        val st = companyDevelopment[symbol]
        return Triple(symbol, st, good)
    }

    private fun vendorStock(hw: MiningCatalog.Hardware): Double {
        val (_, st, good) = vendorOf(hw)
        if (st == null || good.isEmpty()) return 0.0
        return networkOf(st).stock[good] ?: 0.0
    }

    @Synchronized
    fun miningView(): JSONObject {
        val loc = mining.loc()
        val units = mining.units()
        val throttle = mining.throttle(mining.temperature)
        val powerKw = if (mining.tripped || mining.noPower) 0.0 else units.sumOf { it.watts } / 1000.0
        val coins = JSONArray()
        MiningCatalog.coins.forEach { c ->
            val net = mining.networks[c.symbol] ?: return@forEach
            val price = coinPrice(c.symbol)
            val total = net.npcHash + net.playerHash + net.companyHash
            val perUnitDay = if (total > 0) net.reward * (1440.0 / c.blockMinutes) * price / total else 0.0
            coins.put(JSONObject().put("symbol", c.symbol).put("name", c.name).put("algo", c.algo).put("unit", c.unit)
                .put("price", price).put("block_minutes", c.blockMinutes).put("reward", net.reward).put("height", net.height)
                .put("next_halving", c.halvingBlocks - net.height % c.halvingBlocks)
                .put("network_hash", total).put("npc_hash", net.npcHash).put("player_hash", net.playerHash)
                .put("company_hash", net.companyHash).put("difficulty_hash", net.difficultyHash)
                .put("usd_per_unit_day", perUnitDay).put("mode", mining.poolMode[c.symbol] ?: "pool")
                .put("mined_total", mining.minedTotal[c.symbol] ?: 0.0)
                .put("blocks", JSONArray().also { a -> net.log.forEach { a.put(it) } }))
        }
        val devices = JSONArray()
        val dcIds = mining.serverIds()
        mining.devices.forEach { d ->
            val hw = MiningCatalog.hw(d.model) ?: return@forEach
            if (mining.inDatacenter(d, dcIds)) return@forEach     // serwery AI i ich karty pokazuje serwerownia
            val unit = units.firstOrNull { it.device.id == d.id }
            // Karta w ramie: jej własna moc na algorytmie kopanej przez ramę monety.
            val rigUnit = if (hw.kind == "gpu" && d.rig != 0) units.firstOrNull { it.device.id == d.rig } else null
            val gpuHash = if (rigUnit != null && rigUnit.hash > 0 && !d.broken)
                (hw.hash[rigUnit.algo] ?: 0.0) * mining.conditionMult(d.condition) *
                    MiningCatalog.modeHash(rigUnit.device.mode) * throttle else 0.0
            devices.put(d.toJson().put("kind", hw.kind).put("name", hw.name).put("watts", hw.watts)
                .put("hash", JSONObject().also { o -> hw.hash.forEach { (k, v) -> o.put(k, v) } })
                .put("psu", hw.psu).put("slots", hw.slots)
                .put("status", when {
                    d.broken -> "Uszkodzony"
                    unit != null -> unit.status
                    hw.kind == "gpu" && d.rig == 0 -> "W magazynie"
                    rigUnit != null -> rigUnit.status
                    else -> "Nie zainstalowano"
                })
                .put("unit_watts", unit?.watts ?: if (rigUnit != null && rigUnit.hash > 0) hw.watts * MiningCatalog.modeWatts(rigUnit.device.mode) else 0.0)
                .put("unit_hash", if (hw.kind == "gpu") gpuHash else (unit?.hash ?: 0.0) * throttle)
                .put("cores", hw.cores).also { o -> if (hw.kind == "cpu") o.put("role", d.cpuRole()) }
                .put("algo", rigUnit?.algo ?: unit?.algo ?: "")
                .put("resale", resaleValue(d).toDouble()).put("repair_cost", repairCost(d).toDouble()))
        }
        val shop = JSONArray()
        val perAlgo = HashMap<String, Double>()
        val coinOfAlgo = HashMap<String, String>()
        for (i in 0 until coins.length()) {
            val c = coins.getJSONObject(i)
            val a = c.optString("algo")
            val v = c.optDouble("usd_per_unit_day", 0.0)
            if (v >= (perAlgo[a] ?: -1.0)) { perAlgo[a] = v; coinOfAlgo[a] = c.optString("symbol") }
        }
        val prices = MiningCatalog.hardware.associate { it.id to hardwarePrice(it).toDouble() }
        val outlook = MiningOutlook.shop(prices, perAlgo, coinOfAlgo, loc.power)
        MiningCatalog.hardware.forEach { hw ->
            if (hw.kind == "server") return@forEach              // serwery AI kupuje się w serwerowni (z wyborem części)
            val stock = vendorStock(hw)
            val (vendor, _, _) = if (hw.kind == "cpu") Triple("CRTX", null, "") else vendorOf(hw)
            val inStock = when (hw.kind) { "rig" -> true; "cpu" -> cpuPartsInStock(hw); else -> stock >= hw.units }
            val (note, o) = outlook[hw.id] ?: (hw.note to null)
            shop.put(JSONObject().put("id", hw.id).put("kind", hw.kind).put("name", hw.name).put("watts", hw.watts)
                .put("price", hardwarePrice(hw).toDouble()).put("note", note).put("slots", hw.slots).put("psu", hw.psu)
                .put("outlook", o?.toJson() ?: JSONObject.NULL)
                .put("hash", JSONObject().also { o -> hw.hash.forEach { (k, v) -> o.put(k, v) } })
                .put("vendor", vendor).put("in_stock", inStock).put("short", !inStock).put("cores", hw.cores)
                .put("segment", hw.segment).put("vram", hw.vram).put("tflops", hw.tflops).put("bw", hw.bw).put("fp8", hw.fp8)
                .put("sxm", hw.sxm).put("server_only", hw.sxm).put("fabric", if (hw.kind == "rig") "risers" else "")
                .put("import_price", hardwarePrice(hw).multiply(ProdCatalog.IMPORT_PREMIUM).setScale(2, RoundingMode.HALF_UP).toDouble()))
        }
        val locations = JSONArray()
        MiningCatalog.locations.forEach { l ->
            locations.put(JSONObject().put("id", l.id).put("name", l.name).put("slots", l.slots).put("max_kw", l.maxKw)
                .put("cooling_kw", l.coolingKw * MiningCatalog.coolingMult(mining.cooling[l.id] ?: 0))
                .put("power_price", l.power).put("rent_day", l.rentPerDay).put("price", l.price).put("description", l.description)
                .put("owned", l.id in mining.owned).put("current", l.id == mining.location)
                .put("cooling_level", mining.cooling[l.id] ?: 0)
                .put("cooling_next_cost", if ((mining.cooling[l.id] ?: 0) >= 3) 0.0 else MiningCatalog.coolingCost(l, mining.cooling[l.id] ?: 0)))
        }
        val hourCost = powerKw * loc.power + loc.rentPerDay / 24.0
        var hourRevenue = 0.0
        MiningCatalog.coins.forEach { c ->
            val net = mining.networks[c.symbol] ?: return@forEach
            val total = net.npcHash + net.playerHash + net.companyHash
            if (total > 0) hourRevenue += net.reward * (60.0 / c.blockMinutes) * coinPrice(c.symbol) * net.playerHash / total *
                (if (mining.poolMode[c.symbol] == "solo") 1.0 else 0.98)
        }
        return JSONObject()
            .put("game_time", gameTimeLabel()).put("game_day", gameDay())
            .put("location", JSONObject().put("id", loc.id).put("name", loc.name).put("slots", loc.slots).put("used_slots", mining.usedSlots())
                .put("max_kw", loc.maxKw).put("power_kw", powerKw).put("cooling_kw", mining.coolingKw())
                .put("cooling_level", mining.cooling[loc.id] ?: 0).put("cooling_name", MiningCatalog.coolingNames[mining.cooling[loc.id] ?: 0])
                .put("power_price", loc.power).put("rent_day", loc.rentPerDay).put("ambient", loc.ambient))
            .put("temperature", mining.temperature).put("throttle", throttle).put("tripped", mining.tripped).put("no_power", mining.noPower)
            .put("hour_cost", hourCost).put("hour_revenue", hourRevenue)
            .put("mined_usd_total", mining.minedUsdTotal).put("power_cost_total", mining.powerCostTotal)
            .put("cash", engine.accounts[playerId]?.bal(LocalEngine.USD)?.available?.toDouble() ?: 0.0)
            .put("coins", coins).put("devices", devices).put("shop", shop).put("locations", locations)
            .put("compute", computeView()).put("shop_info", JSONObject().put("chain", supplyChainView()))
            .put("history", JSONArray().also { a -> mining.history.forEach { a.put(it) } })
            .put("events", JSONArray().also { a -> mining.events.forEach { a.put(it) } })
            .put("cooling_names", JSONArray().also { a -> MiningCatalog.coolingNames.forEach { a.put(it) } })
    }

    /** Łańcuch dostaw sprzętu z gigantów gry (jak supply.view na serwerze): kto działa i co ma na magazynie. */
    private fun supplyChainView(): JSONArray {
        val rows = listOf("LTHV" to "litho", "FRMS" to "wafers", "NRVA" to "gpu", "CRTX" to "cpu", "MMRA" to "ram", "SLCA" to "chips")
        return JSONArray(rows.mapNotNull { (sym, good) ->
            val st = companyDevelopment[sym] ?: return@mapNotNull null
            val report = networkOf(st)
            val reports = report.json.optJSONObject("report")
            val made = reports?.keys()?.asSequence()?.sumOf { k -> reports.optJSONObject(k)?.optJSONObject("produced")?.optDouble(good, 0.0) ?: 0.0 } ?: 0.0
            JSONObject().put("symbol", sym).put("name", st.optString("name", sym)).put("good", good)
                .put("description", giants.firstOrNull { it.symbol == sym }?.description ?: "")
                .put("status", if (made > 0 || (report.stock[good] ?: 0.0) > 0) "działa" else "brak towaru")
                .put("outage_hours", 0).put("per_hour", Math.round(made * 1000) / 1000.0)
                .put("pool", Math.round((report.stock[good] ?: 0.0) * 10) / 10.0)
        })
    }

    private fun resaleValue(d: MiningDevice): BigDecimal {
        val hw = MiningCatalog.hw(d.model) ?: return BigDecimal.ZERO
        val base = hardwarePrice(hw).toDouble() * 0.5 * (if (d.broken) 0.2 else d.condition / 100.0)
        return BigDecimal.valueOf(base).setScale(2, RoundingMode.DOWN)
    }

    private fun repairCost(d: MiningDevice): BigDecimal {
        val hw = MiningCatalog.hw(d.model) ?: return BigDecimal.ZERO
        val share = if (d.broken) 0.35 else 0.06
        return BigDecimal.valueOf(hardwarePrice(hw).toDouble() * share).setScale(2, RoundingMode.HALF_UP)
    }

    /** Dostawcy części serwera CPU: procesory od Coretexu, pamięć od Memory. */
    private val CPU_VENDORS = mapOf("cpu" to "CRTX", "ram" to "MMRA")

    /** Czy obaj dostawcy mają części na jeden serwer CPU (inaczej import z dopłatą). */
    private fun cpuPartsInStock(hw: MiningCatalog.Hardware): Boolean = hw.parts.all { (good, q) ->
        val st = companyDevelopment[CPU_VENDORS[good]]
        st != null && (networkOf(st).stock[good] ?: 0.0) >= q
    }

    /** Serwer CPU: płacimy dostawcom części (proporcjonalnie do wartości), a bez towaru – import z dopłatą. */
    private fun buyCpuServer(hw: MiningCatalog.Hardware): MiningDevice {
        val loc = mining.loc()
        if (mining.usedSlots() >= loc.slots) throw EngineError("${loc.name}: brak wolnych miejsc (${loc.slots}). Kup większą lokalizację.")
        val inStock = cpuPartsInStock(hw)
        var price = hardwarePrice(hw)
        if (!inStock) price = price.multiply(ProdCatalog.IMPORT_PREMIUM).setScale(2, RoundingMode.HALF_UP)
        val cash = engine.accounts[playerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO
        if (cash < price) throw EngineError("Potrzebujesz ${fmt2(price)} USD")
        if (inStock) {
            val values = hw.parts.mapValues { (good, q) -> commodities.priceOf(good).toDouble() * q }
            val total = values.values.sum().coerceAtLeast(1e-9)
            var left = price
            hw.parts.entries.forEachIndexed { i, (good, q) ->
                val st = companyDevelopment[CPU_VENDORS[good]]!!
                val net = networkOf(st)
                net.stock[good] = (net.stock[good] ?: 0.0) - q
                net.save()
                val part = if (i == hw.parts.size - 1) left
                    else price.multiply(BigDecimal.valueOf(values[good]!! / total)).setScale(2, RoundingMode.HALF_UP)
                left = left.subtract(part)
                playerPays(part, "economy", st)
                commodities.addDemand(good, q); commodities.addSold(good, q)
            }
        } else {
            playerPays(price, "economy")
            hw.parts.forEach { (good, q) -> commodities.addDemand(good, q) }
        }
        mining.seq += 1
        val d = MiningDevice(mining.seq, hw.id)
        d.installed = true; d.role = "compute"
        mining.devices.add(d)
        return d
    }

    /** Operacje gracza w kopalni. */
    /**
     * Zakup sprzętu od dostawcy z gospodarki (karty – Nerovia, ASIC – Sileka; brak towaru = import z dopłatą).
     * Wspólne dla kopalni i serwerowni AI (jak mining.buy_units na serwerze). [target] – serwer AI dla kart,
     * [storage] – karty do magazynu zamiast do ram, [extra] – ustawienia nowego urządzenia (np. części serwera).
     */
    internal fun buyUnits(hw: MiningCatalog.Hardware, qty: Int, target: Int = 0, storage: Boolean = false,
                          extra: (MiningDevice) -> Unit = {}): List<MiningDevice> {
        if (mining.startedAt == 0L) mining.startedAt = simNow
        val loc = mining.loc()
        val bought = ArrayList<MiningDevice>()
        repeat(qty) {
            if (hw.kind == "cpu") {
                bought.add(buyCpuServer(hw))
                return@repeat
            }
            val (vendor, st, good) = vendorOf(hw)
            val inStock = st != null && (networkOf(st).stock[good] ?: 0.0) >= hw.units
            var price = hardwarePrice(hw)
            if (hw.kind != "rig" && hw.kind != "server" && !inStock) price = price.multiply(ProdCatalog.IMPORT_PREMIUM).setScale(2, RoundingMode.HALF_UP)
            val cash = engine.accounts[playerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO
            if (cash < price) throw EngineError("Potrzebujesz ${fmt2(price)} USD")
            if ((hw.kind == "rig" || hw.kind == "asic") && mining.usedSlots() >= loc.slots)
                throw EngineError("${loc.name}: brak wolnych miejsc (${loc.slots}). Kup większą lokalizację.")
            if (hw.kind != "rig" && hw.kind != "server" && inStock && st != null) {
                val net = networkOf(st)
                net.stock[good] = (net.stock[good] ?: 0.0) - hw.units
                net.save()
                playerPays(price, "economy", st)
                commodities.addDemand(good, hw.units); commodities.addSold(good, hw.units)
            } else {
                playerPays(price, "economy")
                if (hw.kind != "rig" && hw.kind != "server" && vendor.isNotEmpty()) commodities.addDemand(good, hw.units)
            }
            mining.seq += 1
            val d = MiningDevice(mining.seq, hw.id)
            when (hw.kind) {
                "rig" -> { d.installed = true; d.coin = "VXC" }
                "asic" -> { d.installed = true; d.coin = "BTC" }
                "server" -> Unit
                else -> {
                    val host = mining.devices.firstOrNull { it.id == target && MiningCatalog.hw(it.model)?.kind == "server" }
                    d.rig = when {
                        host != null -> if (mining.gpusOn(host.id).size < (MiningCatalog.hw(host.model)?.slots ?: 0)
                            && MiningCatalog.fits(hw, MiningCatalog.hw(host.model)!!)) host.id else 0
                        target != 0 || storage -> 0
                        // Karta trafia do pierwszej ramy z wolnym gniazdem (moduły SXM nie pasują do ram).
                        else -> mining.devices.firstOrNull { r ->
                            val rh = MiningCatalog.hw(r.model)
                            rh?.kind == "rig" && r.installed && mining.gpusOn(r.id).size < rh.slots && MiningCatalog.fits(hw, rh)
                        }?.id ?: 0
                    }
                }
            }
            extra(d)
            mining.devices.add(d)
            bought.add(d)
        }
        mining.event(simNow, "Kupiono: ${hw.name}${if (qty > 1) " ×$qty" else ""}.")
        return bought
    }

    @Synchronized
    fun miningAction(op: String, body: JSONObject): JSONObject {
        if (mining.startedAt == 0L) mining.startedAt = simNow
        val loc = mining.loc()
        fun device(): MiningDevice {
            val d = mining.devices.firstOrNull { it.id == body.optInt("device") } ?: throw EngineError("Nie ma takiego urządzenia")
            if (mining.inDatacenter(d)) throw EngineError("Tym sprzętem zarządzasz w Serwerowni AI")
            return d
        }
        when (op) {
            "buy" -> {
                val hw = MiningCatalog.hw(body.optString("model")) ?: throw EngineError("Nieznany sprzęt")
                if (hw.kind == "server") throw EngineError("Serwery AI kupisz w Serwerowni AI – tam wybierasz procesor, pamięć, sieć i dyski")
                val qty = body.optInt("qty", 1).coerceIn(1, 20)
                buyUnits(hw, qty)
            }
            "install" -> {
                val d = device(); val rigId = body.optInt("rig")
                val rig = mining.devices.firstOrNull { it.id == rigId && MiningCatalog.hw(it.model)?.kind == "rig" } ?: throw EngineError("Wybierz ramę")
                if (mining.gpusOn(rig.id).size >= (MiningCatalog.hw(rig.model)?.slots ?: 0)) throw EngineError("Rama jest pełna")
                val ch = MiningCatalog.hw(d.model)!!; val rh = MiningCatalog.hw(rig.model)!!
                if (!MiningCatalog.fits(ch, rh)) throw EngineError(MiningCatalog.fitError(ch, rh))
                d.rig = rig.id
            }
            "uninstall" -> { val d = device(); d.rig = 0 }
            "mode" -> {
                val mode = body.optString("mode")
                if (mode !in listOf("eco", "std", "oc")) throw EngineError("Nieznany tryb")
                device().mode = mode
            }
            "coin" -> {
                val d = device(); val coin = MiningCatalog.coin(body.optString("coin")) ?: throw EngineError("Nieznana moneta")
                val hw = MiningCatalog.hw(d.model)!!
                if (hw.kind == "cpu") throw EngineError("Serwer CPU nie kopie – ustaw mu rolę: obliczenia albo hosting")
                if (hw.kind == "asic" && coin.algo != "SHA-256") throw EngineError("ASIC kopie tylko SHA-256")
                if (hw.kind == "rig" && coin.algo == "SHA-256") throw EngineError("Karty graficzne nie kopią opłacalnie SHA-256 – do Bitcoina potrzebny jest ASIC")
                d.coin = coin.symbol
            }
            "repair" -> {
                val d = device(); val cost = repairCost(d)
                playerPays(cost, "economy")
                if (d.broken) { d.broken = false; d.condition = max(d.condition, 85.0) } else d.condition = min(100.0, d.condition + 15.0)
            }
            "sell" -> {
                val d = device(); val value = resaleValue(d)
                if (MiningCatalog.hw(d.model)?.kind == "rig") mining.gpusOn(d.id).forEach { it.rig = 0 }
                if (value > economyPool) throw EngineError("Rynek wtórny nie ma teraz kupców (brak popytu w gospodarce)")
                economyPool = economyPool.subtract(value)
                engine.grantAsset(playerId, LocalEngine.USD, value)
                mining.devices.remove(d)
            }
            "pool" -> {
                val coin = MiningCatalog.coin(body.optString("coin")) ?: throw EngineError("Nieznana moneta")
                val mode = body.optString("mode")
                if (mode !in listOf("pool", "solo")) throw EngineError("Tryb: pool albo solo")
                mining.poolMode[coin.symbol] = mode
            }
            "location" -> {
                val target = MiningCatalog.location(body.optString("location")) ?: throw EngineError("Nieznana lokalizacja")
                if (target.id !in mining.owned) {
                    val price = BigDecimal.valueOf(target.price)
                    if ((engine.accounts[playerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO) < price)
                        throw EngineError("Potrzebujesz ${fmt2(price)} USD na ${target.name}")
                    playerPays(price, "households")
                    mining.owned.add(target.id)
                }
                if (mining.usedSlots() > target.slots) throw EngineError("${target.name} ma tylko ${target.slots} miejsc")
                mining.location = target.id
                mining.event(simNow, "Przeprowadzka: ${target.name}. Prąd ${target.power} USD/kWh.")
            }
            "cooling" -> {
                val level = mining.cooling[loc.id] ?: 0
                if (level >= 3) throw EngineError("Maksymalne chłodzenie")
                val cost = BigDecimal.valueOf(MiningCatalog.coolingCost(loc, level)).setScale(2, RoundingMode.HALF_UP)
                if ((engine.accounts[playerId]?.bal(LocalEngine.USD)?.available ?: BigDecimal.ZERO) < cost) throw EngineError("Potrzebujesz ${fmt2(cost)} USD")
                playerPays(cost, "economy")
                mining.cooling[loc.id] = level + 1
                mining.event(simNow, "${loc.name}: ${MiningCatalog.coolingNames[level + 1]}.")
            }
            "reset_breaker" -> mining.tripped = false
            "cpu_role" -> {
                val d = device(); val role = body.optString("role")
                if (MiningCatalog.hw(d.model)?.kind != "cpu" || role !in listOf("compute", "hosting"))
                    throw EngineError("Rola dotyczy serwerów CPU: obliczenia albo hosting")
                d.role = role
            }
            "job_accept", "job_drop", "hosting_price" -> {
                val st = Compute.load(mining.compute)
                Compute.refreshOffers(st, playerId.toLong(), gameMinutes(), mining.cpuCoresOf("compute"))
                when (op) {
                    "job_accept" -> {
                        if (mining.cpuCoresOf("compute") == 0L) throw EngineError("Najpierw kup serwer CPU i ustaw go na obliczenia")
                        val job = try { Compute.accept(st, body.optLong("id", -1), gameMinutes()) }
                            catch (e: IllegalArgumentException) { throw EngineError(e.message ?: "Nie można przyjąć zlecenia") }
                        mining.event(simNow, "Przyjęto zlecenie „${job.optString("title")}” dla ${job.optString("client")} (termin ${job.optLong("hours")} h gry).")
                    }
                    "job_drop" -> {
                        val active = st.getJSONArray("active")
                        val idx = (0 until active.length()).firstOrNull { active.getJSONObject(it).optLong("id") == body.optLong("id", -1) }
                            ?: throw EngineError("Nie ma takiego zlecenia w toku")
                        val job = active.getJSONObject(idx)
                        val paid = penaltyToHouseholds(job.optLong("penalty_cents"))
                        active.remove(idx)
                        st.put("failed", st.optInt("failed") + 1)
                        st.put("penalties_cents", st.optLong("penalties_cents") + paid.movePointRight(2).toLong())
                        mining.event(simNow, "Zerwano zlecenie „${job.optString("title")}” – kara ${fmt2(paid)} USD.", "bad")
                    }
                    else -> {
                        val cents = Math.round(body.optDouble("price", 0.0) * 100).toInt()
                        if (cents !in 5..Compute.MAX_PLAN_CENTS)
                            throw EngineError("Cena abonamentu: od 0,05 do ${"%.2f".format(Compute.MAX_PLAN_CENTS / 100.0)} USD za godzinę")
                        st.getJSONObject("hosting").put("plan_cents", cents)
                    }
                }
                mining.compute = st
            }
            else -> throw EngineError("Nieznana operacja kopalni")
        }
        return miningView()
    }

    companion object {
        /** Giełda: minimalny krok zegara na wywołanie step(), próg nadrabiania i maks. nadrabiana przerwa. */
        const val MIN_TICK_MS = 1_000L
        const val CATCHUP_TICK_MS = 90_000L
        const val CATCHUP_MAX_MS = 2 * 3_600_000L
        const val BACKFILL_MS = 3 * 3_600_000L
        /** 2: zegar giełdy = prawdziwy czas (wcześniej przyspieszony razem z grą). */
        const val MARKET_VERSION = 2
        private const val CRYPTO_RHO = 0.75
        const val HOUR_MS = 3_600_000L
        const val GAME_STEP_MS = 15 * 60 * 1000L
        const val REGISTRATION_HOURS = 4
        const val CONVERSION_HOURS = 6
        const val IPO_MIN_OPERATING_HOURS = 72
        const val IPO_REVIEW_HOURS = 12
        val IPO_FEE = BigDecimal("500")
        /** 1 jednostka mocy zakładu „Koparka VXC” = 150 MH/s VexHash – tak samo jak na serwerze. */
        const val COMPANY_FARM_MH = 150.0
        val CONVERSION_FEE = BigDecimal("1200")
        val IPO_MIN_REVENUE = BigDecimal("500")
        val IPO_MIN_PROFIT = BigDecimal("200")
        val IPO_MIN_CASH = BigDecimal("1000")
        const val MAX_CATCHUP_HOURS = 168L
        const val MINERS_NAME = "Górnicy sieci"
        const val MAX_CLOCK_DRIFT_MS = 300_000L
        const val EXPLORE_PROBABILITY = 0.30
        val DEFAULT_CONSUMER_SPEND_RATE = BigDecimal("0.00001")
    }
}
