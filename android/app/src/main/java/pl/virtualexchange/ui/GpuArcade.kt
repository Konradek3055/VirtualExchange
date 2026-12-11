package pl.virtualexchange.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Ukryty ekran: skoro farma ma karty graficzne, można na nich puścić coś innego niż kopanie. */
@Composable
fun GpuArcade(cards: List<String>, megahash: Double, watts: Double, onClose: () -> Unit) {
    var mode by remember { mutableIntStateOf(0) }
    BackHandler { if (mode == 0) onClose() else mode = 0 }
    // Wirtualny klatkaż zależy od mocy farmy (1 MH/s ≈ 0,8 kl./s), żeby słabsza farma „rwała”.
    val fps = (megahash * 0.8).coerceIn(12.0, 240.0)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (mode) {
            1 -> BearBreaker()
            2 -> CandleFlyer(fps)
            else -> ArcadeMenu(cards, megahash, watts, fps) { mode = it }
        }
        Icon(Icons.Outlined.Close, "Zamknij", tint = Color.White.copy(alpha = 0.8f),
            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).clip(RoundedCornerShape(50))
                .clickable { if (mode == 0) onClose() else mode = 0 }.padding(8.dp).size(22.dp))
    }
}

@Composable
private fun ArcadeMenu(cards: List<String>, megahash: Double, watts: Double, fps: Double, onPick: (Int) -> Unit) {
    val t = rememberClock()
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) { plasma(t, 0.35f) }
        Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("NEROVIA GPU LAB", color = Tv.Gold, fontSize = 13.sp, fontFamily = FontFamily.Monospace, letterSpacing = 4.sp)
            Text("Tryb rozrywki", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
            Text("${cards.size} kart · ${String.format(java.util.Locale.US, "%.0f", megahash)} MH/s · ${watts.toInt()} W",
                color = Tv.Light, fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 6.dp))
            Text("Karty na chwilę odpoczywają od kopania. Wydajność: ~${fps.toInt()} kl./s",
                color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 22.dp))
            val ctx = androidx.compose.ui.platform.LocalContext.current
            ArcadeButton(Icons.Outlined.Memory, "Bear Breaker", "Rozbij czerwone świece kartą graficzną · rekord ${ArcadeScores.best(ctx, "breaker")}") { onPick(1) }
            ArcadeButton(Icons.Outlined.SportsEsports, "Candle Flyer", "Leć monetą między świecami · rekord ${ArcadeScores.best(ctx, "flyer")}") { onPick(2) }
        }
    }
}

@Composable
private fun ArcadeButton(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, onClick: () -> Unit) {
    Row(
        Modifier.padding(vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xCC0B0E11))
            .border(1.dp, Tv.Gold.copy(alpha = 0.6f), RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = Tv.Gold, modifier = Modifier.size(30.dp))
        Column {
            Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Tv.Muted, fontSize = 12.sp)
        }
    }
}

/** Czas w sekundach od pokazania ekranu, odświeżany co klatkę. */
@Composable
private fun rememberClock(): Float {
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now -> t = (now - start) / 1_000_000_000f }
    }
    return t
}

private fun hue(v: Float) = ((v % 360f) + 360f) % 360f

/** Plazma z kafelków – klasyczny efekt demosceny. */
private fun DrawScope.plasma(t: Float, alpha: Float) {
    val cols = 18
    val cw = size.width / cols
    val rows = (size.height / cw).toInt() + 1
    for (y in 0 until rows) for (x in 0 until cols) {
        val v = sin(x * 0.45f + t) + sin(y * 0.35f + t * 1.3f) + sin((x + y) * 0.25f + t * 0.7f)
        val h = (v + 3f) / 6f
        val c = Color.hsv(hue(200f + h * 140f), 0.75f, 0.35f + 0.45f * h, alpha)
        drawRect(c, Offset(x * cw, y * cw), Size(cw + 1f, cw + 1f))
    }
}

