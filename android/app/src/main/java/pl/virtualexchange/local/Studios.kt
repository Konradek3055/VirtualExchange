package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.ApiError
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Studia gier i animacji – port 1:1 backend/app/studio_core.py (stan to JSONObject jak dict na serwerze).
 * Pieniądze w centach; przelewy robi OfflineMarket (gospodarstwa ↔ gracz). Zgodność: StudiosTest.
 */
object StudioCore {
    val ROLES = listOf("dev" to "Programista", "design" to "Projektant gier", "art" to "Grafik", "sound" to "Dźwiękowiec",
        "qa" to "Tester", "anim" to "Animator", "writer" to "Scenarzysta")
    val ROLE_IDS = ROLES.map { it.first }
    val GAME_GENRES = listOf("platformer" to "Platformówka", "shooter" to "Strzelanka", "racing" to "Wyścigi",
        "puzzle" to "Logiczna", "tower" to "Tower defense", "dungeon" to "Roguelike", "rhythm" to "Rytmiczna")
    val ANIM_GENRES = listOf("comedy" to "Komedia", "adventure" to "Przygodowa", "scifi" to "Sci-fi", "fairy" to "Bajka",
        "mystery" to "Zagadka")

    data class Area(val id: String, val role: String, val weight: Int)

    val AREAS = mapOf(
        "game" to listOf(Area("design", "design", 20), Area("code", "dev", 30), Area("art", "art", 25),
            Area("sound", "sound", 10), Area("polish", "qa", 15)),
        "anim" to listOf(Area("story", "writer", 20), Area("motion", "anim", 35), Area("art", "art", 25),
            Area("sound", "sound", 10), Area("polish", "qa", 10)),
    )
    val BUGGY = setOf("code", "motion", "art")

    data class Scope(val label: String, val work: Long, val units: Double, val views: Double, val advance: Long, val bonus: Int)

    val SCOPES = mapOf(
        "small" to Scope("Mała", 800, 8.0, 560.0, 300_000, -3),
        "medium" to Scope("Średnia", 2400, 28.0, 2100.0, 1_200_000, 0),
        "large" to Scope("Duża", 6400, 80.0, 7000.0, 4_000_000, 5),
    )
    val SCOPE_IDS = listOf("small", "medium", "large")
    val ANIM_SCOPE_LABEL = mapOf("small" to "Krótki film", "medium" to "Odcinek", "large" to "Pełny metraż")

    data class Level(val name: String, val staff: Int, val projects: Int, val cost: Long, val reach: Double)

    val LEVELS = listOf(Level("Studio indie", 6, 2, 0, 1.0), Level("Studio", 15, 4, 15_000_000, 1.6),
        Level("Wydawca", 40, 8, 90_000_000, 2.5))
    const val FOUND_COST = 2_000_000L
    const val CANDIDATES = 6
    const val PLATFORM_FEE = 30
    const val AD_CENTS_PER_VIEW = 2
    const val MAX_PRICE = 7000
    val PLATFORMS = mapOf("game" to ("glitch" to "Wydanie własne"), "anim" to ("zanimation" to "Wydanie własne"))

    data class Publisher(val id: String, val name: String, val kind: String, val cut: Int, val reach: Double)

    val PUBLISHERS = listOf(Publisher("nebula", "Nebula Interactive", "game", 55, 2.2),
        Publisher("ironclad", "Ironclad Games", "game", 45, 1.7), Publisher("pixelforge", "Pixelforge Publishing", "game", 35, 1.3),
        Publisher("kite", "Kite Animation", "anim", 50, 2.0), Publisher("lumen", "Lumen Pictures", "anim", 40, 1.6))

    data class Merch(val id: String, val name: String, val cost: Long, val price: Long, val appeal: Double)

    val MERCH = listOf(Merch("poster", "Plakaty", 200, 1200, 1.6), Merch("shirt", "Koszulki", 600, 2500, 1.0),
        Merch("plush", "Pluszaki", 900, 3500, 0.7), Merch("figure", "Figurki", 1800, 6000, 0.45))
    const val MERCH_MAX = 5000

    val FIRST = listOf("Ada", "Bartek", "Celina", "Dawid", "Ewa", "Filip", "Gosia", "Hubert", "Iga", "Jakub", "Kasia", "Leon",
        "Maja", "Nikodem", "Ola", "Piotr", "Roksana", "Szymon", "Tola", "Wiktor", "Zosia", "Igor", "Lena", "Oskar")
    val LAST = listOf("Nowak", "Kowalska", "Wiśniewski", "Lewandowska", "Zieliński", "Kamińska", "Wójcik", "Dąbrowska",
        "Mazur", "Krawczyk", "Sikora", "Baran", "Pawlak", "Michalska", "Król", "Wieczorek")

