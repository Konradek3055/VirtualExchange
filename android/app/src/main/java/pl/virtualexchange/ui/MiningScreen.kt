@file:OptIn(ExperimentalMaterial3Api::class)

package pl.virtualexchange.ui

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.Api
import java.util.Locale

private val Mono = FontFamily.Monospace

private fun JSONArray?.objs(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private fun n1(v: Double) = fmtNum(v, 1, grouping = false)
private fun n0(v: Double) = fmtNum(v, 0)

/** Kolor według temperatury: chłodno → zielony, ciepło → złoty, gorąco → czerwony. */
private fun tempColor(t: Double): Color = when {
    t < 60 -> Tv.Up
    t < 80 -> Tv.Gold
    else -> Tv.Down
}

/**
 * Liczba z odpowiedzi serwera albo null. W trybie online serwer jest jedynym źródłem prawdy: brakujące pole
 * oznacza „brak danych” (i ostrzeżenie w logu), a nie wartość domyślną czy wyliczenie po stronie telefonu.
 */
private fun JSONObject.serverNum(key: String): Double? {
    val v = if (has(key) && !isNull(key)) optDouble(key, Double.NaN) else Double.NaN
    if (v.isNaN()) {
        if (!Api.offline) android.util.Log.w("VirtualExchange", "Serwer kopalni nie przysłał pola '$key'")
        return null
    }
    return v
}

private const val NO_DATA = "brak danych"

/**
 * Temperatura karty z serwera (model cieplny w kroku symulacji). Tylko gra offline liczy ją w telefonie,
 * online brak pola daje null – ekran pokaże „—”, zamiast mieszać szacunek telefonu z danymi serwera.
 */
private fun deviceTemp(d: JSONObject, farm: Double, watts: Double, condition: Double, running: Boolean): Double? =
    if (d.has("temp") && !d.isNull("temp")) d.optDouble("temp", farm)
    else if (Api.offline) cardTemp(farm, watts, condition, running)
    else d.serverNum("temp")

/** Temperatura rdzenia karty w grze offline: otoczenie farmy + ciepło z poboru mocy, zużyta karta grzeje się mocniej. */

private fun cardTemp(farm: Double, watts: Double, condition: Double, running: Boolean): Double =
    if (!running) farm else (farm + 4 + watts * 0.035 + (100 - condition) * 0.05).coerceAtMost(105.0)

private fun hashText(v: Double, unit: String) = when {
    v >= 1_000_000 -> n1(v / 1_000_000) + " E" + unit.drop(1)
    v >= 10_000 -> n1(v / 1000) + " k" + unit
    else -> n1(v) + " " + unit
}

/**
 * Kopalnia kryptowalut gracza: farma z ramami i kartami (wentylatory kręcą się, kolor = temperatura),
 * sklep ze sprzętem z gospodarki, sieci monet, lokalizacje i dziennik zdarzeń.
 */
@Composable
fun MiningScreen(store: Store, onTrade: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var tab by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Int?>(null) }
    var message by remember { mutableStateOf("") }
    var arcade by remember { mutableStateOf(false) }
    var segment by remember { mutableStateOf("all") }

    suspend fun reload() {
        try {
            view = Api.getObject("mining", auth = true)
            error = ""
        } catch (e: Exception) {
            error = e.message ?: "Nie udało się wczytać kopalni"
        }
    }

    fun act(op: String, body: JSONObject = JSONObject(), ok: String? = null) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                view = Api.post("mining/$op", body)
                message = ok ?: ""
                store.refreshAccount()
            } catch (e: Exception) {
                message = e.message ?: "Operacja nie powiodła się"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            if (!pl.virtualexchange.data.Api.inForeground) { kotlinx.coroutines.delay(1000); continue }  // w tle bez odpytywania
            reload(); delay(if (Api.offline) 2500 else 4000) }
    }

    if (!Api.offline && view == null && error.isNotEmpty()) {
        Column(Modifier.fillMaxSize().background(Tv.Bg).padding(16.dp)) {
            Text("Kopalnia", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            EmptyState("Serwer nie obsługuje jeszcze kopalni", "Zaktualizuj serwer – nowa wersja ma wspólne sieci monet dla wszystkich graczy.")
        }
        return
    }
    val v = view
    if (v == null) {
        Box(Modifier.fillMaxSize().background(Tv.Bg), contentAlignment = Alignment.Center) {
            Text(if (error.isNotEmpty()) error else "Uruchamianie koparek…", color = Tv.Muted)
        }
        return
    }
    val devices = v.optJSONArray("devices").objs()
    val coins = v.optJSONArray("coins").objs()
    val loc = v.optJSONObject("location") ?: JSONObject()
    if (arcade) {
        val gpuList = devices.filter { it.optString("kind") == "gpu" && it.optInt("rig") != 0 && !it.optBoolean("broken") }
        GpuArcade(
            cards = gpuList.map { it.optString("name").removePrefix("Nerovia ") },
            megahash = gpuList.sumOf { it.optDouble("unit_hash") },
            watts = gpuList.sumOf { it.optDouble("unit_watts") },
            onClose = { arcade = false },
        )
        return
    }

    Column(Modifier.fillMaxSize().background(Tv.Bg)) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            item { MiningHeader(v, loc, busy, onResetBreaker = { act("reset_breaker", ok = "Bezpiecznik włączony.") }) }
            item {
                Column {
                    TvTabs(listOf("Farma", "Sklep", "Obliczenia", "Serwerownia AI", "Sieci", "Miejsca", "Dziennik"), tab, { tab = it },
                        Modifier.padding(horizontal = 16.dp), big = true)
                    HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
                    if (message.isNotBlank()) {
                        Text(message, color = Tv.Gold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                }
            }
            when (tab) {
                0 -> farmItems(this, v, devices, coins, onDevice = { detail = it }, onShop = { tab = 1 },
                    onInstall = { gpu, rig -> act("install", JSONObject().put("device", gpu).put("rig", rig), "Sprzęt zamontowany.") },
                    onSecret = { arcade = true })
                1 -> shopItems(this, v, coins, loc, busy, segment, { segment = it }) { model, imported ->
                    act("buy", JSONObject().put("model", model).put("import", imported),
                        if (imported) "Zamówiono import – sprzęt przyjedzie za kilka godzin gry." else "Kupiono sprzęt.")
                }
                2 -> computeItems(this, v, busy, onShop = { tab = 1 }) { op, body, ok -> act(op, body, ok) }
                3 -> item { AiLabPanel(store, onFarm = { tab = 0 }) }
                4 -> networkItems(this, coins, busy, onMode = { coin, mode -> act("pool", JSONObject().put("coin", coin).put("mode", mode)) },
                    onTrade = onTrade)
                5 -> locationItems(this, v, busy,
                    onLocation = { id -> act("location", JSONObject().put("location", id)) },
                    onCooling = { act("cooling", ok = "Chłodzenie rozbudowane.") })
                else -> logItems(this, v)
            }
        }
    }

    val d = detail?.let { id -> devices.firstOrNull { it.optInt("id") == id } }
    if (d != null) {
        DeviceSheet(d, devices, coins, busy, onDismiss = { detail = null }) { op, body ->
            act(op, body.put("device", d.optInt("id")))
            if (op == "sell") detail = null
        }
    }
}

