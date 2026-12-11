package pl.virtualexchange.ui

import org.json.JSONObject

/**
 * Pozycja w aktywie policzona z historii własnych transakcji (metoda średniego kosztu, jak w aplikacjach
 * maklerskich): kupno podnosi koszt, sprzedaż zdejmuje go po średniej i daje zrealizowany wynik.
 *
 * [tradedQty] to ilość, którą da się wyjaśnić transakcjami. Gdy gracz ma więcej (np. monety z kopalni albo
 * akcje własnej spółki), wynik liczymy tylko dla części kupionej – reszta nie ma ceny zakupu.
 */
data class Position(val tradedQty: Double, val avgCost: Double, val realized: Double, val bought: Double, val sold: Double)

/** [trades] w kolejności z API (najnowsze pierwsze), pola: symbol, side, price, quantity. */
fun positionOf(trades: List<JSONObject>, symbol: String): Position? {
    var qty = 0.0
    var cost = 0.0
    var realized = 0.0
    var bought = 0.0
    var sold = 0.0
    var any = false
    for (t in trades.asReversed()) {
        if (t.optString("symbol") != symbol) continue
        val p = t.optString("price").toDoubleOrNull() ?: continue
        val q = t.optString("quantity").toDoubleOrNull() ?: continue
        any = true
        if (t.optString("side") == "buy") {
            qty += q; cost += p * q; bought += q
        } else {
            sold += q
            val covered = minOf(q, qty)
            if (covered > 0) {
                val avg = cost / qty
                realized += (p - avg) * covered
                cost -= avg * covered
                qty -= covered
            }
        }
    }
    if (!any) return null
    if (qty < 1e-12) { qty = 0.0; cost = 0.0 }
    return Position(qty, if (qty > 0) cost / qty else 0.0, realized, bought, sold)
}

/** Niezrealizowany wynik dla posiadanej ilości [held] po cenie [last]: (kwota, procent) albo null bez ceny zakupu. */
fun unrealized(pos: Position?, held: Double, last: Double): Pair<Double, Double>? {
    if (pos == null || pos.avgCost <= 0 || last <= 0 || held <= 0) return null
    val covered = minOf(held, pos.tradedQty)
    if (covered <= 0) return null
    val pnl = (last - pos.avgCost) * covered
    return pnl to (last / pos.avgCost - 1) * 100
}

/** Pozycja z odpowiedzi serwera /me/positions (liczona z pełnej historii transakcji). */
fun positionFromJson(o: JSONObject): Position = Position(
    tradedQty = o.optString("qty").toDoubleOrNull() ?: 0.0,
    avgCost = o.optString("avg_cost").toDoubleOrNull() ?: 0.0,
    realized = o.optString("realized").toDoubleOrNull() ?: 0.0,
    bought = o.optString("bought").toDoubleOrNull() ?: 0.0,
    sold = o.optString("sold").toDoubleOrNull() ?: 0.0,
)
