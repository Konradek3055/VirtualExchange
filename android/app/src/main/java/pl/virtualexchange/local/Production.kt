package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.max
import kotlin.math.min

/**
 * Gospodarka produkcyjna: towary, zakłady i łańcuchy dostaw.
 * Firma buduje zakłady (węzły) i łączy je przepływami; zakład produkuje tylko, gdy ma
 * pracowników, energię i surowce. Pieniądze płyną wyłącznie między realnymi uczestnikami
 * (kasy firm, gospodarstwa domowe, pula popytu), więc suma USD w gospodarce się nie zmienia.
 */
object ProdCatalog {
    class Good(
        val id: String,
        val name: String,
        val unit: String,
        val basePrice: BigDecimal,
        /** Kupowane przez gospodarstwa domowe w sklepach. */
        val consumer: Boolean = false,
        /** Surowiec dostępny z importu (zawsze, ale drożej). */
        val importable: Boolean = false,
        /** Udział w koszyku konsumenta (gdy towar jest konsumpcyjny). */
        val basket: Double = 0.0,
    )

    class Facility(
        val id: String,
        val name: String,
        val icon: String,
        val tier: Int,
        val buildCost: BigDecimal,
        val workers: Int,
        val energy: Double,
        val inputs: Map<String, Double>,
        val outputs: Map<String, Double>,
        val description: String,
        /** Sklep: sprzedaje towary konsumpcyjne ludziom, [storeCapacity] sztuk na godzinę. */
        val storeCapacity: Double = 0.0,
        /** Koparka: moc obliczeniowa w TH/s. */
        val hashrate: Double = 0.0,
        /** Elektrownia: produkuje energię (MWh/h) z paliwa wejściowego. */
        val makesEnergy: Double = 0.0,
    )

    const val ENERGY = "energy"
    const val COIN = "VXC"

    val goods: List<Good> = listOf(
        Good("ore", "Ruda żelaza", "t", BigDecimal("4"), importable = true),
        Good("oil", "Ropa naftowa", "baryłka", BigDecimal("6"), importable = true),
        Good("silicon", "Krzem", "kg", BigDecimal("5"), importable = true),
        Good("grain", "Zboże", "t", BigDecimal("2"), importable = true),
        Good("steel", "Stal", "t", BigDecimal("18")),
        Good("chips", "Chipy", "szt.", BigDecimal("55")),
        Good("litho", "Maszyny litograficzne", "szt.", BigDecimal("90000")),
        Good("wafers", "Wafle krzemowe 3 nm", "szt.", BigDecimal("140")),
        Good("fuel", "Paliwo", "l×100", BigDecimal("14"), consumer = true, basket = 0.20),
        Good("food", "Żywność", "paczka", BigDecimal("7"), consumer = true, basket = 0.35),
        Good("electronics", "Elektronika", "szt.", BigDecimal("190"), consumer = true, basket = 0.22),
        Good("machines", "Maszyny", "szt.", BigDecimal("260"), consumer = true, basket = 0.15),
        // Akceleratory AI kupują centra danych i firmy; w koszyku popytu jako osobny segment.
        Good("gpu", "Akceleratory AI", "szt.", BigDecimal("1800"), consumer = true, basket = 0.08),
    )
    private val goodById = goods.associateBy { it.id }
    fun good(id: String): Good? = goodById[id]

    /** Cena prądu z sieci (MWh). Opłata trafia do gospodarstw domowych jako dochód pracowników energetyki. */
    val GRID_PRICE = BigDecimal("2.20")
    /** Import surowca jest droższy o 35% niż krajowy rynek hurtowy. */
    val IMPORT_PREMIUM = BigDecimal("1.35")
    /** Godzinowa płaca pracownika. */
    val WAGE = BigDecimal("2.40")

