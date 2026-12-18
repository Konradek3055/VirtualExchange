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
        Good("electronics", "Elektronika", "szt.", BigDecimal("190"), consumer = true, basket = 0.17),
        Good("machines", "Maszyny", "szt.", BigDecimal("260"), consumer = true, basket = 0.15),
        // Akceleratory AI kupują centra danych i firmy; w koszyku popytu jako osobny segment.
        Good("gpu", "Akceleratory AI", "szt.", BigDecimal("1800"), consumer = true, basket = 0.08),
        // Części komputerów: ludzie składają PC, a hurtownia sprzętu w kopalni kupuje je na swoje dostawy.
        Good("cpu", "Procesory", "szt.", BigDecimal("320"), consumer = true, basket = 0.03),
        Good("ram", "Pamięć RAM", "szt.", BigDecimal("90"), consumer = true, basket = 0.02),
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
        Facility("cpu_fab", "Fabryka procesorów", "🖥", 2, BigDecimal("55000"), 12, 4.0,
            mapOf("wafers" to 2.0), mapOf("cpu" to 3.0),
            "Tnie wafle Formosy na procesory do komputerów i serwerów."),
        Facility("ram_fab", "Fabryka pamięci RAM", "💾", 2, BigDecimal("40000"), 10, 3.0,
            mapOf("wafers" to 1.0, "silicon" to 2.0), mapOf("ram" to 6.0),
            "Produkuje kości pamięci z wafli i krzemu."),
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
 * Drzewa rozwoju firm (jak drzewa badań w grach strategicznych): wspólne „Zarządzanie”
 * i osobne drzewo branżowe zależne od profilu firmy. Węzły mają wiele poziomów; każdy poziom
 * kosztuje (pensje badaczy) i trwa w godzinach gry, a wymagania to poziomy wcześniejszych węzłów,
 * zatrudnienie i reputacja. Węzły zarządzania zapisują się w polach *_level firmy (stara ekonomia).
 */
object Research {
    class Node(
        val id: String, val name: String, val icon: String,
        val max: Int, val baseCost: Double, val hours: Double,
        val requires: List<Pair<String, Int>>,
        val effect: String, val perLevel: Double,
        val description: String,
        val col: Int, val row: Int,
        val unlocks: List<String> = emptyList(),
        val field: String? = null,
        val minEmployees: Int = 0, val minReputation: Double = 0.0,
        val costGrowth: Double = 1.7,
    ) {
        fun cost(level: Int): Double = if (field != null) 500.0 * (level + 1) * (level + 1) else baseCost * Math.pow(costGrowth, level.toDouble())
        fun hoursFor(level: Int): Double = hours * (1.0 + 0.6 * level)
        /** Opis efektu dla danego poziomu (np. „+12% produkcji”). */
        fun effectText(level: Int): String {
            val v = perLevel * level
            fun pct(x: Double) = "${Math.round(x * 100)}%"
            return when (effect) {
                "unlock" -> if (unlocks.isEmpty()) "Podstawa drzewa" else "Odblokowuje: " + unlocks.joinToString { ProdCatalog.facility(it)?.name ?: it }
                "output" -> "+${pct(v)} produkcji zakładów"
                "raw" -> "+${pct(v)} wydobycia i upraw"
                "energy" -> "−${pct(v)} zużycia energii"
                "workers" -> "−${pct(v)} potrzebnych pracowników"
                "storage" -> "+${pct(v)} pojemności magazynu"
                "retail" -> "+${pct(v)} sprzedaży w sklepach"
                "penalty" -> "−${pct(v)} kar umownych"
                "speed" -> "+${pct(v)} tempa badań"
                "costs" -> "−${pct(v)} kosztów płac"
                "valuation" -> "+${pct(v)} wyceny giełdowej"
                "diversify" -> "Zakłady podstawowe z innych branż"
                "office" -> "Większe biuro: więcej klientów i zarządzanie"
                else -> ""
            }
        }
    }

    class Tree(val id: String, val name: String, val icon: String, val nodes: List<Node>) {
        fun node(id: String) = nodes.firstOrNull { it.id == id }
    }

    private fun unlock(id: String, name: String, icon: String, cost: Double, hours: Double, req: List<Pair<String, Int>>,
                       unlocks: List<String>, desc: String, col: Int, row: Int, emp: Int = 0, rep: Double = 0.0) =
        Node(id, name, icon, 1, cost, hours, req, "unlock", 0.0, desc, col, row, unlocks, minEmployees = emp, minReputation = rep)

    private fun boost(id: String, name: String, icon: String, max: Int, cost: Double, hours: Double, req: List<Pair<String, Int>>,
                      effect: String, per: Double, desc: String, col: Int, row: Int, emp: Int = 0) =
        Node(id, name, icon, max, cost, hours, req, effect, per, desc, col, row, minEmployees = emp)

