package pl.virtualexchange.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.Api
import java.util.Locale
import kotlin.math.roundToInt

private val NODE_W = 196.dp
private val NODE_H = 124.dp

private fun goodColor(good: String): Color = when (good) {
    "energy" -> Color(0xFFF0B90B)
    "ore", "steel" -> Color(0xFF9AA4B2)
    "oil", "fuel" -> Color(0xFFE8833A)
    "silicon", "chips" -> Color(0xFF2962FF)
    "grain", "food" -> Color(0xFF0ECB81)
    "electronics" -> Color(0xFFB45CFF)
    "machines" -> Color(0xFF26C6DA)
    "litho" -> Color(0xFFFF6E9C)
    "wafers" -> Color(0xFF7C8CFF)
    "gpu" -> Color(0xFF76B900)
    else -> Color(0xFF848E9C)
}

private fun JSONObject.objects(key: String): List<JSONObject> {
    val arr = optJSONArray(key) ?: return emptyList()
    return (0 until arr.length()).map { arr.getJSONObject(it) }
}

private fun num(v: Double): String =
    if (v >= 100 || v == v.roundToInt().toDouble()) String.format(Locale.US, "%.0f", v)
    else String.format(Locale.US, "%.1f", v)

private class GraphData(view: JSONObject) {
    val catalog = view.optJSONObject("catalog") ?: JSONObject()
    val facilities = catalog.objects("facilities").associateBy { it.optString("id") }
    val goods = catalog.objects("goods").associateBy { it.optString("id") }
    val network = view.optJSONObject("network") ?: JSONObject()
    val nodes = network.objects("nodes")
    val links = network.objects("links")
    val report = network.optJSONObject("report") ?: JSONObject()
    val stock = network.optJSONObject("stock") ?: JSONObject()
    fun goodName(id: String) = if (id == "energy") "Energia" else goods[id]?.optString("name") ?: id
    fun facilityOf(node: JSONObject) = facilities[node.optString("type")] ?: JSONObject()
}

