package pl.virtualexchange.games

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private fun c(argb: Int, alpha: Float = 1f) = Color(argb).copy(alpha = alpha.coerceIn(0f, 1f) * Color(argb).alpha)

/** Odtwarzacz produkcji studia: gra albo film, zależnie od projektu. */
@Composable
fun StudioPlayer(title: String, studio: String, spec: GameSpec, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Color(0xFF05070C))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("✕", color = Color.White, fontSize = 20.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onClose() }.padding(8.dp))
            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(studio, color = Color(0xFF8A93A6), fontSize = 11.sp, maxLines = 1)
            }
        }
        if (spec.kind == "anim") FilmPlayer(spec.copyTitle(title)) else GameRunner(spec)
    }
}

private fun GameSpec.copyTitle(t: String) = GameSpec(seed, kind, genre, scope, q, progress, bugs, t)

@Composable
private fun rememberSynth(): Synth {
    val synth = remember { Synth() }
    DisposableEffect(Unit) { onDispose { synth.stop() } }
    return synth
}

// ====================================================================== gra

@Composable
fun ColumnScope.GameRunner(spec: GameSpec) {
    var game by remember(spec.seed, spec.genre) { mutableStateOf(Game.create(spec)) }
    val input = remember(game) { Input() }
    var frame by remember { mutableLongStateOf(0L) }
    var muted by remember { mutableStateOf(false) }
    val synth = rememberSynth()
    var songKey by remember { mutableStateOf(-1) }
    LaunchedEffect(game) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else (now - last) / 1e9f
                last = now
                game.update(dt, input)
                synth.muted = muted
                for (s in game.sfx) synth.sfx(s)
                game.sfx.clear()
                frame = now
            }
            // Muzyka: utwór gry rytmicznej zgrany z nutami; w innych gatunkach motyw z ziarna i poziomu.
            val g = game
            val key = if (g is Rhythm) g.songId * 1000 else g.level
            if (key != songKey) {
                songKey = key
                synth.play(if (g is Rhythm) g.music else Music(spec.seed, spec.sound, spec.design, (g.level - 1) % 3))
            }
        }
    }
    Box(Modifier.fillMaxWidth().weight(1f)) {
        Canvas(Modifier.fillMaxSize().pointerInput(game) {
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent()
                    val scale = min(size.width / Game.W, size.height / Game.H)
                    val ox = (size.width - Game.W * scale) / 2f
                    val oy = (size.height - Game.H * scale) / 2f
                    fun wx(x: Float) = (x - ox) / scale
                    fun wy(y: Float) = (y - oy) / scale
                    val pressed = ev.changes.filter { it.pressed }
                    input.down = pressed.isNotEmpty()
                    pressed.firstOrNull()?.let { input.x = wx(it.position.x); input.y = wy(it.position.y) }
                    for (ch in ev.changes) if (ch.pressed && !ch.previousPressed) input.taps += wx(ch.position.x) to wy(ch.position.y)
                    if (game is Platformer) {
                        input.left = pressed.any { wy(it.position.y) > Game.H - 30f && wx(it.position.x) < 25f }
                        input.right = pressed.any { wy(it.position.y) > Game.H - 30f && wx(it.position.x) in 25f..50f }
                        input.jump = pressed.any { wy(it.position.y) > Game.H - 30f && wx(it.position.x) > 62f }
                    }
                    ev.changes.forEach { it.consume() }
                }
            }
        }) {
            if (frame < 0L) return@Canvas
            val g = game
            val scale = min(size.width / Game.W, size.height / Game.H)
            val ox = (size.width - Game.W * scale) / 2f
            val oy = (size.height - Game.H * scale) / 2f
            val shake = if (g.shake > 0f) g.shake * 2.5f else 0f
            val sx = if (shake > 0f) (g.rng.f() - 0.5f) * shake * scale else 0f
            val sy = if (shake > 0f) (g.rng.f() - 0.5f) * shake * scale else 0f
            translate(ox + sx, oy + sy) {
                // Wszystko rysujemy w jednostkach świata ×scale.
                drawGame(g, scale)
                if (g.glitch > 0f) drawGlitch(g, scale)
                if (g.flash > 0f) drawRect(Color.Red.copy(alpha = g.flash * 0.35f), Offset.Zero, Size(Game.W * scale, Game.H * scale))
            }
        }
        Column(Modifier.align(Alignment.TopCenter).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(game.hud, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
            val g = game
            if (g is Rhythm && g.judgeTimer > 0f) Text(g.judge, color = Color(g.pal.accent), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (g is Dungeon && g.log.isNotEmpty()) Text(g.log, color = Color(0xFFDDE3EE), fontSize = 11.sp)
            if (g.time < 4f && g.level == 1) Text(g.hint, color = Color(0xFFDDE3EE), fontSize = 12.sp, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(8.dp)).padding(8.dp))
        }
        Text(if (muted) "🔇" else "🔊", fontSize = 18.sp, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clickable { muted = !muted })
        val st = game.state
        if (st != GameState.PLAYING) {
            Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(14.dp)).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(when (st) { GameState.WON -> "Wygrana!"; GameState.LOST -> "Koniec gry"; else -> "Poziom ukończony!" },
                    color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Wynik: ${game.score}", color = Color(0xFFDDE3EE), fontSize = 14.sp)
                if (st == GameState.WON || st == GameState.LOST) {
                    Text("Zagraj jeszcze raz", color = Color(game.pal.accent), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 12.dp).clickable { game = Game.create(spec) }.padding(8.dp))
                }
            }
        }
    }
}

private fun DrawScope.drawGlitch(g: Game, s: Float) {
    val r = Rng(g.glitchSeed + (g.time * 20).toLong())
    repeat(3) {
        val y = r.f(0f, Game.H)
        drawRect(c(Palette.hsv(r.f(0f, 360f), 0.9f, 1f), 0.35f), Offset(0f, y * s), Size(Game.W * s, r.f(1f, 5f) * s))
    }
}