    val management = Tree("management", "Zarządzanie", "🏢", listOf(
        Node("office", "Biuro i zarząd", "🏢", 10, 0.0, 1.0, emptyList(), "office", 0.0,
            "Siedziba firmy. Każdy poziom to więcej klientów i otwiera dalsze działy.", 0, 3, field = "office_level"),
        Node("marketing", "Marketing", "📣", 10, 0.0, 1.5, listOf("office" to 1), "retail", 0.02,
            "Kampanie i marka: więcej klientów i sprzedaży w sklepach.", 1, 0, field = "marketing_level"),
        Node("research", "Dział R&D", "🔬", 10, 0.0, 2.0, listOf("office" to 2), "speed", 0.10,
            "Inżynierowie i laboratoria – szybsze badania w obu drzewach.", 1, 2, field = "research_level"),
        Node("production", "Produkcja", "⚙", 10, 0.0, 1.5, listOf("office" to 1), "output", 0.015,
            "Organizacja zmian i normy pracy w zakładach.", 1, 4, field = "production_level"),
        Node("logistics", "Logistyka", "🚚", 10, 0.0, 1.5, listOf("office" to 2), "storage", 0.10,
            "Transport i magazyny: większe zapasy, sprawniejsze dostawy.", 1, 6, field = "logistics_level"),
        boost("ecommerce", "E-commerce", "🛒", 3, 3_000.0, 6.0, listOf("marketing" to 3), "retail", 0.06,
            "Sklep internetowy i kurierzy.", 2, 0),
        boost("pr", "PR i media", "Campaign", 2, 2_500.0, 5.0, listOf("marketing" to 2), "valuation", 0.03,
            "Rzecznik, wywiady i dobra prasa – rynek ufa firmie.", 2, 1),
        boost("quality", "Kontrola jakości", "✅", 3, 3_500.0, 6.0, listOf("research" to 3), "output", 0.02,
            "Mniej braków i reklamacji – więcej dobrych sztuk z tej samej linii.", 2, 2),
        boost("patents", "Biuro patentowe", "Gavel", 3, 4_000.0, 8.0, listOf("research" to 2), "speed", 0.08,
            "Własne patenty i licencje przyspieszają kolejne badania.", 2, 3),
        boost("lean", "Lean management", "Speed", 3, 3_000.0, 6.0, listOf("production" to 3), "costs", 0.03,
            "Kaizen, 5S i krótsze przestoje – niższe koszty płac.", 2, 4),
        boost("fleet", "Flota firmowa", "LocalShipping", 2, 4_500.0, 8.0, listOf("logistics" to 2), "penalty", 0.06,
            "Własne ciężarówki – dostawy na czas.", 2, 5),
        boost("legal", "Prawnicy i umowy", "⚖", 3, 2_500.0, 5.0, listOf("logistics" to 3), "penalty", 0.12,
            "Lepsze klauzule i planowanie – niższe kary za braki w dostawach.", 2, 6),
        boost("data", "Analityka danych", "QueryStats", 3, 5_000.0, 8.0, listOf("ecommerce" to 2), "retail", 0.05,
            "Wiesz, kto kupuje i kiedy – lepsze promocje.", 3, 0),
        boost("hr", "Kadry i szkolenia", "👥", 3, 2_500.0, 5.0, listOf("office" to 3), "workers", 0.03,
            "Szkolenia i lepsza organizacja – ta sama praca mniejszym zespołem.", 3, 2),
        boost("innovation", "Laboratorium innowacji", "Science", 2, 9_000.0, 14.0, listOf("patents" to 2, "quality" to 1), "speed", 0.12,
            "Zespół, który testuje szalone pomysły zanim zrobi to konkurencja.", 3, 3),
        boost("finance", "Finanse i controlling", "💼", 5, 3_000.0, 6.0, listOf("office" to 3), "costs", 0.03,
            "Budżety i kontrola kosztów płac.", 3, 4),
        boost("procurement", "Zakupy centralne", "Inventory", 3, 4_000.0, 7.0, listOf("fleet" to 1), "costs", 0.02,
            "Jedna umowa ramowa zamiast stu faktur.", 3, 5),
        boost("brandhouse", "Dom marki", "WorkspacePremium", 2, 12_000.0, 18.0, listOf("data" to 2, "pr" to 1), "retail", 0.08,
            "Spójna marka we wszystkich kanałach sprzedaży.", 4, 0),
        boost("academy", "Akademia firmowa", "School", 3, 7_000.0, 12.0, listOf("hr" to 2), "workers", 0.03,
            "Własne szkolenia i ścieżki awansu.", 4, 1),
        boost("culture", "Kultura organizacyjna", "🤝", 3, 8_000.0, 12.0, listOf("hr" to 3), "workers", 0.04,
            "Niska rotacja i doświadczeni ludzie.", 4, 2),
        boost("investor", "Relacje inwestorskie", "📊", 3, 9_000.0, 12.0, listOf("finance" to 3), "valuation", 0.08,
            "Raporty i konferencje wynikowe – rynek wycenia firmę wyżej.", 4, 4),
        boost("audit", "Audyt i compliance", "Policy", 2, 8_000.0, 12.0, listOf("legal" to 2, "finance" to 1), "penalty", 0.10,
            "Porządek w papierach – mniej sporów i kar.", 4, 6),
        boost("aioffice", "Biuro z AI", "SmartToy", 2, 25_000.0, 30.0, listOf("academy" to 2, "innovation" to 1), "workers", 0.05,
            "Asystenci AI przejmują rutynę w każdym dziale.", 5, 1, emp = 12),
        boost("esg", "Raport ESG", "Eco", 2, 15_000.0, 20.0, listOf("investor" to 1, "culture" to 1), "valuation", 0.05,
            "Fundusze chętniej kupują akcje odpowiedzialnych firm.", 5, 3),
        Node("diversify", "Dywersyfikacja", "🌐", 1, 40_000.0, 36.0, listOf("finance" to 5, "office" to 8), "diversify", 0.0,
            "Holding z oddziałami w innych branżach: wolno budować podstawowe zakłady spoza profilu.", 5, 4),
        boost("ipo", "Gotowość do IPO", "AccountBalance", 1, 30_000.0, 36.0, listOf("investor" to 3, "audit" to 1), "valuation", 0.10,
            "Zbadane sprawozdania, rada nadzorcza i banki gotowe do emisji.", 5, 6, emp = 15),
        boost("global", "Korporacja międzynarodowa", "Public", 1, 120_000.0, 72.0, listOf("diversify" to 1, "esg" to 1, "aioffice" to 1), "output", 0.08,
            "Oddziały na kilku kontynentach – szczyt drzewa zarządzania.", 6, 3, emp = 30),
    ))

