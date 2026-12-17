package pl.virtualexchange

import org.junit.Assert.assertTrue
import org.junit.Test
import pl.virtualexchange.games.Game
import pl.virtualexchange.games.GameSpec
import pl.virtualexchange.games.GameState
import pl.virtualexchange.games.Input
import pl.virtualexchange.games.Match3
import pl.virtualexchange.games.Music
import pl.virtualexchange.games.Platformer
import pl.virtualexchange.games.Rng

/** Każdy gatunek i każda jakość: tysiące klatek z losowym sterowaniem bez wyjątków, gry dają się ruszyć z miejsca. */
class GamesTest {
    private val genres = listOf("platformer", "shooter", "racing", "puzzle", "tower", "dungeon", "rhythm")

    private fun spec(genre: String, q: Float, seed: Long, scope: String = "medium", progress: Float = 1f) = GameSpec(
        seed, "game", genre, scope, mapOf("design" to q, "code" to q, "art" to q, "sound" to q, "polish" to q), progress, (100 - q) / 20f)

    @Test fun everyGenreRunsWithRandomInput() {
        for (g in genres) for (q in listOf(5f, 45f, 95f)) for (seed in listOf(1L, 77L, 123456L)) {
            val game = Game.create(spec(g, q, seed, if (q > 50) "large" else "small", if (q < 10) 0.6f else 1f))
            val r = Rng(seed + 5)
            val input = Input()
            repeat(60 * 90) { frame ->
                input.down = r.chance(0.6f); input.x = r.f(0f, 100f); input.y = r.f(0f, 160f)
                input.left = r.chance(0.2f); input.right = r.chance(0.6f); input.jump = r.chance(0.3f)
                if (frame % 7 == 0) input.taps += r.f(0f, 100f) to r.f(0f, 160f)
                game.update(1f / 60f, input)
                game.sfx.clear()
                if (game.state == GameState.LOST || game.state == GameState.WON) return@repeat
            }
            assertTrue("$g q=$q", game.score > 0 || game.level > 1 || game.time > 10f)
        }
    }

    @Test fun match3AlwaysHasAMoveAndPlatformerFinishes() {
        for (seed in 1L..30L) assertTrue((Game.create(spec("puzzle", 60f, seed)) as Match3).hasMove())
        // Prosty „tester”: biegnie w prawo i skacze przed przeszkodą albo przepaścią – w dobrze zaprojektowanej
        // platformówce zwykle dochodzi do flagi (poziomy są budowane tak, by każda przerwa była w zasięgu skoku).
        var finished = 0
        for (seed in 1L..20L) {
            val g = Game.create(spec("platformer", 80f, seed, "small")) as Platformer
            val input = Input()
            repeat(60 * 150) { f ->
                val px = g.player.x + g.player.w
                val danger = g.enemies.any { it.alive && it.r.x > px - 2 && it.r.x < px + 12 && Math.abs(it.r.y - g.player.y) < 20 } ||
                    g.spikes.any { it.x > px - 1 && it.x < px + 9 }
                val ground = g.platforms.any { !it.moving && px + 5 >= it.r.x && px + 5 <= it.r.x + it.r.w && it.r.y >= g.player.y + g.player.h - 1 && it.r.y < g.player.y + 40 }
                val wall = g.platforms.any { px + 3 >= it.r.x && px < it.r.x && it.r.y < g.player.y + g.player.h - 1 }
                input.right = true
                input.jump = (danger || !ground || wall) && f % 20 < 14
                g.update(1f / 60f, input)
            }
            if (g.level > 1 || g.state == GameState.WON) finished++
        }
        assertTrue("ukończone $finished/20", finished >= 10)
    }

    @Test fun musicDependsOnSoundQuality() {
        val good = Music(5, 0.9f); val bad = Music(5, 0.1f)
        assertTrue(good.voices > bad.voices && good.drums && !bad.drums)
        assertTrue(good.melody.isNotEmpty() && good.lengthSec > 5f)
    }

    @Test fun filmsHaveScenesForEveryGenre() {
        for (g in listOf("comedy", "adventure", "scifi", "fairy", "mystery")) for (q in listOf(10f, 90f)) {
            val spec = GameSpec(9, "anim", g, "medium", mapOf("story" to q, "motion" to q, "art" to q, "sound" to q, "polish" to q), 1f, 0f, "Test")
            val f = pl.virtualexchange.games.Film(spec)
            assertTrue(f.scenes.size >= 3 && f.total > 15f)
            var t = 0f
            while (t < f.total) { f.at(t); f.ease(t % 1f); t += 0.5f }
        }
    }
}
