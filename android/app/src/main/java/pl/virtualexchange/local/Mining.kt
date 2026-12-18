package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Kopanie kryptowalut przez gracza – droga do wpływu na rynek bez zakładania firmy.
 *
 * Model wzorowany na prawdziwych sieciach proof-of-work:
 *  - każda moneta ma własny algorytm, czas bloku, nagrodę, halving i dostrajaną trudność,
 *  - nagroda trafia do górników proporcjonalnie do mocy (pula) albo w całości do znalazcy bloku (solo),
 *  - reszta sieci (NPC) dokłada lub wyłącza koparki zależnie od opłacalności, więc „gorączka” szybko się kończy,
 *  - górnicy z sieci sprzedają część nagród na giełdzie, a nowe monety zwiększają podaż.
 * Sprzęt kupuje się od firm z gospodarki (karty od Nerovii, ASIC-e od Sileki) – gdy im brakuje towaru,
 * zostaje droższy import.
 */
object MiningCatalog {
    class Coin(
        val symbol: String,
        val name: String,
        val algo: String,
        val unit: String,
        /** Docelowy czas bloku w minutach gry. */
        val blockMinutes: Double,
        val initialReward: Double,
        val halvingBlocks: Int,
        val retargetBlocks: Int,
        /** Moc reszty sieci na starcie. */
        val npcStartHash: Double,
        /** Koszt reszty sieci w USD na jednostkę mocy na dobę gry: prąd + amortyzacja sprzętu (rok). */
        val npcCostPerUnitDay: Double,
    )

    val coins = listOf(
        Coin("BTC", "Bitcoin", "SHA-256", "TH/s", 10.0, 0.00175, 52_560, 144, 60_000.0, 0.16),
        Coin("VXC", "VirtualCoin", "VexHash", "MH/s", 2.5, 0.04, 210_240, 288, 7_000.0, 0.032),
        Coin("KRN", "Kryon", "KryoHash", "MH/s", 1.0, 6.0, 525_600, 720, 60_000.0, 0.045),
    )
    val coinSymbols = setOf("VXC", "KRN")
    fun coin(symbol: String) = coins.firstOrNull { it.symbol == symbol }

    class Hardware(
        val id: String,
        val kind: String,           // gpu | asic | rig
        val name: String,
        val price: Double,
        val watts: Double,
        /** Moc na algorytmie (tylko pasujące algorytmy). */
        val hash: Map<String, Double>,
        /** Ile jednostek towaru z gospodarki zużywa produkcja (karty: „gpu” Nerovii, ASIC: „chips” Sileki). */
        val units: Double = 0.0,
        /** Rama koparki / serwer AI: liczba gniazd i moc zasilacza w W. */
        val slots: Int = 0,
        val psu: Double = 0.0,
        val note: String = "",
        // Parametry AI (jak HARDWARE w backend/app/mining.py): pamięć GB, TFLOPS FP16, przepustowość TB/s, FP8, moduł SXM.
        val segment: String = "consumer",
        val vram: Int = 0,
        val tflops: Double = 0.0,
        val bw: Double = 0.0,
        val fp8: Boolean = false,
        val sxm: Boolean = false,
        // Serwer AI: pobór obudowy, połączenie kart (pcie / nvlink), czy przyjmuje moduły SXM.
        val baseWatts: Double = 0.0,
        val fabric: String = "",
        val sxmHost: Boolean = false,
        /** Serwer CPU: rdzenie i części z gospodarki (procesory Coretexu, pamięć Memory) na sztukę. */
        val cores: Int = 0,
        val parts: Map<String, Double> = emptyMap(),
    )

