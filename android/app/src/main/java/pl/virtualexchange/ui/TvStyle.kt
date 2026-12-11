package pl.virtualexchange.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Factory
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs

/** System wizualny VirtualExchange w stylu OKX / Binance / TradingView. */
object Tv {
    val Bg = Color(0xFF0B0E11)
    val Bar = Color(0xFF12161C)
    val Card = Color(0xFF161A1E)
    val Chip = Color(0xFF1E2329)
    val Line = Color(0xFF2B3139)
    val Muted = Color(0xFF848E9C)
    val Up = Color(0xFF0ECB81)
    val Down = Color(0xFFF6465D)
    val Blue = Color(0xFF2962FF)
    val Gold = Color(0xFFF0B90B)
    val Light = Color(0xFFEAECEF)
}


/**
 * Zapis liczby w języku interfejsu. Wejście w formacie US („1,234.5”): po polsku separator tysięcy to
 * twarda spacja, a przecinek dziesiętny („1 234,5”); po angielsku zostaje jak jest.
 */
fun localNum(us: String): String =
    if (I18n.english) us else us.replace(',', '\u00A0').replace('.', ',')

/** Liczba z [dec] miejscami i separatorem tysięcy w języku interfejsu. */
fun fmtNum(v: Double, dec: Int, grouping: Boolean = true): String =
    localNum(String.format(Locale.US, if (grouping) "%,.${dec}f" else "%.${dec}f", v))

/** 10 000,00 / 10,000.00 */
fun fmtUsd(v: Double): String = fmtNum(v, 2)

/** Ilość bez zbędnych zer: 4 / 3,9848 / 1 250,5 */
fun fmtQty(s: String): String {
    val v = s.toDoubleOrNull() ?: return s
    val dec = if (abs(v) >= 1) 4 else 8
    return localNum(String.format(Locale.US, "%,.${dec}f", v).trimEnd('0').trimEnd('.'))
}

/** +0,35% / −0,35% (prawdziwy minus jak w TradingView). */
fun fmtPct(v: Double): String =
    (if (v > 0) "+" else if (v < 0) "−" else "") + fmtNum(abs(v), 2, grouping = false) + "%"

/** Zmiana ceny ze znakiem, jak w nagłówku TradingView: +1 234,56 / −0,0012. */
fun fmtSigned(v: Double): String = (if (v > 0) "+" else if (v < 0) "−" else "") + (if (v == 0.0) fmtNum(0.0, 2) else fmtPx(abs(v)))

/** Zmiana ceny bez znaku; zero to "0,00" (a nie kreska). */
fun fmtDelta(v: Double): String = if (v == 0.0) fmtNum(0.0, 2) else fmtPx(abs(v))

/** 1,2 tys. / 3,4 mln / 5,6 mld (po angielsku 1.2K / 3.4M / 5.6B) */
fun fmtCompact(v: Double): String {
    val a = abs(v)
    val en = I18n.english
    val (n, suffix) = when {
        a >= 1e9 -> v / 1e9 to (if (en) "B" else " mld")
        a >= 1e6 -> v / 1e6 to (if (en) "M" else " mln")
        a >= 1e3 -> v / 1e3 to (if (en) "K" else " tys.")
        else -> v to ""
    }
    return fmtNum(n, if (suffix.isEmpty()) 2 else 1, grouping = false) + suffix
}

/** Polskie nazwy towarów z gospodarki (dane rynku towarowego zawierają tylko identyfikatory). */
fun goodLabel(id: String): String = when (id) {
    "energy" -> "Energia"
    "ore" -> "Ruda żelaza"
    "oil" -> "Ropa"
    "silicon" -> "Krzem"
    "grain" -> "Zboże"
    "steel" -> "Stal"
    "chips" -> "Chipy"
    "litho" -> "Litografy"
    "wafers" -> "Wafle 3 nm"
    "fuel" -> "Paliwo"
    "food" -> "Żywność"
    "electronics" -> "Elektronika"
    "machines" -> "Maszyny"
    "gpu" -> "Akceleratory AI"
    else -> id
}

/** Zmiana 24h z danych rynku; null, gdy nie było transakcji. */
fun changePct(store: Store, symbol: String): Double? {
    val s = store.stats.optJSONObject(symbol) ?: return null
    return if (s.optInt("trades") > 0) s.optDouble("change_pct") else null
}