private fun DrawScope.sky(g: Game, s: Float) {
    if (g.pal.detail > 0.4f) drawRect(Brush.verticalGradient(listOf(c(g.pal.skyTop), c(g.pal.skyBottom)), 0f, Game.H * s), Offset.Zero, Size(Game.W * s, Game.H * s))
    else drawRect(c(g.pal.skyBottom), Offset.Zero, Size(Game.W * s, Game.H * s))
}

private fun DrawScope.eyes(x: Float, y: Float, s: Float, dir: Float = 1f, size: Float = 1f) {
    drawCircle(Color.White, 0.9f * size * s, Offset((x - 0.9f * size) * s, y * s))
    drawCircle(Color.White, 0.9f * size * s, Offset((x + 0.9f * size) * s, y * s))
    drawCircle(Color.Black, 0.45f * size * s, Offset((x - 0.9f * size + 0.3f * dir) * s, y * s))
    drawCircle(Color.Black, 0.45f * size * s, Offset((x + 0.9f * size + 0.3f * dir) * s, y * s))
}

private fun DrawScope.particles(g: Game, s: Float, dx: Float = 0f) {
    for (p in g.particles) drawCircle(c(p.color, min(1f, p.life * 2f)), p.size * s * 0.5f, Offset((p.x - dx) * s, p.y * s))
}

private fun DrawScope.box(color: Color, x: Float, y: Float, w: Float, h: Float, s: Float, round: Float = 0f) {
    if (round > 0f) drawRoundRect(color, Offset(x * s, y * s), Size(w * s, h * s), CornerRadius(round * s))
    else drawRect(color, Offset(x * s, y * s), Size(w * s, h * s))
}

private fun DrawScope.drawGame(g: Game, s: Float) {
    clipRectWorld(s) {
        when (g) {
            is Platformer -> drawPlatformer(g, s)
            is Shooter -> drawShooter(g, s)
            is Racing -> drawRacing(g, s)
            is Match3 -> drawMatch3(g, s)
            is TowerDefense -> drawTower(g, s)
            is Dungeon -> drawDungeon(g, s)
            is Rhythm -> drawRhythm(g, s)
        }
    }
}

private inline fun DrawScope.clipRectWorld(s: Float, block: DrawScope.() -> Unit) {
    drawContext.canvas.save()
    drawContext.canvas.clipRect(0f, 0f, Game.W * s, Game.H * s)
    block()
    drawContext.canvas.restore()
}

private fun DrawScope.drawPlatformer(g: Platformer, s: Float) {
    sky(g, s)
    val cam = g.camX
    val fancy = g.pal.detail > 0.45f
    if (fancy) {
        // Paralaksa: odległe wzgórza i chmury
        for (i in 0 until 8) {
            val hx = (i * 40f - cam * 0.3f) % 320f - 20f
            drawCircle(c(g.pal.groundDark, 0.45f), 26f * s, Offset(hx * s, 128f * s))
        }
        for (i in 0 until 5) {
            val cx = ((i * 57f - cam * 0.15f) % 200f + 200f) % 200f - 20f
            drawCircle(Color.White.copy(alpha = 0.5f), 4f * s, Offset(cx * s, (25f + i * 7f) * s))
            drawCircle(Color.White.copy(alpha = 0.5f), 5f * s, Offset((cx + 5f) * s, (24f + i * 7f) * s))
        }
    }
    for (p in g.platforms) {
        val x = p.r.x - cam
        if (x > Game.W || x + p.r.w < 0f) continue
        box(c(g.pal.ground), x, p.r.y, p.r.w, p.r.h, s)
        if (fancy) box(c(g.pal.ground).copy(red = min(1f, c(g.pal.ground).red + 0.15f), green = min(1f, c(g.pal.ground).green + 0.2f)), x, p.r.y, p.r.w, 2f, s)
        if (g.pal.detail > 0.7f && !p.moving) for (k in 0 until (p.r.w / 6f).toInt()) drawCircle(c(g.pal.groundDark, 0.6f), 0.6f * s, Offset((x + 3f + k * 6f) * s, (p.r.y + 6f + (k % 3) * 5f) * s))
    }
    for (sp in g.spikes) {
        val x = sp.x - cam
        val path = Path().apply { moveTo(x * s, (sp.y + sp.h) * s); lineTo((x + sp.w / 2) * s, sp.y * s); lineTo((x + sp.w) * s, (sp.y + sp.h) * s); close() }
        drawPath(path, Color(0xFFDDDDDD))
    }
    for (sp in g.springs) box(c(g.pal.accent), sp.x - cam, sp.y, sp.w, sp.h, s, 1f)
    for (cn in g.coins) if (!cn.taken) {
        val wob = if (g.spec.polish > 0.4f) sin(g.time * 4f + cn.x) * 0.6f else 0f
        drawCircle(c(g.pal.coin), 1.6f * s, Offset((cn.x - cam) * s, (cn.y + wob) * s))
        if (fancy) drawCircle(Color.White.copy(alpha = 0.6f), 0.5f * s, Offset((cn.x - cam - 0.5f) * s, (cn.y + wob - 0.5f) * s))
    }
    for (e in g.enemies) if (e.alive) {
        val x = e.r.x - cam
        if (e.flyer) {
            drawCircle(c(g.pal.enemy2), 2.5f * s, Offset((x + 2.5f) * s, (e.r.y + 2f) * s))
            val flap = sin(g.time * 15f) * 1.5f
            drawLine(c(g.pal.enemy2), Offset((x) * s, (e.r.y + 1f) * s), Offset((x - 2f) * s, (e.r.y + flap) * s), 0.8f * s)
            drawLine(c(g.pal.enemy2), Offset((x + 5f) * s, (e.r.y + 1f) * s), Offset((x + 7f) * s, (e.r.y + flap) * s), 0.8f * s)
        } else box(c(g.pal.enemy), x, e.r.y, e.r.w, e.r.h, s, if (fancy) 1.5f else 0f)
        if (g.pal.detail > 0.3f) eyes(x + 2.5f, e.r.y + 1.8f, s, if (e.vx >= 0) 1f else -1f, 0.7f)
    }
    // Flaga
    val fx = g.goalX - cam
    box(Color(0xFFEEEEEE), fx, 60f, 0.8f, 80f, s)
    drawPath(Path().apply { moveTo((fx + 0.8f) * s, 60f * s); lineTo((fx + 9f) * s, 64f * s); lineTo((fx + 0.8f) * s, 68f * s); close() }, c(g.pal.accent))
    // Bohater
    val p = g.player
    if (g.invuln <= 0f || ((g.time * 10).toInt() % 2 == 0)) {
        val squash = if (g.spec.polish > 0.5f && !g.onGround) 1f + min(0.2f, abs(g.vy) / 500f) else 1f
        val h = p.h * squash; val w = p.w / squash
        box(c(g.pal.hero), p.x - cam + (p.w - w) / 2, p.y + p.h - h, w, h, s, if (fancy) 1.2f else 0f)
        eyes(p.x - cam + p.w / 2 + g.facing * 0.6f, p.y + 2f, s, g.facing, 0.8f)
    }
    particles(g, s, cam)
    // Przyciski
    box(Color.White.copy(alpha = 0.12f), 2f, Game.H - 26f, 20f, 22f, s, 4f)
    box(Color.White.copy(alpha = 0.12f), 27f, Game.H - 26f, 20f, 22f, s, 4f)
    box(Color.White.copy(alpha = 0.12f), 66f, Game.H - 26f, 32f, 22f, s, 4f)
    drawPath(Path().apply { moveTo(16f * s, (Game.H - 21f) * s); lineTo(8f * s, (Game.H - 15f) * s); lineTo(16f * s, (Game.H - 9f) * s); close() }, Color.White.copy(alpha = 0.7f))
    drawPath(Path().apply { moveTo(33f * s, (Game.H - 21f) * s); lineTo(41f * s, (Game.H - 15f) * s); lineTo(33f * s, (Game.H - 9f) * s); close() }, Color.White.copy(alpha = 0.7f))
    drawPath(Path().apply { moveTo(76f * s, (Game.H - 9f) * s); lineTo(82f * s, (Game.H - 21f) * s); lineTo(88f * s, (Game.H - 9f) * s); close() }, Color.White.copy(alpha = 0.7f))
}

