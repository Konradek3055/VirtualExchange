package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Serwerownia AI w grze offline – przeniesiona 1:1 z backend/app/ai_lab.py (wzory, rynek modeli, format JSON
 * odpowiedzi GET /ai i POST /ai/{op}). Zmiana wzorów na serwerze wymaga zmiany tutaj (test: AiLabTest).
 *
 * Różnice offline (prostsze, bo gra jednoosobowa w telefonie):
 *  - własny magazyn serwerów i kart serwerowni (kopalnia offline ma osobny sprzęt),
 *  - hurtownia bez stanów magazynowych i importu: zakup od razu po cenie katalogowej, sprzęt się nie zużywa,
 *  - rabat asystenta na płace firm jest liczony, ale firmy offline go jeszcze nie stosują.
 */
object AiCatalog {
    class Hw(
        val id: String, val kind: String, val name: String, val price: Double, val watts: Double,
        val segment: String = "consumer", val vram: Int = 0, val tflops: Double = 0.0, val bw: Double = 0.0,
        val fp8: Boolean = false, val sxm: Boolean = false, val stockCap: Int = 40,
        val slots: Int = 0, val baseWatts: Double = 0.0, val fabric: String = "", val sxmHost: Boolean = false,
        val note: String = "",
    )

    val hardware = listOf(
        Hw("nx2060", "gpu", "Nerovia NX 2060", 280.0, 130.0, vram = 6, tflops = 26.0, bw = 0.34, note = "Tania na start, słaba sprawność."),
        Hw("nx3070", "gpu", "Nerovia NX 3070", 520.0, 140.0, vram = 8, tflops = 40.0, bw = 0.45, note = "Najlepszy stosunek mocy do prądu na VexHash."),
        Hw("nx3080", "gpu", "Nerovia NX 3080", 780.0, 230.0, vram = 10, tflops = 60.0, bw = 0.76, note = "Mocna, ale grzeje i ciągnie prąd."),
        Hw("nx4080", "gpu", "Nerovia NX 4080 (16 GB)", 1150.0, 280.0, vram = 16, tflops = 98.0, bw = 0.72, fp8 = true,
            note = "Dużo pamięci jak na kartę do gier; sensowna pod małe modele AI."),
        Hw("nx4090", "gpu", "Nerovia NX 4090", 1650.0, 320.0, vram = 24, tflops = 165.0, bw = 1.0, fp8 = true,
            note = "Flagowiec; najlepsza na KryoHash i najlepsza konsumencka do AI."),
        Hw("nv_l20", "gpu", "Nerovia L20 (24 GB)", 2400.0, 75.0, "pro", 24, 120.0, 0.3, fp8 = true, stockCap = 16,
            note = "Mała karta do serwowania modeli: 75 W, ale wolna pamięć."),
        Hw("nv_v40", "gpu", "Nerovia V40 (48 GB)", 5200.0, 300.0, "pro", 48, 150.0, 0.86, stockCap = 12,
            note = "Karta stacji roboczej: 48 GB pamięci, pasywne chłodzenie."),
        Hw("nv_v80", "gpu", "Nerovia V80 (80 GB)", 12500.0, 400.0, "pro", 80, 312.0, 2.0, stockCap = 8,
            note = "Akcelerator centrum danych, 80 GB HBM."),
        Hw("nv_h90", "gpu", "Nerovia H90 SXM (94 GB)", 28000.0, 700.0, "pro", 94, 990.0, 3.35, fp8 = true, sxm = true, stockCap = 8,
            note = "Akcelerator AI w module SXM – tylko w serwerze HGX z NVLink."),
        Hw("nv_b100", "gpu", "Nerovia B100 SXM (180 GB)", 52000.0, 1000.0, "pro", 180, 2250.0, 8.0, fp8 = true, sxm = true, stockCap = 4,
            note = "Najnowsza generacja: ponad dwa razy więcej mocy i pamięci niż H90. Moduł SXM."),
        Hw("ws4", "server", "Stacja robocza AI (4× PCIe)", 1800.0, 0.0, "pro", stockCap = 20, slots = 4, baseWatts = 120.0, fabric = "pcie",
            note = "Wieża na biurko: 4 karty PCIe (do gier albo profesjonalne). Dobra na start."),
        Hw("srv4u8", "server", "Serwer 4U 8× PCIe", 6500.0, 0.0, "pro", stockCap = 10, slots = 8, baseWatts = 250.0, fabric = "pcie",
            note = "Serwer do szafy: 8 kart PCIe połączonych przez magistralę PCIe 4.0."),
        Hw("hgx8", "server", "Serwer HGX 8× SXM z NVLink", 24000.0, 0.0, "pro", stockCap = 5, slots = 8, baseWatts = 500.0,
            fabric = "nvlink", sxmHost = true,
            note = "Płyta HGX: 8 modułów SXM (H90/B100) spiętych NVLink – trening skaluje się prawie liniowo."),
    )
    val hw = hardware.associateBy { it.id }

    class Part(val id: String, val slot: String, val name: String, val price: Double, val watts: Double,
               val feed: Int = 0, val ramGb: Int = 0, val scale: Double = 0.0, val diskTb: Int = 0) {
        fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("price", price).put("watts", watts).also {
            when (slot) {
                "cpu" -> it.put("feed", feed); "ram" -> it.put("ram_gb", ramGb)
                "net" -> it.put("scale", scale); else -> it.put("disk_tb", diskTb)
            }
        }
    }

    val parts = listOf(
        Part("c16", "cpu", "1× 16 rdzeni", 600.0, 120.0, feed = 4), Part("c64", "cpu", "1× 64 rdzenie", 2400.0, 280.0, feed = 8),
        Part("c2x96", "cpu", "2× 96 rdzeni", 8500.0, 700.0, feed = 16),
        Part("r128", "ram", "128 GB RAM", 450.0, 40.0, ramGb = 128), Part("r512", "ram", "512 GB RAM", 1700.0, 100.0, ramGb = 512),
        Part("r2t", "ram", "2 TB RAM", 7000.0, 300.0, ramGb = 2048),
        Part("e25", "net", "Ethernet 25 Gb/s", 300.0, 15.0, scale = 0.55), Part("e100", "net", "Ethernet 100 Gb/s", 1400.0, 25.0, scale = 0.8),
        Part("ib400", "net", "InfiniBand 400 Gb/s", 6500.0, 60.0, scale = 0.95),
        Part("d4", "disk", "NVMe 4 TB", 350.0, 10.0, diskTb = 4), Part("d30", "disk", "NVMe 30 TB", 2400.0, 30.0, diskTb = 30),
        Part("d120", "disk", "NVMe 120 TB", 9000.0, 80.0, diskTb = 120),
    )
    val part = parts.associateBy { it.id }
    val slots = listOf("cpu", "ram", "net", "disk")
    val defaultCfg = mapOf(
        "ws4" to mapOf("cpu" to "c16", "ram" to "r128", "net" to "e25", "disk" to "d4"),
        "srv4u8" to mapOf("cpu" to "c64", "ram" to "r512", "net" to "e100", "disk" to "d30"),
        "hgx8" to mapOf("cpu" to "c2x96", "ram" to "r2t", "net" to "ib400", "disk" to "d30"),
    )

    fun fits(card: Hw, host: Hw) = card.sxm == host.sxmHost
    fun fitError(card: Hw, host: Hw) =
        if (card.sxm) "${card.name} to moduł SXM – zamontujesz go tylko w serwerze HGX" else "${host.name} przyjmuje tylko moduły SXM (H90, B100)"
}

/** Pieniądze gry offline – implementuje OfflineMarket (bilans pieniądza w gospodarce się zgadza). */
interface AiBank {
    fun cash(): Double
    /** Płatność gracza: `households` (dane, licencje, badacze, prąd) albo `economy` (sprzęt). */
    fun pay(amount: BigDecimal, to: String)
    fun householdsCash(): BigDecimal
    /** Przelew z kasy gospodarstw do gracza (klienci API). */
    fun fromHouseholds(amount: BigDecimal)
    /** Odkup sprzętu przez rynek (z puli gospodarki); false, gdy nie ma kupców. */
    fun sellToMarket(amount: BigDecimal): Boolean
}