    val facilities: List<Facility> = listOf(
        Facility("ore_mine", "Kopalnia rudy", "⛏", 0, BigDecimal("4000"), 6, 2.0,
            emptyMap(), mapOf("ore" to 10.0), "Wydobywa rudę żelaza."),
        Facility("oil_well", "Szyb naftowy", "🛢", 0, BigDecimal("6000"), 5, 3.0,
            emptyMap(), mapOf("oil" to 8.0), "Wydobywa ropę."),
        Facility("silicon_pit", "Odkrywka krzemu", "◇", 0, BigDecimal("5000"), 4, 2.0,
            emptyMap(), mapOf("silicon" to 6.0), "Pozyskuje krzem dla fabryk chipów."),
        Facility("farm", "Gospodarstwo rolne", "🌾", 0, BigDecimal("2500"), 5, 1.0,
            emptyMap(), mapOf("grain" to 20.0), "Uprawia zboże."),
        Facility("power_plant", "Elektrownia", "⚡", 1, BigDecimal("9000"), 4, 0.0,
            mapOf("oil" to 4.0), emptyMap(), "Spala ropę i zasila połączone zakłady tańszą energią.",
            makesEnergy = 30.0),
        Facility("smelter", "Huta stali", "🔥", 1, BigDecimal("12000"), 8, 6.0,
            mapOf("ore" to 10.0), mapOf("steel" to 5.0), "Przetapia rudę na stal."),
        Facility("refinery", "Rafineria", "⛽", 1, BigDecimal("11000"), 6, 4.0,
            mapOf("oil" to 8.0), mapOf("fuel" to 6.0), "Przerabia ropę na paliwo."),
        Facility("chip_fab", "Fabryka chipów", "▦", 1, BigDecimal("30000"), 10, 10.0,
            mapOf("silicon" to 6.0), mapOf("chips" to 2.0), "Produkuje półprzewodniki."),
        Facility("food_plant", "Zakład spożywczy", "🥫", 1, BigDecimal("6000"), 8, 2.0,
            mapOf("grain" to 20.0), mapOf("food" to 12.0), "Przetwarza zboże na żywność."),
        Facility("electronics_plant", "Montownia elektroniki", "📱", 2, BigDecimal("40000"), 12, 4.0,
            mapOf("chips" to 2.0, "steel" to 1.0), mapOf("electronics" to 1.0), "Składa urządzenia z chipów i stali."),
        Facility("machine_works", "Fabryka maszyn", "⚙", 2, BigDecimal("35000"), 14, 5.0,
            mapOf("steel" to 4.0, "chips" to 1.0), mapOf("machines" to 1.0), "Buduje maszyny ze stali i chipów."),
        Facility("litho_factory", "Fabryka litografów", "🔬", 2, BigDecimal("120000"), 12, 20.0,
            mapOf("steel" to 2.0, "chips" to 1.0), mapOf("litho" to 0.004),
            "Buduje maszyny litograficzne EUV. Bez nich odlewnie nie wytworzą wafli."),
        Facility("foundry", "Odlewnia półprzewodników", "🏭", 2, BigDecimal("150000"), 25, 30.0,
            mapOf("silicon" to 12.0, "litho" to 0.004), mapOf("wafers" to 4.0),
            "Naświetla wafle 3 nm; zużywa krzem i powoli eksploatuje maszyny litograficzne."),
        Facility("gpu_lab", "Montaż akceleratorów AI", "🧠", 2, BigDecimal("60000"), 12, 3.0,
            mapOf("wafers" to 3.0), mapOf("gpu" to 1.5),
            "Projektuje i składa akceleratory AI z wafli odlewni."),
        Facility("store", "Sieć sklepów", "🏪", 3, BigDecimal("3000"), 4, 0.5,
            emptyMap(), emptyMap(), "Sprzedaje towary konsumpcyjne ludziom. Bez sklepu nie ma sprzedaży detalicznej.",
            storeCapacity = 40.0),
        Facility("crypto_farm", "Koparka VXC", "₿", 3, BigDecimal("15000"), 1, 12.0,
            emptyMap(), emptyMap(), "Kopie VirtualCoin. Nagroda dzielona proporcjonalnie do mocy całej sieci; dużo prądu.",
            hashrate = 100.0),
    )
    private val facilityById = facilities.associateBy { it.id }
    fun facility(id: String): Facility? = facilityById[id]

    const val MAX_LEVEL = 5
    fun levelMult(level: Int): Double = 1.0 + 0.6 * (level - 1)
    fun workerMult(level: Int): Double = 1.0 + 0.5 * (level - 1)
    fun upgradeCost(f: Facility, level: Int): BigDecimal =
        f.buildCost.multiply(BigDecimal("0.8")).multiply(BigDecimal(level)).setScale(2, RoundingMode.HALF_UP)

    /** Nagroda za wydobycie VXC na godzinę gry i bazowa moc reszty sieci (inni górnicy na świecie). */
    val BLOCK_REWARD_PER_HOUR = BigDecimal("4")
    const val BASE_NETWORK_HASHRATE = 400.0

