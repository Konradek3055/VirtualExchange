package pl.virtualexchange

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import pl.virtualexchange.local.Compute

/** Farma obliczeń i hosting offline liczą to samo co serwer (wzorzec: tools/compute_expected.py). */
class ComputeTest {
    private val expected = JSONObject(javaClass.classLoader!!.getResource("compute_expected.json")!!.readText())

    @Test fun offersMatchServer() {
        val all = expected.getJSONArray("offers")
        for (i in 0 until all.length()) {
            val c = all.getJSONObject(i)
            val mine = Compute.offersFor(c.getLong("seed"), c.getLong("slot"), c.getLong("cap"))
            val want = c.getJSONArray("offers")
            assertEquals(want.length(), mine.size)
            for (k in 0 until want.length()) {
                val w = want.getJSONObject(k); val m = mine[k]
                listOf("id", "core_hours", "hours", "reward_cents", "penalty_cents").forEach { f -> assertEquals("$i/$k $f", w.getLong(f), m.getLong(f)) }
                listOf("kind", "title", "client").forEach { f -> assertEquals(w.getString(f), m.getString(f)) }
            }
        }
    }

    @Test fun hostingMatchesServer() {
        val all = expected.getJSONArray("hosting")
        for (i in 0 until all.length()) {
            val c = all.getJSONObject(i)
            val st = Compute.newState()
            st.getJSONObject("hosting").put("plan_cents", c.getInt("price"))
            val ups = c.getJSONArray("ups"); val steps = c.getJSONArray("steps")
            for (k in 0 until ups.length()) {
                val cents = Compute.hostingHour(st, if (k % 7 != 0) 128.0 else 96.0, ups.getBoolean(k), if (k % 3 != 0) 1.0 else 0.5)
                val w = steps.getJSONObject(k)
                assertEquals("$i/$k cents", w.getLong("cents"), cents)
                assertEquals(w.getDouble("occupied"), st.getJSONObject("hosting").getDouble("occupied"), 1e-9)
                assertEquals(w.getDouble("reputation"), st.getJSONObject("hosting").getDouble("reputation"), 1e-9)
            }
        }
    }

    @Test fun workMatchesServer() {
        val w = expected.getJSONObject("work")
        val st = Compute.newState()
        Compute.refreshOffers(st, 5, 0.0, 128)
        val offers = st.getJSONArray("offers")
        val ids = (0 until 3).map { offers.getJSONObject(it).getLong("id") }
        ids.forEach { Compute.accept(st, it, 0.0) }
        val steps = w.getJSONArray("steps")
        for (i in 0 until steps.length()) {
            val (done, failed) = Compute.work(st, 128.0 * 0.9, (i + 1) * 60.0)
            val s = steps.getJSONObject(i)
            assertEquals(s.getJSONArray("done").toString(), org.json.JSONArray(done.map { it.getLong("id") }).toString())
            assertEquals(s.getJSONArray("failed").toString(), org.json.JSONArray(failed.map { it.getLong("id") }).toString())
        }
        assertEquals(w.getLong("earned"), st.getLong("earned_cents"))
        assertEquals(w.getInt("done"), st.getInt("done"))
    }
}