class AiLab {
    companion object {
        const val E = 1.69; const val A = 406.4; const val B = 410.7; const val ALPHA = 0.34; const val BETA = 0.28
        const val TRAIN_BPP = 16.0; const val OFFLOAD_GPU_BPP = 4.0; const val OFFLOAD_RAM_BPP = 12.0; const val OFFLOAD_SPEED = 0.55
        const val LORA_BPP = 2.2; const val SERVE_BPP = 2.0; const val QUANT_BPP = 0.6
        const val VRAM_USABLE = 0.8; const val RAM_USABLE = 0.85; const val DISK_BYTES_PER_TOKEN = 6.0
        val MFU = mapOf("consumer" to 0.30, "pro" to 0.42)
        val FABRIC_PENALTY = mapOf("pcie" to 0.12, "nvlink" to 0.03)
        const val SERVE_BATCH = 32; const val IDLE_LOAD = 0.15; const val MAX_MODELS = 10; const val MAX_DEPLOYED = 3
        const val MIN_PARAMS = 1e7; const val MAX_PARAMS = 1e12
        const val MARKET_TOKENS_PER_HOUR = 1.2e8; const val OUTSIDE_UTILITY = 5.5
        const val QUALITY_WEIGHT = 0.08; const val PRICE_WEIGHT = 1.2; const val NEST_MU = 0.15
        const val ASSIST_TOKENS_PER_EMPLOYEE = 1.5e5; const val ASSIST_MAX_DISCOUNT = 0.2
        const val RLHF_CHAT_BONUS = 5.0
        val ROLES = listOf("train", "serve", "off")
        val FT_CAP = mapOf("full" to 15.0, "lora" to 12.0)
        const val IMPORT_PREMIUM = 1.35

        class Dc(val id: String, val name: String, val servers: Int, val maxKw: Double, val power: Double, val pue: Double,
                 val rentDay: Double, val price: Double, val description: String)
        val DC = listOf(
            Dc("office", "Szafa serwerowa w biurze", 2, 4.0, 0.22, 1.7, 0.0, 0.0, "Gniazdka biurowe i klimatyzator. Na start i do testów."),
            Dc("colo", "Kolokacja w centrum danych", 8, 45.0, 0.15, 1.4, 90.0, 8000.0,
                "Wynajęta klatka z zasilaniem awaryjnym i chłodzeniem. Opłata za podłączenie i czynsz."),
            Dc("hall", "Własna hala z chłodzeniem cieczą", 48, 600.0, 0.075, 1.12, 450.0, 150000.0,
                "Przyłącze średniego napięcia, chłodzenie cieczą, tani prąd przemysłowy."),
        ).associateBy { it.id }

        class Dataset(val id: String, val name: String, val usdPerB: Double, val quality: Double, val maxB: Double, val note: String)
        val DATASETS = listOf(
            Dataset("web", "Korpus z internetu (filtrowany)", 25.0, 1.0, 15000.0, "Dużo i tanio, sporo szumu."),
            Dataset("code", "Kod i matematyka", 90.0, 1.25, 3000.0, "Uczy rozumowania – każdy token wart więcej."),
            Dataset("licensed", "Licencjonowane książki i prasa", 320.0, 1.45, 800.0, "Najlepsza jakość, drogo i mało."),
        )
        val DATA = DATASETS.associateBy { it.id }

        class Segment(val id: String, val name: String, val demand: Double)
        val SEGMENTS = listOf(Segment("chat", "Czat i asystenci", 0.5), Segment("code", "Programowanie", 0.3),
            Segment("business", "Biznes, finanse i prawo", 0.2))
        val SEG_IDS = SEGMENTS.map { it.id }

        class FtData(val name: String, val usdPerB: Double, val maxB: Double)
        val FT_DATA = linkedMapOf(
            "chat" to FtData("Rozmowy i instrukcje pisane przez ludzi", 500.0, 20.0),
            "code" to FtData("Zadania programistyczne z testami", 250.0, 50.0),
            "business" to FtData("Dokumenty finansowe i prawne (licencja)", 900.0, 10.0),
        )

        class Open(val id: String, val name: String, val params: Double, val tokens: Double, val license: Double)
        val OPEN_MODELS = listOf(Open("open1b", "Otwarty model 1B", 1e9, 1e11, 0.0), Open("open3b", "Otwarty model 3B", 3e9, 3e11, 4000.0),
            Open("open8b", "Otwarty model 8B", 8e9, 1e12, 18000.0))

        class Research(val id: String, val name: String, val flops: Double, val usd: Double, val requires: String, val effect: String)
        val RESEARCH = listOf(
            Research("data_filter", "Filtrowanie danych", 3e19, 12000.0, "", "Dane do pretreningu warte o 15% więcej."),
            Research("quant", "Kwantyzacja do serwowania (int4)", 2e19, 9000.0, "", "Serwowany model zajmuje ok. 3× mniej pamięci kart; wynik −0,5."),
            Research("fp8", "Trening w FP8", 8e19, 25000.0, "", "Trening 1,6× szybszy na kartach z FP8 (NX 4080/4090, L20, H90, B100)."),
            Research("spec", "Dekodowanie spekulatywne", 5e19, 18000.0, "quant", "Serwowanie 1,7× szybsze."),
            Research("rlhf", "Uczenie ze wzmocnieniem z ocen ludzi (RLHF)", 1.5e20, 40000.0, "", "Dostrajanie czatu sięga 5 punktów wyżej."),
            Research("moe", "Mieszanka ekspertów (MoE)", 6e20, 90000.0, "data_filter", "Pretrening zużywa 35% mniej obliczeń przy tej samej jakości."),
        )
        val RES = RESEARCH.associateBy { it.id }

        class Npc(val name: String, val score: Double, val price: Double, val growth: Double, val skills: Map<String, Double>)
        val NPC_LABS = listOf(
            Npc("Otwarte modele społeczności", 74.0, 0.3, 0.08, mapOf("chat" to 3.0, "code" to 3.0, "business" to 0.0)),
            Npc("Średnie laboratorium", 82.0, 1.5, 0.12, mapOf("chat" to 6.0, "code" to 5.0, "business" to 3.0)),
            Npc("Czołowe laboratorium", 88.0, 8.0, 0.15, mapOf("chat" to 9.0, "code" to 8.0, "business" to 6.0)),
        )

        /** round() z Pythona (połówki do parzystej na dokładnej wartości binarnej). */
        fun r(x: Double, n: Int): Double = if (!x.isFinite()) x else BigDecimal(x).setScale(n, RoundingMode.HALF_EVEN).toDouble()

        fun loss(params: Double, tokensEff: Double) = E + A / params.pow(ALPHA) + B / tokensEff.pow(BETA)
        fun score(l: Double) = r(max(0.0, min(100.0, 100.0 * (3.5 - l) / (3.5 - 1.85))), 1)
        fun ftScale(params: Double) = 4e8 * (params / 1e9).pow(0.5)
        fun ftGain(skill: Double, cap: Double, tokens: Double, params: Double) =
            r(skill + max(0.0, cap - skill) * (1.0 - exp(-tokens / ftScale(params))), 2)
        fun quality(m: JSONObject, seg: String, quant: Boolean) =
            m.optDouble("score", 0.0) + (m.optJSONObject("skills")?.optDouble(seg, 0.0) ?: 0.0) - (if (quant) 0.5 else 0.0)

        fun utility(q: Double, price: Double) = QUALITY_WEIGHT * q - PRICE_WEIGHT * ln(max(0.01, price))

        /** Udziały w rynku z zagnieżdżonego logitu (jak _shares w Pythonie). */
        fun shares(qualities: List<Double>, prices: List<Double>, groups: List<String>? = null): List<Double> {
            val us = qualities.indices.map { utility(qualities[it], prices[it]) }
            if (us.isEmpty()) return emptyList()
            val g = groups ?: us.indices.map { it.toString() }
            val members = LinkedHashMap<String, MutableList<Int>>()
            g.forEachIndexed { i, k -> members.getOrPut(k) { mutableListOf() }.add(i) }
            val nestV = LinkedHashMap<String, Double>()
            for ((k, idx) in members) {
                val m = idx.maxOf { us[it] }
                nestV[k] = m + NEST_MU * ln(idx.sumOf { exp((us[it] - m) / NEST_MU) })
            }
            val top = max(nestV.values.maxOrNull() ?: OUTSIDE_UTILITY, OUTSIDE_UTILITY)
            val denom = nestV.values.sumOf { exp(it - top) } + exp(OUTSIDE_UTILITY - top)
            val out = MutableList(us.size) { 0.0 }
            for ((k, idx) in members) {
                val pNest = exp(nestV.getValue(k) - top) / denom
                val m = idx.maxOf { us[it] }
                val w = idx.map { exp((us[it] - m) / NEST_MU) }
                val sw = w.sum()
                idx.forEachIndexed { j, i -> out[i] = pNest * w[j] / sw }
            }
            return out
        }

        fun fmt0(x: Double) = String.format(java.util.Locale.US, "%.0f", x)
        fun fmt1(x: Double) = String.format(java.util.Locale.US, "%.1f", x)
        fun g(x: Double): String = if (x == Math.floor(x) && kotlin.math.abs(x) < 1e15) x.toLong().toString() else x.toString()
    }