    fun JSONArray.objs(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
    private fun JSONObject.arr(k: String): JSONArray = getJSONArray(k)

    fun newState(seed: Long, name: String, nowMin: Double): JSONObject = JSONObject()
        .put("seed", Math.floorMod(seed, 2147483647L)).put("name", name).put("level", 0).put("founded_min", nowMin)
        .put("staff", JSONArray()).put("next_id", 1).put("cand_slot", -1).put("candidates", JSONArray())
        .put("projects", JSONArray()).put("released", JSONArray()).put("merch", JSONArray()).put("events", JSONArray())
        .put("carry", 0.0).put("carry_w", 0.0).put("strike", false).put("earned_cents", 0L).put("wages_cents", 0L)
        .put("merch_cents", 0L)

    fun wageCents(skill: Double): Long = 500L + (skill * 45).toLong()

    fun candidatesFor(seed: Long, slot: Long): List<JSONObject> {
        val rng = Compute.Lcg(seed * 31 + slot * 7 + 3)
        return (0 until CANDIDATES).map { i ->
            val role = ROLE_IDS[rng.next(ROLE_IDS.size)]
            val name = FIRST[rng.next(FIRST.size)] + " " + LAST[rng.next(LAST.size)]
            val skill = (15 + rng.next(56)).toDouble()
            JSONObject().put("cid", slot * 10 + i).put("name", name).put("role", role).put("skill", skill)
                .put("wage_cents", wageCents(skill))
        }
    }

    fun refreshCandidates(st: JSONObject, nowMin: Double) {
        val slot = floor(nowMin / 1440.0).toLong()
        if (slot != st.getLong("cand_slot")) {
            st.put("cand_slot", slot)
            st.put("candidates", JSONArray(candidatesFor(st.getLong("seed"), slot)))
        }
    }

    fun hire(st: JSONObject, cid: Long): JSONObject? {
        val cands = st.arr("candidates").objs()
        val cand = cands.firstOrNull { it.getLong("cid") == cid } ?: return null
        val eid = st.getLong("next_id")
        st.put("next_id", eid + 1)
        val e = JSONObject().put("id", eid).put("name", cand.getString("name")).put("role", cand.getString("role"))
            .put("skill", cand.getDouble("skill")).put("wage_cents", cand.getLong("wage_cents")).put("project", 0L)
        st.arr("staff").put(e)
        st.put("candidates", JSONArray(cands.filter { it.getLong("cid") != cid }))
        return e
    }

    fun addMerch(st: JSONObject, game: Long, kind: String, qty: Int): JSONObject {
        var line = st.arr("merch").objs().firstOrNull { it.getLong("game") == game && it.getString("kind") == kind }
        if (line == null) {
            line = JSONObject().put("game", game).put("kind", kind).put("stock", 0L).put("sold", 0L).put("acc", 0.0)
                .put("revenue_cents", 0L).put("made", 0L)
            st.arr("merch").put(line)
        }
        line.put("stock", line.getLong("stock") + qty)
        line.put("made", line.getLong("made") + qty)
        return line
    }

    fun event(st: JSONObject, label: String, text: String, tone: String = "info") {
        val old = st.arr("events").objs()
        st.put("events", JSONArray((listOf(JSONObject().put("t", label).put("text", text).put("tone", tone)) + old).take(25)))
    }

    fun level(st: JSONObject): Level = LEVELS[st.getInt("level")]

    fun newProject(st: JSONObject, kind: String, genre: String, scope: String, title: String, nowMin: Double): JSONObject {
        val work = SCOPES.getValue(scope).work
        val pid = st.getLong("next_id")
        st.put("next_id", pid + 1)
        val need = JSONObject()
        val done = JSONObject()
        val qsum = JSONObject()
        for (a in AREAS.getValue(kind)) {
            need.put(a.id, work * a.weight / 100)
            done.put(a.id, 0.0)
            qsum.put(a.id, 0.0)
        }
        val p = JSONObject().put("id", pid).put("kind", kind).put("genre", genre).put("scope", scope).put("title", title)
            .put("need", need).put("done", done).put("qsum", qsum).put("bugs", 0.0).put("started_min", nowMin)
            .put("seed", Math.floorMod(st.getLong("seed") * 131 + pid * 977, 2147483647L))
        st.arr("projects").put(p)
        return p
    }

    private fun areas(p: JSONObject) = AREAS.getValue(p.getString("kind"))
    private fun need(p: JSONObject, a: String) = p.getJSONObject("need").getLong(a).toDouble()
    private fun done(p: JSONObject, a: String) = p.getJSONObject("done").getDouble(a)

    fun progress(p: JSONObject): Double {
        var total = 0L
        var got = 0.0
        for (a in areas(p)) {
            total += p.getJSONObject("need").getLong(a.id)
            got += min(done(p, a.id), need(p, a.id))
        }
        return if (total > 0) got / total else 1.0
    }

    private fun targetArea(p: JSONObject, role: String): Pair<String, Double> {
        for (a in areas(p)) if (a.role == role && done(p, a.id) < need(p, a.id)) return a.id to 1.0
        var best: String? = null
        var bestFrac = 2.0
        for (a in areas(p)) {
            val frac = if (need(p, a.id) > 0) done(p, a.id) / need(p, a.id) else 1.0
            if (frac < bestFrac) { best = a.id; bestFrac = frac }
        }
        if (best == null || bestFrac >= 1.0) return "" to 0.0
        return best to 0.4
    }

    fun workHour(st: JSONObject, hours: Double) {
        val byId = st.arr("projects").objs().associateBy { it.getLong("id") }
        for (e in st.arr("staff").objs()) {
            val p = byId[e.getLong("project")] ?: continue
            val skill = e.getDouble("skill")
            val pts = hours * (1.0 + skill / 25.0)
            if (e.getString("role") == "qa") {
                p.put("bugs", max(0.0, p.getDouble("bugs") - pts * 0.06 * (0.5 + skill / 100.0)))
            }
            val (area, eff) = targetArea(p, e.getString("role"))
            if (area.isNotEmpty()) {
                val got = pts * eff
                p.getJSONObject("done").put(area, done(p, area) + got)
                p.getJSONObject("qsum").put(area, p.getJSONObject("qsum").getDouble(area) + got * skill)
                if (area in BUGGY) p.put("bugs", p.getDouble("bugs") + got * 0.02 * (1.2 - skill / 100.0))
            }
            val ns = min(100.0, skill + pts * 0.003 * (1.0 - skill / 100.0))
            e.put("skill", ns)
            e.put("wage_cents", wageCents(ns))
        }
    }

    fun quality(p: JSONObject): Map<String, Double> = areas(p).associate { a ->
        val d = done(p, a.id)
        a.id to (if (d > 0) p.getJSONObject("qsum").getDouble(a.id) / d else 0.0)
    }

    private fun totalNeed(p: JSONObject): Double = areas(p).sumOf { p.getJSONObject("need").getLong(it.id) }.toDouble()

    fun scoreOf(p: JSONObject): Int {
        val q = quality(p)
        var weighted = 0.0
        for (a in areas(p)) weighted += q.getValue(a.id) * a.weight / 100.0
        val total = totalNeed(p)
        val density = if (total > 0) p.getDouble("bugs") * 100.0 / total else 0.0
        val bugPen = min(40.0, density * 3.0)
        val unfinished = (1.0 - progress(p)) * 60.0
        val s = 20.0 + 0.8 * weighted + SCOPES.getValue(p.getString("scope")).bonus - bugPen - unfinished
        return max(1.0, min(99.0, s)).toInt()
    }

    private fun r1(v: Double, digits: Int): Double {
        val f = 10.0.pow(digits)
        return Math.round(v * f) / f
    }

    fun specOf(p: JSONObject): JSONObject {
        val q = JSONObject()
        quality(p).forEach { (k, v) -> q.put(k, r1(v, 1)) }
        val total = totalNeed(p)
        val out = JSONObject().put("seed", p.getLong("seed")).put("kind", p.getString("kind")).put("genre", p.getString("genre"))
            .put("scope", p.getString("scope")).put("q", q).put("progress", r1(progress(p), 3))
            .put("bugs", r1(if (total > 0) p.getDouble("bugs") * 100.0 / total else 0.0, 2))
        if (p.optString("script").isNotEmpty()) out.put("script", p.getString("script"))
        return out
    }

    fun publisherOffers(p: JSONObject): List<JSONObject> {
        val s = scoreOf(p).toLong()
        return PUBLISHERS.filter { it.kind == p.getString("kind") }.map { pub ->
            val advance = (SCOPES.getValue(p.getString("scope")).advance * s * s / 3600.0 * pub.reach / 2.0).toLong()
            JSONObject().put("id", pub.id).put("name", pub.name).put("cut", pub.cut).put("reach", pub.reach)
                .put("advance_cents", advance)
        }
    }

    /** Wydanie. Zwraca (wpis, zaliczka w centach). */
    fun release(st: JSONObject, p: JSONObject, how: String, priceCents: Long, nowMin: Double): Pair<JSONObject, Long> {
        var advance = 0L
        var cut = PLATFORM_FEE
        var reach = level(st).reach
        val platform = PLATFORMS.getValue(p.getString("kind")).first
        var publisher = ""
        if (how != platform) {
            val offer = publisherOffers(p).first { it.getString("id") == how }
            advance = offer.getLong("advance_cents")
            cut = offer.getInt("cut")
            reach *= offer.getDouble("reach")
            publisher = offer.getString("name")
        }
        val pid = p.getLong("id")
        val r = JSONObject().put("id", pid).put("kind", p.getString("kind")).put("title", p.getString("title"))
            .put("genre", p.getString("genre")).put("scope", p.getString("scope")).put("score", scoreOf(p))
            .put("price_cents", if (p.getString("kind") == "game") priceCents else 0L).put("platform", platform)
            .put("publisher", publisher).put("cut", cut).put("reach", reach).put("heat", 1.0).put("fans", 0.0)
            .put("units", 0.0).put("views", 0.0).put("revenue_cents", 0L).put("released_min", nowMin)
            .put("spec", specOf(p)).put("rating_sum", 0).put("rating_n", 0).put("player_sales", 0).put("store_id", 0)
        st.put("projects", JSONArray(st.arr("projects").objs().filter { it.getLong("id") != pid }))
        for (e in st.arr("staff").objs()) if (e.getLong("project") == pid) e.put("project", 0L)
        st.put("released", JSONArray((listOf(r) + st.arr("released").objs()).take(40)))
        return r to advance
    }

    fun effectiveScore(r: JSONObject): Double {
        val n = r.getInt("rating_n")
        return if (n >= 3) 0.7 * r.getInt("score") + 0.3 * (r.getInt("rating_sum") * 20.0 / n) else r.getInt("score").toDouble()
    }

    fun salesHour(st: JSONObject, hours: Double): Long {
        var total = 0.0
        for (r in st.arr("released").objs()) {
            val q = effectiveScore(r) / 60.0
            val qm = q * q * q
            val sc = SCOPES.getValue(r.getString("scope"))
            val keep = (100 - r.getInt("cut")) / 100.0
            val gross: Double
            if (r.getString("kind") == "game") {
                val price = r.getLong("price_cents")
                val pf = if (price > 0) min(3.0, (2000.0 / price).pow(1.3)) else 3.0
                val units = sc.units * r.getDouble("reach") * qm * r.getDouble("heat") * pf * hours
                r.put("units", r.getDouble("units") + units)
                gross = if (price == 0L) units * 5.0 else units * price
                r.put("fans", r.getDouble("fans") + units * (if (price > 0) 0.5 else 0.25))
            } else {
                val views = sc.views * r.getDouble("reach") * qm * r.getDouble("heat") * hours
                r.put("views", r.getDouble("views") + views)
                gross = views * AD_CENTS_PER_VIEW
                r.put("fans", r.getDouble("fans") + views * 0.02)
            }
            val net = gross * keep
            r.put("revenue_cents", r.getLong("revenue_cents") + net.toLong())
            total += net
            r.put("heat", max(0.03, r.getDouble("heat") * max(0.0, 1.0 - 0.007 * hours)))
            r.put("fans", r.getDouble("fans") * max(0.0, 1.0 - 0.002 * hours))
        }
        total += merchHour(st, hours)
        st.put("carry", st.getDouble("carry") + total)
        val pay = st.getDouble("carry").toLong()
        st.put("carry", st.getDouble("carry") - pay)
        st.put("earned_cents", st.getLong("earned_cents") + pay)
        return pay
    }

    fun merchHour(st: JSONObject, hours: Double): Double {
        val byId = st.arr("released").objs().associateBy { it.getLong("id") }
        var total = 0.0
        for (m in st.arr("merch").objs()) {
            val r = byId[m.getLong("game")] ?: continue
            if (m.getLong("stock") <= 0) continue
            val kind = MERCH.first { it.id == m.getString("kind") }
            val q = effectiveScore(r) / 60.0
            val demand = r.getDouble("fans") * 0.002 * kind.appeal * q * max(0.2, r.getDouble("heat")) * hours
            var acc = m.getDouble("acc") + demand
            val sold = min(m.getLong("stock"), acc.toLong())
            acc -= sold
            if (acc > 5.0) acc = 5.0
            m.put("acc", acc)
            m.put("stock", m.getLong("stock") - sold)
            m.put("sold", m.getLong("sold") + sold)
            val cents = sold * kind.price
            m.put("revenue_cents", m.getLong("revenue_cents") + cents)
            total += cents
        }
        st.put("merch_cents", st.getLong("merch_cents") + total.toLong())
        return total
    }

    fun wagesHour(st: JSONObject, hours: Double): Long {
        var cents = 0.0
        for (e in st.arr("staff").objs()) cents += e.getLong("wage_cents") * hours
        st.put("carry_w", st.getDouble("carry_w") + cents)
        val pay = st.getDouble("carry_w").toLong()
        st.put("carry_w", st.getDouble("carry_w") - pay)
        st.put("wages_cents", st.getLong("wages_cents") + pay)
        return pay
    }

    /** Zwraca (płace do gospodarstw, przychód od gospodarstw). */
    fun step(st: JSONObject, hours: Double, nowMin: Double, cashCents: Long): Pair<Long, Long> {
        refreshCandidates(st, nowMin)
        var owed = 0.0
        for (e in st.arr("staff").objs()) owed += e.getLong("wage_cents") * hours
        val strike = owed > cashCents
        if (strike && !st.getBoolean("strike")) event(st, "", "Brakuje pieniędzy na pensje – zespół przestał pracować.", "bad")
        else if (!strike && st.getBoolean("strike")) event(st, "", "Pensje wypłacone – zespół wrócił do pracy.", "good")
        st.put("strike", strike)
        if (!strike) workHour(st, hours)
        var wages = wagesHour(st, hours)
        if (wages > cashCents) {
            val cash = max(0L, cashCents)
            st.put("carry_w", st.getDouble("carry_w") + (wages - cash))
            st.put("wages_cents", st.getLong("wages_cents") - (wages - cash))
            wages = cash
        }
        val income = salesHour(st, hours)
        return wages to income
    }

    // ------------------------------------------------------------ NPC

    val NPC_STUDIOS = listOf("Pixelforge" to "game", "Nebula Interactive" to "game", "Ironclad Games" to "game",
        "Mała Wiewiórka" to "game", "Neon Bytes" to "game", "Kite Animation" to "anim", "Lumen Pictures" to "anim",
        "Studio Kreska" to "anim")
    const val NPC_SLOT_MIN = 480
    const val NPC_SHOWN = 24
    val TITLE_A = listOf("Neon", "Ostatni", "Mroczny", "Szalony", "Kosmiczny", "Mały", "Złoty", "Cichy", "Wielki", "Dziki",
        "Zagubiony", "Lodowy", "Ognisty", "Senny", "Stalowy", "Tajemniczy")
    val TITLE_B = listOf("Rycerz", "Lis", "Pilot", "Robot", "Ogród", "Zamek", "Wyścig", "Labirynt", "Smok", "Kot", "Detektyw",
        "Statek", "Las", "Rytm", "Bastion", "Duch")

    fun titleFor(seed: Long): String {
        val rng = Compute.Lcg(seed + 11)
        return TITLE_A[rng.next(TITLE_A.size)] + " " + TITLE_B[rng.next(TITLE_B.size)]
    }

    fun npcRelease(slot: Long): JSONObject {
        val rng = Compute.Lcg(slot * 2654435 + 99)
        val (studio, kind) = NPC_STUDIOS[rng.next(NPC_STUDIOS.size)]
        val genres = if (kind == "game") GAME_GENRES else ANIM_GENRES
        val genre = genres[rng.next(genres.size)].first
        val scope = SCOPE_IDS[rng.next(3)]
        val q = JSONObject()
        val qv = HashMap<String, Double>()
        for (a in AREAS.getValue(kind)) { val v = (35 + rng.next(60)).toDouble(); q.put(a.id, v); qv[a.id] = v }
        val seed = Math.floorMod(slot * 7477 + 13, 2147483647L)
        val bugs = rng.next(30).toDouble() / 10.0
        var weighted = 0.0
        for (a in AREAS.getValue(kind)) weighted += qv.getValue(a.id) * a.weight / 100.0
        val score = max(1.0, min(99.0, 20.0 + 0.8 * weighted + SCOPES.getValue(scope).bonus - min(40.0, bugs * 3.0))).toInt()
        val price = if (kind == "anim") 0L else listOf(0L, 499L, 999L, 1499L, 1999L, 2999L)[rng.next(6)]
        return JSONObject().put("id", -slot).put("npc", true).put("kind", kind).put("title", titleFor(seed))
            .put("studio", studio).put("genre", genre).put("scope", scope).put("score", score).put("price_cents", price)
            .put("released_min", (slot * NPC_SLOT_MIN).toDouble())
            .put("spec", JSONObject().put("seed", seed).put("kind", kind).put("genre", genre).put("scope", scope).put("q", q)
                .put("progress", 1.0).put("bugs", bugs))
    }

    fun npcCatalog(nowMin: Double): List<JSONObject> {
        val last = floor(nowMin / NPC_SLOT_MIN).toLong()
        return (last downTo max(0L, last - NPC_SHOWN + 1)).map { npcRelease(it) }
    }
}

/** Pieniądze studia offline (OfflineMarket). */
interface StudioBank {
    fun cashCents(): Long
    /** Gracz płaci gospodarstwom; zwraca zapłaconą kwotę. */
    fun toHouseholds(cents: Long): Long
    /** Gospodarstwa płacą graczowi (do wysokości ich kasy); zwraca kwotę. */
    fun fromHouseholds(cents: Long): Long
}

/** Studio gracza offline: te same akcje i ten sam JSON co /studio na serwerze. */
class OfflineStudio {
    var state: JSONObject? = null
    private val titleRe = Regex("[^0-9A-Za-zĄĆĘŁŃÓŚŹŻąćęłńóśźż .,!?:'&+\\-]")

