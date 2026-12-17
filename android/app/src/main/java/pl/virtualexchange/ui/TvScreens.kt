@file:OptIn(ExperimentalMaterial3Api::class)

package pl.virtualexchange.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.Level

private val Mono = FontFamily.Monospace

private fun JSONObject.dec(key: String): Double = optString(key).toDoubleOrNull() ?: 0.0

private fun isOpen(order: JSONObject) = order.optString("status") == "OPEN" || order.optString("status") == "PARTIAL"

/* ================================================================== RYNKI */

/** Wiersz instrumentu: para + wolumen | cena + nazwa | kolorowa zmiana. Wspólny dla Rynków i Startu. */
@Composable
fun MarketRow(store: Store, asset: JSONObject, onOpen: () -> Unit) {
    val symbol = asset.optString("symbol")
    val price = asset.optString("last_price", "0")
    val fav = store.favorites[symbol] == true
    Row(
        Modifier.fillMaxWidth().clickable { store.selected = symbol; onOpen() }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(symbol, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(" /USD", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 1.dp))
                if (fav) Text(" ★", color = Tv.Gold, fontSize = 11.sp, modifier = Modifier.padding(bottom = 2.dp))
                if (!asset.isNull("creator_id")) {
                    Text(
                        "gracz", color = Tv.Gold, fontSize = 9.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 6.dp, bottom = 2.dp).clip(RoundedCornerShape(3.dp))
                            .background(Tv.Gold.copy(alpha = 0.12f)).padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            Text(displayName(asset.optString("name", symbol)), color = Tv.Muted, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        Column(Modifier.padding(end = 12.dp).widthIn(max = 150.dp), horizontalAlignment = Alignment.End) {
            Text(fmtPx(price), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFamily = Mono, maxLines = 1)
            Text("Wol ${fmtCompact(volume24(store, symbol))}", color = Tv.Muted, fontSize = 11.sp, maxLines = 1,
                modifier = Modifier.padding(top = 2.dp))
        }
        ChangeChip(changePct(store, symbol))
    }
}

@Composable
private fun SortLabel(label: String, key: Int, sortKey: Int, desc: Boolean, onSort: (Int) -> Unit, modifier: Modifier = Modifier) {
    val active = sortKey == key
    Row(modifier.clickable { onSort(key) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = if (active) Tv.Light else Tv.Muted, fontSize = 12.sp)
        Column(Modifier.padding(start = 3.dp)) {
            Text("▲", color = if (active && !desc) Tv.Gold else Tv.Line, fontSize = 6.sp, lineHeight = 7.sp)
            Text("▼", color = if (active && desc) Tv.Gold else Tv.Line, fontSize = 6.sp, lineHeight = 7.sp)
        }
    }
}

@Composable
fun TvMarketTab(store: Store, onOpen: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(if (store.favorites.values.any { it }) 0 else 1) }
    var sortKey by remember { mutableIntStateOf(0) }
    var desc by remember { mutableStateOf(true) }
    val filters = listOf("Ulubione", "Wszystkie", "Akcje", "Krypto", "Spółki graczy")

    val list = store.assets.filter { a ->
        val symbol = a.optString("symbol")
        val ok = when (filter) {
            0 -> store.favorites[symbol] == true
            1 -> true
            4 -> !a.isNull("creator_id")
            else -> category(symbol, !a.isNull("creator_id")) == filters[filter]
        }
        ok && (query.isBlank() || symbol.contains(query.trim(), true) || a.optString("name").contains(query.trim(), true))
    }.let { base ->
        val sorted = when (sortKey) {
            1 -> base.sortedBy { it.optString("symbol") }
            2 -> base.sortedBy { it.dec("last_price") }
            3 -> base.sortedBy { changePct(store, it.optString("symbol")) ?: 0.0 }
            4 -> base.sortedBy { volume24(store, it.optString("symbol")) }
            else -> return@let base
        }
        if (desc) sorted.reversed() else sorted
    }
    val onSort: (Int) -> Unit = { k ->
        if (sortKey == k) { if (desc) desc = false else sortKey = 0 } else { sortKey = k; desc = true }
    }

    Column(Modifier.fillMaxSize().background(Tv.Bg)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(38.dp)
                .clip(RoundedCornerShape(19.dp)).background(Tv.Chip).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, tint = Tv.Muted, modifier = Modifier.size(18.dp))
            Box(Modifier.padding(start = 8.dp).weight(1f)) {
                if (query.isEmpty()) Text("Szukaj symbolu lub nazwy", color = Tv.Muted, fontSize = 14.sp)
                BasicTextField(
                    query, { query = it }, singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                    cursorBrush = SolidColor(Tv.Gold), modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Icon(Icons.Outlined.Close, "Wyczyść", tint = Tv.Muted, modifier = Modifier.size(18.dp).clickable { query = "" })
            }
        }
        TvTabs(filters, filter, { filter = it }, Modifier.padding(horizontal = 16.dp), big = true)
        HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                SortLabel("Nazwa", 1, sortKey, desc, onSort)
                Text(" / ", color = Tv.Muted, fontSize = 12.sp)
                SortLabel("Wol", 4, sortKey, desc, onSort)
            }
            SortLabel("Ostatnia cena", 2, sortKey, desc, onSort, Modifier.padding(end = 14.dp))
            SortLabel("Zmiana 24h", 3, sortKey, desc, onSort, Modifier.width(76.dp))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (list.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 56.dp, horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            when {
                                store.assets.isEmpty() -> "Ładowanie rynku…"
                                filter == 0 && query.isBlank() -> "Brak ulubionych"
                                else -> "Nic nie znaleziono"
                            },
                            color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (filter == 0 && query.isBlank()) "Otwórz instrument i dotknij gwiazdki, żeby go tu przypiąć."
                            else "Spróbuj innego symbolu albo kategorii.",
                            color = Tv.Muted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp),
                        )
                        if (filter == 0) {
                            OutlinedButton(onClick = { filter = 1 }, modifier = Modifier.padding(top = 14.dp)) { Text("Pokaż wszystkie") }
                        }
                    }
                }
            }
            items(list, key = { it.optString("symbol") }) { asset -> MarketRow(store, asset, onOpen) }
        }
    }
}

/* ================================================================== HANDEL (spot jak Binance/OKX) */

/** Ilość odpowiadająca procentowi dostępnego salda (kupno: USD / cena, sprzedaż: dostępne aktywo). */
private fun pctQty(store: Store, side: String, kind: String, price: String, pct: Int): String {
    val symbol = if (side == "buy") "USD" else store.selected
    val available = store.portfolio.firstOrNull { it.optString("symbol") == symbol }
        ?.optString("available")?.toBigDecimalOrNull() ?: return ""
    val share = available.multiply(BigDecimal(pct)).divide(BigDecimal(100))
    val result = if (side == "buy") {
        val p = (if (kind == "limit") price.replace(',', '.').toBigDecimalOrNull() else store.asks.firstOrNull()?.price?.toBigDecimalOrNull())
            ?: return ""
        if (p.signum() <= 0) return ""
        share.divide(p, 8, RoundingMode.DOWN)
    } else {
        share.setScale(8, RoundingMode.DOWN)
    }
    return if (result.signum() == 0) "" else result.stripTrailingZeros().toPlainString()
}

private fun bump(value: String, fallback: Double, delta: Double, decimals: Int): String {
    val cur = value.replace(',', '.').toDoubleOrNull() ?: fallback
    val next = (cur + delta).coerceAtLeast(0.0)
    return plainNum(String.format(Locale.US, "%.${decimals}f", next))
}

@Composable
private fun BookLine(level: Level, color: Color, maxQty: Double, onClick: () -> Unit) {
    val frac = ((level.qty.toDoubleOrNull() ?: 0.0) / maxQty).coerceIn(0.03, 1.0).toFloat()
    Box(Modifier.fillMaxWidth().height(21.dp).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(frac).align(Alignment.CenterEnd).background(color.copy(alpha = 0.14f)))
        Row(Modifier.fillMaxSize().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(fmtPx(level.price), color = color, fontSize = 11.5.sp, fontFamily = Mono, maxLines = 1, modifier = Modifier.weight(1f))
            Text(fmtQty(level.qty), color = Tv.Light, fontSize = 11.5.sp, fontFamily = Mono, maxLines = 1)
        }
    }
}