    var lab: JSONObject = new()
    /** Sprzęt serwerowni: {seq, devices: [{id, model, rig, cfg, role, condition, broken}]}. */
    var farm: JSONObject = JSONObject().put("seq", 0).put("devices", JSONArray())

    fun toJson(): JSONObject = JSONObject().put("lab", lab).put("farm", farm)
    fun load(o: JSONObject?) {
        if (o == null) return
        lab = fix(o.optJSONObject("lab") ?: new())
        farm = o.optJSONObject("farm") ?: farm
        if (farm.optJSONArray("devices") == null) farm.put("devices", JSONArray())
    }

    private fun new(): JSONObject = JSONObject().put("seq", 0).put("job", JSONObject.NULL).put("models", JSONArray())
        .put("revenue_total", 0.0).put("revenue_carry", "0").put("last_hour", JSONObject.NULL).put("events", JSONArray())
        .put("dc", JSONObject().put("location", "office").put("owned", JSONArray().put("office")).put("no_power", false)
            .put("it_kw", 0.0).put("bill_hour", 0.0).put("power_cost_total", 0.0))
        .put("research", JSONArray()).put("assist", JSONObject().put("model", 0).put("discount", 0.0).put("coverage", 0.0).put("employees", 0))

    private fun fix(l: JSONObject): JSONObject {
        val base = new()
        base.keys().forEach { k -> if (!l.has(k)) l.put(k, base.get(k)) }
        val dc = l.optJSONObject("dc") ?: base.getJSONObject("dc").also { l.put("dc", it) }
        base.getJSONObject("dc").let { b -> b.keys().forEach { k -> if (!dc.has(k)) dc.put(k, b.get(k)) } }
        if (dc.optString("location") !in DC) dc.put("location", "office")
        models().forEach { m ->
            if (!m.has("skills")) m.put("skills", JSONObject().also { s -> SEG_IDS.forEach { s.put(it, 0.0) } })
            if (!m.has("origin")) m.put("origin", "pretrain")
        }
        return l
    }

    // ------------------------------------------------------------------ pomocnicze

    private fun models(): List<JSONObject> = lab.getJSONArray("models").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun research(): List<String> = lab.getJSONArray("research").let { a -> (0 until a.length()).map { a.getString(it) } }
    private fun devices(): List<JSONObject> = farm.getJSONArray("devices").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun job(): JSONObject? = lab.optJSONObject("job")
    private fun dc() = lab.getJSONObject("dc")
    private fun assist() = lab.getJSONObject("assist")
    private fun loc() = DC.getValue(dc().getString("location"))
    private fun hwOf(d: JSONObject) = AiCatalog.hw.getValue(d.getString("model"))

    private fun event(label: String, text: String, tone: String = "info") {
        val ev = lab.getJSONArray("events")
        val list = mutableListOf(JSONObject().put("t", label).put("text", text).put("tone", tone))
        for (i in 0 until min(ev.length(), 19)) list.add(ev.getJSONObject(i))
        lab.put("events", JSONArray(list))
    }

    private fun removeFrom(arrKey: JSONObject, key: String, item: JSONObject) {
        val a = arrKey.getJSONArray(key)
        for (i in 0 until a.length()) if (a.opt(i) === item) { a.remove(i); return }
    }

    fun servers(): List<JSONObject> = devices().filter { hwOf(it).kind == "server" }.sortedBy { it.getInt("id") }
    fun gpusOn(serverId: Int) = devices().filter { it.optInt("rig") == serverId && hwOf(it).kind == "gpu" }
    fun cards(serverId: Int) = gpusOn(serverId).filter { !it.optBoolean("broken") }

    private fun part(d: JSONObject, slot: String): AiCatalog.Part {
        val def = AiCatalog.defaultCfg.getValue(d.getString("model"))
        val cfg = d.optJSONObject("cfg")
        return AiCatalog.part[cfg?.optString(slot)] ?: AiCatalog.part.getValue(def.getValue(slot))
    }

    private fun serverPower(d: JSONObject, load: Double): Double =
        hwOf(d).baseWatts + AiCatalog.slots.sumOf { part(d, it).watts } + cards(d.getInt("id")).sumOf { hwOf(it).watts } * load

    private fun nameplateW(d: JSONObject) = serverPower(d, 1.0)

    private fun condMult(c: Double) = if (c >= 60.0) 1.0 else 0.7 + 0.5 * c / 100.0

    /** Moc, pamięć i dyski grupy serwerów (jak pool w Pythonie). Pusty, gdy żaden serwer nie ma kart. */
    fun pool(servers: List<JSONObject>, fp8: Boolean, serving: Boolean = false): JSONObject {
        class Node(val cards: Int, val flops: Double, val peak: Double, val vram: Int, val bw: Double, val ram: Int, val disk: Int,
                   val net: AiCatalog.Part, val fabric: String, val cpuLimited: Boolean)
        val nodes = mutableListOf<Node>()
        for (d in servers) {
            val cs = cards(d.getInt("id"))
            if (cs.isEmpty()) continue
            val hw = hwOf(d)
            var flops = 0.0
            for (c in cs) {
                val ch = hwOf(c)
                val boost = if (fp8 && ch.fp8) 1.6 else 1.0
                flops += ch.tflops * MFU.getValue(ch.segment) * condMult(c.optDouble("condition", 100.0)) * boost
            }
            val n = cs.size
            val feed = part(d, "cpu").feed
            val util = min(1.0, feed.toDouble() / n).pow(0.5)
            val scale = 1.0 / (1.0 + FABRIC_PENALTY.getValue(hw.fabric) * (n - 1))
            nodes.add(Node(n, flops * util * scale, cs.sumOf { hwOf(it).tflops }, cs.sumOf { hwOf(it).vram },
                cs.sumOf { hwOf(it).bw * condMult(it.optDouble("condition", 100.0)) }, part(d, "ram").ramGb, part(d, "disk").diskTb,
                part(d, "net"), hw.fabric, n > feed))
        }
        if (nodes.isEmpty()) return JSONObject()
        nodes.sortBy { -it.flops }
        val raw = nodes.sumOf { it.flops }
        val eff = if (serving || nodes.size == 1) raw else {
            val top = nodes[0]
            top.flops + nodes.drop(1).sumOf { it.flops * min(it.net.scale, top.net.scale) }
        }
        val multi = if (raw > 0) eff / raw else 1.0
        val vram = nodes.sumOf { it.vram }
        val ram = nodes.sumOf { it.ram }
        return JSONObject().put("servers", nodes.size).put("cards", nodes.sumOf { it.cards })
            .put("tflops_peak", r(nodes.sumOf { it.peak }, 1)).put("tflops_eff", r(eff, 2)).put("vram_gb", vram).put("ram_gb", ram)
            .put("disk_tb", nodes.sumOf { it.disk }).put("bw_tbs", r(nodes.sumOf { it.bw }, 2)).put("net_scale", r(multi, 3))
            .put("cpu_limited", nodes.any { it.cpuLimited })
            .put("fabric", if (nodes.all { it.fabric == "nvlink" }) "nvlink" else "pcie")
            .put("max_params", vram * 1e9 * VRAM_USABLE / TRAIN_BPP)
            .put("max_params_offload", min(vram * 1e9 * VRAM_USABLE / OFFLOAD_GPU_BPP, ram * 1e9 * RAM_USABLE / OFFLOAD_RAM_BPP))
            .put("max_params_lora", vram * 1e9 * VRAM_USABLE / LORA_BPP)
    }

