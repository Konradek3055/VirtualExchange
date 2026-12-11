package pl.virtualexchange.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Factory
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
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
    onGo: (String) -> Unit = {},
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
        item { ServerStatusChip(onSettings, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        store.update?.let { release -> item { UpdateBanner(release, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) } }
        if (store.announcement.isNotBlank()) item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(Tv.Gold.copy(alpha = 0.12f)).padding(10.dp)) {
                Text(store.announcement, color = Tv.Light, fontSize = 12.sp)
            }
        }
        item { TutorialCard(store, onGo) }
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

        if (store.leaderboard.isNotEmpty()) {
            item { HorizontalDivider(color = Tv.Line, thickness = 6.dp) }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    TvSection("Ranking graczy")
                    Text("Wartość portfela wszystkich graczy na serwerze.", color = Tv.Muted, fontSize = 12.sp)
                    store.leaderboard.take(10).forEach { p ->
                        val me = p.optInt("id") == store.userId
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (me) Tv.Gold.copy(alpha = 0.12f) else Tv.Card).padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("#${p.optInt("rank")}", color = if (p.optInt("rank") <= 3) Tv.Gold else Tv.Muted, fontSize = 14.sp,
                                fontWeight = FontWeight.Bold, modifier = Modifier.width(40.dp))
                            Text(p.optString("username") + if (me) " (Ty)" else "", color = Color.White, fontSize = 14.sp,
                                fontWeight = if (me) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.weight(1f))
                            if (p.optBoolean("miner")) Icon(Icons.Outlined.Memory, "Kopie krypto", tint = Tv.Muted,
                                modifier = Modifier.padding(end = 8.dp).size(16.dp))
                            Text(fmtCompact(p.optDouble("equity")) + " $", color = Tv.Light, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
        store.sentiment?.let { s ->
            item { HorizontalDivider(color = Tv.Line, thickness = 6.dp) }
            item { SentimentCard(s) }
        }
        if (store.bots.isNotEmpty()) {
            item { HorizontalDivider(color = Tv.Line, thickness = 6.dp) }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    TvSection("Boty na rynku")
                    Text("Każdy bot gra własnym kontem i własną strategią. Reszta ruchu to tłum.", color = Tv.Muted, fontSize = 12.sp)
                    store.bots.take(6).forEach { bot -> BotCard(bot, onOpen = { sym -> store.selected = sym; onOpen() }) }
                }
            }
        }
    }
}

/** Indeks nastrojów krypto (strach ↔ chciwość) jako półokrągły wskaźnik. */
@Composable
private fun SentimentCard(s: JSONObject) {
    val v = s.optDouble("value", 50.0)
    val color = when { v < 25 -> Tv.Down; v < 45 -> Color(0xFFE8833A); v < 55 -> Tv.Light; v < 75 -> Color(0xFF7BD88F); else -> Tv.Up }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(104.dp, 64.dp), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 10.dp.toPx()
                val arc = androidx.compose.ui.geometry.Size(size.width - stroke, (size.width - stroke))
                val tl = Offset(stroke / 2, stroke / 2)
                val segs = listOf(Tv.Down, Color(0xFFE8833A), Color(0xFF5E6673), Color(0xFF7BD88F), Tv.Up)
                segs.forEachIndexed { i, c ->
                    drawArc(c.copy(alpha = 0.85f), 180f + i * 36f + 1.5f, 33f, false, tl, arc, style = Stroke(stroke))
                }
                val ang = Math.toRadians(180.0 + v / 100.0 * 180.0)
                val c = Offset(size.width / 2, stroke / 2 + arc.height / 2)
                val r = arc.width / 2 - stroke * 1.2f
                drawLine(Color.White, c, Offset(c.x + (kotlin.math.cos(ang) * r).toFloat(), c.y + (kotlin.math.sin(ang) * r).toFloat()), 3.dp.toPx())
                drawCircle(Color.White, 4.dp.toPx(), c)
            }
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text("Nastroje krypto", color = Tv.Muted, fontSize = 12.sp)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(v.toInt().toString(), color = color, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                Text("  " + s.optString("label"), color = color, fontSize = 14.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
            Text("Strach: wieloryby skupują, tłum panikuje. Chciwość: FOMO i realizacja zysków.", color = Tv.Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun BotCard(bot: JSONObject, onOpen: (String) -> Unit) {
    val decision = bot.optString("decision", "OBSERWUJ")
    val tone = when (decision) { "KUPUJ" -> Tv.Up; "SPRZEDAJ" -> Tv.Down; else -> Tv.Muted }
    val pnl = bot.optDouble("pnl")
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).background(Tv.Card).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(tone.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.SmartToy, null, tint = tone, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(bot.optString("name"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(bot.optString("strategy"), color = Tv.Gold, fontSize = 11.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(fmtCompact(bot.optDouble("equity")) + " $", color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                Text((if (pnl >= 0) "+" else "") + fmtCompact(pnl) + " $", color = if (pnl >= 0) Tv.Up else Tv.Down, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
        }
        Text(bot.optString("reason"), color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        // Ostatnia decyzja mózgu bota z powodem (realizacja zysku, stop-loss, limit pozycji…); stary serwer jej nie wysyła.
        bot.optString("last_decision").takeIf { it.isNotBlank() && it != "null" }?.let {
            Text("Ostatnio: $it", color = Tv.Gold, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(when (decision) { "KUPUJ" -> "Chce kupić"; "SPRZEDAJ" -> "Chce sprzedać"; else -> "Czeka" } + " " + bot.optString("symbol"),
                color = tone, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onOpen(bot.optString("symbol")) }
                    .background(tone.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 3.dp))
            Text("  pewność ${bot.optDouble("confidence").toInt()}%", color = Tv.Muted, fontSize = 11.sp)
        }
        val recent = bot.optJSONArray("recent")
        if (recent != null && recent.length() > 0) {
            Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0 until minOf(recent.length(), 5)) {
                    val r = recent.getJSONObject(i)
                    val buy = r.optString("side") == "buy"
                    Text((if (buy) "▲ " else "▼ ") + r.optString("symbol") + " " + fmtCompact(r.optDouble("usd")) + "$",
                        color = if (buy) Tv.Up else Tv.Down, fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(Tv.Bg).padding(horizontal = 6.dp, vertical = 3.dp))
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
