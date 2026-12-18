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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sin
import pl.virtualexchange.R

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

/** Tempo muzyki wprowadzenia (92 BPM); każda scena to 10 uderzeń, więc przejścia wypadają na bęben. */
private const val INTRO_BEAT = 60f / 92f
private const val SCENE_SEC = 10 * INTRO_BEAT

/** Puls w rytm muzyki: 1 tuż po uderzeniu, potem szybko gaśnie. */
private fun beat(t: Float): Float = kotlin.math.exp(-((t / INTRO_BEAT) % 1f) * 6f)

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
            val w = this.size.width; val h = this.size.height
            val p = Path().apply {
                moveTo(w * 0.08f, h * 0.12f)
                lineTo(w * 0.5f, h * 0.9f)
                lineTo(w * 0.92f, h * 0.12f)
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
    val r = size.minDimension * (0.55f + 0.05f * sin(t * 1.6f) + 0.02f * beat(t))
    drawCircle(Brush.radialGradient(listOf(Tv.Gold.copy(alpha = (0.16f + 0.05f * beat(t)) * glow), Color.Transparent), c, r), r, c)
}

/**
 * Pierwsze uruchomienie: kilkuscenowe wprowadzenie (ok. 30 s, można przewijać dotknięciem):
 * logo, żywa giełda, boty i nastroje, firmy z drzewami, kopalnia, start z kapitałem.
 */
@Composable
fun FirstLaunchIntro(onDone: () -> Unit) {
    var scene by remember { mutableIntStateOf(0) }
    // Muzyka w pętli przez całe intro; wycisza się płynnie po „Zaczynamy” albo „Pomiń”.
    val ctx = LocalContext.current
    val preview = LocalInspectionMode.current
    var track by remember { mutableStateOf<IntroSound.Track?>(null) }
    // Ścieżka zgrana ze scenami (uderzenia przy wejściach), a na ekranie startu spokojna pętla.
    fun startMusic() = IntroSound.play(ctx, R.raw.intro_music, volume = 0.6f, fadeInMs = 300, loopResId = R.raw.intro_loop)
    var muted by remember { mutableStateOf(false) }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        if (!preview && track == null) track = startMusic()
        // Ekran domowy, połączenie, blokada: muzyka staje i wraca dopiero z aplikacją.
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> track?.pause()
                androidx.lifecycle.Lifecycle.Event.ON_START -> track?.resume()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            track?.stop(700)
        }
    }
    val count = 6
    val durations = listOf(SCENE_SEC, SCENE_SEC, SCENE_SEC, SCENE_SEC, SCENE_SEC, 9999f)
    // Przewinięcie dotknięciem: muzyka przeskakuje na początek sceny, a ekran błyska w takt uderzenia.
    val flash = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(scene) {
        track?.syncTo((scene * SCENE_SEC * 1000).toInt())
        if (scene > 0) {
            flash.snapTo(1f)
            flash.animateTo(0f, tween(380))
        }
    }
    Box(
        Modifier.fillMaxSize().background(Tv.Bg)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                if (scene < count - 1) scene++
            }
    ) {
        androidx.compose.animation.AnimatedContent(
            scene,
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                (androidx.compose.animation.slideInHorizontally(tween(480)) { dir * it / 4 } +
                    androidx.compose.animation.fadeIn(tween(420, delayMillis = 60))) togetherWith
                    (androidx.compose.animation.slideOutHorizontally(tween(420)) { -dir * it / 6 } +
                        androidx.compose.animation.fadeOut(tween(300)))
            },
            label = "intro",
        ) { s ->
            val t = rememberSeconds()
            LaunchedEffect(t >= durations[s]) { if (t >= durations[s] && scene == s && s < count - 1) scene = s + 1 }
            when (s) {
                0 -> LogoScene(t)
                1 -> MarketScene(t)
                2 -> BotsScene(t)
                3 -> CompanyScene(t)
                4 -> MiningSceneIntro(t)
                else -> StartScene(t, onDone)
            }
        }
        if (flash.value > 0.01f) Box(Modifier.fillMaxSize().alpha(flash.value * 0.12f).background(Tv.Gold))
        // Kropki postępu i przyciski
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in 0 until count) {
                val w by androidx.compose.animation.core.animateDpAsState(if (i == scene) 22.dp else 7.dp, tween(300), label = "kropka")
                val col by androidx.compose.animation.animateColorAsState(if (i <= scene) Tv.Gold else Tv.Line, tween(300), label = "kolor")
                Box(Modifier.size(w, 7.dp).clip(RoundedCornerShape(4.dp)).background(if (i == scene) col else col.copy(alpha = if (i < scene) 0.5f else 1f)))
            }
        }
        // Przełącznik muzyki (zapamiętywany: wyłączenie tu wycisza też dźwięk przy kolejnych startach).
        Text(if (track != null && !muted) "♪ Muzyka: wł." else "♪ Muzyka: wył.", color = Tv.Muted, fontSize = 13.sp,
            modifier = Modifier.align(Alignment.TopStart).padding(top = 36.dp, start = 16.dp).clip(RoundedCornerShape(8.dp))
                .clickable {
                    val t = track
                    when {
                        t == null -> {
                            IntroSound.setEnabled(ctx, true)
                            track = startMusic()?.also { it.syncTo((scene * SCENE_SEC * 1000).toInt()) }
                            muted = false
                        }
                        muted -> { t.mute(false); muted = false; IntroSound.setEnabled(ctx, true) }
                        else -> { t.mute(true); muted = true; IntroSound.setEnabled(ctx, false) }
                    }
                }.padding(horizontal = 10.dp, vertical = 6.dp))
        if (scene < count - 1) {
            Text("Pomiń", color = Tv.Muted, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 36.dp, end = 16.dp).clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onDone).padding(horizontal = 10.dp, vertical = 6.dp))
            Text("Dalej ›", color = Tv.Gold, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp).clip(RoundedCornerShape(8.dp))
                    .clickable { scene++ }.padding(horizontal = 10.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun SceneText(t: Float, kicker: String, title: String, body: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 28.dp)) {
        Text(kicker, color = Tv.Gold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.alpha(phase(t, 0.1f, 0.5f)))
        // Tytuł „wchodzi” na uderzeniu bębna (początek sceny), jak napisy w filmie: szybkie powiększenie i osiadanie.
        val slam = phase(t, 0.02f, 0.32f)
        Text(title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 32.sp,
            modifier = Modifier.padding(top = 6.dp).alpha(slam).scale(1.12f - 0.12f * backOut(slam))
                .offset(y = (6 * (1 - easeOut(slam))).dp))
        Text(body, color = Tv.Light.copy(alpha = 0.8f), fontSize = 15.sp, lineHeight = 21.sp,
            modifier = Modifier.padding(top = 10.dp).alpha(phase(t, 0.5f, 1.1f)))
    }
}

