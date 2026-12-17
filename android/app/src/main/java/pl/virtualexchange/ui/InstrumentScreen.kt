@file:OptIn(ExperimentalMaterial3Api::class)

package pl.virtualexchange.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.fmt

private val Mono = FontFamily.Monospace

private fun JSONArray?.list(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/**
 * Ekran instrumentu w stylu TradingView / Binance: cena i statystyki 24h, interwały, pełny wykres,
 * a pod nim księga, transakcje i informacje (dla spółek: fundamenty i łańcuch dostaw).
 */
@Composable
fun InstrumentScreen(store: Store, onBack: () -> Unit, onTrade: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var showInterval by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var showIndicators by remember { mutableStateOf(false) }
    var showDraw by remember { mutableStateOf(false) }
    var showType by remember { mutableStateOf(false) }
    var rangeReq by remember { mutableStateOf<RangeReq?>(null) }
    var rangeId by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    var fundamentals by remember(store.selected) { mutableStateOf<JSONObject?>(null) }
    // Panel zlecenia pod wykresem (jak w TradingView): null = zamknięty, inaczej strona "buy"/"sell".
    var ticket by remember { mutableStateOf<String?>(null) }
    var pick by remember { mutableStateOf<PricePick?>(null) }
    var pickId by remember { mutableIntStateOf(0) }
    androidx.activity.compose.BackHandler(enabled = ticket != null) { ticket = null }
    val drawings = store.drawings[store.selected] ?: emptyList()

    LaunchedEffect(store.interval, store.selected) {
        try { store.refreshMarket() } catch (_: Exception) {}
    }
    LaunchedEffect(store.selected) {
        while (true) {
            if (!pl.virtualexchange.data.Api.inForeground) { kotlinx.coroutines.delay(1000); continue }  // w tle bez odpytywania
            fundamentals = try { Api.getObject("companies/${store.selected}/fundamentals") } catch (_: Exception) { null }
            delay(8000)
        }
    }

    val symbol = store.selected
    val asset = store.assets.firstOrNull { it.optString("symbol") == symbol }
    val stat = store.stats.optJSONObject(symbol)
    val pct = changePct(store, symbol)
    val lastPx = asset?.optString("last_price", "0") ?: "0"
    val last = lastPx.toDoubleOrNull() ?: 0.0
    val color = when { pct == null -> Color.White; pct >= 0 -> Tv.Up; else -> Tv.Down }
    val intervalSec = TvIntervals.seconds(store.interval)
    val fav = store.favorites[symbol] == true
    val hasCompany = fundamentals?.optBoolean("has_company") == true
    val chartHeight = (LocalConfiguration.current.screenHeightDp * 0.48f).dp

    Column(Modifier.fillMaxSize().background(Tv.Bg)) {
        // Pasek: wstecz, para, ulubione
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Wstecz", tint = Color.White) }
            Row(Modifier.weight(1f).clickable { showPicker = true }, verticalAlignment = Alignment.CenterVertically) {
                Text("$symbol/USD", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Icon(Icons.Outlined.KeyboardArrowDown, null, tint = Tv.Muted, modifier = Modifier.size(20.dp))
                if (fundamentals?.optBoolean("giant") == true) Tag("Gigant")
                else if (asset != null && !asset.isNull("creator_id")) Tag("Spółka gracza")
            }
            IconButton(onClick = { store.favorites[symbol] = !fav }) {
                Icon(if (fav) Icons.Filled.Star else Icons.Outlined.StarBorder, "Ulubione", tint = if (fav) Tv.Gold else Tv.Light)
            }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            // Cena i statystyki 24h
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(fmtPx(lastPx), color = color, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono, maxLines = 1)
                    // Jak w TradingView: zmiana 24h w USD i w procentach pod ceną.
                    val abs24 = if (pct != null && last > 0) last - last / (1 + pct / 100) else 0.0
                    Text(fmtSigned(abs24) + " (" + (pct?.let { fmtPct(it) } ?: fmtPct(0.0)) + ")  24h",
                        color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFamily = Mono)
                    store.position(symbol)?.takeIf { it.avgCost > 0 }?.let { pos ->
                        val held = store.portfolio.firstOrNull { it.optString("symbol") == symbol }
                            ?.let { (it.optString("available").toDoubleOrNull() ?: 0.0) + (it.optString("locked").toDoubleOrNull() ?: 0.0) } ?: 0.0
                        unrealized(pos, held, last)?.let { (v, p) ->
                            Text(I18n.tr("Twoja pozycja: {} USD").replace("{}", fmtSigned(v)) + " (" + fmtPct(p) + ")",
                                color = if (v >= 0) Tv.Up else Tv.Down, fontSize = 11.sp, modifier = Modifier.padding(top = 1.dp))
                        }
                    }
                    Text(displayName(asset?.optString("name").orEmpty()), color = Tv.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp))
                }
                Column(Modifier.width(150.dp)) {
                    StatLine("Maks. 24h", stat?.optString("high")?.takeUnless { it == "null" || it.isBlank() }?.let { fmtPx(it) } ?: "—")
                    StatLine("Min. 24h", stat?.optString("low")?.takeUnless { it == "null" || it.isBlank() }?.let { fmtPx(it) } ?: "—")
                    StatLine("Wol. 24h (USD)", fmtCompact(volume24(store, symbol)))
                    StatLine("Transakcje", (stat?.optInt("trades") ?: 0).toString())
                }
            }

            // Interwały i narzędzia wykresu
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    listOf("1m", "5m", "15m", "1h", "4h", "1d").forEach { iv ->
                        val active = store.interval == iv
                        Text(
                            TvIntervals.label(iv), color = if (active) Color.White else Tv.Muted, fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(if (active) Tv.Chip else Color.Transparent)
                                .clickable { store.interval = iv }.padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                    }
                    Text("Więcej ▾", color = Tv.Muted, fontSize = 13.sp,
                        modifier = Modifier.clickable { showInterval = true }.padding(horizontal = 9.dp, vertical = 5.dp))
                }
                ToolIcon(Icons.Outlined.BarChart, "Typ wykresu", store.chartType != ChartType.CANDLES) { showType = true }
                ToolIcon(Icons.Outlined.Timeline, "Wskaźniki", store.indicators != IndicatorSet()) { showIndicators = true }
                ToolIcon(Icons.Outlined.Edit, "Rysowanie", drawings.isNotEmpty() || store.tool != DrawTool.NONE) { showDraw = true }
            }
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
            TvChart(
                store.candles, symbol, displayName(asset?.optString("name").orEmpty()),
                intervalSec, rangeReq, store.indicators, store.tool, drawings,
                onDrawingsChange = { list -> store.drawings[symbol] = list },
                onToolDone = { store.tool = DrawTool.NONE },
                chartType = store.chartType,
                modifier = Modifier.fillMaxWidth().height(chartHeight),
                marks = chartMarks(store, symbol),
            )
            HorizontalDivider(color = Tv.Line, thickness = 6.dp)

            val tabs = listOf("Księga zleceń", "Transakcje", if (hasCompany) "Spółka" else "Informacje")
            TvTabs(tabs, tab, { tab = it }, Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
            when (tab) {
                // Z otwartym panelem zlecenia dotknięcie poziomu w księdze ustawia cenę limitu.
                0 -> DepthBook(store) { p -> if (ticket != null) pick = PricePick(p, ++pickId) }
                1 -> Column(Modifier.padding(vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Text("Cena (USD)", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        Text("Ilość", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
                        Text("Czas", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
                    }
                    if (store.trades.isEmpty()) EmptyState("Brak transakcji", "Pojawią się po pierwszym dopasowaniu zleceń.")
                    repeat(minOf(20, store.trades.size)) { TradeLine(store.trades, it) }
                }
                else -> InfoPanel(store, asset, stat, fundamentals, onCompany = { s -> store.selected = s })
            }
            if (tab == 2 && !Api.offline) {
                TextButton(onClick = {
                    scope.launch {
                        try {
                            val r = Api.post("assets/$symbol/report", JSONObject())
                            store.message = "Zgłoszono (${r.optInt("reports")})" + if (r.optBoolean("flagged")) " · do moderacji" else ""
                        } catch (e: Exception) {
                            store.message = e.message ?: "Błąd zgłoszenia"
                        }
                    }
                }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Zgłoś podejrzane aktywo", color = Tv.Muted, fontSize = 12.sp) }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Handel bez opuszczania wykresu: przyciski z najlepszymi cenami jak w TradingView, a po dotknięciu
        // panel zlecenia pod wykresem (wykres zostaje widoczny i działa).
        Column(Modifier.fillMaxWidth().background(Tv.Bar)) {
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
            val side = ticket
            if (side == null) {
                val bid = store.bids.firstOrNull()?.price
                val ask = store.asks.firstOrNull()?.price
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    QuickButton("Sprzedaj", bid, Tv.Down, Modifier.weight(1f)) { ticket = "sell"; store.tradeSide = "sell" }
                    val spread = if (bid != null && ask != null) (ask.toDoubleOrNull() ?: 0.0) - (bid.toDoubleOrNull() ?: 0.0) else null
                    Text(spread?.let { fmtPx(it) } ?: "—", color = Tv.Muted, fontSize = 10.sp, fontFamily = Mono, maxLines = 1,
                        textAlign = TextAlign.Center, modifier = Modifier.width(56.dp))
                    QuickButton("Kup", ask, Tv.Up, Modifier.weight(1f)) { ticket = "buy"; store.tradeSide = "buy" }
                }
            } else {
                val maxH = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
                Column(Modifier.fillMaxWidth().heightIn(max = maxH)) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(I18n.tr("Zlecenie {}").replace("{}", "$symbol/USD"), color = Color.White, fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("Pełny formularz ›", color = Tv.Gold, fontSize = 12.sp,
                            modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { onTrade(side) }.padding(horizontal = 8.dp, vertical = 6.dp))
                        IconButton(onClick = { ticket = null }) { Icon(Icons.Outlined.Close, "Zamknij", tint = Tv.Light) }
                    }
                    Text("Dotknij poziomu w księdze zleceń, aby wziąć jego cenę.", color = Tv.Muted, fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 16.dp))
                    OrderForm(
                        store, scope, side, { ticket = it; store.tradeSide = it }, pick,
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    if (showInterval) {
        IntervalSheet(
            selected = store.interval, intervalSec = intervalSec,
            onInterval = { store.interval = it; showInterval = false },
            onRange = { c -> rangeId++; rangeReq = RangeReq(c, rangeId); showInterval = false },
            onDismiss = { showInterval = false },
        )
    }
    if (showType) ChartTypeSheet(store.chartType, onPick = { store.chartType = it; showType = false }, onDismiss = { showType = false })
    if (showIndicators) IndicatorSheet(store.indicators, onChange = { store.indicators = it }, onDismiss = { showIndicators = false })
    if (showDraw) {
        DrawSheet(
            count = drawings.size,
            onPick = { store.tool = it; showDraw = false },
            onUndo = { store.drawings[symbol] = drawings.dropLast(1) },
            onClear = { store.drawings[symbol] = emptyList(); showDraw = false },
            onDismiss = { showDraw = false },
        )
    }
    if (showPicker) InstrumentPicker(store, onDismiss = { showPicker = false })
}

/** Przycisk szybkiego handlu: strona i najlepsza cena po drugiej stronie księgi. */
@Composable
private fun QuickButton(label: String, price: String?, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.height(46.dp).clip(RoundedCornerShape(6.dp)).background(color).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(price?.let { fmtPx(it) } ?: "—", color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp, fontFamily = Mono, maxLines = 1)
    }
}

/** Linie na wykresie: moje otwarte zlecenia limit i średnia cena zakupu pozycji. */
@Composable
private fun chartMarks(store: Store, symbol: String): List<ChartMark> {
    val out = ArrayList<ChartMark>()
    store.orders.filter {
        it.optString("symbol") == symbol && (it.optString("status") == "OPEN" || it.optString("status") == "PARTIAL")
    }.forEach { o ->
        val p = o.optString("price").toDoubleOrNull() ?: return@forEach
        val buy = o.optString("side") == "buy"
        out += ChartMark(p, I18n.tr(if (buy) "Kup {}" else "Sprzedaj {}").replace("{}", fmtQty(o.optString("remaining"))), if (buy) Tv.Up else Tv.Down)
    }
    store.position(symbol)?.takeIf { it.avgCost > 0 && it.tradedQty > 0 }?.let { pos ->
        out += ChartMark(pos.avgCost, I18n.tr("Śr. cena · {}").replace("{}", fmtQty(pos.tradedQty.toString())), Tv.Gold.copy(alpha = 0.9f))
    }
    return out
}

@Composable
private fun Tag(text: String) {
    Text(
        text, color = Tv.Gold, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(3.dp)).background(Tv.Gold.copy(alpha = 0.12f))
            .padding(horizontal = 5.dp, vertical = 2.dp),
    )
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(label, color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f), maxLines = 1)
        Text(value, color = Tv.Light, fontSize = 11.sp, fontFamily = Mono, maxLines = 1)
    }
}

@Composable
private fun ToolIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(icon, label, tint = if (active) Tv.Gold else Tv.Muted, modifier = Modifier.size(20.dp))
    }
}

