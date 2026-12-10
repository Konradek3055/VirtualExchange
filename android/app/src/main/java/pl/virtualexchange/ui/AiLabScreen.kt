package pl.virtualexchange.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.Api

private val AiMono = FontFamily.Monospace
private val SLOTS = listOf("cpu" to "Procesor", "ram" to "Pamięć RAM", "net" to "Sieć", "disk" to "Dyski")
private val ROLE_LABELS = listOf("train" to "Trening", "serve" to "Serwowanie", "off" to "Wyłączony")
private val SEG_LABELS = mapOf("chat" to "Czat", "code" to "Kod", "business" to "Biznes")

private fun JSONArray?.list(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** Liczba parametrów po ludzku: 125 mln, 1,3 mld. */
fun paramsLabel(p: Double): String = when {
    p >= 1e9 -> fmtNum(p / 1e9, if (p >= 1e10) 0 else 1) + " mld"
    else -> fmtNum(p / 1e6, 0) + " mln"
}

private fun tokensLabel(t: Double): String = when {
    t >= 1e12 -> fmtNum(t / 1e12, 1) + " bln"
    t >= 1e9 -> fmtNum(t / 1e9, if (t >= 1e10) 0 else 1) + " mld"
    else -> fmtNum(t / 1e6, 0) + " mln"
}

private fun hoursLabel(h: Double): String = when {
    h.isNaN() -> "—"
    h < 1 -> "${fmtNum(h * 60, 0)} min gry"
    h < 48 -> "${fmtNum(h, 1)} h gry"
    else -> "${fmtNum(h / 24, 1)} dni gry"
}

private fun JSONObject.dbl(key: String): Double = if (isNull(key)) Double.NaN else optDouble(key, Double.NaN)

private val PARAM_PRESETS = listOf(0.05, 0.125, 0.35, 0.76, 1.3, 2.7, 7.0, 13.0, 30.0, 70.0)
private val TOKENS_PER_PARAM = listOf(5, 10, 20, 40, 80)
private val FT_TOKENS = listOf(0.1, 0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0)

/** Wspólny kontekst akcji: wysyła operację do serwera i odświeża widok. */
private class AiActions(val busy: Boolean, val act: (String, JSONObject, String) -> Unit)

/**
 * Serwerownia AI (tylko online). Serwery buduje się z obudowy i części, karty są wspólne z kopalnią.
 * Serwery w roli „trening” liczą pretrening, dostrajanie i badania; w roli „serwowanie” obsługują klientów API
 * i asystenta w firmach gracza. Wszystko liczy serwer gry, także gdy aplikacja jest zamknięta.
 */
@Composable
fun AiLabPanel(store: Store, onFarm: () -> Unit) {
    if (Api.offline) {
        Column(Modifier.padding(16.dp)) {
            EmptyState("Serwerownia AI działa online",
                "Serwery, trening modeli i rynek dostępu do nich liczy serwer gry. Połącz się z serwerem w Ustawieniach.")
        }
        return
    }
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sub by remember { mutableIntStateOf(0) }

    val actions = AiActions(busy) { op, body, ok ->
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    view = Api.post("ai/$op", body)
                    message = ok
                    store.refreshAccount()
                } catch (e: Exception) {
                    message = e.message ?: "Operacja nie powiodła się"
                } finally {
                    busy = false
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            if (Api.offline) {                         // serwerownia AI liczy się na razie tylko na serwerze
                error = "offline"
                view = null                            // bez starego widoku z serwera po przejściu offline
                delay(4000)
                continue
            }
            try {
                view = Api.getObject("ai", auth = true)
                error = ""
            } catch (e: Exception) {
                error = e.message ?: "Nie udało się wczytać serwerowni"
            }
            delay(4000)
        }
    }
    val v = view
    if (v == null) {
        Column(Modifier.padding(16.dp)) {
            if (Api.offline) EmptyState("Serwerownia AI działa na razie tylko online",
                "W grze offline jej jeszcze nie ma – połącz się z serwerem, żeby trenować i udostępniać modele.")
            else if (error.isNotEmpty()) EmptyState("Serwer nie obsługuje jeszcze serwerowni AI",
                "Zaktualizuj serwer – nowa wersja ma serwerownię. ($error)")
            else Text("Wczytywanie serwerowni…", color = Tv.Muted)
        }
        return
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PillTabs(listOf("Serwery", "Trening", "Modele", "Rynek"), sub, { sub = it })
        if (message.isNotBlank()) Text(message, color = Tv.Gold, fontSize = 12.sp)
        when (sub) {
            0 -> ServersTab(v, actions, onFarm)
            1 -> TrainTab(v, actions)
            2 -> ModelsTab(v, actions)
            else -> MarketTab(v)
        }
    }
}

// ------------------------------------------------------------------ Serwery