/** Księga zleceń z paskami głębokości i proporcją kupujących/sprzedających. */
@Composable
fun OrderBookColumn(store: Store, rows: Int, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    val asks = store.asks.take(rows)
    val bids = store.bids.take(rows)
    val maxQty = (asks + bids).maxOfOrNull { it.qty.toDoubleOrNull() ?: 0.0 }?.takeIf { it > 0 } ?: 1.0
    val trades = store.trades
    val up = trades.size < 2 || (trades[0].dec("price")) >= (trades[1].dec("price"))
    val bidSum = bids.sumOf { it.qty.toDoubleOrNull() ?: 0.0 }
    val askSum = asks.sumOf { it.qty.toDoubleOrNull() ?: 0.0 }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            Text("Cena (USD)", color = Tv.Muted, fontSize = 10.sp, modifier = Modifier.weight(1f))
            Text("Ilość (${store.selected})", color = Tv.Muted, fontSize = 10.sp, maxLines = 1)
        }
        repeat(rows - asks.size) { Spacer(Modifier.height(21.dp)) }
        asks.reversed().forEach { BookLine(it, Tv.Down, maxQty) { onPick(it.price) } }
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Text(fmtPx(store.lastPrice), color = if (up) Tv.Up else Tv.Down, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
            val spread = if (store.asks.isNotEmpty() && store.bids.isNotEmpty())
                (store.asks.first().price.toDoubleOrNull() ?: 0.0) - (store.bids.first().price.toDoubleOrNull() ?: 0.0) else null
            Text("Spread ${spread?.let { fmtPx(it) } ?: "—"}", color = Tv.Muted, fontSize = 10.sp, fontFamily = Mono)
        }
        bids.forEach { BookLine(it, Tv.Up, maxQty) { onPick(it.price) } }
        repeat(rows - bids.size) { Spacer(Modifier.height(21.dp)) }
        val total = bidSum + askSum
        if (total > 0) {
            val b = (bidSum / total).toFloat().coerceIn(0.02f, 0.98f)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("K ${(b * 100).toInt()}%", color = Tv.Up, fontSize = 10.sp, modifier = Modifier.padding(end = 4.dp))
                Row(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))) {
                    Box(Modifier.fillMaxHeight().weight(b).background(Tv.Up))
                    Spacer(Modifier.width(2.dp))
                    Box(Modifier.fillMaxHeight().weight(1f - b).background(Tv.Down))
                }
                Text("${100 - (b * 100).toInt()}% S", color = Tv.Down, fontSize = 10.sp, modifier = Modifier.padding(start = 4.dp))
            }
        }
    }
}

/** Suwak procentu salda: pięć punktów jak w aplikacjach giełdowych. */
@Composable
private fun PercentTrack(selected: Int, color: Color, onPick: (Int) -> Unit) {
    val steps = listOf(0, 25, 50, 75, 100)
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Box(Modifier.fillMaxWidth().height(16.dp), contentAlignment = Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 5.dp).height(2.dp).background(Tv.Chip))
            Box(Modifier.fillMaxWidth(selected / 100f).padding(horizontal = 5.dp).height(2.dp).background(color))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                steps.forEach { p ->
                    Box(
                        Modifier.size(16.dp).clickable { onPick(p) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(9.dp).rotate(45f).clip(RoundedCornerShape(1.dp))
                                .background(if (p <= selected && selected > 0) color else Tv.Bg)
                                .border(1.5.dp, if (p <= selected && selected > 0) color else Tv.Line, RoundedCornerShape(1.dp))
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            steps.forEach { Text("$it%", color = if (it == selected) Tv.Light else Tv.Muted, fontSize = 9.sp) }
        }
    }
}

/** Szacunek zlecenia rynkowego z księgi (z ochroną ceny ±10% jak w silniku): ilość, średnia, wartość. */
data class MarketEstimate(val qty: Double, val avg: Double, val value: Double, val stoppedByBand: Boolean)

fun estimateMarket(levels: List<Level>, side: String, qty: Double, cash: Double = Double.MAX_VALUE): MarketEstimate? {
    if (qty <= 0 || levels.isEmpty()) return null
    val first = levels.first().price.toDoubleOrNull() ?: return null
    val band = if (side == "buy") first * 1.10 else first * 0.90
    var left = qty; var value = 0.0; var got = 0.0; var stopped = false; var money = cash
    for (l in levels) {
        val p = l.price.toDoubleOrNull() ?: continue
        if ((side == "buy" && p > band) || (side == "sell" && p < band)) { stopped = true; break }
        var take = minOf(left, l.qty.toDoubleOrNull() ?: 0.0)
        if (side == "buy") take = minOf(take, money / p)
        if (take <= 0) break
        got += take; value += take * p; left -= take
        if (side == "buy") money -= take * p
        if (left <= 1e-12) break
    }
    return if (got <= 0) null else MarketEstimate(got, value / got, value, stopped)
}

/** Czemu reszta zlecenia nie weszła – tekst dla gracza. */
fun reasonText(reason: String): String = when (reason) {
    "price_protection" -> "cena odeszła o ponad 10% od pierwszej transakcji (ochrona ceny)"
    "no_liquidity" -> "brak ofert po drugiej stronie księgi"
    "insufficient_usd" -> "zabrakło USD"
    "self_trade" -> "po drugiej stronie stoi Twoje własne zlecenie"
    else -> reason
}

/** Podsumowanie wykonanego zlecenia (jak potwierdzenie na giełdzie) i jego kolor. */
fun orderResult(r: JSONObject, symbol: String): Pair<String, Color> {
    val buy = r.optString("side", "buy") == "buy"
    // Starszy serwer nie przysyła podsumowania – liczymy je z listy transakcji w odpowiedzi.
    val fills = r.optJSONArray("trades")
    val fromFills = fills?.let { a -> (0 until a.length()).sumOf { a.getJSONObject(it).optString("quantity").toDoubleOrNull() ?: 0.0 } } ?: 0.0
    val filled = r.optString("filled").toDoubleOrNull() ?: fromFills
    val remaining = r.optString("remaining").toDoubleOrNull() ?: 0.0
    val valueFromFills = fills?.let { a -> (0 until a.length()).sumOf { i -> a.getJSONObject(i).let {
        (it.optString("price").toDoubleOrNull() ?: 0.0) * (it.optString("quantity").toDoubleOrNull() ?: 0.0) } } } ?: 0.0
    val value = r.optString("value").toDoubleOrNull() ?: valueFromFills
    val avg = r.optString("avg_price").toDoubleOrNull() ?: if (filled > 0) value / filled else null
    val reason = r.optString("reason").takeUnless { it.isBlank() || it == "null" }
    val done = if (avg != null) I18n.tr("po śr. {} USD").replace("{}", fmtPx(avg)) else ""
    return when (r.optString("status")) {
        "FILLED" -> I18n.tr(if (buy) "Kupiono {} {}" else "Sprzedano {} {}").replaceFirst("{}", fmtQty(filled.toString())).replaceFirst("{}", symbol) +
            " " + done + " · " + I18n.tr("wartość {} USD").replace("{}", fmtUsd(value)) to Tv.Up
        "PARTIAL" -> I18n.tr("Wykonano {} z {} {}").replaceFirst("{}", fmtQty(filled.toString())).replaceFirst("{}", fmtQty((filled + remaining).toString()))
            .replaceFirst("{}", symbol) + " " + done + ". " + I18n.tr("Reszta czeka w księdze.") to Tv.Gold
        "OPEN" -> I18n.tr("Zlecenie czeka w księdze") to Tv.Light
        else -> if (filled > 0) {
            I18n.tr("Wykonano {} z {} {}").replaceFirst("{}", fmtQty(filled.toString())).replaceFirst("{}", fmtQty((filled + remaining).toString()))
                .replaceFirst("{}", symbol) + " " + done + ". " + I18n.tr("Reszta anulowana: {}").replace("{}", I18n.tr(reasonText(reason ?: ""))) to Tv.Gold
        } else {
            I18n.tr("Nie wykonano: {}").replace("{}", I18n.tr(reasonText(reason ?: "no_liquidity"))) to Tv.Down
        }
    }
}