/** Sieć produkcyjna firmy w stylu grafu węzłów: przeciągaj zakłady, łącz wyjścia z wejściami. */
@Composable
fun ProductionScreen(store: Store, key: String, startTab: Int = 0, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var view by remember(key) { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var tab by remember(key, startTab) { mutableIntStateOf(startTab) }
    var selected by remember { mutableStateOf<Int?>(null) }
    var connectFrom by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    val camera = remember(key) { GraphCamera() }

    suspend fun reload() {
        try {
            view = Api.getObject("companies/$key/production", auth = true)
            error = ""
        } catch (e: Exception) {
            error = e.message ?: "Nie udało się wczytać produkcji"
        }
    }

    fun act(op: String, payload: JSONObject, success: String? = null) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val res = Api.post("companies/$key/production/$op", payload)
                if (res.has("network")) view = res else reload()
                val sale = res.optJSONObject("sale")
                if (sale != null) {
                    val unsold = sale.optString("unsold", "0").toDoubleOrNull() ?: 0.0
                    store.message = "Sprzedano ${sale.optString("sold")} VXC za ${sale.optString("usd")} USD" +
                        if (unsold > 0) " (niesprzedane ${sale.optString("unsold")} – za mało kupujących)." else "."
                } else if (success != null) store.message = success
            } catch (e: Exception) {
                store.message = e.message ?: "Operacja nie powiodła się"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(key) {
        while (true) {
            reload()
            delay(4000)
        }
    }

    Column(Modifier.fillMaxSize().background(Tv.Bg)) {
        // Nagłówek
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Wstecz", tint = Color.White, modifier = Modifier.clip(CircleShape).clickable(onClick = onBack).padding(4.dp).size(24.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(view?.optString("name") ?: key, color = Color.White, fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Produkcja i dostawy", color = Tv.Muted, fontSize = 12.sp)
            }
            val cash = view?.optString("cash", "0")?.toDoubleOrNull() ?: 0.0
            Column(horizontalAlignment = Alignment.End) {
                Text("Kasa", color = Tv.Muted, fontSize = 11.sp)
                Text(fmtUsd(cash) + " $", color = Color.White, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
            }
        }
        val v = view
        if (v == null) {
            Text(if (error.isNotEmpty()) error else "Wczytywanie…", color = Tv.Muted, modifier = Modifier.padding(16.dp))
            return@Column
        }
        val data = remember(v.toString()) { GraphData(v) }
        SummaryStrip(v)
        if (error.isNotBlank())
            Text("Nie udało się odświeżyć (dane mogą być nieaktualne): $error", color = Tv.Down, fontSize = 12.sp, maxLines = 2,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        if (v.optString("economy_error").isNotBlank())
            Text(v.optString("economy_error") + " – serwer ponawia; zakłady i koparki firm czekają.", color = Tv.Down,
                fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        if (store.message.isNotBlank()) {
            Text(store.message, color = Tv.Gold, fontSize = 12.sp, maxLines = 2, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
        TvTabs(listOf("Sieć", "Drzewo", "Buduj", "Rynek", "Umowy", "Raport"), tab, { tab = it },
            Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
        when (tab) {
            0 -> Box(Modifier.fillMaxSize()) {
                GraphCanvas(
                    data = data,
                    selected = selected,
                    connectFrom = connectFrom,
                    camera = camera,
                    modifier = Modifier.fillMaxSize(),
                    onSelect = { id ->
                        val from = connectFrom
                        if (from != null && from != id) {
                            connectFrom = null
                            act("link", JSONObject().put("from", from).put("to", id), "Połączono zakłady.")
                        } else {
                            selected = if (selected == id) null else id
                        }
                    },
                    onPort = { id -> connectFrom = if (connectFrom == id) null else id },
                    onMoved = { id, x, y -> act("move", JSONObject().put("node", id).put("x", x).put("y", y)) },
                )
                CameraButtons(camera, Modifier.align(if (selected != null) Alignment.TopEnd else Alignment.BottomEnd).padding(10.dp)) {
                    Text("Ułóż jako drzewo", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Tv.Gold)
                            .clickable { act("layout", JSONObject(), "Ułożono sieć od surowców do sklepów."); camera.fitted = false }
                            .padding(horizontal = 10.dp, vertical = 8.dp))
                }
                // Podpowiedź znika po chwili, żeby nie zasłaniała zakładów.
                var hint by remember(key) { mutableStateOf(true) }
                LaunchedEffect(key) { delay(6_000); hint = false }
                if (hint && connectFrom == null && selected == null && data.nodes.isNotEmpty()) {
                    Text("Przesuwaj palcem · przytrzymaj zakład, by go przenieść", color = Tv.Muted, fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).widthIn(max = 200.dp)
                            .clip(RoundedCornerShape(6.dp)).background(Tv.Bg.copy(alpha = 0.85f)).padding(8.dp))
                }
                if (connectFrom != null) {
                    Text("Dotknij zakładu docelowego, żeby połączyć. Dotknij portu ponownie, aby anulować.",
                        color = Tv.Gold, fontSize = 12.sp, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                            .clip(RoundedCornerShape(6.dp)).background(Tv.Bg.copy(alpha = 0.9f)).padding(8.dp))
                }
                val sel = selected?.let { id -> data.nodes.firstOrNull { it.optInt("id") == id } }
                if (sel != null) {
                    Box(Modifier.align(Alignment.BottomCenter).heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    NodePanel(data, sel, busy,
                        onConnect = { connectFrom = sel.optInt("id") },
                        onUpgrade = { act("upgrade", JSONObject().put("node", sel.optInt("id")), "Rozbudowano zakład.") },
                        onRemove = {
                            act("remove", JSONObject().put("node", sel.optInt("id")), "Sprzedano zakład.")
                            selected = null
                        },
                        onAutoBuy = { on -> act("autobuy", JSONObject().put("node", sel.optInt("id")).put("enabled", on)) },
                        onUnlink = { from, to -> act("unlink", JSONObject().put("from", from).put("to", to), "Rozłączono.") },
                    )
                    }
                } else if (data.nodes.isEmpty()) {
                    TvCard(Modifier.padding(12.dp).align(Alignment.Center)) {
                        Text("Pusta działka", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("Zbuduj pierwszy zakład w zakładce Buduj (np. Gospodarstwo i Sieć sklepów), a w Drzewie zbadaj kolejne technologie – np. Przetwórstwo żywności. Pamiętaj o zatrudnieniu ludzi.",
                            color = Tv.Muted, fontSize = 12.sp)
                    }
                }
            }
            1 -> TechTreeView(store, key) { scope.launch { reload() } }
            2 -> BuildList(data, v, busy, onTree = { tab = 1 }) { type ->
                val n = data.nodes.size
                act("build", JSONObject().put("type", type).put("x", 24.0 + (n % 3) * 240.0).put("y", 24.0 + (n / 3) * 150.0),
                    "Zbudowano zakład. Połącz go w zakładce Sieć.")
                tab = 0
            }
            3 -> MarketList(data, v)
            4 -> if (Api.offline) ContractsPanel(store, key) { data.goodName(it) } else TvCard(Modifier.padding(12.dp)) {
                Text("Umowy dostaw między firmami", color = Color.White, fontWeight = FontWeight.Bold)
                Text("Na serwerze firmy kupują i sprzedają na wspólnym rynku towarów (zakładka Rynek). Stałe umowy z innymi graczami dojdą w kolejnej wersji serwera.",
                    color = Tv.Muted, fontSize = 12.sp)
            }
            else -> ReportPanel(data, v, busy) { qty ->
                act("sell-coins", JSONObject().put("quantity", qty))
            }
        }
    }
}

@Composable
private fun SummaryStrip(v: JSONObject) {
    val employees = v.optInt("employees")
    val required = v.optInt("required_workers")
    val revenue = v.optString("last_revenue", "0").toDoubleOrNull() ?: 0.0
    val expense = v.optString("last_expense", "0").toDoubleOrNull() ?: 0.0
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatChip("Ludzie", "$employees/$required", if (employees < required) Tv.Down else Tv.Up, Modifier.weight(1f))
        StatChip("Przychód/h", fmtUsd(revenue), Tv.Up, Modifier.weight(1f))
        StatChip("Koszt/h", fmtUsd(expense), Tv.Down, Modifier.weight(1f))
        StatChip("Wynik/h", fmtUsd(revenue - expense), if (revenue >= expense) Tv.Up else Tv.Down, Modifier.weight(1f))
    }
}

@Composable
private fun StatChip(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(8.dp)).background(Tv.Card).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Text(label, color = Tv.Muted, fontSize = 11.sp, maxLines = 1)
        Text(value, color = color, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

/** Wspólne sterowanie widokiem grafu: przesuwanie jednym palcem (z bezwładnością), przybliżanie dwoma. */
private class GraphCamera {
    var pan by mutableStateOf(Offset(0f, 0f))
    var scale by mutableFloatStateOf(1f)
    /** Rozmiar okna w px (do dopasowania widoku). */
    var viewW by mutableFloatStateOf(0f)
    var viewH by mutableFloatStateOf(0f)
    var fitted by mutableStateOf(false)
    /** Granice treści w px przy skali 1 (żeby nie dało się „zgubić” grafu). */
    var bounds: androidx.compose.ui.geometry.Rect? = null
    private var lastFit: FloatArray? = null

    /** Ustawia kamerę tak, żeby prostokąt [minX..maxX]×[minY..maxY] (dp) zmieścił się w oknie. */
    fun fit(minX: Float, minY: Float, maxX: Float, maxY: Float, density: Float, minScale: Float = 0.45f, maxScale: Float = 1f) {
        if (viewW <= 0f || viewH <= 0f) return
        lastFit = floatArrayOf(minX, minY, maxX, maxY, density, minScale, maxScale)
        if (bounds == null) bounds = androidx.compose.ui.geometry.Rect(minX * density, minY * density, maxX * density, maxY * density)
        val w = (maxX - minX + 48f) * density
        val h = (maxY - minY + 48f) * density
        val s = minOf(viewW / w, viewH / h).coerceIn(minScale, maxScale)
        scale = s
        pan = Offset(
            if (w * s <= viewW) (viewW - (maxX - minX) * density * s) / 2f - minX * density * s else 24f * density - minX * density * s,
            if (h * s <= viewH) (viewH - (maxY - minY) * density * s) / 2f - minY * density * s else 24f * density - minY * density * s,
        )
        fitted = true
    }

    fun refit() { lastFit?.let { f -> fit(f[0], f[1], f[2], f[3], f[4], f[5], f[6]) } }

    /** Przybliżenie wokół punktu (np. środka ekranu albo palców). */
    fun zoomAround(point: Offset, factor: Float) {
        val old = scale
        val next = (old * factor).coerceIn(0.3f, 2.4f)
        pan = (pan - point) * (next / old) + point
        scale = next
        clamp()
    }

    fun moveBy(delta: Offset) { pan += delta; clamp() }

    /** Co najmniej ćwierć ekranu zostaje zajęta przez graf – nie da się odjechać w pustkę. */
    fun clamp() {
        val b = bounds ?: return
        if (viewW <= 0f) return
        val marginX = viewW * 0.25f
        val marginY = viewH * 0.25f
        val minPx = viewW - marginX - b.right * scale
        val maxPx = marginX - b.left * scale
        val minPy = viewH - marginY - b.bottom * scale
        val maxPy = marginY - b.top * scale
        pan = Offset(
            if (minPx <= maxPx) pan.x.coerceIn(minPx, maxPx) else (minPx + maxPx) / 2f,
            if (minPy <= maxPy) pan.y.coerceIn(minPy, maxPy) else (minPy + maxPy) / 2f,
        )
    }
}

@Composable
private fun CameraButtons(camera: GraphCamera, modifier: Modifier, extra: @Composable () -> Unit = {}) {
    Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        extra()
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("⤢" to 0f, "−" to 0.8f, "+" to 1.25f).forEach { (label, k) ->
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Chip.copy(alpha = 0.92f))
                        .clickable {
                            if (k == 0f) camera.refit()
                            else camera.zoomAround(Offset(camera.viewW / 2f, camera.viewH / 2f), k)
                        },
                    contentAlignment = Alignment.Center,
                ) { Text(label, color = Color.White, fontSize = 18.sp) }
            }
        }
    }
}