    val hardware = listOf(
        Hardware("nx2060", "gpu", "Nerovia NX 2060", 280.0, 130.0, mapOf("VexHash" to 28.0, "KryoHash" to 18.0), 0.15,
            note = "Tania na start, słaba sprawność.", vram = 6, tflops = 26.0, bw = 0.34),
        Hardware("nx3070", "gpu", "Nerovia NX 3070", 520.0, 140.0, mapOf("VexHash" to 62.0, "KryoHash" to 40.0), 0.28,
            note = "Najlepszy stosunek mocy do prądu na VexHash.", vram = 8, tflops = 40.0, bw = 0.45),
        Hardware("nx3080", "gpu", "Nerovia NX 3080", 780.0, 230.0, mapOf("VexHash" to 98.0, "KryoHash" to 70.0), 0.42,
            note = "Mocna, ale grzeje i ciągnie prąd.", vram = 10, tflops = 60.0, bw = 0.76),
        Hardware("nx4080", "gpu", "Nerovia NX 4080 (16 GB)", 1150.0, 280.0, mapOf("VexHash" to 112.0, "KryoHash" to 98.0), 0.63,
            note = "Dużo pamięci jak na kartę do gier; sensowna pod małe modele AI.", vram = 16, tflops = 98.0, bw = 0.72, fp8 = true),
        Hardware("nx4090", "gpu", "Nerovia NX 4090", 1650.0, 320.0, mapOf("VexHash" to 135.0, "KryoHash" to 128.0), 0.9,
            note = "Flagowiec; najlepsza na KryoHash i najlepsza konsumencka do AI.", vram = 24, tflops = 165.0, bw = 1.0, fp8 = true),
        // Karty profesjonalne: dużo pamięci i mocy do AI, drogie, kopanie się nimi nie zwraca.
        Hardware("nv_l20", "gpu", "Nerovia L20 (24 GB)", 2400.0, 75.0, mapOf("VexHash" to 40.0, "KryoHash" to 30.0), 1.3,
            note = "Mała karta do serwowania modeli: 75 W, ale wolna pamięć.", segment = "pro", vram = 24, tflops = 120.0, bw = 0.3, fp8 = true),
        Hardware("nv_v40", "gpu", "Nerovia V40 (48 GB)", 5200.0, 300.0, mapOf("VexHash" to 110.0, "KryoHash" to 95.0), 2.8,
            note = "Karta stacji roboczej: 48 GB pamięci, pasywne chłodzenie.", segment = "pro", vram = 48, tflops = 150.0, bw = 0.86),
        Hardware("nv_v80", "gpu", "Nerovia V80 (80 GB)", 12500.0, 400.0, mapOf("VexHash" to 150.0, "KryoHash" to 140.0), 6.8,
            note = "Akcelerator centrum danych, 80 GB HBM.", segment = "pro", vram = 80, tflops = 312.0, bw = 2.0),
        Hardware("nv_h90", "gpu", "Nerovia H90 SXM (94 GB)", 28000.0, 700.0, mapOf("VexHash" to 190.0, "KryoHash" to 180.0), 15.0,
            note = "Akcelerator AI w module SXM – tylko w serwerze HGX z NVLink.", segment = "pro", vram = 94, tflops = 990.0, bw = 3.35,
            fp8 = true, sxm = true),
        Hardware("nv_b100", "gpu", "Nerovia B100 SXM (180 GB)", 52000.0, 1000.0, mapOf("VexHash" to 240.0, "KryoHash" to 230.0), 28.0,
            note = "Najnowsza generacja: ponad dwa razy więcej mocy i pamięci niż H90. Moduł SXM.", segment = "pro", vram = 180,
            tflops = 2250.0, bw = 8.0, fp8 = true, sxm = true),
        Hardware("hf_s9", "asic", "Hashforge S9", 180.0, 1350.0, mapOf("SHA-256" to 14.0), 2.0,
            note = "Stary ASIC z drugiej ręki. Opłaca się tylko przy bardzo tanim prądzie."),
        Hardware("hf_s19", "asic", "Hashforge S19", 1900.0, 3250.0, mapOf("SHA-256" to 95.0), 12.0,
            note = "Standard kopalni Bitcoina."),
        Hardware("hf_s21", "asic", "Hashforge S21", 4800.0, 3550.0, mapOf("SHA-256" to 200.0), 25.0,
            note = "Najnowszy ASIC, najniższe zużycie na TH."),
        Hardware("rig6", "rig", "Rama 6×GPU + zasilacz 1000 W", 140.0, 0.0, emptyMap(), slots = 6, psu = 1000.0,
            note = "Otwarta rama, riser-y, zasilacz 80+ Gold."),
        Hardware("rig6p", "rig", "Rama 6×GPU + zasilacz 1600 W", 260.0, 0.0, emptyMap(), slots = 6, psu = 1600.0,
            note = "Mocniejszy zasilacz pod NX 3080/4090."),
        // Serwery CPU (jak mining.HARDWARE): farma obliczeń albo hosting; zajmują gniazdo jak ASIC.
        Hardware("cpu1u", "cpu", "Serwer 1U · 32 rdzenie", 2400.0, 350.0, emptyMap(), cores = 32,
            parts = mapOf("cpu" to 1.0, "ram" to 4.0), note = "Mały serwer do szafy – dobry na pierwsze zlecenia."),
        Hardware("cpu2u", "cpu", "Serwer 2U · 128 rdzeni", 8200.0, 950.0, emptyMap(), cores = 128,
            parts = mapOf("cpu" to 2.0, "ram" to 16.0), note = "Dwa procesory po 64 rdzenie – najlepsza cena za rdzeń."),
        Hardware("cpublade", "cpu", "Kaseta blade · 384 rdzenie", 23000.0, 2600.0, emptyMap(), cores = 384,
            parts = mapOf("cpu" to 6.0, "ram" to 48.0), note = "Sześć procesorów w jednej obudowie; dużo ciepła na jedno gniazdo."),
        // Obudowy serwerów AI (stoją w serwerowni, nie w kopalni); części wybiera się w Serwerowni AI.
        Hardware("ws4", "server", "Stacja robocza AI (4× PCIe)", 1800.0, 0.0, emptyMap(), slots = 4, psu = 2200.0,
            note = "Wieża na biurko: 4 karty PCIe (do gier albo profesjonalne). Dobra na start.", segment = "pro", baseWatts = 120.0, fabric = "pcie"),
        Hardware("srv4u8", "server", "Serwer 4U 8× PCIe", 6500.0, 0.0, emptyMap(), slots = 8, psu = 5500.0,
            note = "Serwer do szafy: 8 kart PCIe połączonych przez magistralę PCIe 4.0.", segment = "pro", baseWatts = 250.0, fabric = "pcie"),
        Hardware("hgx8", "server", "Serwer HGX 8× SXM z NVLink", 24000.0, 0.0, emptyMap(), slots = 8, psu = 10500.0,
            note = "Płyta HGX: 8 modułów SXM (H90/B100) spiętych NVLink – trening skaluje się prawie liniowo.", segment = "pro",
            baseWatts = 500.0, fabric = "nvlink", sxmHost = true),
    )