    fun load(raw: JSONObject?) { state = raw }
    fun toJson(): JSONObject? = state

    fun step(bank: StudioBank, hours: Double, nowMin: Double) {
        val st = state ?: return
        val (wages, income) = StudioCore.step(st, hours, nowMin, bank.cashCents())
        if (wages > 0) bank.toHouseholds(wages)
        if (income > 0) {
            val got = bank.fromHouseholds(income)
            if (got < income) st.put("earned_cents", st.getLong("earned_cents") - (income - got))
        }
    }

    private fun cleanTitle(raw: String?): String {
        val t = titleRe.replace(raw ?: "", "").trim().replace(Regex("\\s+"), " ").take(40)
        if (t.length < 2) throw ApiError("Podaj nazwę (2–40 znaków: litery, cyfry, spacje)", 400)
        return t
    }

    fun catalog(): JSONObject {
        fun pairs(l: List<Pair<String, String>>) = JSONArray(l.map { JSONObject().put("id", it.first).put("name", it.second) })
        return JSONObject().put("roles", pairs(StudioCore.ROLES)).put("game_genres", pairs(StudioCore.GAME_GENRES))
            .put("anim_genres", pairs(StudioCore.ANIM_GENRES))
            .put("scopes", JSONArray(StudioCore.SCOPE_IDS.map {
                JSONObject().put("id", it).put("name", StudioCore.SCOPES.getValue(it).label)
                    .put("anim_name", StudioCore.ANIM_SCOPE_LABEL.getValue(it)).put("work", StudioCore.SCOPES.getValue(it).work)
            }))
            .put("levels", JSONArray(StudioCore.LEVELS.map { levelJson(it) })).put("found_cost", StudioCore.FOUND_COST)
            .put("merch", JSONArray(StudioCore.MERCH.map {
                JSONObject().put("id", it.id).put("name", it.name).put("cost", it.cost).put("price", it.price)
            }))
            .put("platforms", JSONObject().put("game", JSONObject().put("id", "glitch").put("name", "Wydanie własne"))
                .put("anim", JSONObject().put("id", "zanimation").put("name", "Wydanie własne")))
            .put("ai_texts", false).put("ai", JSONObject().put("llm", false).put("model", ""))
    }