private fun DrawScope.drawShooter(g: Shooter, s: Float) {
    drawRect(Brush.verticalGradient(listOf(c(Palette.hsv(g.pal.hue + 220f, 0.6f, 0.08f)), c(Palette.hsv(g.pal.hue + 260f, 0.6f, 0.12f + 0.15f * g.pal.detail))), 0f, Game.H * s),
        Offset.Zero, Size(Game.W * s, Game.H * s))
    for (st in g.stars) drawCircle(Color.White.copy(alpha = st[2] * 0.8f), st[2] * 0.6f * s, Offset(st[0] * s, st[1] * s))
    for (e in g.enemies) {
        val col = c(if (e.kind == 1) g.pal.enemy2 else g.pal.enemy)
        when (e.kind) {
            9 -> {
                drawCircle(c(g.pal.enemy), e.size * s, Offset(e.x * s, e.y * s))
                drawCircle(c(g.pal.accent), e.size * 0.45f * s, Offset(e.x * s, e.y * s))
                eyes(e.x, e.y - 3f, s, 0f, 2f)
            }
            2 -> drawPath(Path().apply { moveTo(e.x * s, (e.y + e.size) * s); lineTo((e.x - e.size) * s, (e.y - e.size) * s); lineTo((e.x + e.size) * s, (e.y - e.size) * s); close() }, col)
            else -> {
                drawCircle(col, e.size * 0.8f * s, Offset(e.x * s, e.y * s))
                if (g.pal.detail > 0.4f) eyes(e.x, e.y - 0.5f, s, 0f, 0.7f)
            }
        }
    }
    for (sh in g.shots) box(c(g.pal.accent), sh.x - 0.4f, sh.y - 2f, 0.8f, 3f, s)
    for (sh in g.enemyShots) drawCircle(c(g.pal.enemy2), 1f * s, Offset(sh.x * s, sh.y * s))
    for (p in g.powers) drawCircle(c(if (p.kind == 0) g.pal.coin else g.pal.ui), 2f * s, Offset(p.x * s, p.y * s), style = Stroke(0.7f * s))
    if (g.invuln <= 0f || ((g.time * 10).toInt() % 2 == 0)) {
        val path = Path().apply { moveTo(g.px * s, (g.py - 5f) * s); lineTo((g.px - 4f) * s, (g.py + 4f) * s); lineTo((g.px + 4f) * s, (g.py + 4f) * s); close() }
        drawPath(path, c(g.pal.hero))
        if (g.pal.detail > 0.5f) drawCircle(c(g.pal.accent, 0.5f + 0.5f * sin(g.time * 30f)), 1.2f * s, Offset(g.px * s, (g.py + 5f) * s))
        if (g.shield > 0f) drawCircle(c(g.pal.ui, 0.5f), 7f * s, Offset(g.px * s, g.py * s), style = Stroke(0.6f * s))
    }
    particles(g, s)
}

