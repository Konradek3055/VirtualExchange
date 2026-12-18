package pl.virtualexchange

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.local.OfflineStudio
import pl.virtualexchange.local.StudioBank
import pl.virtualexchange.local.StudioCore

/** Studia offline liczą to samo co serwer (wzorzec: tools/studios_expected.py). */
class StudiosTest {
    private val expected = JSONObject(javaClass.classLoader!!.getResource("studios_expected.json")!!.readText())

    private fun near(msg: String, want: Double, got: Double, tol: Double = 1e-6) =
        assertTrue("$msg: $want != $got", Math.abs(want - got) <= tol * Math.max(1.0, Math.abs(want)))

    private fun list(a: JSONArray) = (0 until a.length()).map { a.get(it) }

    @Test fun candidatesTitlesAndNpcMatchServer() {
        val c = expected.getJSONArray("candidates")
        val seeds = listOf(1L to 0L, 4242L to 3L, 99L to 77L)
        seeds.forEachIndexed { i, (s, d) ->
            val want = c.getJSONArray(i)
            val mine = StudioCore.candidatesFor(s, d)
            for (k in 0 until want.length()) {
                val w = want.getJSONObject(k)
                assertEquals(w.getString("name"), mine[k].getString("name"))
                assertEquals(w.getString("role"), mine[k].getString("role"))
                assertEquals(w.getLong("wage_cents"), mine[k].getLong("wage_cents"))
            }
        }
        val titles = expected.getJSONArray("titles")
        listOf(1L, 2L, 3L, 1000L).forEachIndexed { i, s -> assertEquals(titles.getString(i), StudioCore.titleFor(s)) }
        val npc = expected.getJSONArray("npc")
        val mine = StudioCore.npcCatalog(10_000.0)
        assertEquals(npc.length(), mine.size)
        for (k in 0 until npc.length()) {
            val w = npc.getJSONObject(k)
            listOf("title", "studio", "genre", "scope", "kind").forEach { f -> assertEquals(w.getString(f), mine[k].getString(f)) }
            listOf("id", "score", "price_cents").forEach { f -> assertEquals(w.getLong(f), mine[k].getLong(f)) }
            assertEquals(w.getJSONObject("spec").getLong("seed"), mine[k].getJSONObject("spec").getLong("seed"))
        }
    }

    @Test fun scenarioMatchesServer() {
        val ops = expected.getJSONArray("ops")
        val snaps = expected.getJSONArray("snaps")
        var st = JSONObject()
        for (i in 0 until ops.length()) {
            val o = ops.getJSONObject(i)
            val snap = if (snaps.isNull(i)) null else snaps.getJSONObject(i)
            when (o.getString("op")) {
                "found" -> { st = StudioCore.newState(o.getLong("seed"), "Wzorzec", o.getDouble("now")); StudioCore.refreshCandidates(st, o.getDouble("now")) }
                "hire_first" -> StudioCore.hire(st, st.getJSONArray("candidates").getJSONObject(0).getLong("cid"))
                "project" -> StudioCore.newProject(st, o.getString("kind"), o.getString("genre"), o.getString("scope"), o.getString("title"), 0.0)
                "assign" -> {
                    val staff = st.getJSONArray("staff")
                    (0 until staff.length()).map { staff.getJSONObject(it) }.first { it.getLong("id") == o.getLong("id") }
                        .put("project", o.getLong("project"))
                }
                "merch" -> StudioCore.addMerch(st, o.getLong("game"), o.getString("kind"), o.getInt("qty"))
                "release" -> {
                    val projects = st.getJSONArray("projects")
                    val p = (0 until projects.length()).map { projects.getJSONObject(it) }.first { it.getLong("id") == o.getLong("id") }
                    val (r, adv) = StudioCore.release(st, p, o.getString("how"), o.getLong("price"), 0.0)
                    assertEquals("op $i score", snap!!.getInt("score"), r.getInt("score"))
                    assertEquals("op $i advance", snap.getLong("advance"), adv)
                    val ws = snap.getJSONObject("spec"); val ms = r.getJSONObject("spec")
                    assertEquals(ws.getLong("seed"), ms.getLong("seed"))
                    near("op $i bugs", ws.getDouble("bugs"), ms.getDouble("bugs"), 0.011)
                    ws.getJSONObject("q").keys().forEach { k -> near("op $i q $k", ws.getJSONObject("q").getDouble(k), ms.getJSONObject("q").getDouble(k), 0.051) }
                }
                "step" -> {
                    val (w, inc) = StudioCore.step(st, o.getDouble("hours"), o.getDouble("now"), o.getLong("cash"))
                    assertEquals("op $i wages", snap!!.getLong("wages"), w)
                    assertEquals("op $i income", snap.getLong("income"), inc)
                    assertEquals("op $i strike", snap.getBoolean("strike"), st.getBoolean("strike"))
                    val projects = st.getJSONArray("projects")
                    val ps = (0 until projects.length()).map { projects.getJSONObject(it) }
                    list(snap.getJSONArray("progress")).forEachIndexed { k, v -> near("op $i progress", (v as Number).toDouble(), StudioCore.progress(ps[k])) }
                    list(snap.getJSONArray("scores")).forEachIndexed { k, v -> assertEquals("op $i score", (v as Number).toInt(), StudioCore.scoreOf(ps[k])) }
                    list(snap.getJSONArray("bugs")).forEachIndexed { k, v -> near("op $i bugs", (v as Number).toDouble(), ps[k].getDouble("bugs")) }
                    val staff = st.getJSONArray("staff")
                    list(snap.getJSONArray("skills")).forEachIndexed { k, v -> near("op $i skill", (v as Number).toDouble(), staff.getJSONObject(k).getDouble("skill")) }
                    val rel = st.getJSONArray("released")
                    val wr = snap.getJSONArray("released")
                    assertEquals(wr.length(), rel.length())
                    for (k in 0 until wr.length()) {
                        val a = wr.getJSONObject(k); val b = rel.getJSONObject(k)
                        listOf("units", "views", "fans", "heat").forEach { f -> near("op $i $f", a.getDouble(f), b.getDouble(f)) }
                        assertEquals("op $i revenue", a.getLong("revenue"), b.getLong("revenue_cents"))
                    }
                    val wm = snap.getJSONArray("merch"); val mm = st.getJSONArray("merch")
                    for (k in 0 until wm.length()) {
                        assertEquals(wm.getJSONObject(k).getLong("stock"), mm.getJSONObject(k).getLong("stock"))
                        assertEquals(wm.getJSONObject(k).getLong("sold"), mm.getJSONObject(k).getLong("sold"))
                    }
                }
            }
        }
        val f = expected.getJSONObject("final")
        assertEquals(f.getLong("earned"), st.getLong("earned_cents"))
        assertEquals(f.getLong("wages"), st.getLong("wages_cents"))
        assertEquals(f.getLong("merch"), st.getLong("merch_cents"))
    }

