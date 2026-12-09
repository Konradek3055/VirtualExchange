package pl.virtualexchange.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sin

/** Zapamiętuje, czy użytkownik widział już pełne intro. */
object IntroPrefs {
    private const val FILE = "ve_ui"
    private const val KEY = "intro_seen_v1"
    fun seen(ctx: Context): Boolean = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun markSeen(ctx: Context) { ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply() }
}

/** Sekundy od pierwszego pokazania (zegar klatek Compose). */
@Composable
fun rememberSeconds(): Float {
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now -> t = (now - start) / 1_000_000_000f }
    }
    return t
}

private fun phase(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)
private fun easeOut(x: Float) = 1f - (1f - x) * (1f - x) * (1f - x)
private fun backOut(x: Float): Float { val c = 1.7f; val y = x - 1f; return 1f + (c + 1f) * y * y * y + c * y * y }

/** Świece wzrostowego wykresu, wspólne dla obu animacji. */
private val CANDLES = listOf(
    0.30f to 0.36f, 0.36f to 0.33f, 0.33f to 0.42f, 0.42f to 0.40f, 0.40f to 0.50f, 0.50f to 0.47f, 0.47f to 0.58f,
    0.58f to 0.55f, 0.55f to 0.66f, 0.66f to 0.71f, 0.71f to 0.67f, 0.67f to 0.79f, 0.79f to 0.76f, 0.76f to 0.90f,
)

private fun DrawScope.candleChart(progress: Float, alpha: Float, top: Float, bottom: Float) {
    val n = CANDLES.size
    val gap = size.width / (n + 1)
    val w = gap * 0.46f
    val line = Path()
    CANDLES.forEachIndexed { i, (o, c) ->
        val p = easeOut(((progress * (n + 3)) - i).coerceIn(0f, 1f) )
        if (p <= 0f) return@forEachIndexed
        val x = gap * (i + 1)
        fun y(v: Float) = bottom - (bottom - top) * v
        val up = c >= o
        val color = (if (up) Tv.Up else Tv.Down).copy(alpha = alpha * p)
        val hi = maxOf(o, c) + 0.03f; val lo = minOf(o, c) - 0.03f
        val mid = (o + c) / 2f
        fun yy(v: Float) = y(mid + (v - mid) * p)
        drawLine(color, Offset(x, yy(hi)), Offset(x, yy(lo)), strokeWidth = 2.dp.toPx())
        drawRoundRect(color, Offset(x - w / 2, yy(maxOf(o, c))), Size(w, (yy(minOf(o, c)) - yy(maxOf(o, c))).coerceAtLeast(2f)), CornerRadius(3f))
        if (i == 0) line.moveTo(x, y(c)) else line.lineTo(x, y(c))
    }
    if (progress > 0.15f) {
        val pm = PathMeasure().apply { setPath(line, false) }
        val seg = Path()
        pm.getSegment(0f, pm.length * phase(progress, 0.15f, 1f), seg, true)
        drawPath(seg, Tv.Gold.copy(alpha = alpha * 0.35f), style = Stroke(8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(seg, Tv.Gold.copy(alpha = alpha), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Znak aplikacji: złoty kafelek z literą V rysowaną kreską (jak linia wykresu). */
@Composable
fun VeLogoMark(size: Dp, draw: Float, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.28f))
            .background(Brush.linearGradient(listOf(Color(0xFFFFD54A), Tv.Gold, Color(0xFFC98E00)))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.62f)) {
            val p = Path().apply {
                moveTo(0f, this@Canvas.size.height * 0.08f)
                lineTo(this@Canvas.size.width * 0.32f, this@Canvas.size.height * 0.92f)
                lineTo(this@Canvas.size.width * 0.58f, this@Canvas.size.height * 0.40f)
                lineTo(this@Canvas.size.width * 0.74f, this@Canvas.size.height * 0.62f)
                lineTo(this@Canvas.size.width, this@Canvas.size.height * 0.02f)
            }
            val pm = PathMeasure().apply { setPath(p, false) }
            val seg = Path()
            pm.getSegment(0f, pm.length * draw.coerceIn(0f, 1f), seg, true)
            drawPath(seg, Color(0xFF14171C), style = Stroke(this.size.width * 0.15f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun Wordmark(t: Float, start: Float, fontSize: Int) {
    Row {
        "Virtual".forEachIndexed { i, ch ->
            val a = phase(t, start + i * 0.04f, start + i * 0.04f + 0.3f)
            Text(ch.toString(), color = Color.White, fontSize = fontSize.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.alpha(a).offset(y = (8 * (1 - a)).dp))
        }
        "Exchange".forEachIndexed { i, ch ->
            val a = phase(t, start + (i + 7) * 0.04f, start + (i + 7) * 0.04f + 0.3f)
            Text(ch.toString(), color = Tv.Gold, fontSize = fontSize.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.alpha(a).offset(y = (8 * (1 - a)).dp))
        }
    }
}

private fun DrawScope.backdrop(t: Float, glow: Float) {
    drawRect(Tv.Bg)
    val step = 32.dp.toPx()
    var x = (t * 12f) % step
    while (x < size.width) { drawLine(Color(0xFF151A20), Offset(x, 0f), Offset(x, size.height), 1f); x += step }
    var y = 0f
    while (y < size.height) { drawLine(Color(0xFF151A20), Offset(0f, y), Offset(size.width, y), 1f); y += step }
    val c = Offset(size.width / 2, size.height * 0.38f)
    val r = size.minDimension * (0.55f + 0.05f * sin(t * 1.6f))
    drawCircle(Brush.radialGradient(listOf(Tv.Gold.copy(alpha = 0.16f * glow), Color.Transparent), c, r), r, c)
}

/**
 * Pierwsze uruchomienie: wykres buduje się ze świec, pojawia się znak i nazwa, potem trzy filary gry.
 */
@Composable
fun FirstLaunchIntro(onDone: () -> Unit) {
    val t = rememberSeconds()
    Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}) {
        Canvas(Modifier.fillMaxSize()) {
            backdrop(t, phase(t, 0.2f, 1.5f))
            val fade = 1f - 0.65f * phase(t, 2.4f, 3.4f)
            candleChart(phase(t, 0.1f, 2.4f), fade, size.height * 0.12f, size.height * 0.52f)
        }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(0.9f))
            val logoIn = phase(t, 2.0f, 2.8f)
            VeLogoMark(84.dp, phase(t, 2.3f, 3.1f), Modifier.scale(backOut(logoIn).coerceAtLeast(0f)).alpha(logoIn))
            Spacer(Modifier.height(18.dp))
            Wordmark(t, 2.6f, 30)
            Text("Wirtualna giełda, Twoje firmy i kopalnie kryptowalut", color = Tv.Muted, fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp).alpha(phase(t, 3.3f, 3.9f)))
            Spacer(Modifier.height(30.dp))
            Pillar(Icons.AutoMirrored.Outlined.ShowChart, "Żywy rynek", "Boty, księga zleceń i świece w czasie rzeczywistym", phase(t, 3.9f, 4.5f))
            Pillar(Icons.Outlined.AccountTree, "Firmy z drzewami rozwoju", "Każda branża ma własne ulepszenia i zakłady", phase(t, 4.3f, 4.9f))
            Pillar(Icons.Outlined.Memory, "Kopalnia krypto", "Karty graficzne, prąd i chłodzenie – liczy się wynik", phase(t, 4.7f, 5.3f))
            Spacer(Modifier.weight(1f))
            val btn = phase(t, 5.4f, 6.0f)
            val pulse = 1f + 0.03f * sin(t * 4f) * btn
            Box(
                Modifier.fillMaxWidth().height(52.dp).scale(pulse).alpha(btn).clip(RoundedCornerShape(14.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xFFFFD54A), Tv.Gold)))
                    .clickable(enabled = btn > 0.5f, onClick = onDone),
                contentAlignment = Alignment.Center,
            ) { Text("Zaczynamy", color = Color(0xFF14171C), fontSize = 16.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(36.dp))
        }
        Text("Pomiń", color = Tv.Muted, fontSize = 13.sp,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 36.dp, end = 16.dp).clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onDone).padding(horizontal = 10.dp, vertical = 6.dp))
    }
}

