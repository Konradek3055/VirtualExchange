package pl.virtualexchange.games

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Muzyka gry z ziarna: tempo, skala, melodia, bas i perkusja. Lepszy dźwiękowiec = bogatsza aranżacja
 * i więcej wariacji; słaby = jeden głos i powtarzalny motyw. Ta sama partytura steruje grą rytmiczną.
 */
class Music(seed: Long, quality: Float, designQ: Float = 0.5f, part: Int = 0) {
    class Note(val step: Int, val midi: Int, val len: Int, val lane: Int)

    val bpm: Int
    val steps: Int                    // ósemki
    val melody = ArrayList<Note>()
    val bass = ArrayList<Note>()
    val drums: Boolean = quality > 0.35f
    val voices: Int = when { quality > 0.7f -> 3; quality > 0.4f -> 2; else -> 1 }
    val wave: Int = if (quality > 0.55f) 1 else 0      // 0 kwadrat, 1 trójkąt + kwadrat
    val detune: Float = if (quality < 0.25f) 0.012f else 0f
    val stepSec: Float get() = 30f / bpm

    init {
        val r = Rng(seed * 41 + part * 7 + 3)
        bpm = 88 + r.i(48) + part * 4
        val minor = r.chance(0.5f)
        val scale = if (minor) intArrayOf(0, 3, 5, 7, 10) else intArrayOf(0, 2, 4, 7, 9)
        val root = 57 + r.i(7)
        val bars = 8 + 4 * part.coerceAtMost(4)
        steps = bars * 8
        // Motyw 2 takty; lepsza jakość = więcej wariacji motywu.
        val motif = ArrayList<Pair<Int, Int>>()     // (krok w motywie, stopień skali)
        var s = 0
        while (s < 16) {
            val deg = r.i(7)
            motif += s to deg
            s += if (designQ > 0.5f && r.chance(0.35f)) 1 else 2
        }
        for (bar2 in 0 until bars / 2) {
            val vary = quality > 0.4f && bar2 % 2 == 1
            val shift = if (vary) r.i(3) - 1 else 0
            for ((st, deg) in motif) {
                if (vary && r.chance(0.2f * quality)) continue
                val d = (deg + shift).coerceAtLeast(0)
                val midi = root + 12 * (d / scale.size) + scale[d % scale.size]
                melody += Note(bar2 * 16 + st, midi, 1, d % 4)
            }
            for (b in 0 until 4) bass += Note(bar2 * 16 + b * 4, root - 12 + scale[listOf(0, 0, 3, 4)[ (bar2 + b) % 4 ] % scale.size], 3, 0)
        }
    }

    fun seconds(step: Int): Float = step * stepSec
    val lengthSec: Float get() = seconds(steps)
}

class Rhythm(spec: GameSpec) : Game(spec) {
    override val genreName = "Rytmiczna"
    override val hint get() = if (spec.polish > 0.5f) "Stukaj w tor, gdy nuta dojdzie do linii. Trafiaj w rytm, buduj kombo, nie trać energii."
        else "Stukaj w rytm."

    class Hit(val t: Float, val lane: Int, var state: Int = 0)    // 0 czeka, 1 trafiona, 2 pudło
    val lanes = 4
    val hitY = 132f
    var music = Music(spec.seed, spec.sound, spec.design, 0)
    val notes = ArrayList<Hit>()
    var songTime = -2f
    var travel = 1.6f
    var combo = 0
    var best = 0
    var energy = 100f
    var perfect = 0
    var good = 0
    var miss = 0
    var judge = ""
    var judgeTimer = 0f
    val laneFlash = FloatArray(4)
    /** Zmienia się przy każdym nowym utworze – syntezator zaczyna wtedy od początku. */
    var songId = 0

    init { startLevel() }

    override val hud get() = "Utwór $level/${spec.levels} · kombo $combo · ⚡ ${energy.toInt()}%"

    override fun startLevel() {
        music = Music(spec.seed, spec.sound, spec.design, level - 1)
        notes.clear()
        val density = 0.55f + 0.1f * level
        val r = Rng(spec.seed + level * 77)
        val cut = (music.steps * spec.contentScale).toInt()
        for (n in music.melody) {
            if (n.step >= cut) continue
            if (n.step % 2 == 1 && spec.design < 0.5f) continue
            if (!r.chance(density)) continue
            notes += Hit(music.seconds(n.step), n.lane)
        }
        travel = max(0.9f, 1.7f - 0.1f * level)
        songTime = -2f
        combo = 0
        songId++
    }

    override fun step(dt: Float, input: Input) {
        songTime += dt
        for (i in 0 until lanes) laneFlash[i] = max(0f, laneFlash[i] - dt * 4f)
        judgeTimer = max(0f, judgeTimer - dt)
        for ((x, y) in input.taps) {
            if (y < 40f) continue
            val lane = (x / (W / lanes)).toInt().coerceIn(0, lanes - 1)
            laneFlash[lane] = 1f
            val target = notes.filter { it.state == 0 && it.lane == lane }.minByOrNull { abs(it.t - songTime) }
            val d = if (target == null) 9f else abs(target.t - songTime)
            val win = 0.09f + 0.04f * (1f - spec.design)
            when {
                target != null && d < win -> { target.state = 1; perfect++; combo++; score += 30 + combo; judge = "Idealnie!"; energy = min(100f, energy + 2f); burst(lane * 25f + 12.5f, hitY, pal.accent, 8) }
                target != null && d < win * 2f -> { target.state = 1; good++; combo++; score += 15 + combo / 2; judge = "Dobrze"; energy = min(100f, energy + 1f) }
                else -> { combo = 0; energy -= 3f; judge = "Za wcześnie" }
            }
            judgeTimer = 0.5f
        }
        for (n in notes) if (n.state == 0 && songTime - n.t > 0.25f) {
            n.state = 2; miss++; combo = 0; energy -= 8f; judge = "Pudło"; judgeTimer = 0.5f; shake = 0.06f * spec.polish
        }
        best = max(best, combo)
        if (energy <= 0f) { hurt(); energy = 60f; if (state == GameState.PLAYING) startLevel() }
        else if (songTime > (notes.lastOrNull()?.t ?: 0f) + 1.2f) levelDone()
    }

    /** Pozycja nuty na ekranie (y) – spada z góry na linię trafienia. */
    fun noteY(n: Hit): Float = hitY - (n.t - songTime) / travel * (hitY - 10f)
}