private fun DrawScope.drawRacing(g: Racing, s: Float) {
    drawRect(c(Palette.hsv(g.pal.hue + 100f, 0.45f, 0.35f + 0.1f * g.pal.detail)), Offset.Zero, Size(Game.W * s, Game.H * s))
    val base = g.center(g.s)
    var y = 0f
    while (y < Game.H) {
        val at = g.s + (125f - y) * 2f
        val cx = 50f + (g.center(at) - base)
        val stripe = ((at / 12f).toInt() % 2 == 0)
        box(if (stripe) Color(0xFFD9D9D9) else Color(0xFFC62828), cx - g.roadW / 2 - 2f, y, g.roadW + 4f, 4.2f, s)
        box(Color(0xFF3A3D44), cx - g.roadW / 2, y, g.roadW, 4.2f, s)
        if (stripe) box(Color.White.copy(alpha = 0.7f), cx - 0.4f, y, 0.8f, 4.2f, s)
        if (abs(at - g.trackLen) < 4f) for (k in 0 until 8) box(if (k % 2 == 0) Color.White else Color.Black, cx - g.roadW / 2 + k * g.roadW / 8, y, g.roadW / 8, 2f, s)
        if (g.pal.detail > 0.55f && ((at / 30f).toInt() % 3 == 0)) drawCircle(c(g.pal.groundDark), 3f * s, Offset((cx - g.roadW / 2 - 9f) * s, y * s))
        y += 4f
    }
    fun screenY(at: Float) = 125f - (at - g.s) / 2f
    for (it in g.items) if (!it.used) {
        val yy = screenY(it.s); if (yy < -5f || yy > Game.H) continue
        val cx = 50f + (g.center(it.s) - base) + it.off
        if (it.kind == 1) drawPath(Path().apply { moveTo(cx * s, (yy - 3f) * s); lineTo((cx - 3f) * s, (yy + 2f) * s); lineTo((cx + 3f) * s, (yy + 2f) * s); close() }, c(g.pal.accent))
        else drawCircle(Color.Black.copy(alpha = 0.7f), 3f * s, Offset(cx * s, yy * s))
    }
    fun car(x: Float, yy: Float, col: Color) {
        box(Color.Black.copy(alpha = 0.3f), x - 2.6f, yy - 3.6f, 5.6f, 8.2f, s, 1.2f)
        box(col, x - 3f, yy - 4f, 6f, 8f, s, 1.2f)
        box(Color.White.copy(alpha = 0.6f), x - 2f, yy - 2.5f, 4f, 2f, s, 0.5f)
    }
    for (cr in g.cars) {
        val yy = screenY(cr.s); if (yy < -6f || yy > Game.H + 6f) continue
        car(50f + (g.center(cr.s) - base) + cr.lane, yy, c(cr.color))
    }
    car(50f + g.x, 125f, c(g.pal.hero))
    if (g.boost > 0f) drawCircle(c(g.pal.accent, 0.7f), 2f * s, Offset((50f + g.x) * s, 131f * s))
    particles(g, s)
}

private fun DrawScope.gem(g: Match3, v: Int, cx: Float, cy: Float, r: Float, s: Float) {
    val col = c(g.gemColor(v))
    val shape = if (g.pal.detail > 0.35f) g.base(v) else 0
    when (shape) {
        1 -> box(col, cx - r * 0.8f, cy - r * 0.8f, r * 1.6f, r * 1.6f, s, r * 0.3f)
        2 -> drawPath(Path().apply { moveTo(cx * s, (cy - r) * s); lineTo((cx + r) * s, cy * s); lineTo(cx * s, (cy + r) * s); lineTo((cx - r) * s, cy * s); close() }, col)
        3 -> drawPath(Path().apply { moveTo(cx * s, (cy - r) * s); lineTo((cx + r) * s, (cy + r * 0.8f) * s); lineTo((cx - r) * s, (cy + r * 0.8f) * s); close() }, col)
        4 -> drawCircle(col, r * s, Offset(cx * s, cy * s), style = Stroke(r * 0.55f * s))
        else -> drawCircle(col, r * 0.9f * s, Offset(cx * s, cy * s))
    }
    if (g.pal.detail > 0.6f) drawCircle(Color.White.copy(alpha = 0.45f), r * 0.25f * s, Offset((cx - r * 0.3f) * s, (cy - r * 0.35f) * s))
    if (v in 10..19) box(Color.White.copy(alpha = 0.85f), cx - r, cy - 0.4f, r * 2f, 0.8f, s)
    if (v >= 20) drawCircle(Color.White, r * 1.05f * s, Offset(cx * s, cy * s), style = Stroke(0.6f * s))
}

private fun DrawScope.drawMatch3(g: Match3, s: Float) {
    sky(g, s)
    box(Color.Black.copy(alpha = 0.3f), g.ox - 1f, g.oy - 1f, g.cols * g.cell + 2f, g.rows * g.cell + 2f, s, 2f)
    for (cc in 0 until g.cols) for (r in 0 until g.rows) {
        val x = g.ox + cc * g.cell; val y = g.oy + r * g.cell
        if ((cc + r) % 2 == 0) box(Color.White.copy(alpha = 0.05f), x, y, g.cell, g.cell, s)
        val v = g.grid[cc][r]
        if (v < 0) continue
        val sel = g.sel
        val selected = sel != null && sel.first == cc && sel.second == r
        val pulse = if (selected) 1f + 0.12f * sin(g.time * 10f) else 1f
        gem(g, v, x + g.cell / 2, y + g.cell / 2 + g.fall[cc][r], g.cell * 0.38f * pulse, s)
        if (selected) box(Color.White.copy(alpha = 0.25f), x, y, g.cell, g.cell, s, 2f)
    }
    // Pasek celu
    val frac = (g.levelScore.toFloat() / g.target).coerceIn(0f, 1f)
    box(Color.White.copy(alpha = 0.15f), 8f, 147f, 84f, 3f, s, 1.5f)
    box(c(g.pal.accent), 8f, 147f, 84f * frac, 3f, s, 1.5f)
    particles(g, s)
}