    /** Moduł SXM (H90, B100) tylko do serwera HGX, a HGX przyjmuje tylko moduły SXM (jak mining.fits). */
    fun fits(card: Hardware, host: Hardware) = card.sxm == host.sxmHost
    fun fitError(card: Hardware, host: Hardware) =
        if (card.sxm) "${card.name} to moduł SXM – zamontujesz go tylko w serwerze HGX" else "${host.name} przyjmuje tylko moduły SXM (H90, B100)"
    fun hw(id: String) = hardware.firstOrNull { it.id == id }

    class Location(
        val id: String,
        val name: String,
        val slots: Int,
        val maxKw: Double,
        val coolingKw: Double,
        val power: Double,          // USD/kWh
        val rentPerDay: Double,
        val price: Double,
        val ambient: Double,
        val description: String,
    )

    val locations = listOf(
        Location("room", "Pokój", 2, 1.8, 1.4, 0.24, 0.0, 0.0, 23.0, "Gniazdko w mieszkaniu i otwarte okno. Taryfa domowa."),
        Location("garage", "Garaż", 6, 7.0, 5.0, 0.19, 4.0, 1_500.0, 18.0, "Osobne przyłącze 7 kW i wentylatory w ścianie."),
        Location("warehouse", "Hala magazynowa", 16, 30.0, 20.0, 0.13, 25.0, 9_000.0, 20.0, "Taryfa przemysłowa i klimatyzacja."),
        Location("hydro", "Kontener przy elektrowni wodnej", 40, 120.0, 90.0, 0.06, 120.0, 45_000.0, 12.0,
            "Prąd prosto z turbiny. Najtaniej na świecie, ale trzeba mieć skalę."),
    )
    fun location(id: String) = locations.firstOrNull { it.id == id }

