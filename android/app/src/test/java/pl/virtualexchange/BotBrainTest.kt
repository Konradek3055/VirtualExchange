package pl.virtualexchange

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.virtualexchange.local.BotBrain

/** Mózg botów offline = serwer: 2304 przypadki z backend/app/bot_brain.py (tools/bot_brain_expected.py). */
class BotBrainTest {
    private val exp = JSONObject(javaClass.classLoader!!.getResource("bot_brain_expected.json")!!.readText())

    @Test fun decisionsAndReasonsMatchServer() {
        val cases = exp.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val persona = c.getInt("persona")
            val mood = if (c.isNull("mood")) null else c.getDouble("mood")
            val d = BotBrain.manage(persona, c.getDouble("last"), c.getDouble("avg"), 5.0, c.getDouble("weight"), c.getDouble("ref"),
                c.getDouble("trend"), mood)
            val what = "przypadek $i: $c"
            if (c.isNull("out")) assertNull(what, d)
            else {
                val o = c.getJSONObject("out")
                assertEquals(what, o.getString("reason"), d!!.reason)
                assertEquals(what, o.getString("text"), d.text)
                assertEquals(what, o.getDouble("fraction"), d.fraction, 1e-12)
            }
            assertEquals(what, c.getBoolean("allow"), BotBrain.allowBuy(persona, c.getDouble("weight")))
        }
    }

    @Test fun reconcileAndLimitOffsetMatchServer() {
        val rc = exp.getJSONArray("reconcile")
        for (i in 0 until rc.length()) {
            val c = rc.getJSONArray(i)
            val (avg, qty) = BotBrain.reconcile(c.getDouble(0), c.getDouble(1), c.getDouble(2), c.getDouble(3))
            assertEquals("reconcile $i", c.getDouble(4), avg, 1e-9); assertEquals("reconcile $i", c.getDouble(5), qty, 1e-12)
        }
        val of = exp.getJSONArray("offsets")
        for (i in 0 until of.length()) assertEquals(of.getJSONArray(i).getDouble(1), BotBrain.limitOffset(of.getJSONArray(i).getDouble(0)), 1e-15)
    }

    @Test fun averageCostMatchesServer() {
        val costs = exp.getJSONArray("costs")
        for (i in 0 until costs.length()) {
            val c = costs.getJSONArray(i)
            assertEquals(c.getDouble(5), BotBrain.updateCost(c.getDouble(0), c.getDouble(1), c.getString(2), c.getDouble(3), c.getDouble(4)), 1e-12)
        }
    }
}
