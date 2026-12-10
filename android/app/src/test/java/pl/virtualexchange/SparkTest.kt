package pl.virtualexchange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.data.Candle
import pl.virtualexchange.ui.sparkCandle
import pl.virtualexchange.ui.sparkCloses
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/** Etap 6: miniwykres z /sparks (same zamknięcia) jest identyczny jak z pełnych świec /candles. */
class SparkTest {
    private val fmt = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
    private fun label(sec: Long) = Instant.ofEpochSecond(sec).atZone(ZoneOffset.UTC).toLocalDateTime().format(fmt)

    @Test fun closesOnlyGiveTheSameSparkAsFullCandles() {
        val rnd = Random(5)
        repeat(200) {
            var t = 1_796_000_000L / 300 * 300
            val full = ArrayList<Candle>()
            repeat(rnd.nextInt(0, 61)) {
                t += 300L * (if (rnd.nextInt(4) == 0) rnd.nextInt(2, 40) else 1)   // także przerwy krótkie i długie
                val o = rnd.nextDouble(1.0, 500.0); val c = rnd.nextDouble(1.0, 500.0)
                full += Candle(label(t), o, maxOf(o, c) * 1.01, minOf(o, c) * 0.99, c, rnd.nextDouble(0.0, 9.0))
            }
            val slim = full.map { sparkCandle(it.time, it.close) }
            assertEquals(sparkCloses(full), sparkCloses(slim))
        }
    }

    @Test fun tooFewCandlesGiveNoSpark() {
        assertTrue(sparkCloses(emptyList()).isEmpty())
        assertTrue(sparkCloses(listOf(sparkCandle("2026-12-10 20:00", 5.0))).isEmpty())
        assertEquals(48, sparkCloses((0 until 60).map { sparkCandle(label(1_796_000_000L / 300 * 300 + it * 300L), 1.0 + it) }).size)
    }
}