    fun trainMemoryOk(cl: JSONObject, params: Double, method: String, offload: Boolean): Pair<Boolean, String> {
        if (cl.length() == 0) return false to "Brak serwerów z kartami w roli „trening”"
        val vram = cl.getInt("vram_gb")
        if (method == "lora") {
            val need = params * LORA_BPP / VRAM_USABLE / 1e9
            return (params <= cl.getDouble("max_params_lora")) to
                "LoRA potrzebuje ok. ${fmt0(need)} GB pamięci kart, serwery treningowe mają $vram GB"
        }
        if (offload) {
            val gpu = params * OFFLOAD_GPU_BPP / VRAM_USABLE / 1e9
            val ram = params * OFFLOAD_RAM_BPP / RAM_USABLE / 1e9
            return (params <= cl.getDouble("max_params_offload")) to
                ("Z offloadem potrzeba ok. ${fmt0(gpu)} GB pamięci kart i ${fmt0(ram)} GB RAM, " +
                    "serwery mają $vram GB i ${cl.getInt("ram_gb")} GB")
        }
        val need = params * TRAIN_BPP / VRAM_USABLE / 1e9
        return (params <= cl.getDouble("max_params")) to
            ("Model potrzebuje ok. ${fmt0(need)} GB pamięci kart, serwery treningowe mają $vram GB – " +
                "zmniejsz model, dołóż karty albo włącz offload do RAM")
    }

    fun serveCapacity(cl: JSONObject, params: Double, research: List<String>): Pair<Double, String> {
        if (cl.length() == 0) return 0.0 to "Brak serwerów z kartami w roli „serwowanie”"
        val bpp = if ("quant" in research) QUANT_BPP else SERVE_BPP
        val vram = cl.getInt("vram_gb")
        if (params * bpp > vram * 1e9 * VRAM_USABLE)
            return 0.0 to "Model nie mieści się w pamięci kart do serwowania (${fmt0(params * bpp / VRAM_USABLE / 1e9)} GB > $vram GB)"
        val compute = cl.getDouble("tflops_eff") * 1e12 / (2.0 * params)
        val memory = cl.getDouble("bw_tbs") * 1e12 * SERVE_BATCH / (bpp * params)
        val spec = if ("spec" in research) 1.7 else 1.0
        return min(compute, memory) * spec * 3600.0 to ""
    }

    fun servable(cl: JSONObject): Map<Int, Pair<Double, String>> {
        val ms = models()
        val assistId = assist().optInt("model")
        val order = ms.filter { it.getInt("id") == assistId }.toMutableList()
        order += ms.filter { it.optBoolean("deployed") && it !in order }.sortedBy { it.getInt("id") }
        val res = research()
        val bpp = if ("quant" in res) QUANT_BPP else SERVE_BPP
        var free = cl.optInt("vram_gb", 0) * 1e9 * VRAM_USABLE
        val out = LinkedHashMap<Int, Pair<Double, String>>()
        for (m in order) {
            var (cap, why) = serveCapacity(cl, m.getDouble("params"), res)
            if (cap > 0 && m.getDouble("params") * bpp > free) {
                cap = 0.0; why = "Za mało pamięci kart na wszystkie serwowane modele naraz – wycofaj któryś albo dołóż karty"
            }
            if (cap > 0) free -= m.getDouble("params") * bpp
            out[m.getInt("id")] = cap to why
        }
        return out
    }

    private fun npcOffers(nowMin: Double): MutableList<JSONObject> = NPC_LABS.map { n ->
        JSONObject().put("name", n.name).put("owner", "").put("npc", true).put("price", n.price)
            .put("score", r(min(97.0, n.score + n.growth * nowMin / 1440.0), 1))
            .put("skills", JSONObject(n.skills))
    }.toMutableList()

    private fun skill(o: JSONObject, seg: String) = o.optJSONObject("skills")?.optDouble(seg, 0.0) ?: 0.0

    // ------------------------------------------------------------------ krok symulacji

    /** Godzina(y) serwerowni: prąd, trening, serwowanie, rynek, asystent. [employees] – pracownicy firm gracza. */
    fun step(bank: AiBank, hours: Double, nowMin: Double, label: String, employees: Int = 0) {
        if (hours <= 0.0) return
        val loc = loc()
        val res = research()
        // 1) Zasilanie
        val statuses = JSONObject()
        val powered = mutableListOf<JSONObject>()
        var budget = loc.maxKw * 1000.0
        for (d in servers()) {
            val role = d.optString("role", "train")
            if (role == "off") { statuses.put(d.getInt("id").toString(), "Wyłączony"); continue }
            val w = nameplateW(d)
            if (w > budget) { statuses.put(d.getInt("id").toString(), "Za mało mocy w serwerowni"); continue }
            budget -= w
            powered.add(d)
        }
        val worst = powered.sumOf { nameplateW(it) } / 1000.0 * loc.pue * loc.power * hours + loc.rentDay * hours / 24.0
        val was = dc().optBoolean("no_power")
        val noPower = powered.isNotEmpty() && bank.cash() < worst
        dc().put("no_power", noPower)
        if (noPower) {
            if (!was) event(label, "Brak środków na prąd – serwery wyłączone.", "bad")
            powered.forEach { statuses.put(it.getInt("id").toString(), "Brak środków na prąd") }
            powered.clear()
        }
        val train = powered.filter { it.optString("role", "train") == "train" }
        val serve = powered.filter { it.optString("role") == "serve" }
        val trainPool = pool(train, "fp8" in res)
        val servePool = pool(serve, false, serving = true)
        var trainLoad = IDLE_LOAD
        // 2) Zadanie na serwerach treningowych
        job()?.let { job ->
            if (trainPool.length() == 0 || trainPool.optDouble("tflops_eff", 0.0) <= 0) {
                job.put("stalled", "Serwery treningowe nie liczą: brak kart, prądu albo żaden serwer nie ma roli „trening”.")
                return@let
            }
            var (ok, why) = if (job.getString("kind") == "research") true to "" else
                trainMemoryOk(trainPool, job.getDouble("params"), job.optString("method", "full"), job.optBoolean("offload"))
            if (ok && job.getString("kind") == "pretrain" && job.getDouble("tokens") * DISK_BYTES_PER_TOKEN / 1e12 > trainPool.getInt("disk_tb")) {
                ok = false
                why = "Dane zajmą ok. ${fmt1(job.getDouble("tokens") * DISK_BYTES_PER_TOKEN / 1e12)} TB, " +
                    "a dyski serwerów treningowych mają ${trainPool.getInt("disk_tb")} TB"
            }
            if (!ok) { job.put("stalled", why); return@let }
            job.remove("stalled")
            val speed = trainPool.getDouble("tflops_eff") * 1e12 * 3600.0 * hours * (if (job.optBoolean("offload")) OFFLOAD_SPEED else 1.0)
            job.put("flops_done", min(job.getDouble("flops"), job.getDouble("flops_done") + speed))
            job.put("hours", job.optDouble("hours", 0.0) + hours)
            trainLoad = 1.0
            if (job.getDouble("flops_done") >= job.getDouble("flops")) {
                finish(job, label)
                lab.put("job", JSONObject.NULL)
            }
        }
        // 3) Rynek API i asystent
        val offers = npcOffers(nowMin)
        val npcN = offers.size
        val fit = servable(servePool)
        val quant = "quant" in res
        val mine = mutableListOf<Pair<JSONObject, Double>>()
        for (m in models()) {
            if (!m.optBoolean("deployed")) { m.remove("serving_note"); continue }
            val (cap, why) = fit.getValue(m.getInt("id"))
            m.put("serving_note", why)
            if (cap <= 0) continue
            offers.add(JSONObject().put("name", m.getString("name")).put("npc", false).put("price", m.getDouble("price")).put("group", "p0")
                .put("score", m.getDouble("score") - (if (quant) 0.5 else 0.0)).put("skills", m.getJSONObject("skills")))
            mine.add(m to cap)
        }
        val demand = HashMap<Int, Double>()
        val sharesBy = HashMap<Int, JSONObject>()
        for (seg in SEGMENTS) {
            val q = offers.map { it.getDouble("score") + skill(it, seg.id) }
            val sh = shares(q, offers.map { it.getDouble("price") }, offers.mapIndexed { i, o -> o.optString("group", "n$i") })
            mine.forEachIndexed { i, (m, _) ->
                val id = m.getInt("id")
                demand[id] = (demand[id] ?: 0.0) + MARKET_TOKENS_PER_HOUR * seg.demand * sh[npcN + i] * hours
                sharesBy.getOrPut(id) { JSONObject() }.put(seg.id, r(sh[npcN + i], 4))
            }
        }
        val a = assist()
        val am = models().firstOrNull { it.getInt("id") == a.optInt("model") }
        val need = employees * ASSIST_TOKENS_PER_EMPLOYEE * hours
        val aCap = if (am != null) fit[am.getInt("id")]?.first ?: 0.0 else 0.0
        val aFrac = if (aCap > 0 && need > 0) need / (aCap * hours) else 0.0
        val coverage = if (aFrac > 0) min(1.0, 1.0 / aFrac) else 0.0
        val apiFrac = mine.sumOf { (m, cap) -> (demand[m.getInt("id")] ?: 0.0) / (cap * hours) }
        val left = max(0.0, 1.0 - min(1.0, aFrac))
        val scale = if (apiFrac > 0) min(1.0, left / apiFrac) else 1.0
        val frac = min(1.0, aFrac) + apiFrac * scale
        if (am != null && need > 0 && aCap > 0) {
            val qbiz = quality(am, "business", quant)
            a.put("discount", r(ASSIST_MAX_DISCOUNT * coverage * max(0.0, min(1.0, (qbiz - 70.0) / 25.0)), 4))
                .put("coverage", r(coverage, 3)).put("employees", employees)
        } else a.put("discount", 0.0).put("coverage", 0.0).put("employees", employees)
        val served = mine.associate { (m, _) -> m.getInt("id") to (demand[m.getInt("id")] ?: 0.0) * scale }
        val serveLoad = if (frac > 0) IDLE_LOAD + (1.0 - IDLE_LOAD) * min(1.0, frac) else IDLE_LOAD
        // 4) Płatności klientów z kasy gospodarstw
        var lastHour: JSONObject? = null
        if (mine.isNotEmpty()) {
            val due = mine.associate { (m, _) -> m.getInt("id") to (served[m.getInt("id")] ?: 0.0) / 1e6 * m.getDouble("price") }
            var remaining = bank.householdsCash()
            val total = due.values.sum()
            val payScale = if (total > 0) min(1.0, remaining.toDouble() / total) else 0.0
            var tokSum = 0.0; var revSum = 0.0
            for ((m, _) in mine) {
                val id = m.getInt("id")
                val owed = BigDecimal(((due[id] ?: 0.0) * payScale).toString()).add(BigDecimal(lab.optString("revenue_carry", "0")))
                val pay = owed.setScale(2, RoundingMode.DOWN).min(remaining).max(BigDecimal.ZERO)
                lab.put("revenue_carry", owed.subtract(pay).max(BigDecimal.ZERO).toPlainString())
                if (pay.signum() > 0) { bank.fromHouseholds(pay); remaining = remaining.subtract(pay) }
                val tokens = (served[id] ?: 0.0) * payScale
                m.put("served_tokens", m.optDouble("served_tokens", 0.0) + tokens)
                m.put("revenue", r(m.optDouble("revenue", 0.0) + pay.toDouble(), 2))
                m.put("last_share", sharesBy[id] ?: JSONObject())
                lab.put("revenue_total", r(lab.optDouble("revenue_total", 0.0) + pay.toDouble(), 2))
                tokSum += tokens / max(hours, 1e-9); revSum += pay.toDouble() / max(hours, 1e-9)
            }
            lastHour = JSONObject().put("tokens", tokSum).put("revenue", revSum)
        }
        // 5) Rachunek za prąd
        lab.put("last_hour", lastHour ?: JSONObject.NULL)
        val itW = train.sumOf { serverPower(it, trainLoad) } + serve.sumOf { serverPower(it, serveLoad) }
        val bill = if (noPower) 0.0 else itW / 1000.0 * loc.pue * loc.power * hours + loc.rentDay * hours / 24.0
        val paid = BigDecimal(r(bill, 2).toString()).min(BigDecimal(bank.cash().toString())).max(BigDecimal.ZERO)
            .setScale(2, RoundingMode.DOWN)
        if (paid.signum() > 0) bank.pay(paid, "households")
        dc().put("it_kw", r(itW / 1000.0, 3)).put("bill_hour", r(bill / max(hours, 1e-9), 2))
            .put("power_cost_total", r(dc().optDouble("power_cost_total", 0.0) + paid.toDouble(), 2)).put("statuses", statuses)
    }

