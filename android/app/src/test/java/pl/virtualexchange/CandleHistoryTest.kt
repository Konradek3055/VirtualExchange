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

class ProductionEconomyTest {
    private fun bd(s: String) = BigDecimal(s)

    private fun operatingCompany(now: () -> Long, advance: () -> Unit): Pair<OfflineMarket, String> {
        val market = OfflineMarket(seed = 5, wallClock = now)
        market.engine.grantAsset(market.playerId, "USD", bd("50000"))
        val id = market.foundPrivateCompany("Agro Test", "Test", "food", "sp_zoo", bd("40000"))
            .getString("business_id")
        repeat(60) { advance(); market.step() }   // formalności (umowa, bank, KRS) trwają kilkanaście godzin gry
        return Pair(market, id)
    }

    @Test fun foodChainProducesSellsAndKeepsMoneyConserved() {
        var now = 1_699_999_200_000L
        val (m, id) = operatingCompany({ now }) { now += OfflineMarket.HOUR_MS }
        m.buildFacility(id, "farm", 40.0, 100.0)
        m.completeTechForTest(id, "food")
        m.buildFacility(id, "food_plant", 300.0, 100.0)
        m.buildFacility(id, "store", 560.0, 100.0)
        m.linkFacilities(id, 1, 2)
        m.linkFacilities(id, 2, 3)
        m.manageCompanyStaff(id, "hire", 20)
        val before = m.economyTotal()
        repeat(48) { now += OfflineMarket.HOUR_MS / 4; m.step() }
        val view = m.productionView(id)
        val report = view.getJSONObject("network").getJSONObject("report")
        assertTrue(report.getJSONObject("2").getJSONObject("produced").getDouble("food") > 0.0)
        assertTrue(view.getString("last_revenue").toBigDecimal().signum() > 0)
        assertEquals(0, before.compareTo(m.economyTotal()))
        m.engine.checkInvariants()
    }

    @Test fun linksRejectIncompatibleAndCyclicConnections() {
        var now = 1_699_999_200_000L
        val (m, id) = operatingCompany({ now }) { now += OfflineMarket.HOUR_MS }
        m.buildFacility(id, "farm", 0.0, 0.0)
        m.buildFacility(id, "ore_mine", 0.0, 0.0)
        try { m.linkFacilities(id, 1, 2); org.junit.Assert.fail("rolnictwo nie dostarcza rudy") }
        catch (_: pl.virtualexchange.local.EngineError) { }
        try { m.linkFacilities(id, 1, 1); org.junit.Assert.fail("pętla") }
        catch (_: pl.virtualexchange.local.EngineError) { }
    }

    @Test fun cryptoFarmMintsCoinsIntoCompanyAccountAndSnapshotRestores() {
        var now = 1_699_999_200_000L
        val (m, id) = operatingCompany({ now }) { now += OfflineMarket.HOUR_MS }
        m.completeTechForTest(id, "crypto")
        m.buildFacility(id, "crypto_farm", 0.0, 0.0)
        repeat(12) { now += OfflineMarket.HOUR_MS / 4; m.step() }
        assertTrue(m.productionView(id).getString("coins").toBigDecimal().signum() > 0)
        m.engine.checkInvariants()
        val restored = OfflineMarket(seed = 9, restoredState = JSONObject(m.snapshot().toString()), wallClock = { now })
        assertEquals(1, restored.productionView(id).getJSONObject("network").getJSONArray("nodes").length())
    }
}

class SupplyChainTest {
    private fun bd(s: String) = BigDecimal(s)

