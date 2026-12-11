package pl.virtualexchange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.virtualexchange.data.Candle
import pl.virtualexchange.data.CandleSync

/** Etap 5: scalanie przyrostowych świec – zastępowanie ostatniej, dopisywanie nowych, wykrywanie niespójności. */
class CandleSyncTest {
    private fun c(t: String, close: Double, vol: Double = 1.0) = Candle(t, close, close, close, close, vol)

    private val old = listOf(c("2026-12-10 10:00", 1.0), c("2026-12-10 10:01", 2.0), c("2026-12-10 10:02", 3.0, vol = 5.0))

    @Test fun replacesOpenCandleAndAppendsNewOnes() {
        val fresh = listOf(c("2026-12-10 10:02", 3.5, vol = 7.0), c("2026-12-10 10:03", 4.0))
        val merged = CandleSync.merge(old, fresh, "2026-12-10 10:02")!!
        assertEquals(listOf("2026-12-10 10:00", "2026-12-10 10:01", "2026-12-10 10:02", "2026-12-10 10:03"), merged.map { it.time })
        assertEquals(3.5, merged[2].close, 0.0)
        assertEquals(7.0, merged[2].volume, 0.0)                 // zastąpiona, nie zsumowana (5 + 7)
    }

    @Test fun fullResponseFromOldServerOrOfflineIsTrimmedToSince() {
        // Stary serwer / tryb offline ignorują since i zwracają całość – wynik ma być identyczny.
        val fresh = listOf(c("2026-12-10 09:59", 0.5), c("2026-12-10 10:00", 9.0), c("2026-12-10 10:01", 9.0),
            c("2026-12-10 10:02", 3.5), c("2026-12-10 10:03", 4.0))
        val merged = CandleSync.merge(old, fresh, "2026-12-10 10:02")!!
        assertEquals(1.0, merged[0].close, 0.0)                    // starsze świece z pamięci, nie z odpowiedzi
        assertEquals(4, merged.size)
    }

    @Test fun inconsistentResponseRequiresFullReload() {
        assertNull(CandleSync.merge(old, emptyList(), "2026-12-10 10:02"))                          // brak świecy since
        assertNull(CandleSync.merge(old, listOf(c("2026-12-10 10:03", 4.0)), "2026-12-10 10:02"))   // since zniknęła
        assertNull(CandleSync.merge(old, listOf(c("2026-12-10 10:02", 1.0), c("2026-12-10 10:02", 2.0)), "2026-12-10 10:02"))
    }

    @Test fun keepsAtMostMaxCandles() {
        val many = (0 until 30).map { c("2026-12-10 10:%02d".format(it), it.toDouble() + 1) }
        val merged = CandleSync.merge(many, listOf(c("2026-12-10 10:29", 99.0), c("2026-12-10 10:30", 100.0)), "2026-12-10 10:29", max = 10)!!
        assertEquals(10, merged.size)
        assertEquals("2026-12-10 10:30", merged.last().time)
    }

    @Test fun labelsConvertToUtcSeconds() {
        assertEquals(1_796_896_920L, CandleSync.epochSeconds("2026-12-10 10:02"))
        assertNull(CandleSync.epochSeconds("10:02"))
    }
}
