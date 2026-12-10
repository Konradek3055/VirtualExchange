package pl.virtualexchange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import pl.virtualexchange.data.MarketSocket
import pl.virtualexchange.data.RefreshPlanner
import pl.virtualexchange.data.RefreshPlanner.Part
import pl.virtualexchange.data.Signals
import pl.virtualexchange.data.SocketMessage

/** Etap 4: protokół gniazda v2 i planista ze zdarzeniami konta. */
class MarketSocketTest {
    @Test fun parsesServerMessages() {
        assertEquals(SocketMessage.Hello, MarketSocket.parse("""{"type":"hello","v":2}"""))
        // Stary serwer potraktował /ws/v2 jak instrument „V2” – powrót do /ws/market.
        assertEquals(SocketMessage.Legacy, MarketSocket.parse("""{"type":"connected","symbol":"V2"}"""))
        assertEquals(SocketMessage.Emit(listOf("AAPL")), MarketSocket.parse("""{"type":"update","symbol":"AAPL"}"""))
        assertEquals(SocketMessage.Emit(listOf(Signals.ANY)), MarketSocket.parse("""{"type":"market","symbols":["A","B"]}"""))
        assertEquals(SocketMessage.Emit(listOf(Signals.ACCOUNT)),
            MarketSocket.parse("""{"type":"account","reasons":["order","trade"]}"""))
        assertEquals(SocketMessage.Emit(listOf(Signals.ACCOUNT, Signals.NOTIFICATIONS)),
            MarketSocket.parse("""{"type":"account","reasons":["notification"]}"""))
        assertEquals(SocketMessage.Ignore, MarketSocket.parse("""{"type":"pong"}"""))
        assertEquals(SocketMessage.Ignore, MarketSocket.parse("""{"type":"chat","channel":"global"}"""))
        assertEquals(SocketMessage.Ignore, MarketSocket.parse("nie json"))
    }

    @Test fun resubscribeMessages() {
        val first = MarketSocket.resubscribe(null, "AAPL").map { JSONObject(it) }
        assertEquals(1, first.size)
        assertEquals("subscribe", first[0].getString("type"))
        assertEquals("AAPL", first[0].getJSONArray("symbols").getString(0))
        assertTrue(first[0].getBoolean("market"))
        val change = MarketSocket.resubscribe("AAPL", "BTC").map { JSONObject(it).getString("type") }
        assertEquals(listOf("unsubscribe", "subscribe"), change)
        assertEquals(1, MarketSocket.resubscribe("aapl", "AAPL").size)      // ten sam – bez rezygnacji
        assertEquals("auth", JSONObject(MarketSocket.auth("k")).getString("type"))
    }

    private var now = 1_000_000L
    private val planner = RefreshPlanner { now }
    private fun runPlan(): Set<Part> = planner.plan().also { planner.done(it) }.parts

    @Test fun withPushMarketTradesDoNotRefetchAccount() {
        planner.push = true
        runPlan()
        repeat(9) {                                          // 9 s ciągłych transakcji innych graczy
            now += 1_000
            planner.onSignal(Signals.ANY, selected = "AAPL")
            assertFalse(Part.ACCOUNT in runPlan())
        }
        now += 1_000
        assertTrue(Part.ACCOUNT in runPlan())                // siatka bezpieczeństwa co 10 s
    }

    @Test fun ownAccountEventRefreshesWithinASecond() {
        planner.push = true
        runPlan()
        now += 300
        planner.onAccountEvent(notifications = false)
        assertTrue(runPlan().isEmpty())                      // najwyżej raz na sekundę
        now += 700
        val parts = runPlan()
        assertTrue(Part.ACCOUNT in parts)
        assertFalse(Part.NOTIFICATIONS in parts)
        now += 1_000
        planner.onAccountEvent(notifications = true)
        assertEquals(setOf(Part.ACCOUNT, Part.NOTIFICATIONS), runPlan() - Part.MARKET - Part.ASSETS)
    }

    @Test fun withoutPushBehavesAsBefore() {
        runPlan()
        now += 3_000
        planner.onSignal(Signals.ANY, selected = "AAPL")
        val parts = runPlan()
        assertTrue(Part.ACCOUNT in parts && Part.ASSETS in parts)
        assertFalse(Part.MARKET in parts)                     // „~” to nie oglądany instrument
    }

    @Test fun eventDuringFetchIsNotLost() {
        planner.push = true
        runPlan()
        now += 2_000
        planner.onAccountEvent(false)
        val plan = planner.plan()
        planner.onAccountEvent(false)                        // przyszło w trakcie pobierania
        planner.done(plan)
        now += 1_000
        assertTrue(Part.ACCOUNT in runPlan())
    }
}
