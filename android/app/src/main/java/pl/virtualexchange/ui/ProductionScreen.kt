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
import androidx.compose.foundation.gestures.detectDragGestures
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

private val NODE_W = 150.dp
private val NODE_H = 84.dp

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
fun ProductionScreen(store: Store, key: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var view by remember(key) { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var tab by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Int?>(null) }
    var connectFrom by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }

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
                if (success != null) store.message = success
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
            Text("←", color = Color.White, fontSize = 22.sp, modifier = Modifier.clickable(onClick = onBack).padding(end = 12.dp))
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
        if (!Api.offline) {
            TvCard(Modifier.padding(12.dp)) {
                Text("Produkcja działa na razie w trybie OFFLINE.", color = Color.White, fontWeight = FontWeight.Bold)
                Text("Serwer online dostanie tę samą ekonomię w kolejnym etapie.", color = Tv.Muted, fontSize = 12.sp)
            }
            return@Column
        }
        val v = view
        if (v == null) {
            Text(if (error.isNotEmpty()) error else "Wczytywanie…", color = Tv.Muted, modifier = Modifier.padding(16.dp))
            return@Column
        }
        val data = remember(v.toString()) { GraphData(v) }
        SummaryStrip(v)
        TvTabs(listOf("Sieć", "Buduj", "Rynek", "Umowy", "Raport"), tab, { tab = it },
            Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
        when (tab) {
            0 -> Column(Modifier.fillMaxSize()) {
                if (connectFrom != null) {
                    Text("Wybierz zakład docelowy dla połączenia (dotknij go). Dotknij portu ponownie, aby anulować.",
                        color = Tv.Gold, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 12.dp))
                }
                GraphCanvas(
                    data = data,
                    selected = selected,
                    connectFrom = connectFrom,
                    modifier = Modifier.fillMaxWidth().weight(1f),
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
                val sel = selected?.let { id -> data.nodes.firstOrNull { it.optInt("id") == id } }
                if (sel != null) {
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
                } else if (data.nodes.isEmpty()) {
                    TvCard(Modifier.padding(12.dp)) {
                        Text("Pusta działka", color = Color.White, fontWeight = FontWeight.Bold)
                        Text("Przejdź do zakładki Buduj. Zacznij od prostego łańcucha, np. Gospodarstwo → Zakład spożywczy → Sieć sklepów, i zatrudnij ludzi.",
                            color = Tv.Muted, fontSize = 12.sp)
                    }
                }
            }
            1 -> BuildList(data, v, busy) { type ->
                val n = data.nodes.size
                act("build", JSONObject().put("type", type).put("x", 24.0 + (n % 3) * 175.0).put("y", 24.0 + (n / 3) * 110.0),
                    "Zbudowano zakład. Połącz go w zakładce Sieć.")
                tab = 0
            }
            2 -> MarketList(data, v)
            3 -> ContractsPanel(store, key) { data.goodName(it) }
            else -> ReportPanel(data, v, busy) { qty ->
                act("sell-coins", JSONObject().put("quantity", qty), "Złożono zlecenie sprzedaży VXC.")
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
        StatChip("PRZYCHÓD/h", fmtUsd(revenue), Tv.Up, Modifier.weight(1f))
        StatChip("KOSZT/h", fmtUsd(expense), Tv.Down, Modifier.weight(1f))
        StatChip("WYNIK/h", fmtUsd(revenue - expense), if (revenue >= expense) Tv.Up else Tv.Down, Modifier.weight(1f))
    }
}

@Composable
private fun StatChip(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(8.dp)).background(Tv.Card).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Text(label, color = Tv.Muted, fontSize = 11.sp)
        Text(value, color = color, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

@Composable
private fun GraphCanvas(
    data: GraphData,
    selected: Int?,
    connectFrom: Int?,
    modifier: Modifier,
    onSelect: (Int) -> Unit,
    onPort: (Int) -> Unit,
    onMoved: (Int, Double, Double) -> Unit,
) {
    val density = LocalDensity.current
    var pan by remember { mutableStateOf(Offset.Zero) }
    val dragPos = remember { mutableStateMapOf<Int, Offset>() }   // pozycje w dp podczas przeciągania
    val flow by rememberInfiniteTransition(label = "flow").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "flowPhase")
    fun posDp(node: JSONObject): Offset =
        dragPos[node.optInt("id")] ?: Offset(node.optDouble("x", 0.0).toFloat(), node.optDouble("y", 0.0).toFloat())

    Box(
        modifier
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0E1216))
            .border(1.dp, Tv.Line, RoundedCornerShape(12.dp))
            .pointerInput(Unit) { detectDragGestures { change, drag -> change.consume(); pan += drag } }
    ) {
        val nodeWpx = with(density) { NODE_W.toPx() }
        val nodeHpx = with(density) { NODE_H.toPx() }
        Canvas(Modifier.fillMaxSize()) {
            // siatka punktów
            val step = 28.dp.toPx()
            val ox = ((pan.x % step) + step) % step
            val oy = ((pan.y % step) + step) % step
            var x = ox
            while (x < size.width) {
                var y = oy
                while (y < size.height) {
                    drawCircle(Color(0xFF1E2329), 1.6f, Offset(x, y)); y += step
                }
                x += step
            }
            val byId = data.nodes.associateBy { it.optInt("id") }
            data.links.forEach { link ->
                val a = byId[link.optInt("from")] ?: return@forEach
                val b = byId[link.optInt("to")] ?: return@forEach
                val pa = posDp(a); val pb = posDp(b)
                val start = Offset(pa.x * density.density + pan.x + nodeWpx, pa.y * density.density + pan.y + nodeHpx / 2)
                val end = Offset(pb.x * density.density + pan.x, pb.y * density.density + pan.y + nodeHpx / 2)
                val color = goodColor(link.optString("good"))
                val dx = ((end.x - start.x) / 2f).coerceAtLeast(60f)
                val path = Path().apply {
                    moveTo(start.x, start.y)
                    cubicTo(start.x + dx, start.y, end.x - dx, end.y, end.x, end.y)
                }
                drawPath(path, color.copy(alpha = 0.35f), style = Stroke(width = 6f))
                drawPath(path, color, style = Stroke(width = 2.5f))
                // płynące paczki towaru
                for (k in 0 until 3) {
                    val t = (flow + k / 3f) % 1f
                    val u = 1 - t
                    val px = u * u * u * start.x + 3 * u * u * t * (start.x + dx) + 3 * u * t * t * (end.x - dx) + t * t * t * end.x
                    val py = u * u * u * start.y + 3 * u * u * t * start.y + 3 * u * t * t * end.y + t * t * t * end.y
                    drawCircle(color, 4.5f, Offset(px, py))
                }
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
            val borderColor = when {
                connectFrom == id -> Tv.Gold
                selected == id -> Tv.Blue
                ok -> Tv.Up.copy(alpha = 0.6f)
                else -> Tv.Down.copy(alpha = 0.6f)
            }
            Box(
                Modifier
                    .offset { IntOffset((p.x * density.density + pan.x).roundToInt(), (p.y * density.density + pan.y).roundToInt()) }
                    .size(NODE_W, NODE_H)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Tv.Card)
                    .border(1.5.dp, borderColor, RoundedCornerShape(10.dp))
                    .pointerInput(id) {
                        detectDragGestures(
                            onDragEnd = {
                                dragPos[id]?.let { end -> onMoved(id, end.x.toDouble(), end.y.toDouble()) }
                            },
                        ) { change, drag ->
                            change.consume()
                            val cur = dragPos[id] ?: Offset(node.optDouble("x", 0.0).toFloat(), node.optDouble("y", 0.0).toFloat())
                            dragPos[id] = Offset((cur.x + drag.x / density.density).coerceAtLeast(0f),
                                (cur.y + drag.y / density.density).coerceAtLeast(0f))
                        }
                    }
                    .clickable { onSelect(id) }
                    .padding(8.dp)
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(f.optString("icon", "■"), fontSize = 16.sp)
                        Spacer(Modifier.width(6.dp))
                        Text(f.optString("name", node.optString("type")), color = Color.White, fontSize = 11.sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        Text("L" + node.optInt("level", 1), color = Tv.Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(status, color = if (ok) Tv.Muted else Tv.Down, fontSize = 9.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                    Spacer(Modifier.weight(1f))
                    LinearProgressIndicator(
                        progress = { eff.toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                        color = if (ok) Tv.Up else Tv.Down, trackColor = Tv.Line,
                    )
                }
            }
            // port wyjściowy (prawa krawędź)
            val hasOutputs = f.optJSONObject("outputs")?.length() ?: 0
            if (hasOutputs > 0 || f.optDouble("makes_energy", 0.0) > 0) {
                Box(
                    Modifier
                        .offset {
                            IntOffset((p.x * density.density + pan.x + with(density) { (NODE_W - 9.dp).toPx() }).roundToInt(),
                                (p.y * density.density + pan.y + with(density) { (NODE_H / 2 - 9.dp).toPx() }).roundToInt())
                        }
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(if (connectFrom == id) Tv.Gold else Tv.Blue)
                        .border(2.dp, Tv.Bg, CircleShape)
                        .clickable { onPort(id) }
                )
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
            Text(f.optString("icon", "■"), fontSize = 22.sp)
            Spacer(Modifier.width(8.dp))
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
private fun BuildList(data: GraphData, v: JSONObject, busy: Boolean, onBuild: (String) -> Unit) {
    val cash = v.optString("cash", "0").toDoubleOrNull() ?: 0.0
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
                    Text(tiers.getOrElse(tier) { "INNE" }, color = Tv.Blue, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                }
            }
            item(key = f.optString("id")) {
                val cost = f.optString("build_cost").toDoubleOrNull() ?: 0.0
                TvCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(f.optString("icon"), fontSize = 22.sp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.optString("name"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(recipe(data, f), color = Tv.Light, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            Text("${f.optInt("workers")} pracowników • ${f.optString("description")}", color = Tv.Muted, fontSize = 10.sp)
                        }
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