    fun catalogJson(): JSONObject {
        val g = JSONArray()
        goods.forEach {
            g.put(JSONObject().put("id", it.id).put("name", it.name).put("unit", it.unit)
                .put("base_price", it.basePrice.toPlainString()).put("consumer", it.consumer)
                .put("importable", it.importable))
        }
        val f = JSONArray()
        facilities.forEach {
            f.put(JSONObject().put("id", it.id).put("name", it.name).put("icon", it.icon).put("tier", it.tier)
                .put("build_cost", it.buildCost.toPlainString()).put("workers", it.workers)
                .put("energy", it.energy).put("description", it.description)
                .put("inputs", JSONObject(it.inputs.mapValues { e -> e.value }))
                .put("outputs", JSONObject(it.outputs.mapValues { e -> e.value }))
                .put("store_capacity", it.storeCapacity).put("hashrate", it.hashrate)
                .put("makes_energy", it.makesEnergy))
        }
        return JSONObject().put("goods", g).put("facilities", f)
    }
}

/** Ceny hurtowe towarów kształtowane przez popyt i podaż z ostatniej godziny. */
class CommodityMarket {
    val price = LinkedHashMap<String, BigDecimal>()
    val history = LinkedHashMap<String, ArrayDeque<Double>>()
    val lastSupply = HashMap<String, Double>()
    val lastDemand = HashMap<String, Double>()
    val lastSold = HashMap<String, Double>()
    var hourSupply = HashMap<String, Double>()
    var hourDemand = HashMap<String, Double>()
    var hourSold = HashMap<String, Double>()

    init {
        ProdCatalog.goods.forEach { price[it.id] = it.basePrice }
    }

    fun priceOf(good: String): BigDecimal = price[good] ?: ProdCatalog.good(good)?.basePrice ?: BigDecimal.ONE

    fun importPrice(good: String): BigDecimal =
        priceOf(good).multiply(ProdCatalog.IMPORT_PREMIUM).setScale(2, RoundingMode.HALF_UP)

    fun addSupply(good: String, qty: Double) { if (qty > 0) hourSupply[good] = (hourSupply[good] ?: 0.0) + qty }
    fun addDemand(good: String, qty: Double) { if (qty > 0) hourDemand[good] = (hourDemand[good] ?: 0.0) + qty }
    fun addSold(good: String, qty: Double) { if (qty > 0) hourSold[good] = (hourSold[good] ?: 0.0) + qty }

    /** Koniec godziny: niedobór podnosi cenę, nadwyżka obniża (maks. ±12% na godzinę). */
    fun closeHour() {
        ProdCatalog.goods.forEach { g ->
            val s = hourSupply[g.id] ?: 0.0
            val d = hourDemand[g.id] ?: 0.0
            val p = priceOf(g.id)
            if (s > 0.0 || d > 0.0) {
                val imbalance = (d - s) / max(max(d, s), 1.0)
                val factor = (1.0 + 0.10 * imbalance).coerceIn(0.88, 1.12)
                val floor = g.basePrice.multiply(BigDecimal("0.3"))
                // Towary konsumpcyjne: sufitem jest cena importu (1,5×); półprodukty bez importu do 3×.
                val cap = g.basePrice.multiply(if (g.consumer) BigDecimal("1.5") else BigDecimal("3"))
                price[g.id] = p.multiply(BigDecimal.valueOf(factor)).setScale(2, RoundingMode.HALF_UP).max(floor).min(cap)
            }
            val h = history.getOrPut(g.id) { ArrayDeque() }
            h.addLast(priceOf(g.id).toDouble())
            while (h.size > 168) h.removeFirst()
            lastSupply[g.id] = s
            lastDemand[g.id] = d
            lastSold[g.id] = hourSold[g.id] ?: 0.0
        }
        hourSupply = HashMap(); hourDemand = HashMap(); hourSold = HashMap()
    }

    fun toJson(): JSONObject {
        val out = JSONObject()
        ProdCatalog.goods.forEach { g ->
            out.put(g.id, JSONObject()
                .put("price", priceOf(g.id).toPlainString())
                .put("supply", lastSupply[g.id] ?: 0.0)
                .put("demand", lastDemand[g.id] ?: 0.0)
                .put("sold", lastSold[g.id] ?: 0.0)
                .put("history", JSONArray((history[g.id] ?: ArrayDeque()).toList())))
        }
        return out
    }

