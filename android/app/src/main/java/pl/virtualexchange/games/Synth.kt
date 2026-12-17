package pl.virtualexchange.games

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Mały syntezator 8-bit: muzyka z [Music] (melodia, bas, perkusja) i krótkie efekty dźwiękowe.
 * Gra na osobnym wątku przez AudioTrack; nic nie pobiera z sieci. Głośność celowo niska.
 */
class Synth {
    private val rate = 22050
    @Volatile private var running = false
    @Volatile private var music: Music? = null
    @Volatile private var pos = 0L
    @Volatile var muted = false
    private val queue = ConcurrentLinkedQueue<String>()
    private var thread: Thread? = null

    private class Voice(var f0: Double, val f1: Double, val len: Int, val wave: Int, var i: Int = 0, var phase: Double = 0.0)
    private val voices = ArrayList<Voice>()
    private var melody = IntArray(0)
    private var melodyLen = IntArray(0)
    private var bass = IntArray(0)
    private var noise = 12345

    fun play(m: Music) {
        val steps = m.steps
        val mel = IntArray(steps) { -1 }
        val len = IntArray(steps) { 1 }
        for (n in m.melody) if (n.step < steps) { mel[n.step] = n.midi; len[n.step] = n.len }
        val b = IntArray(steps) { -1 }
        for (n in m.bass) for (k in 0 until n.len) if (n.step + k < steps) b[n.step + k] = n.midi
        synchronized(this) { melody = mel; melodyLen = len; bass = b; music = m; pos = 0L }
        if (!running) start()
    }

    fun sfx(name: String) { if (!muted && queue.size < 8) queue.add(name) }

    /** Dźwięk o danej częstotliwości (Hz) i długości (s) – dla skryptów silnika VX. */
    fun tone(freq: Double, seconds: Double) {
        if (!muted && queue.size < 8) queue.add("tone:" + freq.coerceIn(20.0, 8000.0) + ":" + seconds.coerceIn(0.01, 3.0))
        if (!running) start()
    }

    /** Wycisza muzykę (efekty grają dalej). */
    fun stopMusic() { synchronized(this) { music = null; melody = IntArray(0) } }

    fun ensureRunning() { if (!running) start() }

    private fun start() {
        running = true
        thread = Thread({ loop() }, "synth").also { it.isDaemon = true; it.start() }
    }

    fun stop() {
        running = false
        thread?.join(300)
        thread = null
    }

    private fun freq(midi: Int): Double = 440.0 * 2.0.pow((midi - 69) / 12.0)

    private fun loop() {
        val buf = ShortArray(1024)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), 8192))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
        } catch (_: Exception) { running = false; return }
        try {
            track.play()
            var mPhase = 0.0; var bPhase = 0.0
            while (running) {
                while (true) {
                    val name = queue.poll() ?: break
                    if (name.startsWith("tone:")) {
                        val p = name.split(":")
                        val f = p.getOrNull(1)?.toDoubleOrNull() ?: 440.0
                        voices += Voice(f, f, ((p.getOrNull(2)?.toDoubleOrNull() ?: 0.2) * rate).toInt().coerceAtLeast(1), 0)
                        if (voices.size > 6) voices.removeAt(0)
                        continue
                    }
                    voices += when (name) {
                        "jump" -> Voice(300.0, 700.0, rate / 8, 0)
                        "coin", "match" -> Voice(988.0, 1319.0, rate / 10, 0)
                        "combo", "power", "level" -> Voice(523.0, 1046.0, rate / 4, 1)
                        "hit", "lose" -> Voice(220.0, 80.0, rate / 4, 2)
                        "boom", "bump", "hit2" -> Voice(140.0, 40.0, rate / 6, 2)
                        "win" -> Voice(523.0, 1568.0, rate / 2, 1)
                        "pew" -> Voice(1200.0, 500.0, rate / 20, 0)
                        "nope" -> Voice(180.0, 160.0, rate / 8, 0)
                        else -> Voice(660.0, 660.0, rate / 30, 0)
                    }
                    if (voices.size > 6) voices.removeAt(0)
                }
                val m = music
                for (k in buf.indices) {
                    var s = 0.0
                    if (m != null && melody.isNotEmpty()) {
                        val stepLen = (m.stepSec * rate).toLong().coerceAtLeast(1L)
                        val total = stepLen * melody.size
                        val p = pos % total
                        val step = (p / stepLen).toInt()
                        val inStep = (p % stepLen).toDouble() / stepLen
                        val mid = melody[step]
                        if (mid >= 0) {
                            mPhase += freq(mid) * (1.0 + m.detune) / rate
                            val env = (1.0 - inStep / melodyLen[step]).coerceIn(0.0, 1.0)
                            val sq = if (mPhase % 1.0 < 0.5) 1.0 else -1.0
                            val tri = 4.0 * kotlin.math.abs(mPhase % 1.0 - 0.5) - 1.0
                            s += (if (m.wave == 1) 0.6 * tri + 0.4 * sq else sq) * 0.16 * env
                        }
                        if (m.voices >= 2 && bass[step] >= 0) {
                            bPhase += freq(bass[step]) / rate
                            s += (4.0 * kotlin.math.abs(bPhase % 1.0 - 0.5) - 1.0) * 0.18
                        }
                        if (m.drums) {
                            if (step % 4 == 0 && inStep < 0.25) s += sin(2 * PI * 60.0 * inStep * m.stepSec * (1 - inStep)) * 0.3 * (1 - inStep * 4)
                            if (m.voices >= 3 && step % 2 == 1 && inStep < 0.08) { noise = noise * 1103515245 + 12345; s += ((noise shr 16) and 0xff) / 255.0 * 0.12 - 0.06 }
                        }
                        pos++
                    }
                    val it = voices.iterator()
                    while (it.hasNext()) {
                        val v = it.next()
                        val t = v.i.toDouble() / v.len
                        val f = v.f0 + (v.f1 - v.f0) * t
                        v.phase += f / rate
                        val w = when (v.wave) {
                            1 -> sin(2 * PI * v.phase)
                            2 -> { noise = noise * 1103515245 + 12345; ((noise shr 16) and 0xff) / 128.0 - 1.0 }
                            else -> if (v.phase % 1.0 < 0.5) 1.0 else -1.0
                        }
                        s += w * 0.18 * (1 - t)
                        v.i++
                        if (v.i >= v.len) it.remove()
                    }
                    buf[k] = if (muted) 0 else (s.coerceIn(-1.0, 1.0) * 9000).toInt().toShort()
                }
                track.write(buf, 0, buf.size)
            }
        } catch (_: Exception) {
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
        }
    }
}
