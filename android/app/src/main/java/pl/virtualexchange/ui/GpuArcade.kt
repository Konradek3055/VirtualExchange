package pl.virtualexchange.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
            1 -> DemoFilm(cards, megahash, watts, fps)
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
            Text("Kopanie stoi, dopóki karty renderują. Wydajność: ~${fps.toInt()} kl./s",
                color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, bottom = 22.dp))
            ArcadeButton(Icons.Outlined.Movie, "Demo graficzne", "Film renderowany przez Twoje karty") { onPick(1) }
            ArcadeButton(Icons.Outlined.SportsEsports, "Candle Flyer", "Leć monetą między świecami. Dotknij, by wzbić się") { onPick(2) }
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

/* ---------------------------------------------------------------- demo */

private class Star(var x: Float, var y: Float, var z: Float)

@Composable
private fun DemoFilm(cards: List<String>, megahash: Double, watts: Double, fps: Double) {
    val t = rememberClock()
    val measurer = rememberTextMeasurer()
    val stars = remember { List(260) { Star(Random.nextFloat() * 2 - 1, Random.nextFloat() * 2 - 1, Random.nextFloat()) } }
    // Klatki „renderowane przez farmę”: obraz zmienia się tylko co 1/fps sekundy.
    val step = (1.0 / fps).toFloat()
    val ft = (t / step).toInt() * step
    val loop = ft % 40f
    Canvas(Modifier.fillMaxSize()) {
        when {
            loop < 9f -> starfield(stars, loop, measurer)
            loop < 19f -> cubeScene(loop - 9f, measurer)
            loop < 29f -> tunnel(loop - 19f)
            else -> credits(loop - 29f, cards, megahash, watts, measurer)
        }
        // pasek jak w benchmarkach
        val score = (megahash * 37 + watts * 0.5).toInt()
        drawLabel(measurer, "FPS ${fps.toInt()}   SCORE $score", Offset(16.dp.toPx(), size.height - 30.dp.toPx()), 12.sp, Tv.Up)
        // płynne przejścia między scenami
        val edge = listOf(0f, 9f, 19f, 29f, 40f).minOf { abs(loop - it) }
        if (edge < 0.6f) drawRect(Color.Black.copy(alpha = (1f - edge / 0.6f).coerceIn(0f, 1f)))
    }
}

