package pl.virtualexchange

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.local.AiBank
import pl.virtualexchange.local.AiLab
import pl.virtualexchange.local.MiningCatalog
import pl.virtualexchange.local.MiningDevice
import java.math.BigDecimal

/**
 * Serwerownia AI offline = ta sama logika co serwer. Oczekiwane wartości w resources/ai_lab_expected.json wygenerował
 * backend/app/ai_lab.py (tools/ai_lab_expected.py); po zmianie wzorów na serwerze trzeba je odświeżyć.
 */
class AiLabTest {
    private val exp = JSONObject(javaClass.classLoader!!.getResource("ai_lab_expected.json")!!.readText())

    private fun near(a: Double, b: Double, what: String) =
        assertTrue("$what: $a != $b", Math.abs(a - b) <= 1e-9 * Math.max(1.0, Math.abs(b)))

    private fun sameJson(expected: JSONObject, got: JSONObject, what: String) {
        assertEquals("$what: klucze", expected.keySet(), got.keySet())
        for (k in expected.keySet()) {
            val e = expected.get(k); val g = got.get(k)
            when {
                e is Number && g is Number -> near(g.toDouble(), e.toDouble(), "$what.$k")
                e is JSONArray -> assertEquals("$what.$k", e.toString(), (g as JSONArray).toString())
                else -> assertEquals("$what.$k", e, g)
            }
        }
    }

    private fun dev(id: Int, model: String, rig: Int = 0, cfg: Map<String, String>? = null, role: String = "train") =
        MiningDevice(id, model, rig = rig, role = role, cfg = cfg?.toMutableMap())

    private fun labWithFarm(): AiLab {
        val devices = mutableListOf(dev(1, "ws4"), dev(2, "nx4090", 1), dev(3, "nx4080", 1),
            dev(4, "srv4u8", cfg = mapOf("cpu" to "c16", "ram" to "r512", "net" to "e25", "disk" to "d30")))
        repeat(6) { devices.add(dev(5 + it, "nv_v80", 4)) }
        devices.add(dev(20, "hgx8", role = "serve"))
        repeat(8) { devices.add(dev(21 + it, "nv_h90", 20)) }
        return AiLab().also { it.hardware = { devices } }
    }

    @Test fun formulasMatchServer() {
        val pts = listOf(1e9 to 2e10, 7e9 to 1.4e11, 7e10 to 1.4e12)
        pts.forEachIndexed { i, (p, t) ->
            near(AiLab.loss(p, t), exp.getJSONArray("loss").getDouble(i), "loss")
            near(AiLab.score(AiLab.loss(p, t)), exp.getJSONArray("score").getDouble(i), "score")
        }
        near(AiLab.ftGain(3.0, 15.0, 2e9, 7e9), exp.getJSONArray("ft_gain").getDouble(0), "ft")
        near(AiLab.ftGain(0.0, 12.0, 5e8, 1e9), exp.getJSONArray("ft_gain").getDouble(1), "ft")
        val sh = AiLab.shares(listOf(80.0, 86.0, 91.0, 85.0, 85.5), listOf(0.3, 1.5, 8.0, 1.0, 1.2), listOf("n0", "n1", "n2", "p1", "p1"))
        sh.forEachIndexed { i, v -> near(v, exp.getJSONArray("shares").getDouble(i), "share $i") }
    }

    @Test fun hardwarePoolsAndEstimatesMatchServer() {
        val ai = labWithFarm()
        val s = ai.servers()
        val train = ai.pool(s.take(2), false)
        sameJson(exp.getJSONObject("pool_train"), train, "pool_train")
        sameJson(exp.getJSONObject("pool_train_fp8"), ai.pool(s.take(2), true), "pool_fp8")
        val serve = ai.pool(s.drop(2), false, serving = true)
        sameJson(exp.getJSONObject("pool_serve"), serve, "pool_serve")
        listOf(Triple(5e9, "full", false), Triple(5e10, "full", false), Triple(5e10, "full", true), Triple(8e10, "lora", false))
            .forEachIndexed { i, (p, m, o) ->
                val e = exp.getJSONArray("mem").getJSONArray(i)
                val (ok, why) = ai.trainMemoryOk(train, p, m, o)
                assertEquals("mem $i", e.getBoolean(0), ok); assertEquals("mem $i", e.getString(1), why)
            }
        listOf(7e9 to emptyList(), 7e10 to listOf("quant", "spec"), 5e11 to emptyList<String>()).forEachIndexed { i, (p, r) ->
            val e = exp.getJSONArray("serve_cap").getJSONArray(i)
            val (cap, why) = ai.serveCapacity(serve, p, r)
            near(cap, e.getDouble(0), "serve $i"); assertEquals("serve $i", e.getString(1), why)
        }
        sameJson(exp.getJSONObject("est_pre"),
            ai.estimatePretrain(JSONObject().put("params_b", 3).put("tokens_b", 60).put("dataset", "code"), train, listOf("data_filter", "moe")), "est_pre")
        ai.lab.put("models", JSONArray().put(JSONObject().put("id", 1).put("name", "M").put("params", 7e9).put("tokens", 1.4e11)
            .put("loss", 2.1).put("score", 80.0).put("skills", JSONObject().put("chat", 2.0).put("code", 0.0).put("business", 0.0))))
        ai.lab.put("research", JSONArray().put("rlhf"))
        sameJson(exp.getJSONObject("est_ft"), ai.estimateFinetune(JSONObject().put("base", 1).put("domain", "chat").put("method", "full")
            .put("tokens_b", 2).put("offload", true), train), "est_ft")
    }