    private val food = Tree("food", "Spożywcza", "🌾", listOf(
        unlock("base", "Gospodarstwo i sklep", "🌱", 0.0, 0.0, emptyList(), listOf("farm", "store"),
            "Pola uprawne i pierwsza sieć sklepów.", 0, 3),
        boost("agronomy", "Agronomia i nawożenie", "🌾", 3, 2_000.0, 5.0, listOf("base" to 1), "raw", 0.06,
            "Lepsze odmiany, nawozy i płodozmian – wyższe plony.", 1, 0),
        boost("irrigation", "Nawadnianie", "Water", 3, 2_200.0, 5.0, listOf("base" to 1), "raw", 0.05,
            "Deszczownie i zbiorniki – plony nie zależą od pogody.", 1, 1),
        unlock("food", "Przetwórstwo żywności", "🥫", 2_500.0, 6.0, listOf("base" to 1), listOf("food_plant"),
            "Linie produkcyjne i normy sanitarne – zboże staje się żywnością.", 1, 3),
        boost("cold", "Magazyny i chłodnie", "❄", 3, 2_000.0, 5.0, listOf("base" to 1), "storage", 1.0,
            "Chłodnie wydłużają trwałość – mniej towaru się marnuje.", 1, 5),
        boost("seeds", "Selekcja nasion", "Grass", 2, 4_000.0, 8.0, listOf("agronomy" to 2), "raw", 0.08,
            "Własna hodowla odmian odpornych na suszę.", 2, 0),
        unlock("energy", "Energetyka", "⚡", 5_000.0, 8.0, listOf("food" to 1), listOf("power_plant"),
            "Własna elektrownia: tańszy prąd dla połączonych zakładów.", 2, 2),
        boost("lines", "Linie produkcyjne", "📈", 3, 4_000.0, 8.0, listOf("food" to 1), "output", 0.04,
            "Szybsze maszyny pakujące i krótsze przezbrojenia.", 2, 3),
        boost("brand", "Marka własna", "🏷", 3, 3_500.0, 6.0, listOf("food" to 1), "retail", 0.08,
            "Rozpoznawalne opakowania – klienci wybierają Twoje produkty.", 2, 4),
        boost("packaging", "Opakowania próżniowe", "Inventory", 2, 3_000.0, 6.0, listOf("cold" to 1), "penalty", 0.08,
            "Dłuższa trwałość – mniej zepsutych dostaw.", 2, 5),
        boost("greenhouse", "Szklarnie całoroczne", "Park", 1, 12_000.0, 18.0, listOf("seeds" to 1, "irrigation" to 2), "raw", 0.12,
            "Warzywa i zboże przez cały rok, niezależnie od sezonu.", 3, 0, emp = 8),
        unlock("refine", "Biopaliwa i rafinacja", "⛽", 6_000.0, 10.0, listOf("energy" to 1), listOf("refinery"),
            "Paliwo z ropy i odpadów rolnych.", 3, 1),
        boost("haccp", "Normy HACCP", "HealthAndSafety", 3, 5_000.0, 8.0, listOf("lines" to 2), "output", 0.03,
            "Certyfikaty bezpieczeństwa żywności – mniej strat.", 3, 2),
        boost("automation", "Automatyzacja linii", "🤖", 3, 9_000.0, 14.0, listOf("lines" to 3), "workers", 0.05,
            "Roboty paletyzujące i sterowniki PLC.", 3, 3),
        boost("franchise", "Franczyza", "🏪", 3, 6_000.0, 10.0, listOf("brand" to 2), "retail", 0.10,
            "Sklepy partnerów pod Twoją marką.", 3, 4),
        boost("coldchain", "Łańcuch chłodniczy", "🚚", 2, 5_000.0, 8.0, listOf("cold" to 3), "penalty", 0.15,
            "Pewne dostawy w umowach – mniej kar.", 3, 5),
        boost("drones", "Rolnictwo precyzyjne", "Satellite", 2, 18_000.0, 24.0, listOf("greenhouse" to 1), "raw", 0.10,
            "Drony, satelity i czujniki gleby dawkują nawóz co do metra.", 4, 0, emp = 10),
        boost("biogas", "Biogazownia", "Recycling", 2, 8_000.0, 12.0, listOf("refine" to 1), "energy", 0.08,
            "Prąd z odpadów rolnych i resztek z przetwórni.", 4, 1),
        boost("robotics", "Robotyka magazynowa", "🦾", 3, 20_000.0, 24.0, listOf("automation" to 2, "cold" to 2), "output", 0.05,
            "Zautomatyzowane magazyny pracujące całą dobę.", 4, 3),
        boost("export", "Eksport żywności", "Flight", 2, 12_000.0, 18.0, listOf("franchise" to 1), "retail", 0.08,
            "Kontrakty z sieciami za granicą.", 4, 4),
        boost("hub", "Hub logistyczny", "Warehouse", 2, 10_000.0, 14.0, listOf("coldchain" to 1, "packaging" to 1), "storage", 1.0,
            "Centralny magazyn przy autostradzie.", 4, 5),
        boost("hyper", "Hipermarkety", "Storefront", 2, 30_000.0, 30.0, listOf("export" to 1, "hub" to 1), "retail", 0.12,
            "Wielkopowierzchniowe sklepy z pełną ofertą.", 5, 4, emp = 15),
        boost("foodtech", "Laboratorium smaku", "Science", 2, 25_000.0, 30.0, listOf("haccp" to 2, "robotics" to 1), "output", 0.05,
            "Nowe receptury i dłuższa przydatność produktów.", 5, 2),
        boost("agroholding", "Agroholding", "Agriculture", 1, 60_000.0, 48.0, listOf("drones" to 1, "foodtech" to 1, "biogas" to 1), "valuation", 0.12,
            "Od pola do półki w jednej grupie kapitałowej.", 6, 1, emp = 25),
        boost("empire", "Imperium spożywcze", "EmojiEvents", 1, 150_000.0, 72.0, listOf("agroholding" to 1, "hyper" to 1), "output", 0.10,
            "Szczyt drzewa: marka, którą zna każdy dom.", 7, 3, emp = 40),
    ))

