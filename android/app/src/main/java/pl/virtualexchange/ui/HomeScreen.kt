package pl.virtualexchange.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Factory
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONObject
import pl.virtualexchange.data.Api

@Composable
fun TvHomeTab(
    store: Store,
    onMarket: () -> Unit,
    onOpen: () -> Unit,
    onTrade: () -> Unit,
    onPortfolio: () -> Unit,
    onCompanies: () -> Unit,
    onSettings: () -> Unit = {},
    onMining: () -> Unit = {},
) {
    var showValues by remember { mutableStateOf(true) }
    var list by remember { mutableIntStateOf(0) }
    var goods by remember { mutableStateOf(JSONObject()) }
    LaunchedEffect(Api.offline) {
        while (Api.offline) {
            goods = try { Api.getObject("market/commodities") } catch (_: Exception) { goods }
            delay(10_000)
        }
    }

    val indexed = store.assets.associateBy { it.optString("symbol") }
    val value = store.portfolio.sumOf { row ->
        val symbol = row.optString("symbol")
        val quantity = (row.optString("available").toDoubleOrNull() ?: 0.0) + (row.optString("locked").toDoubleOrNull() ?: 0.0)
        if (symbol == "USD") quantity else quantity * (
            row.optString("last_price").toDoubleOrNull() ?: indexed[symbol]?.optString("last_price")?.toDoubleOrNull() ?: 0.0)
    }
    val cash = store.portfolio.firstOrNull { it.optString("symbol") == "USD" }
        ?.let { (it.optString("available").toDoubleOrNull() ?: 0.0) + (it.optString("locked").toDoubleOrNull() ?: 0.0) } ?: 0.0
    val traded = store.assets.filter { changePct(store, it.optString("symbol")) != null }
    val rows = when (list) {
        0 -> store.assets.sortedByDescending { volume24(store, it.optString("symbol")) }
        1 -> traded.sortedByDescending { changePct(store, it.optString("symbol")) }
        2 -> traded.sortedBy { changePct(store, it.optString("symbol")) }
        else -> store.assets.filter { !it.isNull("creator_id") }
    }.take(6)

    LazyColumn(Modifier.fillMaxSize().background(Tv.Bg), contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Wartość portfela", color = Tv.Muted, fontSize = 13.sp)
                    Icon(
                        if (showValues) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, "Ukryj kwoty",
                        tint = Tv.Muted, modifier = Modifier.padding(start = 6.dp).size(16.dp).clickable { showValues = !showValues },
                    )
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(if (showValues) fmtUsd(value) else "••••••", color = Color.White, fontSize = 28.sp,
                                fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1)
                            Text(" USD", color = Tv.Light, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
                        }
                        Text(if (showValues) "w tym gotówka ${fmtUsd(cash)} USD" else "w tym gotówka ••••", color = Tv.Muted, fontSize = 12.sp)
                    }
                    Button(onClick = onTrade, shape = RoundedCornerShape(6.dp), contentPadding = PaddingValues(horizontal = 18.dp)) {
                        Text("Handluj", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                Shortcut("Rynki", Icons.Outlined.BarChart, Modifier.weight(1f), onMarket)
                Shortcut("Handel", Icons.Outlined.SwapHoriz, Modifier.weight(1f), onTrade)
                Shortcut("Kopalnia", Icons.Outlined.Memory, Modifier.weight(1f), onMining)
                Shortcut("Firmy", Icons.Outlined.Factory, Modifier.weight(1f), onCompanies)
                Shortcut("Portfel", Icons.Outlined.AccountBalanceWallet, Modifier.weight(1f), onPortfolio)
            }
        }
        item { HorizontalDivider(Modifier.padding(top = 8.dp), color = Tv.Line, thickness = 6.dp) }
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                TvTabs(listOf("Popularne", "Wzrosty", "Spadki", "Spółki graczy"), list, { list = it }, Modifier.padding(top = 6.dp), big = true)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp)) {
                    Text("Nazwa / Wol", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text("Ostatnia cena", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(end = 14.dp))
                    Text("Zmiana 24h", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.width(76.dp))
                }
            }
        }
        if (rows.isEmpty()) {
            item {
                Text(
                    when (list) {
                        3 -> "Gracze nie wprowadzili jeszcze spółek na giełdę."
                        else -> "Ruch pojawi się po pierwszych transakcjach."
                    },
                    color = Tv.Muted, fontSize = 13.sp, modifier = Modifier.padding(16.dp),
                )
            }
        }
        items(rows, key = { "home-" + it.optString("symbol") }) { asset -> MarketRow(store, asset, onOpen) }
        item {
            Text("Wszystkie rynki ›", color = Tv.Muted, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onMarket).padding(horizontal = 16.dp, vertical = 10.dp))
        }

        if (goods.length() > 0) {
            item { HorizontalDivider(color = Tv.Line, thickness = 6.dp) }
            item {
                Column(Modifier.padding(top = 12.dp)) {
                    TvSection("Towary w gospodarce", Modifier.padding(horizontal = 16.dp), action = "Firmy", onAction = onCompanies)
                    Text("Ceny hurtowe ustalane co godzinę gry z podaży i popytu firm.", color = Tv.Muted, fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 16.dp))
                    val keys = goods.keys().asSequence().toList()
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(keys) { id -> GoodTile(id, goods.optJSONObject(id) ?: JSONObject()) }
                    }
                }
            }
        }

        if (store.bots.isNotEmpty()) {
            item { HorizontalDivider(color = Tv.Line, thickness = 6.dp) }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    TvSection("Sygnały botów")
                    store.bots.take(5).forEach { bot ->
                        val decision = bot.optString("decision", "OBSERWUJ")
                        val tone = when (decision) { "KUPUJ" -> Tv.Up; "SPRZEDAJ" -> Tv.Down; else -> Tv.Muted }
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(bot.optString("name") + " · " + bot.optString("symbol"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text(bot.optString("strategy") + " — " + bot.optString("reason"), color = Tv.Muted, fontSize = 11.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 8.dp)) {
                                Text(
                                    when (decision) { "KUPUJ" -> "Kupuje"; "SPRZEDAJ" -> "Sprzedaje"; else -> "Czeka" },
                                    color = tone, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                )
                                Text("pewność ${bot.optDouble("confidence").toInt()}%", color = Tv.Muted, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Shortcut(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Tv.Card), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Tv.Light, modifier = Modifier.size(22.dp))
        }
        Text(label, color = Tv.Light, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun GoodTile(id: String, g: JSONObject) {
    val hist = g.optJSONArray("history")
    val values = if (hist == null) emptyList() else (0 until hist.length()).mapNotNull { hist.optString(it).toDoubleOrNull() }
    val price = g.optString("price").toDoubleOrNull() ?: 0.0
    val first = values.firstOrNull() ?: price
    val pct = if (first > 0) (price / first - 1) * 100 else 0.0
    val color = if (pct >= 0) Tv.Up else Tv.Down
    Column(Modifier.width(128.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp)) {
        Text(goodLabel(id), color = Tv.Light, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(fmtPx(price), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(top = 4.dp))
        Text(fmtPct(pct), color = color, fontSize = 11.sp)
        Canvas(Modifier.fillMaxWidth().height(22.dp).padding(top = 4.dp)) {
            if (values.size < 2) return@Canvas
            val lo = values.min(); val hi = values.max(); val span = (hi - lo).takeIf { it > 0 } ?: 1.0
            val path = Path()
            values.forEachIndexed { i, v ->
                val x = size.width * i / (values.size - 1)
                val y = size.height - ((v - lo) / span).toFloat() * size.height
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(width = 1.5.dp.toPx()))
        }
    }
}