/** Cena wybrana poza formularzem (z księgi albo z wykresu); [id] odróżnia kolejne wybory tej samej ceny. */
data class PricePick(val price: String, val id: Int)

/**
 * Formularz zlecenia: strona, limit/rynkowe, cena, ilość, wartość, sprawdzanie środków i wysyłka.
 * Ten sam w zakładce Handel i w panelu pod wykresem instrumentu (handel bez opuszczania wykresu).
 */
@Composable
fun OrderForm(store: Store, scope: CoroutineScope, side: String, onSide: (String) -> Unit, pick: PricePick?,
              modifier: Modifier = Modifier, onDone: () -> Unit = {}) {
    val symbol = store.selected
    var kind by remember { mutableStateOf("limit") }
    var qty by remember { mutableStateOf("") }
    var total by remember { mutableStateOf("") }
    var pctSel by remember { mutableIntStateOf(0) }
    var price by remember(store.selected) { mutableStateOf(if (store.lastPrice == "0") "" else plainNum(store.lastPrice)) }
    var busy by remember { mutableStateOf(false) }
    // Wynik ostatniego zlecenia z kolorem (zielony – wykonane, złoty – częściowo, czerwony – odrzucone).
    var result by remember(store.selected) { mutableStateOf<Pair<String, Color>?>(null) }

    val symbolRow = store.portfolio.firstOrNull { it.optString("symbol") == symbol }
    val usdRow = store.portfolio.firstOrNull { it.optString("symbol") == "USD" }
    val book = if (side == "buy") store.asks else store.bids
    val refPrice = (if (kind == "limit") price.replace(',', '.').toDoubleOrNull() else book.firstOrNull()?.price?.toDoubleOrNull())
        ?: store.lastPrice.toDoubleOrNull() ?: 0.0
    val priceDecimals = if (refPrice >= 1.0) 2 else 6
    val priceStep = when {
        refPrice >= 10_000 -> 10.0
        refPrice >= 100 -> 0.5
        refPrice >= 1 -> 0.01
        else -> 0.000001
    }
    val qtyStep = when {
        refPrice >= 10_000 -> 0.001
        refPrice >= 100 -> 0.1
        else -> 1.0
    }
    val qtyDecimals = if (qtyStep < 1.0) 4 else 0
    val usdAvail = usdRow?.dec("available") ?: 0.0
    val assetAvail = symbolRow?.dec("available") ?: 0.0
    val qtyNum = qty.replace(',', '.').toDoubleOrNull() ?: 0.0
    val est = if (kind == "market") estimateMarket(book, side, qtyNum, if (side == "buy") usdAvail else Double.MAX_VALUE) else null
    val estimate = if (kind == "market") est?.value ?: 0.0 else qtyNum * refPrice
    val sideColor = if (side == "buy") Tv.Up else Tv.Down
    val last = store.lastPrice.toDoubleOrNull() ?: 0.0

    // Sprawdzenie przed wysłaniem: blokujące błędy wyłączają przycisk, ostrzeżenia tylko informują.
    val blocking: String? = when {
        qtyNum <= 0 -> null
        kind == "limit" && (price.isBlank() || refPrice <= 0 || !refPrice.isFinite()) -> "Podaj cenę"
        side == "buy" && kind == "limit" && qtyNum * refPrice > usdAvail + 1e-9 ->
            I18n.tr("Za mało USD: potrzeba {}, dostępne {}").replaceFirst("{}", fmtUsd(qtyNum * refPrice)).replaceFirst("{}", fmtUsd(usdAvail))
        side == "buy" && kind == "market" && usdAvail <= 0 -> "Brak dostępnych USD"
        side == "sell" && qtyNum > assetAvail + 1e-12 ->
            I18n.tr("Za mało {}: dostępne {}").replaceFirst("{}", symbol).replaceFirst("{}", fmtQty(assetAvail.toString()))
        kind == "market" && book.isEmpty() -> if (side == "buy") "Nikt teraz nie sprzedaje – złóż zlecenie z limitem" else "Nikt teraz nie kupuje – złóż zlecenie z limitem"
        else -> null
    }
    val warning: String? = when {
        blocking != null || qtyNum <= 0 -> null
        kind == "market" && est != null && est.qty + 1e-12 < qtyNum ->
            I18n.tr("Wykona się ok. {} z {}").replaceFirst("{}", fmtQty(est.qty.toString())).replaceFirst("{}", fmtQty(qtyNum.toString())) +
                " – " + I18n.tr(if (est.stoppedByBand) "dalej cena odchodzi o ponad 10% (ochrona ceny)" else if (side == "buy" && est.value >= usdAvail - 0.01) "zabraknie USD" else "za mało ofert w księdze")
        kind == "limit" && last > 0 && kotlin.math.abs(refPrice / last - 1) > 0.10 ->
            I18n.tr("Cena {} od ostatniej transakcji").replace("{}", fmtPct((refPrice / last - 1) * 100))
        else -> null
    }

    LaunchedEffect(pick) {
        if (pick != null) {
            price = plainNum(pick.price); kind = "limit"
            val q = qty.replace(',', '.').toDoubleOrNull() ?: 0.0
            if (q > 0) total = plainNum(String.format(Locale.US, "%.2f", q * (pick.price.toDoubleOrNull() ?: 0.0)))
        }
    }

    Column(modifier) {
            Row(Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip)) {
                listOf("buy" to "Kup", "sell" to "Sprzedaj").forEach { (key, label) ->
                    val sel = side == key
                    Box(
                        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(6.dp))
                            .background(if (sel) (if (key == "buy") Tv.Up else Tv.Down) else Color.Transparent)
                            .clickable { onSide(key); pctSel = 0; qty = ""; total = "" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, color = if (sel) Color.White else Tv.Muted, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                }
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Pill("Limit", kind == "limit") { kind = "limit" }
                Pill("Rynkowe", kind == "market") { kind = "market" }
            }
            Spacer(Modifier.height(8.dp))
            if (kind == "limit") {
                TvStepper(
                    price, { price = it; if (qtyNum > 0) total = plainNum(String.format(Locale.US, "%.2f", qtyNum * (it.replace(',', '.').toDoubleOrNull() ?: 0.0))) },
                    "Cena (USD)",
                    onMinus = { price = bump(price, refPrice, -priceStep, priceDecimals) },
                    onPlus = { price = bump(price, refPrice, priceStep, priceDecimals) },
                )
            } else {
                Box(
                    Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip),
                    contentAlignment = Alignment.Center,
                ) { Text("Najlepsza cena rynkowa", color = Tv.Muted, fontSize = 13.sp) }
            }
            Spacer(Modifier.height(8.dp))
            TvStepper(
                qty, { v ->
                    qty = v; pctSel = 0
                    val q = v.replace(',', '.').toDoubleOrNull() ?: 0.0
                    total = if (q > 0 && refPrice > 0) plainNum(String.format(Locale.US, "%.2f", q * refPrice)) else ""
                }, "Ilość",
                onMinus = { qty = bump(qty, 0.0, -qtyStep, qtyDecimals); pctSel = 0; total = "" },
                onPlus = { qty = bump(qty, 0.0, qtyStep, qtyDecimals); pctSel = 0; total = "" },
                suffix = symbol,
            )
            PercentTrack(pctSel, sideColor) { p -> pctSel = p; qty = if (p == 0) "" else pctQty(store, side, kind, price, p); total = "" }
            Spacer(Modifier.height(6.dp))
            // Wartość w USD: wpisz kwotę, a ilość policzy się sama (jak „Total” na giełdach).
            val setTotal: (String) -> Unit = { v ->
                total = v; pctSel = 0
                val t = v.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
                qty = if (t > 0 && refPrice > 0 && refPrice.isFinite()) plainNum(BigDecimal(t).divide(BigDecimal(refPrice), 8, RoundingMode.DOWN).toPlainString()) else ""
            }
            TvStepper(
                total, setTotal, "Wartość (USD)",
                onMinus = { setTotal(bump(total, 0.0, -10.0, 2)) }, onPlus = { setTotal(bump(total, 0.0, 10.0, 2)) },
                enabled = refPrice > 0, suffix = "USD",
            )
            Spacer(Modifier.height(8.dp))
            TvKv("Dostępne", if (side == "buy") fmtUsd(usdAvail) + " USD" else fmtQty(assetAvail.toString()) + " " + symbol)
            TvKv(
                if (side == "buy") "Maks. kupno" else "Maks. sprzedaż",
                if (side == "buy") (if (refPrice > 0) fmtQty((usdAvail / refPrice).toString()) else "—") + " " + symbol
                else fmtUsd(assetAvail * refPrice) + " USD",
            )
            if (kind == "market" && est != null) TvKv("Szac. średnia cena", fmtPx(est.avg) + " USD")
            TvKv(if (kind == "market") "Szac. wartość" else "Wartość", if (estimate > 0) fmtUsd(estimate) + " USD" else "—")
            (blocking ?: warning)?.let {
                Text(it, color = if (blocking != null) Tv.Down else Tv.Gold, fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Button(
                onClick = {
                    if (busy) return@Button
                    busy = true
                    scope.launch {
                        try {
                            val body = JSONObject().put("symbol", symbol).put("side", side)
                                .put("order_type", kind).put("quantity", qty.trim().replace(',', '.'))
                            if (kind == "limit") body.put("price", price.trim().replace(',', '.'))
                            val response = Api.post("orders", body)
                            result = orderResult(response, symbol)
                            qty = ""; total = ""; pctSel = 0
                            store.refreshAll()
                            store.refreshTrades(force = true)
                        } catch (error: Exception) {
                            result = (error.message ?: "Błąd zlecenia") to Tv.Down
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && qtyNum > 0 && blocking == null,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(42.dp),
                shape = RoundedCornerShape(6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = sideColor, disabledContainerColor = sideColor.copy(alpha = 0.35f)),
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                Text(
                    (if (side == "buy") "Kup " else "Sprzedaj ") + symbol,
                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                )
            }
            result?.let { (text, color) ->
                Text(text, color = color, fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 6.dp))
            }
            }
}

@Composable
fun TvTradeTab(store: Store, scope: CoroutineScope, onChart: () -> Unit = {}) {
    var side by remember { mutableStateOf(store.tradeSide) }
    LaunchedEffect(store.tradeSide) { side = store.tradeSide }
    var pick by remember { mutableStateOf<PricePick?>(null) }
    var pickId by remember { mutableIntStateOf(0) }
    var bottom by remember { mutableIntStateOf(0) }
    var showPicker by remember { mutableStateOf(false) }

    val symbol = store.selected
    val pct = changePct(store, symbol)
    val symbolRow = store.portfolio.firstOrNull { it.optString("symbol") == symbol }
    val usdRow = store.portfolio.firstOrNull { it.optString("symbol") == "USD" }
    val openOrders = store.orders.filter(::isOpen)
    val last = store.lastPrice.toDoubleOrNull() ?: 0.0
    LazyColumn(Modifier.fillMaxSize().background(Tv.Bg), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clickable { showPicker = true }, verticalAlignment = Alignment.CenterVertically) {
                    Text("$symbol/USD", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Icon(Icons.Outlined.KeyboardArrowDown, null, tint = Tv.Muted, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.padding(start = 8.dp)) {
                    // Jak w TradingView: ostatnia cena, a pod nią zmiana 24h w USD i w procentach.
                    Text(fmtPx(store.lastPrice), color = when { pct == null -> Color.White; pct >= 0 -> Tv.Up; else -> Tv.Down },
                        fontSize = 14.sp, fontFamily = Mono, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    val abs24 = if (pct != null && last > 0) last - last / (1 + pct / 100) else 0.0
                    Text(fmtSigned(abs24) + " (" + (pct?.let { fmtPct(it) } ?: fmtPct(0.0)) + ")",
                        color = when { pct == null -> Tv.Muted; pct >= 0 -> Tv.Up; else -> Tv.Down }, fontSize = 11.sp, maxLines = 1)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onChart) { Icon(Icons.Outlined.ShowChart, "Wykres", tint = Tv.Light) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OrderForm(store, scope, side, { side = it; store.tradeSide = it }, pick, Modifier.weight(0.56f))
                // ----- księga
                OrderBookColumn(store, 7, Modifier.weight(0.44f)) { picked -> pick = PricePick(picked, ++pickId) }
            }
        }
        item {
            Column {
                Spacer(Modifier.height(6.dp))
                HorizontalDivider(color = Tv.Line, thickness = 6.dp)
                TvTabs(
                    listOf(I18n.tr("Otwarte zlecenia ({})").replace("{}", openOrders.size.toString()), "Pozycja", "Historia zleceń", "Moje transakcje", "Transakcje rynku"),
                    bottom, { bottom = it }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
            }
        }
        when (bottom) {
            0 -> {
                if (openOrders.isEmpty()) item { EmptyState("Brak otwartych zleceń", "Zlecenia limit czekają tutaj, dopóki ktoś ich nie dopasuje.") }
                items(openOrders, key = { it.optInt("id") }) { order -> OrderRow(order, store, scope) }
            }
            1 -> item { PositionPanel(store, symbol, usdRow, symbolRow) }
            2 -> {
                val history = store.orders.filterNot(::isOpen)
                if (history.isEmpty()) item { EmptyState("Brak historii", "Tu pojawią się wykonane i anulowane zlecenia.") }
                items(history.take(50), key = { "h" + it.optInt("id") }) { order -> OrderHistoryRow(order) }
            }
            3 -> {
                if (store.myTrades.isEmpty()) item { EmptyState("Brak transakcji", "Tu pojawią się Twoje wykonane kupna i sprzedaże.") }
                else item { MyTradesHeader() }
                items(store.myTrades.take(60), key = { "t" + it.optInt("id") }) { t -> MyTradeRow(t) }
            }
            else -> {
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text("Cena (USD)", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        Text("Ilość", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
                        Text("Czas", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
                    }
                }
                if (store.trades.isEmpty()) item { EmptyState("Brak transakcji", "Pojawią się po pierwszym dopasowaniu zleceń.") }
                items(store.trades.take(30).size) { idx -> TradeLine(store.trades, idx) }
            }
        }
    }

    if (showPicker) {
        InstrumentPicker(store, onDismiss = { showPicker = false })
    }
}

/** Pozycja w wybranym aktywie: ilość, średnia cena zakupu, wartość i wynik – jak panel pozycji u brokera. */
@Composable
private fun PositionPanel(store: Store, symbol: String, usdRow: JSONObject?, row: JSONObject?) {
    val held = (row?.dec("available") ?: 0.0) + (row?.dec("locked") ?: 0.0)
    val last = store.lastPrice.toDoubleOrNull() ?: 0.0
    val pos = store.position(symbol)
    val pnl = unrealized(pos, held, last)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvBadge(symbol, 30.dp)
            Column(Modifier.padding(start = 10.dp).weight(1f)) {
                Text(symbol, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(fmtQty(held.toString()) + " " + symbol, color = Tv.Light, fontSize = 12.sp, fontFamily = Mono)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(fmtUsd(held * last) + " USD", color = Color.White, fontSize = 14.sp, fontFamily = Mono)
                pnl?.let { (v, p) ->
                    Text(fmtSigned(v).let { if (kotlin.math.abs(v) < 0.005) fmtNum(0.0, 2) else it } + " USD (" + fmtPct(p) + ")",
                        color = if (v >= 0) Tv.Up else Tv.Down, fontSize = 12.sp, fontFamily = Mono)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        TvKv("Średnia cena zakupu", pos?.takeIf { it.avgCost > 0 }?.let { fmtPx(it.avgCost) + " USD" } ?: "—")
        TvKv("Ostatnia cena", if (last > 0) fmtPx(last) + " USD" else "—")
        TvKv("W zleceniach", fmtQty((row?.dec("locked") ?: 0.0).toString()) + " " + symbol)
        if (pos != null && pos.realized != 0.0) {
            TvKv("Zrealizowany wynik", fmtSigned(pos.realized) + " USD", if (pos.realized >= 0) Tv.Up else Tv.Down)
        }
        if (pos != null && held > pos.tradedQty + 1e-9) {
            Text("Część pozycji nie pochodzi z zakupów (np. kopalnia, emisja) – wynik liczony tylko dla kupionej części.",
                color = Tv.Muted, fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 4.dp))
        }
        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Tv.Line, thickness = 0.5.dp)
        val usdAvail = usdRow?.dec("available") ?: 0.0
        val usdLocked = usdRow?.dec("locked") ?: 0.0
        TvKv("USD dostępne", fmtUsd(usdAvail))
        TvKv("USD w zleceniach", fmtUsd(usdLocked))
    }
}

/** Zakończone zlecenie: para, strona, typ, cena, wykonana część i status. */
@Composable
private fun OrderHistoryRow(order: JSONObject) {
    val buy = order.optString("side") == "buy"
    val quantity = order.dec("quantity")
    val filled = quantity - order.dec("remaining")
    val status = order.optString("status")
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(order.optString("symbol") + "/USD", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text((if (order.optString("order_type") == "market") "Rynkowe" else "Limit") + " / " + (if (buy) "Kup" else "Sprzedaj"),
                color = if (buy) Tv.Up else Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
            Spacer(Modifier.weight(1f))
            Text(when (status) { "FILLED" -> "Wykonane"; "CANCELLED" -> if (filled > 0) "Częściowo, reszta anulowana" else "Anulowane"; else -> status },
                color = if (status == "FILLED") Tv.Up else Tv.Muted, fontSize = 11.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(order.optString("price").takeIf { it.isNotBlank() && it != "null" }?.let { fmtPx(it) } ?: I18n.tr("rynkowa"),
                color = Tv.Light, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.weight(1f))
            Text(fmtQty(filled.toString()) + " / " + fmtQty(quantity.toString()), color = Tv.Light, fontSize = 12.sp, fontFamily = Mono,
                modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            Text(order.optString("created_at").replace('T', ' ').take(16), color = Tv.Muted, fontSize = 11.sp, fontFamily = Mono,
                modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Tv.Line, thickness = 0.5.dp)
}

@Composable
private fun MyTradesHeader() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Para / strona", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1.1f))
        Text("Cena", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        Text("Ilość", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
        Text("Wartość", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

@Composable
private fun MyTradeRow(t: JSONObject) {
    val buy = t.optString("side") == "buy"
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1.1f)) {
            Text(t.optString("symbol"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(if (buy) "Kupno" else "Sprzedaż", color = if (buy) Tv.Up else Tv.Down, fontSize = 11.sp)
        }
        Text(fmtPx(t.optString("price")), color = Tv.Light, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        Text(fmtQty(t.optString("quantity")), color = Tv.Light, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.weight(0.9f), textAlign = TextAlign.End)
        Text(fmtUsd(t.optString("value").toDoubleOrNull() ?: 0.0), color = Tv.Light, fontSize = 12.sp, fontFamily = Mono,
            modifier = Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

@Composable
fun TradeLine(trades: List<JSONObject>, idx: Int) {
    val t = trades[idx]
    val px = t.dec("price")
    val prev = trades.getOrNull(idx + 1)?.dec("price") ?: px
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)) {
        Text(fmtPx(t.optString("price")), color = if (px >= prev) Tv.Up else Tv.Down, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.weight(1f))
        Text(fmtQty(t.optString("quantity")), color = Tv.Light, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        Text(t.optString("created_at").takeLast(8), color = Tv.Muted, fontSize = 12.sp, fontFamily = Mono, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

/** Arkusz wyboru instrumentu z wyszukiwarką. */
@Composable
fun InstrumentPicker(store: Store, onDismiss: () -> Unit) {
    var q by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Tv.Card) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.8f)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(38.dp).clip(RoundedCornerShape(19.dp)).background(Tv.Chip)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, null, tint = Tv.Muted, modifier = Modifier.size(18.dp))
                Box(Modifier.padding(start = 8.dp).weight(1f)) {
                    if (q.isEmpty()) Text("Szukaj", color = Tv.Muted, fontSize = 14.sp)
                    BasicTextField(q, { q = it }, singleLine = true, textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                        cursorBrush = SolidColor(Tv.Gold), modifier = Modifier.fillMaxWidth())
                }
            }
            LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                items(store.assets.filter { q.isBlank() || it.optString("symbol").contains(q.trim(), true) || it.optString("name").contains(q.trim(), true) },
                    key = { it.optString("symbol") }) { a ->
                    MarketRow(store, a) { onDismiss() }
                }
            }
        }
    }
}

@Composable
fun EmptyState(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(Tv.Card), contentAlignment = Alignment.Center) {
            Text("∅", color = Tv.Muted, fontSize = 20.sp)
        }
        Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        Text(description, color = Tv.Muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun OrderRow(order: JSONObject, store: Store, scope: CoroutineScope) {
    val buy = order.optString("side") == "buy"
    val quantity = order.dec("quantity")
    val remaining = order.dec("remaining")
    val filled = if (quantity > 0) ((quantity - remaining) / quantity).coerceIn(0.0, 1.0) else 0.0
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(order.optString("symbol") + "/USD", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                (if (order.optString("order_type", "limit") == "market") "Rynkowe" else "Limit") + " / " + (if (buy) "Kup" else "Sprzedaj"),
                color = if (buy) Tv.Up else Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                "Anuluj", color = Tv.Light, fontSize = 12.sp,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Tv.Chip).clickable {
                    scope.launch {
                        try {
                            Api.delete("orders/${order.optInt("id")}")
                            store.message = "Anulowano zlecenie"
                            store.refreshAll()
                        } catch (e: Exception) {
                            store.message = e.message ?: "Nie udało się anulować"
                        }
                    }
                }.padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Cena", color = Tv.Muted, fontSize = 11.sp)
                Text(order.optString("price").takeIf { it.isNotBlank() && it != "null" }?.let { fmtPx(it) } ?: "rynkowa",
                    color = Tv.Light, fontSize = 12.sp, fontFamily = Mono)
            }
            Column(Modifier.weight(1f)) {
                Text("Ilość", color = Tv.Muted, fontSize = 11.sp)
                Text(fmtQty(order.optString("quantity")), color = Tv.Light, fontSize = 12.sp, fontFamily = Mono)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text("Wykonano", color = Tv.Muted, fontSize = 11.sp)
                Text("${(filled * 100).toInt()}%", color = Tv.Light, fontSize = 12.sp, fontFamily = Mono)
            }
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Tv.Line, thickness = 0.5.dp)
}

/* ================================================================== PORTFEL */

@Composable
fun TvPortfolioTab(
    store: Store, scope: CoroutineScope,
    onOpen: () -> Unit = {}, onTrade: () -> Unit = {}, onCompanies: () -> Unit = {},
) {
    var tab by remember { mutableIntStateOf(0) }
    var showValues by remember { mutableStateOf(true) }
    var hideSmall by remember { mutableStateOf(false) }

    var cash = 0.0
    var lockedCash = 0.0
    val holdings = mutableListOf<Pair<JSONObject, Double>>()
    store.portfolio.forEach { row ->
        val q = row.dec("available") + row.dec("locked")
        if (row.optString("symbol") == "USD") {
            cash = row.dec("available"); lockedCash = row.dec("locked")
        } else if (q > 0) {
            holdings += row to q * row.optDouble("last_price", 0.0)
        }
    }
    holdings.sortByDescending { it.second }
    val assetsValue = holdings.sumOf { it.second }
    val total = cash + lockedCash + assetsValue
    val open = store.orders.filter(::isOpen)
    val history = store.orders.filterNot(::isOpen)
    fun money(v: Double) = if (showValues) fmtUsd(v) else "••••"
    // Wynik niezrealizowany każdej pozycji (z historii transakcji) i suma dla portfela.
    val pnls = holdings.associate { (row, _) ->
        val sym = row.optString("symbol")
        sym to unrealized(store.position(sym), row.dec("available") + row.dec("locked"), row.optDouble("last_price", 0.0))
    }
    val pnlTotal = pnls.values.filterNotNull().sumOf { it.first }
    val pnlBase = pnls.values.filterNotNull().sumOf { (v, p) -> if (p != 0.0) v / (p / 100) else 0.0 }

    LazyColumn(Modifier.fillMaxSize().background(Tv.Bg), contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Szacowana wartość", color = Tv.Muted, fontSize = 13.sp)
                    Icon(
                        if (showValues) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, "Ukryj kwoty",
                        tint = Tv.Muted, modifier = Modifier.padding(start = 6.dp).size(16.dp).clickable { showValues = !showValues },
                    )
                }
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 4.dp)) {
                    Text(money(total), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, fontFamily = Mono)
                    Text(" USD", color = Tv.Light, fontSize = 14.sp, modifier = Modifier.padding(bottom = 5.dp))
                }
                Text("Gotówka ${money(cash + lockedCash)} · Aktywa ${money(assetsValue)}", color = Tv.Muted, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp))
                if (pnls.values.any { it != null }) {
                    Row(Modifier.padding(top = 2.dp)) {
                        Text("Wynik niezrealizowany ", color = Tv.Muted, fontSize = 12.sp)
                        Text(if (showValues) fmtSigned(pnlTotal) + " USD" + (if (pnlBase > 0) " (" + fmtPct(pnlTotal / pnlBase * 100) + ")" else "") else "••••",
                            color = if (pnlTotal >= 0) Tv.Up else Tv.Down, fontSize = 12.sp, fontFamily = Mono)
                    }
                }
                if (total > 0) {
                    val parts = (listOf("USD" to cash + lockedCash) + holdings.map { it.first.optString("symbol") to it.second })
                        .filter { it.second / total > 0.005 }
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp).height(6.dp).clip(RoundedCornerShape(3.dp))) {
                        parts.forEachIndexed { i, (sym, v) ->
                            Box(Modifier.fillMaxHeight().weight((v / total).toFloat()).background(allocationColor(sym, i)))
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        parts.take(4).forEachIndexed { i, (sym, v) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(allocationColor(sym, i)))
                                Text(" $sym ${fmtNum(v / total * 100, 0, false)}%", color = Tv.Muted, fontSize = 11.sp)
                            }
                        }
                    }
                }
                if (store.accountError.isNotBlank()) Text(store.accountError, color = Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onTrade, modifier = Modifier.weight(1f).height(38.dp), shape = RoundedCornerShape(6.dp)) {
                        Text("Handluj", fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = onCompanies, modifier = Modifier.weight(1f).height(38.dp), shape = RoundedCornerShape(6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Tv.Chip, contentColor = Color.White),
                    ) { Text("Moje firmy", fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        item {
            Column {
                HorizontalDivider(color = Tv.Line, thickness = 6.dp)
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvTabs(listOf("Aktywa", "Zlecenia (${open.size})", "Historia"), tab, { tab = it }, Modifier.weight(1f))
                    if (tab == 0) {
                        Row(Modifier.clickable { hideSmall = !hideSmall }, verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).clip(RoundedCornerShape(2.dp)).border(1.dp, Tv.Muted, RoundedCornerShape(2.dp))
                                .background(if (hideSmall) Tv.Gold else Color.Transparent))
                            Text(" Ukryj < 1 USD", color = Tv.Muted, fontSize = 11.sp)
                        }
                    }
                }
                HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
            }
        }
        when (tab) {
            0 -> {
                item {
                    HoldingRow("USD", "Dolar (gotówka)", cash + lockedCash, cash + lockedCash, lockedCash, null, showValues) {}
                }
                val shown = holdings.filter { !hideSmall || it.second >= 1.0 }
                if (shown.isEmpty()) item { EmptyState("Brak aktywów", "Kup pierwszy instrument w zakładce Handel.") }
                items(shown, key = { it.first.optString("symbol") }) { (row, value) ->
                    val symbol = row.optString("symbol")
                    val name = displayName(store.assets.firstOrNull { it.optString("symbol") == symbol }?.optString("name", symbol) ?: symbol)
                    HoldingRow(symbol, name, row.dec("available") + row.dec("locked"), value, row.dec("locked"),
                        changePct(store, symbol), showValues, pnls[symbol],
                        store.position(symbol)?.avgCost?.takeIf { it > 0 }) { store.selected = symbol; onOpen() }
                }
            }
            1 -> {
                if (open.isEmpty()) item { EmptyState("Brak aktywnych zleceń", "Zlecenia limit są tu, dopóki nie zostaną wykonane lub anulowane.") }
                items(open, key = { it.optInt("id") }) { order -> OrderRow(order, store, scope) }
            }
            else -> {
                if (history.isEmpty()) item { EmptyState("Brak historii", "Wykonane i anulowane zlecenia pojawią się tutaj.") }
                items(history.take(100), key = { it.optInt("id") }) { order ->
                    val buy = order.optString("side") == "buy"
                    val status = order.optString("status")
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row {
                                Text(order.optString("symbol") + "/USD", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(if (buy) "  Kup" else "  Sprzedaj", color = if (buy) Tv.Up else Tv.Down, fontSize = 12.sp)
                            }
                            Text(order.optString("created_at").replace('T', ' ').take(19), color = Tv.Muted, fontSize = 11.sp)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                when (status) { "FILLED" -> "Wykonane"; "CANCELLED" -> "Anulowane"; else -> status },
                                color = if (status == "FILLED") Tv.Light else Tv.Muted, fontSize = 12.sp,
                            )
                            Text(fmtQty(order.optString("quantity")) + " @ " +
                                (order.optString("price").takeUnless { it.isBlank() || it == "null" }?.let { fmtPx(it) } ?: "rynek"),
                                color = Tv.Muted, fontSize = 11.sp, fontFamily = Mono)
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Tv.Line, thickness = 0.5.dp)
                }
            }
        }
    }
}

private val Allocation = listOf(Tv.Gold, Color(0xFF2962FF), Color(0xFF0ECB81), Color(0xFFB45CFF), Color(0xFF26C6DA), Color(0xFFE8833A))
private fun allocationColor(symbol: String, i: Int) = if (symbol == "USD") Color(0xFF5E6673) else Allocation[i % Allocation.size]

@Composable
private fun HoldingRow(symbol: String, name: String, qty: Double, value: Double, locked: Double, pct: Double?, visible: Boolean,
                       pnl: Pair<Double, Double>? = null, avgCost: Double? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        TvBadge(symbol, 32.dp)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(symbol, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(name, color = Tv.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (avgCost != null && visible) Text(I18n.tr("śr. cena {}").replace("{}", fmtPx(avgCost)), color = Tv.Muted, fontSize = 11.sp, fontFamily = Mono)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(if (!visible) "••••" else if (symbol == "USD") fmtUsd(qty) else fmtQty(qty.toString()),
                color = Color.White, fontSize = 14.sp, fontFamily = Mono)
            Row {
                if (pct != null) Text(fmtPct(pct) + "  ", color = if (pct >= 0) Tv.Up else Tv.Down, fontSize = 11.sp)
                Text(if (visible) "≈ ${fmtUsd(value)} USD" else "≈ ••••", color = Tv.Muted, fontSize = 11.sp)
            }
            if (pnl != null && visible) {
                Text(fmtSigned(pnl.first) + " (" + fmtPct(pnl.second) + ")", color = if (pnl.first >= 0) Tv.Up else Tv.Down,
                    fontSize = 11.sp, fontFamily = Mono)
            }
            if (locked > 0 && visible) Text("w zleceniach ${if (symbol == "USD") fmtUsd(locked) else fmtQty(locked.toString())}", color = Tv.Muted, fontSize = 10.sp)
        }
    }
}

/* ================================================================== USTAWIENIA */

@Composable
private fun SettingsRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp)
            Text(subtitle, color = Tv.Muted, fontSize = 12.sp)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Tv.Muted)
    }
}