    fun load(o: JSONObject?) {
        if (o == null) return
        ProdCatalog.goods.forEach { g ->
            val row = o.optJSONObject(g.id) ?: return@forEach
            row.optString("price", "").toBigDecimalOrNull()?.let { price[g.id] = it }
            lastSupply[g.id] = row.optDouble("supply", 0.0)
            lastDemand[g.id] = row.optDouble("demand", 0.0)
            lastSold[g.id] = row.optDouble("sold", 0.0)
            val arr = row.optJSONArray("history")
            if (arr != null) {
                val h = ArrayDeque<Double>()
                for (i in 0 until arr.length()) h.addLast(arr.optDouble(i))
                history[g.id] = h
            }
        }
    }
}

/** Węzeł grafu produkcji zapisany w stanie firmy (JSON, zgodny z zapisem offline). */
class ProdNode(val id: Int, val type: String, var level: Int, var x: Double, var y: Double, var autoBuy: Boolean) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("type", type).put("level", level)
        .put("x", x).put("y", y).put("auto_buy", autoBuy)

    companion object {
        fun from(o: JSONObject) = ProdNode(o.getInt("id"), o.getString("type"), o.optInt("level", 1),
            o.optDouble("x", 0.0), o.optDouble("y", 0.0), o.optBoolean("auto_buy", true))
    }
}

class ProdLink(val from: Int, val to: Int, val good: String) {
    fun toJson(): JSONObject = JSONObject().put("from", from).put("to", to).put("good", good)

    companion object {
        fun from(o: JSONObject) = ProdLink(o.getInt("from"), o.getInt("to"), o.getString("good"))
    }
}

/** Sieć zakładów jednej firmy z magazynem i raportem z ostatniej godziny. */
class ProdNetwork(val json: JSONObject) {
    val nodes: MutableList<ProdNode> = ArrayList()
    val links: MutableList<ProdLink> = ArrayList()
    val stock = LinkedHashMap<String, Double>()
    var seq: Int = json.optInt("seq", 0)

    init {
        json.optJSONArray("nodes")?.let { arr -> for (i in 0 until arr.length()) nodes.add(ProdNode.from(arr.getJSONObject(i))) }
        json.optJSONArray("links")?.let { arr -> for (i in 0 until arr.length()) links.add(ProdLink.from(arr.getJSONObject(i))) }
        json.optJSONObject("stock")?.let { s -> s.keys().forEach { k -> stock[k] = s.optDouble(k, 0.0) } }
    }

    fun save() {
        json.put("seq", seq)
            .put("nodes", JSONArray().also { a -> nodes.forEach { a.put(it.toJson()) } })
            .put("links", JSONArray().also { a -> links.forEach { a.put(it.toJson()) } })
            .put("stock", JSONObject().also { o -> stock.forEach { (k, v) -> if (v > 1e-9) o.put(k, v) } })
    }

    fun requiredWorkers(): Int = nodes.sumOf { n ->
        val f = ProdCatalog.facility(n.type) ?: return@sumOf 0
        kotlin.math.ceil(f.workers * ProdCatalog.workerMult(n.level)).toInt()
    }

    /** Kolejność przetwarzania: najpierw dostawcy, potem odbiorcy (graf bez cykli). */
    fun processingOrder(): List<ProdNode> {
        val byId = nodes.associateBy { it.id }
        val indeg = HashMap<Int, Int>()
        nodes.forEach { indeg[it.id] = 0 }
        links.forEach { l -> if (byId.containsKey(l.from) && byId.containsKey(l.to)) indeg[l.to] = (indeg[l.to] ?: 0) + 1 }
        val queue = ArrayDeque(nodes.filter { (indeg[it.id] ?: 0) == 0 }
            .sortedBy { ProdCatalog.facility(it.type)?.tier ?: 9 })
        val out = ArrayList<ProdNode>()
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            out.add(n)
            links.filter { it.from == n.id }.forEach { l ->
                val left = (indeg[l.to] ?: 1) - 1
                indeg[l.to] = left
                if (left == 0) byId[l.to]?.let { queue.addLast(it) }
            }
        }
        // Węzły w cyklu (nie powinno się zdarzyć) dołączamy na końcu.
        nodes.filter { n -> out.none { it.id == n.id } }.forEach { out.add(it) }
        return out
    }

    /** Czy dodanie krawędzi from→to utworzy cykl. */
    fun wouldCycle(from: Int, to: Int): Boolean {
        if (from == to) return true
        val seen = HashSet<Int>()
        val stack = ArrayDeque<Int>()
        stack.addLast(to)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (cur == from) return true
            if (!seen.add(cur)) continue
            links.filter { it.from == cur }.forEach { stack.addLast(it.to) }
        }
        return false
    }

    companion object {
        fun outputsOf(type: String): Set<String> {
            val f = ProdCatalog.facility(type) ?: return emptySet()
            val out = f.outputs.keys.toMutableSet()
            if (f.makesEnergy > 0) out.add(ProdCatalog.ENERGY)
            return out
        }

        fun inputsOf(type: String): Set<String> {
            val f = ProdCatalog.facility(type) ?: return emptySet()
            val inp = f.inputs.keys.toMutableSet()
            if (f.energy > 0) inp.add(ProdCatalog.ENERGY)
            if (f.storeCapacity > 0) ProdCatalog.goods.filter { it.consumer }.forEach { inp.add(it.id) }
            return inp
        }
    }
}

