package pl.virtualexchange

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.local.OfflineStudio
import pl.virtualexchange.local.StudioAi
import pl.virtualexchange.local.StudioBank
import java.io.File

/** AI studia offline: ten sam projekt z opisu i ten sam skrypt gry co serwer (wzorzec: tools/studio_ai_expected.py). */
class StudioAiTest {
    private val expected = JSONObject(javaClass.classLoader!!.getResource("studio_ai_expected.json")!!.readText())
    private val extra = linkedMapOf<String, Any>("q" to linkedMapOf("design" to 61.5, "code" to 70.0), "bugs" to 2.5,
        "progress" to 1.0, "studio" to "Wzorzec")

    private fun templates(): File {
        var d: File? = File("").absoluteFile
        while (d != null && !File(d, "engine/assets/vx/szablony").isDirectory) d = d.parentFile
        return File(d!!, "engine/assets/vx/szablony")
    }

    @Test fun designAndScriptMatchServer() {
        val dir = templates()
        StudioAi.readTemplate = { n -> File(dir, n).takeIf { it.isFile }?.readText() }
        val cases = expected.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val d = StudioAi.heuristicDesign(c.getString("kind"), c.getString("genre"), c.getString("prompt"), c.getString("title"), c.getLong("seed"), c.getString("lang"))
            assertEquals(c.getString("template"), StudioAi.templateFor(c.getString("kind"), c.getString("genre")))
            assertEquals("przypadek $i", c.getString("config_line"), StudioAi.configLine(d, extra))
        }
        assertEquals(listOf("Mruczek", "Robo", "Ala"), StudioAi.namesFrom("Kot Mruczek leci w kosmos z Robo. Potem Ala"))
        assertEquals(listOf("Felix"), StudioAi.namesFrom("Der Fuchs Felix fliegt zu den Sternen"))
        val s = StudioAi.withUiLang(StudioAi.HEADER + "\"{}\")\nrest", "en")
        assertEquals(StudioAi.HEADER + "\"{}\")\nCONFIG[\"ui\"] = \"en\"\nrest", s)
    }

    @Test fun offlineBuildAndReleaseNeedGame() {
        val dir = templates()
        StudioAi.readTemplate = { n -> File(dir, n).takeIf { it.isFile }?.readText() }
        var cash = 10_000_000_00L
        val bank = object : StudioBank {
            override fun cashCents() = cash
            override fun toHouseholds(cents: Long): Long { cash -= cents; return cents }
            override fun fromHouseholds(cents: Long): Long { cash += cents; return cents }
        }
        val s = OfflineStudio()
        s.action(bank, "found", JSONObject().put("name", "Offline"), 0.0)
        var v = s.action(bank, "new_project", JSONObject().put("kind", "anim").put("genre", "comedy").put("scope", "small").put("title", "Film"), 0.0)
        val p = v.getJSONObject("studio").getJSONArray("projects").getJSONObject(0)
        val pid = p.getLong("id")
        val st = s.toJson()!!.getJSONArray("projects").getJSONObject(0)
        val need = st.getJSONObject("need")
        for (k in need.keys()) st.getJSONObject("done").put(k, need.getLong(k).toDouble())
        try {
            s.action(bank, "release", JSONObject().put("id", pid), 0.0)
            throw AssertionError("wydanie bez filmu")
        } catch (e: pl.virtualexchange.data.ApiError) { assertTrue(e.message!!.contains("silniku")) }
        v = s.action(bank, "ai_build", JSONObject().put("id", pid).put("prompt", "Kot Mruczek leci w kosmos"), 0.0)
        val built = v.getJSONObject("studio").getJSONArray("projects").getJSONObject(0)
        assertEquals("done", built.getJSONObject("ai").getString("status"))
        assertTrue(built.getString("script").startsWith(StudioAi.HEADER) && built.getString("script").contains("class Actor"))
        v = s.action(bank, "release", JSONObject().put("id", pid), 0.0)
        val r = v.getJSONObject("studio").getJSONArray("released").getJSONObject(0)
        assertTrue(r.getJSONObject("spec").getString("script").contains("\\\"studio\\\": \\\"Offline\\\""))
    }
}