    /** Pieniądze offline: gracz, gospodarstwa i gospodarka – suma się nie zmienia. Sprzęt jak w kopalni offline. */
    private class Bank(var player: BigDecimal, var hh: BigDecimal, var economy: BigDecimal = BigDecimal("100000")) : AiBank {
        val hw = mutableListOf<MiningDevice>()
        var seq = 0
        override fun cash() = player.toDouble()
        override fun pay(amount: BigDecimal, to: String) {
            player = player.subtract(amount); if (to == "households") hh = hh.add(amount) else economy = economy.add(amount)
        }
        override fun householdsCash() = hh
        override fun fromHouseholds(amount: BigDecimal) { hh = hh.subtract(amount); player = player.add(amount) }
        override fun sellToMarket(amount: BigDecimal): Boolean {
            if (amount > economy) return false
            economy = economy.subtract(amount); player = player.add(amount); return true
        }
        override fun devices() = hw
        override fun price(hw: MiningCatalog.Hardware) = hw.price
        override fun stock(hw: MiningCatalog.Hardware) = 10
        override fun buy(hw: MiningCatalog.Hardware, qty: Int, target: Int, storage: Boolean, extra: (MiningDevice) -> Unit) =
            (1..qty).map {
                pay(BigDecimal(hw.price.toString()), "economy")
                MiningDevice(++seq, hw.id, rig = if (hw.kind == "gpu") target else 0).also { d -> extra(d); this.hw.add(d) }
            }
        fun total() = player.add(hh).add(economy)
    }

    @Test fun fullGameOfflineTrainsDeploysEarnsAndConservesMoney() {
        val bank = Bank(BigDecimal("200000"), BigDecimal("500000"))
        val total = bank.total()
        val ai = AiLab().also { it.hardware = { bank.hw } }
        var v = ai.action(bank, "location", JSONObject().put("location", "colo"), 0.0, "d1")
        v = ai.action(bank, "buy_server", JSONObject().put("model", "srv4u8"), 0.0, "d1")
        val sid = v.getJSONArray("servers").getJSONObject(0).getInt("id")
        ai.action(bank, "buy_cards", JSONObject().put("model", "nv_v80").put("qty", 4).put("server", sid), 0.0, "d1")
        ai.action(bank, "license", JSONObject().put("open", "open1b"), 0.0, "d1")
        v = ai.action(bank, "train", JSONObject().put("name", "Mój model").put("params_b", 1).put("tokens_b", 20).put("dataset", "web"), 0.0, "d1")
        assertTrue(v.getJSONObject("job").getDouble("hours_left") > 0)
        var t = 0.0
        while (!ai.lab.isNull("job") && t < 2000) { t += 1.0; ai.step(bank, 1.0, t * 60, "h$t") }
        val trained = ai.lab.getJSONArray("models").getJSONObject(0)
        assertEquals("Mój model", trained.getString("name"))
        // Przełączenie serwera na serwowanie i udostępnienie: klienci płacą z kasy gospodarstw.
        ai.action(bank, "role", JSONObject().put("server", sid).put("role", "serve"), t * 60, "s")
        ai.action(bank, "deploy", JSONObject().put("model", trained.getInt("id")).put("price", 0.5), t * 60, "s")
        val before = bank.player
        repeat(24) { t += 1.0; ai.step(bank, 1.0, t * 60, "s$t") }
        assertTrue("przychód z API", ai.lab.getDouble("revenue_total") > 0)
        assertTrue("rachunki za prąd", ai.lab.getJSONObject("dc").getDouble("power_cost_total") > 0)
        assertEquals("pieniądz się nie tworzy ani nie znika", 0, total.compareTo(bank.total()))
        assertTrue(bank.player != before)
        // Błędna operacja niczego nie zmienia.
        val snap = ai.toJson().toString()
        try { ai.action(bank, "buy_cards", JSONObject().put("model", "nv_h90").put("qty", 1).put("server", sid), t * 60, "x") } catch (_: Exception) {}
        assertTrue("stan bez zmian", JSONObject(snap).similar(JSONObject(ai.toJson().toString())))
        // Widok ma te same klucze co serwer.
        assertEquals(setOf("dc", "locations", "servers", "storage_cards", "cards_in_rigs", "in_transit", "shop", "train_pool", "serve_pool",
            "job", "models", "open_models", "datasets", "ft_data", "segments", "research", "market", "assist", "revenue_total",
            "last_hour", "events", "cash", "limits"), ai.view(bank, t * 60).keySet())
    }
}
