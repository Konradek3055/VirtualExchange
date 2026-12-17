package pl.virtualexchange.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.objects
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ustawienia interfejsu zapisane na telefonie (samouczek, tryb dewelopera). */
object UiPrefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("ve_ui", Context.MODE_PRIVATE)
    fun flag(ctx: Context, key: String) = p(ctx).getBoolean(key, false)
    fun set(ctx: Context, key: String, value: Boolean = true) { p(ctx).edit().putBoolean(key, value).apply() }
}

const val APP_VERSION = "1.0"

private val LOCAL_CHANGELOG = listOf(
    "1.0" to listOf(
        "Silnik gier VX (C++): gry 2D i 3D pisane w języku podobnym do Pythona – cienie, oświetlenie PBR, materiały, cząsteczki, fizyka, pad dotykowy",
        "Edytor kodu z kolorowaniem i przykładami; własny kod gry w projektach studia (wydawany na Glitch)",
        "Studia gier i animacji: zespół, projekty na tygodnie gry, wydawcy z zaliczką, merch i rozwój do wydawcy",
        "Glitch i Zanimation: sklepy z grami i filmami graczy – kup, zagraj, obejrzyj i oceń; 7 gatunków gier z własnym silnikiem",
        "Gry i animacje powstają z projektu, a ich jakość zależy od zespołu (grafika, muzyka, błędy, dopracowanie)",
        "Mniejsze zużycie baterii: w tle aplikacja nie odpytuje serwera",
        "Serwery CPU w kopalni: farma obliczeń (zlecenia firm z terminem) albo hosting (abonamenty)",
        "Procesory i pamięć RAM w gospodarce; hurtownia sprzętu zależy od produkcji Lithovy, Formosy, Nerovii, Coretexu i Memory",
        "Status serwera online na ekranie głównym (włączony, wyłączony, przerwa techniczna) i ogłoszenia właściciela",
        "Informacja o nowej wersji z przyciskiem „Pobierz” (wydania na github.com/Konradek3055/vxgra)",
        "Zakładanie firmy: kraje na zwartej liście z wyszukiwaniem i regionami",
        "Płynniejsza krótka animacja startowa; dotknięcie ją pomija",
        "Bezpieczniejszy serwer online: silniejsze hasła, limity zapytań, ochrona panelu administratora",
    ),
    "0.9" to listOf(
        "Konta z hasłem, czat graczy i powiadomienia",
        "Panel administratora (w aplikacji i w przeglądarce) oraz panel diagnostyczny",
        "Role właściciel / admin / developer nadawane tylko przez właściciela serwera",
        "Klucz konta szyfrowany w telefonie, wylogowanie ze wszystkich urządzeń",
        "Profil gracza, ranking i samouczek z zadaniami",
        "Kopalnia online: wspólne sieci BTC, VXC i KRN",
        "Większe drzewa rozwoju, płynne przesuwanie grafów",
        "Nowe wprowadzenie przy pierwszym uruchomieniu",
        "Firmy, produkcja, badania i IPO działają online; koparki firm kopią we wspólnej sieci",
        "Hurtownia sprzętu z magazynem, dostawami i importem; opisy opłacalności liczone z rynku",
        "Prywatność portfela, zmiana hasła i usuwanie konta",
        "Czytelniejsze listy, zakładki i formularze",
        "Umowy dostaw między firmami graczy",
        "Wprowadzenie z muzyką zgraną ze scenami (powtórzysz je w Ustawieniach), płynniejsze przejścia",
        "Lżejsza i szybsza aplikacja: wydanie zoptymalizowane zamiast wersji debug",
        "Interfejs po polsku i po angielsku (Ustawienia → Język / Language)",
        "Handel: ochrona ceny zleceń rynkowych, wartość w USD, szacowana średnia cena, średnia cena zakupu i wynik pozycji",
        "Handel z wykresu: przyciski z cenami kupna i sprzedaży, panel zlecenia pod wykresem, linie zleceń i pozycji na wykresie",
        "Wersja serwera na Oracle Cloud: HTTPS, usługa systemowa, tryb produkcyjny, kopie zapasowe; ostrzeżenie przed http:// do internetu",
        "Kopalnia online pokazuje tylko dane z serwera – bez szacunków telefonu",
        "Tryb online sam znajduje serwer z listy – po zmianie adresu serwera nie trzeba nic wpisywać; własny adres w Zaawansowanych",
    ),
    "0.8" to listOf(
        "Rynek w czasie rzeczywistym z realistycznymi świecami",
        "Kopalnia kryptowalut, produkcja i giganci gospodarki",
        "Wygląd w stylu TradingView / Binance",
    ),
)

