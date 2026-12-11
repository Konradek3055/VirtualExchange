package pl.virtualexchange.local

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.max

/**
 * Mózg botów z osobowością – kopia 1:1 backend/app/bot_brain.py (test zgodności: BotBrainTest,
 * dane: tools/bot_brain_expected.py). Zarządza pozycją: średnia cena zakupu, zasady wyjścia każdej osobowości,
 * limit udziału pozycji w portfelu i powód każdej decyzji.
 */
object BotBrain {
    /** 0 wartość, 1 momentum, 2 wieloryb krypto, 3 kwant. */
    private val MAX_WEIGHT = doubleArrayOf(0.25, 0.20, 0.40, 0.15)
    private const val OVERWEIGHT_SLACK = 1.2

    class Decision(val side: String, val fraction: Double, val reason: String, val text: String)

    fun maxWeight(persona: Int) = if (persona in MAX_WEIGHT.indices) MAX_WEIGHT[persona] else 0.2
    fun allowBuy(persona: Int, weight: Double) = weight < maxWeight(persona)

    /** Formatowanie jak f-string Pythona (zaokrąglenie połówek do parzystej na dokładnej wartości). */
    private fun f(x: Double, digits: Int): String {
        val s = BigDecimal(x).setScale(digits, RoundingMode.HALF_EVEN).toPlainString()
        // Python zostawia minus, gdy ujemna liczba zaokrągla się do zera („-0.0”); BigDecimal go gubi.
        return if (x < 0 && !s.startsWith("-")) "-$s" else s
    }

    private fun round6(x: Double) = BigDecimal(x).setScale(6, RoundingMode.HALF_EVEN).toDouble()

    fun manage(persona: Int, last: Double, avgCost: Double, posQty: Double, weight: Double, ref: Double,
               shortTrend: Double, mood: Double?): Decision? {
        if (posQty <= 0 || last <= 0) return null
        val pnl = if (avgCost > 0) last / avgCost - 1.0 else 0.0
        val limit = maxWeight(persona)
        if (weight > limit * OVERWEIGHT_SLACK)
            return Decision("sell", round6((weight - limit) / weight), "overweight",
                "Pozycja to ${f(weight * 100, 0)}% portfela (limit ${f(limit * 100, 0)}%) – zmniejszam ryzyko")
        when (persona) {
            0 -> if (ref > 0 && last >= ref * 1.10 && pnl > 0)
                return Decision("sell", 0.5, "overvalued", "Kurs ${f((last / ref - 1) * 100, 0)}% powyżej wartości – realizuję połowę zysku")
            1 -> {
                if (pnl <= -0.08) return Decision("sell", 1.0, "stop_loss", "Stop-loss: pozycja ${f(pnl * 100, 1)}% – zamykam")
                if (pnl >= 0.15) return Decision("sell", 0.5, "take_profit", "Zysk ${f(pnl * 100, 1)}% – realizuję połowę")
                if (pnl > 0.03 && shortTrend < -0.01)
                    return Decision("sell", 1.0, "trend_reversal",
                        "Trend się odwrócił (${f(shortTrend * 100, 1)}%) – zamykam z zyskiem ${f(pnl * 100, 1)}%")
            }
            2 -> {
                if (mood != null && mood > 74 && pnl > 0)
                    return Decision("sell", 0.5, "greed", "Chciwość na rynku (${f(mood, 0)}/100) – sprzedaję połowę")
                if (pnl >= 0.30) return Decision("sell", 0.5, "take_profit", "Zysk ${f(pnl * 100, 0)}% – realizuję połowę")
            }
            3 -> {
                if (pnl >= 0.04) return Decision("sell", 1.0, "take_profit", "Cel osiągnięty: +${f(pnl * 100, 1)}% – zamykam")
                if (pnl <= -0.03) return Decision("sell", 1.0, "stop_loss", "Ucinam stratę ${f(pnl * 100, 1)}%")
            }
        }
        return null
    }

    /** Uzgodnienie zapamiętanej pozycji z saldem (jak bot_brain.reconcile). Zwraca (średnia cena, ilość). */
    fun reconcile(avgCost: Double, trackedQty: Double, held: Double, last: Double): Pair<Double, Double> {
        if (held <= 1e-9) return 0.0 to 0.0
        if (held > trackedQty + 1e-9)
            return updateCost(if (trackedQty > 0) avgCost else 0.0, max(0.0, trackedQty), "buy", held - trackedQty, last) to held
        return (if (avgCost > 0) avgCost else last) to held
    }

    /** Odległość zlecenia z limitem od kursu dla cierpliwych osobowości (0,15–0,40%). */
    fun limitOffset(conviction: Double): Double = 0.0015 + 0.0025 * (1.0 - conviction.coerceIn(0.0, 1.0))
    val PATIENT = setOf(0, 3)

    fun updateCost(avgCost: Double, heldBefore: Double, side: String, qty: Double, price: Double): Double {
        if (side == "buy") {
            val total = heldBefore + qty
            return if (total > 0) (avgCost * heldBefore + price * qty) / total else 0.0
        }
        return if (heldBefore - qty > 1e-9) avgCost else 0.0
    }
}