    /** Poziomy chłodzenia lokalizacji: wentylatory → klimatyzacja → chłodzenie zanurzeniowe. */
    val coolingNames = listOf("Standard", "Wentylatory przemysłowe", "Klimatyzacja precyzyjna", "Chłodzenie zanurzeniowe")
    fun coolingMult(level: Int) = 1.0 + 0.35 * level
    fun coolingCost(loc: Location, level: Int) = (loc.coolingKw * 260.0 * (level + 1)).coerceAtLeast(300.0)

    /** Tryby pracy: eco (undervolt), standard, OC. */
    fun modeHash(mode: String) = when (mode) { "eco" -> 0.82; "oc" -> 1.14; else -> 1.0 }
    fun modeWatts(mode: String) = when (mode) { "eco" -> 0.66; "oc" -> 1.32; else -> 1.0 }
    fun modeWear(mode: String) = when (mode) { "eco" -> 0.7; "oc" -> 1.7; else -> 1.0 }
}

/** Stan sieci jednej monety. */
class CoinNetwork(val symbol: String) {
    var height = 0L
    var difficultyHash = 0.0
    var npcHash = 0.0
    var reward = 0.0
    var windowBlocks = 0
    var windowMinutes = 0.0
    var minted = 0.0
    /** Ostatnio policzona moc gracza i firm (do widoku). */
    var playerHash = 0.0
    var companyHash = 0.0
    val log = ArrayDeque<JSONObject>()

    fun toJson(): JSONObject = JSONObject().put("symbol", symbol).put("height", height).put("difficulty_hash", difficultyHash)
        .put("npc_hash", npcHash).put("reward", reward).put("window_blocks", windowBlocks).put("window_minutes", windowMinutes)
        .put("minted", minted).put("log", JSONArray().also { a -> log.forEach { a.put(it) } })

    companion object {
        fun from(o: JSONObject): CoinNetwork = CoinNetwork(o.optString("symbol")).apply {
            height = o.optLong("height"); difficultyHash = o.optDouble("difficulty_hash", 0.0)
            npcHash = o.optDouble("npc_hash", 0.0); reward = o.optDouble("reward", 0.0)
            windowBlocks = o.optInt("window_blocks"); windowMinutes = o.optDouble("window_minutes", 0.0)
            minted = o.optDouble("minted", 0.0)
            o.optJSONArray("log")?.let { a -> for (i in 0 until a.length()) log.addLast(a.getJSONObject(i)) }
        }
    }
}

/** Urządzenie w kopalni gracza. */
class MiningDevice(
    val id: Int,
    val model: String,
    var rig: Int = 0,            // GPU: id ramy (0 = w magazynie)
    var installed: Boolean = false, // ASIC / rama: zajmuje gniazdo lokalizacji
    var condition: Double = 100.0,
    var mode: String = "std",
    var coin: String = "",       // rama i ASIC: kopana moneta
    var broken: Boolean = false,
    var hours: Double = 0.0,
    /** Serwer AI: rola (train / serve / off) i części (cpu, ram, net, disk). */
    var role: String = "train",
    var cfg: MutableMap<String, String>? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("model", model).put("rig", rig).put("installed", installed)
        .put("condition", condition).put("mode", mode).put("coin", coin).put("broken", broken).put("hours", hours)
        .also { o -> if (MiningCatalog.hw(model)?.kind == "server") o.put("role", role).put("cfg", JSONObject((cfg ?: emptyMap<String, String>()) as Map<*, *>)) }
        .also { o -> if (MiningCatalog.hw(model)?.kind == "cpu") o.put("role", cpuRole()) }

    /** Serwer CPU: „compute” (zlecenia) albo „hosting”. */
    fun cpuRole() = if (role == "hosting") "hosting" else "compute"

    companion object {
        fun from(o: JSONObject) = MiningDevice(o.optInt("id"), o.optString("model"), o.optInt("rig"), o.optBoolean("installed"),
            o.optDouble("condition", 100.0), o.optString("mode", "std"), o.optString("coin"), o.optBoolean("broken"), o.optDouble("hours", 0.0),
            o.optString("role", "train"),
            o.optJSONObject("cfg")?.let { c -> val m = LinkedHashMap<String, String>(); c.keys().forEach { k -> m[k] = c.getString(k) }; m })
    }
}

