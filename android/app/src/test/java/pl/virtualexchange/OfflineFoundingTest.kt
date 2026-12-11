package pl.virtualexchange

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.data.ApiError
import pl.virtualexchange.local.LocalApi
import pl.virtualexchange.local.OfflineMarket
import java.math.BigDecimal

/** Zakładanie firmy w grze offline tą samą drogą co aplikacja (LocalApi → OfflineMarket → Founding). */
class OfflineFoundingTest {
    private fun get(m: OfflineMarket, path: String) = JSONObject(LocalApi.handle(m, "GET", path, null))
    private fun post(m: OfflineMarket, path: String, body: JSONObject) = JSONObject(LocalApi.handle(m, "POST", path, body))
    private fun err(block: () -> Unit): String = try { block(); "" } catch (e: ApiError) { e.message ?: "" }
    private fun company(m: OfflineMarket, id: String) = get(m, "companies/$id/development")

    @Test fun founderGoesThroughFormalitiesTaxesAndWithdrawal() {
        val m = OfflineMarket(11)
        m.devGrant(BigDecimal("50000"))
        val total = m.economyTotal()
        val usd0 = m.engine.accounts.getValue(m.playerId).bal("USD").available
        val options = get(m, "founding/options")
        assertEquals(15, options.getJSONArray("countries").length())
        assertEquals(4, options.getJSONArray("countries").getJSONObject(0).getJSONArray("seats").length())
        val body = JSONObject().put("name", "Krótka Sp").put("description", "IT").put("sector", "technology")
            .put("legal_form", "sp_zoo").put("capital", "8000").put("seat", "sse").put("premises", "hala").put("contract", "s24")
        val preview = post(m, "founding/preview", body)
        assertEquals("348.00", preview.getString("fees"))
        assertTrue(preview.toString(), preview.getJSONArray("warnings").toString().contains("wezwie"))
        assertTrue(err { post(m, "companies/private", JSONObject(body.toString()).put("seat", "księżyc")) }.contains("siedziba"))

        val id = post(m, "companies/private", body).getString("business_id")
        assertEquals(0, usd0.subtract(BigDecimal("8348.00")).compareTo(m.engine.accounts.getValue(m.playerId).bal("USD").available))
        m.devAdvance(10.0)
        var c = company(m, id)
        assertEquals("REGISTERING", c.getString("stage"))
        assertEquals("notice", c.getJSONArray("obligations").getJSONObject(2).getString("status"))
        assertTrue(err { post(m, "companies/$id/amend", JSONObject().put("description", "krótko")) }.contains("40"))
        post(m, "companies/$id/amend", JSONObject().put("description", "Projektowanie i produkcja układów scalonych dla przemysłu"))
        m.devAdvance(4.0)
        c = company(m, id)
        assertEquals(c.toString(), "OPERATING", c.getString("stage"))
        assertTrue(c.getJSONArray("ipo_blockers").toString().contains("CRBR"))
        assertEquals(200, c.getInt("max_employees"))
        post(m, "companies/$id/submit", JSONObject().put("step", "crbr"))
        m.devAdvance(30.0)
        c = company(m, id)
        assertEquals(0, c.getJSONArray("ipo_blockers").length())
        assertTrue(c.toString(), c.getString("tax_paid_total").toBigDecimal().signum() >= 0 && c.getInt("tax_next_in") in 1..24)
        assertTrue(c.toString(), c.getString("rent_paid_total").toBigDecimal().signum() > 0)

        val before = m.engine.accounts.getValue(m.playerId).bal("USD").available
        post(m, "companies/$id/withdraw", JSONObject().put("amount", "1000"))
        assertEquals(0, before.add(BigDecimal("810")).compareTo(m.engine.accounts.getValue(m.playerId).bal("USD").available))
        assertTrue(err { post(m, "companies/$id/withdraw", JSONObject().put("amount", "99999999")) }.contains("Za mało"))
        assertTrue(err { post(m, "companies/$id/premises", JSONObject().put("premises", "dom")) }.contains("nie pasuje"))
        assertEquals("pieniądz w gospodarce offline się zgadza", 0, total.compareTo(m.economyTotal()))
        m.engine.checkInvariants()

        // Zapis gry: formalności i księga podatkowa wracają bez zmian.
        val restored = OfflineMarket(restoredState = m.snapshot())
        assertTrue(company(restored, id).similar(company(m, id)))
    }