    private fun finish(job: JSONObject, label: String) {
        val kind = job.getString("kind")
        if (kind == "research") {
            if (job.getString("research") !in research()) lab.getJSONArray("research").put(job.getString("research"))
            event(label, "Badanie zakończone: ${RES.getValue(job.getString("research")).name}.", "good")
            return
        }
        lab.put("seq", lab.getInt("seq") + 1)
        val model: JSONObject
        if (kind == "pretrain") {
            val l = loss(job.getDouble("params"), job.getDouble("tokens_eff"))
            model = JSONObject().put("id", lab.getInt("seq")).put("name", job.getString("name")).put("params", job.getDouble("params"))
                .put("tokens", job.getDouble("tokens")).put("origin", "pretrain").put("dataset", job.getString("dataset"))
                .put("loss", r(l, 4)).put("score", score(l)).put("skills", JSONObject().also { s -> SEG_IDS.forEach { s.put(it, 0.0) } })
        } else {
            val base = job.getJSONObject("base")
            val skills = JSONObject(base.getJSONObject("skills").toString()).put(job.getString("domain"), job.getDouble("result_skill"))
            model = JSONObject().put("id", lab.getInt("seq")).put("name", job.getString("name")).put("params", base.getDouble("params"))
                .put("tokens", base.getDouble("tokens")).put("origin", "finetune")
                .put("dataset", "${base.getString("name")} + ${job.getString("domain")}").put("loss", base.getDouble("loss"))
                .put("score", base.getDouble("score")).put("skills", skills)
        }
        model.put("trained_hours", r(job.optDouble("hours", 0.0), 1)).put("created", label).put("deployed", false).put("price", 1.0)
            .put("served_tokens", 0.0).put("revenue", 0.0)
        addModel(model)
        event(label, "Trening zakończony: ${model.getString("name")} – wynik ${g(model.getDouble("score"))}/100.", "good")
    }

    private fun addModel(model: JSONObject) {
        val list = mutableListOf(model).also { it.addAll(models()) }
        while (list.size > MAX_MODELS) {
            val busy = assist().optInt("model")
            val old = list.reversed().firstOrNull { !it.optBoolean("deployed") && it.getInt("id") != busy } ?: list.last()
            list.remove(old)
        }
        lab.put("models", JSONArray(list))
    }

    // ------------------------------------------------------------------ widok

    private fun resale(d: JSONObject): Double {
        val cfg = d.optJSONObject("cfg")
        val parts = if (cfg != null) AiCatalog.slots.sumOf { AiCatalog.part[cfg.optString(it)]?.price ?: 0.0 } else 0.0
        val c = d.optDouble("condition", 100.0)
        return r((hwOf(d).price + parts) * 0.5 * (if (d.optBoolean("broken")) 0.2 else c / 100.0), 2)
    }

    private fun hwCard(c: JSONObject): JSONObject {
        val h = hwOf(c)
        return JSONObject().put("id", c.getInt("id")).put("model", h.id).put("name", h.name).put("vram", h.vram).put("tflops", h.tflops)
            .put("bw", h.bw).put("fp8", h.fp8).put("sxm", h.sxm).put("watts", h.watts).put("segment", h.segment)
            .put("condition", r(c.optDouble("condition", 100.0), 1)).put("broken", c.optBoolean("broken")).put("resale", resale(c))
    }

    private fun shopItem(h: AiCatalog.Hw) = JSONObject().put("id", h.id).put("kind", h.kind).put("name", h.name).put("price", h.price)
        .put("import_price", r(h.price * IMPORT_PREMIUM, 2)).put("stock", h.stockCap).put("stock_max", h.stockCap).put("note", h.note)
        .put("segment", h.segment).put("vram", h.vram).put("tflops", h.tflops).put("bw", h.bw).put("fp8", h.fp8).put("sxm", h.sxm)
        .put("watts", h.watts).put("slots", h.slots).put("fabric", h.fabric).put("sxm_host", h.sxmHost).put("base_watts", h.baseWatts)
        .put("default_cfg", JSONObject(AiCatalog.defaultCfg[h.id] ?: emptyMap<String, String>()))