/** Księga w dwóch kolumnach (kupujący | sprzedający), jak w zakładce „Order Book” na Binance. */
@Composable
private fun DepthBook(store: Store, onPick: (String) -> Unit = {}) {
    val bids = store.bids.take(12)
    val asks = store.asks.take(12)
    val maxQty = (bids + asks).maxOfOrNull { it.qty.toDoubleOrNull() ?: 0.0 }?.takeIf { it > 0 } ?: 1.0
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            Text("Kupno", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text("Sprzedaż", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        }
        if (bids.isEmpty() && asks.isEmpty()) EmptyState("Pusta księga", "Nikt teraz nie składa ofert na ten instrument.")
        for (i in 0 until maxOf(bids.size, asks.size)) {
            Row(Modifier.fillMaxWidth().height(22.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight().clickable(enabled = bids.getOrNull(i) != null) { bids.getOrNull(i)?.let { onPick(it.price) } }) {
                    bids.getOrNull(i)?.let { l ->
                        val f = ((l.qty.toDoubleOrNull() ?: 0.0) / maxQty).toFloat().coerceIn(0.02f, 1f)
                        Box(Modifier.fillMaxHeight().fillMaxWidth(f).align(Alignment.CenterEnd).background(Tv.Up.copy(alpha = 0.13f)))
                        Row(Modifier.fillMaxSize().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(fmtQty(l.qty), color = Tv.Light, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.weight(1f), maxLines = 1)
                            Text(fmtPx(l.price), color = Tv.Up, fontSize = 12.sp, fontFamily = Mono, maxLines = 1)
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().clickable(enabled = asks.getOrNull(i) != null) { asks.getOrNull(i)?.let { onPick(it.price) } }) {
                    asks.getOrNull(i)?.let { l ->
                        val f = ((l.qty.toDoubleOrNull() ?: 0.0) / maxQty).toFloat().coerceIn(0.02f, 1f)
                        Box(Modifier.fillMaxHeight().fillMaxWidth(f).align(Alignment.CenterStart).background(Tv.Down.copy(alpha = 0.13f)))
                        Row(Modifier.fillMaxSize().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(fmtPx(l.price), color = Tv.Down, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.weight(1f), maxLines = 1)
                            Text(fmtQty(l.qty), color = Tv.Light, fontSize = 12.sp, fontFamily = Mono, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** Informacje o instrumencie; dla spółek z gospodarki: wyniki, wycena i powiązania z dostawcami. */
@Composable
private fun InfoPanel(store: Store, asset: JSONObject?, stat: JSONObject?, f: JSONObject?, onCompany: (String) -> Unit) {
    val supply = listOfNotNull(asset?.optString("total_supply"), asset?.optString("supply"), f?.optString("supply"))
        .firstNotNullOfOrNull { it.toDoubleOrNull() } ?: 0.0
    val last = asset?.optString("last_price")?.toDoubleOrNull() ?: 0.0
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        val desc = f?.optString("description")?.takeIf { it.isNotBlank() } ?: asset?.optString("description").orEmpty()
        if (desc.isNotBlank()) Text(desc, color = Tv.Light, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(bottom = 8.dp))
        TvKv("Kapitalizacja", fmtCompact(supply * last) + " USD")
        TvKv("Liczba akcji / podaż", fmt(supply.toBigDecimal().stripTrailingZeros().toPlainString()))
        TvKv("Posiadacze", (stat?.optInt("holders") ?: 0).toString())

        if (f != null && f.optBoolean("has_company")) {
            val revenue = f.optString("last_revenue").toDoubleOrNull() ?: 0.0
            val expense = f.optString("last_expense").toDoubleOrNull() ?: 0.0
            val ema = f.optDouble("profit_ema", 0.0)
            val fair = f.optDouble("fair_value", 0.0)
            Text("Wyniki (na godzinę gry)", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
            TvKv("Przychody", fmtUsd(revenue) + " USD", Tv.Up)
            TvKv("Koszty", fmtUsd(expense) + " USD", Tv.Down)
            TvKv("Zysk (średnia krocząca)", fmtUsd(ema) + " USD", if (ema >= 0) Tv.Up else Tv.Down)
            TvKv("Gotówka spółki", fmtUsd(f.optString("cash").toDoubleOrNull() ?: 0.0) + " USD")
            TvKv("Pracownicy", f.optInt("employees").toString())
            TvKv("Reputacja", String.format(java.util.Locale.US, "%.0f / 100", f.optDouble("reputation", 50.0)))
            if (fair > 0 && last > 0) {
                val ratio = last / fair
                Text("Wycena", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                TvKv("Wartość godziwa / akcję", fmtPx(fair) + " USD")
                TvKv("Cena / wartość godziwa", String.format(java.util.Locale.US, "%.2f×", ratio),
                    when { ratio > 1.15 -> Tv.Down; ratio < 0.87 -> Tv.Up; else -> Tv.Light })
                Text(
                    when {
                        ratio > 1.15 -> "Kurs jest wyżej niż wynika z gotówki i zysków — rynek płaci premię albo spekuluje."
                        ratio < 0.87 -> "Kurs jest poniżej wartości z wyników — boty fundamentalne będą go podciągać."
                        else -> "Kurs jest blisko wartości wynikającej z gotówki i zysków."
                    },
                    color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp),
                )
            }
            val facilities = f.optJSONArray("facilities").list()
            if (facilities.isNotEmpty()) {
                Text("Zakłady", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                facilities.forEach { n ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        VeGlyph(n.optString("icon"), Tv.Gold, 30.dp)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(n.optString("name") + "  poz. ${n.optInt("level")}", color = Tv.Light, fontSize = 13.sp)
                            val status = n.optString("status")
                            if (status.isNotBlank()) Text(status, color = Tv.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            val contracts = f.optJSONArray("contracts").list()
            val symbol = f.optString("symbol")
            if (contracts.isNotEmpty()) {
                Text("Łańcuch dostaw", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 14.dp, bottom = 2.dp))
                Text("Umowy z innymi firmami. Problemy dostawcy szybko odbijają się na wynikach odbiorcy.",
                    color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
                contracts.forEach { c ->
                    val buying = c.optString("buyer") == symbol
                    val partner = if (buying) c.optString("seller") else c.optString("buyer")
                    val partnerName = if (buying) c.optString("seller_name") else c.optString("buyer_name")
                    val tradable = store.assets.any { it.optString("symbol") == partner }
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = tradable) { onCompany(partner) }.padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (buying) "←" else "→", color = if (buying) Tv.Up else Tv.Gold, fontSize = 16.sp, modifier = Modifier.width(22.dp))
                        Column(Modifier.weight(1f)) {
                            Text((if (buying) "Dostawca: " else "Odbiorca: ") + partnerName, color = Tv.Light, fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${goodLabel(c.optString("good"))} · ${fmtQty(c.optDouble("qty_per_hour").toString())}/h · ${fmtPx(c.optString("price"))} USD",
                                color = Tv.Muted, fontSize = 11.sp)
                        }
                        if (tradable) Text(partner + " ›", color = Tv.Muted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