    private fun levelJson(l: StudioCore.Level) = JSONObject().put("name", l.name).put("staff", l.staff)
        .put("projects", l.projects).put("cost", l.cost).put("reach", l.reach)

    fun view(nowMin: Double): JSONObject {
        val out = JSONObject().put("catalog", catalog())
        val st = state ?: return out.put("studio", JSONObject.NULL)
        StudioCore.refreshCandidates(st, nowMin)
        val lvl = StudioCore.level(st)
        val li = st.getInt("level")
        val staff = st.getJSONArray("staff").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val roleNames = StudioCore.ROLES.toMap()
        val projects = st.getJSONArray("projects").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val released = st.getJSONArray("released").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val s = JSONObject().put("name", st.getString("name")).put("level", li).put("level_name", lvl.name)
            .put("max_staff", lvl.staff).put("max_projects", lvl.projects).put("reach", lvl.reach)
            .put("next_level", if (li + 1 < StudioCore.LEVELS.size) levelJson(StudioCore.LEVELS[li + 1]) else JSONObject.NULL)
            .put("strike", st.getBoolean("strike")).put("earned_cents", st.getLong("earned_cents"))
            .put("wages_cents", st.getLong("wages_cents")).put("merch_cents", st.getLong("merch_cents"))
            .put("wages_hour_cents", staff.sumOf { it.getLong("wage_cents") })
            .put("staff", JSONArray(staff.map {
                JSONObject(it.toString()).put("skill", Math.round(it.getDouble("skill") * 10) / 10.0)
                    .put("role_label", roleNames[it.getString("role")])
            }))
            .put("candidates", st.getJSONArray("candidates"))
            .put("projects", JSONArray(projects.map { p -> projectView(st, p) }))
            .put("released", JSONArray(released.map { r ->
                JSONObject(r.toString()).put("effective", Math.round(StudioCore.effectiveScore(r) * 10) / 10.0)
                    .put("units", r.getDouble("units").toLong()).put("views", r.getDouble("views").toLong())
                    .put("fans", r.getDouble("fans").toLong()).put("heat", Math.round(r.getDouble("heat") * 1000) / 1000.0)
            }))
            .put("merch", st.getJSONArray("merch")).put("events", st.getJSONArray("events"))
            .put("fans", released.sumOf { it.getDouble("fans") }.toLong())
        return out.put("studio", s)
    }