    fun view(bank: AiBank, nowMin: Double, owner: String = "Ty"): JSONObject {
        val res = research()
        val quant = "quant" in res
        val loc = loc()
        val statuses = dc().optJSONObject("statuses") ?: JSONObject()
        val serversOut = JSONArray()
        val train = mutableListOf<JSONObject>(); val serve = mutableListOf<JSONObject>()
        for (d in servers()) {
            val hw = hwOf(d); val id = d.getInt("id"); val role = d.optString("role", "train")
            val one = pool(listOf(d), "fp8" in res)
            val status = statuses.optString(id.toString(), "").ifEmpty {
                when { role == "off" -> "Wyłączony"; cards(id).isEmpty() -> "Brak kart"; role == "train" -> "Trening"; else -> "Serwowanie" }
            }
            serversOut.put(JSONObject().put("id", id).put("model", hw.id).put("name", hw.name).put("slots", hw.slots).put("fabric", hw.fabric)
                .put("sxm_host", hw.sxmHost).put("role", role)
                .put("cfg", JSONObject().also { c -> AiCatalog.slots.forEach { c.put(it, part(d, it).id) } }).put("status", status)
                .put("cards", JSONArray(gpusOn(id).map { hwCard(it) })).put("nameplate_kw", r(nameplateW(d) / 1000.0, 2))
                .put("tflops_eff", one.optDouble("tflops_eff", 0.0)).put("vram_gb", one.optInt("vram_gb", 0))
                .put("cpu_limited", one.optBoolean("cpu_limited", false)).put("ram_gb", part(d, "ram").ramGb)
                .put("disk_tb", part(d, "disk").diskTb).put("resale", resale(d)))
            if (statuses.optString(id.toString(), "").isEmpty()) when (role) { "train" -> train.add(d); "serve" -> serve.add(d) }
        }
        val storage = devices().filter { hwOf(it).kind == "gpu" && it.optInt("rig") == 0 }.map { hwCard(it) }
        val tp = pool(train, "fp8" in res)
        val sp = pool(serve, false, serving = true)
        val jobOut = job()?.let { j ->
            val o = JSONObject(j.toString()); o.remove("base")
            val leftF = j.getDouble("flops") - j.getDouble("flops_done")
            val eff = tp.optDouble("tflops_eff", 0.0) * (if (j.optBoolean("offload")) OFFLOAD_SPEED else 1.0)
            o.put("progress", r(j.getDouble("flops_done") / j.getDouble("flops"), 4))
                .put("hours_left", if (eff > 0) r(leftF / (eff * 1e12 * 3600.0), 1) else JSONObject.NULL)
        }
        val fit = servable(sp)
        val modelsOut = JSONArray(models().map { m ->
            val (cap, why) = fit[m.getInt("id")] ?: serveCapacity(sp, m.getDouble("params"), res)
            JSONObject(m.toString()).put("capacity_tokens_hour", cap).put("serve_note", why)
                .put("assist", assist().optInt("model") == m.getInt("id"))
                .put("quality", JSONObject().also { q -> SEG_IDS.forEach { q.put(it, r(quality(m, it, quant), 1)) } })
        })
        val offers = npcOffers(nowMin)
        for (m in models()) if (m.optBoolean("deployed") && m.optString("serving_note", "").isEmpty())
            offers.add(JSONObject().put("name", m.getString("name")).put("owner", owner).put("npc", false).put("price", m.getDouble("price"))
                .put("mine", true).put("group", "p0").put("score", m.getDouble("score") - (if (quant) 0.5 else 0.0))
                .put("skills", m.getJSONObject("skills")))
        val market = JSONArray(SEGMENTS.map { seg ->
            val q = offers.map { it.getDouble("score") + skill(it, seg.id) }
            val sh = shares(q, offers.map { it.getDouble("price") }, offers.mapIndexed { i, o -> o.optString("group", "n$i") })
            val rows = offers.indices.map { i ->
                val o = offers[i]
                JSONObject().put("name", o.getString("name")).put("owner", o.optString("owner")).put("npc", o.getBoolean("npc"))
                    .put("mine", o.optBoolean("mine")).put("price", o.getDouble("price")).put("quality", r(q[i], 1)).put("share", r(sh[i], 4))
            }.sortedBy { -it.getDouble("share") }
            JSONObject().put("id", seg.id).put("name", seg.name).put("demand", seg.demand).put("offers", JSONArray(rows))
        })
        val dcOut = JSONObject(dc().toString()).put("name", loc.name).put("max_kw", loc.maxKw).put("pue", loc.pue)
            .put("power_price", loc.power).put("rent_day", loc.rentDay).put("servers_max", loc.servers).put("servers", serversOut.length())
        val owned = dc().getJSONArray("owned").let { a -> (0 until a.length()).map { a.getString(it) } }
        return JSONObject().put("dc", dcOut)
            .put("locations", JSONArray(DC.values.map { l ->
                JSONObject().put("id", l.id).put("name", l.name).put("servers", l.servers).put("max_kw", l.maxKw).put("power", l.power)
                    .put("pue", l.pue).put("rent_day", l.rentDay).put("price", l.price).put("description", l.description)
                    .put("owned", l.id in owned).put("current", l.id == loc.id)
            }))
            .put("servers", serversOut).put("storage_cards", JSONArray(storage)).put("cards_in_rigs", 0).put("in_transit", JSONArray())
            .put("shop", JSONObject().put("servers", JSONArray(AiCatalog.hardware.filter { it.kind == "server" }.map { shopItem(it) }))
                .put("cards", JSONArray(AiCatalog.hardware.filter { it.kind == "gpu" }.map { shopItem(it) }))
                .put("parts", JSONObject().also { p -> AiCatalog.slots.forEach { s -> p.put(s, JSONArray(AiCatalog.parts.filter { it.slot == s }.map { it.json() })) } })
                .put("next_delivery_hours", 0.0))
            .put("train_pool", tp).put("serve_pool", sp).put("job", jobOut ?: JSONObject.NULL).put("models", modelsOut)
            .put("open_models", JSONArray(OPEN_MODELS.map { o ->
                JSONObject().put("id", o.id).put("name", o.name).put("params", o.params).put("tokens", o.tokens).put("license", o.license)
                    .put("score", score(loss(o.params, o.tokens)))
            }))
            .put("datasets", JSONArray(DATASETS.map {
                JSONObject().put("id", it.id).put("name", it.name).put("usd_per_b", it.usdPerB).put("quality", it.quality).put("max_b", it.maxB).put("note", it.note)
            }))
            .put("ft_data", JSONArray(FT_DATA.map { (k, v) ->
                JSONObject().put("name", v.name).put("usd_per_b", v.usdPerB).put("max_b", v.maxB).put("id", k)
            }))
            .put("segments", JSONArray(SEGMENTS.map { JSONObject().put("id", it.id).put("name", it.name).put("demand", it.demand) }))
            .put("research", JSONArray(RESEARCH.map { rr ->
                JSONObject().put("id", rr.id).put("name", rr.name).put("flops", rr.flops).put("usd", rr.usd).put("requires", rr.requires)
                    .put("effect", rr.effect).put("done", rr.id in res).put("available", rr.requires.isEmpty() || rr.requires in res)
            }))
            .put("market", market).put("assist", assist()).put("revenue_total", lab.optDouble("revenue_total", 0.0))
            .put("last_hour", lab.opt("last_hour") ?: JSONObject.NULL).put("events", lab.getJSONArray("events")).put("cash", bank.cash())
            .put("limits", JSONObject().put("max_models", MAX_MODELS).put("max_deployed", MAX_DEPLOYED).put("roles", JSONArray(ROLES)))
    }

    // ------------------------------------------------------------------ akcje

    private fun num(body: JSONObject, key: String, lo: Double, hi: Double): Double {
        val raw = body.opt(key)
        val v = when (raw) { is Number -> raw.toDouble(); is String -> raw.toDoubleOrNull(); else -> null }
            ?: throw EngineError("Nieprawidłowa wartość: $key")
        if (!v.isFinite() || v < lo || v > hi) throw EngineError("$key: dozwolone od ${g(lo)} do ${g(hi)}")
        return v
    }
    private fun int(body: JSONObject, key: String) = num(body, key, 0.0, 2147483648.0).toInt()
    private fun name(body: JSONObject): String {
        val n = body.optString("name", "").trim()
        if (n.length !in 2..40) throw EngineError("Nazwa modelu: 2–40 znaków")
        return n
    }