    private val industry = Tree("industry", "Przemysł", "🏭", listOf(
        unlock("base", "Wydobycie surowców", "⛏", 0.0, 0.0, emptyList(), listOf("ore_mine", "oil_well", "silicon_pit", "store"),
            "Kopalnie rudy, szyby naftowe i odkrywki krzemu.", 0, 3),
        boost("heavy", "Ciężki sprzęt górniczy", "🚜", 3, 3_000.0, 6.0, listOf("base" to 1), "raw", 0.06,
            "Większe koparki i taśmociągi.", 1, 0),
        unlock("energy", "Energetyka", "⚡", 5_000.0, 8.0, listOf("base" to 1), listOf("power_plant"),
            "Turbina na ropę: tańszy prąd niż z sieci.", 1, 1),
        unlock("metal", "Metalurgia", "🔥", 4_000.0, 8.0, listOf("base" to 1), listOf("smelter"),
            "Wielki piec i walcownia – z rudy powstaje stal.", 1, 3),
        boost("geology", "Geologia złóż", "Landscape", 2, 3_500.0, 6.0, listOf("base" to 1), "raw", 0.05,
            "Odwierty badawcze – kopiesz tam, gdzie warto.", 1, 4),
        boost("storage", "Składowanie hurtowe", "📦", 3, 2_000.0, 5.0, listOf("base" to 1), "storage", 1.0,
            "Place składowe i suwnice.", 1, 5),
        boost("deepmine", "Kopalnia głębinowa", "Terrain", 2, 8_000.0, 12.0, listOf("heavy" to 2, "geology" to 1), "raw", 0.08,
            "Szyby do bogatszych pokładów rudy.", 2, 0),
        unlock("refine", "Rafinacja ropy", "⛽", 6_000.0, 10.0, listOf("energy" to 1), listOf("refinery"),
            "Destylacja frakcyjna – paliwo dla ludzi i transportu.", 2, 1),
        boost("heat", "Odzysk ciepła", "♨", 3, 4_000.0, 8.0, listOf("energy" to 1), "energy", 0.05,
            "Wymienniki i kogeneracja.", 2, 2),
        boost("steelworks", "Ciągłe odlewanie stali", "🏗", 3, 5_000.0, 8.0, listOf("metal" to 1), "output", 0.04,
            "Linia ciągła zamiast wsadów – większa wydajność huty.", 2, 3),
        boost("alloys", "Stopy specjalne", "Diamond", 2, 7_000.0, 10.0, listOf("metal" to 1), "output", 0.03,
            "Stal nierdzewna i narzędziowa – droższe zamówienia.", 2, 4),
        boost("rail", "Bocznica kolejowa", "Train", 2, 6_000.0, 10.0, listOf("storage" to 1), "penalty", 0.10,
            "Pociągi zamiast ciężarówek – pewne dostawy rudy i stali.", 2, 5),
        boost("pipeline", "Rurociągi", "GasMeter", 2, 9_000.0, 12.0, listOf("refine" to 1), "energy", 0.05,
            "Ropa płynie prosto do rafinerii.", 3, 1),
        unlock("crypto", "Kryptografia i koparki", "₿", 9_000.0, 12.0, listOf("energy" to 1, "heat" to 1), listOf("crypto_farm"),
            "Firmowa serwerownia kopiąca VirtualCoin.", 3, 2),
        unlock("machines", "Budowa maszyn", "⚙", 16_000.0, 20.0, listOf("metal" to 1, "steelworks" to 2), listOf("machine_works"),
            "Obrabiarki CNC – maszyny dla przemysłu i ludzi.", 3, 3),
        boost("automation", "Automatyzacja", "🤖", 3, 9_000.0, 14.0, listOf("steelworks" to 3), "workers", 0.05,
            "Sterowniki PLC i roboty przy powtarzalnych czynnościach.", 3, 4),
        boost("safety", "BHP i ratownictwo", "HealthAndSafety", 2, 5_000.0, 8.0, listOf("deepmine" to 1), "workers", 0.03,
            "Mniej wypadków – mniej przestojów i zwolnień.", 3, 0),
        unlock("semis", "Elektronika przemysłowa", "▦", 14_000.0, 16.0, listOf("machines" to 1), listOf("chip_fab"),
            "Sterowniki i chipy do własnych maszyn.", 4, 3, emp = 15),
        boost("robotics", "Robotyka", "🦾", 3, 20_000.0, 24.0, listOf("automation" to 2, "machines" to 1), "output", 0.06,
            "Linie w pełni zrobotyzowane, praca na trzy zmiany.", 4, 4),
        boost("smartgrid", "Inteligentna sieć", "ElectricalServices", 2, 14_000.0, 18.0, listOf("crypto" to 1, "pipeline" to 1), "energy", 0.07,
            "Zakłady pobierają prąd wtedy, gdy jest najtańszy.", 4, 1),
        boost("cnc5", "CNC 5-osiowe", "PrecisionManufacturing", 2, 22_000.0, 24.0, listOf("machines" to 1, "alloys" to 1), "output", 0.04,
            "Precyzyjne części dla lotnictwa i fabów.", 4, 5),
        unlock("euv", "Litografia EUV", "🔬", 60_000.0, 48.0, listOf("semis" to 1), listOf("litho_factory"),
            "Najtrudniejsza maszyna świata: źródło światła 13,5 nm.", 5, 3, rep = 55.0),
        boost("industry4", "Przemysł 4.0", "Hub", 1, 45_000.0, 48.0, listOf("robotics" to 2, "smartgrid" to 1), "workers", 0.08,
            "Cyfrowe bliźniaki zakładów i predykcyjne serwisy.", 5, 2, emp = 25),
        boost("steelgiant", "Koncern stalowy", "Factory", 1, 80_000.0, 60.0, listOf("cnc5" to 1, "rail" to 2), "valuation", 0.10,
            "Huty, kopalnie i kolej w jednej grupie.", 5, 5, emp = 30),
        boost("titan", "Tytan przemysłu", "EmojiEvents", 1, 180_000.0, 72.0, listOf("euv" to 1, "industry4" to 1, "steelgiant" to 1), "output", 0.10,
            "Szczyt drzewa: od rudy po maszyny do chipów.", 6, 3, emp = 45),
    ))

