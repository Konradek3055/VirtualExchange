package pl.virtualexchange.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Muzyka intro i dźwięk startu. Gra tylko, gdy gracz jej nie wyłączył i telefon nie jest wyciszony
 * (tryb cichy lub wibracje), na strumieniu multimediów – tak jak dźwięk w grach.
 */
object IntroSound {
    private const val FILE = "ve_ui"
    private const val KEY = "start_sound"

    fun enabled(ctx: Context): Boolean = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    private fun phoneSilenced(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
        return am.ringerMode != AudioManager.RINGER_MODE_NORMAL
    }

    /** Odtwarzacz z płynnym wejściem; null, gdy dźwięk jest wyłączony albo nie dało się go uruchomić. */
    class Track internal constructor(private val player: MediaPlayer, private val target: Float) {
        private val scope = CoroutineScope(Dispatchers.Main)
        private var fade: Job? = null
        private var volume = 0f
        private var released = false

        internal fun start(fadeInMs: Long) {
            player.setVolume(0f, 0f)
            player.start()
            ramp(target, fadeInMs) {}
        }

        private fun ramp(to: Float, ms: Long, then: () -> Unit) {
            fade?.cancel()
            fade = scope.launch {
                val from = volume
                val steps = (ms / 40).coerceAtLeast(1)
                for (i in 1..steps) {
                    if (released) return@launch
                    volume = from + (to - from) * i / steps
                    player.setVolume(volume, volume)
                    delay(40)
                }
                then()
            }
        }

        fun mute(muted: Boolean) { if (!released) ramp(if (muted) 0f else target, 250) {} }

        /** Wyciszenie i zwolnienie odtwarzacza (bez trzasku na końcu). */
        fun stop(fadeOutMs: Long = 600) {
            if (released) return
            ramp(0f, fadeOutMs) { release() }
        }

        fun release() {
            if (released) return
            released = true
            fade?.cancel()
            try { player.stop() } catch (_: IllegalStateException) {}
            player.release()
        }
    }

    fun play(ctx: Context, resId: Int, loop: Boolean, volume: Float, fadeInMs: Long = 500): Track? {
        if (!enabled(ctx) || phoneSilenced(ctx)) return null
        return try {
            val mp = MediaPlayer.create(
                ctx, resId,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).generateAudioSessionId(),
            ) ?: return null
            mp.isLooping = loop
            val track = Track(mp, volume)
            if (!loop) mp.setOnCompletionListener { track.release() }
            track.also { it.start(fadeInMs) }
        } catch (e: Exception) {
            // Brak dźwięku nie może zatrzymać startu aplikacji – tylko wpis do logu.
            Log.w("VirtualExchange", "Nie udało się odtworzyć dźwięku startu", e)
            null
        }
    }
}
