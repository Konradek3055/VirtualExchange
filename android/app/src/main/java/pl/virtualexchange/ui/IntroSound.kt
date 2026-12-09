package pl.virtualexchange.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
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
        private var muted = false
        internal var onRelease: () -> Unit = {}

        /** Aplikacja w tle albo inna aplikacja przejęła dźwięk (np. połączenie) – muzyka staje. */
        fun pause() {
            if (released) return
            fade?.cancel()
            try { if (player.isPlaying) player.pause() } catch (_: IllegalStateException) {}
        }

        /** Powrót do aplikacji: muzyka rusza od miejsca przerwania, z płynnym wejściem (chyba że wyciszona). */
        fun resume() {
            if (released) return
            try {
                if (player.isPlaying) return
                volume = 0f
                player.setVolume(0f, 0f)
                player.start()
            } catch (_: IllegalStateException) { return }
            if (!muted) ramp(target, 600) {}
        }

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

        fun mute(on: Boolean) { muted = on; if (!released) ramp(if (on) 0f else target, 250) {} }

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
            onRelease()
        }
    }

    fun play(ctx: Context, resId: Int, loop: Boolean, volume: Float, fadeInMs: Long = 500): Track? {
        if (!enabled(ctx) || phoneSilenced(ctx)) return null
        return try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val mp = MediaPlayer.create(ctx, resId, attrs, am.generateAudioSessionId()) ?: return null
            mp.isLooping = loop
            val track = Track(mp, volume)
            // Fokus dźwięku: gdy trwa rozmowa albo gra inna muzyka, intro milczy; utrata fokusu je zatrzymuje.
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change ->
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> track.pause()
                        AudioManager.AUDIOFOCUS_GAIN -> track.resume()
                    }
                }.build()
            if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                mp.release()
                return null
            }
            track.onRelease = { am.abandonAudioFocusRequest(focus) }
            if (!loop) mp.setOnCompletionListener { track.release() }
            track.also { it.start(fadeInMs) }
        } catch (e: Exception) {
            // Brak dźwięku nie może zatrzymać startu aplikacji – tylko wpis do logu.
            Log.w("VirtualExchange", "Nie udało się odtworzyć dźwięku startu", e)
            null
        }
    }
}