@Composable
private fun Pillar(icon: ImageVector, title: String, sub: String, a: Float) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp).alpha(a).offset(x = (24 * (1 - easeOut(a))).dp)
            .clip(RoundedCornerShape(12.dp)).background(Tv.Card.copy(alpha = 0.92f)).border(1.dp, Tv.Line, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Gold.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Tv.Gold, modifier = Modifier.size(20.dp))
        }
        Column {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Tv.Muted, fontSize = 12.sp)
        }
    }
}

/** Każde kolejne uruchomienie: krótki znak i nazwa (~1,4 s), potem płynne zniknięcie. */
@Composable
fun QuickSplash(onDone: () -> Unit) {
    val t = rememberSeconds()
    LaunchedEffect(t >= 1.45f) { if (t >= 1.45f) onDone() }
    val out = 1f - phase(t, 1.05f, 1.45f)
    Box(Modifier.fillMaxSize().alpha(out).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}) {
        Canvas(Modifier.fillMaxSize()) {
            backdrop(t, phase(t, 0f, 0.5f))
            candleChart(phase(t, 0f, 1.0f), 0.28f, size.height * 0.58f, size.height * 0.82f)
        }
        Column(Modifier.align(Alignment.Center).offset(y = (-30).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val a = phase(t, 0f, 0.35f)
            VeLogoMark(72.dp, phase(t, 0.1f, 0.65f), Modifier.scale(0.85f + 0.15f * easeOut(a)).alpha(a))
            Spacer(Modifier.height(14.dp))
            Wordmark(t, 0.25f, 24)
            Box(Modifier.padding(top = 14.dp).size(120.dp, 3.dp).clip(RoundedCornerShape(2.dp)).background(Tv.Chip)) {
                Box(Modifier.size((120 * phase(t, 0.1f, 1.0f)).dp, 3.dp).background(Tv.Gold))
            }
        }
    }
}