    fun estimatePretrain(body: JSONObject, cl: JSONObject, res: List<String>): JSONObject {
        val params = num(body, "params_b", MIN_PARAMS / 1e9, MAX_PARAMS / 1e9) * 1e9
        val tokens = num(body, "tokens_b", 0.1, 20000.0) * 1e9
        val dataset = body.optString("dataset", "web")
        val ds = DATA[dataset] ?: throw EngineError("Nieznany zbiór danych")
        val offload = body.optBoolean("offload")
        val tokensEff = tokens * ds.quality * (if ("data_filter" in res) 1.15 else 1.0)
        val flops = 6.0 * params * tokens * (if ("moe" in res) 0.65 else 1.0)
        val l = loss(params, tokensEff)
        val (ok, why) = trainMemoryOk(cl, params, "full", offload)
        val eff = cl.optDouble("tflops_eff", 0.0) * (if (offload) OFFLOAD_SPEED else 1.0)
        val diskTb = tokens * DISK_BYTES_PER_TOKEN / 1e12
        val problems = mutableListOf<String>().also { if (!ok) it.add(why) }
        if (tokens / 1e9 > ds.maxB) problems.add("Ten zbiór ma najwyżej ${g(ds.maxB)} mld tokenów")
        if (cl.length() > 0 && diskTb > cl.getInt("disk_tb"))
            problems.add("Dane zajmą ok. ${fmt1(diskTb)} TB, a dyski serwerów treningowych mają ${cl.getInt("disk_tb")} TB")
        return JSONObject().put("kind", "pretrain").put("params", params).put("tokens", tokens).put("tokens_eff", tokensEff)
            .put("dataset", dataset).put("offload", offload).put("flops", flops).put("loss", r(l, 4)).put("score", score(l))
            .put("data_cost", r(tokens / 1e9 * ds.usdPerB, 2))
            .put("hours", if (eff > 0) r(flops / (eff * 1e12 * 3600.0), 2) else JSONObject.NULL).put("disk_tb", r(diskTb, 2))
            .put("tokens_per_param", r(tokens / params, 1)).put("problems", JSONArray(problems)).put("ok", problems.isEmpty())
    }

    fun estimateFinetune(body: JSONObject, cl: JSONObject): JSONObject {
        val baseId = int(body, "base")
        val base = models().firstOrNull { it.getInt("id") == baseId } ?: throw EngineError("Wybierz model bazowy z listy swoich modeli")
        val domain = body.optString("domain", "")
        val fd = FT_DATA[domain] ?: throw EngineError("Nieznana dziedzina dostrajania")
        val method = body.optString("method", "lora")
        if (method !in FT_CAP) throw EngineError("Metoda: lora albo full")
        val offload = body.optBoolean("offload") && method == "full"
        val tokens = num(body, "tokens_b", 0.01, fd.maxB) * 1e9
        val params = base.getDouble("params")
        val cap = FT_CAP.getValue(method) + (if (domain == "chat" && "rlhf" in research()) RLHF_CHAT_BONUS else 0.0)
        val skill = skill(base, domain)
        val newSkill = ftGain(skill, cap, tokens, params)
        val flops = (if (method == "lora") 4.0 else 6.0) * params * tokens
        val (ok, why) = trainMemoryOk(cl, params, method, offload)
        val eff = cl.optDouble("tflops_eff", 0.0) * (if (offload) OFFLOAD_SPEED else 1.0)
        return JSONObject().put("kind", "finetune").put("base_id", base.getInt("id")).put("base_name", base.getString("name"))
            .put("params", params).put("tokens", tokens).put("domain", domain).put("method", method).put("offload", offload)
            .put("flops", flops).put("skill_before", skill).put("skill_after", newSkill).put("cap", cap)
            .put("data_cost", r(tokens / 1e9 * fd.usdPerB, 2))
            .put("hours", if (eff > 0) r(flops / (eff * 1e12 * 3600.0), 2) else JSONObject.NULL)
            .put("problems", JSONArray(if (ok) emptyList() else listOf(why))).put("ok", ok)
    }

    private fun pools(): Pair<JSONObject, JSONObject> {
        val st = dc().optJSONObject("statuses") ?: JSONObject()
        val srv = servers().filter { st.optString(it.getInt("id").toString(), "").isEmpty() }
        return pool(srv.filter { it.optString("role", "train") == "train" }, "fp8" in research()) to
            pool(srv.filter { it.optString("role") == "serve" }, false, serving = true)
    }

    private fun pay(bank: AiBank, amount: Double, to: String, what: String) {
        val amt = BigDecimal(r(amount, 2).toString())
        if (amt.signum() <= 0) return
        if (BigDecimal(bank.cash().toString()) < amt) throw EngineError("$what kosztuje ${amt.toPlainString()} USD – za mało środków")
        bank.pay(amt, to)
    }

    private fun newDevice(model: String, extra: JSONObject? = null): JSONObject {
        farm.put("seq", farm.getInt("seq") + 1)
        val d = JSONObject().put("id", farm.getInt("seq")).put("model", model).put("rig", 0).put("condition", 100.0).put("broken", false)
        extra?.keys()?.forEach { d.put(it, extra.get(it)) }
        farm.getJSONArray("devices").put(d)
        return d
    }

    fun action(bank: AiBank, op: String, body: JSONObject, nowMin: Double, label: String): JSONObject {
        // Kopia stanu: błąd w połowie operacji niczego nie zmienia (jak transakcja na serwerze); pieniądze są
        // pobierane dopiero po wszystkich sprawdzeniach.
        val labBefore = JSONObject(lab.toString()); val farmBefore = JSONObject(farm.toString())
        try {
            return doAction(bank, op, body, nowMin, label)
        } catch (e: Exception) {
            lab = labBefore; farm = farmBefore
            throw e
        }
    }