private fun timeLabel(sec: Long): String {
    if (sec <= 0) return ""
    val diff = System.currentTimeMillis() / 1000 - sec
    return when {
        diff < 60 -> "teraz"
        diff < 3600 -> "${diff / 60} min"
        diff < 86400 -> SimpleDateFormat("HH:mm", Locale("pl")).format(Date(sec * 1000))
        else -> SimpleDateFormat("d MMM HH:mm", Locale("pl")).format(Date(sec * 1000))
    }
}

@Composable
private fun OnlineOnly(title: String, text: String) {
    Column(Modifier.fillMaxSize().background(Tv.Bg).padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(text, color = Tv.Muted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
    }
}

/* ---------------------------------------------------------------- czat */

private val CHANNELS = listOf("global" to "Ogólny", "trade" to "Handel", "mining" to "Kopalnie")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(store: Store, onProfile: (String) -> Unit) {
    if (Api.offline || !Api.loggedIn) {
        OnlineOnly("Czat działa online", "Przełącz tryb na online i zaloguj się w Ustawieniach, żeby rozmawiać z innymi graczami.")
        return
    }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var channel by remember { mutableIntStateOf(0) }
    var messages by remember(channel) { mutableStateOf(listOf<JSONObject>()) }
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val key = CHANNELS[channel].first
    suspend fun load() {
        try { messages = Api.getArray("chat?channel=$key", auth = true).objects(); error = "" }
        catch (e: Exception) { error = e.message ?: "Błąd czatu" }
    }
    LaunchedEffect(key) { while (true) { load(); delay(2500) } }
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.size - 1) }
    Column(Modifier.fillMaxSize().background(Tv.Bg).imePadding()) {
        TvTabs(CHANNELS.map { it.second }, channel, { channel = it }, Modifier.padding(horizontal = 16.dp), big = true)
        if (store.announcement.isNotBlank()) {
            Row(Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Gold.copy(alpha = 0.12f)).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Campaign, null, tint = Tv.Gold, modifier = Modifier.size(18.dp))
                Text("  " + store.announcement, color = Tv.Light, fontSize = 12.sp)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (messages.isEmpty()) item { Text("Nikt jeszcze nic nie napisał. Zacznij rozmowę!", color = Tv.Muted, fontSize = 13.sp) }
            items(messages, key = { it.optInt("id") }) { m ->
                val mine = m.optInt("account_id") == store.userId
                val admin = m.optString("role") in setOf("owner", "admin", "developer")
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { onProfile(m.optString("username")) }) {
                        if (admin) Icon(Icons.Outlined.Shield, "Administrator", tint = Tv.Gold, modifier = Modifier.size(12.dp))
                        Text(" " + m.optString("username"), color = if (admin) Tv.Gold else Tv.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, translate = false)
                        Text("  " + timeLabel(m.optLong("created_at")), color = Tv.Muted, fontSize = 10.sp)
                    }
                    Text(m.optString("text"), color = if (mine) Color(0xFF14171C) else Color.White, fontSize = 14.sp, translate = false,
                        modifier = Modifier.padding(top = 2.dp).widthIn(max = 300.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (mine) Tv.Gold else Tv.Card)
                            .combinedClickable(onClick = {}, onLongClick = {
                                if (store.isAdmin) scope.launch {
                                    try { Api.delete("admin/chat/${m.optInt("id")}"); load() }
                                    catch (e: Exception) {
                                        android.widget.Toast.makeText(ctx, I18n.tr("Nie usunięto wiadomości: ${I18n.tr(e.message ?: "błąd serwera")}"),
                                            android.widget.Toast.LENGTH_LONG).show()
                                    }
                                }
                            })
                            .padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
        }
        if (error.isNotBlank()) Text(error, color = Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
        Row(Modifier.fillMaxWidth().background(Tv.Bar).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TvInput("", text, { text = it.take(300) }, Modifier.weight(1f), placeholder = "Napisz na kanale ${CHANNELS[channel].second}…")
            IconButton(onClick = {
                val t = text.trim()
                if (t.isEmpty()) return@IconButton
                scope.launch {
                    try {
                        Api.post("chat", JSONObject().put("channel", key).put("text", t))
                        text = ""; UiPrefs.set(ctx, "task_chat"); load()
                    } catch (e: Exception) { error = e.message ?: "Nie wysłano" }
                }
            }) { Icon(Icons.AutoMirrored.Outlined.Send, "Wyślij", tint = Tv.Gold) }
        }
    }
}

