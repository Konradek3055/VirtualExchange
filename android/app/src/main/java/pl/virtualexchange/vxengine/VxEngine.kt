package pl.virtualexchange.vxengine

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.view.KeyEvent
import android.view.MotionEvent
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import pl.virtualexchange.games.Music
import pl.virtualexchange.games.Synth

/** Funkcje silnika VX (C++, libvxengine.so). Wszystkie poza [check] wołane z wątku GL. */
object VxNative {
    val available: Boolean = try { System.loadLibrary("vxengine"); true } catch (_: Throwable) { false }

    @JvmStatic external fun create(script: String): Long
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun surfaceCreated(handle: Long): String
    @JvmStatic external fun frame(handle: Long, dt: Float, width: Int, height: Int, touches: FloatArray?, buttons: Int)
    @JvmStatic external fun takeAudio(handle: Long): String
    @JvmStatic external fun error(handle: Long): String
    @JvmStatic external fun log(handle: Long): String
    /** Sprawdzenie składni bez uruchamiania (pusty napis = OK). */
    @JvmStatic external fun check(script: String): String
}

/**
 * Widok gry silnika VX: OpenGL ES 3 z wygładzaniem krawędzi (MSAA 4×, gdy telefon pozwala),
 * dotyk wielopalcowy, klawiatura/pad sprzętowy i dźwięk z syntezatora aplikacji.
 */
@SuppressLint("ViewConstructor")
class VxEngineView(context: Context, private val script: String, private val onStatus: (error: String, log: String) -> Unit) :
    GLSurfaceView(context) {

    private val touches = HashMap<Int, FloatArray>()
    @Volatile private var buttons = 0
    val synth = Synth()
    private var handle = 0L

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(MsaaChooser())
        preserveEGLContextOnPause = true
        isFocusable = true
        isFocusableInTouchMode = true
        setRenderer(object : Renderer {
            private var last = 0L
            private var w = 1
            private var h = 1
            private var statusAt = 0L

            override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                if (handle == 0L) handle = VxNative.create(script)
                val err = VxNative.surfaceCreated(handle)
                if (err.isNotEmpty()) post { onStatus("Grafika: $err", "") }
                last = 0L
            }

            override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height }

            override fun onDrawFrame(gl: GL10?) {
                val now = System.nanoTime()
                val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                val t: FloatArray
                synchronized(touches) {
                    t = FloatArray(touches.size * 3)
                    var i = 0
                    for ((id, p) in touches) { t[i++] = id.toFloat(); t[i++] = p[0]; t[i++] = p[1] }
                }
                VxNative.frame(handle, dt, w, h, t, buttons)
                val audio = VxNative.takeAudio(handle)
                if (audio.isNotEmpty()) for (line in audio.split('\n')) playAudio(line)
                if (now - statusAt > 500_000_000L) {
                    statusAt = now
                    val err = VxNative.error(handle)
                    val log = VxNative.log(handle)
                    post { onStatus(err, log) }
                }
            }
        })
    }

    private fun playAudio(line: String) {
        if (line.isBlank()) return
        val p = line.split(':')
        when (p[0]) {
            "sfx" -> { synth.ensureRunning(); synth.sfx(p.getOrElse(1) { "" }) }
            "tone" -> synth.tone(p.getOrNull(1)?.toDoubleOrNull() ?: 440.0, p.getOrNull(2)?.toDoubleOrNull() ?: 0.2)
            "music" -> if (p.getOrNull(1) == "stop") synth.stopMusic()
                else synth.play(Music(p.getOrNull(1)?.toDoubleOrNull()?.toLong() ?: 1L, (p.getOrNull(2)?.toDoubleOrNull() ?: 0.8).toFloat()))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        synchronized(touches) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val i = e.actionIndex
                    touches[e.getPointerId(i)] = floatArrayOf(e.getX(i), e.getY(i))
                }
                MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) touches[e.getPointerId(i)] = floatArrayOf(e.getX(i), e.getY(i))
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> touches.remove(e.getPointerId(e.actionIndex))
                MotionEvent.ACTION_CANCEL -> touches.clear()
            }
        }
        return true
    }

    private fun bit(code: Int): Int = when (code) {
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_A -> 1
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_D -> 2
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_W -> 4
        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_S -> 8
        KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_ENTER -> 16
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_X -> 32
        else -> 0
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val b = bit(keyCode); if (b == 0) return super.onKeyDown(keyCode, event)
        buttons = buttons or b; return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val b = bit(keyCode); if (b == 0) return super.onKeyUp(keyCode, event)
        buttons = buttons and b.inv(); return true
    }

    /** Zwalnia silnik (na wątku GL) i dźwięk. */
    fun release() {
        synth.stop()
        val h = handle
        handle = 0L
        if (h != 0L) queueEvent { VxNative.destroy(h) }
    }

    /** RGBA8 + głębia 24 + MSAA 4× (jeśli niedostępne – bez wygładzania). */
    private class MsaaChooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            val es3 = 0x40   // EGL_OPENGL_ES3_BIT_KHR
            fun pick(samples: Int): EGLConfig? {
                val attrs = intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, 24,
                    EGL10.EGL_RENDERABLE_TYPE, es3, EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL10.EGL_SAMPLES, samples, EGL10.EGL_NONE)
                val out = arrayOfNulls<EGLConfig>(1)
                val n = IntArray(1)
                return if (egl.eglChooseConfig(display, attrs, out, 1, n) && n[0] > 0) out[0] else null
            }
            return pick(4) ?: pick(0) ?: throw IllegalStateException("Brak konfiguracji OpenGL ES 3")
        }
    }
}