private fun DrawScope.drawTower(g: TowerDefense, s: Float) {
    drawRect(c(Palette.hsv(g.pal.hue + 100f, 0.35f, 0.3f + 0.1f * g.pal.detail)), Offset.Zero, Size(Game.W * s, Game.H * s))
    for ((cc, r) in g.path) box(c(Palette.hsv(g.pal.hue + 40f, 0.35f, 0.55f)), cc * g.cell, g.oy + r * g.cell, g.cell, g.cell, s)
    if (g.pal.detail > 0.5f) for (cc in 0 until g.cols) for (r in 0 until g.rows)
        if (!g.onPath(cc, r) && (cc * 7 + r * 3) % 5 == 0) drawCircle(c(g.pal.groundDark, 0.7f), 1.5f * s, Offset((cc * g.cell + 3f) * s, (g.oy + r * g.cell + 4f) * s))
    for (t in g.towers) {
        val x = t.c * g.cell; val y = g.oy + t.r * g.cell
        val col = c(when (t.type) { 1 -> g.pal.ui; 2 -> g.pal.enemy2; else -> g.pal.hero })
        box(Color.Black.copy(alpha = 0.3f), x + 1.5f, y + 2f, g.cell - 2f, g.cell - 2f, s, 2f)
        box(col, x + 1f, y + 1f, g.cell - 2f, g.cell - 2f, s, 2f)
        repeat(t.lvl) { box(Color.White, x + 2f + it * 2.4f, y + g.cell - 3f, 1.6f, 1.2f, s) }
    }
    for (b in g.bolts) drawLine(c(if (b.type == 1) g.pal.ui else g.pal.accent), Offset(b.x * s, b.y * s), Offset(b.tx * s, b.ty * s), 0.6f * s)
    for (m in g.mobs) {
        val col = c(when (m.kind) { 1 -> g.pal.enemy2; 2 -> g.pal.groundDark; else -> g.pal.enemy })
        drawCircle(col, (if (m.kind == 2) 3.4f else 2.6f) * s, Offset(m.x * s, m.y * s))
        if (m.slow > 0f) drawCircle(c(g.pal.ui, 0.6f), 3.6f * s, Offset(m.x * s, m.y * s), style = Stroke(0.4f * s))
        box(Color.Black.copy(alpha = 0.5f), m.x - 3f, m.y - 5f, 6f, 1f, s)
        box(Color(0xFF66DD66), m.x - 3f, m.y - 5f, 6f * (m.hp / m.max).coerceIn(0f, 1f), 1f, s)
    }
    // Pasek budowy
    val types = g.types
    val bw = Game.W / types.size
    val top = g.oy + g.rows * g.cell + 6f
    types.forEachIndexed { i, (_, cost, type) ->
        box(if (i == g.selected) c(g.pal.accent, 0.5f) else Color.White.copy(alpha = 0.12f), i * bw + 2f, top, bw - 4f, 12f, s, 3f)
        box(c(when (type) { 1 -> g.pal.ui; 2 -> g.pal.enemy2; else -> g.pal.hero }), i * bw + 5f, top + 3f, 6f, 6f, s, 1.5f)
        for (k in 0 until (cost / 30)) drawCircle(c(g.pal.coin), 0.8f * s, Offset((i * bw + 15f + k * 2.4f) * s, (top + 6f) * s))
    }
    particles(g, s)
}

private fun DrawScope.drawDungeon(g: Dungeon, s: Float) {
    drawRect(Color(0xFF07080C), Offset.Zero, Size(Game.W * s, Game.H * s))
    val floor = c(Palette.hsv(g.pal.hue + 30f, 0.15f + 0.2f * g.pal.detail, 0.35f))
    val wall = c(Palette.hsv(g.pal.hue + 30f, 0.25f, 0.18f + 0.1f * g.pal.detail))
    for (cc in 0 until g.cols) for (r in 0 until g.rows) {
        if (!g.seen[cc][r]) continue
        val vis = g.visible(cc, r)
        val x = cc * g.cell; val y = g.oy + r * g.cell
        val col = if (g.map[cc][r] == 1) floor else wall
        box(col.copy(alpha = if (vis) 1f else 0.4f), x, y, g.cell + 0.1f, g.cell + 0.1f, s)
        if (g.pal.detail > 0.5f && g.map[cc][r] == 0) box(Color.Black.copy(alpha = 0.25f), x, y + g.cell * 0.7f, g.cell, g.cell * 0.3f, s)
    }
    val (sc, sr) = g.stairs
    if (g.seen[sc][sr]) drawPath(Path().apply {
        val x = sc * g.cell; val y = g.oy + sr * g.cell
        moveTo((x + 1f) * s, (y + 1.5f) * s); lineTo((x + g.cell - 1f) * s, (y + 1.5f) * s); lineTo((x + g.cell / 2) * s, (y + g.cell - 1f) * s); close()
    }, c(g.pal.accent))
    for (it in g.items) if (!it.taken && g.visible(it.c, it.r)) {
        val x = it.c * g.cell + g.cell / 2; val y = g.oy + it.r * g.cell + g.cell / 2
        drawCircle(c(when (it.kind) { 0 -> 0xFFE53935.toInt(); 1 -> g.pal.coin; else -> g.pal.ui }), g.cell * 0.25f * s, Offset(x * s, y * s))
    }
    for (m in g.mobs) if (g.visible(m.c, m.r)) {
        val x = m.c * g.cell + g.cell / 2; val y = g.oy + m.r * g.cell + g.cell / 2
        drawCircle(if (m.hitFlash > 0f) Color.White else c(if (m.kind == 1) g.pal.enemy2 else g.pal.enemy), g.cell * (0.35f + 0.08f * m.kind) * s, Offset(x * s, y * s))
        if (g.pal.detail > 0.3f) eyes(x, y - 0.5f, s, 0f, 0.6f)
    }
    val px = g.pc * g.cell + g.cell / 2; val py = g.oy + g.pr * g.cell + g.cell / 2
    if (g.pal.detail > 0.5f) drawCircle(Brush.radialGradient(listOf(Color(0x33FFE0A0), Color.Transparent), Offset(px * s, py * s), g.sight * g.cell * s), g.sight * g.cell * s, Offset(px * s, py * s))
    drawCircle(c(g.pal.hero), g.cell * 0.38f * s, Offset(px * s, py * s))
    eyes(px, py - 0.5f, s, 0f, 0.6f)
    particles(g, s)
}

