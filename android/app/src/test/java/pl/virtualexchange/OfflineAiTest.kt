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
}
