package pl.virtualexchange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.data.RefreshPlanner
import pl.virtualexchange.data.RefreshPlanner.Part
import pl.virtualexchange.data.signalSymbol

/** Etap 3: planista odświeżania – bez dublowania zapytań i bez pobierania rynku przy transakcjach innych instrumentów. */
class RefreshPlannerTest {
    private var now = 1_000_000L
    private val planner = RefreshPlanner { now }

    private fun runPlan(): Set<Part> {
        val plan = planner.plan()
        planner.done(plan)
        return plan.parts
    }

    @Test fun firstPlanFetchesEverythingThenNothingUntilDue() {
        assertEquals(Part.values().toSet(), runPlan())
        assertTrue(runPlan().isEmpty())
        now += 999
        assertTrue(runPlan().isEmpty())
    }

    @Test fun signalForOtherInstrumentDoesNotRefetchMarket() {
        runPlan()
        now += 1_500
        planner.onSignal("MSFT", selected = "AAPL")
        assertTrue(runPlan().isEmpty())                     // za wcześnie na listę i konto (3 s)
        now += 1_600
        val parts = runPlan()
        assertFalse(Part.MARKET in parts)                   // inny instrument: bez arkusza, transakcji i świec
        assertTrue(Part.ASSETS in parts && Part.ACCOUNT in parts)
        assertFalse(Part.STATS in parts)                    // statystyki co 15 s
    }

    @Test fun manySignalsForSelectedCoalesceToOneFetchPerSecond() {
        runPlan()
        var fetches = 0
        repeat(40) {                                         // 40 transakcji w 4 s (co 100 ms)
            now += 100
            planner.onSignal("AAPL", selected = "AAPL")
            if (Part.MARKET in runPlan()) fetches++
        }
        assertEquals(4, fetches)
    }

    @Test fun signalDuringFetchIsNotLost() {
        runPlan()
        now += 1_000
        planner.onSignal("AAPL", "AAPL")
        val plan = planner.plan()
        assertTrue(Part.MARKET in plan.parts)
        planner.onSignal("AAPL", "AAPL")                    // przyszła transakcja w trakcie pobierania
        planner.done(plan)
        now += 1_000
        assertTrue(Part.MARKET in runPlan())                // druga zmiana nie przepadła
        now += 1_000
        assertFalse(Part.MARKET in runPlan())               // a po obsłużeniu – spokój
    }

    @Test fun withoutSignalsDataStillRefreshesPeriodically() {
        runPlan()
        now += 5_000
        val parts = runPlan()
        assertTrue(Part.MARKET in parts && Part.ASSETS in parts && Part.ACCOUNT in parts && Part.NOTIFICATIONS in parts)
        assertFalse(Part.STATS in parts || Part.LISTS in parts || Part.SPARKS in parts)
        now += 10_000
        assertTrue(Part.STATS in runPlan())
        now += 15_000
        assertTrue(Part.SPARKS in runPlan())
    }

    @Test fun forcedPartsAndOnDemandPlans() {
        runPlan()
        planner.force(Part.MARKET)
        assertEquals(setOf(Part.MARKET), runPlan())          // zmiana instrumentu: od razu, nawet przed 1 s
        now += 3_000
        planner.onSignal("X", "AAPL")                       // np. realizacja mojego zlecenia na innym instrumencie
        val only = planner.planOnly(Part.ACCOUNT)            // ekran po akcji gracza pobrał konto od razu
        planner.done(only)
        val parts = runPlan()
        assertFalse(Part.ACCOUNT in parts)                   // konto pobrane na żądanie po sygnale nie jest dublowane
        assertTrue(Part.ASSETS in parts)                     // lista aktywów jeszcze tego sygnału nie widziała
        val all = planner.planAll()
        assertFalse(Part.SPARKS in all.parts)                // miniwykresy świeże – „wszystko” ich nie dubluje
        assertTrue(Part.MARKET in all.parts && Part.STATS in all.parts)
    }

    @Test fun wildcardSignalRefreshesSelectedMarket() {
        runPlan()
        now += 1_000
        planner.onSignal("*", "AAPL")                       // tryb offline / ponowne połączenie
        assertTrue(Part.MARKET in runPlan())
    }

    @Test fun socketMessagesMapToSignals() {
        assertEquals("AAPL", signalSymbol("""{"type":"update","symbol":"AAPL"}"""))
        assertNull(signalSymbol("""{"type":"chat","channel":"global"}"""))
        assertEquals("*", signalSymbol("""{"type":"connected","symbol":"*"}"""))
        assertEquals("*", signalSymbol("""{"type":"update"}"""))
        assertEquals("*", signalSymbol("nie-json"))
    }
}