/** Cała kopalnia gracza + sieci monet. Rozliczenia pieniędzy robi [OfflineMarket]. */
class MiningState {
    val networks = LinkedHashMap<String, CoinNetwork>()
    val devices = ArrayList<MiningDevice>()
    var seq = 0
    var location = "room"
    val owned = linkedSetOf("room")
    val cooling = HashMap<String, Int>()
    val poolMode = HashMap<String, String>()
    var temperature = 23.0
    var tripped = false
    var noPower = false
    var minedUsdTotal = 0.0
    var powerCostTotal = 0.0
    val minedTotal = HashMap<String, Double>()
    /** Godzinowe podsumowania (ostatnie 48 h gry): przychód, prąd, moc. */
    val history = ArrayDeque<JSONObject>()
    val events = ArrayDeque<JSONObject>()
    var hourAcc = JSONObject()
    var hourMinutes = 0.0
    var startedAt = 0L
    /** Serwery CPU: zlecenia i hosting (jak farm["compute"] na serwerze) oraz moc z ostatniego kroku. */
    var compute: JSONObject? = null
    var cpuCores = mapOf("compute" to 0.0, "hosting" to 0.0)
    var hostingUp = false

    fun ensureNetworks(price: (String) -> Double) {
        MiningCatalog.coins.forEach { c ->
            if (networks.containsKey(c.symbol)) return@forEach
            networks[c.symbol] = CoinNetwork(c.symbol).apply {
                npcHash = c.npcStartHash
                difficultyHash = c.npcStartHash
                reward = c.initialReward
            }
            if (!poolMode.containsKey(c.symbol)) poolMode[c.symbol] = "pool"
        }
    }

    fun event(time: Long, text: String, tone: String = "info") {
        events.addFirst(JSONObject().put("t", time).put("text", text).put("tone", tone))
        while (events.size > 40) events.removeLast()
    }

    fun toJson(): JSONObject = JSONObject()
        .put("networks", JSONObject().also { o -> networks.forEach { (k, v) -> o.put(k, v.toJson()) } })
        .put("devices", JSONArray().also { a -> devices.forEach { a.put(it.toJson()) } })
        .put("seq", seq).put("location", location)
        .put("owned", JSONArray().also { a -> owned.forEach { a.put(it) } })
        .put("cooling", JSONObject().also { o -> cooling.forEach { (k, v) -> o.put(k, v) } })
        .put("pool", JSONObject().also { o -> poolMode.forEach { (k, v) -> o.put(k, v) } })
        .put("temperature", temperature).put("tripped", tripped).put("no_power", noPower)
        .put("mined_usd_total", minedUsdTotal).put("power_cost_total", powerCostTotal)
        .put("mined_total", JSONObject().also { o -> minedTotal.forEach { (k, v) -> o.put(k, v) } })
        .put("history", JSONArray().also { a -> history.forEach { a.put(it) } })
        .put("events", JSONArray().also { a -> events.forEach { a.put(it) } })
        .put("hour_acc", hourAcc).put("hour_minutes", hourMinutes).put("started_at", startedAt)
        .also { o -> compute?.let { o.put("compute", it) } }