private fun DrawScope.drawRhythm(g: Rhythm, s: Float) {
    drawRect(Brush.verticalGradient(listOf(c(Palette.hsv(g.pal.hue + 260f, 0.6f, 0.1f)), c(Palette.hsv(g.pal.hue + 300f, 0.6f, 0.2f + 0.2f * g.pal.detail))), 0f, Game.H * s),
        Offset.Zero, Size(Game.W * s, Game.H * s))
    val lw = Game.W / g.lanes
    for (i in 0 until g.lanes) {
        val lane = c(Palette.hsv(g.pal.hue + i * 70f, 0.7f, 0.9f))
        box(lane.copy(alpha = 0.08f + 0.25f * g.laneFlash[i]), i * lw + 1f, 0f, lw - 2f, Game.H, s)
        drawCircle(lane.copy(alpha = 0.6f), lw * 0.32f * s, Offset((i * lw + lw / 2) * s, g.hitY * s), style = Stroke(0.8f * s))
    }
    // Puls w rytm muzyki (dopracowanie)
    if (g.spec.polish > 0.4f && g.songTime > 0f) {
        val beat = (g.songTime / (g.music.stepSec * 2f)) % 1f
        box(Color.White.copy(alpha = 0.18f * (1f - beat)), 0f, g.hitY - 0.6f, Game.W, 1.2f, s)
    } else box(Color.White.copy(alpha = 0.3f), 0f, g.hitY - 0.4f, Game.W, 0.8f, s)
    for (n in g.notes) {
        if (n.state == 1) continue
        val y = g.noteY(n)
        if (y < -5f || y > Game.H + 5f) continue
        val lane = c(Palette.hsv(g.pal.hue + n.lane * 70f, 0.7f, 0.95f))
        box(if (n.state == 2) Color.Gray.copy(alpha = 0.5f) else lane, n.lane * lw + 3f, y - 2f, lw - 6f, 4f, s, 2f)
    }
    particles(g, s)
}

// ====================================================================== film

@Composable
fun ColumnScope.FilmPlayer(spec: GameSpec) {
    val film = remember(spec.seed) { Film(spec) }
    var t by remember { mutableFloatStateOf(0f) }
    var playing by remember { mutableStateOf(true) }
    var muted by remember { mutableStateOf(false) }
    val synth = rememberSynth()
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    LaunchedEffect(playing) {
        if (playing) synth.play(film.music)
        var last = 0L
        while (playing) {
            withFrameNanos { now ->
                if (last != 0L) t = min(film.total, t + (now - last) / 1e9f)
                last = now
                synth.muted = muted
            }
            if (t >= film.total) { playing = false; synth.stop() }
        }
    }
    Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.Center) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            val s = size.width / 100f
            drawFilm(film, t, s, measurer)
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (playing) "❚❚" else "▶", color = Color.White, fontSize = 20.sp, modifier = Modifier.clickable {
                if (!playing && t >= film.total) t = 0f
                playing = !playing
                if (!playing) synth.stop()
            }.padding(8.dp))
            Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.2f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth((t / film.total).coerceIn(0f, 1f)).background(Color(film.pal.accent)))
            }
            Text(if (muted) "🔇" else "🔊", fontSize = 18.sp, modifier = Modifier.padding(start = 8.dp).clickable { muted = !muted })
        }
    }
}

private fun DrawScope.drawFilm(f: Film, t: Float, s: Float, measurer: androidx.compose.ui.text.TextMeasurer) {
    val H = 56.25f
    val at = f.at(t)
    if (at == null) {
        drawRect(Color.Black, Offset.Zero, size)
        val end = t > 3f
        val txt = if (end) "KONIEC\n\n${f.title}\nstudio · ${f.spec.genre}" else f.title
        val alpha = if (end) min(1f, (t - (f.total - 3f)) * 2f) else min(min(1f, t * 1.2f), (3f - t) * 2f)
        val layout = measurer.measure(androidx.compose.ui.text.AnnotatedString(txt), androidx.compose.ui.text.TextStyle(color = Color.White.copy(alpha = alpha.coerceIn(0f, 1f)),
            fontSize = (6f * s).toSp(), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center), constraints = androidx.compose.ui.unit.Constraints(maxWidth = size.width.toInt()))
        drawText(layout, topLeft = Offset((size.width - layout.size.width) / 2, (size.height - layout.size.height) / 2))
        return
    }
    val (si, st) = at
    val sc = f.scenes[si]
    val k = f.ease((st / sc.dur))
    drawContext.canvas.save()
    // Kamera: lekki najazd i panorama (animator)
    val z = 1f + (sc.zoom - 1f) * k
    drawContext.canvas.translate(size.width / 2, size.height / 2)
    drawContext.canvas.scale(z, z)
    drawContext.canvas.translate(-size.width / 2 - sc.pan * k * s, -size.height / 2)
    drawBackground(f, sc, s, H, t)
    for (b in sc.beats) drawActor(f, b, st, sc.dur, s, H)
    drawContext.canvas.restore()
    // Dymki i napisy
    val talk = sc.beats.firstOrNull { it.text.isNotEmpty() }
    if (talk != null && st > 0.4f) {
        val a = f.actors.getOrNull(talk.who)
        val layout = measurer.measure(androidx.compose.ui.text.AnnotatedString(talk.text), androidx.compose.ui.text.TextStyle(color = Color.Black,
            fontSize = (3.2f * s).toSp(), fontWeight = FontWeight.Medium), constraints = androidx.compose.ui.unit.Constraints(maxWidth = (size.width * 0.55f).toInt()))
        val x = ((posX(f, talk, st) - 10f) * s).coerceIn(4f, size.width - layout.size.width - 12f)
        val y = (H * 0.08f) * s
        drawRoundRect(Color.White.copy(alpha = 0.92f), Offset(x - 6f, y - 4f), Size(layout.size.width + 12f, layout.size.height + 8f), CornerRadius(3f * s))
        if (a != null) drawLine(Color.White.copy(alpha = 0.92f), Offset(x + 10f, y + layout.size.height + 4f), Offset(posX(f, talk, st) * s, (H * 0.55f) * s), 1.5f * s)
        drawText(layout, topLeft = Offset(x, y))
    }
    if (sc.caption.isNotEmpty() && talk == null) {
        val layout = measurer.measure(androidx.compose.ui.text.AnnotatedString(sc.caption), androidx.compose.ui.text.TextStyle(color = Color.White,
            fontSize = (3f * s).toSp(), textAlign = TextAlign.Center), constraints = androidx.compose.ui.unit.Constraints(maxWidth = (size.width * 0.9f).toInt()))
        drawRect(Color.Black.copy(alpha = 0.45f), Offset(0f, size.height - layout.size.height - 10f), Size(size.width, layout.size.height + 10f))
        drawText(layout, topLeft = Offset((size.width - layout.size.width) / 2, size.height - layout.size.height - 5f))
    }
    // Przejścia między scenami (dopracowanie)
    if (f.spec.polish > 0.5f) {
        val fade = min(st / 0.4f, (sc.dur - st) / 0.4f).coerceIn(0f, 1f)
        if (fade < 1f) drawRect(Color.Black.copy(alpha = 1f - fade), Offset.Zero, size)
    }
}

