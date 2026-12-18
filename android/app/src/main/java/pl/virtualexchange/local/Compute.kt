package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Serwery CPU w kopalni: farma obliczeń i hosting – port 1:1 backend/app/compute.py.
 * Stan to JSONObject (jak farm["compute"] na serwerze); pieniądze rozlicza OfflineMarket.
 */
object Compute {
    data class Kind(val id: String, val title: String, val mult: Long)

    val JOB_KINDS = listOf(
        Kind("render", "Render reklamy", 90), Kind("sim", "Symulacja crash-testu", 110),
        Kind("build", "Kompilacja gry", 80), Kind("data", "Analiza danych giełdowych", 100),
        Kind("weather", "Prognoza pogody", 120), Kind("science", "Obliczenia naukowe", 130),
    )
    val CLIENTS = listOf("Nerovia", "Coretex", "Formosa Foundry", "Lithova Systems", "Memora", "Studio Pixelforge",
        "Instytut Klimatu", "Bank Centralny Gry")
    const val BASE_RATE_MILLI = 60L
    const val OFFERS = 5
    const val REFRESH_HOURS = 6
    const val MAX_ACTIVE = 3
    const val PENALTY_PCT = 25L
    const val MIN_CORES = 32L
    const val PLAN_CORES = 4
    const val MARKET_PLAN_CENTS = 20
    const val DEFAULT_PLAN_CENTS = 20
    const val MAX_OCCUPANCY = 0.85
    const val MAX_PLAN_CENTS = 300

    class Lcg(seed: Long) {
        private var state = Math.floorMod(seed, 2147483648L)
        fun next(bound: Int): Int {
            state = (state * 1103515245L + 12345L) % 2147483648L
            return ((state shr 8) % bound).toInt()
        }
    }

    fun newState(): JSONObject = JSONObject().put("offers", JSONArray()).put("slot", -1).put("active", JSONArray())
        .put("done", 0).put("failed", 0).put("earned_cents", 0L).put("penalties_cents", 0L).put("last_hour_core_h", 0.0)
        .put("hosting", JSONObject().put("plan_cents", DEFAULT_PLAN_CENTS).put("occupied", 0.0).put("reputation", 70.0)
            .put("earned_cents", 0L).put("last_hour_cents", 0L).put("plans", 0))

    fun load(raw: JSONObject?): JSONObject {
        val st = newState()
        if (raw == null) return st
        raw.keys().forEach { k -> if (k != "hosting") st.put(k, raw.get(k)) }
        raw.optJSONObject("hosting")?.let { h -> h.keys().forEach { k -> st.getJSONObject("hosting").put(k, h.get(k)) } }
        return st
    }

    fun offersFor(seed: Long, slot: Long, capacity: Long): List<JSONObject> {
        val rng = Lcg(seed * 7919 + slot * 104729 + 17)
        val cap = max(MIN_CORES, capacity)
        return (0 until OFFERS).map { i ->
            val kind = JOB_KINDS[rng.next(JOB_KINDS.size)]
            val client = CLIENTS[rng.next(CLIENTS.size)]
            val hours = 12L + rng.next(61)
            val loadPct = 30L + rng.next(111)
            val coreHours = max(500L, cap * hours * loadPct / 100 / 100 * 100)
            val urgency = 100L + max(0L, loadPct - 80) / 2
            val reward = coreHours * BASE_RATE_MILLI * kind.mult * urgency / 100_000
            JSONObject().put("id", slot * 10 + i).put("kind", kind.id).put("title", kind.title).put("client", client)
                .put("core_hours", coreHours).put("hours", hours).put("reward_cents", reward)
                .put("penalty_cents", reward * PENALTY_PCT / 100)
        }
    }

    private fun list(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }

    fun refreshOffers(st: JSONObject, seed: Long, nowMin: Double, capacity: Long) {
        val slot = (nowMin / (REFRESH_HOURS * 60)).toLong()
        if (slot != st.optLong("slot", -1)) {
            val taken = list(st.getJSONArray("active")).map { it.optLong("id") }.toSet()
            st.put("offers", JSONArray(offersFor(seed, slot, capacity).filter { it.optLong("id") !in taken }))
            st.put("slot", slot)
        }
    }

    fun accept(st: JSONObject, jobId: Long, nowMin: Double): JSONObject {
        val active = st.getJSONArray("active")
        if (active.length() >= MAX_ACTIVE) throw IllegalArgumentException("Najwyżej $MAX_ACTIVE zlecenia naraz – dokończ któreś")
        val offers = list(st.getJSONArray("offers"))
        val job = offers.firstOrNull { it.optLong("id") == jobId }
            ?: throw IllegalArgumentException("Tego zlecenia już nie ma – odśwież listę")
        st.put("offers", JSONArray(offers.filter { it !== job }))
        val a = JSONObject(job.toString()).put("progress", 0.0).put("deadline", nowMin + job.optLong("hours") * 60.0)
        active.put(a)
        return a
    }

    /** Rozdziela rdzeniogodziny na zlecenia od najbliższego terminu; zwraca (ukończone, przeterminowane). */
    fun work(st: JSONObject, coreHours: Double, nowMin: Double): Pair<List<JSONObject>, List<JSONObject>> {
        var left = coreHours
        val done = ArrayList<JSONObject>()
        val failed = ArrayList<JSONObject>()
        val jobs = list(st.getJSONArray("active"))
        for (job in jobs.sortedWith(compareBy({ it.optDouble("deadline") }, { it.optLong("id") }))) {
            val need = job.optLong("core_hours").toDouble()
            if (left > 0) {
                val take = min(left, need - job.optDouble("progress"))
                job.put("progress", job.optDouble("progress") + take)
                left -= take
            }
            if (job.optDouble("progress") >= need - 1e-6) done.add(job)
            else if (nowMin >= job.optDouble("deadline")) failed.add(job)
        }
        val gone = (done + failed).toSet()
        st.put("active", JSONArray(jobs.filter { it !in gone }))
        st.put("done", st.optInt("done") + done.size)
        st.put("failed", st.optInt("failed") + failed.size)
        st.put("earned_cents", st.optLong("earned_cents") + done.sumOf { it.optLong("reward_cents") })
        st.put("last_hour_core_h", coreHours - left)
        return done to failed
    }

    /** Godzina hostingu; zwraca przychód w centach. */
    fun hostingHour(st: JSONObject, cores: Double, up: Boolean, hours: Double): Long {
        val h = st.getJSONObject("hosting")
        val plans = (cores / PLAN_CORES).toInt()
        h.put("plans", plans)
        var rep = h.optDouble("reputation", 70.0)
        if (up && plans > 0) rep = min(100.0, rep + 0.5 * hours)
        else if (plans > 0 || h.optDouble("occupied") > 0) rep = max(0.0, rep - 5.0 * hours)
        h.put("reputation", rep)
        val price = max(1, h.optInt("plan_cents", DEFAULT_PLAN_CENTS))
        val target = if (up) min(MAX_OCCUPANCY, (MARKET_PLAN_CENTS.toDouble() / price).pow(2) * (0.3 + 0.7 * rep / 100.0)) else 0.0
        var occ = if (plans > 0) h.optDouble("occupied") / plans else 0.0
        if (up) occ += (target - occ) * min(1.0, 0.1 * hours) else occ *= max(0.0, 1.0 - 0.3 * hours)
        h.put("occupied", max(0.0, min(plans.toDouble(), occ * plans)))
        val cents = if (up) (h.optDouble("occupied") * price * hours).toLong() else 0L
        h.put("earned_cents", h.optLong("earned_cents") + cents)
        h.put("last_hour_cents", if (hours > 0) (cents / hours).toLong() else 0L)
        return cents
    }
}