    fun load(o: JSONObject?) {
        if (o == null) return
        o.optJSONObject("networks")?.let { n ->
            val keys = n.keys(); while (keys.hasNext()) { val k = keys.next(); networks[k] = CoinNetwork.from(n.getJSONObject(k)) }
        }
        o.optJSONArray("devices")?.let { a -> for (i in 0 until a.length()) devices.add(MiningDevice.from(a.getJSONObject(i))) }
        seq = o.optInt("seq", devices.maxOfOrNull { it.id } ?: 0)
        location = o.optString("location", "room")
        o.optJSONArray("owned")?.let { a -> for (i in 0 until a.length()) owned.add(a.getString(i)) }
        o.optJSONObject("cooling")?.let { c -> val keys = c.keys(); while (keys.hasNext()) { val k = keys.next(); cooling[k] = c.optInt(k) } }
        o.optJSONObject("pool")?.let { c -> val keys = c.keys(); while (keys.hasNext()) { val k = keys.next(); poolMode[k] = c.optString(k) } }
        temperature = o.optDouble("temperature", 23.0); tripped = o.optBoolean("tripped"); noPower = o.optBoolean("no_power")
        minedUsdTotal = o.optDouble("mined_usd_total", 0.0); powerCostTotal = o.optDouble("power_cost_total", 0.0)
        o.optJSONObject("mined_total")?.let { c -> val keys = c.keys(); while (keys.hasNext()) { val k = keys.next(); minedTotal[k] = c.optDouble(k, 0.0) } }
        o.optJSONArray("history")?.let { a -> for (i in 0 until a.length()) history.addLast(a.getJSONObject(i)) }
        o.optJSONArray("events")?.let { a -> for (i in 0 until a.length()) events.addLast(a.getJSONObject(i)) }
        hourAcc = o.optJSONObject("hour_acc") ?: JSONObject(); hourMinutes = o.optDouble("hour_minutes", 0.0)
        startedAt = o.optLong("started_at", 0L)
        compute = o.optJSONObject("compute")
    }

    /** Rdzenie zainstalowanych serwerów CPU w roli (nominalnie). */
    fun cpuCoresOf(role: String): Long = devices.filter { it.installed && MiningCatalog.hw(it.model)?.kind == "cpu" && it.cpuRole() == role }
        .sumOf { (MiningCatalog.hw(it.model)?.cores ?: 0).toLong() }

    fun loc() = MiningCatalog.location(location) ?: MiningCatalog.locations.first()
    fun coolingKw(): Double = loc().coolingKw * MiningCatalog.coolingMult(cooling[location] ?: 0)
    fun usedSlots(): Int = devices.count { it.installed }
    fun gpusOn(rigId: Int) = devices.filter { it.rig == rigId && MiningCatalog.hw(it.model)?.kind == "gpu" }
    fun serverIds(): Set<Int> = devices.filter { MiningCatalog.hw(it.model)?.kind == "server" }.map { it.id }.toSet()
    /** Serwer AI albo karta w serwerze AI – zarządza nimi serwerownia, nie kopalnia (jak mining.in_datacenter). */
    fun inDatacenter(d: MiningDevice, servers: Set<Int> = serverIds()): Boolean {
        val kind = MiningCatalog.hw(d.model)?.kind
        return kind == "server" || (kind == "gpu" && d.rig != 0 && d.rig in servers)
    }

    /** Jednostka pracująca w gnieździe: rama z kartami albo ASIC. */
    class RunUnit(val device: MiningDevice, val watts: Double, val hash: Double, val algo: String, val coin: String, val status: String,
                  val cpu: Boolean = false, val cores: Double = 0.0)