private fun DrawScope.drawLabel(m: TextMeasurer, text: String, at: Offset, size: androidx.compose.ui.unit.TextUnit, color: Color,
                                bold: Boolean = false, center: Boolean = false) {
    val layout = m.measure(text, TextStyle(color = color, fontSize = size, fontFamily = FontFamily.Monospace,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
    val pos = if (center) Offset(at.x - layout.size.width / 2f, at.y - layout.size.height / 2f) else at
    drawText(layout, topLeft = pos)
}

/* ---------------------------------------------------------------- gra */

private class FlyerState {
    var y = 0.5f; var vy = 0f; var dist = 0f; var score = 0; var best = 0; var alive = true; var started = false
    val pipes = ArrayList<FloatArray>() // x, środek luki, kolor (1 = wzrost), zaliczona
    fun reset() { y = 0.5f; vy = 0f; dist = 0f; score = 0; alive = true; started = false; pipes.clear() }
}

@Composable
private fun CandleFlyer(fps: Double) {
    val m = rememberTextMeasurer()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val st = remember { FlyerState().also { it.best = ArcadeScores.best(ctx, "flyer") } }
    var frame by remember { mutableIntStateOf(0) }
    val step = (1.0 / fps).toFloat()
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        var acc = 0f
        while (true) withFrameNanos { now ->
            acc += ((now - last) / 1e9f).coerceAtMost(0.1f); last = now
            while (acc >= step) {
                acc -= step
                if (st.started && st.alive) {
                    st.vy += 1.9f * step
                    st.y += st.vy * step
                    st.dist += 0.32f * step
                    if (st.pipes.isEmpty() || st.pipes.last()[0] < 0.55f)
                        st.pipes.add(floatArrayOf(1.15f, 0.25f + Random.nextFloat() * 0.5f, if (Random.nextBoolean()) 1f else 0f, 0f))
                    st.pipes.forEach { it[0] -= 0.32f * step }
                    st.pipes.removeAll { it[0] < -0.2f }
                    st.pipes.forEach { p ->
                        if (p[3] == 0f && p[0] < 0.25f) {
                            p[3] = 1f; st.score++
                            if (st.score > st.best) { st.best = st.score; ArcadeScores.save(ctx, "flyer", st.best) }
                        }
                        if (abs(p[0] - 0.3f) < 0.075f && abs(st.y - p[1]) > 0.13f) st.alive = false
                    }
                    if (st.y > 1f || st.y < 0f) st.alive = false
                }
            }
            frame++
        }
    }
    Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
        detectTapGestures {
            if (!st.alive) st.reset()
            else { st.started = true; st.vy = -0.75f }
        }
    }) {
        frame.let { } // odczyt stanu, żeby odświeżać co klatkę
        val w = size.width; val h = size.height
        drawRect(Brush.verticalGradient(listOf(Color(0xFF0B1020), Color(0xFF131A2A))))
        // siatka wykresu w tle
        val gx = 40.dp.toPx()
        var x = -(st.dist * w) % gx
        while (x < w) { drawLine(Color(0xFF1E2636), Offset(x, 0f), Offset(x, h), 1f); x += gx }
        var yy = 0f
        while (yy < h) { drawLine(Color(0xFF1E2636), Offset(0f, yy), Offset(w, yy), 1f); yy += gx }
        st.pipes.forEach { p ->
            val px = p[0] * w
            val gap = p[1] * h
            val color = if (p[2] == 1f) Tv.Up else Tv.Down
            val cw = 0.11f * w
            val half = 0.13f * h
            drawLine(color, Offset(px, 0f), Offset(px, gap - half), 3f)
            drawLine(color, Offset(px, gap + half), Offset(px, h), 3f)
            drawRoundRect(color, Offset(px - cw / 2, h * 0.06f), Size(cw, (gap - half - h * 0.1f).coerceAtLeast(4f)), CornerRadius(4f))
            drawRoundRect(color, Offset(px - cw / 2, gap + half + h * 0.04f), Size(cw, (h - gap - half - h * 0.1f).coerceAtLeast(4f)), CornerRadius(4f))
        }
        val coin = Offset(0.3f * w, st.y * h)
        val r = 0.035f * w + 8f
        drawCircle(Tv.Gold.copy(alpha = 0.3f), r * 1.5f, coin)
        drawCircle(Tv.Gold, r, coin)
        drawCircle(Color(0xFFB8860B), r * 0.72f, coin, style = Stroke(3f))
        drawLabel(m, "V", coin, 16.sp, Color.Black, bold = true, center = true)
        drawLabel(m, "${st.score}", Offset(w / 2, 70.dp.toPx()), 40.sp, Color.White, bold = true, center = true)
        drawLabel(m, "rekord ${st.best}  ·  ${fps.toInt()} kl./s", Offset(w / 2, 104.dp.toPx()), 12.sp, Tv.Muted, center = true)
        if (!st.started) drawLabel(m, "dotknij, żeby wystartować", Offset(w / 2, h * 0.7f), 16.sp, Tv.Gold, center = true)
        if (!st.alive) {
            drawRect(Color.Black.copy(alpha = 0.55f))
            drawLabel(m, "LIKWIDACJA", Offset(w / 2, h * 0.42f), 30.sp, Tv.Down, bold = true, center = true)
            drawLabel(m, "wynik ${st.score} · dotknij, by zagrać ponownie", Offset(w / 2, h * 0.5f), 14.sp, Color.White, center = true)
        }
    }
}