    private fun projectView(st: JSONObject, p: JSONObject): JSONObject {
        val q = StudioCore.quality(p)
        val pid = p.getLong("id")
        val staff = st.getJSONArray("staff").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val prog = StudioCore.progress(p)
        return JSONObject().put("id", pid).put("kind", p.getString("kind")).put("genre", p.getString("genre"))
            .put("scope", p.getString("scope")).put("title", p.getString("title"))
            .put("progress", Math.round(prog * 10000) / 10000.0).put("score", StudioCore.scoreOf(p))
            .put("team", JSONArray(staff.filter { it.getLong("project") == pid }.map { it.getLong("id") }))
            .put("bugs", Math.round(p.getDouble("bugs") * 10) / 10.0)
            .put("script", p.optString("script"))
            .put("ai", JSONObject().also { o ->
                p.optJSONObject("ai")?.let { a -> for (k in listOf("status", "source", "prompt", "error", "template")) if (a.has(k)) o.put(k, a.get(k)) }
            })
            .put("areas", JSONArray(StudioCore.AREAS.getValue(p.getString("kind")).map { a ->
                JSONObject().put("id", a.id).put("role", a.role).put("need", p.getJSONObject("need").getLong(a.id))
                    .put("done", Math.round(p.getJSONObject("done").getDouble(a.id) * 10) / 10.0)
                    .put("q", Math.round(q.getValue(a.id) * 10) / 10.0)
            }))
            .put("offers", JSONArray(if (prog >= 0.6) StudioCore.publisherOffers(p) else emptyList()))
    }