    /** Pobór i moc każdej zainstalowanej jednostki przed ograniczeniami lokalizacji (bez temperatury). */
    fun units(): List<RunUnit> = devices.filter { it.installed }.map { d ->
        val hw = MiningCatalog.hw(d.model)!!
        val coin = MiningCatalog.coin(d.coin)
        if (hw.kind == "cpu") {
            val ok = !d.broken
            RunUnit(d, if (ok) hw.watts * MiningCatalog.modeWatts(d.mode) else 0.0, 0.0, "", "",
                if (d.broken) "Uszkodzony" else if (d.cpuRole() == "hosting") "Hosting" else "Obliczenia", cpu = true,
                cores = if (ok) hw.cores * MiningCatalog.modeHash(d.mode) * conditionMult(d.condition) else 0.0)
        } else if (hw.kind == "asic") {
            val algo = "SHA-256"
            val ok = !d.broken && coin?.algo == algo
            val h = if (ok) (hw.hash[algo] ?: 0.0) * MiningCatalog.modeHash(d.mode) * conditionMult(d.condition) else 0.0
            RunUnit(d, if (ok) hw.watts * MiningCatalog.modeWatts(d.mode) else 0.0, h, algo, d.coin,
                when { d.broken -> "Uszkodzony"; coin == null -> "Wybierz monetę"; else -> "Pracuje" })
        } else {
            val cards = gpusOn(d.id).filter { !it.broken }
            val algo = coin?.algo ?: ""
            val watts = cards.sumOf { (MiningCatalog.hw(it.model)?.watts ?: 0.0) * MiningCatalog.modeWatts(d.mode) }
            val supported = cards.all { MiningCatalog.hw(it.model)?.hash?.containsKey(algo) == true }
            val status = when {
                coin == null -> "Wybierz monetę"
                cards.isEmpty() -> "Brak kart"
                !supported -> "Karty nie obsługują ${coin.algo}"
                watts > hw.psu -> "Za słaby zasilacz (${watts.toInt()} W > ${hw.psu.toInt()} W)"
                else -> "Pracuje"
            }
            if (status != "Pracuje") RunUnit(d, 0.0, 0.0, algo, d.coin, status)
            else RunUnit(d, watts + 35.0, cards.sumOf { (MiningCatalog.hw(it.model)?.hash?.get(algo) ?: 0.0) *
                conditionMult(it.condition) } * MiningCatalog.modeHash(d.mode), algo, d.coin, status)
        }
    }

    fun conditionMult(c: Double) = if (c >= 60.0) 1.0 else 0.7 + 0.5 * c / 100.0

    /** Temperatura w lokalizacji z bilansu ciepła; powyżej 80°C sprzęt dławi taktowanie. */
    fun computeTemperature(heatKw: Double): Double = loc().ambient + 58.0 * heatKw / max(0.1, coolingKw())
    fun throttle(t: Double) = if (t <= 80.0) 1.0 else max(0.3, 1.0 - (t - 80.0) * 0.04)

    /** Godzinowe zużycie sprzętu (w punktach stanu %) przy danej temperaturze i trybie. */
    fun wear(t: Double, mode: String): Double {
        val heat = if (t > 65.0) 1.0 + ((t - 65.0) / 10.0).let { it * it } else 1.0
        return 0.004 * heat * MiningCatalog.modeWear(mode)
    }

    companion object {
        /** Proces Poissona: liczba bloków w odcinku czasu. */
        fun poisson(rnd: java.util.Random, mean: Double): Int {
            if (mean <= 0.0) return 0
            if (mean > 30.0) return max(0, (mean + kotlin.math.sqrt(mean) * rnd.nextGaussian()).toInt())
            val l = exp(-mean); var k = 0; var p = 1.0
            do { k++; p *= rnd.nextDouble() } while (p > l)
            return k - 1
        }

        fun clampGrowth(x: Double) = min(0.015, max(-0.02, x))
    }
}

/**
 * Opłacalność sprzętu w tej chwili (to samo co serwer w mining.hardware_outlook): najlepsza moneta,
 * zysk na dobę przy cenie prądu gracza, zwrot i próg ceny prądu. Opis w sklepie wynika z rynku, nie z katalogu.
 */
object MiningOutlook {
    class Outlook(
        val bestAlgo: String, val bestCoin: String, val revenueDay: Double, val powerDay: Double,
        val profitDay: Double, val paybackDays: Double?, val breakevenPower: Double?, val wattsPerUnit: Double?,
    ) {
        fun toJson(): JSONObject = JSONObject().put("best_algo", bestAlgo).put("best_coin", bestCoin)
            .put("revenue_day", revenueDay).put("power_day", powerDay).put("profit_day", profitDay)
            .put("payback_days", paybackDays ?: JSONObject.NULL).put("breakeven_power", breakevenPower ?: JSONObject.NULL)
            .put("watts_per_unit", wattsPerUnit ?: JSONObject.NULL)
    }

