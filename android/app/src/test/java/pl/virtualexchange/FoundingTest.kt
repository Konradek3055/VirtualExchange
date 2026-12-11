package pl.virtualexchange

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.local.Founding
import java.math.BigDecimal

/** Zakładanie firmy offline = serwer: wnioski, podglądy, 11 firm z 5 krajów × 330 h gry z decyzjami (tools/founding_expected.py). */
class FoundingTest {
    private val exp = JSONObject(javaClass.classLoader!!.getResource("founding_expected.json")!!.readText())
    private val taken = exp.getJSONArray("taken").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }

    private fun same(what: String, expected: Any, actual: Any) {
        val ok = when (expected) {
            is JSONObject -> expected.similar(actual)
            is JSONArray -> expected.similar(actual)
            else -> expected.toString() == actual.toString()
        }
        assertTrue("$what\n oczekiwane: $expected\n jest:       $actual", ok)
    }

    private fun result(block: () -> Any): JSONObject = try { JSONObject().put("ok", block()) }
        catch (e: Founding.Error) { JSONObject().put("error", e.message) }

    @Test fun validationMatchesServer() {
        val cases = exp.getJSONArray("validate")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            same("wniosek $i: ${c.getJSONObject("body")}", c.getJSONObject("out"),
                result { Founding.validate(c.getJSONObject("body"), taken).toJson() })
        }
    }

    @Test fun previewsOptionsNamesAndZusMatchServer() {
        val p = exp.getJSONArray("previews")
        for (i in 0 until p.length()) {
            val pair = p.getJSONArray(i)
            val app = Founding.validate(pair.getJSONObject(0), taken)
            same("podgląd $i", pair.getJSONObject(1), Founding.preview(app))
        }
        same("opcje", exp.getJSONObject("options"), Founding.options())
        val n = exp.getJSONArray("names")
        for (i in 0 until n.length()) assertEquals(n.getJSONArray(i).getString(1), Founding.normalizeName(n.getJSONArray(i).getString(0)))
        val z = exp.getJSONArray("zus")
        for (i in 0 until z.length()) {
            val r = z.getJSONArray(i)
            assertEquals("składka $r", r.getString(3), Founding.insuranceHour(r.getString(0), r.getString(1), r.getInt(2)).toPlainString())
        }
    }

    @Test fun countryComparisonMatchesServer() {
        val c = exp.getJSONArray("compares")
        for (i in 0 until c.length()) {
            val e = c.getJSONObject(i)
            same("porównanie $i: ${e.getJSONObject("body")}", e.getJSONObject("out"), result { Founding.compare(e.getJSONObject("body")) })
        }
    }

    @Test fun legacyCompaniesMatchServer() {
        val l = exp.getJSONArray("legacy")
        for (i in 0 until l.length()) {
            val c = l.getJSONObject(i)
            val st = JSONObject(c.getJSONObject("before").toString())
            Founding.ensure(st)
            same("dawna firma $i", c.getJSONObject("ensured"), st)
            same("widok $i", c.getJSONObject("view"), Founding.view(st))
            Founding.onConverted(st)
            same("przekształcenie $i", c.getJSONObject("converted"), st)
        }
    }

    @Test fun fiveCompaniesThroughRegistrationTaxesAndDecisionsMatchServer() {
        val sims = exp.getJSONArray("sims")
        for (i in 0 until sims.length()) {
            val sim = sims.getJSONObject(i)
            val app = Founding.validate(sim.getJSONObject("app"), taken)
            val out = sim.getJSONObject("out")
            val ops = sim.getJSONObject("ops")
            val st = JSONObject().put("name", app.name).put("description", app.description).put("sector", app.sector)
                .put("country", app.country)
                .put("legal_form", app.legalForm).put("stage", "REGISTERING").put("employees", if (i == 3) 5 else 1)
                .put("reputation", 50.0).put("operating_hours", 0).put("cash", "1000")
            val init = Founding.init(app)
            init.keys().forEach { st.put(it, init.get(it)) }
            same("firma $i: start", out.getJSONObject("init"), st)
            val hours = out.getJSONArray("hours")
            for (h in 0 until hours.length()) {
                val e = hours.getJSONObject(h)
                val what = "firma $i (${app.name}), godzina $h"
                val got = JSONArray()
                ops.optJSONArray(h.toString())?.let { list ->
                    for (k in 0 until list.length()) {
                        val o = list.getJSONObject(k)
                        if (o.getString("op") == "withdraw_tax") {
                            got.put(JSONObject().put("ok", Founding.withdrawTax(st, BigDecimal(o.getJSONObject("body").getString("amount"))).toPlainString()))
                        } else got.put(result { Founding.act(st, o.getString("op"), o.getJSONObject("body")).toPlainString() })
                    }
                }
                same("$what: decyzje", e.getJSONArray("ops"), got)
                same("$what: kara", e.getString("fine"), Founding.hour(st).toPlainString())
                if (st.getString("stage") == "OPERATING") {
                    st.put("operating_hours", st.getInt("operating_hours") + 1)
                    val (rev, expn, cash) = moneySeq(i, h)
                    val (rent, zus) = Founding.fixedHour(st)
                    same("$what: koszty stałe", e.getJSONArray("fixed"), JSONArray().put(rent.toPlainString()).put(zus.toPlainString()))
                    same("$what: podatek", e.getString("pay"), Founding.taxHour(st, rev, expn.add(rent).add(zus), cash).toPlainString())
                }
                assertEquals("$what: czas rejestracji", e.getInt("eta"), Founding.registrationHoursLeft(st))
                e.optJSONObject("view")?.let { same("$what: widok", it, Founding.view(st)) }
            }
            same("firma $i: stan końcowy", out.getJSONObject("final"), st)
        }
    }

    private fun moneySeq(i: Int, h: Int): Triple<BigDecimal, BigDecimal, BigDecimal> {
        val rev = BigDecimal(((h * 37 + i * 11) % 90 + (if (h in 30 until 54) 0 else 40)).toString())
        val exp = BigDecimal(((h * 13 + i * 7) % 60 + 20).toString())
        val cash = if (h in 60 until 100) BigDecimal("0") else BigDecimal((500 + h).toString())
        return Triple(rev, exp, cash)
    }
}