    @Test fun foreignCountriesFollowTheirOwnLaw() {
        val m = OfflineMarket(9)
        m.devGrant(BigDecimal("100000"))
        // Estonia: OÜ bez podatku od zatrzymanego zysku, 22% przy wypłacie; bez rejestru beneficjentów po starcie.
        val ee = post(m, "companies/private", JSONObject().put("name", "Tallinn Data").put("sector", "technology")
            .put("legal_form", "sp_zoo").put("capital", "9000").put("country", "ee")).getString("business_id")
        // Niemcy: GmbH przez notariusza, Transparenzregister po wpisie.
        val de = post(m, "companies/private", JSONObject().put("name", "Rhein Werk").put("sector", "industry")
            .put("legal_form", "sp_zoo").put("capital", "12000").put("country", "de").put("premises", "hala")).getString("business_id")
        assertTrue(err { post(m, "companies/private", JSONObject().put("name", "Rhein Werk").put("sector", "industry")
            .put("legal_form", "sp_zoo").put("capital", "12000").put("country", "de").put("premises", "hala")) }.contains("rejestrze"))
        m.devAdvance(30.0)
        val e = company(m, ee)
        assertEquals(e.toString(), "OPERATING", e.getString("stage"))
        assertEquals("0.22", e.getString("withdraw_tax_rate"))
        assertEquals("0", e.getString("tax_last"))
        val g = company(m, de)
        assertEquals("OPERATING", g.getString("stage"))
        assertEquals("1.6", g.getString("wage_mult"))                        // niemieckie płace przy dużym mieście
        assertTrue(g.getJSONArray("ipo_blockers").toString().contains("Transparenzregister"))
        val before = m.engine.accounts.getValue(m.playerId).bal("USD").available
        post(m, "companies/$ee/withdraw", JSONObject().put("amount", "1000"))
        assertEquals(0, before.add(BigDecimal("780")).compareTo(m.engine.accounts.getValue(m.playerId).bal("USD").available))
        m.engine.checkInvariants()
    }

    @Test fun jdgHomeOfficeCapsStaffAndBotsHandleCrbr() {
        val m = OfflineMarket(5)
        m.devGrant(BigDecimal("20000"))
        val id = post(m, "companies/private", JSONObject().put("name", "Dom Kodu").put("sector", "technology")
            .put("legal_form", "jdg").put("capital", "3000").put("premises", "dom").put("tax_form", "ryczalt")).getString("business_id")
        m.devAdvance(4.0)
        var c = company(m, id)
        assertEquals("OPERATING", c.getString("stage"))
        assertEquals("0.00", c.getString("rent_hour"))
        assertEquals("0.35", c.getString("insurance_hour"))
        assertEquals("ZUS", c.getString("insurance_label"))
        post(m, "companies/$id/staff", JSONObject().put("action", "hire").put("count", 2))
        assertTrue(err { post(m, "companies/$id/staff", JSONObject().put("action", "hire").put("count", 1)) }.contains("mieści 3"))
        c = post(m, "companies/$id/premises", JSONObject().put("premises", "biuro"))
        assertEquals(40, c.getInt("max_employees"))
        assertTrue(err { post(m, "companies/$id/tax_form", JSONObject().put("tax_form", "cit")) }.contains("opodatkowania"))
        // Przekształcenie w spółkę wymaga kapitału zakładowego kraju (Polska: 5000 + opłata 1200).
        assertTrue(err { post(m, "companies/$id/convert", JSONObject()) }.contains("6200"))
        // Boty zakładające firmy offline przechodzą te same formalności i pilnują CRBR.
        m.devAdvance(168.0)
        val rows = m.snapshot().getJSONObject("privateBusinesses")
        var botCompanies = 0
        for (key in rows.keys()) {
            val st = rows.getJSONObject(key)
            if (st.optInt("owner_id") == m.playerId) continue
            botCompanies++
            assertEquals(st.toString(), "0", st.optString("fines_total", "0"))
            assertTrue(st.optJSONArray("formalities")?.toString() ?: "", st.optString("stage") != "OPERATING" ||
                st.getJSONArray("formalities").toString().contains("\"crbr\""))
        }
        assertTrue("boty powinny zakładać firmy", botCompanies >= 1)
    }
}