    private val technology = Tree("technology", "Technologie", "💻", listOf(
        unlock("base", "Start-up technologiczny", "💡", 0.0, 0.0, emptyList(), listOf("silicon_pit", "store"),
            "Własne źródło krzemu i salon sprzedaży.", 0, 3),
        unlock("energy", "Energetyka", "⚡", 5_000.0, 8.0, listOf("base" to 1), listOf("power_plant"),
            "Stabilne zasilanie dla fabryk.", 1, 1),
        boost("devs", "Zespół programistów", "Terminal", 3, 3_000.0, 6.0, listOf("base" to 1), "speed", 0.06,
            "Własne oprogramowanie przyspiesza badania.", 1, 2),
        unlock("semis", "Półprzewodniki", "▦", 14_000.0, 16.0, listOf("base" to 1), listOf("chip_fab"),
            "Clean room i fotolitografia starszej generacji.", 1, 3, emp = 10),
        unlock("crypto", "Kryptografia", "₿", 9_000.0, 12.0, listOf("base" to 1), listOf("crypto_farm"),
            "Serwerownia kopiąca VirtualCoin.", 1, 5),
        boost("green", "Zielona energia", "🌿", 3, 4_000.0, 8.0, listOf("energy" to 1), "energy", 0.06,
            "Panele i umowy PPA – mniejsze zużycie prądu z sieci.", 2, 0),
        boost("cloud", "Chmura obliczeniowa", "Cloud", 2, 6_000.0, 10.0, listOf("devs" to 2), "speed", 0.08,
            "Symulacje projektów na tysiącach serwerów.", 2, 1),
        boost("cleanroom", "Clean room klasy 1", "🧪", 3, 6_000.0, 10.0, listOf("semis" to 1), "output", 0.04,
            "Mniej zanieczyszczeń – wyższy uzysk dobrych chipów.", 2, 3),
        unlock("electronics", "Elektronika użytkowa", "📱", 18_000.0, 20.0, listOf("semis" to 1), listOf("electronics_plant"),
            "Montaż SMT: telefony i laptopy.", 2, 4),
        boost("security", "Cyberbezpieczeństwo", "Security", 2, 5_000.0, 8.0, listOf("crypto" to 1), "penalty", 0.10,
            "Szyfrowanie i audyty – nikt nie wykradnie projektów.", 2, 5),
        boost("solar", "Farma słoneczna", "SolarPower", 2, 10_000.0, 14.0, listOf("green" to 2), "energy", 0.07,
            "Własne panele na dachach fabryk.", 3, 0),
        boost("fabauto", "Automatyzacja fabów", "🤖", 3, 12_000.0, 16.0, listOf("cleanroom" to 2), "workers", 0.05,
            "Roboty transportujące wafle między maszynami.", 3, 2),
        unlock("machines", "Precyzyjne maszyny", "⚙", 16_000.0, 20.0, listOf("cleanroom" to 2), listOf("machine_works"),
            "Własne narzędzia produkcyjne.", 3, 3),
        boost("online", "Sprzedaż online", "🛒", 3, 5_000.0, 8.0, listOf("electronics" to 1), "retail", 0.08,
            "Sklep internetowy i premiery produktów.", 3, 4),
        boost("blockchain", "Blockchain dla firm", "Token", 2, 9_000.0, 12.0, listOf("security" to 1), "costs", 0.03,
            "Automatyczne rozliczenia i inteligentne kontrakty.", 3, 5),
        unlock("euv", "Litografia EUV", "🔬", 60_000.0, 48.0, listOf("machines" to 1), listOf("litho_factory"),
            "Źródło światła 13,5 nm i optyka próżniowa.", 4, 3, rep = 55.0),
        boost("ecosystem", "Ekosystem urządzeń", "Devices", 2, 20_000.0, 24.0, listOf("online" to 2), "retail", 0.10,
            "Telefon, laptop i zegarek, które działają razem.", 4, 4),
        boost("ml", "Uczenie maszynowe", "Psychology", 2, 15_000.0, 20.0, listOf("cloud" to 1, "fabauto" to 1), "output", 0.04,
            "Modele wykrywają wady wafli zanim trafią dalej.", 4, 1),
        unlock("foundry", "Odlewnia 3 nm", "🏭", 80_000.0, 48.0, listOf("euv" to 1), listOf("foundry"),
            "Wafle krzemowe naświetlane maszynami EUV.", 5, 3, emp = 25),
        boost("chiplets", "Chiplety i pakowanie 3D", "DeveloperBoard", 2, 40_000.0, 36.0, listOf("ml" to 1, "euv" to 1), "output", 0.05,
            "Kilka mniejszych układów w jednej obudowie – wyższy uzysk.", 5, 1),
        unlock("ai", "Akceleratory AI", "🧠", 45_000.0, 36.0, listOf("foundry" to 1, "electronics" to 1), listOf("gpu_lab"),
            "Chipy do sieci neuronowych – najdroższy towar gospodarki.", 6, 3),
        unlock("cpu", "Procesory", "🖥", 40_000.0, 30.0, listOf("foundry" to 1), listOf("cpu_fab"),
            "Wielordzeniowe procesory do komputerów i serwerów.", 6, 2),
        unlock("memory", "Pamięć DRAM", "💾", 30_000.0, 24.0, listOf("foundry" to 1), listOf("ram_fab"),
            "Kości pamięci RAM – bez nich nie ruszy żaden komputer.", 6, 4),
        boost("datacenter", "Centra danych AI", "🖥", 2, 60_000.0, 48.0, listOf("ai" to 1), "output", 0.06,
            "Własne superkomputery projektują lepsze chipy.", 7, 2),
        boost("platformai", "Platforma AI dla świata", "Language", 1, 90_000.0, 60.0, listOf("ai" to 1, "ecosystem" to 2), "valuation", 0.15,
            "Każdy chce korzystać z Twoich modeli – rynek kocha takie spółki.", 7, 4, emp = 30),
        boost("singularity", "Lider technologiczny", "EmojiEvents", 1, 200_000.0, 72.0, listOf("datacenter" to 1, "platformai" to 1, "chiplets" to 1), "speed", 0.30,
            "Szczyt drzewa: najszybsze badania w całej gospodarce.", 8, 3, emp = 50),
    ))