/** Rekordy gier zapisane na telefonie. */
object ArcadeScores {
    private const val FILE = "ve_ui"
    fun best(ctx: android.content.Context, game: String): Int =
        ctx.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE).getInt("best_$game", 0)
    fun save(ctx: android.content.Context, game: String, score: Int) {
        val prefs = ctx.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)
        if (score > prefs.getInt("best_$game", 0)) prefs.edit().putInt("best_$game", score).apply()
    }
}

/* ---------------------------------------------------------------- Bear Breaker */

private class Brick(val x: Float, val y: Float, val w: Float, val h: Float, var hp: Int, val maxHp: Int, val bonus: Boolean)
private class Ball(var x: Float, var y: Float, var vx: Float, var vy: Float)
private class Drop(var x: Float, var y: Float, val kind: Int)   // 0 szersza karta, 1 trzy monety, 2 życie
private class Spark(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, val color: Color)

private class BreakerState {
    var w = 0f; var h = 0f
    var paddleX = 0.5f
    var wideLeft = 0f
    var score = 0; var best = 0; var lives = 3; var level = 1
    var launched = false; var over = false
    var price = 100f
    val balls = ArrayList<Ball>()
    val bricks = ArrayList<Brick>()
    val drops = ArrayList<Drop>()
    val sparks = ArrayList<Spark>()
    var banner = 0f

    val paddleW get() = w * (if (wideLeft > 0f) 0.34f else 0.22f)
    val paddleY get() = h * 0.86f
    val radius get() = w * 0.022f
    val speed get() = h * (0.62f + level * 0.06f)

    fun build() {
        bricks.clear()
        val cols = 7
        val rows = minOf(4 + level, 9)
        val gap = w * 0.012f
        val bw = (w - gap * (cols + 1)) / cols
        val bh = h * 0.034f
        val top = h * 0.16f
        val rnd = Random(level * 31)
        for (r in 0 until rows) for (c in 0 until cols) {
            if (level > 1 && rnd.nextFloat() < 0.12f) continue
            val hp = 1 + (rows - 1 - r) / 3 + (if (level > 2 && rnd.nextFloat() < 0.2f) 1 else 0)
            bricks.add(Brick(gap + c * (bw + gap), top + r * (bh + gap), bw, bh, hp, hp, rnd.nextFloat() < 0.08f))
        }
        resetBall()
        banner = 2f
    }

    fun resetBall() {
        balls.clear()
        balls.add(Ball(paddleX * w, paddleY - radius * 1.5f, 0f, 0f))
        launched = false
    }