@Composable
fun TvMenuTab(store: Store, scope: CoroutineScope, onEconomy: () -> Unit = {}, onOpen: (String) -> Unit = {}) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var offline by remember { mutableStateOf(Api.offline) }
    var password by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    var ownerCode by remember { mutableStateOf("") }
    var devTaps by remember { mutableIntStateOf(0) }
    var devMode by remember { mutableStateOf(UiPrefs.flag(ctx, "dev_mode")) }
    var manualServer by remember { mutableStateOf(Api.manualServer) }
    var key by remember { mutableStateOf(Api.apiKey) }
    var username by remember { mutableStateOf("") }
    val openCount = store.orders.count(::isOpen)

    Column(
        Modifier.fillMaxSize().background(Tv.Bg).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(Tv.Chip), contentAlignment = Alignment.Center) {
                Text((store.username.firstOrNull() ?: 'V').uppercase(), color = Tv.Gold, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.padding(start = 12.dp)) {
                Text(store.username.ifBlank { if (offline) "Gracz offline" else "Gracz online" }, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(if (offline) "Symulacja z botami na telefonie" else "Wspólny rynek na serwerze", color = Tv.Muted, fontSize = 12.sp)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            listOf(
                "Aktywa" to store.portfolio.count { it.optString("symbol") != "USD" && (it.dec("available") + it.dec("locked")) > 0 },
                "Otwarte zlecenia" to openCount,
                "Instrumenty" to store.assets.size,
            ).forEach { (label, v) ->
                Column(Modifier.weight(1f)) {
                    Text("$v", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(label, color = Tv.Muted, fontSize = 12.sp)
                }
            }
        }
        HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
        Column {
            Text("Tryb rynku", color = Tv.Muted, fontSize = 12.sp)
            Row(Modifier.padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).background(Tv.Card).padding(3.dp)) {
                Pill("Offline · boty", offline) {
                    Api.setOffline(true); offline = true
                    store.message = "Włączono rynek offline"
                    scope.launch { store.refreshAll() }
                }
                Pill("Online · serwer", !offline) {
                    Api.setOffline(false); offline = false
                    store.message = "Wybrano serwer online"
                    reconnectServer(store, scope)
                }
            }
            Text(
                if (offline) "Rynek, boty i gospodarka działają lokalnie na telefonie. Gracz i boty używają tego samego silnika dopasowania zleceń."
                else "Wspólny rynek na serwerze. Aplikacja sama znajduje serwer – nic nie trzeba wpisywać.",
                color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (offline && Api.offlineSaveProblem.isNotBlank()) Text(Api.offlineSaveProblem, color = Tv.Gold, fontSize = 12.sp)
        if (!offline && Api.sessionLost && !Api.loggedIn)
            Text("Zapisane logowanie wygasło na tym telefonie – zaloguj się ponownie.", color = Tv.Gold, fontSize = 12.sp)
        if (offline) {
            // Zapisy offline: każdy slot to osobna gra (online jest jedna – na serwerze).
            var slot by remember { mutableStateOf(Api.offlineSlot) }
            val slots = remember(slot) { Api.offlineSlots() }
            Text("Zapis gry offline", color = Tv.Muted, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                slots.forEach { (n, at) ->
                    Pill(if (at == null) "Slot $n · pusty" else "Slot $n", n == slot) {
                        if (n != slot) {
                            Api.switchOfflineSlot(n); slot = n
                            store.message = if (at == null) "Slot $n: nowa gra offline" else "Wczytano grę ze slotu $n"
                            scope.launch { store.refreshAll() }
                        }
                    }
                }
            }
            slots.firstOrNull { it.first == slot }?.second?.let { at ->
                Text("Ostatni zapis: " + java.text.SimpleDateFormat("d.MM.yyyy HH:mm", java.util.Locale("pl")).format(java.util.Date(at)),
                    color = Tv.Muted, fontSize = 12.sp)
            }
            OutlinedButton(onClick = {
                Api.resetOffline()
                store.message = "Utworzono nową symulację offline w slocie ${Api.offlineSlot}"
                scope.launch { store.refreshAll() }
            }, shape = RoundedCornerShape(6.dp)) { Text("Zacznij ten slot od nowa") }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ServerConnection(store, scope, manualServer)
                if (Api.loggedIn) {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Zalogowano jako ${store.username.ifBlank { "…" }}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(when (store.role) { "owner" -> "Właściciel serwera"; "admin" -> "Administrator"; "developer" -> "Developer"; else -> "Gracz" },
                                color = if (store.role != "player") Tv.Gold else Tv.Muted, fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = {
                            Api.logout(); key = ""; store.username = ""; store.role = "player"
                            store.message = "Wylogowano"
                        }, shape = RoundedCornerShape(6.dp)) { Text("Wyloguj") }
                    }
                    Text("Wyloguj ze wszystkich urządzeń (nowy klucz)", color = Tv.Down, fontSize = 12.sp,
                        modifier = Modifier.clickable {
                            scope.launch {
                                try {
                                    Api.logoutEverywhere(); key = ""; store.username = ""; store.role = "player"
                                    store.message = "Wylogowano na wszystkich urządzeniach"
                                } catch (error: Exception) {
                                    store.message = "Nie udało się unieważnić klucza – nadal jesteś zalogowany. ${error.message ?: ""}"
                                }
                            }
                        }.padding(vertical = 4.dp))
                    AccountSecurity(store, scope, onLoggedOut = { key = "" })
                    if (store.accountError.isNotBlank()) Text(store.accountError, color = Tv.Down, fontSize = 12.sp)
                    if (Api.keyNotPersisted) Text("Telefon nie pozwala bezpiecznie zapisać klucza – po zamknięciu aplikacji zaloguj się ponownie.",
                        color = Tv.Gold, fontSize = 12.sp)
                } else {
                    TvInput("Nazwa gracza", username, { username = it })
                    TvInput("Hasło", password, { password = it }, secret = true, placeholder = "min. 8 znaków, litery i cyfry")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            scope.launch {
                                try {
                                    Api.ensureServer()
                                    Api.save(Api.baseUrl, "")
                                    val r = Api.login(username, password, ownerCode)
                                    key = Api.apiKey; password = ""
                                    store.message = if (r.optBoolean("must_change_password"))
                                        "Zalogowano kodem resetu – ustaw teraz własne hasło poniżej (Bezpieczeństwo konta)"
                                    else "Witaj ponownie, ${r.optString("username")}!"
                                    Api.connect(store.selected); store.refreshAll()
                                } catch (error: Exception) { store.message = error.message ?: "Logowanie nie powiodło się" }
                            }
                        }, shape = RoundedCornerShape(6.dp)) { Text("Zaloguj") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                try {
                                    Api.ensureServer()
                                    Api.save(Api.baseUrl, "")
                                    val r = Api.registerAccount(username, password, ownerCode)
                                    key = Api.apiKey; password = ""
                                    store.message = if (r.optString("role") == "owner") "Konto utworzone – jesteś właścicielem serwera"
                                        else "Konto utworzone. Na start masz ${r.optString("starting_usd")} USD"
                                    Api.connect(store.selected); store.refreshAll()
                                } catch (error: Exception) { store.message = error.message ?: "Rejestracja nie powiodła się" }
                            }
                        }, shape = RoundedCornerShape(6.dp)) { Text("Załóż konto") }
                    }
                    Text("Role (administrator, developer) nadaje tylko właściciel serwera.", color = Tv.Muted, fontSize = 11.sp)
                }
                Text(if (showAdvanced) "Ukryj zaawansowane" else "Zaawansowane (własny adres, klucz API)", color = Tv.Muted, fontSize = 12.sp,
                    modifier = Modifier.clickable { showAdvanced = !showAdvanced })
                if (showAdvanced) {
                    ManualServerControls(store, scope, manualServer) { manualServer = it }
                    if (!Api.loggedIn) TvInput("Kod właściciela (z konsoli serwera)", ownerCode, { ownerCode = it }, secret = true)
                    TvInput("Klucz API", key, { key = it }, secret = true)
                    Button(onClick = { Api.save(Api.baseUrl, key); Api.connect(store.selected); scope.launch { store.refreshAll() } },
                        shape = RoundedCornerShape(6.dp)) { Text("Zapisz klucz") }
                }
            }
        }
        if (store.message.isNotBlank()) Text(store.message, color = Tv.Muted, fontSize = 12.sp)
        HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
        SettingsRow("Profil", "Twój portfel, ranking i samouczek") { onOpen("profile") }
        SettingsRow("Czat graczy", "Kanały: ogólny, handel, kopalnie") { onOpen("chat") }
        SettingsRow("Studio gier i animacji", "Gry, filmy, Glitch i Zanimation") { onOpen("studio") }
        SettingsRow("Silnik gier VX", "Pisz gry 2D/3D w języku VX (jak Python) i uruchamiaj od razu") { onOpen("vx") }
        SettingsRow("Powiadomienia", if (store.unread > 0) "${store.unread} nowych" else "Ogłoszenia i zdarzenia") { onOpen("notifications") }
        SettingsRow("Co nowego", "Wersja $APP_VERSION i lista zmian") { onOpen("changelog") }
        SettingsRow("Obejrzyj wprowadzenie", "Animacja powitalna z muzyką") { onOpen("intro") }
        // Język interfejsu: jak w telefonie, polski albo angielski (zmiana od razu, bez restartu).
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Text("Język / Language", color = Color.White, fontSize = 14.sp, translate = false)
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("system" to (if (I18n.english) "Phone" else "Jak w telefonie"), "pl" to "Polski", "en" to "English").forEach { (code, label) ->
                    val sel = I18n.choice == code
                    Text(label, color = if (sel) Color(0xFF14171C) else Tv.Light, fontSize = 13.sp, translate = false,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (sel) Tv.Gold else Tv.Chip)
                            .clickable { I18n.set(ctx, code) }.padding(horizontal = 12.dp, vertical = 7.dp))
                }
            }
        }
        var startSound by remember { mutableStateOf(IntroSound.enabled(ctx)) }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Muzyka i dźwięk startu", color = Color.White, fontSize = 14.sp)
                Text("Muzyka we wprowadzeniu i krótki dźwięk otwarcia (milczą, gdy telefon jest wyciszony)", color = Tv.Muted, fontSize = 12.sp)
            }
            Switch(checked = startSound, onCheckedChange = { IntroSound.setEnabled(ctx, it); startSound = it })
        }
        if (store.isAdmin) SettingsRow("Panel administratora", "Gracze, ogłoszenia, ustawienia serwera") { onOpen("admin") }
        if (devMode || Api.isStaff) SettingsRow("Panel diagnostyczny", if (Api.isStaff) "Narzędzia testowe i diagnostyka" else "Informacje o aplikacji") { onOpen("dev") }
        SettingsRow("Gospodarka serwera", "Regiony, gospodarstwa, księgowość (tryb online)", onEconomy)
        Text("VirtualExchange $APP_VERSION" + if (devMode) " · diagnostyka" else "", color = Tv.Muted, fontSize = 12.sp,
            modifier = Modifier.clickable {
                devTaps++
                if (devTaps >= 7 && !devMode) { UiPrefs.set(ctx, "dev_mode"); devMode = true; store.message = "Włączono panel diagnostyczny" }
            }.padding(vertical = 6.dp))
        Spacer(Modifier.height(16.dp))
    }
}