    private val consumer = Tree("consumer", "Dobra konsumpcyjne", "🛍", listOf(
        unlock("base", "Sieć sklepów", "🏪", 0.0, 0.0, emptyList(), listOf("store", "farm"),
            "Sklepy i własne pola na start.", 0, 3),
        unlock("food", "Przetwórstwo żywności", "🥫", 2_500.0, 6.0, listOf("base" to 1), listOf("food_plant"),
            "Produkty spożywcze pod własną marką.", 1, 1),
        boost("ads", "Reklama masowa", "📺", 3, 2_500.0, 5.0, listOf("base" to 1), "retail", 0.08,
            "Telewizja, billboardy i influencerzy.", 1, 3),
        boost("logistics2", "Centrum dystrybucji", "📦", 3, 2_000.0, 5.0, listOf("base" to 1), "storage", 1.0,
            "Duży magazyn centralny.", 1, 5),
        boost("design", "Studio wzornictwa", "Brush", 2, 3_500.0, 6.0, listOf("food" to 1), "retail", 0.05,
            "Produkty, które ładnie wyglądają na półce.", 2, 0),
        unlock("electronics", "Elektronika użytkowa", "📱", 18_000.0, 20.0, listOf("ads" to 2), listOf("electronics_plant"),
            "Montaż sprzętu z kupowanych chipów i stali.", 2, 2),
        boost("ecom", "E-commerce", "🛒", 3, 4_000.0, 6.0, listOf("ads" to 2), "retail", 0.08,
            "Sklep internetowy z dostawą w 24 h.", 2, 3),
        boost("influencers", "Influencerzy", "Campaign", 2, 3_000.0, 5.0, listOf("ads" to 1), "retail", 0.05,
            "Recenzje i unboxingi w social mediach.", 2, 4),
        unlock("energy", "Energetyka", "⚡", 5_000.0, 8.0, listOf("logistics2" to 1), listOf("power_plant"),
            "Tańszy prąd dla zakładów.", 2, 5),
        boost("automation", "Automatyzacja", "🤖", 3, 9_000.0, 14.0, listOf("electronics" to 1), "workers", 0.05,
            "Zrobotyzowane linie montażu.", 3, 1),
        boost("loyalty", "Program lojalnościowy", "💳", 3, 7_000.0, 10.0, listOf("ecom" to 2), "retail", 0.10,
            "Stali klienci wracają częściej.", 3, 3),
        boost("returns", "Łatwe zwroty", "Autorenew", 2, 5_000.0, 8.0, listOf("ecom" to 1, "logistics2" to 2), "penalty", 0.10,
            "Darmowe zwroty i szybka obsługa reklamacji.", 3, 4),
        boost("lastmile", "Dostawy ostatniej mili", "LocalShipping", 2, 8_000.0, 12.0, listOf("energy" to 1), "storage", 0.8,
            "Paczkomaty i własni kurierzy.", 3, 5),
        unlock("machines", "Sprzęt AGD (maszyny)", "⚙", 16_000.0, 20.0, listOf("automation" to 2), listOf("machine_works"),
            "Pralki, lodówki i narzędzia.", 4, 1),
        boost("premium", "Linia premium", "Diamond", 2, 18_000.0, 24.0, listOf("design" to 2, "loyalty" to 1), "retail", 0.10,
            "Droższe wersje produktów dla wymagających.", 4, 2),
        boost("omni", "Omnichannel", "Hub", 2, 15_000.0, 20.0, listOf("loyalty" to 2, "returns" to 1), "retail", 0.08,
            "Sklep, aplikacja i kurier jako jeden system.", 4, 4),
        boost("smarthome", "Inteligentny dom", "Wifi", 2, 30_000.0, 30.0, listOf("machines" to 1), "output", 0.05,
            "AGD sterowane z telefonu – droższe i chętniej kupowane.", 5, 1, emp = 15),
        boost("megamall", "Galerie handlowe", "Storefront", 2, 35_000.0, 30.0, listOf("omni" to 1, "lastmile" to 1), "retail", 0.12,
            "Własne centra handlowe w dużych miastach.", 5, 4, emp = 15),
        boost("lovebrand", "Ulubiona marka", "Favorite", 1, 60_000.0, 48.0, listOf("premium" to 1, "megamall" to 1), "valuation", 0.12,
            "Klienci stoją w kolejkach na premiery.", 6, 3, emp = 25),
        boost("retailking", "Król handlu", "EmojiEvents", 1, 150_000.0, 72.0, listOf("lovebrand" to 1, "smarthome" to 1), "retail", 0.15,
            "Szczyt drzewa: Twoje produkty są w każdym domu.", 7, 2, emp = 40),
    ))

