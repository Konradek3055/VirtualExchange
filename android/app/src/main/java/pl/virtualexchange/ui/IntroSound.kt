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
 * Muzyka wprowadzenia i dźwięk startu. Gra tylko, gdy gracz jej nie wyłączył i telefon nie jest wyciszony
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

    /**
     * Ścieżka: główny utwór, opcjonalnie z pętlą doklejoną bez przerwy (setNextMediaPlayer).
     * Wszystkie metody są bezpieczne po zwolnieniu.
     */
    class Track internal constructor(private val main: MediaPlayer, private val tail: MediaPlayer?, private val target: Float) {
        private val scope = CoroutineScope(Dispatchers.Main)
        private var fade: Job? = null
        private var volume = 0f
        private var released = false
        private var muted = false
        private var inTail = false
        internal var onRelease: () -> Unit = {}

        init {
            if (tail != null) {
                main.setNextMediaPlayer(tail)
                main.setOnCompletionListener { inTail = true }
            } else {
                main.setOnCompletionListener { release() }
            }
        }

        private val active: MediaPlayer get() = if (inTail && tail != null) tail else main

        private fun setVol(v: Float) {
            volume = v
            main.setVolume(v, v)
            tail?.setVolume(v, v)
        }

        internal fun start(fadeInMs: Long) {
            setVol(0f)
            main.start()
            ramp(target, fadeInMs) {}
        }

        private fun ramp(to: Float, ms: Long, then: () -> Unit) {
            fade?.cancel()
            fade = scope.launch {
                val from = volume
                val steps = (ms / 40).coerceAtLeast(1)
                for (i in 1..steps) {
                    if (released) return@launch
                    setVol(from + (to - from) * i / steps)
                    delay(40)
                }
                then()
            }
        }

        /**
         * Muzyka podąża za sceną: gdy gracz przewinie dotknięciem, ścieżka przeskakuje do początku nowej sceny.
         * Przy zwykłym przejściu (różnica poniżej 0,35 s) nic nie robimy, żeby nie było trzasku.
         */
        fun syncTo(ms: Int) {
            if (released) return
            try {
                if (ms >= main.duration) return
                if (inTail && tail != null) {
                    tail.pause(); tail.seekTo(0)
                    inTail = false
                    main.setNextMediaPlayer(tail)
                    main.seekTo(ms); main.start()
                } else if (kotlin.math.abs(main.currentPosition - ms) > 350) {
                    main.seekTo(ms)
                }
            } catch (e: IllegalStateException) {
                Log.w("VirtualExchange", "Nie udało się przewinąć muzyki", e)
            }
        }

        /** Aplikacja w tle albo inna aplikacja przejęła dźwięk (np. połączenie) – muzyka staje. */
        fun pause() {
            if (released) return
            fade?.cancel()
            try { if (active.isPlaying) active.pause() } catch (_: IllegalStateException) {}
        }

        /** Powrót do aplikacji: muzyka rusza od miejsca przerwania, z płynnym wejściem (chyba że wyciszona). */
        fun resume() {
            if (released) return
            try {
                if (active.isPlaying) return
                setVol(0f)
                active.start()
            } catch (_: IllegalStateException) { return }
            if (!muted) ramp(target, 600) {}
        }

        fun mute(on: Boolean) { muted = on; if (!released) ramp(if (on) 0f else target, 250) {} }

        /** Wyciszenie i zwolnienie odtwarzaczy (bez trzasku na końcu). */
        fun stop(fadeOutMs: Long = 600) {
            if (released) return
            ramp(0f, fadeOutMs) { release() }
        }

        fun release() {
            if (released) return
            released = true
            fade?.cancel()
            for (p in listOfNotNull(main, tail)) {
                try { p.stop() } catch (_: IllegalStateException) {}
                p.release()
            }
            onRelease()
        }
    }

    /** Utwór [resId]; gdy podano [loopResId], po jego końcu bez przerwy gra pętla. Null = bez dźwięku. */
    fun play(ctx: Context, resId: Int, volume: Float, fadeInMs: Long = 500, loopResId: Int? = null): Track? {
        if (!enabled(ctx) || phoneSilenced(ctx)) return null
        var main: MediaPlayer? = null
        var tail: MediaPlayer? = null
        return try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            main = MediaPlayer.create(ctx, resId, attrs, am.generateAudioSessionId()) ?: return null
            if (loopResId != null) {
                tail = MediaPlayer.create(ctx, loopResId, attrs, am.generateAudioSessionId())
                tail?.isLooping = true
            }
            val track = Track(main, tail, volume)
            // Fokus dźwięku: gdy trwa rozmowa albo gra inna muzyka, wprowadzenie milczy; utrata fokusu je zatrzymuje.
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change ->
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> track.pause()
                        AudioManager.AUDIOFOCUS_GAIN -> track.resume()
                    }
                }.build()
            if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                main.release(); tail?.release()
                return null
            }
            track.onRelease = { am.abandonAudioFocusRequest(focus) }
            track.also { it.start(fadeInMs) }
        } catch (e: Exception) {
            // Brak dźwięku nie może zatrzymać startu aplikacji – tylko wpis do logu.
            Log.w("VirtualExchange", "Nie udało się odtworzyć dźwięku", e)
            main?.release(); tail?.release()
            null
        }
    }
}