/** Zmiana hasła, prywatność portfela i usunięcie konta – każda operacja sprawdzana przez serwer. */
@Composable
private fun AccountSecurity(store: Store, scope: CoroutineScope, onLoggedOut: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var oldPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var hide by remember { mutableStateOf<Boolean?>(null) }
    var deletePw by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(store.username) {
        if (store.username.isNotBlank()) {
            hide = try { Api.getObject("profile/${store.username}", auth = true).optBoolean("hide_portfolio") }
            catch (e: Exception) { info = "Nie udało się wczytać ustawienia prywatności: ${e.message ?: "błąd"}"; null }
        }
    }
    Text(if (open) "Bezpieczeństwo konta ▲" else "Bezpieczeństwo konta ▼", color = Tv.Blue, fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { open = !open }.padding(vertical = 4.dp))
    if (!open) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Zmiana hasła", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        TvInput("Obecne hasło (albo kod resetu)", oldPw, { oldPw = it }, secret = true)
        TvInput("Nowe hasło", newPw, { newPw = it }, secret = true, placeholder = "min. 8 znaków, litery i cyfry")
        Button(enabled = !busy && oldPw.isNotBlank() && newPw.isNotBlank(), onClick = {
            busy = true
            scope.launch {
                info = try {
                    Api.changePassword(oldPw, newPw); oldPw = ""; newPw = ""
                    "Hasło zmienione. Inne urządzenia zostały wylogowane."
                } catch (error: Exception) { error.message ?: "Nie udało się zmienić hasła" }
                busy = false
            }
        }, shape = RoundedCornerShape(6.dp)) { Text("Zmień hasło") }

        HorizontalDivider(color = Tv.Line)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Ukryj mój portfel", color = Color.White, fontSize = 14.sp)
                Text("Inni nie zobaczą twoich aktywów, majątku ani kopalni; znikasz z rankingu.", color = Tv.Muted, fontSize = 12.sp)
            }
            Switch(checked = hide == true, enabled = !busy && hide != null, onCheckedChange = { v ->
                busy = true
                scope.launch {
                    info = try { Api.setPrivacy(v); hide = v; if (v) "Portfel ukryty" else "Portfel znów publiczny" }
                    catch (error: Exception) { error.message ?: "Nie udało się zapisać prywatności" }
                    busy = false
                }
            })
        }

        HorizontalDivider(color = Tv.Line)
        Text("Usuń konto", color = Tv.Down, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text("Nieodwracalne: zlecenia zostaną anulowane, kopalnia zamknięta, nazwa zwolniona. Prywatne firmy zostaną zlikwidowane " +
            "(gotówka wraca do gospodarki), spółki giełdowe działają dalej dla akcjonariuszy. Historia transakcji zostaje na wykresach bez twojej nazwy.",
            color = Tv.Muted, fontSize = 12.sp)
        if (!confirmDelete) {
            OutlinedButton(onClick = { confirmDelete = true }, shape = RoundedCornerShape(6.dp)) { Text("Usuń konto…", color = Tv.Down) }
        } else {
            TvInput("Potwierdź hasłem", deletePw, { deletePw = it }, secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy && deletePw.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Tv.Down), onClick = {
                    busy = true
                    scope.launch {
                        try {
                            Api.deleteAccount(deletePw)
                            store.username = ""; store.role = "player"; onLoggedOut()
                            store.message = "Konto usunięte"
                        } catch (error: Exception) { info = error.message ?: "Nie udało się usunąć konta" }
                        deletePw = ""; busy = false
                    }
                }, shape = RoundedCornerShape(6.dp)) { Text("Usuń na zawsze") }
                OutlinedButton(onClick = { confirmDelete = false; deletePw = "" }, shape = RoundedCornerShape(6.dp)) { Text("Anuluj") }
            }
        }
        if (info.isNotBlank()) Text(info, color = Tv.Gold, fontSize = 12.sp)
    }
}