fun volume24(store: Store, symbol: String): Double =
    store.stats.optJSONObject(symbol)?.optString("volume_usd")?.toDoubleOrNull() ?: 0.0

/** Liczba bez zbędnych zer, z kropką (do pól formularza). */
fun plainNum(s: String): String = s.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: ""

fun category(symbol: String, community: Boolean = false): String = when {
    community -> "Spółki"
    symbol == "BTC" || symbol == "ETH" -> "Krypto"
    else -> "Akcje"
}

private val BadgePalette = listOf(
    Color(0xFF2962FF), Color(0xFF089981), Color(0xFF9C27B0), Color(0xFFFF9800), Color(0xFF00BCD4), Color(0xFFE91E63),
)

@Composable
fun TvBadge(symbol: String, size: Dp = 44.dp) {
    val color = when (symbol) {
        "BTC" -> Color(0xFFF7931A)
        "ETH" -> Color(0xFF627EEA)
        "NVDA" -> Color(0xFF76B900)
        "AAPL" -> Color(0xFF8E8E93)
        else -> BadgePalette[(symbol.hashCode() and 0x7fffffff) % BadgePalette.size]
    }
    Box(Modifier.size(size).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Text(symbol.take(1), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.42f).sp)
    }
}

/** Segment (np. Limit / Market, tryb rynku): wypełnione tło tylko dla aktywnego. */
@Composable
fun Pill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (selected) Tv.Chip else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) Color.White else Tv.Muted, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

/** Zakładki tekstowe z krótkim podkreśleniem, jak na giełdach (Binance/OKX). */
/** Kropka dziesiętna pokazywana jako przecinek (zamiana 1:1, kursor bez przesunięć). */
object DecimalCommaTransformation : androidx.compose.ui.text.input.VisualTransformation {
    // Po angielsku kropka zostaje; po polsku widać przecinek (wartość w pamięci zawsze z kropką).
    override fun filter(text: androidx.compose.ui.text.AnnotatedString) = androidx.compose.ui.text.input.TransformedText(
        androidx.compose.ui.text.AnnotatedString(if (I18n.english) text.text else text.text.replace('.', ',')),
        androidx.compose.ui.text.input.OffsetMapping.Identity)
}

/** Nazwa do list: bez dopisku „(symulacja)” – w aplikacji wszystko jest symulacją, dopisek tylko zaśmieca wiersze. */
fun displayName(name: String): String = name.removeSuffix(" (symulacja)")

@Composable
fun TvTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, big: Boolean = false) {
    val scroll = rememberScrollState()
    // Położenie zakładek w pasku – wybrana zakładka sama przewija się na ekran (np. ostatnia, ucięta przy krawędzi).
    val lefts = remember(labels.size) { IntArray(labels.size) }
    val widths = remember(labels.size) { IntArray(labels.size) }
    var viewport by remember { mutableIntStateOf(0) }
    val edge = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.roundToPx() }
    LaunchedEffect(selected, viewport) {
        if (selected !in labels.indices || viewport == 0) return@LaunchedEffect
        val left = lefts[selected]
        val right = left + widths[selected]
        val target = when {
            left - edge < scroll.value -> left - edge
            right + edge > scroll.value + viewport -> right + edge - viewport
            else -> null
        }
        if (target != null) scroll.animateScrollTo(target.coerceIn(0, scroll.maxValue))
    }
    // Zakładki, które nie mieszczą się na ekranie, wygaszają się przy prawej krawędzi – widać, że można przewinąć.
    Box(modifier.onSizeChanged { viewport = it.width }) {
    Row(Modifier.horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(if (big) 20.dp else 18.dp)) {
        labels.forEachIndexed { i, label ->
            val sel = i == selected
            val color by androidx.compose.animation.animateColorAsState(if (sel) Color.White else Tv.Muted,
                androidx.compose.animation.core.tween(200), label = "zakładka")
            val bar by androidx.compose.animation.core.animateDpAsState(if (sel) 16.dp else 0.dp,
                androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 600f), label = "podkreślenie")
            Column(
                Modifier.onGloballyPositioned { c ->
                    if (i < lefts.size) { lefts[i] = c.positionInParent().x.toInt(); widths[i] = c.size.width }
                }.clickable { onSelect(i) }.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    label, color = color,
                    fontSize = if (big) 17.sp else 14.sp,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1,
                )
                Box(
                    Modifier.padding(top = 5.dp).width(bar).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Tv.Gold)
                )
            }
        }
    }
    if (scroll.canScrollForward) Box(Modifier.align(Alignment.CenterEnd).width(36.dp).height(if (big) 40.dp else 34.dp)
        .background(Brush.horizontalGradient(listOf(Color.Transparent, Tv.Bg))))
    }
}