private fun posX(f: Film, b: Film.Beat, st: Float): Float {
    val k = f.ease(((st - b.t0) / (b.t1 - b.t0)).coerceIn(0f, 1f))
    return b.x0 + (b.x1 - b.x0) * k
}

private fun DrawScope.drawBackground(f: Film, sc: Film.Scene, s: Float, H: Float, t: Float) {
    val night = sc.night
    val top = if (night) Color(0xFF0B1026) else c(Palette.hsv(f.pal.hue + 200f, 0.45f, 0.85f))
    val bottom = if (night) Color(0xFF283058) else c(Palette.hsv(f.pal.hue + 190f, 0.2f, 0.98f))
    val W = 140f
    if (f.spec.art > 0.35f) drawRect(Brush.verticalGradient(listOf(top, bottom), 0f, H * s), Offset(-20f * s, 0f), Size(W * s, H * s))
    else drawRect(top, Offset(-20f * s, 0f), Size(W * s, H * s))
    val ground = c(Palette.hsv(f.pal.hue + 100f, 0.45f, if (night) 0.25f else 0.6f))
    val r = Rng(f.spec.seed + sc.bg.hashCode())
    when (sc.bg) {
        "space" -> {
            drawRect(Color(0xFF050714), Offset(-20f * s, 0f), Size(W * s, H * s))
            repeat(60) { drawCircle(Color.White.copy(alpha = r.f(0.3f, 1f)), r.f(0.1f, 0.4f) * s, Offset(r.f(-20f, 120f) * s, r.f(0f, H) * s)) }
            drawCircle(c(f.pal.accent), 9f * s, Offset(80f * s, 14f * s))
            if (f.spec.art > 0.5f) drawCircle(c(f.pal.accent, 0.4f), 13f * s, Offset(80f * s, 14f * s), style = Stroke(0.8f * s))
            drawRect(Color(0xFF3A3F55), Offset(-20f * s, H * 0.78f * s), Size(W * s, H * s))
        }
        "city", "lab", "kitchen" -> {
            repeat(9) { i ->
                val h = r.f(14f, 34f)
                val x = -20f + i * 16f
                drawRect(c(Palette.hsv(f.pal.hue + 220f, 0.2f, if (night) 0.18f else 0.45f)), Offset(x * s, (H * 0.78f - h) * s), Size(14f * s, h * s))
                if (f.spec.art > 0.45f) repeat((h / 5).toInt()) { w -> repeat(2) { cc ->
                    drawRect(if (night) Color(0xFFFFE082).copy(alpha = 0.8f) else Color.White.copy(alpha = 0.35f),
                        Offset((x + 2f + cc * 6f) * s, (H * 0.78f - h + 2f + w * 5f) * s), Size(3f * s, 2.5f * s)) } }
            }
            drawRect(Color(0xFF4A4F5A), Offset(-20f * s, H * 0.78f * s), Size(W * s, H * s))
        }
        "ocean" -> {
            drawRect(c(Palette.hsv(205f, 0.7f, 0.6f)), Offset(-20f * s, H * 0.6f * s), Size(W * s, H * s))
            repeat(8) { i -> drawCircle(Color.White.copy(alpha = 0.4f), 3f * s, Offset((i * 18f - 10f + sin(t + i) * 2f) * s, H * 0.62f * s)) }
            drawRect(Color(0xFFE6C98A), Offset(-20f * s, H * 0.8f * s), Size(W * s, H * s))
        }
        "mountains" -> {
            repeat(4) { i ->
                val x = -10f + i * 35f
                drawPath(Path().apply { moveTo((x - 25f) * s, H * 0.8f * s); lineTo(x * s, H * 0.2f * s); lineTo((x + 25f) * s, H * 0.8f * s); close() },
                    c(Palette.hsv(f.pal.hue + 220f, 0.2f, 0.5f - i * 0.05f)))
                if (f.spec.art > 0.4f) drawPath(Path().apply { moveTo((x - 6f) * s, H * 0.34f * s); lineTo(x * s, H * 0.2f * s); lineTo((x + 6f) * s, H * 0.34f * s); close() }, Color.White)
            }
            drawRect(ground, Offset(-20f * s, H * 0.78f * s), Size(W * s, H * s))
        }
        "castle" -> {
            drawRect(ground, Offset(-20f * s, H * 0.78f * s), Size(W * s, H * s))
            val stone = c(Palette.hsv(f.pal.hue, 0.1f, if (night) 0.35f else 0.7f))
            drawRect(stone, Offset(55f * s, H * 0.35f * s), Size(40f * s, H * 0.43f * s))
            repeat(3) { i -> drawRect(stone, Offset((52f + i * 18f) * s, H * 0.2f * s), Size(8f * s, H * 0.58f * s))
                drawPath(Path().apply { moveTo((51f + i * 18f) * s, H * 0.2f * s); lineTo((56f + i * 18f) * s, H * 0.08f * s); lineTo((61f + i * 18f) * s, H * 0.2f * s); close() }, c(f.pal.enemy)) }
            drawRoundRect(Color(0xFF3E2723), Offset(70f * s, H * 0.58f * s), Size(9f * s, H * 0.2f * s), CornerRadius(4f * s))
        }
        else -> { // meadow, forest
            drawRect(ground, Offset(-20f * s, H * 0.75f * s), Size(W * s, H * s))
            val trees = if (sc.bg == "forest") 10 else 3
            repeat(trees) {
                val x = r.f(-15f, 115f); val h = r.f(12f, 22f)
                drawRect(Color(0xFF5D4037), Offset((x - 1f) * s, (H * 0.75f - h * 0.4f) * s), Size(2f * s, h * 0.4f * s))
                drawCircle(c(Palette.hsv(f.pal.hue + 110f, 0.55f, if (night) 0.3f else 0.5f)), h * 0.35f * s, Offset(x * s, (H * 0.75f - h * 0.55f) * s))
            }
            if (!night && f.spec.art > 0.4f) drawCircle(Color(0xFFFFEB3B), 5f * s, Offset(88f * s, 9f * s))
        }
    }
    if (night && f.spec.art > 0.3f && sc.bg != "space") {
        drawCircle(Color(0xFFFFF8E1), 4f * s, Offset(85f * s, 8f * s))
        repeat(25) { drawCircle(Color.White.copy(alpha = 0.6f), 0.2f * s, Offset(r.f(-20f, 120f) * s, r.f(0f, H * 0.4f) * s)) }
    }
}