    private fun num(body: JSONObject, key: String, lo: Long, hi: Long): Long {
        val v = body.opt(key)
        val n = when (v) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull()
            else -> null
        } ?: throw ApiError("Brak liczby: $key", 400)
        if (n < lo || n > hi) throw ApiError("Wartość $key poza zakresem $lo–$hi", 400)
        return n
    }

    private fun qualityExtra(p: JSONObject, studio: String): Map<String, Any> {
        val spec = StudioCore.specOf(p)
        return linkedMapOf("q" to (StudioAi.toPlain(spec.getJSONObject("q")) ?: emptyMap<String, Any>()),
            "bugs" to spec.get("bugs"), "progress" to spec.get("progress"), "studio" to studio)
    }

    fun action(bank: StudioBank, op: String, body: JSONObject, nowMin: Double): JSONObject {
        if (op == "suggest") {
            return JSONObject().put("title", StudioCore.titleFor(System.nanoTime() % 2147483647L))
        }
        val cash = bank.cashCents()
        var st = state
        var pay = 0L
        var income = 0L
        val msg: String
        if (op == "found") {
            if (st != null) throw ApiError("Masz już studio", 400)
            if (cash < StudioCore.FOUND_COST) throw ApiError("Za mało pieniędzy na założenie studia (20 000 USD)", 400)
            val name = cleanTitle(body.optString("name"))
            st = StudioCore.newState(name.hashCode().toLong(), name, nowMin)
            StudioCore.refreshCandidates(st, nowMin)
            StudioCore.event(st, "", "Założono studio „$name”.", "good")
            pay = StudioCore.FOUND_COST
            msg = "Studio założone"
        } else {
            if (st == null) throw ApiError("Najpierw załóż studio", 400)
            StudioCore.refreshCandidates(st, nowMin)
            val lvl = StudioCore.level(st)
            val staff = st.getJSONArray("staff").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            val projects = st.getJSONArray("projects").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            val released = st.getJSONArray("released").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            when (op) {
                "hire" -> {
                    val cid = num(body, "cid", 0, 1_000_000_000)
                    if (staff.size >= lvl.staff) throw ApiError("Limit pracowników: ${lvl.staff} (rozwiń studio)", 400)
                    val e = StudioCore.hire(st, cid) ?: throw ApiError("Ten kandydat już szuka gdzie indziej", 400)
                    StudioCore.event(st, "", "Zatrudniono: ${e.getString("name")} (${StudioCore.ROLES.toMap()[e.getString("role")]}).")
                    msg = "Zatrudniono"
                }
                "fire" -> {
                    val id = num(body, "id", 0, 1_000_000_000)
                    val e = staff.firstOrNull { it.getLong("id") == id } ?: throw ApiError("Nie ma takiego pracownika", 404)
                    st.put("staff", JSONArray(staff.filter { it.getLong("id") != id }))
                    StudioCore.event(st, "", "${e.getString("name")} odchodzi ze studia.")
                    msg = "Zwolniono"
                }
                "assign" -> {
                    val id = num(body, "id", 0, 1_000_000_000)
                    val pid = num(body, "project", 0, 1_000_000_000)
                    val e = staff.firstOrNull { it.getLong("id") == id } ?: throw ApiError("Nie ma takiego pracownika", 404)
                    if (pid != 0L && projects.none { it.getLong("id") == pid }) throw ApiError("Nie ma takiego projektu", 404)
                    e.put("project", pid)
                    msg = if (pid != 0L) "Przydzielono" else "Pracownik bez projektu"
                }
                "new_project" -> {
                    val kind = body.optString("kind")
                    if (kind !in StudioCore.AREAS) throw ApiError("Rodzaj: game albo anim", 400)
                    val genres = if (kind == "game") StudioCore.GAME_GENRES else StudioCore.ANIM_GENRES
                    val genre = body.optString("genre")
                    if (genres.none { it.first == genre }) throw ApiError("Nieznany gatunek", 400)
                    val scope = body.optString("scope")
                    if (scope !in StudioCore.SCOPES) throw ApiError("Skala: small, medium albo large", 400)
                    if (projects.size >= lvl.projects) throw ApiError("Limit projektów naraz: ${lvl.projects} (rozwiń studio)", 400)
                    val title = cleanTitle(body.optString("title"))
                    StudioCore.newProject(st, kind, genre, scope, title, nowMin)
                    StudioCore.event(st, "", "Start projektu „$title”.")
                    msg = "Projekt „$title” rozpoczęty"
                }
                "cancel_project" -> {
                    val id = num(body, "id", 0, 1_000_000_000)
                    if (projects.none { it.getLong("id") == id }) throw ApiError("Nie ma takiego projektu", 404)
                    st.put("projects", JSONArray(projects.filter { it.getLong("id") != id }))
                    staff.forEach { if (it.getLong("project") == id) it.put("project", 0L) }
                    msg = "Projekt porzucony"
                }
                "release" -> {
                    val id = num(body, "id", 0, 1_000_000_000)
                    val p = projects.firstOrNull { it.getLong("id") == id } ?: throw ApiError("Nie ma takiego projektu", 404)
                    if (StudioCore.progress(p) < 0.6) throw ApiError("Wydać można od 60% postępu (niedokończone obniża ocenę)", 400)
                    if (p.optString("script").isBlank())
                        throw ApiError(if (p.getString("kind") == "game") "Najpierw zrób grę w silniku (AI studia albo edytor)"
                            else "Najpierw zrób film w silniku (AI studia albo edytor)", 400)
                    p.optJSONObject("ai")?.optJSONObject("design")?.let { design ->
                        // gra z AI: przy wydaniu dostaje aktualną jakość działów i błędy z projektu
                        @Suppress("UNCHECKED_CAST")
                        p.put("script", StudioAi.assemble(p.getJSONObject("ai").getString("template"),
                            StudioAi.toPlain(design) as Map<String, Any>, qualityExtra(p, st.getString("name"))))
                    }
                    val platform = StudioCore.PLATFORMS.getValue(p.getString("kind")).first
                    val how = body.optString("how").ifBlank { platform }
                    val allowed = listOf(platform) + StudioCore.publisherOffers(p).map { it.getString("id") }
                    if (how !in allowed) throw ApiError("Nieznana platforma albo wydawca", 400)
                    val price = if (p.getString("kind") == "game") num(body, "price_cents", 0, StudioCore.MAX_PRICE.toLong()) else 0L
                    val (r, adv) = StudioCore.release(st, p, how, price, nowMin)
                    income = adv
                    val who = r.getString("publisher").ifBlank { StudioCore.PLATFORMS.getValue(p.getString("kind")).second }
                    StudioCore.event(st, "", "Wydano „${r.getString("title")}” ($who) – ocena ${r.getInt("score")}/100.", "good")
                    msg = "Wydano – ocena krytyków ${r.getInt("score")}/100"
                }
                "merch" -> {
                    val gid = num(body, "game", 0, 1_000_000_000)
                    val kind = body.optString("kind")
                    val m = StudioCore.MERCH.firstOrNull { it.id == kind } ?: throw ApiError("Nieznany rodzaj merchu", 400)
                    if (released.none { it.getLong("id") == gid }) throw ApiError("Merch tylko do wydanych produkcji", 404)
                    val qty = num(body, "qty", 10, StudioCore.MERCH_MAX.toLong()).toInt()
                    val cost = qty * m.cost
                    if (cost > cash) throw ApiError("Za mało pieniędzy na tę partię", 400)
                    val line = st.getJSONArray("merch").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                        .firstOrNull { it.getLong("game") == gid && it.getString("kind") == kind }
                    if (line != null && line.getLong("stock") + qty > StudioCore.MERCH_MAX)
                        throw ApiError("Magazyn mieści ${StudioCore.MERCH_MAX} szt. jednego rodzaju", 400)
                    StudioCore.addMerch(st, gid, kind, qty)
                    pay = cost
                    msg = "Zamówiono $qty szt. (${m.name.lowercase()})"
                }
                "ai_build" -> {
                    val id = num(body, "id", 0, 1_000_000_000)
                    val p = projects.firstOrNull { it.getLong("id") == id } ?: throw ApiError("Nie ma takiego projektu", 404)
                    val prompt = StudioAi.cleanText(body.optString("prompt"), StudioAi.MAX_PROMPT)
                    if (prompt.length < 3) throw ApiError("Opisz grę albo film (kilka słów)", 400)
                    val kind = p.getString("kind")
                    val design = StudioAi.heuristicDesign(kind, p.getString("genre"), prompt, p.getString("title"), p.getLong("seed"),
                        StudioAi.langOf(body.optString("lang")))
                    val tpl = StudioAi.templateFor(kind, p.getString("genre"))
                    p.put("script", StudioAi.assemble(tpl, design, qualityExtra(p, st.getString("name"))))
                    val builds = (p.optJSONObject("ai")?.optInt("builds") ?: 0) + 1
                    p.put("ai", JSONObject().put("status", "done").put("source", "auto").put("prompt", prompt).put("template", tpl)
                        .put("design", JSONObject(StudioAi.pyDumps(design))).put("builds", builds))
                    msg = if (kind == "game") "Gra gotowa – zagraj w test albo dopracuj opis" else "Film gotowy – obejrzyj test albo dopracuj opis"
                }
                "set_script" -> {
                    val id = num(body, "id", 0, 1_000_000_000)
                    val p = projects.firstOrNull { it.getLong("id") == id } ?: throw ApiError("Nie ma takiego projektu", 404)
                    val code = body.optString("code")
                    if (code.toByteArray().size > 65536) throw ApiError("Kod gry: napis do 64 KB", 400)
                    p.put("script", code.replace("\r\n", "\n"))
                    msg = if (code.isNotBlank()) "Kod gry zapisany" else "Kod gry usunięty"
                }
                "price" -> {
                    val gid = num(body, "game", 0, 1_000_000_000)
                    val r = released.firstOrNull { it.getLong("id") == gid && it.getString("kind") == "game" }
                        ?: throw ApiError("Nie ma takiej gry", 404)
                    r.put("price_cents", num(body, "price_cents", 0, StudioCore.MAX_PRICE.toLong()))
                    msg = "Nowa cena ustawiona"
                }
                "upgrade" -> {
                    val li = st.getInt("level")
                    if (li + 1 >= StudioCore.LEVELS.size) throw ApiError("Studio ma już najwyższy poziom", 400)
                    val nxt = StudioCore.LEVELS[li + 1]
                    if (cash < nxt.cost) throw ApiError("Za mało pieniędzy na rozwój studia", 400)
                    st.put("level", li + 1)
                    StudioCore.event(st, "", "Studio awansuje: ${nxt.name}.", "good")
                    pay = nxt.cost
                    msg = "Awans: ${nxt.name}"
                }
                else -> throw ApiError("Nieznana operacja studia", 404)
            }
        }
        if (pay > 0 && bank.toHouseholds(pay) < pay) throw ApiError("Za mało pieniędzy", 400)
        if (income > 0) bank.fromHouseholds(income)
        state = st
        return view(nowMin).put("message", msg)
    }