/** Wynik godziny jednego zakładu (do UI). */
class NodeReport {
    var efficiency = 0.0
    var status = "Bezczynny"
    val produced = LinkedHashMap<String, Double>()
    val consumed = LinkedHashMap<String, Double>()

    fun toJson(): JSONObject = JSONObject().put("efficiency", efficiency).put("status", status)
        .put("produced", JSONObject(produced as Map<*, *>)).put("consumed", JSONObject(consumed as Map<*, *>))
}

internal fun Double.r3(): Double = kotlin.math.round(this * 1000.0) / 1000.0
internal fun minD(a: Double, b: Double) = min(a, b)

/**
 * Drzewo technologii firmy gracza: nowe typy zakładów i usprawnienia odblokowuje się badaniami.
 * Każdy węzeł ma koszt (płace badaczy), czas w godzinach gry i wymagania: wcześniejsze technologie,
 * minimalne zatrudnienie i reputację. Firmy botów i giganci mają technologię „od zawsze”.
 */
object TechTree {
    class Tech(
        val id: String, val name: String, val icon: String, val cost: Int, val hours: Int,
        val requires: List<String>, val unlocks: List<String> = emptyList(),
        val effect: String, val description: String,
        val col: Int, val row: Int,
        val minEmployees: Int = 0, val minReputation: Double = 0.0,
    )