    private val services = Tree("services", "Usługi", "🧾", listOf(
        unlock("base", "Punkty obsługi", "🏪", 0.0, 0.0, emptyList(), listOf("store"),
            "Lokale usługowe i sprzedaż.", 0, 3),
        boost("crm", "CRM i obsługa klienta", "☎", 3, 2_000.0, 5.0, listOf("base" to 1), "retail", 0.08,
            "Klienci wracają, gdy ktoś ich pamięta.", 1, 1),
        boost("training", "Szkolenia personelu", "School", 2, 2_000.0, 5.0, listOf("base" to 1), "workers", 0.03,
            "Uśmiech i kompetencje przy każdej wizycie.", 1, 3),
        boost("ops", "Standardy operacyjne", "📋", 3, 2_000.0, 5.0, listOf("base" to 1), "workers", 0.04,
            "Procedury i szkolenia – sprawniejszy zespół.", 1, 5),
        unlock("crypto", "Usługi IT i koparki", "₿", 9_000.0, 12.0, listOf("crm" to 2), listOf("crypto_farm", "power_plant"),
            "Serwerownia, własna energia i kopanie VXC.", 2, 0),
        boost("platform", "Platforma online", "🌐", 3, 5_000.0, 8.0, listOf("crm" to 2), "retail", 0.10,
            "Aplikacja i rezerwacje online.", 2, 2),
        boost("callcenter", "Contact center 24/7", "SupportAgent", 2, 4_000.0, 6.0, listOf("training" to 1), "penalty", 0.08,
            "Problemy klientów rozwiązane od ręki.", 2, 3),
        boost("outsourcing", "Outsourcing", "Groups", 3, 4_000.0, 8.0, listOf("ops" to 2), "costs", 0.04,
            "Część zadań taniej na zewnątrz.", 2, 5),
        boost("hosting", "Hosting i chmura", "Dns", 2, 8_000.0, 12.0, listOf("crypto" to 1), "energy", 0.06,
            "Serwery dla klientów i dla siebie, chłodzone powietrzem z zewnątrz.", 3, 0),
        boost("subscriptions", "Model subskrypcyjny", "Autorenew", 2, 7_000.0, 10.0, listOf("platform" to 2), "retail", 0.08,
            "Stały, przewidywalny przychód co miesiąc.", 3, 2),
        unlock("food", "Catering i gastronomia", "🍽", 6_000.0, 8.0, listOf("platform" to 2), listOf("food_plant", "farm"),
            "Własna kuchnia centralna i dostawy.", 3, 3),
        boost("shared", "Centrum usług wspólnych", "Apartment", 2, 9_000.0, 12.0, listOf("outsourcing" to 2), "costs", 0.04,
            "Księgowość i kadry dla całej grupy w jednym miejscu.", 3, 5),
        boost("franchise", "Franczyza usług", "🤝", 3, 10_000.0, 14.0, listOf("platform" to 3), "retail", 0.12,
            "Partnerzy w innych miastach pod Twoją marką.", 4, 2),
        boost("delivery", "Flota dostawców", "DeliveryDining", 2, 10_000.0, 14.0, listOf("food" to 1), "storage", 0.8,
            "Własni kurierzy na skuterach.", 4, 3),
        boost("fintech", "Płatności i fintech", "Paid", 2, 20_000.0, 24.0, listOf("hosting" to 1, "subscriptions" to 1), "valuation", 0.06,
            "Własna bramka płatności i karta klienta.", 4, 1, emp = 10),
        boost("consulting", "Doradztwo dla firm", "BusinessCenter", 2, 15_000.0, 20.0, listOf("shared" to 1, "callcenter" to 2), "costs", 0.03,
            "Sprzedajesz innym swoje procedury.", 4, 5),
        boost("superapp", "Superaplikacja", "Apps", 1, 60_000.0, 48.0, listOf("fintech" to 1, "franchise" to 2), "retail", 0.15,
            "Zakupy, jedzenie, płatności i rezerwacje w jednej aplikacji.", 5, 2, emp = 25),
        boost("servicegiant", "Gigant usług", "EmojiEvents", 1, 150_000.0, 72.0, listOf("superapp" to 1, "consulting" to 1, "delivery" to 1), "valuation", 0.15,
            "Szczyt drzewa: obsługujesz pół kraju.", 6, 3, emp = 40),
    ))