/** Warstwa „świata” grafu: wszystko w dp, przekształcane przez kamerę (przesunięcie i skala). */
@Composable
private fun GraphViewport(camera: GraphCamera, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { camera.viewW = it.width.toFloat(); camera.viewH = it.height.toFloat() }
            .background(Color(0xFF0E1216))
            .pointerInput(camera) {
                // Własny detektor: przesuwanie i szczypanie, a po puszczeniu palca bezwładność.
                // Gdy przeciąganie przejmie kafelek (np. przesuwanie zakładu), kamera ustępuje.
                val tracker = VelocityTracker()
                coroutineScope {
                    var fling: Job? = null
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        fling?.cancel()
                        tracker.resetTracking()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        var moving = false
                        var travelled = 0f
                        var multi = false
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.none { it.pressed }) break
                            if (!moving && event.changes.any { it.isConsumed }) return@awaitEachGesture
                            val pressed = event.changes.count { it.pressed }
                            if (pressed > 1) multi = true
                            val panDelta = event.calculatePan()
                            val zoom = event.calculateZoom()
                            if (!moving) {
                                travelled += panDelta.getDistance()
                                if (travelled > viewConfiguration.touchSlop || kotlin.math.abs(zoom - 1f) > 0.02f) moving = true
                            }
                            if (moving) {
                                if (zoom != 1f) camera.zoomAround(event.calculateCentroid(useCurrent = true), zoom)
                                camera.moveBy(panDelta)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            event.changes.firstOrNull { it.pressed }?.let { tracker.addPosition(it.uptimeMillis, it.position) }
                        }
                        if (moving && !multi) {
                            val v = tracker.calculateVelocity()
                            var vel = Offset(v.x, v.y)
                            if (vel.getDistance() > 300f) fling = launch {
                                var last = withFrameNanos { it }
                                while (vel.getDistance() > 40f) {
                                    withFrameNanos { now ->
                                        val dt = (now - last) / 1e9f; last = now
                                        camera.moveBy(vel * dt)
                                        vel *= kotlin.math.exp(-5f * dt)
                                    }
                                }
                            }
                        }
                    }
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val step = 28.dp.toPx() * camera.scale
            val ox = ((camera.pan.x % step) + step) % step
            val oy = ((camera.pan.y % step) + step) % step
            var x = ox
            while (x < size.width) {
                var y = oy
                while (y < size.height) { drawCircle(Color(0xFF1E2329), 1.6f, Offset(x, y)); y += step }
                x += step
            }
        }
        Box(
            Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .requiredSize(WORLD_W, WORLD_H)
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = camera.scale; scaleY = camera.scale
                    translationX = camera.pan.x; translationY = camera.pan.y
                },
            content = content,
        )
    }
}

private val WORLD_W = 2600.dp
private val WORLD_H = 2000.dp