    private fun doAction(bank: AiBank, op: String, body: JSONObject, nowMin: Double, label: String): JSONObject {
        val loc = loc()
        fun server(): JSONObject {
            val sid = int(body, "server")
            return devices().firstOrNull { it.getInt("id") == sid && hwOf(it).kind == "server" } ?: throw EngineError("Nie ma takiego serwera")
        }
        fun card(): JSONObject {
            val cid = int(body, "card")
            return devices().firstOrNull { it.getInt("id") == cid && hwOf(it).kind == "gpu" } ?: throw EngineError("Nie ma takiej karty")
        }
        fun model(): JSONObject {
            val mid = int(body, "model")
            return models().firstOrNull { it.getInt("id") == mid } ?: throw EngineError("Nie ma takiego modelu")
        }
        val nServers = devices().count { hwOf(it).kind == "server" }
        when (op) {
            "estimate" -> return estimatePretrain(body, pools().first, research())
            "estimate_ft" -> return estimateFinetune(body, pools().first)
            "location" -> {
                val target = DC[body.optString("location", "")] ?: throw EngineError("Nieznana serwerownia")
                if (nServers > target.servers) throw EngineError("${target.name} mieści ${target.servers} serwerów, a masz $nServers")
                val owned = dc().getJSONArray("owned")
                if ((0 until owned.length()).none { owned.getString(it) == target.id }) {
                    pay(bank, target.price, "households", target.name)
                    owned.put(target.id)
                }
                dc().put("location", target.id).put("statuses", JSONObject())
                event(label, "Przeprowadzka serwerowni: ${target.name}.")
            }
            "buy_server" -> {
                val hw = AiCatalog.hw[body.optString("model", "")]?.takeIf { it.kind == "server" } ?: throw EngineError("Nieznany serwer")
                if (nServers >= loc.servers) throw EngineError("${loc.name} mieści ${loc.servers} serwerów – przenieś serwerownię")
                val cfg = AiCatalog.defaultCfg.getValue(hw.id).toMutableMap()
                for (slot in AiCatalog.slots) if (body.optString(slot, "").isNotEmpty()) {
                    val p = AiCatalog.part[body.getString(slot)]
                    if (p == null || p.slot != slot) throw EngineError("Nieznana część: $slot")
                    cfg[slot] = p.id
                }
                val price = hw.price * (if (body.optBoolean("import")) IMPORT_PREMIUM else 1.0) + cfg.values.sumOf { AiCatalog.part.getValue(it).price }
                pay(bank, price, "economy", hw.name)
                newDevice(hw.id, JSONObject().put("cfg", JSONObject(cfg as Map<*, *>)).put("role", "train"))
                event(label, "Kupiono: ${hw.name}.")
            }
            "configure" -> {
                val d = server()
                val slot = body.optString("slot", "")
                val p = AiCatalog.part[body.optString("part", "")]
                if (slot !in AiCatalog.slots || p == null || p.slot != slot) throw EngineError("Nieznana część")
                val old = part(d, slot)
                if (old.id == p.id) throw EngineError("Ta część już jest w serwerze")
                val refund = BigDecimal(r(old.price * 0.4, 2).toString())
                val price = BigDecimal(r(p.price, 2).toString())
                // Najpierw wszystkie sprawdzenia, potem pieniądze (stan serwerowni wraca przy błędzie, przelewy nie).
                if (BigDecimal(bank.cash().toString()) < price) throw EngineError("${p.name} kosztuje ${price.toPlainString()} USD – za mało środków")
                if (refund.signum() > 0 && !bank.sellToMarket(refund))
                    throw EngineError("Hurtownia nie ma teraz pieniędzy na odkup starej części – spróbuj później")
                bank.pay(price, "economy")
                val cfg = d.optJSONObject("cfg") ?: JSONObject(AiCatalog.defaultCfg.getValue(d.getString("model")) as Map<*, *>)
                d.put("cfg", cfg.put(slot, p.id))
                event(label, "Serwer #${d.getInt("id")}: ${old.name} → ${p.name}.")
            }
            "role" -> {
                val d = server()
                val role = body.optString("role", "")
                if (role !in ROLES) throw EngineError("Rola: train, serve albo off")
                d.put("role", role); dc().put("statuses", JSONObject())
            }
            "sell_server" -> {
                val d = server()
                val value = BigDecimal(resale(d).toString())
                if (!bank.sellToMarket(value)) throw EngineError("Rynek wtórny nie ma teraz kupców")
                gpusOn(d.getInt("id")).forEach { it.put("rig", 0) }
                removeFrom(farm, "devices", d)
                dc().put("statuses", JSONObject())
                event(label, "Sprzedano ${hwOf(d).name} (karty wróciły do magazynu).")
            }
            "buy_cards" -> {
                val hw = AiCatalog.hw[body.optString("model", "")]?.takeIf { it.kind == "gpu" } ?: throw EngineError("Nieznana karta")
                val qty = num(body, "qty", 1.0, 20.0).toInt()
                val target = if (body.optString("server", "").let { it.isNotEmpty() && it != "0" }) server() else null
                if (target != null) {
                    val sh = hwOf(target)
                    if (!AiCatalog.fits(hw, sh)) throw EngineError(AiCatalog.fitError(hw, sh))
                    val free = sh.slots - gpusOn(target.getInt("id")).size
                    if (qty > free) throw EngineError("Wolne gniazda w serwerze: ${max(0, free)}")
                }
                pay(bank, hw.price * (if (body.optBoolean("import")) IMPORT_PREMIUM else 1.0) * qty, "economy", "${hw.name} ×$qty")
                repeat(qty) { newDevice(hw.id, JSONObject().put("rig", target?.getInt("id") ?: 0)) }
                event(label, "Kupiono: ${hw.name}${if (qty > 1) " ×$qty" else ""}.")
            }
            "install" -> {
                val c = card(); val d = server()
                val hw = hwOf(c); val sh = hwOf(d)
                if (c.optInt("rig") == d.getInt("id")) throw EngineError("Karta już jest w tym serwerze")
                if (!AiCatalog.fits(hw, sh)) throw EngineError(AiCatalog.fitError(hw, sh))
                if (gpusOn(d.getInt("id")).size >= sh.slots) throw EngineError("Serwer jest pełny (wliczając karty w drodze)")
                c.put("rig", d.getInt("id"))
            }
            "uninstall" -> {
                val c = card()
                if (c.optInt("rig") == 0) throw EngineError("Ta karta nie jest w serwerze AI")
                c.put("rig", 0)
            }
            "train", "finetune", "research" -> {
                if (job() != null) throw EngineError("Serwery treningowe już pracują – poczekaj albo przerwij zadanie")
                val tp = pools().first
                val newJob: JSONObject
                if (op == "research") {
                    val rr = RES[body.optString("research", "")] ?: throw EngineError("Nieznane badanie")
                    if (rr.id in research()) throw EngineError("To badanie już zakończono")
                    if (rr.requires.isNotEmpty() && rr.requires !in research()) throw EngineError("Najpierw badanie: ${RES.getValue(rr.requires).name}")
                    if (tp.length() == 0) throw EngineError("Brak serwerów z kartami w roli „trening”")
                    pay(bank, rr.usd, "households", "Zespół badawczy")
                    newJob = JSONObject().put("kind", "research").put("research", rr.id).put("name", rr.name).put("flops", rr.flops)
                        .put("flops_done", 0.0).put("hours", 0.0).put("started", label).put("cost", rr.usd)
                } else {
                    val est = if (op == "train") estimatePretrain(body, tp, research()) else estimateFinetune(body, tp)
                    if (!est.getBoolean("ok")) throw EngineError(est.getJSONArray("problems").getString(0))
                    val nm = name(body)
                    pay(bank, est.getDouble("data_cost"), "households", "Zbiór danych")
                    newJob = JSONObject().put("kind", if (op == "train") "pretrain" else "finetune").put("name", nm)
                        .put("params", est.getDouble("params")).put("tokens", est.getDouble("tokens")).put("flops", est.getDouble("flops"))
                        .put("flops_done", 0.0).put("hours", 0.0).put("started", label).put("offload", est.getBoolean("offload"))
                        .put("cost", est.getDouble("data_cost"))
                    if (op == "train") newJob.put("dataset", est.getString("dataset")).put("tokens_eff", est.getDouble("tokens_eff")).put("method", "full")
                    else {
                        val base = models().first { it.getInt("id") == est.getInt("base_id") }
                        newJob.put("method", est.getString("method")).put("domain", est.getString("domain"))
                            .put("result_skill", est.getDouble("skill_after"))
                            .put("base", JSONObject().also { b -> listOf("name", "params", "tokens", "loss", "score", "skills").forEach { b.put(it, base.get(it)) } })
                    }
                }
                lab.put("job", newJob)
                event(label, "Start: ${newJob.getString("name")}.")
            }
            "cancel" -> {
                val j = job() ?: throw EngineError("Nic się nie liczy")
                event(label, "Przerwano: ${j.getString("name")} (koszty przepadły).", "bad")
                lab.put("job", JSONObject.NULL)
            }
            "license" -> {
                val o = OPEN_MODELS.firstOrNull { it.id == body.optString("open", "") } ?: throw EngineError("Nieznany model otwarty")
                if (models().size >= MAX_MODELS) throw EngineError("Masz już $MAX_MODELS modeli – usuń któryś")
                pay(bank, o.license, "households", "Licencja")
                val l = loss(o.params, o.tokens)
                lab.put("seq", lab.getInt("seq") + 1)
                addModel(JSONObject().put("id", lab.getInt("seq")).put("name", o.name).put("params", o.params).put("tokens", o.tokens)
                    .put("origin", "open").put("dataset", "licencja").put("loss", r(l, 4)).put("score", score(l))
                    .put("skills", JSONObject().also { s -> SEG_IDS.forEach { s.put(it, 0.0) } }).put("trained_hours", 0.0)
                    .put("created", label).put("deployed", false).put("price", 1.0).put("served_tokens", 0.0).put("revenue", 0.0))
                event(label, "Licencja: ${o.name}.", "good")
            }
            "deploy" -> {
                val m = model()
                val price = r(num(body, "price", 0.05, 100.0), 2)
                if (!m.optBoolean("deployed") && models().count { it.optBoolean("deployed") } >= MAX_DEPLOYED)
                    throw EngineError("Naraz udostępnisz najwyżej $MAX_DEPLOYED modele")
                m.put("deployed", true).put("price", price); m.remove("serving_note")
                event(label, "Udostępniono ${m.getString("name")} po ${g(price)} USD za 1 mln tokenów.", "good")
            }
            "undeploy" -> { val m = model(); m.put("deployed", false); m.remove("serving_note") }
            "assist" -> {
                val mid = if (body.optString("model", "").let { it.isNotEmpty() && it != "0" }) num(body, "model", 0.0, 2147483648.0).toInt() else 0
                if (mid != 0) model()
                assist().put("model", mid).put("discount", 0.0).put("coverage", 0.0)
            }
            "delete" -> {
                val m = model()
                if (assist().optInt("model") == m.getInt("id")) assist().put("model", 0).put("discount", 0.0).put("coverage", 0.0)
                removeFrom(lab, "models", m)
            }
            else -> throw EngineError("Nieznana operacja serwerowni")
        }
        return view(bank, nowMin)
    }
}