@Composable
private fun MiningHeader(v: JSONObject, loc: JSONObject, busy: Boolean, onResetBreaker: () -> Unit) {
    val tempOrNull = v.serverNum("temperature")
    val temp = tempOrNull ?: 20.0
    val powerKw = loc.optDouble("power_kw")
    val maxKw = loc.optDouble("max_kw", 1.0)
    val revOrNull = v.serverNum("hour_revenue")
    val costOrNull = v.serverNum("hour_cost")
    val rev = revOrNull ?: 0.0
    val cost = costOrNull ?: 0.0
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Kopalnia", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text(loc.optString("name") + " · prąd ${fmtNum(loc.optDouble("power_price"), 2)} USD/kWh",
                    color = Tv.Muted, fontSize = 12.sp)
            }
            Text(v.optString("game_time"), color = Tv.Light, fontSize = 12.sp,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Tv.Chip).padding(horizontal = 8.dp, vertical = 4.dp))
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Gauge("Pobór", "${n1(powerKw)} / ${n1(maxKw)} kW", (powerKw / maxKw).toFloat(),
                if (powerKw > maxKw * 0.9) Tv.Down else Tv.Blue, Modifier.weight(1f))
            Gauge("Temperatura", tempOrNull?.let { "${it.toInt()}°C" } ?: NO_DATA, ((temp - 15) / 85).toFloat(),
                if (tempOrNull == null) Tv.Muted else tempColor(temp), Modifier.weight(1f))
            Gauge("Chłodzenie", "${n1(loc.optDouble("cooling_kw"))} kW", (powerKw / loc.optDouble("cooling_kw", 1.0)).toFloat(),
                if (powerKw > loc.optDouble("cooling_kw", 1.0)) Tv.Down else Tv.Up, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Przychód / h gry", color = Tv.Muted, fontSize = 11.sp)
                Text(revOrNull?.let { "+" + fmtUsd(it) } ?: NO_DATA, color = if (revOrNull == null) Tv.Muted else Tv.Up, fontSize = 15.sp, fontFamily = Mono)
            }
            Column(Modifier.weight(1f)) {
                Text("Prąd i czynsz / h", color = Tv.Muted, fontSize = 11.sp)
                Text(costOrNull?.let { "−" + fmtUsd(it) } ?: NO_DATA, color = if (costOrNull == null) Tv.Muted else Tv.Down, fontSize = 15.sp, fontFamily = Mono)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text("Wynik / h", color = Tv.Muted, fontSize = 11.sp)
                Text(if (revOrNull == null || costOrNull == null) NO_DATA else (if (rev >= cost) "+" else "−") + fmtUsd(kotlin.math.abs(rev - cost)),
                    color = if (revOrNull == null || costOrNull == null) Tv.Muted else if (rev >= cost) Tv.Up else Tv.Down,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
            }
        }
        Text("Łącznie wydobyto ${fmtUsd(v.optDouble("mined_usd_total"))} USD · prąd ${fmtUsd(v.optDouble("power_cost_total"))} USD",
            color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        when {
            v.optBoolean("stale") -> Alert("Serwer kopalni nie liczy teraz kolejnych godzin – wydobycie i rachunki stoją. Zgłoś to administratorowi.", null, busy) {}
            v.optBoolean("tripped") -> Alert("Wybił bezpiecznik – sprzęt pobiera więcej niż przyłącze ${n1(maxKw)} kW.", "Włącz ponownie", busy, onResetBreaker)
            v.optBoolean("no_power") -> Alert("Brak pieniędzy na prąd. Koparki stoją, dopóki nie zasilisz konta (np. sprzedając monety).", null, busy) {}
            tempOrNull != null && temp > 80 -> Alert("Przegrzanie: sprzęt zwalnia do ${(v.optDouble("throttle", 1.0) * 100).toInt()}% i szybciej się zużywa. Rozbuduj chłodzenie albo przełącz ramy na Eco.", null, busy) {}
        }
    }
}

@Composable
private fun Gauge(label: String, value: String, fraction: Float, color: Color, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(8.dp)).background(Tv.Card).padding(10.dp)) {
        Text(label, color = Tv.Muted, fontSize = 11.sp)
        Text(value, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Tv.Chip)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(color))
        }
    }
}

@Composable
private fun Alert(text: String, action: String?, busy: Boolean, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(8.dp)).background(Tv.Down.copy(alpha = 0.12f))
            .border(1.dp, Tv.Down.copy(alpha = 0.4f), RoundedCornerShape(8.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Tv.Light, fontSize = 12.sp, modifier = Modifier.weight(1f))
        if (action != null) {
            Text(action, color = Tv.Gold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(enabled = !busy, onClick = onAction).padding(start = 8.dp))
        }
    }
}

/* ---------------------------------------------------------------- farma */

private fun farmItems(
    scope: androidx.compose.foundation.lazy.LazyListScope, v: JSONObject, devices: List<JSONObject>, coins: List<JSONObject>,
    onDevice: (Int) -> Unit, onShop: () -> Unit, onInstall: (Int, Int) -> Unit, onSecret: () -> Unit = {},
) = with(scope) {
    val units = devices.filter { it.optBoolean("installed") }
    val loc = v.optJSONObject("location") ?: JSONObject()
    val temp = v.optDouble("temperature", 20.0)
    val running = !v.optBoolean("tripped") && !v.optBoolean("no_power") && !v.optBoolean("stale")
    item {
        Text("Miejsca: ${loc.optInt("used_slots")} / ${loc.optInt("slots")} · ${loc.optString("cooling_name")}",
            color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    }
    val gpus = devices.filter { it.optString("kind") == "gpu" && it.optInt("rig") != 0 }
    if (gpus.isNotEmpty() || devices.any { it.optString("kind") == "asic" }) {
        item { GpuPowerCard(devices, temp, running, onSecret) }
    }
    if (units.isEmpty()) {
        item {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Fan(64.dp, spinning = false, color = Tv.Muted)
                Text("Pusta farma", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
                Text("Kup ramę i karty graficzne (VXC, KRN) albo ASIC do Bitcoina. Pamiętaj o prądzie: w pokoju przyłącze ma tylko 1,8 kW.",
                    color = Tv.Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                Button(onClick = onShop, shape = RoundedCornerShape(6.dp), modifier = Modifier.padding(top = 12.dp)) { Text("Do sklepu") }
            }
        }
    }
    items(units, key = { "u" + it.optInt("id") }) { u ->
        when (u.optString("kind")) {
            "rig" -> RigCard(u, devices, temp, running, onDevice, onShop)
            "cpu" -> CpuCard(u, temp, running, onDevice)
            else -> AsicCard(u, temp, running, onDevice)
        }
    }
    // Magazyn: karty poza ramą, ramy/ASIC-i bez gniazda i sprzęt w drodze z importu.
    val spare = devices.filter {
        (it.optString("kind") == "gpu" && it.optInt("rig") == 0) || (it.optString("kind") != "gpu" && !it.optBoolean("installed"))
    }
    val freeSlots = loc.optInt("slots") - loc.optInt("used_slots")
    if (spare.isNotEmpty()) {
        item { TvSection("Magazyn", Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        items(spare, key = { "s" + it.optInt("id") }) { g ->
            val inTransit = g.optString("status").startsWith("W drodze")
            val gpu = g.optString("kind") == "gpu"
            val freeRig = units.firstOrNull { r ->
                r.optString("kind") == "rig" && devices.count { it.optInt("rig") == r.optInt("id") } < r.optInt("slots")
            }
            Row(Modifier.fillMaxWidth().clickable(enabled = !inTransit) { onDevice(g.optInt("id")) }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Fan(28.dp, spinning = false, color = Tv.Muted)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(g.optString("name"), color = Color.White, fontSize = 14.sp)
                    Text(if (inTransit) g.optString("status")
                        else "stan ${g.optDouble("condition").toInt()}% · ${if (g.optBoolean("broken")) "uszkodzony" else "sprawny"}",
                        color = if (inTransit) Tv.Gold else Tv.Muted, fontSize = 11.sp)
                }
                when {
                    inTransit -> {}
                    gpu && freeRig != null -> Text("Zamontuj", color = Tv.Gold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { onInstall(g.optInt("id"), freeRig.optInt("id")) }.padding(6.dp))
                    !gpu && freeSlots > 0 -> Text("Zamontuj", color = Tv.Gold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { onInstall(g.optInt("id"), 0) }.padding(6.dp))
                    else -> Text(if (gpu) "brak miejsca w ramach" else "brak wolnego gniazda", color = Tv.Muted, fontSize = 11.sp)
                }
            }
        }
    }
    item {
        val hist = v.optJSONArray("history").objs()
        if (hist.size >= 2) {
            Column(Modifier.padding(16.dp)) {
                TvSection("Opłacalność (ostatnie godziny gry)")
                ProfitBars(hist, Modifier.fillMaxWidth().height(90.dp).padding(top = 8.dp))
                Row(Modifier.padding(top = 4.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Tv.Up)); Text(" przychód  ", color = Tv.Muted, fontSize = 11.sp)
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Tv.Down)); Text(" prąd i czynsz", color = Tv.Muted, fontSize = 11.sp)
                }
            }
        }
    }
}