    fun of(hw: MiningCatalog.Hardware, perAlgo: Map<String, Double>, coinOfAlgo: Map<String, String>,
           powerPrice: Double, price: Double): Outlook? {
        if (hw.hash.isEmpty()) return null
        val best = hw.hash.keys.maxByOrNull { (hw.hash[it] ?: 0.0) * (perAlgo[it] ?: 0.0) } ?: return null
        val rate = hw.hash[best] ?: 0.0
        val revenue = rate * (perAlgo[best] ?: 0.0)
        val kwhDay = hw.watts / 1000.0 * 24.0
        val power = kwhDay * powerPrice
        val profit = revenue - power
        return Outlook(best, coinOfAlgo[best] ?: "", revenue, power, profit,
            if (profit > 0) price / profit else null,
            if (kwhDay > 0) revenue / kwhDay else null,
            if (rate > 0) hw.watts / rate else null)
    }

    private fun pl(x: Double) = String.format(java.util.Locale.US, "%.2f", x).replace('.', ',')

    fun note(hw: MiningCatalog.Hardware, o: Outlook?, rank: Int, peers: Int, powerPrice: Double): String {
        if (o == null) return "${hw.slots} gniazd na karty, zasilacz ${hw.psu.toInt()} W. " +
            if (hw.psu >= 1500) "Wystarczy na mocne karty (NX 3080/4090)." else "Na NX 4090/3080 może zabraknąć mocy zasilacza."
        val unit = if (o.bestAlgo == "SHA-256") "TH/s" else "MH/s"
        val head = when {
            o.profitDay <= 0 -> "Teraz się nie opłaca."
            rank == 0 -> "Teraz najszybszy zwrot w swojej klasie."
            rank == peers - 1 -> "Teraz najwolniejszy zwrot w swojej klasie."
            else -> "Zwrot: miejsce ${rank + 1} z $peers w swojej klasie."
        }
        val sb = StringBuilder(head).append(" Najlepiej kopie ${o.bestCoin} (${pl(o.wattsPerUnit ?: 0.0)} W na 1 $unit).")
        if (o.profitDay > 0) {
            sb.append(" Przy Twoim prądzie (${pl(powerPrice)} USD/kWh) zysk ok. ${pl(o.profitDay)} USD na dobę gry")
            sb.append(o.paybackDays?.let { ", zwrot po ~${it.toInt()} dniach." } ?: ".")
        } else {
            sb.append(" Przy Twoim prądzie (${pl(powerPrice)} USD/kWh) strata ${pl(-o.profitDay)} USD na dobę gry.")
        }
        o.breakevenPower?.let { sb.append(" Na plusie, dopóki prąd jest tańszy niż ${pl(it)} USD/kWh.") }
        return sb.toString()
    }

    /** Opisy dla całego sklepu: ranking zwrotu w obrębie rodzaju sprzętu (strata = na końcu). */
    fun shop(prices: Map<String, Double>, perAlgo: Map<String, Double>, coinOfAlgo: Map<String, String>,
             powerPrice: Double): Map<String, Pair<String, Outlook?>> {
        val outlooks = MiningCatalog.hardware.associate { it.id to of(it, perAlgo, coinOfAlgo, powerPrice, prices[it.id] ?: it.price) }
        return MiningCatalog.hardware.associate { hw ->
            val peers = MiningCatalog.hardware.filter { it.kind == hw.kind && outlooks[it.id] != null }
                .sortedBy { outlooks[it.id]?.paybackDays ?: Double.MAX_VALUE }
            val rank = peers.indexOfFirst { it.id == hw.id }.coerceAtLeast(0)
            hw.id to (note(hw, outlooks[hw.id], rank, peers.size, powerPrice) to outlooks[hw.id])
        }
    }
}
