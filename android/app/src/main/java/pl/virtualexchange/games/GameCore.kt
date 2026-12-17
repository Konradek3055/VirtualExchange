package pl.virtualexchange.games

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Gry ze studiów graczy. Projekt (spec) to same liczby z serwera: ziarno, gatunek, skala i jakość działów.
 * Grę buduje ten pakiet – własne silniki gatunków – więc nic z zewnątrz nie uruchamia się jako kod.
 * Jakość zespołu zmienia grę: projekt (pomysły, poziomy, przeciwnicy), kod (błędy i „glitche”), grafika
 * (paleta, detale, cząsteczki), dźwięk (muzyka) i dopracowanie (efekty, czytelność, samouczek).
 *
 * Logika jest czysta (bez Compose), żeby test mógł rozegrać tysiące klatek każdej gry.
 */
class GameSpec(
    val seed: Long, val kind: String, val genre: String, val scope: String,
    val q: Map<String, Float>, val progress: Float, val bugs: Float, val title: String = "",
) {
    /** Jakość działu 0..1. */
    fun q(area: String): Float = ((q[area] ?: 40f) / 100f).coerceIn(0f, 1f)
    val design get() = q("design")
    val code get() = q("code")
    val art get() = q("art")
    val sound get() = q("sound")
    val polish get() = q("polish")
    val story get() = q("story")
    val motion get() = q("motion")
    /** Liczba poziomów / rund zależna od skali. */
    val levels: Int get() = when (scope) { "large" -> 8; "medium" -> 5; else -> 3 }
    /** Niedokończona gra ma mniej treści. */
    val contentScale: Float get() = (0.4f + 0.6f * progress).coerceIn(0.4f, 1f)

    companion object {
        fun parse(o: JSONObject, title: String = ""): GameSpec {
            val qo = o.optJSONObject("q") ?: JSONObject()
            val q = HashMap<String, Float>()
            qo.keys().forEach { k -> q[k] = qo.optDouble(k, 40.0).toFloat() }
            return GameSpec(o.optLong("seed", 1L), o.optString("kind", "game"), o.optString("genre", "platformer"),
                o.optString("scope", "small"), q, o.optDouble("progress", 1.0).toFloat(), o.optDouble("bugs", 0.0).toFloat(), title)
        }
    }
}

/** Szybki generator liczb losowych (xorshift) – gry są powtarzalne dla tego samego ziarna. */
class Rng(seed: Long) {
    private var s = seed xor 0x5DEECE66DL or 1L
    fun nextLong(): Long { s = s xor (s shl 13); s = s xor (s ushr 7); s = s xor (s shl 17); return s }
    fun f(): Float = ((nextLong() ushr 40).toFloat() / (1L shl 24).toFloat())
    fun f(a: Float, b: Float) = a + (b - a) * f()
    fun i(n: Int): Int = if (n <= 0) 0 else ((nextLong() ushr 33) % n).toInt()
    fun chance(p: Float) = f() < p
    fun <T> pick(l: List<T>): T = l[i(l.size)]
}

/** Paleta gry z ziarna; lepsza grafika = więcej odcieni i kontrastu (kolory ARGB). */
class Palette(spec: GameSpec) {
    private val rng = Rng(spec.seed * 31 + 7)
    val hue = rng.f(0f, 360f)
    private val rich = spec.art
    val skyTop = hsv(hue + 200f, 0.35f + 0.3f * rich, 0.25f + 0.25f * rich)
    val skyBottom = hsv(hue + 230f, 0.25f + 0.25f * rich, 0.45f + 0.3f * rich)
    val ground = hsv(hue + 90f, 0.4f + 0.2f * rich, 0.35f + 0.2f * rich)
    val groundDark = hsv(hue + 90f, 0.5f, 0.2f + 0.1f * rich)
    val hero = hsv(hue, 0.7f, 0.95f)
    val enemy = hsv(hue + 150f, 0.75f, 0.9f)
    val enemy2 = hsv(hue + 180f, 0.65f, 0.85f)
    val accent = hsv(hue + 50f, 0.85f, 1f)
    val coin = hsv(48f, 0.85f, 1f)
    val ui = hsv(hue + 20f, 0.2f, 0.95f)
    val detail: Float = rich