private fun DrawScope.drawLabel(m: TextMeasurer, text: String, at: Offset, size: androidx.compose.ui.unit.TextUnit, color: Color,
                                bold: Boolean = false, center: Boolean = false) {
    val layout = m.measure(text, TextStyle(color = color, fontSize = size, fontFamily = FontFamily.Monospace,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
    val pos = if (center) Offset(at.x - layout.size.width / 2f, at.y - layout.size.height / 2f) else at
    drawText(layout, topLeft = pos)
}

private fun DrawScope.starfield(stars: List<Star>, t: Float, m: TextMeasurer) {
    val c = Offset(size.width / 2, size.height / 2)
    val speed = 0.15f + t * 0.06f
    stars.forEach { s ->
        s.z -= speed * 0.016f
        if (s.z <= 0.02f) { s.z = 1f; s.x = Random.nextFloat() * 2 - 1; s.y = Random.nextFloat() * 2 - 1 }
        val k = 0.6f / s.z
        val p = Offset(c.x + s.x * k * c.x, c.y + s.y * k * c.x)
        val tail = Offset(c.x + s.x * (0.6f / (s.z + speed * 0.08f)) * c.x, c.y + s.y * (0.6f / (s.z + speed * 0.08f)) * c.x)
        val b = (1f - s.z).coerceIn(0f, 1f)
        drawLine(Color.White.copy(alpha = b), tail, p, strokeWidth = 1f + b * 3f)
    }
    val a = ((t - 2f) / 2f).coerceIn(0f, 1f)
    if (a > 0f) {
        drawLabel(m, "VIRTUAL", Offset(c.x, c.y - 26.dp.toPx()), 34.sp, Tv.Gold.copy(alpha = a), bold = true, center = true)
        drawLabel(m, "EXCHANGE", Offset(c.x, c.y + 16.dp.toPx()), 34.sp, Color.White.copy(alpha = a), bold = true, center = true)
        drawLabel(m, "gpu demo · renderowane na farmie", Offset(c.x, c.y + 56.dp.toPx()), 12.sp, Tv.Muted.copy(alpha = a), center = true)
    }
}

private fun DrawScope.cubeScene(t: Float, m: TextMeasurer) {
    plasma(t * 1.5f, 0.55f)
    val c = Offset(size.width / 2, size.height / 2)
    val s = size.minDimension * 0.22f * (1f + 0.08f * sin(t * 3f))
    val verts = listOf(-1f, 1f).flatMap { x -> listOf(-1f, 1f).flatMap { y -> listOf(-1f, 1f).map { z -> floatArrayOf(x, y, z) } } }
    val ax = t * 0.9f; val ay = t * 1.3f
    fun project(v: FloatArray): Offset {
        val y1 = v[1] * cos(ax) - v[2] * sin(ax); val z1 = v[1] * sin(ax) + v[2] * cos(ax)
        val x2 = v[0] * cos(ay) + z1 * sin(ay); val z2 = -v[0] * sin(ay) + z1 * cos(ay)
        val k = 3f / (4f + z2)
        return Offset(c.x + x2 * s * k, c.y + y1 * s * k)
    }
    val p = verts.map { project(it) }
    for (i in verts.indices) for (j in i + 1 until verts.size) {
        val diff = (0..2).count { verts[i][it] != verts[j][it] }
        if (diff == 1) {
            drawLine(Tv.Gold.copy(alpha = 0.35f), p[i], p[j], strokeWidth = 10f)
            drawLine(Color.White, p[i], p[j], strokeWidth = 3f)
        }
    }
    p.forEach { drawCircle(Tv.Gold, 7f, it) }
    // przewijany napis
    val msg = "   karty graficzne nie tylko kopią · hash → piksele · pozdrowienia dla wszystkich traderów   "
    val x = size.width - (t * 160.dp.toPx()) % (size.width + msg.length * 9.dp.toPx())
    msg.forEachIndexed { i, ch ->
        val px = x + i * 9.dp.toPx()
        if (px > -20 && px < size.width + 20) {
            val py = size.height * 0.8f + sin(px / 60f + t * 4f) * 18.dp.toPx()
            drawLabel(m, ch.toString(), Offset(px, py), 16.sp, Color.hsv(hue(px / 3f + t * 90f), 0.6f, 1f), bold = true)
        }
    }
}

private fun DrawScope.tunnel(t: Float) {
    val c = Offset(size.width / 2 + sin(t * 1.3f) * size.width * 0.12f, size.height / 2 + cos(t * 0.9f) * size.height * 0.08f)
    for (i in 0 until 26) {
        val z = ((i * 0.09f - t * 0.6f) % 2.34f + 2.34f) % 2.34f + 0.05f
        val r = size.minDimension * 0.18f / z
        if (r > size.maxDimension * 1.6f) continue
        val hu = hue(i * 23f + t * 60f)
        val alpha = (1f - z / 2.4f).coerceIn(0.05f, 1f)
        val sides = 6
        val rot = t * 0.5f + z
        var prev: Offset? = null
        for (k in 0..sides) {
            val a = rot + k * (2 * PI / sides).toFloat()
            val pt = Offset(c.x + cos(a) * r, c.y + sin(a) * r)
            prev?.let { drawLine(Color.hsv(hu, 0.8f, 1f, alpha), it, pt, strokeWidth = 2f + 6f / z) }
            prev = pt
        }
    }
    drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent), c, size.minDimension * 0.08f), size.minDimension * 0.08f, c)
}

private fun DrawScope.credits(t: Float, cards: List<String>, megahash: Double, watts: Double, m: TextMeasurer) {
    plasma(t, 0.25f)
    val lines = listOf("RENDEROWAŁY:") + cards.ifEmpty { listOf("—") } +
        listOf("", "%.0f MH/s".format(java.util.Locale.US, megahash), "${watts.toInt()} W z gniazdka", "", "dziękujemy za oglądanie", "wracamy do kopania")
    val lh = 30.dp.toPx()
    val y0 = size.height - t * 70.dp.toPx()
    lines.forEachIndexed { i, s ->
        val y = y0 + i * lh
        if (y > -lh && y < size.height) drawLabel(m, s, Offset(size.width / 2, y), if (i == 0) 18.sp else 16.sp,
            if (i == 0) Tv.Gold else Color.White, bold = i == 0, center = true)
    }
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
    val st = remember { FlyerState() }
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
                        if (p[3] == 0f && p[0] < 0.25f) { p[3] = 1f; st.score++; if (st.score > st.best) st.best = st.score }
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