/**
 * Obrót wentylatora na sekundę zależnie od temperatury: spokojnie do 50°C, najszybciej od 85°C. Wcześniej stałe
 * 0,4–0,8 s na obrót przy pięciu łopatkach migotało i wyglądało, jakby karty wyły nawet na zimno.
 */
private fun fanTurnsPerSecond(temp: Double, asic: Boolean = false): Float {
    val heat = ((temp - 50.0) / 35.0).coerceIn(0.0, 1.0).toFloat()
    val (slow, fast) = if (asic) 0.55f to 1.1f else 0.35f to 0.85f
    return slow + (fast - slow) * heat
}

/** Wentylator: obraca się, gdy sprzęt pracuje, płynnie szybciej przy wyższej temperaturze. */
@Composable
private fun Fan(size: Dp, spinning: Boolean, color: Color, turnsPerSecond: Float = 0.4f) {
    // Kąt liczony z zegara klatek i czytany tylko przy rysowaniu – bez przebudowy ekranu, a zmiana temperatury
    // zmienia tempo bez skoku (prędkość przechodzi płynnie, kąt się nie resetuje).
    val angle = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val speed by androidx.compose.animation.core.animateFloatAsState(if (spinning) turnsPerSecond else 0f,
        tween(1500), label = "fanSpeed")
    val currentSpeed = androidx.compose.runtime.rememberUpdatedState(speed)
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) androidx.compose.runtime.withFrameNanos { now ->
            if (last != 0L) angle.floatValue = (angle.floatValue + currentSpeed.value * 360f * (now - last) / 1e9f) % 360f
            last = now
        }
    }
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        drawCircle(Color(0xFF0E1216), r, c)
        drawCircle(color.copy(alpha = 0.5f), r, c, style = Stroke(1.5.dp.toPx()))
        rotate(angle.floatValue, c) {
            for (i in 0 until 5) {
                rotate(i * 72f, c) {
                    drawOval(color.copy(alpha = 0.85f), topLeft = Offset(c.x - r * 0.16f, c.y - r * 0.88f), size = Size(r * 0.32f, r * 0.78f))
                }
            }
        }
        drawCircle(Color(0xFF1E2329), r * 0.26f, c)
        drawCircle(color, r * 0.12f, c)
    }
}

@Composable
private fun RigCard(rig: JSONObject, devices: List<JSONObject>, temp: Double, running: Boolean, onDevice: (Int) -> Unit, onShop: () -> Unit) {
    val id = rig.optInt("id")
    val cards = devices.filter { it.optInt("rig") == id }
    val ok = rig.optString("status") == "Pracuje" && running
    val unit = rig.optString("algo").let { if (it == "SHA-256") "TH/s" else "MH/s" }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Card)
        .border(1.dp, if (ok) tempColor(temp).copy(alpha = 0.35f) else Tv.Line, RoundedCornerShape(12.dp))) {
        Row(Modifier.fillMaxWidth().clickable { onDevice(id) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Rama #$id · ${rig.optString("coin")}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(if (running) rig.optString("status") else "Zatrzymana", color = if (ok) Tv.Muted else Tv.Down, fontSize = 11.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(hashText(rig.optDouble("unit_hash"), unit), color = if (ok) Tv.Up else Tv.Muted, fontSize = 14.sp, fontFamily = Mono)
                Text("${rig.optDouble("unit_watts").toInt()} / ${rig.optDouble("psu").toInt()} W · ${modeLabel(rig.optString("mode"))}",
                    color = Tv.Muted, fontSize = 11.sp)
            }
        }
        // Sześć gniazd PCIe: karty z wentylatorami, puste miejsca do uzupełnienia.
        Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in 0 until 2) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (col in 0 until 3) {
                        val card = cards.getOrNull(row * 3 + col)
                        if (card != null) GpuTile(card, temp, ok, Modifier.weight(1f)) { onDevice(card.optInt("id")) }
                        else EmptySlot(Modifier.weight(1f), onShop)
                    }
                }
            }
        }
    }
}

private fun modeLabel(m: String) = when (m) { "eco" -> "Eco"; "oc" -> "OC"; else -> "Standard" }

@Composable
private fun GpuTile(card: JSONObject, temp: Double, running: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val broken = card.optBoolean("broken")
    val spin = running && !broken
    val color = if (broken) Tv.Down else if (spin) tempColor(temp) else Tv.Muted
    val cond = card.optDouble("condition", 100.0)
    Column(
        modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF12161C)).border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Fan(26.dp, spin, color, fanTurnsPerSecond(temp))
            Fan(26.dp, spin, color, fanTurnsPerSecond(temp) * 0.96f)
        }
        Text(card.optString("name").removePrefix("Nerovia "), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, modifier = Modifier.padding(top = 4.dp))
        val watts = card.optDouble("unit_watts")
        val core = deviceTemp(card, temp, watts, cond, spin)
        Text(if (broken) "AWARIA" else n1(card.optDouble("unit_hash")) + " MH/s", color = if (broken) Tv.Down else if (spin) Tv.Up else Tv.Muted,
            fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono, maxLines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${watts.toInt()} W", color = Tv.Gold, fontSize = 9.sp, fontFamily = Mono, maxLines = 1)
            Text(core?.let { "${it.toInt()}°C" } ?: "—°C", color = core?.let(::tempColor) ?: Tv.Muted, fontSize = 9.sp, fontFamily = Mono, maxLines = 1)
        }
        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Tv.Chip)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth((cond / 100).toFloat().coerceIn(0f, 1f))
                .background(if (cond > 60) Tv.Up else if (cond > 30) Tv.Gold else Tv.Down))
        }
    }
}

@Composable
private fun EmptySlot(modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(104.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(Tv.Line, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx()))
        }
        Text("+ karta", color = Tv.Muted, fontSize = 11.sp)
    }
}