@Composable
private fun ServersTab(v: JSONObject, a: AiActions, onFarm: () -> Unit) {
    val parts = v.optJSONObject("shop")?.optJSONObject("parts") ?: JSONObject()
    val servers = v.optJSONArray("servers").list()
    DcCard(v, a)
    v.optJSONArray("in_transit").list().takeIf { it.isNotEmpty() }?.let { list ->
        TvCard {
            Text("W drodze", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            list.forEach { Text("${it.optString("name")} · ${hoursLabel(it.dbl("hours"))}", color = Tv.Muted, fontSize = 12.sp) }
        }
    }
    if (servers.isEmpty()) TvCard {
        Text("Nie masz jeszcze serwerów", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text("Zbuduj stację roboczą albo serwer poniżej i włóż do niego karty – kupione tutaj albo przeniesione z magazynu kopalni.",
            color = Tv.Muted, fontSize = 12.sp)
    }
    servers.forEach { ServerCard(it, parts, a) }
    StorageCard(v.optJSONArray("storage_cards").list(), servers, v.optInt("cards_in_rigs"), a, onFarm)
    BuildServerCard(v.optJSONObject("shop")?.optJSONArray("servers").list(), parts, a)
    CardShop(v.optJSONObject("shop")?.optJSONArray("cards").list(), servers, a)
}

@Composable
private fun DcCard(v: JSONObject, a: AiActions) {
    val dc = v.optJSONObject("dc") ?: JSONObject()
    var showLocations by remember { mutableStateOf(false) }
    TvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(dc.optString("name"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { showLocations = !showLocations }) { Text(if (showLocations) "Zwiń" else "Zmień miejsce", fontSize = 12.sp) }
        }
        TvKv("Serwery", "${dc.optInt("servers")} / ${dc.optInt("servers_max")}")
        TvKv("Pobór sprzętu", "${fmtNum(dc.optDouble("it_kw"), 2)} kW / ${fmtNum(dc.optDouble("max_kw"), 0)} kW")
        TvKv("Prąd · PUE", "${fmtNum(dc.optDouble("power_price"), 3)} USD/kWh · ${fmtNum(dc.optDouble("pue"), 2)}")
        TvKv("Koszt godziny", "${fmtUsd(dc.optDouble("bill_hour"))} USD", valueColor = Tv.Gold)
        if (dc.optBoolean("no_power")) Text("Brak środków na prąd – serwery stoją.", color = Tv.Down, fontSize = 12.sp)
        if (showLocations) v.optJSONArray("locations").list().forEach { l ->
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 6.dp))
            Text(l.optString("name"), color = Color.White, fontSize = 13.sp)
            Text("${l.optInt("servers")} serwerów · ${fmtNum(l.optDouble("max_kw"), 0)} kW · ${fmtNum(l.optDouble("power"), 3)} USD/kWh · PUE ${fmtNum(l.optDouble("pue"), 2)}",
                color = Tv.Muted, fontSize = 11.sp)
            Text(l.optString("description"), color = Tv.Muted, fontSize = 11.sp)
            when {
                l.optBoolean("current") -> Text("Tu jesteś", color = Tv.Up, fontSize = 12.sp)
                else -> OutlinedButton(onClick = { a.act("location", JSONObject().put("location", l.optString("id")), "Serwerownia przeniesiona.") },
                    enabled = !a.busy, shape = RoundedCornerShape(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    Text(if (l.optBoolean("owned")) "Przenieś" else "Kup za ${fmtUsd(l.optDouble("price"))} USD i przenieś", fontSize = 12.sp)
                }
            }
            if (l.optDouble("rent_day") > 0) Text("Czynsz ${fmtUsd(l.optDouble("rent_day"))} USD / dobę gry", color = Tv.Muted, fontSize = 11.sp)
        }
    }
}

private fun partName(parts: JSONObject, slot: String, id: String): String =
    parts.optJSONArray(slot).list().firstOrNull { it.optString("id") == id }?.optString("name") ?: id

@Composable
private fun ServerCard(s: JSONObject, parts: JSONObject, a: AiActions) {
    val id = s.optInt("id")
    var edit by remember(id) { mutableStateOf("") }
    var confirmSell by remember(id) { mutableStateOf(false) }
    val status = s.optString("status")
    TvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${s.optString("name")} #$id", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(status, fontSize = 12.sp, color = when (status) {
                    "Trening", "Serwowanie" -> Tv.Up
                    "Wyłączony", "Brak kart" -> Tv.Muted
                    else -> Tv.Down
                })
            }
            Text("${fmtNum(s.optDouble("tflops_eff"), 0)} TFLOPS", color = Tv.Gold, fontSize = 13.sp, fontFamily = AiMono)
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ROLE_LABELS.forEach { (role, label) ->
                Pill(label, s.optString("role") == role) {
                    if (s.optString("role") != role) a.act("role", JSONObject().put("server", id).put("role", role), "Zmieniono rolę serwera.")
                }
            }
        }
        val cards = s.optJSONArray("cards").list()
        TvKv("Karty", "${cards.size} / ${s.optInt("slots")} · ${s.optInt("vram_gb")} GB", modifier = Modifier.padding(top = 6.dp))
        TvKv("RAM · dyski", "${s.optInt("ram_gb")} GB · ${s.optInt("disk_tb")} TB")
        TvKv("Pobór maks.", "${fmtNum(s.optDouble("nameplate_kw"), 2)} kW")
        TvKv("Połączenie kart", if (s.optString("fabric") == "nvlink") "NVLink (prawie liniowo)" else "PCIe (straty przy wielu kartach)")
        if (s.optBoolean("cpu_limited")) Text("Procesor nie nadąża z danymi dla tylu kart – wymień na mocniejszy.", color = Tv.Down, fontSize = 12.sp)
        Text("Części", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        val cfg = s.optJSONObject("cfg") ?: JSONObject()
        SLOTS.forEach { (slot, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$label: ${partName(parts, slot, cfg.optString(slot))}", color = Tv.Light, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { edit = if (edit == slot) "" else slot }) { Text(if (edit == slot) "Zwiń" else "Zmień", fontSize = 12.sp) }
            }
            if (edit == slot) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                parts.optJSONArray(slot).list().forEach { p ->
                    Pill("${p.optString("name")} · ${fmtUsd(p.optDouble("price"))} USD", cfg.optString(slot) == p.optString("id")) {
                        if (cfg.optString(slot) != p.optString("id"))
                            a.act("configure", JSONObject().put("server", id).put("slot", slot).put("part", p.optString("id")), "Część wymieniona (stara odkupiona za 40%).")
                    }
                }
            }
        }
        if (cards.isNotEmpty()) Text("Karty w serwerze", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        cards.forEach { c ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${c.optString("name")} · ${c.optInt("vram")} GB · stan ${fmtNum(c.optDouble("condition"), 0)}%",
                    color = Tv.Light, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { a.act("uninstall", JSONObject().put("card", c.optInt("id")), "Karta w magazynie.") }, enabled = !a.busy) {
                    Text("Wyjmij", fontSize = 12.sp)
                }
            }
        }
        if (!confirmSell) TextButton(onClick = { confirmSell = true }) { Text("Sprzedaj serwer", color = Tv.Down, fontSize = 12.sp) }
        else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { confirmSell = false; a.act("sell_server", JSONObject().put("server", id), "Serwer sprzedany, karty w magazynie.") },
                enabled = !a.busy, colors = ButtonDefaults.buttonColors(containerColor = Tv.Down), shape = RoundedCornerShape(6.dp)) {
                Text("Sprzedaj za ${fmtUsd(s.optDouble("resale"))} USD", fontSize = 12.sp)
            }
            TextButton(onClick = { confirmSell = false }) { Text("Anuluj", fontSize = 12.sp) }
        }
    }
}