    companion object {
        fun hsv(h: Float, s: Float, v: Float, a: Float = 1f): Int {
            val hh = ((h % 360f) + 360f) % 360f / 60f
            val c = v * s
            val x = c * (1 - abs(hh % 2 - 1))
            val (r, g, b) = when (hh.toInt()) {
                0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
                3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
            }
            val m = v - c
            fun ch(t: Float) = ((t + m) * 255f).toInt().coerceIn(0, 255)
            return ((a * 255).toInt().coerceIn(0, 255) shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
        }
    }
}

/** Sterowanie z ekranu w jednostkach świata (szerokość 100, wysokość [Game.H]). */
class Input {
    var down = false
    var x = 50f
    var y = 80f
    val taps = ArrayList<Pair<Float, Float>>()
    var left = false
    var right = false
    var jump = false
    fun clearTaps() = taps.clear()
}

class Particle(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, val color: Int, val size: Float)

enum class GameState { PLAYING, LEVEL_DONE, WON, LOST }

/** Wspólne dla gatunków: punkty, życia, poziomy, cząsteczki, wstrząsy i „glitche” z błędów w kodzie. */
abstract class Game(val spec: GameSpec) {
    companion object {
        const val W = 100f
        const val H = 160f

        fun create(spec: GameSpec): Game = when (spec.genre) {
            "shooter" -> Shooter(spec)
            "racing" -> Racing(spec)
            "puzzle" -> Match3(spec)
            "tower" -> TowerDefense(spec)
            "dungeon" -> Dungeon(spec)
            "rhythm" -> Rhythm(spec)
            else -> Platformer(spec)
        }
    }

    val rng = Rng(spec.seed)
    val pal = Palette(spec)
    var score = 0
    var lives = 3
    var level = 1
    var state = GameState.PLAYING
    var time = 0f
    var levelTimer = 0f
    var shake = 0f
    var flash = 0f
    val particles = ArrayList<Particle>()
    /** Zdarzenia dźwiękowe z tej klatki (syntezator gra je jako efekty). */
    val sfx = ArrayList<String>()
    /** Aktywny glitch graficzny (0 = brak) – częstszy przy słabym kodzie i wielu błędach. */
    var glitch = 0f
    var glitchSeed = 0L
    private val glitchRate = (0.004f + spec.bugs * 0.02f + (1f - spec.code) * 0.03f).coerceAtMost(0.25f)
    /** Krótki samouczek na start – lepsze dopracowanie = lepsze podpowiedzi. */
    abstract val hint: String
    abstract val genreName: String
    open val hud: String get() = "Poziom $level/${spec.levels}"

    fun update(dt: Float, input: Input) {
        val d = dt.coerceIn(0f, 0.05f)
        time += d
        if (state == GameState.LEVEL_DONE) {
            levelTimer += d
            if (levelTimer > 1.6f || input.taps.isNotEmpty()) {
                levelTimer = 0f
                level += 1
                if (level > spec.levels) { state = GameState.WON; sfx += "win" } else { state = GameState.PLAYING; startLevel() }
            }
            input.clearTaps()
            stepParticles(d)
            return
        }
        if (state != GameState.PLAYING) { input.clearTaps(); stepParticles(d); return }
        if (glitch > 0f) glitch -= d else if (rng.chance(glitchRate * d)) { glitch = rng.f(0.1f, 0.5f); glitchSeed = rng.nextLong() }
        step(d, input)
        input.clearTaps()
        stepParticles(d)
        shake = max(0f, shake - d * 3f)
        flash = max(0f, flash - d * 2f)
    }

    protected abstract fun step(dt: Float, input: Input)
    abstract fun startLevel()

    protected fun levelDone() {
        state = GameState.LEVEL_DONE
        levelTimer = 0f
        score += 100 * level
        sfx += "level"
        burst(W / 2, H / 2, pal.accent, 30)
    }

    protected fun hurt() {
        lives -= 1
        sfx += "hit"
        shake = 0.3f + 0.5f * spec.polish
        flash = 0.5f
        if (lives <= 0) { state = GameState.LOST; sfx += "lose" }
    }

    fun burst(x: Float, y: Float, color: Int, n: Int) {
        // Grafika i dopracowanie decydują, ile „soku” jest w efektach.
        val count = (n * (0.3f + 0.7f * max(spec.art, spec.polish))).toInt()
        repeat(count) {
            val a = rng.f(0f, 6.283f)
            val s = rng.f(10f, 45f)
            particles += Particle(x, y, kotlin.math.cos(a) * s, kotlin.math.sin(a) * s, rng.f(0.3f, 0.8f), color, rng.f(0.6f, 1.6f))
        }
        if (particles.size > 300) particles.subList(0, particles.size - 300).clear()
    }

    private fun stepParticles(dt: Float) {
        val it = particles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.life <= 0f) { it.remove(); continue }
            p.x += p.vx * dt; p.y += p.vy * dt; p.vy += 40f * dt
        }
    }
}

fun dist(ax: Float, ay: Float, bx: Float, by: Float): Float = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))
fun clamp(v: Float, a: Float, b: Float) = min(b, max(a, v))