    @Test fun offlineStudioActionsKeepMoneyInTheGame() {
        var player = 50_000_000L
        var households = 1_000_000_000L
        val bank = object : StudioBank {
            override fun cashCents() = player
            override fun toHouseholds(cents: Long): Long { val c = minOf(cents, player); player -= c; households += c; return c }
            override fun fromHouseholds(cents: Long): Long { val c = minOf(cents, households); households -= c; player += c; return c }
        }
        val total = player + households
        val s = OfflineStudio()
        s.action(bank, "found", JSONObject().put("name", "Moje <b>studio</b>"), 0.0)
        assertEquals("Moje bstudiob", s.state!!.getString("name"))
        val cands = s.view(0.0).getJSONObject("studio").getJSONArray("candidates")
        for (k in 0 until 5) s.action(bank, "hire", JSONObject().put("cid", cands.getJSONObject(k).getLong("cid")), 0.0)
        val v = s.action(bank, "new_project", JSONObject().put("kind", "game").put("genre", "racing").put("scope", "small").put("title", "Rajd"), 0.0)
        val pid = v.getJSONObject("studio").getJSONArray("projects").getJSONObject(0).getLong("id")
        val staff = v.getJSONObject("studio").getJSONArray("staff")
        for (k in 0 until staff.length()) s.action(bank, "assign", JSONObject().put("id", staff.getJSONObject(k).getLong("id")).put("project", pid), 0.0)
        var t = 0.0
        while (s.view(t).getJSONObject("studio").getJSONArray("projects").getJSONObject(0).getDouble("progress") < 1.0) {
            t += 60.0
            s.step(bank, 1.0, t)
            assertTrue(t < 60.0 * 400)
        }
        var dir: java.io.File? = java.io.File("").absoluteFile
        while (dir != null && !java.io.File(dir, "engine/assets/vx/szablony").isDirectory) dir = dir.parentFile
        val tpl = java.io.File(dir!!, "engine/assets/vx/szablony")
        pl.virtualexchange.local.StudioAi.readTemplate = { n -> java.io.File(tpl, n).takeIf { it.isFile }?.readText() }
        s.action(bank, "ai_build", JSONObject().put("id", pid).put("prompt", "gra w kosmosie"), t)
        val rel = s.action(bank, "release", JSONObject().put("id", pid).put("how", "glitch").put("price_cents", 1500), t)
        assertTrue(rel.getString("message").startsWith("Wydano"))
        s.action(bank, "merch", JSONObject().put("game", pid).put("kind", "poster").put("qty", 200), t)
        repeat(48) { t += 60.0; s.step(bank, 1.0, t) }
        val shop = s.store("game", t)
        assertEquals("Rajd", shop.getJSONArray("players").getJSONObject(0).getString("title"))
        assertTrue(shop.getJSONArray("npc").length() > 0)
        val spec = s.play(shop.getJSONArray("players").getJSONObject(0).getLong("id"), t).getJSONObject("spec")
        assertEquals("racing", spec.getString("genre"))
        assertEquals(total, player + households)
    }
}