    @Test fun giantsExistWithProductionAndSeedContracts() {
        var now = 1_699_999_200_000L
        val m = OfflineMarket(seed = 5, wallClock = { now })
        listOf("FERR", "SLCA", "LTHV", "FRMS", "NRVA").forEach { symbol ->
            val f = m.companyFundamentals(symbol)
            assertTrue(symbol, f.getBoolean("has_company"))
            assertTrue(symbol, f.getJSONArray("facilities").length() > 0)
        }
        // Formosa jest zależna od maszyn Lithova: aktywna umowa dostaw.
        val contracts = m.companyFundamentals("FRMS").getJSONArray("contracts")
        assertTrue((0 until contracts.length()).any { contracts.getJSONObject(it).getString("seller") == "LTHV" })
        val total = m.economyTotal()
        repeat(48) { now += OfflineMarket.HOUR_MS / 4; m.step() }
        assertEquals(0, total.compareTo(m.economyTotal()))
        m.engine.checkInvariants()
    }

    @Test fun playerContractDeliversAndPartnerRejectsBelowMarket() {
        var now = 1_699_999_200_000L
        val m = OfflineMarket(seed = 5, wallClock = { now })
        m.engine.grantAsset(m.playerId, "USD", bd("300000"))
        val id = m.foundPrivateCompany("Chip Test", "Test", "technology", "sp_zoo", bd("250000")).getString("business_id")
        repeat(60) { now += OfflineMarket.HOUR_MS; m.step() }
        m.completeTechForTest(id, "ai")
        m.buildFacility(id, "gpu_lab", 0.0, 0.0)
        m.manageCompanyStaff(id, "hire", 12)
        try {
            m.proposeContract(id, "FRMS", "wafers", "buy", 1.0, "1", 24)
            org.junit.Assert.fail("cena poniżej rynku powinna zostać odrzucona")
        } catch (_: pl.virtualexchange.local.EngineError) { }
        val price = m.commodityMarket().getJSONObject("wafers").getString("price")
        m.proposeContract(id, "FRMS", "wafers", "buy", 1.0, price, 24)
        val total = m.economyTotal()
        repeat(12) { now += OfflineMarket.HOUR_MS / 4; m.step() }
        val c = m.contractsView(id).getJSONArray("contracts").getJSONObject(0)
        assertTrue(c.getDouble("delivered_total") + c.getDouble("failed_total") > 0.0)
        assertEquals(0, total.compareTo(m.economyTotal()))
        val restored = OfflineMarket(seed = 2, restoredState = JSONObject(m.snapshot().toString()), wallClock = { now })
        assertEquals(1, restored.contractsView(id).getJSONArray("contracts").length())
    }
}

class MarketRealismTest {
    @Test fun liveMarketTradesContinuouslyWithRealCandles() {
        var now = 1_765_000_000_000L
        val m = OfflineMarket(seed = 31, wallClock = { now })
        val total = m.economyTotal()
        repeat(800) { now += 1500; m.step() }          // 20 minut prawdziwego czasu
        val bars = m.engine.candles("BTC", 60_000L, 30)
        assertEquals("każda minuta ma świecę", 20, bars.takeLast(20).zipWithNext().count { (a, b) -> b.bucketMs - a.bucketMs == 60_000L } + 1)
        assertTrue("świece mają knoty", bars.takeLast(20).count { it.high > it.low } >= 18)
        val stats = m.engine.stats24h("BTC", m.clockMs)
        assertTrue(stats.trades > 200)
        // Zegar giełdy = zegar telefonu (świece nie uciekają w przyszłość).
        assertTrue(bars.last().bucketMs <= now)
        assertEquals(0, total.compareTo(m.economyTotal()))
        m.engine.checkInvariants()
    }

    @Test fun oldAcceleratedSaveIsMigratedToRealTime() {
        var now = 1_765_000_000_000L
        val m = OfflineMarket(seed = 32, wallClock = { now })
        val snap = JSONObject(m.snapshot().toString()).put("marketVersion", 1)
        now += 60_000L
        val r = OfflineMarket(seed = 33, restoredState = snap, wallClock = { now })
        val bars = r.engine.candles("AAPL", 60_000L, 2000)
        assertTrue(bars.size > 100)
        assertTrue(bars.last().bucketMs <= now)
        r.engine.checkInvariants()
    }
}

