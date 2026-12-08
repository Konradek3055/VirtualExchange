package pl.virtualexchange

import java.math.BigDecimal
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.local.LocalEngine
import pl.virtualexchange.local.OfflineMarket

class CandleHistoryTest {
    private fun bd(s: String) = BigDecimal(s)
    private val start = 1_699_999_200_000L   // pełna godzina UTC

    /** Silnik z jedną transakcją co 10 minut przez [hours] godzin, cena rośnie o 1 USD. */
    private fun tradedEngine(hours: Int): LocalEngine {
        var now = start
        val e = LocalEngine { now }
        val seller = e.createAccount("seller", false, BigDecimal.ZERO).id
        val buyer = e.createAccount("buyer", false, bd("1000000")).id
        e.createAsset(seller, "ABC", "Abc", "", bd("10000"))
        for (i in 0 until hours * 6) {
            val price = BigDecimal(100 + i)
            e.placeOrder(seller, "ABC", "sell", "limit", bd("1"), price)
            e.placeOrder(buyer, "ABC", "buy", "limit", bd("1"), price)
            now += 10 * 60_000L
        }
        return e
    }

    @Test fun hourlyCandlesAggregateMinuteHistory() {
        val e = tradedEngine(3)
        val hourly = e.candles("ABC", LocalEngine.HOUR_MS, 100)
        assertEquals(3, hourly.size)
        assertEquals(0, hourly[0].open.compareTo(bd("100")))
        assertEquals(0, hourly[0].close.compareTo(bd("105")))
        assertEquals(0, hourly[0].volume.compareTo(bd("6")))
        assertEquals(0, hourly[2].high.compareTo(bd("117")))
    }

    @Test fun candlesSurviveTradeListPruning() {
        val e = tradedEngine(5)
        e.trades.clear()   // przycinanie historii transakcji nie może kasować wykresu
        assertEquals(5, e.candles("ABC", LocalEngine.HOUR_MS, 100).size)
        assertEquals(30, e.candles("ABC", 60_000L, 100).size)
        assertEquals(20, e.candles("ABC", 15 * 60_000L, 100).size)
    }

    @Test fun snapshotRestoresCandleHistory() {
        val e = tradedEngine(4)
        e.trades.clear()
        val restored = LocalEngine()
        restored.restore(JSONObject(e.snapshot().toString()))
        assertEquals(4, restored.candles("ABC", LocalEngine.HOUR_MS, 100).size)
        assertEquals(0, restored.candles("ABC", LocalEngine.HOUR_MS, 100).last().close
            .compareTo(e.candles("ABC", LocalEngine.HOUR_MS, 100).last().close))
    }

    @Test fun legacySnapshotWithoutCandlesIsRebuiltFromTrades() {
        val e = tradedEngine(2)
        val legacy = JSONObject(e.snapshot().toString())
        legacy.remove("candles")
        val restored = LocalEngine()
        restored.restore(legacy)
        assertEquals(2, restored.candles("ABC", LocalEngine.HOUR_MS, 100).size)
    }

    @Test fun householdsSpendIncomeSoCompaniesEarnRevenue() {
        var now = start
        val market = OfflineMarket(seed = 211, wallClock = { now })
        val asset = market.engine.createUserAsset(market.playerId, "NOVA", "Nova Systems", "Test company", bd("1000000"))
        market.registerCreatedCompany(asset)
        market.fundCompany("NOVA", "2000")
        market.manageCompanyStaff("NOVA", "hire", 5)   // koszty rekrutacji trafiają do gospodarstw domowych
        val totalBefore = market.economyTotal()
        repeat(6) {
            now += OfflineMarket.HOUR_MS
            market.step()
        }
        val revenue = market.getCompanyDevelopment("NOVA").getString("revenue_total").toBigDecimal()
        assertTrue("firma powinna mieć przychód ze sprzedaży", revenue.signum() > 0)
        assertEquals(0, totalBefore.compareTo(market.economyTotal()))
        market.engine.checkInvariants()
    }
}
