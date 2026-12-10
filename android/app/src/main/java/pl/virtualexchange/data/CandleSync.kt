package pl.virtualexchange.data

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Przyrostowe pobieranie świec (etap 5): zamiast całej historii (do 1000 świec) po każdej zmianie rynku pobieramy
 * tylko świece od ostatniej znanej (`?since=`), a ostatnią – wciąż otwartą – zastępujemy nową wersją.
 *
 * Świece ZASTĘPUJEMY, nie dokładamy: fillCandles łączy świece tego samego przedziału sumując wolumen, więc dwie
 * wersje tej samej świecy podwoiłyby wolumen.
 *
 * Działa też ze starym serwerem i trybem offline, które ignorują `since` i zwracają całość: bierzemy z odpowiedzi
 * tylko świece od `since`. Gdy w odpowiedzi brakuje świecy, od której pytaliśmy (dane się zmieniły, np. serwer
 * przeliczył historię), [merge] zwraca null – wtedy trzeba pobrać całość.
 */
object CandleSync {
    /** Co ile pełne pobranie mimo wszystko (zabezpieczenie przed rozjazdem po zmianach historii na serwerze). */
    const val FULL_RELOAD_MS = 5 * 60_000L

    private val LABEL: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.US)

    /** Unix (s) początku świecy o etykiecie „rrrr-MM-dd GG:mm” (UTC), albo null dla nieznanego formatu. */
    fun epochSeconds(label: String): Long? = try {
        LocalDateTime.parse(label, LABEL).toEpochSecond(ZoneOffset.UTC)
    } catch (_: Exception) {
        null
    }

    /**
     * Scala posiadane świece z przyrostem od świecy [sinceLabel] (ostatniej posiadanej).
     * Zwraca null, gdy przyrost jest niespójny – wtedy należy pobrać całą historię.
     */
    fun merge(old: List<Candle>, fresh: List<Candle>, sinceLabel: String, max: Int = 2000): List<Candle>? {
        val newer = fresh.filter { it.time >= sinceLabel }.sortedBy { it.time }
        if (newer.isEmpty() || newer.first().time != sinceLabel) return null
        if (newer.zipWithNext().any { (a, b) -> a.time == b.time }) return null
        return (old.filter { it.time < sinceLabel } + newer).takeLast(max)
    }
}