@Composable
private fun LogoScene(t: Float) {
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            backdrop(t, phase(t, 0.2f, 1.5f))
            val fade = 1f - 0.8f * phase(t, 2.2f, 3.2f)
            candleChart(phase(t, 0.1f, 2.4f), fade, size.height * 0.12f, size.height * 0.52f)
        }
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            val logoIn = phase(t, 1.8f, 2.6f)
            VeLogoMark(96.dp, phase(t, 2.1f, 2.9f), Modifier.scale(backOut(logoIn).coerceAtLeast(0f)).alpha(logoIn))
            Spacer(Modifier.height(18.dp))
            Wordmark(t, 2.4f, 32)
            Text("Wirtualna giełda, Twoje firmy i kopalnie kryptowalut", color = Tv.Muted, fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp).alpha(phase(t, 3.2f, 3.8f)))
        }
    }
}

/** Świece z błądzenia losowego (stałe ziarno, żeby film był zawsze taki sam). */
private val DEMO_CANDLES: List<FloatArray> = run {
    val r = java.util.Random(7)
    var p = 100f
    List(34) {
        val o = p; val c = o + (r.nextGaussian().toFloat() * 2.2f + 0.35f)
        val h = maxOf(o, c) + r.nextFloat() * 1.6f; val l = minOf(o, c) - r.nextFloat() * 1.6f
        p = c; floatArrayOf(o, h, l, c)
    }
}