@Composable
private fun AsicCard(a: JSONObject, temp: Double, running: Boolean, onDevice: (Int) -> Unit) {
    val broken = a.optBoolean("broken")
    val ok = a.optString("status") == "Pracuje" && running && !broken
    val color = if (broken) Tv.Down else if (ok) tempColor(temp) else Tv.Muted
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Card)
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(12.dp)).clickable { onDevice(a.optInt("id")) }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Obudowa ASIC: dwa wentylatory na przodzie i z tyłu.
        Row(Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF12161C)).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Fan(36.dp, ok, color, fanTurnsPerSecond(temp, asic = true))
            Fan(36.dp, ok, color, fanTurnsPerSecond(temp, asic = true) * 0.95f)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(a.optString("name"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("${a.optString("coin")} · ${modeLabel(a.optString("mode"))} · stan ${a.optDouble("condition").toInt()}%",
                color = Tv.Muted, fontSize = 11.sp)
            Text(if (running) a.optString("status") else "Zatrzymany", color = if (ok) Tv.Muted else Tv.Down, fontSize = 11.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(n1(a.optDouble("unit_hash")) + " TH/s", color = if (ok) Tv.Up else Tv.Muted, fontSize = 14.sp, fontFamily = Mono)
            Text("${a.optDouble("unit_watts").toInt()} W", color = Tv.Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun ProfitBars(hist: List<JSONObject>, modifier: Modifier) {
    Canvas(modifier) {
        val maxV = hist.maxOf { maxOf(it.optDouble("revenue"), it.optDouble("cost")) }.coerceAtLeast(0.01)
        val w = size.width / hist.size
        hist.forEachIndexed { i, h ->
            val rh = (h.optDouble("revenue") / maxV).toFloat() * size.height
            val ch = (h.optDouble("cost") / maxV).toFloat() * size.height
            drawRect(Tv.Up.copy(alpha = 0.8f), Offset(i * w + w * 0.1f, size.height - rh), Size(w * 0.38f, rh))
            drawRect(Tv.Down.copy(alpha = 0.8f), Offset(i * w + w * 0.52f, size.height - ch), Size(w * 0.38f, ch))
        }
    }
}

/* ---------------------------------------------------------------- sklep */

/** Serwer CPU na farmie: rola (obliczenia / hosting), rdzenie, pobór. */
@Composable
private fun CpuCard(c: JSONObject, temp: Double, running: Boolean, onDevice: (Int) -> Unit) {
    val broken = c.optBoolean("broken")
    val ok = running && !broken
    val color = if (broken) Tv.Down else if (ok) tempColor(temp) else Tv.Muted
    val hosting = c.optString("role") == "hosting"
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Card)
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(12.dp)).clickable { onDevice(c.optInt("id")) }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Front serwera: rząd diod i jeden wentylator.
        Row(Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF12161C)).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(3) { i -> Box(Modifier.size(5.dp).clip(CircleShape).background(if (ok && (i == 0 || hosting)) Tv.Up else Tv.Line)) }
            }
            Spacer(Modifier.width(6.dp))
            Fan(30.dp, ok, color, fanTurnsPerSecond(temp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(c.optString("name"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("${if (hosting) "Hosting" else "Obliczenia"} · ${modeLabel(c.optString("mode"))} · stan ${c.optDouble("condition").toInt()}%",
                color = Tv.Muted, fontSize = 11.sp)
            Text(if (broken) "Uszkodzony" else if (running) "Pracuje" else "Zatrzymany", color = if (ok) Tv.Muted else Tv.Down, fontSize = 11.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text("${c.optInt("cores")} rdz.", color = if (ok) Tv.Up else Tv.Muted, fontSize = 14.sp, fontFamily = Mono)
            Text("${c.optDouble("unit_watts").toInt()} W", color = Tv.Muted, fontSize = 11.sp)
        }
    }
}

/** Łańcuch dostaw sprzętu: kto produkuje, kto ma awarię, ile towaru czeka w hurtowni. */
@Composable
private fun SupplyChainCard(info: JSONObject?) {
    val chain = info?.optJSONArray("chain").objs()
    if (chain.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    val broken = chain.filter { it.optString("status") != "działa" }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Tv.Card)
        .clickable { open = !open }.padding(12.dp).animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Łańcuch dostaw", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(if (broken.isEmpty()) "wszystko działa" else "problemy: ${broken.size}", color = if (broken.isEmpty()) Tv.Up else Tv.Down, fontSize = 12.sp)
            Text(if (open) "  ▲" else "  ▼", color = Tv.Muted, fontSize = 12.sp)
        }
        Text("Lithova → Formosa → Nerovia (karty) · Coretex (procesory) · Memora (RAM); Sileca – chipy ASIC.",
            color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        if (open) {
            chain.forEach { c ->
                val ok = c.optString("status") == "działa"
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) Tv.Up else Tv.Down))
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(c.optString("name"), color = Tv.Light, fontSize = 13.sp)
                        Text(c.optString("description"), color = Tv.Muted, fontSize = 10.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(if (ok) "${n1(c.optDouble("per_hour"))}/h" else if (c.optInt("outage_hours") > 0) "awaria ${c.optInt("outage_hours")} h" else c.optString("status"),
                            color = if (ok) Tv.Light else Tv.Down, fontSize = 12.sp, fontFamily = Mono)
                        if (!c.isNull("pool") && c.has("pool")) Text("zapas ${n0(c.optDouble("pool"))}", color = Tv.Muted, fontSize = 10.sp)
                    }
                }
            }
            info?.optDouble("litho_hours", -1.0)?.takeIf { it >= 0 }?.let {
                Text("Formosie wystarczy maszyn Lithovy na ok. ${n0(it)} h gry bez nowych dostaw.", color = Tv.Muted, fontSize = 11.sp,
                    modifier = Modifier.padding(top = 8.dp))
            }
            info?.optJSONArray("chain_news").objs().forEach { n ->
                Text("${n.optString("t")} · ${n.optString("text")}", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

private fun shopItems(
    scope: androidx.compose.foundation.lazy.LazyListScope, v: JSONObject, coins: List<JSONObject>, loc: JSONObject,
    busy: Boolean, segment: String, onSegment: (String) -> Unit, onBuy: (String, Boolean) -> Unit,
) = with(scope) {
    val shop = v.optJSONArray("shop").objs()
    val power = loc.optDouble("power_price", 0.2)
    // Najlepszy dzienny przychód na jednostkę mocy dla algorytmu (po bieżącej cenie i trudności sieci).
    val bestPerAlgo = coins.groupBy { it.optString("algo") }.mapValues { (_, list) -> list.maxOf { it.optDouble("usd_per_unit_day") } }
    val bestCoin = coins.groupBy { it.optString("algo") }.mapValues { (_, list) -> list.maxBy { it.optDouble("usd_per_unit_day") }.optString("symbol") }
    val nextDelivery = v.optJSONObject("shop_info")?.takeIf { it.has("next_delivery_hours") }?.optDouble("next_delivery_hours")
    val hasPro = shop.any { it.optString("segment") == "pro" }
    item {
        var more by remember { mutableStateOf(false) }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(nextDelivery?.let { "Następna dostawa do hurtowni za ${n1(it)} h gry" } ?: "Karty: Nerovia · ASIC-e: Sileca",
                    color = Tv.Light, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(if (more) "Mniej ▲" else "Jak to działa? ▼", color = Tv.Gold, fontSize = 12.sp,
                    modifier = Modifier.clickable { more = !more }.padding(4.dp))
            }
            if (more) Text("Karty sprzedaje Nerovia, ASIC-e – Sileca. Magazyn hurtowni jest wspólny dla wszystkich graczy: gdy towaru brakuje, " +
                "ceny rosną, a zostaje import o 35% drożej z kilkugodzinnym czasem dostawy. Ceny idą też w górę, gdy kryptowaluty drożeją. " +
                "Opisy opłacalności liczą się z bieżącej trudności sieci, kursu monety i Twojej ceny prądu.",
                color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
    item { SupplyChainCard(v.optJSONObject("shop_info")) }
    if (hasPro) item {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip).padding(2.dp)) {
            listOf("all" to "Wszystko", "consumer" to "Konsumenckie", "pro" to "Profesjonalne").forEach { (id, label) ->
                Pill(label, segment == id) { onSegment(id) }
            }
        }
        Text(when (segment) {
            "consumer" -> "Karty do gier: tańsze, dobre do kopania i małych modeli AI, mało pamięci, w ramie na riserach."
            "pro" -> "Akceleratory do centrów danych: dużo pamięci i mocy do AI, drogie, słabo opłacalne w kopaniu, ograniczone dostawy."
            else -> "Karty do kopania i małych modeli są konsumenckie; duże modele AI wymagają pamięci kart profesjonalnych."
        }, color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
    }
    listOf("gpu" to "Karty graficzne", "asic" to "Koparki ASIC", "cpu" to "Serwery CPU (obliczenia i hosting)", "rig" to "Ramy i zasilacze").forEach { (kind, title) ->
        val list = shop.filter { it.optString("kind") == kind && (segment == "all" || kind == "asic" || kind == "cpu" || it.optString("segment", "consumer") == segment) }
        if (list.isEmpty()) return@forEach
        item { TvSection(title, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        items(list, key = { "shop-" + it.optString("id") }) { item ->
            val hash = item.optJSONObject("hash") ?: JSONObject()
            val algos = hash.keys().asSequence().toList()
            val best = algos.maxByOrNull { (hash.optDouble(it) * (bestPerAlgo[it] ?: 0.0)) }
            val revenue = best?.let { hash.optDouble(it) * (bestPerAlgo[it] ?: 0.0) } ?: 0.0
            val powerDay = item.optDouble("watts") / 1000.0 * 24 * power
            val profit = revenue - powerDay
            val inStock = item.optBoolean("in_stock")
            val price = if (inStock) item.optDouble("price") else item.optDouble("import_price")
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (kind != "rig") Fan(34.dp, spinning = false, color = Tv.Light)
                    Column(Modifier.weight(1f).padding(start = if (kind != "rig") 10.dp else 0.dp)) {
                        Text(item.optString("name"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        if (kind == "rig") Text(item.optString("note"), color = Tv.Muted, fontSize = 11.sp)
                        if (item.optString("segment") == "pro") Text(if (item.optBoolean("server_only")) "Profesjonalna · SXM – tylko w serwerze HGX (Serwerownia AI)"
                            else "Profesjonalna", color = Tv.Gold, fontSize = 11.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(fmtUsd(price) + " USD", color = Color.White, fontSize = 14.sp, fontFamily = Mono)
                        val stockLabel = if (item.has("stock")) {
                            if (inStock) "magazyn ${item.optInt("stock")}/${item.optInt("stock_max")}" else "brak – import +35%"
                        } else if (inStock) "na stanie" else "import +35%"
                        if (kind != "rig" || item.has("stock")) Text(stockLabel, color = if (inStock) Tv.Up else Tv.Gold, fontSize = 11.sp)
                        val list = item.optDouble("list_price", Double.NaN)
                        if (!list.isNaN() && kotlin.math.abs(item.optDouble("price") - list) >= 0.01)
                            Text("katalog ${fmtUsd(list)}", color = Tv.Muted, fontSize = 10.sp)
                    }
                }
                if (item.optBoolean("short")) Text("Producent nie dowiózł towaru w ostatniej dostawie", color = Tv.Gold, fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp))
                if (kind == "cpu") {
                    Text("${item.optInt("cores")} rdzeni · ${item.optDouble("watts").toInt()} W", color = Tv.Light, fontSize = 12.sp,
                        fontFamily = Mono, modifier = Modifier.padding(top = 6.dp))
                    Text(item.optString("note"), color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                    Text("Zlecenia płacą ok. 0,05–0,09 USD za rdzeniogodzinę; hosting to stały abonament za każde 4 rdzenie.",
                        color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                } else if (kind == "rig") {
                    Text("${item.optInt("slots")} gniazd · zasilacz ${item.optDouble("psu").toInt()} W" +
                        if (item.optString("fabric") == "nvlink") " · NVLink" else " · risery PCIe x1", color = Tv.Light, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp))
                } else {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        algos.forEach { a ->
                            Column {
                                Text(a, color = Tv.Muted, fontSize = 10.sp)
                                Text(n1(hash.optDouble(a)) + if (a == "SHA-256") " TH/s" else " MH/s", color = Tv.Light, fontSize = 12.sp, fontFamily = Mono)
                            }
                        }
                        if (kind == "gpu" && item.optInt("vram") > 0) {
                            Column {
                                Text("Pamięć", color = Tv.Muted, fontSize = 10.sp)
                                Text("${item.optInt("vram")} GB", color = Tv.Light, fontSize = 12.sp, fontFamily = Mono)
                            }
                            Column {
                                Text("AI", color = Tv.Muted, fontSize = 10.sp)
                                Text("${n0(item.optDouble("tflops"))} TFLOPS", color = Tv.Light, fontSize = 12.sp, fontFamily = Mono)
                            }
                        }
                        Column {
                            Text("Pobór", color = Tv.Muted, fontSize = 10.sp)
                            Text("${item.optDouble("watts").toInt()} W", color = Tv.Light, fontSize = 12.sp, fontFamily = Mono)
                        }
                    }
                    // Opis liczy serwer (albo symulacja offline) z bieżącej trudności, kursu i Twojej ceny prądu.
                    val outlook = item.optJSONObject("outlook")
                    val serverNote = item.optString("note")
                    // Szacunek z telefonu tylko offline; online opis liczy wyłącznie serwer.
                    val note = when {
                        serverNote.isNotBlank() -> serverNote
                        Api.offline -> "Na ${best?.let { bestCoin[it] } ?: "—"}: ≈ ${fmtUsd(revenue)} USD/dobę gry, prąd ${fmtUsd(powerDay)}."
                        else -> { android.util.Log.w("VirtualExchange", "Serwer nie przysłał opisu sprzętu ${item.optString("id")}"); "Brak danych o opłacalności. Serwer nie przysłał opisu – odśwież albo zaktualizuj serwer." }
                    }
                    val good = when {
                        outlook != null && outlook.has("profit_day") -> outlook.optDouble("profit_day") > 0
                        Api.offline || serverNote.isNotBlank() -> profit > 0
                        else -> false
                    }
                    // Pierwsze zdanie to werdykt (kolor), reszta to szczegóły (wyciszone) – łatwiej przeskanować listę.
                    val cut = note.indexOf(". ").takeIf { it > 0 }
                    Text(if (cut != null) note.substring(0, cut + 1) else note, color = if (good) Tv.Up else Tv.Down,
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                    if (cut != null) Text(note.substring(cut + 2), color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                }
                Button(onClick = { onBuy(item.optString("id"), !inStock) }, enabled = !busy, shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(38.dp)) {
                    val eta = item.optDouble("import_hours", 0.0)
                    Text(if (inStock || eta <= 0.0) "Kup za ${fmtUsd(price)} USD"
                        else "Zamów import za ${fmtUsd(price)} USD (${eta.toInt()} h)", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/* ---------------------------------------------------------------- obliczenia i hosting */

private fun computeItems(
    scope: androidx.compose.foundation.lazy.LazyListScope, v: JSONObject, busy: Boolean,
    onShop: () -> Unit, act: (String, JSONObject, String?) -> Unit,
) = with(scope) {
    val c = v.optJSONObject("compute") ?: JSONObject()
    val cores = c.optJSONObject("cores") ?: JSONObject()
    val computeCores = cores.optInt("compute"); val hostingCores = cores.optInt("hosting")
    item {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PowerStat("Obliczenia", "$computeCores rdz.", "ukończone ${c.optInt("done")} · nieudane ${c.optInt("failed")}", Tv.Up, Modifier.weight(1f))
            PowerStat("Hosting", "$hostingCores rdz.", "zarobione ${fmtUsd(c.optJSONObject("hosting")?.optDouble("earned") ?: 0.0)} USD", Tv.Gold, Modifier.weight(1f))
        }
    }
    if (computeCores + hostingCores == 0) item {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Brak serwerów CPU", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("Serwer CPU liczy zlecenia firm (render, symulacje, kompilacja) albo wynajmuje moc w hostingu. " +
                "Procesory robi Coretex, pamięć Memora – kupisz go w sklepie.",
                color = Tv.Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
            Button(onClick = onShop, shape = RoundedCornerShape(6.dp), modifier = Modifier.padding(top = 12.dp)) { Text("Do sklepu") }
        }
    }
    val active = c.optJSONArray("active").objs()
    if (active.isNotEmpty()) {
        item { TvSection("W toku (${active.size}/${c.optInt("max_active", 3)})", Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        items(active, key = { "job-a" + it.optLong("id") }) { j ->
            val pct = j.optDouble("pct") / 100.0
            val late = j.optDouble("hours_left") < 3
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(j.optString("title"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("dla ${j.optString("client")} · nagroda ${fmtUsd(j.optDouble("reward"))} USD", color = Tv.Muted, fontSize = 11.sp)
                    }
                    Text("${n0(j.optDouble("pct"))}%", color = Tv.Up, fontSize = 14.sp, fontFamily = Mono)
                }
                LinearProgressIndicator(progress = { pct.toFloat().coerceIn(0f, 1f) }, color = Tv.Up, trackColor = Tv.Chip,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(5.dp).clip(RoundedCornerShape(3.dp)))
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("termin za ${n1(j.optDouble("hours_left"))} h gry", color = if (late) Tv.Down else Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    Text("Zerwij (kara ${fmtUsd(j.optDouble("penalty"))})", color = Tv.Down, fontSize = 12.sp,
                        modifier = Modifier.clickable(enabled = !busy) { act("job_drop", JSONObject().put("id", j.optLong("id")), "Zlecenie zerwane.") }.padding(4.dp))
                }
            }
        }
    }
    val offers = c.optJSONArray("offers").objs()
    item {
        TvSection("Zlecenia firm · nowe za ${n1(c.optDouble("refresh_hours"))} h gry", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
    items(offers, key = { "job-o" + it.optLong("id") }) { o ->
        val need = o.optDouble("need_hours", Double.NaN)
        val fits = !need.isNaN() && need <= o.optDouble("hours")
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(o.optString("title"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("dla ${o.optString("client")} · ${n0(o.optDouble("core_hours"))} rdzeniogodzin · termin ${o.optInt("hours")} h",
                        color = Tv.Muted, fontSize = 11.sp)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtUsd(o.optDouble("reward"))} USD", color = Tv.Up, fontSize = 14.sp, fontFamily = Mono)
                    Text("kara ${fmtUsd(o.optDouble("penalty"))}", color = Tv.Muted, fontSize = 10.sp)
                }
            }
            Text(when {
                need.isNaN() -> "Ustaw serwer CPU na obliczenia, żeby przyjmować zlecenia."
                fits -> "Twoje serwery skończą w ok. ${n1(need)} h gry – zdążysz."
                else -> "Na samych obliczeniach potrzebujesz ok. ${n1(need)} h gry – nie zdążysz bez większej mocy."
            }, color = if (fits) Tv.Up else Tv.Gold, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
            Button(onClick = { act("job_accept", JSONObject().put("id", o.optLong("id")), "Zlecenie przyjęte.") },
                enabled = !busy && !need.isNaN() && active.size < c.optInt("max_active", 3), shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(38.dp)) { Text("Przyjmij", fontWeight = FontWeight.SemiBold) }
        }
    }
    val h = c.optJSONObject("hosting") ?: JSONObject()
    item {
        var price by remember(h.optDouble("plan_price")) { mutableStateOf(fmtNum(h.optDouble("plan_price"), 2, grouping = false)) }
        Column(Modifier.fillMaxWidth().padding(16.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp)) {
            Text("Hosting", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text("Firmy wynajmują abonamenty po ${h.optInt("plan_cores", 4)} rdzenie. Przy uczciwej cenie i bez awarii przychodzą nowi klienci; " +
                "po awarii (bezpiecznik, brak prądu, przegrzanie) szybko odchodzą.", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
            TvKv("Abonamenty", "${n1(h.optDouble("occupied"))} / ${h.optInt("plans")} zajęte", modifier = Modifier.padding(top = 8.dp))
            TvKv("Opinia klientów", "${n0(h.optDouble("reputation"))}/100" + if (h.optBoolean("up")) "" else " · przerwa w działaniu")
            TvKv("Ostatnia godzina", "${fmtUsd(h.optDouble("last_hour"))} USD")
            TvKv("Cena rynkowa", "${fmtUsd(h.optDouble("market_price"))} USD / abonament / h")
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvInput("Twoja cena (USD/h)", price, { price = it }, modifier = Modifier.weight(1f))
                Button(onClick = { price.replace(',', '.').toDoubleOrNull()?.let { act("hosting_price", JSONObject().put("price", it), "Cena hostingu zmieniona.") } },
                    enabled = !busy, shape = RoundedCornerShape(6.dp)) { Text("Ustaw") }
            }
        }
    }
}

/* ---------------------------------------------------------------- sieci */

private fun networkItems(
    scope: androidx.compose.foundation.lazy.LazyListScope, coins: List<JSONObject>, busy: Boolean,
    onMode: (String, String) -> Unit, onTrade: (String) -> Unit,
) = with(scope) {
    item {
        Text("Bloki znajduje cała sieć. Twoja część nagród zależy od udziału w mocy. Gdy kopanie się opłaca, inni dokładają koparek " +
            "i trudność rośnie; co kilkaset tysięcy bloków nagroda spada o połowę (halving).",
            color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(16.dp))
    }
    items(coins, key = { "net-" + it.optString("symbol") }) { c ->
        val total = c.optDouble("network_hash").coerceAtLeast(1e-9)
        val mine = c.optDouble("player_hash")
        val companies = c.optDouble("company_hash")
        val others = c.optDouble("others_hash", 0.0)
        val unit = c.optString("unit")
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvBadge(c.optString("symbol"), 32.dp)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text("${c.optString("name")} (${c.optString("symbol")})", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("${c.optString("algo")} · blok co ${n1(c.optDouble("block_minutes"))} min gry", color = Tv.Muted, fontSize = 11.sp)
                }
                Text(fmtPx(c.optDouble("price")), color = Color.White, fontSize = 14.sp, fontFamily = Mono)
            }
            // Udział w mocy sieci: Ty / inni gracze / firmy / reszta świata.
            Row(Modifier.fillMaxWidth().padding(top = 10.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Tv.Chip)) {
                val fm = (mine / total).toFloat(); val fo = (others / total).toFloat(); val fc = (companies / total).toFloat()
                if (fm > 0.001f) Box(Modifier.fillMaxHeight().weight(fm).background(Tv.Gold))
                if (fo > 0.001f) Box(Modifier.fillMaxHeight().weight(fo).background(Tv.Up))
                if (fc > 0.001f) Box(Modifier.fillMaxHeight().weight(fc).background(Tv.Blue))
                Box(Modifier.fillMaxHeight().weight((1f - fm - fo - fc).coerceAtLeast(0.001f)).background(Color(0xFF3A4049)))
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Ty ${fmtNum(mine / total * 100, 2, false)}%", color = Tv.Gold, fontSize = 11.sp)
                if (others > 0) Text("Gracze ${fmtNum(others / total * 100, 1, false)}%", color = Tv.Up, fontSize = 11.sp)
                if (companies > 0) Text("Firmy ${fmtNum(companies / total * 100, 1, false)}%", color = Tv.Blue, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                Text("Sieć ${hashText(total, unit)}", color = Tv.Muted, fontSize = 11.sp)
            }
            TvKv("Nagroda za blok", fmtNum(c.optDouble("reward"), 6, false) + " " + c.optString("symbol"), modifier = Modifier.padding(top = 6.dp))
            TvKv("Wysokość / do halvingu", "${n0(c.optDouble("height"))} / ${n0(c.optDouble("next_halving"))} bloków")
            TvKv("Przychód na 1 $unit / dobę", fmtUsd(c.optDouble("usd_per_unit_day")).let { "$it USD" })
            TvKv("Wydobyte przez Ciebie", fmtNum(c.optDouble("mined_total"), 6, false) + " " + c.optString("symbol"))
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(6.dp)).background(Tv.Chip).padding(2.dp)) {
                    Pill("Pula (−2%)", c.optString("mode") == "pool") { if (!busy) onMode(c.optString("symbol"), "pool") }
                    Pill("Solo", c.optString("mode") == "solo") { if (!busy) onMode(c.optString("symbol"), "solo") }
                }
                Spacer(Modifier.weight(1f))
                Text("Handluj ${c.optString("symbol")} ›", color = Tv.Gold, fontSize = 13.sp,
                    modifier = Modifier.clickable { onTrade(c.optString("symbol")) }.padding(4.dp))
            }
            Text(if (c.optString("mode") == "solo") "Solo: cała nagroda, ale tylko gdy sam znajdziesz blok – loteria przy małej mocy."
                else "Pula: stała wypłata proporcjonalna do mocy, prowizja 2%.", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            val blocks = c.optJSONArray("blocks").objs().take(5)
            if (blocks.isNotEmpty()) {
                Text("Ostatnie bloki", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                blocks.forEach { b ->
                    Row(Modifier.fillMaxWidth().padding(top = 3.dp)) {
                        Text("#${b.optLong("height")}", color = Tv.Light, fontSize = 11.sp, fontFamily = Mono, modifier = Modifier.width(76.dp))
                        Text(b.optString("who"), color = if (b.optString("who").startsWith("Ty") || b.optString("who").startsWith("Twoja")) Tv.Gold else Tv.Muted,
                            fontSize = 11.sp, modifier = Modifier.weight(1f))
                        Text(b.optString("t"), color = Tv.Muted, fontSize = 11.sp)
                    }
                }
            }
        }
    }
    item {
        Text("Ethereum działa w modelu proof-of-stake – nie da się go kopać.", color = Tv.Muted, fontSize = 11.sp,
            modifier = Modifier.padding(16.dp))
    }
}

/* ---------------------------------------------------------------- lokalizacje */

private fun locationItems(
    scope: androidx.compose.foundation.lazy.LazyListScope, v: JSONObject, busy: Boolean,
    onLocation: (String) -> Unit, onCooling: () -> Unit,
) = with(scope) {
    val names = v.optJSONArray("cooling_names")
    items(v.optJSONArray("locations").objs(), key = { "loc-" + it.optString("id") }) { l ->
        val current = l.optBoolean("current")
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Card)
            .border(1.dp, if (current) Tv.Gold else Color.Transparent, RoundedCornerShape(10.dp)).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(l.optString("name"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (current) Text("tutaj jesteś", color = Tv.Gold, fontSize = 11.sp)
            }
            Text(l.optString("description"), color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                listOf(
                    "Miejsca" to l.optInt("slots").toString(),
                    "Przyłącze" to "${n1(l.optDouble("max_kw"))} kW",
                    "Chłodzenie" to "${n1(l.optDouble("cooling_kw"))} kW",
                    "Prąd" to fmtNum(l.optDouble("power_price"), 2, false) + " USD",
                ).forEach { (k, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(k, color = Tv.Muted, fontSize = 10.sp)
                        Text(value, color = Tv.Light, fontSize = 12.sp)
                    }
                }
            }
            if (l.optDouble("rent_day") > 0) Text("Czynsz ${fmtUsd(l.optDouble("rent_day"))} USD / dobę gry", color = Tv.Muted, fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp))
            if (current) {
                val level = l.optInt("cooling_level")
                Text("Chłodzenie: ${names?.optString(level) ?: level}", color = Tv.Light, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                if (level < 3) {
                    Button(onClick = onCooling, enabled = !busy, shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        Text("${names?.optString(level + 1)} · ${fmtUsd(l.optDouble("cooling_next_cost"))} USD")
                    }
                }
            } else {
                Button(onClick = { onLocation(l.optString("id")) }, enabled = !busy, shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = if (l.optBoolean("owned")) ButtonDefaults.buttonColors(containerColor = Tv.Chip, contentColor = Color.White)
                    else ButtonDefaults.buttonColors()) {
                    Text(if (l.optBoolean("owned")) "Przenieś farmę tutaj" else "Kup za ${fmtUsd(l.optDouble("price"))} USD i przenieś")
                }
            }
        }
    }
}

/* ---------------------------------------------------------------- dziennik */

private fun logItems(scope: androidx.compose.foundation.lazy.LazyListScope, v: JSONObject) = with(scope) {
    val events = v.optJSONArray("events").objs()
    if (events.isEmpty()) item { EmptyState("Pusty dziennik", "Tu pojawią się zakupy, awarie, halvingi i przegrzania.") }
    items(events.size) { i ->
        val e = events[i]
        val color = when (e.optString("tone")) { "bad" -> Tv.Down; "warn" -> Tv.Gold; else -> Tv.Muted }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Box(Modifier.padding(top = 5.dp).size(7.dp).clip(CircleShape).background(color))
            Text(e.optString("text"), color = Tv.Light, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

/* ---------------------------------------------------------------- szczegóły urządzenia */

@Composable
private fun DeviceSheet(
    d: JSONObject, devices: List<JSONObject>, coins: List<JSONObject>, busy: Boolean,
    onDismiss: () -> Unit, onAction: (String, JSONObject) -> Unit,
) {
    val kind = d.optString("kind")
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Tv.Card) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
            Text(d.optString("name"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(d.optString("status"), color = Tv.Muted, fontSize = 12.sp)
            if (kind != "rig") {
                TvKv("Stan techniczny", "${d.optDouble("condition").toInt()}%${if (d.optBoolean("broken")) " · uszkodzony" else ""}", modifier = Modifier.padding(top = 8.dp))
                TvKv("Przepracowane", "${d.optDouble("hours").toInt()} h gry")
            }
            if (kind != "cpu") TvKv("Moc teraz", n1(d.optDouble("unit_hash")) + if (kind == "asic") " TH/s" else " MH/s")
            if (kind == "gpu" && d.optInt("vram") > 0)
                TvKv("Pamięć · AI", "${d.optInt("vram")} GB · ${n0(d.optDouble("tflops"))} TFLOPS" +
                    if (d.optString("segment") == "pro") " · profesjonalna" else " · konsumencka")
            TvKv("Pobór", "${d.optDouble("unit_watts").toInt()} W")
            if (kind == "rig") TvKv("Zasilacz", "${d.optDouble("psu").toInt()} W · karty: ${devices.count { it.optInt("rig") == d.optInt("id") }}/${d.optInt("slots")}")
            if (kind == "cpu") {
                TvKv("Rdzenie", "${d.optInt("cores")}")
                Text("Rola", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                Row(Modifier.padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip).padding(2.dp)) {
                    listOf("compute" to "Obliczenia", "hosting" to "Hosting").forEach { (r, label) ->
                        Pill(label, d.optString("role", "compute") == r) { if (!busy) onAction("cpu_role", JSONObject().put("role", r)) }
                    }
                }
                Text("Obliczenia: zlecenia firm z terminem (zakładka Obliczenia). Hosting: stałe abonamenty, klienci odchodzą po awariach.",
                    color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                Text("Tryb pracy", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                Row(Modifier.padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip).padding(2.dp)) {
                    listOf("eco" to "Eco", "std" to "Standard", "oc" to "OC").forEach { (m, label) ->
                        Pill(label, d.optString("mode") == m) { if (!busy) onAction("mode", JSONObject().put("mode", m)) }
                    }
                }
            }
            if (kind == "rig" || kind == "asic") {
                Text("Kopana moneta", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    coins.filter { (kind == "asic") == (it.optString("algo") == "SHA-256") }.forEach { c ->
                        Pill("${c.optString("symbol")} · ${c.optString("algo")}", d.optString("coin") == c.optString("symbol")) {
                            if (!busy) onAction("coin", JSONObject().put("coin", c.optString("symbol")))
                        }
                    }
                }
                Text("Tryb pracy", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                Row(Modifier.padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip).padding(2.dp)) {
                    listOf("eco" to "Eco −18% mocy, −34% prądu", "std" to "Standard", "oc" to "OC +14% mocy, +32% prądu").forEach { (m, label) ->
                        Pill(label.substringBefore(" "), d.optString("mode") == m) { if (!busy) onAction("mode", JSONObject().put("mode", m)) }
                    }
                }
                Text("Eco: −18% mocy, −34% prądu, wolniejsze zużycie. OC: +14% mocy, +32% prądu, więcej ciepła i zużycia.",
                    color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kind != "rig") {
                    Button(onClick = { onAction("repair", JSONObject()) }, enabled = !busy, shape = RoundedCornerShape(6.dp), modifier = Modifier.weight(1f)) {
                        Text((if (d.optBoolean("broken")) "Napraw " else "Serwis ") + fmtUsd(d.optDouble("repair_cost")), fontSize = 13.sp)
                    }
                }
                if (kind == "gpu" && d.optInt("rig") != 0) {
                    OutlinedButton(onClick = { onAction("uninstall", JSONObject()) }, enabled = !busy, shape = RoundedCornerShape(6.dp), modifier = Modifier.weight(1f)) {
                        Text("Wymontuj", fontSize = 13.sp)
                    }
                }
                OutlinedButton(onClick = { onAction("sell", JSONObject()) }, enabled = !busy, shape = RoundedCornerShape(6.dp), modifier = Modifier.weight(1f)) {
                    Text("Sprzedaj ${fmtUsd(d.optDouble("resale"))}", fontSize = 13.sp, color = Tv.Down)
                }
            }
            if (kind != "rig") Text("Serwis (czyszczenie, pasta, wentylatory) podnosi stan o 15 pkt. Poniżej 25% rośnie ryzyko awarii.",
                color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}


/**
 * Moc obliczeniowa farmy: suma MH/s kart, TH/s ASIC-ów, pobór, sprawność i każda karta z osobna.
 */
@Composable
private fun GpuPowerCard(devices: List<JSONObject>, temp: Double, running: Boolean, onSecret: () -> Unit) {
    val gpus = devices.filter { it.optString("kind") == "gpu" && it.optInt("rig") != 0 }
    val asics = devices.filter { it.optString("kind") == "asic" && it.optBoolean("installed") }
    val mh = gpus.sumOf { it.optDouble("unit_hash") }
    val rated = gpus.sumOf { it.optDouble("rated_hash", it.optDouble("unit_hash")) }
    val gpuW = gpus.sumOf { it.optDouble("unit_watts") }
    val th = asics.sumOf { it.optDouble("unit_hash") }
    val asicW = asics.sumOf { it.optDouble("unit_watts") }
    var taps by remember { mutableIntStateOf(0) }
    val best = gpus.maxOfOrNull { it.optDouble("unit_hash") }?.coerceAtLeast(1.0) ?: 1.0
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF15202B), Tv.Card)))
            .border(1.dp, Tv.Line, RoundedCornerShape(12.dp)).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Memory, null, tint = Tv.Gold, modifier = Modifier.size(20.dp)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    taps++
                    if (taps >= 7 && gpus.any { !it.optBoolean("broken") }) { taps = 0; onSecret() }
                })
            Text("  Moc obliczeniowa", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(if (running) "pracuje" else "stoi", color = if (running) Tv.Up else Tv.Down, fontSize = 11.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PowerStat("Aktywna moc", hashText(mh, "MH/s"), if (rated > mh + 0.05) "z ${hashText(rated, "MH/s")}" else "${gpus.size} kart",
                if (mh > 0) Tv.Up else Tv.Down, Modifier.weight(1f))
            PowerStat("Pobór", "${n0(gpuW + asicW)} W", if (gpuW > 0) "${n1(mh / gpuW)} MH/J" else "—", Tv.Gold, Modifier.weight(1f))
            if (asics.isNotEmpty()) PowerStat("ASIC", hashText(th, "TH/s"), "${asics.size} szt.", Tv.Blue, Modifier.weight(1f))
            else PowerStat("Temp. farmy", "${temp.toInt()}°C", "otoczenie", tempColor(temp), Modifier.weight(1f))
        }
        // Lista kart jest zwinięta – te same karty widać niżej w ramach; tu tylko na żądanie, do porównania.
        var expanded by remember { mutableStateOf(false) }
        if (gpus.isNotEmpty()) Text(if (expanded) "Ukryj porównanie kart ▲" else "Porównaj karty (${gpus.size}) ▼",
            color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp).clickable { expanded = !expanded })
        if (expanded) gpus.sortedByDescending { it.optDouble("unit_hash") }.forEach { g ->
            val h = g.optDouble("unit_hash")
            val w = g.optDouble("unit_watts")
            val core = deviceTemp(g, temp, w, g.optDouble("condition", 100.0), running && !g.optBoolean("broken"))
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(g.optString("name").removePrefix("Nerovia "), color = Tv.Light, fontSize = 11.sp, maxLines = 1,
                    modifier = Modifier.width(78.dp))
                Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Tv.Chip)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((h / best).toFloat().coerceIn(0f, 1f))
                        .background(Brush.horizontalGradient(listOf(Tv.Up.copy(alpha = 0.6f), Tv.Up))))
                }
                Text(" ${n1(h)} MH/s", color = Color.White, fontSize = 10.sp, fontFamily = Mono, modifier = Modifier.width(76.dp), textAlign = TextAlign.End)
                Text("${w.toInt()} W", color = Tv.Gold, fontSize = 10.sp, fontFamily = Mono, modifier = Modifier.width(44.dp), textAlign = TextAlign.End)
                Text(core?.let { "${it.toInt()}°" } ?: "—", color = core?.let(::tempColor) ?: Tv.Muted, fontSize = 10.sp, fontFamily = Mono,
                    modifier = Modifier.width(32.dp), textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun PowerStat(label: String, value: String, sub: String, color: Color, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(8.dp)).background(Tv.Bg.copy(alpha = 0.6f)).padding(8.dp)) {
        Text(label, color = Tv.Muted, fontSize = 10.sp, maxLines = 1)
        Text(value, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono, maxLines = 1)
        Text(sub, color = Tv.Muted, fontSize = 10.sp, maxLines = 1)
    }
}