@Composable
private fun GraphCanvas(
    data: GraphData,
    selected: Int?,
    connectFrom: Int?,
    camera: GraphCamera,
    modifier: Modifier,
    onSelect: (Int) -> Unit,
    onPort: (Int) -> Unit,
    onMoved: (Int, Double, Double) -> Unit,
) {
    val density = LocalDensity.current
    val dragPos = remember { mutableStateMapOf<Int, Offset>() }   // pozycje w dp podczas przeciągania
    val flow by rememberInfiniteTransition(label = "flow").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "flowPhase")
    fun posDp(node: JSONObject): Offset =
        dragPos[node.optInt("id")] ?: Offset(node.optDouble("x", 0.0).toFloat(), node.optDouble("y", 0.0).toFloat())

    // Pierwsze wejście (i po „Ułóż jako drzewo”): cała sieć mieści się w oknie.
    LaunchedEffect(camera.fitted, camera.viewW, data.nodes.size) {
        if (!camera.fitted && camera.viewW > 0f && data.nodes.isNotEmpty()) {
            val xs = data.nodes.map { it.optDouble("x", 0.0).toFloat() }
            val ys = data.nodes.map { it.optDouble("y", 0.0).toFloat() }
            camera.fit(xs.min(), ys.min(), xs.max() + NODE_W.value, ys.max() + NODE_H.value, density.density)
        }
    }
    // Granice przesuwania obejmują wszystkie zakłady (także dopiero co zbudowane).
    if (data.nodes.isNotEmpty()) {
        val xs = data.nodes.map { posDp(it).x }
        val ys = data.nodes.map { posDp(it).y }
        val d = density.density
        camera.bounds = androidx.compose.ui.geometry.Rect(xs.min() * d, ys.min() * d, (xs.max() + NODE_W.value) * d, (ys.max() + NODE_H.value) * d)
    }

    GraphViewport(camera, modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val d = density.density
            val byId = data.nodes.associateBy { it.optInt("id") }
            data.links.forEach { link ->
                val a = byId[link.optInt("from")] ?: return@forEach
                val b = byId[link.optInt("to")] ?: return@forEach
                val pa = posDp(a); val pb = posDp(b)
                val start = Offset((pa.x + NODE_W.value) * d, (pa.y + NODE_H.value / 2) * d)
                val end = Offset(pb.x * d, (pb.y + NODE_H.value / 2) * d)
                val color = goodColor(link.optString("good"))
                val dx = ((end.x - start.x) / 2f).coerceAtLeast(60f)
                val path = Path().apply {
                    moveTo(start.x, start.y)
                    cubicTo(start.x + dx, start.y, end.x - dx, end.y, end.x, end.y)
                }
                drawPath(path, color.copy(alpha = 0.25f), style = Stroke(width = 9f))
                drawPath(path, color, style = Stroke(width = 3f))
                for (k in 0 until 4) {
                    val t = (flow + k / 4f) % 1f
                    val u = 1 - t
                    val px = u * u * u * start.x + 3 * u * u * t * (start.x + dx) + 3 * u * t * t * (end.x - dx) + t * t * t * end.x
                    val py = u * u * u * start.y + 3 * u * u * t * start.y + 3 * u * t * t * end.y + t * t * t * end.y
                    drawCircle(color, 5.5f, Offset(px, py))
                }
                // strzałka przy wejściu odbiorcy
                drawCircle(color, 6f, end)
            }
        }
        data.nodes.forEach { node ->
            val id = node.optInt("id")
            val p = posDp(node)
            val f = data.facilityOf(node)
            val rep = data.report.optJSONObject(id.toString())
            val eff = rep?.optDouble("efficiency", 0.0) ?: 0.0
            val status = rep?.optString("status") ?: "Czeka na pierwszą godzinę"
            val ok = status.startsWith("Pełna") || status.startsWith("Moc") || status.startsWith("Sprzedaż")
            val accent = goodColor(f.optJSONObject("outputs")?.keys()?.asSequence()?.firstOrNull() ?: "")
            val borderColor = when {
                connectFrom == id -> Tv.Gold
                selected == id -> Color.White
                ok -> Tv.Up.copy(alpha = 0.55f)
                else -> Tv.Down.copy(alpha = 0.6f)
            }
            Box(
                Modifier
                    .offset(p.x.dp, p.y.dp)
                    .size(NODE_W, NODE_H)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Tv.Card)
                    .border(if (selected == id) 2.dp else 1.5.dp, borderColor, RoundedCornerShape(12.dp))
                    .pointerInput(id) {
                        detectDragGesturesAfterLongPress(
                            onDragEnd = { dragPos[id]?.let { end -> onMoved(id, end.x.toDouble(), end.y.toDouble()) } },
                        ) { change, drag ->
                            change.consume()
                            val cur = dragPos[id] ?: Offset(node.optDouble("x", 0.0).toFloat(), node.optDouble("y", 0.0).toFloat())
                            dragPos[id] = Offset((cur.x + drag.x / density.density).coerceIn(0f, WORLD_W.value - NODE_W.value),
                                (cur.y + drag.y / density.density).coerceIn(0f, WORLD_H.value - NODE_H.value))
                        }
                    }
                    .clickable { onSelect(id) }
            ) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VeGlyph(f.optString("icon"), accent, 34.dp)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(f.optString("name", node.optString("type")), color = Color.White, fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("poziom ${node.optInt("level", 1)}/5", color = Tv.Gold, fontSize = 10.sp)
                        }
                    }
                    Text(status, color = if (ok) Tv.Muted else Tv.Down, fontSize = 11.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    val produced = rep?.optJSONObject("produced")
                    if (produced != null && produced.length() > 0) {
                        Text(produced.keys().asSequence().take(2).joinToString("  ") { g -> "+" + num(produced.optDouble(g)) + " " + data.goodName(g) },
                            color = Tv.Up, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.weight(1f))
                    LinearProgressIndicator(
                        progress = { eff.toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = if (ok) Tv.Up else Tv.Down, trackColor = Tv.Line,
                    )
                }
            }
            val hasOutputs = f.optJSONObject("outputs")?.length() ?: 0
            if (hasOutputs > 0 || f.optDouble("makes_energy", 0.0) > 0) {
                Box(
                    Modifier
                        .offset((p.x + NODE_W.value - 12f).dp, (p.y + NODE_H.value / 2 - 12f).dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(if (connectFrom == id) Tv.Gold else accent)
                        .border(3.dp, Tv.Bg, CircleShape)
                        .clickable { onPort(id) },
                    contentAlignment = Alignment.Center,
                ) { Text("→", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/* ---------------------------------------------------------------- drzewa rozwoju */

private val TECH_W = 184.dp
private val TECH_H = 152.dp
private const val TECH_DX = 222f
private const val TECH_DY = 174f

private fun techPos(t: JSONObject) = Offset(20f + t.optInt("col") * TECH_DX, 20f + t.optInt("row") * TECH_DY)

private fun techColor(status: String) = when (status) {
    "done" -> Tv.Up; "active" -> Tv.Blue; "available" -> Tv.Gold; else -> Color(0xFF3A4049)
}

/** Postęp drzewa: suma zdobytych poziomów / suma maksymalnych. */
private fun treeProgress(tree: JSONObject): Pair<Int, Int> {
    val nodes = tree.objects("nodes")
    return nodes.sumOf { it.optInt("level") } to nodes.sumOf { it.optInt("max") }
}

/** Drzewa rozwoju firmy (zarządzanie + drzewo branżowe), jak w grach strategicznych: poziomy, wymagania, przyspieszenie. */
@Composable
private fun TechTreeView(store: Store, key: String, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var view by remember(key) { mutableStateOf<JSONObject?>(null) }
    var treeIdx by remember(key) { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(key) {
        while (true) {
            view = try { Api.getObject("companies/$key/tech", auth = true) } catch (e: Exception) { message = e.message ?: ""; view }
            delay(2500)
        }
    }
    val v = view ?: run { Text("Wczytywanie drzew…", color = Tv.Muted, modifier = Modifier.padding(16.dp)); return }
    val trees = v.objects("trees")
    if (trees.isEmpty()) return
    val tree = trees[treeIdx.coerceIn(0, trees.size - 1)]
    val nodes = tree.objects("nodes")
    val byId = nodes.associateBy { it.optString("id") }
    val activeId = v.opt("active") as? String
    val activeNode = activeId?.let { id -> trees.firstNotNullOfOrNull { t -> t.objects("nodes").firstOrNull { it.optString("id") == id } } }
    val camera = remember(key, tree.optString("id")) { GraphCamera() }
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(0.35f, 1f,
        infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulseA")
    val flow by rememberInfiniteTransition(label = "flow").animateFloat(0f, 24f,
        infiniteRepeatable(tween(900, easing = LinearEasing)), label = "flowA")
    val dens = LocalDensity.current.density
    LaunchedEffect(camera.viewW, nodes.size, tree.optString("id")) {
        if (!camera.fitted && camera.viewW > 0f && nodes.isNotEmpty()) {
            val maxRow = nodes.maxOf { it.optInt("row") }
            val cols = minOf(nodes.maxOf { it.optInt("col") }, 2)
            camera.fit(0f, 0f, 20f + cols * TECH_DX + TECH_W.value, 20f + maxRow * TECH_DY + TECH_H.value, dens, minScale = 0.45f, maxScale = 0.9f)
        }
    }
    if (nodes.isNotEmpty()) {
        // Start pokazuje pierwsze kolumny, ale przesunąć można się do samego końca drzewa.
        val maxCol = nodes.maxOf { it.optInt("col") }
        val maxRow = nodes.maxOf { it.optInt("row") }
        camera.bounds = androidx.compose.ui.geometry.Rect(0f, 0f, (40f + maxCol * TECH_DX + TECH_W.value) * dens, (40f + maxRow * TECH_DY + TECH_H.value) * dens)
    }

    fun research(id: String, speedup: Boolean = false) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                view = Api.post("companies/$key/tech", JSONObject().put("tech", id).put("speedup", speedup))
                message = if (speedup) "Badanie ukończone od razu." else "Rozpoczęto: ${byId[id]?.optString("name") ?: id}"
                onChanged()
            } catch (e: Exception) {
                message = e.message ?: "Nie udało się"
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Przełącznik drzew
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            trees.forEachIndexed { i, t ->
                val (got, max) = treeProgress(t)
                val sel = i == treeIdx
                Row(
                    Modifier.clip(RoundedCornerShape(12.dp))
                        .background(if (sel) Tv.Gold.copy(alpha = 0.14f) else Tv.Card)
                        .border(1.dp, if (sel) Tv.Gold else Tv.Line, RoundedCornerShape(12.dp))
                        .clickable { treeIdx = i; selected = null }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VeGlyph(t.optString("icon"), if (sel) Tv.Gold else Tv.Muted, 30.dp)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(t.optString("name"), color = if (sel) Color.White else Tv.Light, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("$got / $max poziomów", color = Tv.Muted, fontSize = 10.sp)
                    }
                }
            }
        }
        // Trwające badanie
        if (activeNode != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp).clip(RoundedCornerShape(10.dp))
                    .background(Tv.Blue.copy(alpha = 0.12f)).border(1.dp, Tv.Blue.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VeGlyph(activeNode.optString("icon"), Tv.Blue, 30.dp)
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text("${activeNode.optString("name")} → poz. ${activeNode.optInt("level") + 1}", color = Color.White, fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator(progress = { activeNode.optDouble("progress").toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = Tv.Blue, trackColor = Tv.Line)
                    Text("zostało ${num(activeNode.optDouble("hours_left"))} h gry · R&D ×${num(v.optDouble("speed", 1.0))}", color = Tv.Muted, fontSize = 10.sp)
                }
                Row(
                    Modifier.clip(RoundedCornerShape(8.dp)).background(Tv.Gold).clickable(enabled = !busy) { research(activeNode.optString("id"), true) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Bolt, null, tint = Color.Black, modifier = Modifier.size(16.dp))
                    Text(fmtCompact(activeNode.optDouble("speedup_cost")), color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            GraphViewport(camera, Modifier.fillMaxSize()) {
                Canvas(Modifier.fillMaxSize()) {
                    val d = density
                    nodes.forEach { t ->
                        val to = techPos(t)
                        val arr = t.optJSONArray("requires") ?: return@forEach
                        for (i in 0 until arr.length()) {
                            val from = byId[arr.getString(i)] ?: continue
                            val pf = techPos(from)
                            val start = Offset((pf.x + TECH_W.value) * d, (pf.y + TECH_H.value / 2) * d)
                            val end = Offset(to.x * d, (to.y + TECH_H.value / 2) * d)
                            val fromLv = from.optInt("level")
                            val toStatus = t.optString("status")
                            val color = when {
                                fromLv > 0 && t.optInt("level") > 0 -> Tv.Up
                                fromLv > 0 && toStatus == "available" -> Tv.Gold
                                fromLv > 0 -> Tv.Gold.copy(alpha = 0.45f)
                                else -> Color(0xFF3A4049)
                            }
                            val dx = ((end.x - start.x) / 2f).coerceAtLeast(40f)
                            val path = Path().apply { moveTo(start.x, start.y); cubicTo(start.x + dx, start.y, end.x - dx, end.y, end.x, end.y) }
                            if (fromLv > 0 && t.optInt("level") > 0) {
                                drawPath(path, color.copy(alpha = 0.25f), style = Stroke(width = 9f))
                                drawPath(path, color, style = Stroke(width = 3.5f))
                            } else {
                                drawPath(path, color, style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), if (toStatus == "available") -flow else 0f)))
                            }
                            drawCircle(color, 5f * d / 2f, end)
                        }
                    }
                }
                nodes.forEach { t ->
                    val id = t.optString("id")
                    TechNodeCard(t, techPos(t), selected == id, pulse, canStart = activeId == null && !busy,
                        onClick = { selected = if (selected == id) null else id },
                        onUpgrade = { research(id) })
                }
            }
            val sel = selected?.let { byId[it] }
            if (sel != null) {
                TechPanel(sel, v, busy, message, Modifier.align(Alignment.BottomCenter), onClose = { selected = null },
                    onSpeedup = { research(sel.optString("id"), true) }) { research(sel.optString("id")) }
            } else {
                CameraButtons(camera, Modifier.align(Alignment.BottomEnd).padding(10.dp))
                var hint by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) { delay(6_000); hint = false }
                if (hint || message.isNotBlank()) Text(if (message.isNotBlank()) message else "Dotknij węzła po szczegóły",
                    color = if (message.isNotBlank()) Tv.Gold else Tv.Muted, fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).widthIn(max = 220.dp)
                        .clip(RoundedCornerShape(6.dp)).background(Tv.Bg.copy(alpha = 0.85f)).padding(8.dp))
            }
        }
    }
}

@Composable
private fun TechNodeCard(t: JSONObject, p: Offset, selected: Boolean, pulse: Float, canStart: Boolean, onClick: () -> Unit, onUpgrade: () -> Unit) {
    val status = t.optString("status")
    val color = techColor(status)
    val level = t.optInt("level")
    val max = t.optInt("max", 1)
    val locked = status == "locked"
    Box(
        Modifier.offset(p.x.dp, p.y.dp).size(TECH_W, TECH_H).clip(RoundedCornerShape(14.dp))
            .background(if (locked) Color(0xFF12161C) else Tv.Card)
            .border(if (selected) 2.5.dp else 1.5.dp, if (status == "available") color.copy(alpha = pulse) else color, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VeGlyph(if (locked) "🔒" else t.optString("icon"), if (locked) Tv.Muted else color, 34.dp)
                Column(Modifier.padding(start = 8.dp).weight(1f)) {
                    Text(t.optString("name"), color = if (locked) Tv.Muted else Color.White, fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 14.sp)
                }
            }
            // Pasek poziomów jak w grach strategicznych
            Row(Modifier.fillMaxWidth().padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                val segs = max.coerceAtMost(10)
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (i in 0 until segs) {
                        val filled = i < level * segs / max.coerceAtLeast(1)
                        Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(2.dp))
                            .background(if (filled) (if (level >= max) Tv.Up else Tv.Gold) else Tv.Line))
                    }
                }
                Text("$level/$max", color = if (level >= max) Tv.Up else Tv.Light, fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace, modifier = Modifier.padding(start = 6.dp))
            }
            Text(if (status == "available" && t.optString("next_effect").isNotBlank()) t.optString("next_effect") else t.optString("effect"),
                color = if (locked) Tv.Muted else Tv.Light, fontSize = 10.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
            Spacer(Modifier.weight(1f))
            when {
                status == "active" -> {
                    LinearProgressIndicator(progress = { t.optDouble("progress").toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)), color = Tv.Blue, trackColor = Tv.Line)
                    Text("badanie · ${num(t.optDouble("hours_left"))} h", color = Tv.Blue, fontSize = 10.sp)
                }
                level >= max -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CheckCircle, null, tint = Tv.Up, modifier = Modifier.size(14.dp))
                    Text(" maksymalny poziom", color = Tv.Up, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                }
                status == "available" -> Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(if (canStart) Tv.Gold else Tv.Chip)
                        .clickable(enabled = canStart, onClick = onUpgrade)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.ArrowUpward, null, tint = if (canStart) Color.Black else Tv.Muted, modifier = Modifier.size(14.dp))
                    Text(if (t.optDouble("cost") > 0) " ${fmtCompact(t.optDouble("cost"))} $ · ${num(t.optDouble("hours"))} h" else " ulepsz · ${num(t.optDouble("hours"))} h",
                        color = if (canStart) Color.Black else Tv.Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                else -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Lock, null, tint = Tv.Muted, modifier = Modifier.size(13.dp))
                    Text(" wymagania", color = Tv.Muted, fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun TechPanel(t: JSONObject, v: JSONObject, busy: Boolean, message: String, modifier: Modifier,
                      onClose: () -> Unit, onSpeedup: () -> Unit, onResearch: () -> Unit) {
    val status = t.optString("status")
    val level = t.optInt("level")
    val max = t.optInt("max", 1)
    val checks = t.optJSONArray("checks")
    val allOk = checks == null || (0 until checks.length()).all { checks.getJSONObject(it).optBoolean("ok") }
    Column(
        modifier.fillMaxWidth().padding(8.dp).clip(RoundedCornerShape(16.dp)).background(Tv.Card)
            .border(1.dp, techColor(status).copy(alpha = 0.6f), RoundedCornerShape(16.dp)).heightIn(max = 380.dp)
            .verticalScroll(rememberScrollState()).padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VeGlyph(t.optString("icon"), techColor(status), 42.dp)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(t.optString("name"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("Poziom $level / $max", color = Tv.Gold, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
            Icon(Icons.Outlined.Close, "Zamknij", tint = Tv.Muted, modifier = Modifier.clip(CircleShape).clickable(onClick = onClose).padding(6.dp).size(20.dp))
        }
        Text(t.optString("description"), color = Tv.Light, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Tv.Bg).padding(8.dp)) {
                Text("Teraz", color = Tv.Muted, fontSize = 10.sp)
                Text(if (level > 0) t.optString("effect") else "—", color = Color.White, fontSize = 12.sp)
            }
            if (level < max) Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Tv.Gold.copy(alpha = 0.1f)).padding(8.dp)) {
                Text("Poziom ${level + 1}", color = Tv.Gold, fontSize = 10.sp)
                Text(t.optString("next_effect"), color = Color.White, fontSize = 12.sp)
            }
        }
        val unlocks = t.objects("unlocks")
        if (unlocks.isNotEmpty()) {
            Text("Odblokowuje zakłady", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 10.dp))
            unlocks.forEach { u ->
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    VeGlyph(u.optString("icon"), if (u.optBoolean("built")) Tv.Up else Tv.Light, 24.dp)
                    Text("  ${u.optString("name")}" + if (u.optBoolean("built")) " · masz" else "", color = Color.White, fontSize = 13.sp)
                }
            }
        }
        if (checks != null && checks.length() > 0 && level < max && status != "active") {
            Text("Wymagania", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 10.dp))
            for (i in 0 until checks.length()) {
                val c = checks.getJSONObject(i)
                val ok = c.optBoolean("ok")
                Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.Cancel, null, tint = if (ok) Tv.Up else Tv.Down, modifier = Modifier.size(16.dp))
                    Text("  " + c.optString("label"), color = if (ok) Tv.Light else Tv.Muted, fontSize = 13.sp)
                }
            }
        }
        val other = v.opt("active") as? String
        when {
            status == "active" -> {
                Text("Trwają badania: zostało ${num(t.optDouble("hours_left"))} h gry (tempo ×${num(v.optDouble("speed", 1.0))} dzięki działowi R&D).",
                    color = Tv.Blue, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                Button(onClick = onSpeedup, enabled = !busy, shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(44.dp)) {
                    Icon(Icons.Outlined.Bolt, null, tint = Color.Black, modifier = Modifier.size(18.dp))
                    Text(" Przyspiesz · ${fmtUsd(t.optDouble("speedup_cost"))} USD", color = Color.Black, fontWeight = FontWeight.SemiBold)
                }
            }
            level >= max -> Text("Maksymalny poziom – efekt działa we wszystkich zakładach firmy.", color = Tv.Up, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            else -> Button(
                onClick = onResearch, enabled = !busy && status == "available" && allOk && other == null,
                shape = RoundedCornerShape(8.dp), colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(44.dp),
            ) {
                Text(when {
                    other != null -> "Trwa inne badanie"
                    status == "locked" -> "Najpierw spełnij wymagania"
                    !allOk -> "Brakuje środków"
                    else -> "Ulepsz do poz. ${level + 1} · ${fmtUsd(t.optDouble("cost"))} USD · ${num(t.optDouble("hours"))} h"
                }, fontWeight = FontWeight.SemiBold, color = Color.Black)
            }
        }
        if (message.isNotBlank()) Text(message, color = Tv.Gold, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Skrót drzew rozwoju na karcie firmy. */
@Composable
fun ResearchSummary(key: String, onOpen: () -> Unit) {
    var view by remember(key) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(key) {
        while (true) {
            view = try { Api.getObject("companies/$key/tech", auth = true) } catch (_: Exception) { view }
            delay(5000)
        }
    }
    val v = view ?: return
    val trees = v.objects("trees")
    val activeId = v.opt("active") as? String
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text("Drzewa rozwoju", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Branża: ${v.optString("sector")} · każda branża ma własne drzewo.", color = Tv.Muted, fontSize = 11.sp,
            modifier = Modifier.padding(bottom = 6.dp))
        trees.forEach { t ->
            val (got, max) = treeProgress(t)
            val available = t.objects("nodes").count { it.optString("status") == "available" }
            val active = activeId?.let { id -> t.objects("nodes").firstOrNull { it.optString("id") == id } }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Bg)
                    .clickable(onClick = onOpen).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VeGlyph(t.optString("icon"), Tv.Gold, 36.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(t.optString("name"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    LinearProgressIndicator(progress = { if (max > 0) got.toFloat() / max else 0f },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = Tv.Gold, trackColor = Tv.Line)
                    Text(when {
                        active != null -> "Badanie: ${active.optString("name")} · ${num(active.optDouble("hours_left"))} h"
                        available > 0 -> "$available ulepszeń dostępnych"
                        else -> "$got / $max poziomów"
                    }, color = if (active != null) Tv.Blue else if (available > 0) Tv.Gold else Tv.Muted, fontSize = 11.sp)
                }
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Tv.Muted)
            }
        }
    }
}

@Composable
private fun NodePanel(
    data: GraphData,
    node: JSONObject,
    busy: Boolean,
    onConnect: () -> Unit,
    onUpgrade: () -> Unit,
    onRemove: () -> Unit,
    onAutoBuy: (Boolean) -> Unit,
    onUnlink: (Int, Int) -> Unit,
) {
    val f = data.facilityOf(node)
    val id = node.optInt("id")
    val level = node.optInt("level", 1)
    val rep = data.report.optJSONObject(id.toString())
    val buildCost = f.optString("build_cost", "0").toDoubleOrNull() ?: 0.0
    val upgradeCost = buildCost * 0.8 * level
    TvCard(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VeGlyph(f.optString("icon"), Tv.Gold, 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(f.optString("name"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text("Poziom $level/5 • ${f.optString("description")}", color = Tv.Muted, fontSize = 10.sp, maxLines = 2)
            }
        }
        if (rep != null) {
            val produced = rep.optJSONObject("produced")
            val consumed = rep.optJSONObject("consumed")
            Text("Ostatnia godzina: " + rep.optString("status"), color = Color.White, fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp))
            if (produced != null && produced.length() > 0) {
                Text("Wytworzono: " + produced.keys().asSequence().joinToString { g -> num(produced.optDouble(g)) + " " + data.goodName(g) },
                    color = Tv.Up, fontSize = 11.sp)
            }
            if (consumed != null && consumed.length() > 0) {
                Text("Zużyto: " + consumed.keys().asSequence().joinToString { g -> num(consumed.optDouble(g)) + " " + data.goodName(g) },
                    color = Tv.Muted, fontSize = 11.sp)
            }
        }
        val inputs = f.optJSONObject("inputs")
        if (inputs != null && inputs.length() > 0) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Autozakup brakujących surowców", color = Color.White, fontSize = 11.sp)
                    Text("Najpierw własny magazyn, potem inne firmy, na końcu droższy import.", color = Tv.Muted, fontSize = 9.sp)
                }
                Switch(checked = node.optBoolean("auto_buy", true), onCheckedChange = onAutoBuy,
                    colors = SwitchDefaults.colors(checkedTrackColor = Tv.Blue))
            }
        }
        val incoming = data.links.filter { it.optInt("to") == id }
        val outgoing = data.links.filter { it.optInt("from") == id }
        (incoming + outgoing).distinctBy { it.optInt("from") to it.optInt("to") }.forEach { l ->
            val other = data.nodes.firstOrNull { it.optInt("id") == (if (l.optInt("from") == id) l.optInt("to") else l.optInt("from")) }
            val otherName = other?.let { data.facilityOf(it).optString("name") } ?: "?"
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(goodColor(l.optString("good"))))
                Text((if (l.optInt("from") == id) "→ " else "← ") + otherName + " (" + data.goodName(l.optString("good")) + ")",
                    color = Tv.Light, fontSize = 11.sp, modifier = Modifier.weight(1f).padding(start = 6.dp))
                Text("Rozłącz", color = Tv.Down, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { onUnlink(l.optInt("from"), l.optInt("to")) })
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onConnect, modifier = Modifier.weight(1f), enabled = !busy) {
                Text("Połącz →", fontSize = 11.sp, color = Tv.Light)
            }
            Button(onClick = onUpgrade, enabled = !busy && level < 5, modifier = Modifier.weight(1.3f),
                colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold)) {
                Text(if (level < 5) "Rozbuduj ${fmtUsd(upgradeCost)}" else "MAX", fontSize = 11.sp, color = Color.Black)
            }
            OutlinedButton(onClick = onRemove, modifier = Modifier.weight(0.8f), enabled = !busy) {
                Text("Sprzedaj", fontSize = 11.sp, color = Tv.Down)
            }
        }
    }
}