/** Dawne zakładki-pigułki; teraz ten sam styl co TvTabs, żeby całe UI było spójne. */
@Composable
fun PillTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    TvTabs(labels, selected, onSelect, modifier)
}

@Composable
fun TvCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Card).padding(14.dp), content = content)
}

/** Kolorowy prostokąt ze zmianą procentową (lista rynków). */
@Composable
fun ChangeChip(pct: Double?, modifier: Modifier = Modifier) {
    val bg = when {
        pct == null -> Tv.Chip
        pct >= 0 -> Tv.Up
        else -> Tv.Down
    }
    Box(
        modifier.widthIn(min = 76.dp).clip(RoundedCornerShape(4.dp)).background(bg).padding(horizontal = 8.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (pct == null) fmtPct(0.0) else fmtPct(pct), color = if (pct == null) Tv.Muted else Color.White,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Para klucz–wartość w panelach informacji. */
@Composable
fun TvKv(label: String, value: String, valueColor: Color = Tv.Light, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f, fill = false))
        Text(value, color = valueColor, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            modifier = Modifier.padding(start = 12.dp))
    }
}

/** Nagłówek sekcji z opcjonalnym linkiem po prawej. */
@Composable
fun TvSection(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (action != null) {
            Text("$action ›", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.clickable(onClick = onAction).padding(4.dp))
        }
    }
}

/** Pasek z cofnięciem dla ekranów nakładanych (instrument, ustawienia, gospodarka). */
@Composable
fun TvBackHeader(title: String, onBack: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().background(Tv.Bg).padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Wstecz", tint = Color.White) }
        Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
        trailing()
    }
}

/** Pole tekstowe: ciemne, wypełnione (bez obramowania), z etykietą nad polem. */
@Composable
fun TvInput(
    label: String, value: String, onChange: (String) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, suffix: String = "",
    keyboard: KeyboardType = KeyboardType.Text, placeholder: String = "", secret: Boolean = false,
) {
    Column(modifier) {
        if (label.isNotEmpty()) Text(label, color = Tv.Muted, fontSize = 12.sp)
        Row(
            Modifier.fillMaxWidth().padding(top = if (label.isNotEmpty()) 4.dp else 0.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = Tv.Muted, fontSize = 14.sp)
                BasicTextField(
                    value, onChange, enabled = enabled, singleLine = true,
                    textStyle = TextStyle(color = if (enabled) Color.White else Tv.Muted, fontSize = 14.sp),
                    cursorBrush = SolidColor(Tv.Gold),
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard),
                    visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
                        else androidx.compose.ui.text.input.VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (suffix.isNotEmpty()) Text(suffix, color = Tv.Muted, fontSize = 12.sp)
        }
    }
}

