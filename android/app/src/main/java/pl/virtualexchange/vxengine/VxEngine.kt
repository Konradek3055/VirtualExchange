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

/** Funkcje silnika VX (C++, libvxengine.so). Wszystkie poza [check] wołane z wątku GL. */
object VxNative {
    val available: Boolean = try { System.loadLibrary("vxengine"); true } catch (_: Throwable) { false }

    /** [base] – folder zasobów w APK (np. "vx/"), [filesDir] – folder projektu w pamięci aplikacji (może być pusty). */
    @JvmStatic external fun create(script: String, assets: android.content.res.AssetManager?, base: String, filesDir: String): Long
    @JvmStatic external fun setPaused(handle: Long, paused: Boolean)
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun surfaceCreated(handle: Long): String
    @JvmStatic external fun frame(handle: Long, dt: Float, width: Int, height: Int, touches: FloatArray?, buttons: Int)
    @JvmStatic external fun takeAudio(handle: Long): String
    @JvmStatic external fun error(handle: Long): String
    @JvmStatic external fun log(handle: Long): String
    // edytor projektu (wątek GL)
    @JvmStatic external fun editorReload(handle: Long, project: String)
    @JvmStatic external fun editorCamera(handle: Long, px: Float, py: Float, pz: Float, tx: Float, ty: Float, tz: Float, selected: Int)
    @JvmStatic external fun editorPick(handle: Long, x: Float, y: Float): Int
    @JvmStatic external fun modelInfo(handle: Long, name: String): String
    /** Definicje bloków/węzłów (JSON) i sprawdzenie całego projektu – bez wątku GL. */
    @JvmStatic external fun graphDefs(): String
    @JvmStatic external fun checkProject(project: String): String
    /** Sprawdzenie składni bez uruchamiania (pusty napis = OK). */
    @JvmStatic external fun check(script: String): String
}

/**
 * Widok gry silnika VX: OpenGL ES 3 z wygładzaniem krawędzi (MSAA 4×, gdy telefon pozwala),
 * dotyk wielopalcowy, klawiatura/pad sprzętowy. Dźwięk (efekty, muzyka, pliki WAV/MP3/OGG) gra sam silnik C++.
 */
@SuppressLint("ViewConstructor")
class VxEngineView(context: Context, private val script: String, private val assetBase: String = "vx/", private val filesDir: String = "",
                   private val onStatus: (error: String, log: String) -> Unit) :
    GLSurfaceView(context) {

    private val touches = HashMap<Int, FloatArray>()
    @Volatile private var buttons = 0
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
                if (handle == 0L) handle = VxNative.create(script, context.assets, assetBase, filesDir)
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
                VxNative.takeAudio(handle)   // zdarzenia dźwiękowe gra silnik; tu tylko czyścimy kolejkę
                if (now - statusAt > 500_000_000L) {
                    statusAt = now
                    val err = VxNative.error(handle)
                    val log = VxNative.log(handle)
                    post { onStatus(err, log) }
                }
            }
        })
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

    override fun onPause() {
        super.onPause()
        val h = handle
        if (h != 0L) queueEvent { VxNative.setPaused(h, true) }
    }

    override fun onResume() {
        super.onResume()
        val h = handle
        if (h != 0L) queueEvent { VxNative.setPaused(h, false) }
    }

    /** Zwalnia silnik (na wątku GL) i dźwięk. */
    fun release() {
        val h = handle
        handle = 0L
        if (h != 0L) queueEvent { VxNative.destroy(h) }
    }

    /** RGBA8 + głębia 24 + MSAA 4× (jeśli niedostępne – bez wygładzania). */
    internal class MsaaChooser : EGLConfigChooser {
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