private fun recipe(data: GraphData, f: JSONObject): String {
    fun side(o: JSONObject?) = o?.keys()?.asSequence()?.joinToString(" + ") { g -> num(o.optDouble(g)) + " " + data.goodName(g) } ?: ""
    val inp = side(f.optJSONObject("inputs"))
    val energy = f.optDouble("energy", 0.0)
    val parts = ArrayList<String>()
    if (inp.isNotEmpty()) parts.add(inp)
    if (energy > 0) parts.add(num(energy) + " MWh")
    val left = if (parts.isEmpty()) "—" else parts.joinToString(" + ")
    val out = when {
        f.optDouble("store_capacity", 0.0) > 0 -> "sprzedaż ${num(f.optDouble("store_capacity"))} szt./h"
        f.optDouble("hashrate", 0.0) > 0 -> "${num(f.optDouble("hashrate"))} TH/s → VXC"
        f.optDouble("makes_energy", 0.0) > 0 -> "${num(f.optDouble("makes_energy"))} MWh energii"
        else -> side(f.optJSONObject("outputs"))
    }
    return "$left  →  $out  /h"
}

@Composable
private fun BuildList(data: GraphData, v: JSONObject, busy: Boolean, onTree: () -> Unit, onBuild: (String) -> Unit) {
    val cash = v.optString("cash", "0").toDoubleOrNull() ?: 0.0
    val locked = v.optJSONObject("locked") ?: JSONObject()
    val tiers = listOf("Wydobycie i rolnictwo", "Przetwórstwo", "Fabryki", "Handel i krypto")
    val list = data.facilities.values.sortedWith(compareBy({ it.optInt("tier") }, { it.optString("build_cost").toDoubleOrNull() ?: 0.0 }))
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("Każdy zakład potrzebuje pracowników (płaca ${v.optString("wage")} USD/h) i prądu z sieci " +
                "(${v.optString("grid_price")} USD/MWh) albo z własnej elektrowni. Surowce kupisz od innych firm lub z importu (+35%).",
                color = Tv.Muted, fontSize = 11.sp)
        }
        var lastTier = -1
        list.forEach { f ->
            val tier = f.optInt("tier")
            if (tier != lastTier) {
                lastTier = tier
                item(key = "tier$tier") {
                    Text(tiers.getOrElse(tier) { "Inne" }, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                }
            }
            item(key = f.optString("id")) {
                val cost = f.optString("build_cost").toDoubleOrNull() ?: 0.0
                TvCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VeGlyph(f.optString("icon"), if (locked.optString(f.optString("id")).isNotEmpty()) Tv.Muted else Tv.Gold, 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.optString("name"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(recipe(data, f), color = Tv.Light, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            Text("${f.optInt("workers")} pracowników • ${f.optString("description")}", color = Tv.Muted, fontSize = 10.sp)
                        }
                        val lockedBy = locked.optString(f.optString("id"))
                        if (lockedBy.isNotEmpty()) {
                            Column(horizontalAlignment = Alignment.End, modifier = Modifier.clickable(onClick = onTree)) {
                                Icon(Icons.Outlined.Lock, null, tint = Tv.Gold, modifier = Modifier.size(18.dp))
                                Text(lockedBy, color = Tv.Gold, fontSize = 10.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                    modifier = Modifier.widthIn(max = 96.dp))
                            }
                        } else {
                            Button(onClick = { onBuild(f.optString("id")) }, enabled = !busy && cash >= cost,
                                colors = ButtonDefaults.buttonColors(containerColor = Tv.Up)) {
                                Text(fmtUsd(cost), fontSize = 11.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarketList(data: GraphData, v: JSONObject) {
    val market = v.optJSONObject("market") ?: JSONObject()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Text("Ceny hurtowe zmieniają się co godzinę gry: gdy popyt przewyższa podaż, cena rośnie (maks. ±12%/h). " +
                "Towary konsumpcyjne nie podrożeją powyżej ceny importu.", color = Tv.Muted, fontSize = 11.sp)
        }
        items(data.goods.values.toList(), key = { it.optString("id") }) { g ->
            val id = g.optString("id")
            val row = market.optJSONObject(id) ?: JSONObject()
            val price = row.optString("price", g.optString("base_price")).toDoubleOrNull() ?: 0.0
            val hist = row.optJSONArray("history") ?: JSONArray()
            val first = if (hist.length() > 0) hist.optDouble(maxOf(0, hist.length() - 24)) else price
            val change = if (first > 0) (price - first) / first * 100.0 else 0.0
            val stock = data.stock.optDouble(id, 0.0)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Tv.Card).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(goodColor(id)))
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(g.optString("name") + if (g.optBoolean("consumer")) "  • konsumpcja" else "",
                        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("Podaż ${num(row.optDouble("supply", 0.0))} • popyt ${num(row.optDouble("demand", 0.0))} • " +
                        "twój magazyn ${num(stock)} ${g.optString("unit")}", color = Tv.Muted, fontSize = 10.sp)
                }
                Sparkline(hist, Modifier.width(56.dp).height(24.dp), if (change >= 0) Tv.Up else Tv.Down)
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp)) {
                    Text(fmtUsd(price), color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                    Text((if (change >= 0) "+" else "") + String.format(Locale.US, "%.1f%%", change),
                        color = if (change >= 0) Tv.Up else Tv.Down, fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun Sparkline(hist: JSONArray, modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val n = hist.length()
        if (n < 2) return@Canvas
        val vals = (0 until n).map { hist.optDouble(it) }
        val lo = vals.min(); val hi = vals.max(); val span = (hi - lo).takeIf { it > 1e-9 } ?: 1.0
        val path = Path()
        vals.forEachIndexed { i, value ->
            val x = size.width * i / (n - 1)
            val y = size.height - ((value - lo) / span * size.height).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 2f))
    }
}

@Composable
private fun ReportPanel(data: GraphData, v: JSONObject, busy: Boolean, onSellCoins: (String) -> Unit) {
    var qty by remember { mutableStateOf("") }
    val employees = v.optInt("employees")
    val required = v.optInt("required_workers")
    val coins = v.optString("coins", "0").toDoubleOrNull() ?: 0.0
    val coinPrice = v.optString("coin_price", "0").toDoubleOrNull() ?: 0.0
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TvCard {
                Text("Wskazówki", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                val tips = ArrayList<String>()
                if (employees < required) tips.add("Brakuje ${required - employees} pracowników — zakłady pracują na ${(100 * employees / maxOf(required, 1))}% mocy. Zatrudnij ich na karcie firmy.")
                val problems = data.nodes.mapNotNull { n ->
                    val st = data.report.optJSONObject(n.optInt("id").toString())?.optString("status") ?: return@mapNotNull null
                    if (st.startsWith("Brak")) data.facilityOf(n).optString("name") + ": " + st else null
                }
                tips.addAll(problems)
                if (data.nodes.none { data.facilityOf(it).optDouble("store_capacity", 0.0) > 0 } &&
                    data.nodes.any { n -> data.facilityOf(n).optJSONObject("outputs")?.keys()?.asSequence()?.any { data.goods[it]?.optBoolean("consumer") == true } == true })
                    tips.add("Produkujesz towary konsumpcyjne, ale nie masz sklepu — ludzie ich nie kupią.")
                if (tips.isEmpty()) tips.add("Wszystko działa. Rozbudowa zakładów zwiększa wydajność, dział badań w firmie podnosi wydajność o 3% na poziom.")
                tips.forEach { Text("• $it", color = Tv.Light, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
        item {
            TvCard {
                Text("Magazyn", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                val keys = data.stock.keys().asSequence().toList()
                if (keys.isEmpty()) Text("Pusto", color = Tv.Muted, fontSize = 12.sp)
                keys.forEach { g ->
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Text(data.goodName(g), color = Tv.Light, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text(num(data.stock.optDouble(g)), color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
        item {
            TvCard {
                Text("Kopanie VXC", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Na rachunku firmy: ${String.format(Locale.US, "%.4f", coins)} VXC ≈ ${fmtUsd(coins * coinPrice)} USD",
                    color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                Text("Nagroda sieci jest dzielona proporcjonalnie do mocy wszystkich koparek. Tania energia z własnej elektrowni decyduje o opłacalności.",
                    color = Tv.Muted, fontSize = 11.sp)
                if (coins > 0) {
                    Spacer(Modifier.height(6.dp))
                    TvInput("Ilość do sprzedania", qty, { qty = it }, keyboard = KeyboardType.Decimal,
                        placeholder = String.format(Locale.US, "%.4f", coins))
                    Button(onClick = { onSellCoins(qty.ifBlank { String.format(Locale.US, "%.8f", coins) }) },
                        enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Tv.Down)) {
                        Text("Sprzedaj VXC na giełdzie (po cenie rynkowej)", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        item { HorizontalDivider(color = Tv.Line) }
    }
}