private fun fitsServer(card: JSONObject, s: JSONObject): Boolean =
    card.optBoolean("sxm") == s.optBoolean("sxm_host") && s.optJSONArray("cards").list().size < s.optInt("slots")

@Composable
private fun StorageCard(storage: List<JSONObject>, servers: List<JSONObject>, inRigs: Int, a: AiActions, onFarm: () -> Unit) {
    TvCard {
        Text("Magazyn kart", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text("Karty są wspólne z kopalnią. Wolne karty możesz włożyć do serwera AI albo do ramy górniczej.",
            color = Tv.Muted, fontSize = 11.sp)
        if (inRigs > 0) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("W ramach górniczych: $inRigs kart (wyjmij je w Kopalni, żeby użyć tutaj).", color = Tv.Muted, fontSize = 11.sp,
                modifier = Modifier.weight(1f))
            TextButton(onClick = onFarm) { Text("Kopalnia", fontSize = 12.sp) }
        }
        if (storage.isEmpty()) Text("Brak wolnych kart.", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        storage.forEach { c ->
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 6.dp))
            Text("${c.optString("name")} · ${c.optInt("vram")} GB · ${fmtNum(c.optDouble("tflops"), 0)} TFLOPS", color = Tv.Light, fontSize = 12.sp)
            val targets = servers.filter { fitsServer(c, it) }
            if (targets.isEmpty()) Text(if (c.optBoolean("sxm")) "Moduł SXM – potrzebny serwer HGX z wolnym gniazdem." else "Brak serwera z wolnym gniazdem.",
                color = Tv.Muted, fontSize = 11.sp)
            else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                targets.forEach { s ->
                    Pill("Do #${s.optInt("id")}", false) {
                        a.act("install", JSONObject().put("card", c.optInt("id")).put("server", s.optInt("id")), "Karta zamontowana.")
                    }
                }
            }
        }
    }
}

