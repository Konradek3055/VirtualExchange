package pl.virtualexchange

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import pl.virtualexchange.ui.positionOf
import pl.virtualexchange.ui.unrealized

/** Średni koszt pozycji i wynik z historii transakcji (org.json wymaga Robolectric). */
@RunWith(RobolectricTestRunner::class)
class PositionsTest {
    private fun t(side: String, price: String, qty: String, sym: String = "BTC") =
        JSONObject().put("symbol", sym).put("side", side).put("price", price).put("quantity", qty)

    @Test fun averageCostAndRealizedProfit() {
        // API zwraca najnowsze pierwsze: kupno 1 po 100, kupno 1 po 200, sprzedaż 1 po 300.
        val trades = listOf(t("sell", "300", "1"), t("buy", "200", "1"), t("buy", "100", "1"), t("buy", "5", "9", "ETH"))
        val p = positionOf(trades, "BTC")!!
        assertEquals(1.0, p.tradedQty, 1e-9)
        assertEquals(150.0, p.avgCost, 1e-9)
        assertEquals(150.0, p.realized, 1e-9)          // 300 − 150
        val (pnl, pct) = unrealized(p, held = 1.0, last = 180.0)!!
        assertEquals(30.0, pnl, 1e-9)
        assertEquals(20.0, pct, 1e-9)
    }

    @Test fun holdingsWithoutPurchasePriceAreNotCounted() {
        val p = positionOf(listOf(t("buy", "10", "2")), "BTC")
        // Gracz ma 5 (3 z kopalni): wynik tylko dla 2 kupionych.
        assertEquals(10.0, unrealized(p, held = 5.0, last = 15.0)!!.first, 1e-9)
        assertNull(positionOf(emptyList(), "BTC"))
        assertNull(unrealized(positionOf(listOf(t("buy", "10", "1"), t("sell", "12", "1")).reversed(), "BTC"), 1.0, 20.0))
    }
}