/* ---------------------------------------------------------------- powiadomienia */

@Composable
fun NotificationsScreen(store: Store) {
    var offlineEvents by remember { mutableStateOf(listOf<JSONObject>()) }
    LaunchedEffect(Unit) {
        if (Api.offline) {
            offlineEvents = try { Api.getObject("mining", auth = true).optJSONArray("events").objects() } catch (_: Exception) { emptyList() }
        } else {
            store.refreshNotifications()
            try { Api.post("notifications/read", JSONObject()); store.unread = 0 } catch (_: Exception) { }
        }
    }
    val items = if (Api.offline) offlineEvents.map {
        JSONObject().put("text", it.optString("text")).put("kind", if (it.optString("tone") == "bad") "mining" else "info").put("when", it.optString("t"))
    } else store.notifications
    LazyColumn(Modifier.fillMaxSize().background(Tv.Bg), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (store.announcement.isNotBlank()) item {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Gold.copy(alpha = 0.12f)).padding(12.dp)) {
                Icon(Icons.Outlined.Campaign, null, tint = Tv.Gold)
                Text("  " + store.announcement, color = Color.White, fontSize = 13.sp)
            }
        }
        if (items.isEmpty()) item { Text("Brak powiadomień.", color = Tv.Muted, fontSize = 13.sp) }
        items(items) { n ->
            val kind = n.optString("kind")
            val color = when (kind) { "mining" -> Tv.Down; "admin", "broadcast" -> Tv.Gold; "welcome" -> Tv.Up; else -> Tv.Blue }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Card)
                .border(1.dp, if (n.optBoolean("unread")) color.copy(alpha = 0.6f) else Tv.Line, RoundedCornerShape(12.dp)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(CircleShape).background(color.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                    Icon(when (kind) { "mining" -> Icons.Outlined.Memory; "admin", "broadcast" -> Icons.Outlined.Campaign; else -> Icons.Outlined.NotificationsNone },
                        null, tint = color, modifier = Modifier.size(18.dp))
                }
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(n.optString("text"), color = Color.White, fontSize = 13.sp)
                    Text(n.optString("when").ifBlank { timeLabel(n.optLong("created_at")) }, color = Tv.Muted, fontSize = 11.sp)
                }
            }
        }
    }
}

/* ---------------------------------------------------------------- profil */