    fun launch() {
        if (launched || over) return
        launched = true
        val b = balls.firstOrNull() ?: return
        val ang = Math.toRadians(-70.0 + Random.nextDouble() * 40.0 - 20.0)
        b.vx = (cos(ang) * speed).toFloat(); b.vy = (sin(ang) * speed).toFloat()
        if (b.vy > 0) b.vy = -b.vy
    }

    fun burst(x: Float, y: Float, color: Color, n: Int = 10) {
        repeat(n) {
            val a = Random.nextFloat() * 6.283f; val s = w * (0.1f + Random.nextFloat() * 0.35f)
            sparks.add(Spark(x, y, cos(a) * s, sin(a) * s - w * 0.1f, 0.6f + Random.nextFloat() * 0.4f, color))
        }
    }

    fun step(dt: Float, ctx: android.content.Context) {
        if (w <= 0f) return
        banner = (banner - dt).coerceAtLeast(0f)
        wideLeft = (wideLeft - dt).coerceAtLeast(0f)
        sparks.forEach { it.x += it.vx * dt; it.y += it.vy * dt; it.vy += w * 0.9f * dt; it.life -= dt }
        sparks.removeAll { it.life <= 0f }
        if (over) return
        if (!launched) { balls.firstOrNull()?.let { it.x = paddleX * w; it.y = paddleY - radius * 1.5f }; return }
        val r = radius
        val sub = 4
        repeat(sub) {
            val d = dt / sub
            val it2 = balls.iterator()
            while (it2.hasNext()) {
                val b = it2.next()
                b.x += b.vx * d; b.y += b.vy * d
                if (b.x < r) { b.x = r; b.vx = kotlin.math.abs(b.vx) }
                if (b.x > w - r) { b.x = w - r; b.vx = -kotlin.math.abs(b.vx) }
                if (b.y < h * 0.12f + r) { b.y = h * 0.12f + r; b.vy = kotlin.math.abs(b.vy) }
                // Karta graficzna (paletka): kąt odbicia zależy od miejsca uderzenia.
                val px = paddleX * w
                if (b.vy > 0 && b.y + r >= paddleY && b.y < paddleY + h * 0.03f && kotlin.math.abs(b.x - px) <= paddleW / 2 + r) {
                    val off = ((b.x - px) / (paddleW / 2)).coerceIn(-1f, 1f)
                    val ang = Math.toRadians(-90.0 + off * 62.0)
                    val s = speed
                    b.vx = (cos(ang) * s).toFloat(); b.vy = (sin(ang) * s).toFloat()
                    b.y = paddleY - r
                }
                // Świece
                val hit = bricks.firstOrNull { k -> b.x + r > k.x && b.x - r < k.x + k.w && b.y + r > k.y && b.y - r < k.y + k.h }
                if (hit != null) {
                    val overlapX = minOf(b.x + r - hit.x, hit.x + hit.w - (b.x - r))
                    val overlapY = minOf(b.y + r - hit.y, hit.y + hit.h - (b.y - r))
                    if (overlapX < overlapY) b.vx = -b.vx else b.vy = -b.vy
                    hit.hp--
                    if (hit.hp <= 0) {
                        bricks.remove(hit)
                        score += 10 * level * (if (hit.bonus) 5 else 1)
                        price *= 1.012f
                        burst(hit.x + hit.w / 2, hit.y + hit.h / 2, if (hit.bonus) Tv.Gold else Tv.Down, 12)
                        if (hit.bonus || Random.nextFloat() < 0.12f) drops.add(Drop(hit.x + hit.w / 2, hit.y, if (hit.bonus) 1 else Random.nextInt(3)))
                    } else {
                        score += 2
                        burst(b.x, b.y, Color.White, 4)
                    }
                    if (score > best) { best = score }
                }
                if (b.y > h + r * 4) it2.remove()
            }
        }
        // Bonusy spadające z rozbitych świec
        val dIt = drops.iterator()
        while (dIt.hasNext()) {
            val d = dIt.next()
            d.y += h * 0.28f * dt
            if (d.y >= paddleY - r && d.y <= paddleY + h * 0.03f && kotlin.math.abs(d.x - paddleX * w) <= paddleW / 2 + r) {
                when (d.kind) {
                    0 -> wideLeft = 12f
                    1 -> balls.firstOrNull()?.let { b0 ->
                        repeat(2) { i -> balls.add(Ball(b0.x, b0.y, -b0.vx * (if (i == 0) 1f else -0.6f) + w * 0.1f, b0.vy)) }
                    }
                    else -> lives = minOf(lives + 1, 5)
                }
                burst(d.x, d.y, Tv.Gold, 14)
                dIt.remove()
            } else if (d.y > h) dIt.remove()
        }
        if (balls.isEmpty()) {
            lives--
            price *= 0.94f
            if (lives <= 0) { over = true; ArcadeScores.save(ctx, "breaker", best) } else resetBall()
        }
        if (bricks.isEmpty()) {
            level++
            ArcadeScores.save(ctx, "breaker", best)
            build()
        }
    }
}

