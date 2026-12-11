package pl.virtualexchange

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.local.LocalApi
import pl.virtualexchange.local.OfflineMarket

/** Serwerownia AI w prawdziwej grze offline: ta sama droga co aplikacja (OfflineMarket → LocalApi → /ai). */
class OfflineAiTest {
    private fun get(m: OfflineMarket, path: String) = JSONObject(LocalApi.handle(m, "GET", path, null))
    private fun post(m: OfflineMarket, path: String, body: JSONObject) = JSONObject(LocalApi.handle(m, "POST", path, body))

    @Test fun aiLabWorksOfflineAndSurvivesSave() {
        val m = OfflineMarket(7)
        m.devGrant(java.math.BigDecimal("100000"))
        val total = m.economyTotal()
        val v0 = get(m, "ai")
        assertTrue(v0.toString(), v0.has("servers") && v0.has("shop") && v0.has("market"))
        val v1 = post(m, "ai/buy_server", JSONObject().put("model", "ws4"))
        val sid = v1.getJSONArray("servers").getJSONObject(0).getInt("id")
        post(m, "ai/buy_cards", JSONObject().put("model", "nx4090").put("qty", 2).put("server", sid))
        post(m, "ai/license", JSONObject().put("open", "open1b"))
        val v2 = post(m, "ai/train", JSONObject().put("name", "Test").put("params_b", 0.1).put("tokens_b", 2).put("dataset", "web"))
        assertTrue(v2.toString(), !v2.isNull("job"))
        m.devAdvance(24.0)
        assertEquals("pieniądz w gospodarce offline się zgadza", 0, total.compareTo(m.economyTotal()))
        m.engine.checkInvariants()
        // Zapis i wczytanie gry: serwerownia wraca w tym samym stanie.
        val restored = OfflineMarket(restoredState = m.snapshot())
        val v3 = get(restored, "ai")
        assertEquals(1, v3.getJSONArray("servers").length())
        assertEquals(2, v3.getJSONArray("servers").getJSONObject(0).getJSONArray("cards").length())
        assertTrue(v3.getJSONArray("models").length() >= 1)
        // Błąd operacji: ApiError z opisem (ekran pokazuje komunikat), stan bez zmian.
        val err = try { LocalApi.handle(m, "POST", "ai/buy_server", JSONObject().put("model", "nie_ma")); "" }
            catch (e: pl.virtualexchange.data.ApiError) { e.message ?: "" }
        assertTrue(err, err.contains("Nieznany serwer"))
    }

    @Test fun hardwareIsSharedWithMiningLikeOnServer() {
        val m = OfflineMarket(9)
        m.devGrant(java.math.BigDecimal("200000"))
        val total = m.economyTotal()
        val sid = post(m, "ai/buy_server", JSONObject().put("model", "ws4")).getJSONArray("servers").getJSONObject(0).getInt("id")
        post(m, "ai/buy_cards", JSONObject().put("model", "nx4090").put("qty", 1).put("server", sid))
        val v = post(m, "ai/buy_cards", JSONObject().put("model", "nx3070").put("qty", 1))       // bez serwera: do magazynu
        val stored = v.getJSONArray("storage_cards").getJSONObject(0).getInt("id")
        val mine = get(m, "mining").getJSONArray("devices")
        val ids = (0 until mine.length()).map { mine.getJSONObject(it).getInt("id") }
        assertTrue("karta z magazynu widoczna w kopalni", stored in ids)
        assertTrue("serwer i jego karty – tylko w serwerowni", sid !in ids && ids.size == 1)
        val refused = try { LocalApi.handle(m, "POST", "mining/sell", JSONObject().put("device", sid)); "" }
            catch (e: pl.virtualexchange.data.ApiError) { e.message ?: "" }
        assertTrue(refused, refused.contains("Serwerowni AI"))
        val sxm = try { LocalApi.handle(m, "POST", "ai/buy_cards", JSONObject().put("model", "nv_h90").put("qty", 1).put("server", sid)); "" }
            catch (e: pl.virtualexchange.data.ApiError) { e.message ?: "" }
        assertTrue(sxm, sxm.contains("SXM"))
        // Karta z magazynu kopalni do serwera.
        val after = post(m, "ai/install", JSONObject().put("card", stored).put("server", sid))
        assertEquals(2, after.getJSONArray("servers").getJSONObject(0).getJSONArray("cards").length())
        assertEquals(0, total.compareTo(m.economyTotal()))
    }

    @Test fun yesterdaysSeparateAiStoreMovesIntoMining() {
        val m = OfflineMarket(11)
        val snap = m.snapshot()
        val legacy = JSONObject().put("seq", 3).put("devices", org.json.JSONArray()
            .put(JSONObject().put("id", 1).put("model", "ws4").put("rig", 0).put("role", "serve")
                .put("cfg", JSONObject().put("cpu", "c64").put("ram", "r128").put("net", "e25").put("disk", "d4")))
            .put(JSONObject().put("id", 2).put("model", "nx4090").put("rig", 1))
            .put(JSONObject().put("id", 3).put("model", "nx3080").put("rig", 0)))
        snap.put("ai_lab", JSONObject().put("lab", snap.optJSONObject("ai_lab")?.optJSONObject("lab") ?: JSONObject()).put("farm", legacy))
        val restored = OfflineMarket(restoredState = snap)
        val v = get(restored, "ai")
        val srv = v.getJSONArray("servers").getJSONObject(0)
        assertEquals("serve", srv.getString("role"))
        assertEquals("c64", srv.getJSONObject("cfg").getString("cpu"))
        assertEquals(1, srv.getJSONArray("cards").length())
        assertEquals(1, v.getJSONArray("storage_cards").length())
        // Po ponownym zapisie stary magazyn znika – sprzęt jest już tylko w kopalni.
        val again = OfflineMarket(restoredState = restored.snapshot())
        assertEquals(1, get(again, "ai").getJSONArray("servers").length())
    }
}