@Composable
private fun MarketScene(t: Float) {
    Column(Modifier.fillMaxSize().padding(top = 90.dp)) {
        SceneText(t, "Giełda na żywo", "Każda świeca to prawdziwe transakcje",
            "Akcje, kryptowaluty i spółki innych graczy. Księga zleceń, wykresy jak w TradingView i rynek, który działa przez całą dobę.")
        Canvas(Modifier.fillMaxWidth().height(300.dp).padding(horizontal = 20.dp, vertical = 24.dp)) {
            val shown = (phase(t, 0.6f, 4.5f) * DEMO_CANDLES.size).toInt().coerceAtLeast(1)
            val list = DEMO_CANDLES.take(shown).toMutableList()
            // Ostatnia świeca „żyje”: zamknięcie drga jak przy napływie zleceń.
            val lastC = list.last()
            list[list.size - 1] = floatArrayOf(lastC[0], lastC[1], lastC[2], lastC[3] + sin(t * 9f) * 0.6f)
            val chartW = size.width * 0.74f
            val lo = DEMO_CANDLES.minOf { it[2] }; val hi = DEMO_CANDLES.maxOf { it[1] }
            fun y(v: Float) = size.height - (v - lo) / (hi - lo) * size.height
            val step = chartW / DEMO_CANDLES.size
            for (g in 0..4) drawLine(Color(0xFF1A2027), Offset(0f, size.height * g / 4), Offset(chartW, size.height * g / 4), 1f)
            list.forEachIndexed { i, c ->
                val x = step * i + step / 2
                val col = if (c[3] >= c[0]) Tv.Up else Tv.Down
                drawLine(col, Offset(x, y(c[1])), Offset(x, y(c[2])), 1.5.dp.toPx())
                val top = y(maxOf(c[0], c[3])); val bot = y(minOf(c[0], c[3]))
                drawRect(col, Offset(x - step * 0.32f, top), Size(step * 0.64f, (bot - top).coerceAtLeast(2f)))
            }
            val last = list.last()[3]
            drawLine(Tv.Gold.copy(alpha = 0.7f), Offset(0f, y(last)), Offset(chartW, y(last)), 1f,
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
            // Księga zleceń z prawej
            val bx = chartW + 10.dp.toPx(); val bw = size.width - bx
            for (i in 0 until 7) {
                val wA = bw * (0.3f + 0.6f * (0.5f + 0.5f * sin(t * 2.1f + i * 1.7f)))
                val wB = bw * (0.3f + 0.6f * (0.5f + 0.5f * sin(t * 1.7f + i * 2.3f)))
                val h = size.height / 16f
                drawRect(Tv.Down.copy(alpha = 0.35f), Offset(size.width - wA, size.height / 2 - (i + 1) * h * 1.05f), Size(wA, h * 0.85f))
                drawRect(Tv.Up.copy(alpha = 0.35f), Offset(size.width - wB, size.height / 2 + i * h * 1.05f + h * 0.2f), Size(wB, h * 0.85f))
            }
        }
        Row(Modifier.padding(horizontal = 28.dp).alpha(phase(t, 3.0f, 3.6f)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("BTC" to "+2,4%", "NVDA" to "+1,1%", "VXC" to "−0,8%").forEach { (s, c) ->
                Column(Modifier.clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(s, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(c, color = if (c.startsWith("+")) Tv.Up else Tv.Down, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun BotsScene(t: Float) {
    Column(Modifier.fillMaxSize().padding(top = 90.dp)) {
        SceneText(t, "Gra online", "Jeden rynek dla wszystkich graczy",
            "Grasz na wspólnym serwerze: Twoje zlecenia spotykają się w księdze z zleceniami innych, a ceny tworzą gracze. Ranking pokazuje, kto zarabia najwięcej.")
        Spacer(Modifier.height(22.dp))
        // Ranking, w którym gracze wyprzedzają się na żywo
        val names = listOf("Ty", "Kamil_PL", "Ania.trader", "HodlerX", "Bartek99")
        val base = listOf(41_200f, 48_900f, 45_300f, 39_800f, 36_100f)
        val values = base.mapIndexed { i, v -> v + (if (i == 0) easeOut(phase(t, 1.0f, 5.0f)) * 13_500f else 1_400f * sin(t * 1.3f + i * 1.7f)) }
        val order = values.indices.sortedByDescending { values[it] }
        names.indices.forEach { i ->
            val rank = order.indexOf(i)
            val a = phase(t, 0.8f + i * 0.2f, 1.3f + i * 0.2f)
            val me = i == 0
            Row(
                Modifier.padding(horizontal = 24.dp).fillMaxWidth().offset(y = (rank * 62 - i * 62).dp).alpha(a)
                    .padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (me) Tv.Gold.copy(alpha = 0.14f) else Tv.Card)
                    .border(1.dp, if (me) Tv.Gold else Tv.Line, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("#${rank + 1}", color = if (rank == 0) Tv.Gold else Tv.Muted, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 12.dp))
                Text(names[i], color = Color.White, fontSize = 15.sp, fontWeight = if (me) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.weight(1f))
                Text(fmtNum(values[i].toDouble(), 0) + " USD", color = if (me) Tv.Gold else Tv.Light,
                    fontSize = 14.sp)
            }
        }
        Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp).alpha(phase(t, 2.5f, 3.0f)), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(Tv.Up))
            Text("  Serwer online · wspólne sieci kopania · spółki graczy", color = Tv.Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun CompanyScene(t: Float) {
    Column(Modifier.fillMaxSize().padding(top = 90.dp)) {
        SceneText(t, "Twoje firmy", "Buduj łańcuchy i rozwijaj drzewa",
            "Załóż firmę, postaw zakłady, połącz je w łańcuch od surowca do sklepu. Każda branża ma własne drzewo ulepszeń.")
        // Łańcuch produkcji: pole → przetwórnia → sklep, z płynącym towarem
        Box(Modifier.fillMaxWidth().height(90.dp).padding(horizontal = 28.dp, vertical = 14.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val y = size.height / 2
                drawLine(Tv.Line, Offset(30.dp.toPx(), y), Offset(size.width - 30.dp.toPx(), y), 3.dp.toPx())
                for (k in 0 until 6) {
                    val f = ((t * 0.45f + k / 6f) % 1f)
                    val x = 30.dp.toPx() + f * (size.width - 60.dp.toPx())
                    drawCircle(if (f < 0.5f) Color(0xFF0ECB81) else Tv.Gold, 5.dp.toPx(), Offset(x, y))
                }
            }
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                VeGlyph("🌾", Tv.Up, 52.dp, Modifier.background(Tv.Bg, RoundedCornerShape(14.dp)))
                VeGlyph("🥫", Tv.Gold, 52.dp, Modifier.background(Tv.Bg, RoundedCornerShape(14.dp)))
                VeGlyph("🏪", Tv.Blue, 52.dp, Modifier.background(Tv.Bg, RoundedCornerShape(14.dp)))
            }
        }
        // Rosnące drzewo
        Canvas(Modifier.fillMaxWidth().height(250.dp).padding(horizontal = 28.dp, vertical = 8.dp)) {
            val cols = listOf(listOf(0.5f), listOf(0.15f, 0.5f, 0.85f), listOf(0.05f, 0.3f, 0.55f, 0.8f), listOf(0.35f, 0.75f))
            val pts = cols.mapIndexed { ci, rows -> rows.map { r -> Offset(size.width * (0.08f + ci * 0.28f), size.height * r) } }
            val links = listOf(0 to 0 to (1 to 0), 0 to 0 to (1 to 1), 0 to 0 to (1 to 2), 1 to 0 to (2 to 0), 1 to 1 to (2 to 1),
                1 to 1 to (2 to 2), 1 to 2 to (2 to 3), 2 to 1 to (3 to 0), 2 to 2 to (3 to 0), 2 to 3 to (3 to 1))
            links.forEach { (from, to) ->
                val a = pts[from.first][from.second]; val b = pts[to.first][to.second]
                val p = phase(t, 1.0f + to.first * 0.9f, 1.6f + to.first * 0.9f)
                if (p > 0f) {
                    val e = Offset(a.x + (b.x - a.x) * p, a.y + (b.y - a.y) * p)
                    drawLine(Tv.Up.copy(alpha = 0.8f), a, e, 3.dp.toPx())
                }
            }
            pts.forEachIndexed { ci, col ->
                col.forEach { pt ->
                    val p = phase(t, 0.8f + ci * 0.9f, 1.3f + ci * 0.9f)
                    if (p <= 0f) return@forEach
                    val r = 20.dp.toPx() * backOut(p).coerceAtLeast(0f)
                    drawRoundRect(Tv.Card, Offset(pt.x - r, pt.y - r), Size(2 * r, 2 * r), CornerRadius(8.dp.toPx()))
                    drawRoundRect(if (ci == cols.size - 1) Tv.Gold else Tv.Up, Offset(pt.x - r, pt.y - r), Size(2 * r, 2 * r),
                        CornerRadius(8.dp.toPx()), style = Stroke(2.dp.toPx()))
                    val fill = phase(t, 1.3f + ci * 0.9f, 2.6f + ci * 0.9f)
                    drawRect(Tv.Gold, Offset(pt.x - r * 0.7f, pt.y + r * 0.45f), Size(r * 1.4f * fill, 3.dp.toPx()))
                }
            }
        }
    }
}

@Composable
private fun MiningSceneIntro(t: Float) {
    Column(Modifier.fillMaxSize().padding(top = 90.dp)) {
        SceneText(t, "Kopalnia krypto", "Karty graficzne pracują na Ciebie",
            "Wszyscy gracze kopią w tych samych sieciach. Pilnuj prądu i temperatury, wybierz monetę i pulę, a urobek sprzedaj na giełdzie.")
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 22.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (i in 0 until 3) {
                val a = phase(t, 0.9f + i * 0.3f, 1.4f + i * 0.3f)
                Column(Modifier.weight(1f).alpha(a).clip(RoundedCornerShape(12.dp)).background(Tv.Card).padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Canvas(Modifier.fillMaxWidth().height(46.dp)) {
                        for (f in 0 until 2) {
                            val c = Offset(size.width * (0.28f + f * 0.44f), size.height / 2)
                            val r = minOf(size.height / 2, size.width * 0.2f)
                            drawCircle(Color(0xFF0E1216), r, c)
                            drawCircle(Tv.Gold.copy(alpha = 0.5f), r, c, style = Stroke(1.5f))
                            for (b in 0 until 5) {
                                val ang = t * 12f + b * 1.2566f + f
                                drawLine(Tv.Gold, c, Offset(c.x + kotlin.math.cos(ang) * r * 0.82f, c.y + sin(ang) * r * 0.82f), r * 0.28f, cap = StrokeCap.Round)
                            }
                            drawCircle(Color(0xFF1E2329), r * 0.25f, c)
                        }
                    }
                    Text(listOf("NX 3070", "NX 3080", "NX 4090")[i], color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(listOf("62 MH/s", "98 MH/s", "135 MH/s")[i], color = Tv.Up, fontSize = 11.sp)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(170.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                for (k in 0 until 9) {
                    val start = 1.6f + k * 0.45f
                    val p = ((t - start) / 1.6f)
                    if (p < 0f || p > 1f) continue
                    val x = size.width * (0.2f + 0.6f * ((k * 37) % 10) / 10f)
                    val yy = size.height * p
                    val a = 1f - phase(p, 0.75f, 1f)
                    drawCircle(Tv.Gold.copy(alpha = a), 13.dp.toPx(), Offset(x, yy))
                    drawCircle(Color(0xFFB8860B).copy(alpha = a), 9.dp.toPx(), Offset(x, yy), style = Stroke(2f))
                }
            }
            val mined = (phase(t, 1.6f, 5.8f) * 12.84).toFloat()
            Column(Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Tv.Bg.copy(alpha = 0.85f)).padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Wydobyto", color = Tv.Muted, fontSize = 12.sp)
                Text(fmtNum(mined.toDouble(), 2, false) + " VXC", color = Tv.Gold, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("295 MH/s · 690 W · 71°C", color = Tv.Light, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun StartScene(t: Float, onDone: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) { backdrop(t, 1f) }
        Column(Modifier.fillMaxSize().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f))
            VeLogoMark(84.dp, 1f, Modifier.scale(backOut(phase(t, 0f, 0.6f)).coerceAtLeast(0f)))
            Text("Na start dostajesz", color = Tv.Muted, fontSize = 15.sp, modifier = Modifier.padding(top = 24.dp).alpha(phase(t, 0.3f, 0.8f)))
            val cash = (easeOut(phase(t, 0.5f, 2.0f)) * 10_000).toInt()
            Text(fmtNum(cash.toDouble(), 0) + " USD", color = Color.White, fontSize = 40.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(24.dp))
            Pillar(Icons.AutoMirrored.Outlined.ShowChart, "Kup pierwsze akcje", "Zakładka Handel – zlecenie rynkowe albo z limitem", phase(t, 1.6f, 2.1f))
            Pillar(Icons.Outlined.AccountTree, "Załóż firmę", "Rejestracja, zakłady i drzewo rozwoju", phase(t, 1.9f, 2.4f))
            Pillar(Icons.Outlined.Memory, "Postaw koparkę", "Garaż i pierwsza karta graficzna", phase(t, 2.2f, 2.7f))
            Spacer(Modifier.weight(1f))
            val btn = phase(t, 2.6f, 3.1f)
            val pulse = 1f + 0.03f * sin(t * 4f) * btn
            Box(
                Modifier.fillMaxWidth().height(54.dp).scale(pulse).alpha(btn).clip(RoundedCornerShape(14.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xFFFFD54A), Tv.Gold)))
                    .clickable(enabled = btn > 0.5f, onClick = onDone),
                contentAlignment = Alignment.Center,
            ) { Text("Zaczynamy", color = Color(0xFF14171C), fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(54.dp))
        }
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
fun QuickSplash(holdForPreview: Boolean = false, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val preview = holdForPreview || LocalInspectionMode.current
    // Krótki dźwięk startu (ok. 1,9 s); kończy się sam, przy szybkim zamknięciu wycisza się.
    DisposableEffect(Unit) {
        val jingle = if (preview) null else IntroSound.play(ctx, R.raw.splash_jingle, volume = 0.45f, fadeInMs = 0)
        onDispose { jingle?.stop(400) }
    }
    // Czas czytany tylko w warstwach rysowania (graphicsLayer/Canvas) – animacja nie przebudowuje ekranu co klatkę.
    val clock = if (holdForPreview) remember { mutableFloatStateOf(0.9f) } else rememberSecondsState()
    var skipped by remember { mutableStateOf(false) }
    // derivedStateOf: ekran przebudowuje się raz, gdy animacja się kończy, a nie w każdej klatce.
    val finished by remember { androidx.compose.runtime.derivedStateOf { clock.floatValue >= SPLASH_END } }
    LaunchedEffect(finished || skipped) { if (finished || skipped) onDone() }
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = 1f - phase(clock.floatValue, SPLASH_OUT, SPLASH_END) }
            // Dotknięcie pomija animację.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { skipped = true },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val t = clock.floatValue
            backdrop(t, phase(t, 0f, 0.5f))
            candleChart(easeOut(phase(t, 0f, 1.0f)), 0.28f, size.height * 0.58f, size.height * 0.82f)
        }
        Column(
            Modifier.align(Alignment.Center).offset(y = (-30).dp).graphicsLayer {
                // Wyjście: treść lekko się przybliża i znika razem z tłem.
                val out = easeOut(phase(clock.floatValue, SPLASH_OUT, SPLASH_END))
                scaleX = 1f + 0.06f * out; scaleY = scaleX
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.graphicsLayer {
                val t = clock.floatValue
                val a = phase(t, 0f, 0.35f)
                // Wejście z lekkim odbiciem i „uderzenie” logo w takt dźwięku startu (bęben po 0,5 s).
                val hit = if (t > 0.5f) 0.06f * kotlin.math.exp(-((t - 0.5f) / 0.09f).let { it * it }) else 0f
                val s = 0.8f + 0.2f * backOut(a) + hit
                scaleX = s; scaleY = s; alpha = a
            }) { SplashLogo(clock) }
            Spacer(Modifier.height(14.dp))
            Text(
                androidx.compose.ui.text.buildAnnotatedString {
                    pushStyle(androidx.compose.ui.text.SpanStyle(color = Color.White)); append("Virtual"); pop()
                    pushStyle(androidx.compose.ui.text.SpanStyle(color = Tv.Gold)); append("Exchange"); pop()
                },
                fontSize = 24.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.graphicsLayer {
                    val a = easeOut(phase(clock.floatValue, 0.2f, 0.6f))
                    alpha = a; translationY = (10 * (1 - a)).dp.toPx()
                },
            )
            Box(Modifier.padding(top = 14.dp).size(120.dp, 3.dp).clip(RoundedCornerShape(2.dp)).background(Tv.Chip)) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    // Pasek od lewej krawędzi do końca tuż przed wyjściem.
                    scaleX = easeOut(phase(clock.floatValue, 0.1f, SPLASH_OUT))
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                }.background(Tv.Gold))
            }
        }
    }
}

/** Logo z rysowaną literą V – osobna funkcja, żeby co klatkę przerysowywało się tylko ono. */
@Composable
private fun SplashLogo(clock: androidx.compose.runtime.FloatState) {
    VeLogoMark(72.dp, phase(clock.floatValue, 0.1f, 0.65f))
}

private const val SPLASH_OUT = 1.15f
private const val SPLASH_END = 1.5f

/** Sekundy od pokazania ekranu jako stan – do czytania w warstwach rysowania. */
@Composable
private fun rememberSecondsState(): androidx.compose.runtime.MutableFloatState {
    val t = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now -> t.floatValue = (now - start) / 1_000_000_000f }
    }
    return t
}