class MiningTest {
    private fun bd(s: String) = BigDecimal(s)

    @Test fun rigMinesCoinsPaysPowerAndKeepsMoneyConstant() {
        var now = 1_765_000_000_000L
        val m = OfflineMarket(seed = 41, wallClock = { now })
        m.engine.grantAsset(m.playerId, "USD", bd("20000"))
        m.miningAction("location", JSONObject().put("location", "garage"))
        m.miningAction("buy", JSONObject().put("model", "rig6"))
        m.miningAction("buy", JSONObject().put("model", "nx3070").put("qty", 4))
        val total = m.economyTotal()
        val vxcBefore = m.engine.accounts[m.playerId]!!.bal("VXC").available
        repeat(400) { now += 1500; m.step() }
        val view = m.miningView()
        assertTrue(m.engine.accounts[m.playerId]!!.bal("VXC").available > vxcBefore)
        assertTrue(view.getDouble("power_cost_total") > 0.0)
        assertEquals(0, total.compareTo(m.economyTotal()))
        m.engine.checkInvariants()
        val restored = OfflineMarket(seed = 2, restoredState = JSONObject(m.snapshot().toString()), wallClock = { now })
        assertEquals(5, restored.miningView().getJSONArray("devices").length())
    }

    @Test fun asicTripsBreakerInSmallRoomAndGpuCannotMineBitcoin() {
        var now = 1_765_000_000_000L
        val m = OfflineMarket(seed = 42, wallClock = { now })
        m.engine.grantAsset(m.playerId, "USD", bd("20000"))
        m.miningAction("buy", JSONObject().put("model", "hf_s19"))
        repeat(4) { now += 1500; m.step() }
        assertTrue(m.miningView().getBoolean("tripped"))
        val rig = m.miningAction("buy", JSONObject().put("model", "rig6")).getJSONArray("devices")
        val rigId = (0 until rig.length()).map { rig.getJSONObject(it) }.first { it.getString("kind") == "rig" }.getInt("id")
        try {
            m.miningAction("coin", JSONObject().put("device", rigId).put("coin", "BTC"))
            org.junit.Assert.fail("karty nie powinny kopać SHA-256")
        } catch (_: pl.virtualexchange.local.EngineError) { }
    }
}

class TechTreeTest {
    private fun bd(s: String) = BigDecimal(s)

    @Test fun lockedFacilityNeedsResearchAndResearchTakesGameTime() {
        var now = 1_765_000_000_000L
        val m = OfflineMarket(seed = 51, wallClock = { now })
        m.engine.grantAsset(m.playerId, "USD", bd("100000"))
        val id = m.foundPrivateCompany("Huta Test", "Test", "industry", "sp_zoo", bd("60000")).getString("business_id")
        repeat(60) { now += OfflineMarket.HOUR_MS; m.step() }
        try {
            m.buildFacility(id, "smelter", 0.0, 0.0)
            org.junit.Assert.fail("huta wymaga Metalurgii")
        } catch (_: pl.virtualexchange.local.EngineError) { }
        m.buildFacility(id, "ore_mine", 0.0, 0.0)
        val total = m.economyTotal()
        val view = m.startResearch(id, "metal")
        assertEquals("metal", view.getString("active"))
        assertEquals(0, total.compareTo(m.economyTotal()))
        repeat(40) { now += 1500; m.step() }          // 40 × 15 min gry = 10 h > 8 h badań
        val after = m.techView(id)
        val metal = (0 until after.getJSONArray("nodes").length()).map { after.getJSONArray("nodes").getJSONObject(it) }.first { it.getString("id") == "metal" }
        assertEquals("done", metal.getString("status"))
        m.buildFacility(id, "smelter", 240.0, 0.0)
        val laid = m.layoutNetwork(id)
        assertTrue(laid.getJSONObject("network").getJSONArray("nodes").length() == 2)
    }
}