    /** Sklep offline: produkcje NPC i własne wydania (bez innych graczy). */
    fun store(kind: String, nowMin: Double): JSONObject {
        if (kind !in StudioCore.AREAS) throw ApiError("Rodzaj: game albo anim", 400)
        val st = state
        val mine = if (st == null) emptyList() else st.getJSONArray("released").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .filter { it.getString("kind") == kind }.map { r ->
                JSONObject().put("id", 1_000_000 + r.getLong("id")).put("npc", false).put("kind", kind)
                    .put("title", r.getString("title")).put("studio", st!!.getString("name")).put("genre", r.getString("genre"))
                    .put("scope", r.getString("scope")).put("score", r.getInt("score")).put("price_cents", r.getLong("price_cents"))
                    .put("about", "").put("released_min", r.getDouble("released_min")).put("sales", r.getDouble("units").toLong())
                    .put("plays", 0).put("rating", JSONObject.NULL).put("ratings", 0).put("mine", true).put("owned", true)
                    .put("my_stars", 0)
            }
        val npc = StudioCore.npcCatalog(nowMin).filter { it.getString("kind") == kind }.map { g ->
            JSONObject(g.toString()).also { it.remove("spec") }.put("about", "").put("sales", 0).put("plays", 0)
                .put("rating", JSONObject.NULL).put("ratings", 0).put("mine", false).put("owned", true).put("my_stars", 0)
        }
        return JSONObject().put("kind", kind).put("platform", StudioCore.PLATFORMS.getValue(kind).second)
            .put("players", JSONArray(mine)).put("npc", JSONArray(npc))
    }

    fun play(storeId: Long, nowMin: Double): JSONObject {
        if (storeId <= 0) {
            val slot = -storeId
            if (slot > floor(nowMin / StudioCore.NPC_SLOT_MIN).toLong()) throw ApiError("Nie ma takiej produkcji", 404)
            val g = StudioCore.npcRelease(slot)
            return JSONObject().put("title", g.getString("title")).put("studio", g.getString("studio")).put("spec", g.getJSONObject("spec"))
        }
        val st = state ?: throw ApiError("Nie ma takiej produkcji", 404)
        val rid = storeId - 1_000_000
        val r = st.getJSONArray("released").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .firstOrNull { it.getLong("id") == rid } ?: throw ApiError("Nie ma takiej produkcji", 404)
        return JSONObject().put("title", r.getString("title")).put("studio", st.getString("name")).put("spec", r.getJSONObject("spec"))
    }
}