/** Pole liczbowe ze stepperem − / + (cena i ilość w formularzu zlecenia). */
@Composable
fun TvStepper(value: String, onChange: (String) -> Unit, placeholder: String, onMinus: () -> Unit, onPlus: () -> Unit,
              enabled: Boolean = true, suffix: String = "") {
    Row(
        Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(34.dp).fillMaxHeight().clickable(enabled = enabled, onClick = onMinus), contentAlignment = Alignment.Center) {
            Text("−", color = if (enabled) Color.White else Tv.Muted, fontSize = 18.sp)
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (value.isEmpty()) Text(placeholder, color = Tv.Muted, fontSize = 13.sp, maxLines = 1)
            BasicTextField(
                value, onChange, enabled = enabled, singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                cursorBrush = SolidColor(Tv.Gold),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                // Wyświetlamy polski przecinek; wartość w pamięci zostaje z kropką (tak ją wysyła formularz).
                visualTransformation = DecimalCommaTransformation,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (suffix.isNotEmpty()) Text(suffix, color = Tv.Muted, fontSize = 11.sp)
        Box(Modifier.width(34.dp).fillMaxHeight().clickable(enabled = enabled, onClick = onPlus), contentAlignment = Alignment.Center) {
            Text("+", color = if (enabled) Color.White else Tv.Muted, fontSize = 18.sp)
        }
    }
}

/** Górny pasek ekranu Start: profil, wyszukiwarka i stan połączenia. */
@Composable
fun TvTopBar(status: String, onRefresh: () -> Unit, onMenu: () -> Unit = {}, onSearch: () -> Unit = {},
             unread: Int = 0, onChat: () -> Unit = {}, onBell: () -> Unit = {}) {
    val dot = when {
        status.startsWith("ONLINE") -> Tv.Up
        status.startsWith("BŁĄD") -> Tv.Down
        status.startsWith("OFFLINE") -> Tv.Gold
        else -> Tv.Muted
    }
    Row(
        Modifier.fillMaxWidth().background(Tv.Bg).statusBarsPadding().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(Tv.Chip).clickable(onClick = onMenu),
            contentAlignment = Alignment.Center,
        ) {
            Text("V", color = Tv.Gold, fontWeight = FontWeight.Black, fontSize = 16.sp)
            Box(Modifier.align(Alignment.BottomEnd).size(10.dp).clip(CircleShape).background(Tv.Bg).padding(2.dp).clip(CircleShape).background(dot))
        }
        Row(
            Modifier.padding(start = 10.dp).weight(1f).height(36.dp).clip(RoundedCornerShape(18.dp)).background(Tv.Chip)
                .clickable(onClick = onSearch).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, tint = Tv.Muted, modifier = Modifier.size(18.dp))
            Text("Szukaj: BTC, NRVA, FERR…", color = Tv.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp), maxLines = 1)
        }
        IconButton(onClick = onChat) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.Chat, contentDescription = "Czat", tint = Tv.Light) }
        Box {
            IconButton(onClick = onBell) { Icon(Icons.Outlined.Notifications, contentDescription = "Powiadomienia", tint = Tv.Light) }
            if (unread > 0) Text(if (unread > 9) "9+" else "$unread", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp).clip(CircleShape).background(Tv.Down)
                    .padding(horizontal = 4.dp, vertical = 1.dp))
        }
        IconButton(onClick = onMenu) { Icon(Icons.Outlined.Settings, contentDescription = "Ustawienia", tint = Tv.Light) }
    }
}

/** Dolna nawigacja: pięć sekcji jak w aplikacjach giełdowych. */
@Composable
fun TvBottomBar(tab: Int, onTab: (Int) -> Unit) {
    val items = listOf(
        "Start" to Icons.Outlined.Home,
        "Rynki" to Icons.Outlined.BarChart,
        "Handel" to Icons.Outlined.SwapHoriz,
        "Kopalnia" to Icons.Outlined.Memory,
        "Firmy" to Icons.Outlined.Factory,
        "Portfel" to Icons.Outlined.AccountBalanceWallet,
    )
    Column(Modifier.fillMaxWidth().background(Tv.Bar).navigationBarsPadding()) {
        HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
        // Złota kreska nad wybraną sekcją płynnie przesuwa się między zakładkami.
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(2.dp)) {
            val slot = maxWidth / items.size
            val x by androidx.compose.animation.core.animateDpAsState(slot * tab.coerceIn(0, items.size - 1),
                androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 500f), label = "wskaznik")
            Box(Modifier.offset(x = x + slot * 0.3f).width(slot * 0.4f).fillMaxHeight()
                .clip(RoundedCornerShape(1.dp)).background(Tv.Gold))
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp)) {
            items.forEachIndexed { i, (label, icon) ->
                val sel = tab == i
                val tint by androidx.compose.animation.animateColorAsState(if (sel) Tv.Gold else Tv.Muted,
                    androidx.compose.animation.core.tween(220), label = "ikona")
                val textColor by androidx.compose.animation.animateColorAsState(if (sel) Color.White else Tv.Muted,
                    androidx.compose.animation.core.tween(220), label = "napis")
                val lift by androidx.compose.animation.core.animateFloatAsState(if (sel) 1.08f else 1f,
                    androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 400f), label = "skala")
                Column(
                    Modifier.weight(1f).clickable { onTab(i) }.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(icon, contentDescription = label, tint = tint,
                        modifier = Modifier.size(23.dp).graphicsLayer { scaleX = lift; scaleY = lift })
                    Text(label, color = textColor, fontSize = 10.sp, maxLines = 1,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
    }
}