@Composable
private fun BuildServerCard(chassis: List<JSONObject>, parts: JSONObject, a: AiActions) {
    var pick by remember { mutableStateOf("") }
    val sel = chassis.firstOrNull { it.optString("id") == pick } ?: chassis.firstOrNull() ?: return
    val defaults = sel.optJSONObject("default_cfg") ?: JSONObject()
    val choice = remember(sel.optString("id")) { mutableStateMapOf<String, String>() }
    TvCard {
        Text("Zbuduj serwer", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            chassis.forEach { c -> Pill(c.optString("name"), c.optString("id") == sel.optString("id")) { pick = c.optString("id") } }
        }
        Text(sel.optString("note"), color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        TvKv("Gniazda na karty", "${sel.optInt("slots")} · ${if (sel.optBoolean("sxm_host")) "moduły SXM" else "karty PCIe"}")
        TvKv("Obudowa", "${fmtUsd(sel.optDouble("price"))} USD")
        TvKv("W hurtowni", "${sel.optInt("stock")} szt.")
        var total = sel.optDouble("price")
        SLOTS.forEach { (slot, label) ->
            val current = choice[slot] ?: defaults.optString(slot)
            Text(label, color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                parts.optJSONArray(slot).list().forEach { p ->
                    Pill("${p.optString("name")} · ${fmtUsd(p.optDouble("price"))}", current == p.optString("id")) { choice[slot] = p.optString("id") }
                }
            }
            total += parts.optJSONArray(slot).list().firstOrNull { it.optString("id") == current }?.optDouble("price") ?: 0.0
        }
        Text("Procesor musi nadążyć z danymi dla kart, RAM pozwala na offload większych modeli, szybka sieć łączy kilka serwerów w jeden klaster, dyski mieszczą zbiory danych.",
            color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        fun body(imported: Boolean): JSONObject {
            val b = JSONObject().put("model", sel.optString("id")).put("import", imported)
            SLOTS.forEach { (slot, _) -> b.put(slot, choice[slot] ?: defaults.optString(slot)) }
            return b
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { a.act("buy_server", body(false), "Serwer kupiony – włóż do niego karty.") }, enabled = !a.busy && sel.optInt("stock") > 0,
                shape = RoundedCornerShape(6.dp), modifier = Modifier.weight(1f)) {
                Text("Kup za ok. ${fmtUsd(total)} USD", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(onClick = { a.act("buy_server", body(true), "Zamówiono import serwera.") }, enabled = !a.busy, shape = RoundedCornerShape(6.dp)) {
                Text("Import", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun CardShop(cards: List<JSONObject>, servers: List<JSONObject>, a: AiActions) {
    var segment by remember { mutableStateOf("all") }
    var target by remember { mutableIntStateOf(0) }
    TvCard {
        Text("Karty do serwerów", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("all" to "Wszystko", "consumer" to "Konsumenckie", "pro" to "Profesjonalne").forEach { (id, label) ->
                Pill(label, segment == id) { segment = id }
            }
        }
        val dest = servers.firstOrNull { it.optInt("id") == target }
        val tgt = dest?.optInt("id") ?: 0      // wybrany serwer mógł zostać sprzedany – wtedy do magazynu
        Text("Kup do serwera", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Pill("Do magazynu", tgt == 0) { target = 0 }
            servers.forEach { s -> Pill("#${s.optInt("id")} ${s.optString("name")}", target == s.optInt("id")) { target = s.optInt("id") } }
        }
        cards.filter { segment == "all" || it.optString("segment") == segment }.forEach { c ->
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.optString("name"), color = Color.White, fontSize = 13.sp)
                    Text("${c.optInt("vram")} GB · ${fmtNum(c.optDouble("tflops"), 0)} TFLOPS · ${fmtNum(c.optDouble("bw"), 2)} TB/s · ${fmtNum(c.optDouble("watts"), 0)} W" +
                        (if (c.optBoolean("fp8")) " · FP8" else "") + (if (c.optBoolean("sxm")) " · SXM" else ""),
                        color = Tv.Muted, fontSize = 11.sp)
                    Text(c.optString("note"), color = Tv.Muted, fontSize = 11.sp)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtUsd(c.optDouble("price"))} USD", color = Tv.Light, fontSize = 12.sp, fontFamily = AiMono)
                    Text("${c.optInt("stock")} szt.", color = Tv.Muted, fontSize = 11.sp)
                }
            }
            val fits = dest == null || fitsServer(c, dest)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = {
                    a.act("buy_cards", JSONObject().put("model", c.optString("id")).put("qty", 1).put("server", tgt), "Karta kupiona.")
                }, enabled = !a.busy && fits && c.optInt("stock") > 0) { Text("Kup", fontSize = 12.sp) }
                TextButton(onClick = {
                    a.act("buy_cards", JSONObject().put("model", c.optString("id")).put("qty", 1).put("server", tgt).put("import", true), "Zamówiono import karty.")
                }, enabled = !a.busy && fits) { Text("Import ${fmtUsd(c.optDouble("import_price"))} USD", fontSize = 12.sp) }
            }
            if (!fits) Text(if (c.optBoolean("sxm")) "Moduł SXM – tylko do serwera HGX." else "Ten serwer przyjmuje tylko moduły SXM albo jest pełny.",
                color = Tv.Muted, fontSize = 11.sp)
        }
    }
}

// ------------------------------------------------------------------ Trening

@Composable
private fun PoolCard(title: String, c: JSONObject?) {
    TvCard {
        Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (c == null || c.length() == 0) {
            Text("Żaden serwer z kartami nie ma tej roli albo serwery stoją. Ustaw rolę w zakładce Serwery.",
                color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            return@TvCard
        }
        TvKv("Serwery · karty", "${c.optInt("servers")} · ${c.optInt("cards")}", modifier = Modifier.padding(top = 6.dp))
        TvKv("Pamięć kart · RAM", "${c.optInt("vram_gb")} GB · ${c.optInt("ram_gb")} GB")
        TvKv("Moc szczytowa", "${fmtNum(c.optDouble("tflops_peak"), 0)} TFLOPS")
        TvKv("Moc realna", "${fmtNum(c.optDouble("tflops_eff"), 1)} TFLOPS", valueColor = Tv.Gold)
        TvKv("Przepustowość pamięci", "${fmtNum(c.optDouble("bw_tbs"), 1)} TB/s")
        TvKv("Największy model", "${paramsLabel(c.optDouble("max_params"))} (offload ${paramsLabel(c.optDouble("max_params_offload"))}, LoRA ${paramsLabel(c.optDouble("max_params_lora"))})")
        if (c.optInt("servers") > 1) TvKv("Skalowanie sieci", "${fmtNum(c.optDouble("net_scale") * 100, 0)}%")
        if (c.optBoolean("cpu_limited")) Text("Procesor ogranicza karty.", color = Tv.Down, fontSize = 12.sp)
    }
}

@Composable
private fun TrainTab(v: JSONObject, a: AiActions) {
    var form by remember { mutableIntStateOf(0) }
    val pool = v.optJSONObject("train_pool")
    PoolCard("Serwery treningowe", pool)
    val job = v.optJSONObject("job")
    if (job != null) JobCard(job, a)
    PillTabs(listOf("Pretrening", "Dostrajanie", "Badania"), form, { form = it })
    when (form) {
        0 -> PretrainForm(v, pool, job == null, a)
        1 -> FinetuneForm(v, job == null, a)
        else -> ResearchList(v, pool, job == null, a)
    }
}

@Composable
private fun JobCard(job: JSONObject, a: AiActions) {
    TvCard {
        val kind = when (job.optString("kind")) { "research" -> "Badanie"; "finetune" -> "Dostrajanie"; else -> "Pretrening" }
        Text("$kind: ${job.optString("name")}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (job.optString("kind") != "research") Text("${paramsLabel(job.optDouble("params"))} parametrów · ${tokensLabel(job.optDouble("tokens"))} tokenów · start ${job.optString("started")}",
            color = Tv.Muted, fontSize = 12.sp)
        val p = job.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f)
        LinearProgressIndicator(progress = { p }, color = Tv.Gold, trackColor = Tv.Chip,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(8.dp).clip(RoundedCornerShape(4.dp)))
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text("${fmtNum(p * 100.0, 1)}%", color = Tv.Light, fontSize = 13.sp, fontFamily = AiMono, modifier = Modifier.weight(1f))
            val left = job.dbl("hours_left")
            Text(if (left.isNaN()) "serwery stoją" else "zostało ok. ${hoursLabel(left)}", color = Tv.Muted, fontSize = 12.sp)
        }
        if (job.optBoolean("offload")) Text("Offload do RAM – wolniej, ale większy model.", color = Tv.Muted, fontSize = 11.sp)
        job.optString("stalled").takeIf { it.isNotBlank() }?.let { Text(it, color = Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
        OutlinedButton(onClick = { a.act("cancel", JSONObject(), "Zadanie przerwane.") }, enabled = !a.busy, shape = RoundedCornerShape(6.dp),
            modifier = Modifier.padding(top = 8.dp)) {
            Text("Przerwij (koszty przepadną)", color = Tv.Down, fontSize = 13.sp)
        }
    }
}

@Composable
private fun EstimateView(e: JSONObject?, rows: List<Pair<String, String>>) {
    if (e == null) return
    Column(Modifier.padding(top = 10.dp)) {
        rows.forEach { (k, value) -> TvKv(k, value) }
        e.optJSONArray("problems")?.let { arr ->
            for (i in 0 until arr.length()) Text(arr.optString(i), color = Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun PretrainForm(v: JSONObject, pool: JSONObject?, free: Boolean, a: AiActions) {
    var name by remember { mutableStateOf("") }
    var paramsB by remember { mutableDoubleStateOf(0.125) }
    var ratio by remember { mutableIntStateOf(20) }
    var dataset by remember { mutableStateOf("web") }
    var offload by remember { mutableStateOf(false) }
    var est by remember { mutableStateOf<JSONObject?>(null) }
    val tokensB = paramsB * ratio
    LaunchedEffect(paramsB, ratio, dataset, offload) {
        delay(250)
        est = try {
            Api.post("ai/estimate", JSONObject().put("params_b", paramsB).put("tokens_b", tokensB).put("dataset", dataset).put("offload", offload))
        } catch (_: Exception) { null }
    }
    val maxParams = (pool?.optDouble("max_params") ?: 0.0).let { if (it.isNaN()) 0.0 else it }
    val maxOff = (pool?.optDouble("max_params_offload") ?: 0.0).let { if (it.isNaN()) 0.0 else it }
    TvCard {
        Text("Pretrening od zera", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Rozmiar (parametry)", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PARAM_PRESETS.forEach { b ->
                val fits = b * 1e9 <= (if (offload) maxOff else maxParams)
                Pill(paramsLabel(b * 1e9) + if (fits) "" else " ✕", paramsB == b) { paramsB = b }
            }
        }
        Text("Tokeny na parametr (optimum ok. 20)", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TOKENS_PER_PARAM.forEach { r -> Pill("×$r", ratio == r) { ratio = r } }
        }
        Text("Dane", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        v.optJSONArray("datasets").list().forEach { d ->
            val sel = dataset == d.optString("id")
            Row(Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).background(if (sel) Tv.Chip else Color.Transparent)
                .clickable { dataset = d.optString("id") }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = sel, onClick = { dataset = d.optString("id") })
                Column(Modifier.weight(1f)) {
                    Text(d.optString("name"), color = Color.White, fontSize = 13.sp)
                    Text("${fmtUsd(d.optDouble("usd_per_b"))} USD / mld tokenów · jakość ×${fmtNum(d.optDouble("quality"), 2)} · maks. ${tokensLabel(d.optDouble("max_b") * 1e9)}",
                        color = Tv.Muted, fontSize = 11.sp)
                    Text(d.optString("note"), color = Tv.Muted, fontSize = 11.sp)
                }
            }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = offload, onCheckedChange = { offload = it })
            Text("Offload do RAM serwera (większy model, ok. 45% wolniej)", color = Tv.Light, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
        }
        TvInput("Nazwa modelu", name, { if (it.length <= 40) name = it }, Modifier.padding(top = 10.dp), placeholder = "np. Orzeł-1")
        val e = est
        EstimateView(e, if (e == null) emptyList() else listOf(
            "Dane do treningu" to tokensLabel(e.optDouble("tokens")) + " tokenów",
            "Obliczenia" to "${fmtNum(e.optDouble("flops") / 1e18, 2)} EFLOP",
            "Miejsce na dyskach" to "${fmtNum(e.optDouble("disk_tb"), 1)} TB",
            "Czas na Twoich serwerach" to hoursLabel(e.dbl("hours")),
            "Koszt danych" to fmtUsd(e.optDouble("data_cost")) + " USD",
            "Przewidywany wynik" to "${fmtNum(e.optDouble("score"), 1)}/100 (strata ${fmtNum(e.optDouble("loss"), 3)})",
        ))
        Button(onClick = {
            a.act("train", JSONObject().put("name", name.trim()).put("params_b", paramsB).put("tokens_b", tokensB).put("dataset", dataset).put("offload", offload),
                "Trening ruszył.")
        }, enabled = !a.busy && free && e?.optBoolean("ok") == true && name.trim().length >= 2, shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(40.dp)) {
            Text(if (free) "Kup dane i trenuj" else "Serwery są zajęte", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun FinetuneForm(v: JSONObject, free: Boolean, a: AiActions) {
    val models = v.optJSONArray("models").list()
    var base by remember { mutableIntStateOf(0) }
    var domain by remember { mutableStateOf("chat") }
    var method by remember { mutableStateOf("lora") }
    var tokensB by remember { mutableDoubleStateOf(1.0) }
    var offload by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var est by remember { mutableStateOf<JSONObject?>(null) }
    val baseId = if (models.any { it.optInt("id") == base }) base else models.firstOrNull()?.optInt("id") ?: 0
    val ft = v.optJSONArray("ft_data").list()
    val maxB = ft.firstOrNull { it.optString("id") == domain }?.optDouble("max_b") ?: 1.0
    val tokens = minOf(tokensB, maxB)
    LaunchedEffect(baseId, domain, method, tokens, offload) {
        delay(250)
        est = if (baseId == 0) null else try {
            Api.post("ai/estimate_ft", JSONObject().put("base", baseId).put("domain", domain).put("method", method)
                .put("tokens_b", tokens).put("offload", offload))
        } catch (_: Exception) { null }
    }
    TvCard {
        Text("Dostrajanie modelu", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Uczy gotowy model jednej dziedziny. Dużo taniej niż pretrening; LoRA mieści się w mniejszej pamięci, pełne dostrajanie daje trochę więcej.",
            color = Tv.Muted, fontSize = 11.sp)
        if (models.isEmpty()) {
            Text("Najpierw wytrenuj model albo kup licencję modelu otwartego (zakładka Modele).", color = Tv.Muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp))
            return@TvCard
        }
        Text("Model bazowy", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            models.forEach { m -> Pill("${m.optString("name")} · ${fmtNum(m.optDouble("score"), 0)}", baseId == m.optInt("id")) { base = m.optInt("id") } }
        }
        Text("Dziedzina", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        ft.forEach { d ->
            val sel = domain == d.optString("id")
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (sel) Tv.Chip else Color.Transparent)
                .clickable { domain = d.optString("id") }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = sel, onClick = { domain = d.optString("id") })
                Column(Modifier.weight(1f)) {
                    Text("${SEG_LABELS[d.optString("id")] ?: d.optString("id")} · ${d.optString("name")}", color = Color.White, fontSize = 13.sp)
                    Text("${fmtUsd(d.optDouble("usd_per_b"))} USD / mld tokenów · maks. ${tokensLabel(d.optDouble("max_b") * 1e9)}", color = Tv.Muted, fontSize = 11.sp)
                }
            }
        }
        Text("Metoda", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Pill("LoRA", method == "lora") { method = "lora" }
            Pill("Pełne dostrajanie", method == "full") { method = "full" }
        }
        if (method == "full") Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = offload, onCheckedChange = { offload = it })
            Text("Offload do RAM serwera", color = Tv.Light, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
        }
        Text("Tokeny dostrajania", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FT_TOKENS.filter { it <= maxB }.forEach { t -> Pill(tokensLabel(t * 1e9), tokens == t) { tokensB = t } }
        }
        TvInput("Nazwa nowego modelu", name, { if (it.length <= 40) name = it }, Modifier.padding(top = 10.dp), placeholder = "np. Orzeł-Kod")
        val e = est
        EstimateView(e, if (e == null) emptyList() else listOf(
            "Umiejętność w dziedzinie" to "+${fmtNum(e.optDouble("skill_before"), 1)} → +${fmtNum(e.optDouble("skill_after"), 1)} (sufit +${fmtNum(e.optDouble("cap"), 0)})",
            "Obliczenia" to "${fmtNum(e.optDouble("flops") / 1e18, 3)} EFLOP",
            "Czas na Twoich serwerach" to hoursLabel(e.dbl("hours")),
            "Koszt danych" to fmtUsd(e.optDouble("data_cost")) + " USD",
        ))
        Button(onClick = {
            a.act("finetune", JSONObject().put("name", name.trim()).put("base", baseId).put("domain", domain).put("method", method)
                .put("tokens_b", tokens).put("offload", offload), "Dostrajanie ruszyło.")
        }, enabled = !a.busy && free && e?.optBoolean("ok") == true && name.trim().length >= 2, shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(40.dp)) {
            Text(if (free) "Kup dane i dostrajaj" else "Serwery są zajęte", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ResearchList(v: JSONObject, pool: JSONObject?, free: Boolean, a: AiActions) {
    val eff = pool?.optDouble("tflops_eff") ?: 0.0
    TvCard {
        Text("Badania", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Zespół badawczy płatny z góry, eksperymenty liczą serwery treningowe. Efekt jest trwały.", color = Tv.Muted, fontSize = 11.sp)
        v.optJSONArray("research").list().forEach { r ->
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.optString("name"), color = if (r.optBoolean("done")) Tv.Up else Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                if (r.optBoolean("done")) Text("gotowe", color = Tv.Up, fontSize = 12.sp)
            }
            Text(r.optString("effect"), color = Tv.Muted, fontSize = 11.sp)
            if (!r.optBoolean("done")) {
                val hours = if (eff > 0 && !eff.isNaN()) r.optDouble("flops") / (eff * 1e12 * 3600.0) else Double.NaN
                Text("${fmtUsd(r.optDouble("usd"))} USD · ${hoursLabel(hours)}", color = Tv.Light, fontSize = 12.sp)
                if (!r.optBoolean("available")) Text("Wymaga wcześniejszego badania.", color = Tv.Muted, fontSize = 11.sp)
                else TextButton(onClick = { a.act("research", JSONObject().put("research", r.optString("id")), "Badanie ruszyło.") },
                    enabled = !a.busy && free && eff > 0) { Text("Rozpocznij", fontSize = 12.sp) }
            }
        }
    }
}

// ------------------------------------------------------------------ Modele

@Composable
private fun ModelsTab(v: JSONObject, a: AiActions) {
    PoolCard("Serwery do serwowania", v.optJSONObject("serve_pool"))
    val assist = v.optJSONObject("assist") ?: JSONObject()
    val models = v.optJSONArray("models").list()
    TvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Twoje modele", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("przychód łącznie ${fmtUsd(v.optDouble("revenue_total"))} USD", color = Tv.Muted, fontSize = 11.sp)
        }
        v.optJSONObject("last_hour")?.let { lh ->
            Text("Ostatnia godzina: ${tokensLabel(lh.optDouble("tokens"))} tokenów, ${fmtUsd(lh.optDouble("revenue"))} USD", color = Tv.Up, fontSize = 12.sp)
        }
        if (models.isEmpty()) Text("Brak modeli. Wytrenuj własny albo kup licencję modelu otwartego poniżej.", color = Tv.Muted, fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp))
        models.forEach { ModelRow(it, a) }
    }
    TvCard {
        Text("Asystent w Twoich firmach", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Model obsługuje pracowników Twoich firm i obniża koszt płac do 20%. Liczy się jakość w biznesie (od 70 pkt) i to, czy serwery nadążają.",
            color = Tv.Muted, fontSize = 11.sp)
        val am = models.firstOrNull { it.optBoolean("assist") }
        TvKv("Model", am?.optString("name") ?: "brak", modifier = Modifier.padding(top = 6.dp))
        TvKv("Pracownicy", "${assist.optInt("employees")}")
        TvKv("Obsłużone zapytania", "${fmtNum(assist.optDouble("coverage") * 100, 0)}%")
        TvKv("Rabat na płace", "${fmtNum(assist.optDouble("discount") * 100, 1)}%", valueColor = Tv.Gold)
        if (am != null) TextButton(onClick = { a.act("assist", JSONObject().put("model", 0), "Asystent wyłączony.") }, enabled = !a.busy) {
            Text("Wyłącz asystenta", fontSize = 12.sp)
        }
    }
    TvCard {
        Text("Modele otwarte (licencja)", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Gotowy model bazowy do dostrojenia albo udostępnienia. Szybki start bez pretreningu.", color = Tv.Muted, fontSize = 11.sp)
        v.optJSONArray("open_models").list().forEach { o ->
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(o.optString("name"), color = Color.White, fontSize = 13.sp)
                    Text("${paramsLabel(o.optDouble("params"))} parametrów · ${tokensLabel(o.optDouble("tokens"))} tokenów · wynik ${fmtNum(o.optDouble("score"), 1)}/100",
                        color = Tv.Muted, fontSize = 11.sp)
                }
                TextButton(onClick = { a.act("license", JSONObject().put("open", o.optString("id")), "Licencja kupiona.") }, enabled = !a.busy) {
                    Text(if (o.optDouble("license") > 0) "${fmtUsd(o.optDouble("license"))} USD" else "Za darmo", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ModelRow(m: JSONObject, a: AiActions) {
    val id = m.optInt("id")
    var price by remember(id) { mutableStateOf(plainNum(m.optDouble("price", 1.0).toString())) }
    var confirmDelete by remember(id) { mutableStateOf(false) }
    HorizontalDivider(color = Tv.Line, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(m.optString("name"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, translate = false)
            Text("${paramsLabel(m.optDouble("params"))} parametrów · ${when (m.optString("origin")) { "open" -> "licencja"; "finetune" -> "dostrojony"; else -> "własny pretrening" }}",
                color = Tv.Muted, fontSize = 11.sp)
        }
        Text("${fmtNum(m.optDouble("score"), 1)}/100", color = Tv.Gold, fontSize = 15.sp, fontFamily = AiMono)
    }
    val skills = m.optJSONObject("skills") ?: JSONObject()
    Text(SEG_LABELS.entries.joinToString(" · ") { (k, label) -> "$label +${fmtNum(skills.optDouble(k, 0.0), 1)}" }, color = Tv.Light, fontSize = 12.sp)
    val cap = m.optDouble("capacity_tokens_hour", 0.0)
    if (cap > 0) Text("Serwery obsłużą do ${tokensLabel(cap)} tokenów / h gry", color = Tv.Muted, fontSize = 11.sp)
    else m.optString("serve_note").takeIf { it.isNotBlank() }?.let { Text(it, color = Tv.Muted, fontSize = 11.sp) }
    if (m.optBoolean("deployed")) {
        Text("Udostępniony po ${fmtUsd(m.optDouble("price"))} USD / 1 mln tokenów · zarobił ${fmtUsd(m.optDouble("revenue"))} USD",
            color = Tv.Up, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        m.optJSONObject("last_share")?.let { sh ->
            Text("Udział: czat ${fmtNum(sh.optDouble("chat", 0.0) * 100, 1)}%, kod ${fmtNum(sh.optDouble("code", 0.0) * 100, 1)}%, " +
                "biznes ${fmtNum(sh.optDouble("business", 0.0) * 100, 1)}%", color = Tv.Muted, fontSize = 11.sp)
        }
        m.optString("serving_note").takeIf { it.isNotBlank() }?.let { Text(it, color = Tv.Down, fontSize = 12.sp) }
    }
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TvInput("Cena (USD / 1 mln tokenów)", price, { price = it.replace(',', '.') }, Modifier.weight(1f), keyboard = KeyboardType.Decimal)
        val p = price.toDoubleOrNull()
        Button(onClick = { p?.let { a.act("deploy", JSONObject().put("model", id).put("price", it), "Model udostępniony klientom.") } },
            enabled = !a.busy && p != null && p in 0.05..100.0, shape = RoundedCornerShape(6.dp)) {
            Text(if (m.optBoolean("deployed")) "Zmień cenę" else "Udostępnij", fontSize = 13.sp)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (m.optBoolean("deployed")) TextButton(onClick = { a.act("undeploy", JSONObject().put("model", id), "Model wycofany.") }, enabled = !a.busy) {
            Text("Wycofaj", fontSize = 12.sp)
        }
        if (!m.optBoolean("assist")) TextButton(onClick = { a.act("assist", JSONObject().put("model", id), "Model pracuje jako asystent w firmach.") }, enabled = !a.busy) {
            Text("Asystent w firmach", fontSize = 12.sp)
        }
        if (!confirmDelete) TextButton(onClick = { confirmDelete = true }) { Text("Usuń", color = Tv.Down, fontSize = 12.sp) }
        else TextButton(onClick = { confirmDelete = false; a.act("delete", JSONObject().put("model", id), "Model usunięty.") }, enabled = !a.busy) {
            Text("Na pewno usuń", color = Tv.Down, fontSize = 12.sp)
        }
    }
}

// ------------------------------------------------------------------ Rynek

@Composable
private fun MarketTab(v: JSONObject) {
    v.optJSONArray("market").list().forEach { seg ->
        TvCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(seg.optString("name"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("${fmtNum(seg.optDouble("demand") * 100, 0)}% rynku", color = Tv.Muted, fontSize = 11.sp)
            }
            seg.optJSONArray("offers").list().forEach { o ->
                val mine = o.optBoolean("mine")
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(o.optString("name"), color = if (mine) Tv.Gold else Color.White, fontSize = 13.sp, translate = o.optBoolean("npc"))
                        Text(if (o.optBoolean("npc")) "laboratorium spoza gry" else "gracz ${o.optString("owner")}", color = Tv.Muted, fontSize = 11.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${fmtNum(o.optDouble("quality"), 1)} pkt · ${fmtUsd(o.optDouble("price"))} USD", color = Tv.Light, fontSize = 12.sp, fontFamily = AiMono)
                        Text("udział ${fmtNum(o.optDouble("share") * 100, 1)}%", color = Tv.Muted, fontSize = 11.sp)
                    }
                }
            }
        }
    }
    val events = v.optJSONArray("events").list()
    if (events.isNotEmpty()) TvCard {
        Text("Dziennik serwerowni", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        events.take(10).forEach { e ->
            Text("${e.optString("t")} · ${e.optString("text")}", fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp),
                color = when (e.optString("tone")) { "good" -> Tv.Up; "bad" -> Tv.Down; else -> Tv.Light })
        }
    }
    HowItWorks()
}

@Composable
private fun HowItWorks() {
    var open by remember { mutableStateOf(false) }
    TvCard {
        Text(if (open) "Jak to działa? ▲" else "Jak to działa? ▼", color = Tv.Gold, fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp))
        if (open) Text(
            "Koszt treningu to ok. 6 × parametry × tokeny operacji (LoRA ok. 4×). Jakość opisuje prawo skalowania Chinchilla: błąd maleje z rozmiarem modelu i ilością danych, a najlepiej wydać budżet na ok. 20 tokenów na parametr. Pełny trening potrzebuje ok. 16 bajtów pamięci kart na parametr; offload przenosi stan optymalizatora do RAM serwera (wolniej), LoRA potrzebuje ok. 2 bajtów. Karty profesjonalne lepiej wykorzystują moc; w serwerze PCIe każda kolejna karta traci na komunikacji, w HGX z NVLink prawie nie, a kilka serwerów łączy sieć. Serwowanie ogranicza głównie przepustowość pamięci kart. Klienci w trzech segmentach wybierają według jakości i ceny. Serwerownia ma limit mocy, PUE (narzut chłodzenia), cenę prądu i czynsz; bezczynne karty biorą ok. 15% mocy. Wszystko liczy serwer gry, także gdy aplikacja jest zamknięta.",
            color = Tv.Muted, fontSize = 12.sp)
    }
}
