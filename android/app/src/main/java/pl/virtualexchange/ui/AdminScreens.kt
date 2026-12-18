package pl.virtualexchange.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.objects

@Composable
private fun SmallButton(label: String, color: Color = Tv.Light, filled: Boolean = false, onClick: () -> Unit) {
    Text(label, color = if (filled) Color(0xFF14171C) else color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (filled) Tv.Gold else Tv.Chip)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 7.dp))
}

private fun roleName(r: String) = when (r) { "owner" -> "Właściciel"; "admin" -> "Admin"; "developer" -> "Developer"; else -> "Gracz" }

@Composable
private fun SectionTitle(text: String) = Text(text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
    modifier = Modifier.padding(top = 6.dp))

/**
 * Panel administratora serwera (rola admin): statystyki, gracze, ogłoszenia, ustawienia, rynek i kopalnia.
 * Ten sam zakres jest dostępny w przeglądarce pod adresem serwera /admin/panel.
 */
@Composable
fun AdminScreen(store: Store) {
    if (!store.isAdmin) {
        Text("Panel jest dostępny tylko dla administratora serwera.", color = Tv.Muted, modifier = Modifier.padding(16.dp))
        return
    }
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf("") }
    var broadcast by remember { mutableStateOf("") }
    var announcement by remember { mutableStateOf<String?>(null) }
    var timeScale by remember { mutableStateOf<String?>(null) }
    var grantFor by remember { mutableStateOf<Int?>(null) }
    var grantAmount by remember { mutableStateOf("5000") }
    var tab by remember { mutableIntStateOf(0) }

    var loadError by remember { mutableStateOf("") }
    var resetCode by remember { mutableStateOf("") }
    var deleteFor by remember { mutableStateOf<Int?>(null) }
    // Błąd odświeżania i wynik akcji to dwie różne wiadomości – odświeżenie nie może zamazać informacji o porażce akcji.
    suspend fun load() {
        try { data = Api.getObject("admin/overview", auth = true); loadError = "" }
        catch (e: Exception) { loadError = "Nie udało się odświeżyć panelu: ${e.message ?: "błąd"}" }
    }
    fun act(path: String, body: JSONObject, ok: String, onSuccess: (JSONObject) -> Unit = {}) {
        scope.launch {
            try { val r = Api.post(path, body); message = ok; onSuccess(r); load() }
            catch (e: Exception) { message = "Nie wykonano: ${e.message ?: "błąd"}" }
        }
    }
    LaunchedEffect(Unit) { while (true) {
            if (!pl.virtualexchange.data.Api.inForeground) { kotlinx.coroutines.delay(1000); continue }  // w tle bez odpytywania
            load(); delay(10_000) } }
    val d = data ?: run { Text(loadError.ifBlank { "Wczytywanie panelu…" }, color = Tv.Muted, modifier = Modifier.padding(16.dp)); return }
    val stats = d.optJSONObject("stats") ?: JSONObject()
    val settings = d.optJSONObject("settings") ?: JSONObject()
    if (announcement == null) announcement = settings.optString("announcement")
    if (timeScale == null) timeScale = settings.optString("mining_time_scale").ifBlank { d.optDouble("mining_time_scale", 60.0).toInt().toString() }

    Column(Modifier.fillMaxSize().background(Tv.Bg)) {
        TvTabs(listOf("Serwer", "Gracze", "Ustawienia", "Dziennik"), tab, { tab = it }, Modifier.padding(horizontal = 16.dp), big = true)
        if (message.isNotBlank()) Text(message, color = Tv.Gold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        if (loadError.isNotBlank()) Text(loadError, color = Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
        if (resetCode.isNotBlank()) SelectionContainer {
            Text(resetCode, color = Tv.Up, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).clickable { resetCode = "" })
        }
        when (tab) {
            0 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val tiles = listOf(
                    "Gracze" to stats.optInt("players").toString(), "Online 15 min" to stats.optInt("online_15min").toString(),
                    "Transakcje 24 h" to stats.optInt("trades_24h").toString(), "Otwarte zlecenia" to stats.optInt("open_orders").toString(),
                    "Górnicy" to stats.optInt("miners").toString(), "Wiadomości" to stats.optInt("chat_messages").toString(),
                    "Aktywa" to stats.optInt("assets").toString(), "USD w obiegu" to fmtCompact(stats.optDouble("usd_total")),
                    "Firmy (działa)" to "${stats.optInt("companies")} (${stats.optInt("companies_operating")})",
                    "Kasa firm" to fmtCompact(stats.optDouble("companies_cash")),
                )
                if (stats.optString("economy_error").isNotBlank())
                    Text(stats.optString("economy_error") + " – sprawdź log serwera.", color = Tv.Down, fontSize = 13.sp)
                tiles.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { (l, v) ->
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp)) {
                                Text(v, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                                Text(l, color = Tv.Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
                SectionTitle("Ogłoszenie do wszystkich")
                TvInput("", broadcast, { broadcast = it }, placeholder = "np. Restart serwera o 20:00")
                SmallButton("Wyślij powiadomienie i wiadomość na czat", filled = true) {
                    if (broadcast.isNotBlank()) act("admin/broadcast", JSONObject().put("text", broadcast), "Wysłano") { broadcast = "" }
                }
                SectionTitle("Kopalnia")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 6, 24).forEach { h ->
                        SmallButton("+$h h gry") { act("admin/mining/step", JSONObject().put("hours", h), "Przewinięto kopalnię o $h h") }
                    }
                }
                Text("Panel w przeglądarce: ${Api.baseUrl}admin/panel", color = Tv.Muted, fontSize = 12.sp)
            }
            1 -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(d.optJSONArray("players").objects(), key = { it.optInt("id") }) { p ->
                    val id = p.optInt("id")
                    val banned = p.optBoolean("banned")
                    val admin = p.optString("role") in setOf("owner", "admin", "developer")
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Card)
                        .border(1.dp, if (banned) Tv.Down.copy(alpha = 0.6f) else Tv.Line, RoundedCornerShape(12.dp)).padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (admin) Icon(Icons.Outlined.Shield, null, tint = Tv.Gold, modifier = Modifier.size(16.dp))
                            Text(" " + p.optString("username"), color = if (banned) Tv.Down else Color.White, fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), translate = false)
                            Text(fmtCompact(p.optDouble("equity")) + " $", color = Tv.Light, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                        }
                        Text(roleName(p.optString("role")) + " · USD ${fmtUsd(p.optDouble("usd"))}" + (if (banned) " · zablokowany" else "") +
                            (if (p.optLong("muted_until") > System.currentTimeMillis() / 1000) " · wyciszony" else "") +
                            (if (!p.optBoolean("has_password")) " · bez hasła" else ""),
                            color = Tv.Muted, fontSize = 11.sp)
                        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (id != store.userId) SmallButton("USD ±") { grantFor = if (grantFor == id) null else id }
                            SmallButton("Wycisz 1 h") { act("admin/players/$id/mute", JSONObject().put("minutes", 60), "Wyciszono") }
                            SmallButton("Odcisz") { act("admin/players/$id/mute", JSONObject().put("minutes", 0), "Odciszono") }
                            SmallButton(if (banned) "Odblokuj" else "Zablokuj", Tv.Down) {
                                act("admin/players/$id/ban", JSONObject().put("banned", !banned), if (banned) "Odblokowano" else "Zablokowano")
                            }
                        }
                        // Role nadaje wyłącznie właściciel (serwer i tak to sprawdza przy każdym wywołaniu).
                        if (store.isOwner && p.optString("role") != "owner") {
                            Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SmallButton("Wymuś reset hasła") {
                                    act("admin/players/$id/reset_password", JSONObject(), "Wygenerowano kod resetu") { r ->
                                        resetCode = "Kod dla ${r.optString("reset_for")}: ${r.optString("reset_code")} (ważny ${r.optInt("reset_valid_hours", 24)} h, pokazany raz – dotknij, by ukryć)"
                                    }
                                }
                                SmallButton(if (deleteFor == id) "Na pewno usunąć?" else "Usuń konto", Tv.Down, filled = deleteFor == id) {
                                    if (deleteFor == id) { act("admin/players/$id/delete", JSONObject(), "Konto usunięte"); deleteFor = null }
                                    else deleteFor = id
                                }
                            }
                            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Rola:", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterVertically))
                                listOf("player" to "Gracz", "developer" to "Developer", "admin" to "Admin").forEach { (r, label) ->
                                    val current = p.optString("role") == r
                                    SmallButton(label, if (current) Tv.Gold else Tv.Light, filled = current) {
                                        if (!current) act("admin/players/$id/role", JSONObject().put("role", r), "Rola: $label")
                                    }
                                }
                            }
                        }
                        if (grantFor == id) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            TvInput("", grantAmount, { grantAmount = it }, Modifier.weight(1f), keyboard = KeyboardType.Number, suffix = "USD")
                            Spacer(Modifier.width(8.dp))
                            SmallButton("Zatwierdź", filled = true) {
                                act("admin/players/$id/grant", JSONObject().put("amount", grantAmount.replace(',', '.')).put("symbol", "USD"), "Zmieniono saldo")
                                grantFor = null
                            }
                        }
                    }
                }
            }
            2 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(
                    Triple("maintenance", "Przerwa techniczna", "Gracze (oprócz adminów) nie mogą grać"),
                    Triple("bots_paused", "Wstrzymaj boty", "Boty przestają handlować na rynku"),
                    Triple("chat_enabled", "Czat włączony", "Wyłączony czat działa tylko dla adminów"),
                ).forEach { (key, title, sub) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(title, color = Color.White, fontSize = 14.sp)
                            Text(sub, color = Tv.Muted, fontSize = 11.sp)
                        }
                        Switch(checked = settings.optString(key) == "1", onCheckedChange = { on ->
                            act("admin/settings", JSONObject().put(key, if (on) "1" else "0"), "Zapisano")
                        }, colors = SwitchDefaults.colors(checkedTrackColor = Tv.Gold))
                    }
                }
                TvInput("Ogłoszenie na górze ekranu (puste = brak)", announcement ?: "", { announcement = it })
                TvInput("Prędkość czasu kopalni (× czasu rzeczywistego)", timeScale ?: "", { timeScale = it }, keyboard = KeyboardType.Number)
                SmallButton("Zapisz", filled = true) {
                    act("admin/settings", JSONObject().put("announcement", announcement ?: "").put("mining_time_scale", timeScale ?: ""), "Zapisano")
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(d.optJSONArray("log").objects()) { l ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Tv.Card).padding(10.dp)) {
                        Text("${l.optString("admin")} · ${l.optString("action")}", color = Tv.Gold, fontSize = 12.sp)
                        Text(l.optString("details"), color = Tv.Light, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

/**
 * Panel diagnostyczny (7 dotknięć numeru wersji) – tylko lokalny: informacje o aplikacji i ustawienia interfejsu.
 * Narzędzia zmieniające grę (gotówka, czas) pokazuje dopiero rola nadana przez serwer (właściciel/admin/developer);
 * panel nie nadaje żadnych uprawnień ani nie daje dostępu do funkcji serwera.
 */
@Composable
fun DevScreen(store: Store, onArcade: () -> Unit, onAdmin: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    fun run(path: String, body: JSONObject, ok: String) {
        scope.launch {
            message = "Pracuję…"
            try { Api.post(path, body); message = ok; store.refreshAll() } catch (e: Exception) { message = e.message ?: "Błąd" }
        }
    }
    Column(Modifier.fillMaxSize().background(Tv.Bg).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Lokalny panel diagnostyczny. Nie zmienia niczego na serwerze.", color = Tv.Muted, fontSize = 12.sp)
        if (message.isNotBlank()) Text(message, color = Tv.Gold, fontSize = 13.sp)
        if (Api.offline && Api.isStaff) {
            SectionTitle("Gotówka gracza (symulacja offline)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10_000, 100_000, 1_000_000).forEach { a ->
                    SmallButton("+${fmtCompact(a.toDouble())} USD") { run("dev/grant", JSONObject().put("amount", a), "Dodano $a USD") }
                }
            }
            SectionTitle("Czas gry")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 6, 24).forEach { h ->
                    SmallButton("+$h h") { run("dev/advance", JSONObject().put("hours", h), "Przewinięto $h h gry") }
                }
            }
        } else if (Api.offline) {
            Text("Narzędzia testowe (gotówka, czas gry) odblokowuje właściciel serwera, nadając Ci rolę developera.",
                color = Tv.Light, fontSize = 13.sp)
        } else {
            Text("Tryb online: pieniądze i czas zmienia zespół serwera w panelu administratora.", color = Tv.Light, fontSize = 13.sp)
        }
        if (!Api.offline) {
            // Ukryte wejście do panelu administratora: tylko z trybu diagnostycznego i tylko po haśle konta admina.
            SectionTitle("Panel administratora")
            var adminUser by remember { mutableStateOf("") }
            var adminPass by remember { mutableStateOf("") }
            var signedIn by remember { mutableStateOf(Api.adminKey != null) }
            if (signedIn || store.isAdmin) {
                Text(if (Api.adminKey != null) "Zalogowano jako ${if (Api.adminRole == "owner") "właściciel" else "administrator"} (sesja do zamknięcia aplikacji)."
                    else "Twoje konto ma uprawnienia administratora.", color = Tv.Light, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton("Otwórz panel", onClick = onAdmin)
                    if (Api.adminKey != null) SmallButton("Wyloguj admina") { Api.adminLogout(); signedIn = false; message = "Sesja administratora zakończona" }
                }
            } else {
                Text("Zaloguj się kontem właściciela albo admina. Konto gracza na tym telefonie zostaje zalogowane; " +
                    "klucz admina nie jest zapisywany na telefonie.", color = Tv.Muted, fontSize = 12.sp)
                TvInput("Nazwa konta", adminUser, { adminUser = it })
                TvInput("Hasło", adminPass, { adminPass = it }, secret = true)
                SmallButton("Zaloguj do panelu") {
                    scope.launch {
                        message = "Loguję…"
                        try {
                            Api.adminLogin(adminUser, adminPass)
                            adminPass = ""; signedIn = true; message = ""
                            onAdmin()
                        } catch (e: Exception) {
                            adminPass = ""
                            message = e.message ?: "Nie udało się zalogować"
                        }
                    }
                }
            }
        }
        SectionTitle("Interfejs")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton("Pokaż intro przy starcie") {
                ctx.getSharedPreferences("ve_ui", android.content.Context.MODE_PRIVATE).edit().remove("intro_seen_v1").apply()
                message = "Pełne intro pojawi się przy następnym uruchomieniu"
            }
            SmallButton("Zeruj samouczek") {
                val e = ctx.getSharedPreferences("ve_ui", android.content.Context.MODE_PRIVATE).edit()
                TUTORIAL.forEach { e.remove(it.id) }; e.remove("tutorial_hidden").apply()
                message = "Samouczek od nowa"
            }
        }
        SmallButton("Otwórz ukryte gry") { onArcade() }
        SectionTitle("Diagnostyka")
        TvKv("Tryb", if (Api.offline) "offline" else "online")
        TvKv("Serwer", Api.baseUrl)
        TvKv("Gracz", "${store.username} (id ${store.userId})")
        TvKv("Rola z serwera", roleName(Api.knownRole))
        TvKv("Instrumenty", store.assets.size.toString())
        TvKv("Wersja aplikacji", APP_VERSION)
    }
}