@Composable
private fun BearBreaker() {
    val m = rememberTextMeasurer()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val st = remember { BreakerState().also { it.best = ArcadeScores.best(ctx, "breaker") } }
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            val dt = ((now - last) / 1e9f).coerceAtMost(0.05f); last = now
            st.step(dt, ctx)
            frame++
        }
    }
    val fanAngle = frame * 6f   // ok. 1 obrót na sekundę; 18° na klatkę przy 4 łopatkach migotało jak szalone
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGestureCompat(
                    onMove = { x -> if (st.w > 0f) st.paddleX = (x / st.w).coerceIn(0.08f, 0.92f) },
                    onTap = {
                        if (st.over) { val b = st.best; st.score = 0; st.lives = 3; st.level = 1; st.price = 100f; st.over = false; st.best = b; st.drops.clear(); st.build() }
                        else st.launch()
                    },
                )
            }
    ) {
        frame.let { }
        if (st.w != size.width || st.h != size.height) { st.w = size.width; st.h = size.height; st.build() }
        val w = size.width; val h = size.height
        drawRect(Brush.verticalGradient(listOf(Color(0xFF0B0E14), Color(0xFF121826))))
        val g = 36.dp.toPx()
        var gx = 0f
        while (gx < w) { drawLine(Color(0xFF161D2A), Offset(gx, h * 0.12f), Offset(gx, h), 1f); gx += g }
        // Pasek kursu na górze: rośnie z każdą rozbitą świecą
        drawLabel(m, "BEAR/USD ${String.format(java.util.Locale.US, "%.2f", st.price)}", Offset(16.dp.toPx(), 18.dp.toPx()), 13.sp,
            if (st.price >= 100f) Tv.Up else Tv.Down, bold = true)
        drawLabel(m, "wynik ${st.score} · rekord ${st.best} · poziom ${st.level}", Offset(16.dp.toPx(), 40.dp.toPx()), 12.sp, Tv.Light)
        for (i in 0 until st.lives) drawCircle(Tv.Gold, 5.dp.toPx(), Offset(22.dp.toPx() + i * 14.dp.toPx(), 70.dp.toPx()))
        drawLine(Tv.Line, Offset(0f, h * 0.12f), Offset(w, h * 0.12f), 1f)
        // Świece
        st.bricks.forEach { k ->
            val col = if (k.bonus) Tv.Gold else Tv.Down
            val a = 0.45f + 0.55f * k.hp / k.maxHp
            val cx = k.x + k.w / 2
            drawLine(col.copy(alpha = a), Offset(cx, k.y - k.h * 0.35f), Offset(cx, k.y + k.h * 1.35f), 2.dp.toPx())
            drawRoundRect(col.copy(alpha = a), Offset(k.x, k.y), Size(k.w, k.h), CornerRadius(4.dp.toPx()))
            if (k.hp > 1) drawLabel(m, "${k.hp}", Offset(cx, k.y + k.h / 2), 10.sp, Color.White, bold = true, center = true)
        }
        // Bonusy
        st.drops.forEach { d ->
            val label = when (d.kind) { 0 -> "W"; 1 -> "×3"; else -> "+1" }
            drawCircle(Tv.Up.copy(alpha = 0.25f), 15.dp.toPx(), Offset(d.x, d.y))
            drawCircle(Tv.Up, 11.dp.toPx(), Offset(d.x, d.y))
            drawLabel(m, label, Offset(d.x, d.y), 11.sp, Color.Black, bold = true, center = true)
        }
        // Karta graficzna jako paletka (dwa kręcące się wentylatory)
        val pw = st.paddleW; val ph = h * 0.03f
        val px = st.paddleX * w - pw / 2
        drawRoundRect(Color(0xFF1E2329), Offset(px, st.paddleY), Size(pw, ph), CornerRadius(6.dp.toPx()))
        drawRoundRect(if (st.wideLeft > 0f) Tv.Up else Tv.Gold, Offset(px, st.paddleY), Size(pw, ph), CornerRadius(6.dp.toPx()), style = Stroke(2.dp.toPx()))
        for (f in 0 until 2) {
            val c = Offset(px + pw * (0.3f + f * 0.4f), st.paddleY + ph / 2)
            val rr = ph * 0.38f
            for (bl in 0 until 4) {
                val ang = Math.toRadians((fanAngle + bl * 90f).toDouble())
                drawLine(Tv.Gold, c, Offset(c.x + (cos(ang) * rr).toFloat(), c.y + (sin(ang) * rr).toFloat()), 2.dp.toPx())
            }
        }
        // Monety (piłki)
        st.balls.forEach { b ->
            drawCircle(Tv.Gold.copy(alpha = 0.25f), st.radius * 1.7f, Offset(b.x, b.y))
            drawCircle(Tv.Gold, st.radius, Offset(b.x, b.y))
            drawLabel(m, "V", Offset(b.x, b.y), 10.sp, Color.Black, bold = true, center = true)
        }
        st.sparks.forEach { s -> drawCircle(s.color.copy(alpha = s.life.coerceIn(0f, 1f)), 3.dp.toPx(), Offset(s.x, s.y)) }
        if (st.banner > 0f) drawLabel(m, "POZIOM ${st.level}", Offset(w / 2, h * 0.55f), 28.sp, Tv.Gold.copy(alpha = st.banner.coerceAtMost(1f)), bold = true, center = true)
        if (!st.launched && !st.over) drawLabel(m, "przesuwaj kartę · dotknij, by wystrzelić", Offset(w / 2, h * 0.94f), 13.sp, Tv.Muted, center = true)
        if (st.over) {
            drawRect(Color.Black.copy(alpha = 0.6f))
            drawLabel(m, "NIEDŹWIEDŹ WYGRAŁ", Offset(w / 2, h * 0.42f), 26.sp, Tv.Down, bold = true, center = true)
            drawLabel(m, "wynik ${st.score} · rekord ${st.best}", Offset(w / 2, h * 0.49f), 16.sp, Color.White, center = true)
            drawLabel(m, "dotknij, żeby zagrać jeszcze raz", Offset(w / 2, h * 0.55f), 13.sp, Tv.Gold, center = true)
        }
    }
}

/** Przeciąganie przesuwa paletkę, krótkie dotknięcie bez ruchu to „strzał”. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.awaitEachGestureCompat(onMove: (Float) -> Unit, onTap: () -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        onMove(down.position.x)
        var moved = 0f
        while (true) {
            val e = awaitPointerEvent()
            val ch = e.changes.firstOrNull() ?: break
            if (!ch.pressed) break
            moved += kotlin.math.abs(ch.position.x - ch.previousPosition.x)
            onMove(ch.position.x)
            ch.consume()
        }
        if (moved < viewConfiguration.touchSlop) onTap()
    }
}