private fun DrawScope.drawActor(f: Film, b: Film.Beat, st: Float, dur: Float, s: Float, H: Float) {
    val a = f.actors.getOrNull(b.who) ?: return
    if (st < b.t0) return
    val x = posX(f, b, st)
    val ground = H * 0.82f
    val m = f.spec.motion
    val moving = b.action == "walk" || b.action == "run"
    val cycle = st * (if (b.action == "run") 14f else 8f)
    var y = ground
    var rot = 0f
    var stretch = 1f
    when (b.action) {
        "walk", "run" -> y -= abs(sin(cycle)) * 1.5f * (0.4f + m)
        "jump" -> { val p = ((st - b.t0) % 1.6f) / 1.6f; y -= sin(p * Math.PI.toFloat()) * 14f; stretch = 1f + 0.25f * m * sin(p * 6.283f) }
        "fall" -> { val p = ((st - b.t0) / 1.2f).coerceIn(0f, 1f); rot = 90f * f.ease(p); y += 0f }
        "dance" -> { rot = sin(st * 6f) * 15f * (0.3f + m); y -= abs(sin(st * 6f)) * 3f }
        "teleport" -> if (((st * 6f).toInt() % 2 == 0) && st < 1.5f) return
        "hide" -> if (st > dur * 0.5f) return
    }
    val h = a.height * 0.6f
    val w = h * 0.55f
    // Oddech/drganie: lepszy animator = postacie „żyją” także w bezruchu.
    val breath = if (!moving) sin(st * 2.2f) * 0.3f * m else 0f
    rotate(rot, Offset(x * s, y * s)) {
        val bodyH = h * stretch + breath
        val bodyW = w / stretch
        val top = y - bodyH
        val col = c(a.color)
        // Nogi i ręce
        val leg = if (moving) sin(cycle) * 2.5f else 0f
        drawLine(Color(0xFF263238), Offset((x - bodyW * 0.25f) * s, (y - 1f) * s), Offset((x - bodyW * 0.25f + leg) * s, (y + 2.5f) * s), 1.2f * s)
        drawLine(Color(0xFF263238), Offset((x + bodyW * 0.25f) * s, (y - 1f) * s), Offset((x + bodyW * 0.25f - leg) * s, (y + 2.5f) * s), 1.2f * s)
        val wave = b.action == "wave" || b.action == "dance"
        val arm = if (wave) -6f - sin(st * 10f) * 2f else if (moving) sin(cycle) * 2f else 1f
        drawLine(col, Offset((x + bodyW * 0.45f) * s, (top + bodyH * 0.45f) * s), Offset((x + bodyW * 0.45f + 3f) * s, (top + bodyH * 0.45f + arm) * s), 1.1f * s)
        drawLine(col, Offset((x - bodyW * 0.45f) * s, (top + bodyH * 0.45f) * s), Offset((x - bodyW * 0.45f - 3f) * s, (top + bodyH * 0.45f + (if (moving) -arm else 1f)) * s), 1.1f * s)
        when (a.shape) {
            1 -> drawRoundRect(col, Offset((x - bodyW / 2) * s, top * s), Size(bodyW * s, bodyH * s), CornerRadius(bodyW * 0.2f * s))
            2 -> drawOval(col, Offset((x - bodyW * 0.6f) * s, top * s), Size(bodyW * 1.2f * s, bodyH * s))
            3 -> { drawRect(col, Offset((x - bodyW / 2) * s, top * s), Size(bodyW * s, bodyH * s))
                drawLine(Color.Gray, Offset(x * s, top * s), Offset(x * s, (top - 3f) * s), 0.5f * s); drawCircle(c(f.pal.accent), 0.8f * s, Offset(x * s, (top - 3f) * s)) }
            else -> drawRoundRect(col, Offset((x - bodyW / 2) * s, top * s), Size(bodyW * s, bodyH * s), CornerRadius(bodyW * 0.5f * s))
        }
        if (f.spec.art > 0.5f) drawRoundRect(Color.White.copy(alpha = 0.18f), Offset((x - bodyW * 0.35f) * s, (top + 1f) * s), Size(bodyW * 0.25f * s, bodyH * 0.5f * s), CornerRadius(1f * s))
        val dir = if (b.x1 > b.x0) 1f else if (b.x1 < b.x0) -1f else 0f
        eyes(x + dir * 0.8f, top + bodyH * 0.28f, s, dir, a.eye)
        // Usta: mówiąc otwierają się i zamykają
        val talking = b.action == "talk" && st > 0.4f
        val open = if (talking) abs(sin(st * 12f)) * 1.2f else 0.2f
        drawOval(Color(0xFF3E2723), Offset((x - 1f + dir * 0.6f) * s, (top + bodyH * 0.5f) * s), Size(2f * s, (0.4f + open) * s))
        when (a.hat) {
            1 -> drawRect(Color(0xFF212121), Offset((x - bodyW * 0.35f) * s, (top - 3f) * s), Size(bodyW * 0.7f * s, 3f * s))
            2 -> drawPath(Path().apply { moveTo((x - bodyW * 0.4f) * s, top * s); lineTo(x * s, (top - 5f) * s); lineTo((x + bodyW * 0.4f) * s, top * s); close() }, c(f.pal.accent))
            3 -> drawCircle(c(f.pal.coin), 1.2f * s, Offset(x * s, (top - 1f) * s))
        }
    }
}