    val sectorTrees = mapOf("food" to food, "industry" to industry, "technology" to technology, "consumer" to consumer, "services" to services)
    val sectorNames = mapOf("food" to "Spożywcza", "industry" to "Przemysł", "technology" to "Technologie", "consumer" to "Dobra konsumpcyjne", "services" to "Usługi")

    fun sectorTree(sector: String): Tree = sectorTrees[sector] ?: industry
    fun treesFor(sector: String): List<Tree> = listOf(sectorTree(sector), management)
    fun allNodes(): List<Node> = (sectorTrees.values.flatMap { it.nodes } + management.nodes)
    fun anyNode(id: String): Node? = management.node(id) ?: sectorTrees.values.firstNotNullOfOrNull { it.node(id) }

    /** Węzły (we wszystkich drzewach), które odblokowują dany zakład. */
    fun unlockersOf(facility: String): List<Node> = allNodes().filter { facility in it.unlocks }.distinctBy { it.id }

    class Effects(val output: Double, val raw: Double, val energy: Double, val workers: Double,
                  val storage: Double, val retail: Double, val penalty: Double, val speed: Double,
                  val costs: Double, val valuation: Double, val diversify: Boolean)

    fun effects(levels: Map<String, Int>, sector: String): Effects {
        var output = 1.0; var raw = 1.0; var energy = 1.0; var workers = 1.0; var storage = 1.0
        var retail = 1.0; var penalty = 1.0; var speed = 1.0; var costs = 1.0; var valuation = 1.0; var diversify = false
        val seen = HashSet<String>()
        (treesFor(sector).flatMap { it.nodes } + allNodes()).forEach { n ->
            if (!seen.add(n.id)) return@forEach
            val l = minOf(levels[n.id] ?: 0, n.max)
            if (l <= 0) return@forEach
            val v = n.perLevel * l
            when (n.effect) {
                "output" -> output *= 1 + v
                "raw" -> raw *= 1 + v
                "energy" -> energy *= (1 - v).coerceAtLeast(0.4)
                "workers" -> workers *= (1 - v).coerceAtLeast(0.4)
                "storage" -> storage *= 1 + v
                "retail" -> retail *= 1 + v
                "penalty" -> penalty *= (1 - v).coerceAtLeast(0.1)
                "speed" -> speed *= 1 + v
                "costs" -> costs *= (1 - v).coerceAtLeast(0.5)
                "valuation" -> valuation *= 1 + v
                "diversify" -> diversify = true
            }
        }
        return Effects(output, raw, energy, workers, storage, retail, penalty, speed, costs, valuation, diversify)
    }

    /** Wszystkie wcześniejsze węzły w drzewie (do zaliczenia zakładów zbudowanych w starych zapisach). */
    fun withPrerequisites(tree: Tree, id: String, out: MutableMap<String, Int> = LinkedHashMap()): Map<String, Int> {
        val n = tree.node(id) ?: anyNode(id) ?: return out
        if ((out[id] ?: 0) < 1) out[id] = 1
        n.requires.forEach { (r, lvl) -> if ((out[r] ?: 0) < lvl) { out[r] = lvl; withPrerequisites(tree, r, out) } }
        return out
    }
}