    val techs = listOf(
        Tech("base", "Działalność gospodarcza", "🏢", 0, 0, emptyList(),
            listOf("farm", "ore_mine", "oil_well", "silicon_pit", "store"),
            "Surowce i sklep", "Rejestracja firmy: wolno wydobywać surowce, uprawiać ziemię i prowadzić sklep.", 0, 2),
        Tech("food", "Przetwórstwo żywności", "🥫", 2_500, 6, listOf("base"), listOf("food_plant"),
            "Zakład spożywczy", "Linie produkcyjne i normy sanitarne – zboże zamienia się w żywność dla sklepów.", 1, 0),
        Tech("energy", "Energetyka", "⚡", 5_000, 8, listOf("base"), listOf("power_plant"),
            "Własna elektrownia", "Turbina na ropę: tańszy prąd niż z sieci dla połączonych zakładów.", 1, 1),
        Tech("metal", "Metalurgia", "🔥", 4_000, 8, listOf("base"), listOf("smelter"),
            "Huta stali", "Wielki piec i walcownia – z rudy powstaje stal.", 1, 2),
        Tech("heavy", "Ciężki sprzęt górniczy", "⛏", 6_000, 10, listOf("base"), emptyList(),
            "+25% wydobycia surowców", "Większe koparki i taśmociągi w kopalniach, szybach i na polach.", 1, 3),
        Tech("storage", "Magazyn wysokiego składowania", "📦", 3_500, 6, listOf("base"), emptyList(),
            "Magazyn ×3", "Regały i wózki widłowe: mniej towaru marnuje się przy nadprodukcji.", 1, 4),
        Tech("lean", "Lean manufacturing", "📈", 8_000, 12, listOf("food"), emptyList(),
            "+10% produkcji zakładów", "Kaizen i standaryzacja pracy – mniej przestojów na każdej linii.", 2, 0),
        Tech("refine", "Rafinacja ropy", "⛽", 6_000, 10, listOf("energy"), listOf("refinery"),
            "Rafineria", "Destylacja frakcyjna: z ropy powstaje paliwo dla ludzi i transportu.", 2, 1),
        Tech("semis", "Półprzewodniki", "▦", 14_000, 16, listOf("energy", "metal"), listOf("chip_fab"),
            "Fabryka chipów", "Clean room i fotolitografia starszej generacji – krzem zamienia się w chipy.", 2, 2, minEmployees = 12),
        Tech("crypto", "Kryptografia i koparki", "₿", 9_000, 12, listOf("energy"), listOf("crypto_farm"),
            "Koparka VXC", "Firmowa serwerownia kopiąca VirtualCoin w sieci VexHash.", 2, 3),
        Tech("contracts", "Logistyka kontraktowa", "🚚", 6_000, 10, listOf("storage"), emptyList(),
            "Kary umowne −50%, sklepy +25%", "Planowanie dostaw i bufor bezpieczeństwa – mniej braków w umowach.", 2, 4),
        Tech("heat", "Odzysk ciepła", "♨", 9_000, 12, listOf("refine"), emptyList(),
            "−20% zużycia energii", "Wymienniki ciepła i kogeneracja: odpadowe ciepło wraca do procesu.", 3, 1),
        Tech("automation", "Automatyzacja", "🤖", 25_000, 24, listOf("lean", "semis"), emptyList(),
            "−25% potrzebnych pracowników", "Sterowniki PLC i roboty przemysłowe przy powtarzalnych czynnościach.", 3, 0),
        Tech("machines", "Budowa maszyn", "⚙", 16_000, 20, listOf("semis", "metal"), listOf("machine_works"),
            "Fabryka maszyn", "Obrabiarki CNC ze stali i sterowników – maszyny dla przemysłu i ludzi.", 3, 2),
        Tech("electronics", "Elektronika użytkowa", "📱", 18_000, 20, listOf("semis"), listOf("electronics_plant"),
            "Montownia elektroniki", "Montaż SMT: telefony i laptopy z chipów i stali.", 3, 3),
        Tech("ecommerce", "Sprzedaż online", "🛒", 10_000, 12, listOf("contracts"), emptyList(),
            "Sklepy +50%", "Sklep internetowy i kurierzy – więcej klientów na tę samą sieć sklepów.", 3, 4),
        Tech("robotics", "Robotyka", "🦾", 40_000, 36, listOf("automation", "machines"), emptyList(),
            "+15% produkcji, −15% pracowników", "Linie w pełni zrobotyzowane, praca na trzy zmiany.", 4, 0),
        Tech("euv", "Litografia EUV", "🔬", 60_000, 48, listOf("machines"), listOf("litho_factory"),
            "Fabryka litografów", "Źródło światła 13,5 nm i optyka próżniowa. Najtrudniejsza maszyna świata.", 4, 2, minReputation = 55.0),
        Tech("foundry", "Odlewnia 3 nm", "🏭", 80_000, 48, listOf("euv"), listOf("foundry"),
            "Odlewnia wafli", "Proces 3 nm: wafle krzemowe naświetlane maszynami EUV.", 5, 2, minEmployees = 25),
        Tech("ai", "Akceleratory AI", "🧠", 45_000, 36, listOf("foundry", "electronics"), listOf("gpu_lab"),
            "Montaż akceleratorów", "Projekt chipów do sieci neuronowych – najdroższy towar gospodarki.", 6, 2),
    )
    private val byId = techs.associateBy { it.id }
    fun tech(id: String) = byId[id]
    /** Technologia odblokowująca dany typ zakładu. */
    fun unlockOf(facility: String): Tech? = techs.firstOrNull { facility in it.unlocks }

    /** Wszystkie wymagane wcześniej technologie (do „zaliczenia” już zbudowanych zakładów w starych zapisach). */
    fun withPrerequisites(id: String, out: MutableSet<String> = linkedSetOf()): Set<String> {
        val t = byId[id] ?: return out
        if (out.add(id)) t.requires.forEach { withPrerequisites(it, out) }
        return out
    }

    class Effects(val output: Double, val raw: Double, val energy: Double, val workers: Double,
                  val storage: Double, val retail: Double, val penalty: Double)

    fun effects(done: Set<String>): Effects = Effects(
        output = (if ("lean" in done) 1.10 else 1.0) * (if ("robotics" in done) 1.15 else 1.0),
        raw = if ("heavy" in done) 1.25 else 1.0,
        energy = if ("heat" in done) 0.80 else 1.0,
        workers = (if ("automation" in done) 0.75 else 1.0) * (if ("robotics" in done) 0.85 else 1.0),
        storage = if ("storage" in done) 3.0 else 1.0,
        retail = 1.0 + (if ("contracts" in done) 0.25 else 0.0) + (if ("ecommerce" in done) 0.5 else 0.0),
        penalty = if ("contracts" in done) 0.5 else 1.0,
    )
}