@Composable
fun ProfileScreen(store: Store, username: String?) {
    val ctx = LocalContext.current
    var p by remember(username) { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(username) {
        UiPrefs.set(ctx, "task_profile")
        if (Api.offline) return@LaunchedEffect
        val name = username ?: store.username
        p = try { Api.getObject("profile/$name", auth = Api.loggedIn) } catch (e: Exception) { error = e.message ?: ""; null }
    }
    // W trybie offline profil budujemy z portfela.
    // W trybie offline: wartość i największe pozycje liczone z portfela na telefonie.
    val offlineRows = if (Api.offline) store.portfolio.map { row ->
        val q = (row.optString("available").toDoubleOrNull() ?: 0.0) + (row.optString("locked").toDoubleOrNull() ?: 0.0)
        val usd = if (row.optString("symbol") == "USD") q else q * (store.assets.firstOrNull { it.optString("symbol") == row.optString("symbol") }
            ?.optString("last_price")?.toDoubleOrNull() ?: 0.0)
        row.optString("symbol") to usd
    } else emptyList()
    val data = p ?: if (Api.offline) JSONObject().put("username", store.username.ifBlank { "Gracz" }).put("role", "player")
        .put("equity", offlineRows.sumOf { it.second })
        .put("holdings", org.json.JSONArray().also { a ->
            offlineRows.filter { it.first != "USD" && it.second >= 0.01 }.sortedByDescending { it.second }.take(8)
                .forEach { (s, usd) -> a.put(JSONObject().put("symbol", s).put("usd", usd)) }
        }) else null
    if (data == null) {
        Text(if (error.isNotBlank()) error else "Wczytywanie profilu…", color = Tv.Muted, modifier = Modifier.padding(16.dp))
        return
    }
    val name = data.optString("username")
    Column(Modifier.fillMaxSize().background(Tv.Bg).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(64.dp).clip(CircleShape).background(Tv.Gold.copy(alpha = 0.15f)).border(2.dp, Tv.Gold, CircleShape),
                contentAlignment = Alignment.Center) {
                Text(name.take(1).uppercase(), color = Tv.Gold, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.padding(start = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    if (data.optString("role") in setOf("owner", "admin", "developer")) Icon(Icons.Outlined.Shield, data.optString("role"), tint = Tv.Gold,
                        modifier = Modifier.padding(start = 6.dp).size(18.dp))
                }
                Text(if (data.has("rank") && !data.isNull("rank")) "Miejsce ${data.optInt("rank")} z ${data.optInt("players")} graczy"
                    else if (Api.offline) "Symulacja offline" else "", color = Tv.Muted, fontSize = 13.sp)
            }
        }
        TvCard {
            Text("Wartość portfela", color = Tv.Muted, fontSize = 12.sp)
            if (data.isNull("equity")) Text("Gracz ukrył portfel", color = Tv.Muted, fontSize = 18.sp)
            else Text(fmtUsd(data.optDouble("equity")) + " USD", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace)
            if (!Api.offline) Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                listOf("Transakcje" to data.optInt("trades"), "Spółki" to data.optInt("companies"), "Wiadomości" to data.optInt("chat_messages"))
                    .forEach { (l, v) ->
                        Column(Modifier.weight(1f)) {
                            Text("$v", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Text(l, color = Tv.Muted, fontSize = 11.sp)
                        }
                    }
            }
        }
        data.optJSONObject("mining")?.let { m ->
            TvCard {
                Text("Kopalnia", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                TvKv("Urządzenia", m.optInt("devices").toString())
                TvKv("Wydobyto łącznie", fmtUsd(m.optDouble("mined_usd_total")) + " USD")
            }
        }
        val holdings = data.optJSONArray("holdings").objects()
        if (holdings.isNotEmpty()) TvCard {
            Text("Największe pozycje", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            holdings.forEach { h ->
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvBadge(h.optString("symbol"), 30.dp)
                    Text("  " + h.optString("symbol"), color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text(fmtCompact(h.optDouble("usd")) + " $", color = Tv.Light, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
        if (name == store.username || Api.offline) TutorialProgress(store)
    }
}

/* ---------------------------------------------------------------- co nowego */

@Composable
fun ChangelogScreen(store: Store) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().background(Tv.Bg).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VeLogoMark(48.dp, 1f)
            Column(Modifier.padding(start = 12.dp)) {
                Text("VirtualExchange $APP_VERSION", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(if (Api.offline) "Tryb offline" else "Serwer: ${Api.baseUrl}", color = Tv.Muted, fontSize = 12.sp)
            }
        }
        val release = store.update
        if (release != null) UpdateBanner(release, dismissible = false)
        else if (store.latestVersion.isNotBlank() && newer(store.latestVersion, APP_VERSION))
            UpdateBanner(pl.virtualexchange.data.AppRelease(store.latestVersion, pl.virtualexchange.data.UpdateCheck.RELEASES_PAGE, null), dismissible = false)
        LOCAL_CHANGELOG.forEach { (v, items) ->
            TvCard {
                Text("Wersja $v", color = Tv.Gold, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                // Punktor z wcięciem: zawinięty wiersz zaczyna się pod tekstem, a nie pod kropką.
                items.forEach {
                    Row(Modifier.padding(top = 4.dp)) {
                        Text("•", color = Tv.Gold, fontSize = 13.sp, modifier = Modifier.width(16.dp))
                        Text(it, color = Tv.Light, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

/** Pasek „Dostępna nowa wersja”: pobranie APK prosto z wydania w vxgra (Android sam zapyta o instalację). */
@Composable
fun UpdateBanner(release: pl.virtualexchange.data.AppRelease, dismissible: Boolean = true, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var hidden by remember(release.version) { mutableStateOf(dismissible && UiPrefs.flag(ctx, "update_hidden_${release.version}")) }
    if (hidden) return
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Up.copy(alpha = 0.12f)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Dostępna nowa wersja ${release.version}", color = Tv.Up, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            if (dismissible) Text("Później", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.clickable {
                UiPrefs.set(ctx, "update_hidden_${release.version}"); hidden = true
            }.padding(4.dp))
        }
        Text("Masz wersję $APP_VERSION. Nowa instaluje się na obecną – postęp i konto zostają.", color = Tv.Light, fontSize = 12.sp)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.apk ?: release.page))) }
            }, colors = ButtonDefaults.buttonColors(containerColor = Tv.Up)) { Text("Pobierz", color = Color.Black) }
            if (release.apk != null) OutlinedButton(onClick = {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.page))) }
            }) { Text("Co nowego") }
        }
    }
}

fun newer(a: String, b: String): Boolean {
    val x = a.split('.').map { it.toIntOrNull() ?: 0 }
    val y = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}
