package pl.virtualexchange

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.data.ApiError
import pl.virtualexchange.local.LocalApi
import pl.virtualexchange.local.OfflineMarket
import java.math.BigDecimal

/** Serwery CPU offline: zakup od Coretexu i Memory, zlecenia, hosting, łańcuch dostaw – pieniądz się zgadza. */
class OfflineComputeTest {
    private fun get(m: OfflineMarket, path: String) = JSONObject(LocalApi.handle(m, "GET", path, null))
    private fun post(m: OfflineMarket, path: String, body: JSONObject) = JSONObject(LocalApi.handle(m, "POST", path, body))
    private fun err(block: () -> Unit): String = try { block(); "" } catch (e: ApiError) { e.message ?: "" }

    @Test fun cpuServerDoesJobsAndHosting() {
        val m = OfflineMarket(21)
        m.devGrant(BigDecimal("30000"))
        val total = m.economyTotal()
        var v = get(m, "mining")
        val chain = v.getJSONObject("shop_info").getJSONArray("chain")
        val symbols = (0 until chain.length()).map { chain.getJSONObject(it).getString("symbol") }
        assertTrue(symbols.toString(), symbols.containsAll(listOf("LTHV", "FRMS", "NRVA", "CRTX", "MMRA")))
        val shop = v.getJSONArray("shop")
        assertTrue((0 until shop.length()).any { shop.getJSONObject(it).getString("kind") == "cpu" })

        v = post(m, "mining/buy", JSONObject().put("model", "cpu2u"))
        val devices = v.getJSONArray("devices")
        val server = (0 until devices.length()).map { devices.getJSONObject(it) }.first { it.getString("kind") == "cpu" }
        val compute = v.getJSONObject("compute")
        assertEquals(128, compute.getJSONObject("cores").getInt("compute"))
        val offers = compute.getJSONArray("offers")
        assertEquals(5, offers.length())
        val job = (0 until offers.length()).map { offers.getJSONObject(it) }.minByOrNull { it.getLong("core_hours") }!!
        post(m, "mining/job_accept", JSONObject().put("id", job.getLong("id")))
        assertTrue(err { post(m, "mining/coin", JSONObject().put("device", server.getInt("id")).put("coin", "VXC")) }.contains("nie kopie"))
        m.devAdvance(job.getLong("core_hours") / 128.0 + 3.0)
        v = get(m, "mining")
        assertEquals(v.getJSONObject("compute").toString(), 1, v.getJSONObject("compute").getInt("done"))
        assertEquals(job.getDouble("reward"), v.getJSONObject("compute").getDouble("earned"), 0.001)

        post(m, "mining/cpu_role", JSONObject().put("device", server.getInt("id")).put("role", "hosting"))
        m.devAdvance(12.0)
        val hosting = get(m, "mining").getJSONObject("compute").getJSONObject("hosting")
        assertEquals(32, hosting.getInt("plans"))
        assertTrue(hosting.toString(), hosting.getDouble("occupied") > 0 && hosting.getDouble("earned") > 0)
        assertTrue(err { post(m, "mining/hosting_price", JSONObject().put("price", 99)) }.contains("Cena"))
        assertEquals("pieniądz w gospodarce offline się zgadza", 0, total.compareTo(m.economyTotal()))
        m.engine.checkInvariants()
    }
}
