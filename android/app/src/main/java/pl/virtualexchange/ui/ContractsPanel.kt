package pl.virtualexchange.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.Api
import java.util.Locale

private fun JSONArray?.objs(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private fun qtyText(v: Double) = localNum(String.format(Locale.US, if (v >= 10) "%.1f" else "%.3f", v).trimEnd('0').trimEnd('.'))

/**
 * Umowy dostaw: stała ilość towaru na godzinę po ustalonej cenie. Partner (bot lub gigant) przyjmuje
 * propozycję tylko wtedy, gdy ma sens: naprawdę produkuje / zużywa towar, ilość mieści się w jego mocach,
 * a cena jest blisko rynku. Niedostarczenie kosztuje karę i reputację.
 */
@Composable
fun ContractsPanel(store: Store, key: String, goodName: (String) -> String) {
    val scope = rememberCoroutineScope()
    var data by remember(key) { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showForm by remember { mutableStateOf(false) }
    var side by remember { mutableStateOf("buy") }
    var partnerKey by remember { mutableStateOf<String?>(null) }
    var good by remember { mutableStateOf<String?>(null) }
    var qty by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var hours by remember { mutableIntStateOf(72) }
    var showEnded by remember { mutableStateOf(false) }

    suspend fun reload() {
        try {
            data = Api.getObject("companies/$key/contracts", auth = true)
            error = ""
        } catch (e: Exception) {
            error = e.message ?: "Nie udało się wczytać umów"
        }
    }
    LaunchedEffect(key) {
        while (true) {
            if (!pl.virtualexchange.data.Api.inForeground) { kotlinx.coroutines.delay(1000); continue }  // w tle bez odpytywania
            reload(); delay(5000) }
    }

    val d = data
    if (d == null) {
        Text(if (error.isNotEmpty()) error else "Wczytywanie umów…", color = Tv.Muted, modifier = Modifier.padding(16.dp))
        return
    }
    val contracts = d.optJSONArray("contracts").objs()
    // Serwer podaje własny klucz firmy (BIZ-n) – po IPO ekran działa pod tickerem, a umowy mówią w BIZ-n.
    val self = d.optString("self").ifBlank { key }
    val active = contracts.filter { it.optString("status") == "active" }
    val pending = contracts.filter { it.optString("status") == "pending" }
    val ended = contracts.filter { it.optString("status") !in setOf("active", "pending") }.reversed()
    val market = d.optJSONObject("market") ?: JSONObject()
    val partners = d.optJSONArray("partners").objs()
    // Kupując szukamy producentów towaru; sprzedając – firm, które go zużywają.
    val relevant = partners.filter { (if (side == "buy") it.optJSONArray("produces") else it.optJSONArray("needs")).objs().isNotEmpty() }
        .sortedWith(compareByDescending<JSONObject> { it.optBoolean("giant") }.thenBy { it.optString("name") })
    val partner = relevant.firstOrNull { it.optString("key") == partnerKey }
    val partnerGoods = partner?.let { (if (side == "buy") it.optJSONArray("produces") else it.optJSONArray("needs")).objs() }.orEmpty()
    val goodInfo = partnerGoods.firstOrNull { it.optString("good") == good }
    val marketPrice = good?.let { market.optJSONObject(it)?.optString("price") }.orEmpty()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Umowy dostaw", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("Pewne dostawy i odbiór po stałej cenie. Dostawy z umów idą przed rynkiem hurtowym.",
                        color = Tv.Muted, fontSize = 12.sp)
                }
                Button(
                    onClick = { showForm = !showForm }, shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) { Text(if (showForm) "Zamknij" else "Nowa umowa", fontWeight = FontWeight.SemiBold) }
            }
        }
        if (showForm) {
            item {
                TvCard {
                    Row(Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(6.dp)).background(Tv.Chip)) {
                        listOf("buy" to "Kupuję", "sell" to "Sprzedaję").forEach { (k, label) ->
                            val sel = side == k
                            Box(
                                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(6.dp))
                                    .background(if (sel) (if (k == "buy") Tv.Up else Tv.Down) else Color.Transparent)
                                    .clickable { side = k; partnerKey = null; good = null },
                                contentAlignment = Alignment.Center,
                            ) { Text(label, color = if (sel) Color.White else Tv.Muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                        }
                    }
                    Text(if (side == "buy") "Dostawca" else "Odbiorca", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                    if (relevant.isEmpty()) {
                        Text(if (side == "buy") "Nikt jeszcze nic nie produkuje." else "Żadna firma nie zużywa towarów.", color = Tv.Muted, fontSize = 12.sp)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        relevant.forEach { p ->
                            val sel = p.optString("key") == partnerKey
                            Column(
                                Modifier.width(132.dp).clip(RoundedCornerShape(8.dp))
                                    .background(if (sel) Tv.Gold.copy(alpha = 0.10f) else Tv.Chip)
                                    .border(1.dp, if (sel) Tv.Gold else Color.Transparent, RoundedCornerShape(8.dp))
                                    .clickable {
                                        partnerKey = p.optString("key")
                                        val first = (if (side == "buy") p.optJSONArray("produces") else p.optJSONArray("needs")).objs().firstOrNull()
                                        good = first?.optString("good")
                                        price = good?.let { market.optJSONObject(it)?.optString("price") }.orEmpty()
                                        qty = ""
                                    }
                                    .padding(10.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(p.optString("name"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    if (p.optBoolean("giant")) Text(" ★", color = Tv.Gold, fontSize = 11.sp)
                                }
                                Text(
                                    (if (side == "buy") p.optJSONArray("produces") else p.optJSONArray("needs")).objs()
                                        .joinToString(", ") { goodName(it.optString("good")) },
                                    color = Tv.Muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                                Text("reputacja ${p.optDouble("reputation", 50.0).toInt()}", color = Tv.Muted, fontSize = 10.sp,
                                    modifier = Modifier.padding(top = 2.dp))
                            }
                        }
                    }
                    if (partner != null) {
                        Text("Towar", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            partnerGoods.forEach { g ->
                                val id = g.optString("good")
                                Pill(goodName(id), good == id) {
                                    good = id
                                    price = market.optJSONObject(id)?.optString("price").orEmpty()
                                }
                            }
                        }
                    }
                    if (goodInfo != null && partner != null) {
                        val cap = goodInfo.optDouble("per_hour")
                        val limit = if (side == "buy") cap * 0.8 else cap * 1.1
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TvInput("Ilość na godzinę", qty, { qty = it }, Modifier.weight(1f), keyboard = KeyboardType.Decimal,
                                placeholder = "maks. ${qtyText(limit)}")
                            TvInput("Cena (USD)", price, { price = it }, Modifier.weight(1f), keyboard = KeyboardType.Decimal)
                        }
                        Text(
                            "Rynek: ${fmtPx(marketPrice)} USD · ${if (side == "buy") "partner produkuje" else "partner zużywa"} ok. ${qtyText(cap)}/h. " +
                                if (side == "buy") "Cena niższa niż 97% rynku zostanie odrzucona." else "Cena wyższa niż 103% rynku zostanie odrzucona.",
                            color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp),
                        )
                        Text("Czas trwania", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
                        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(24 to "1 dzień", 72 to "3 dni", 168 to "Tydzień", 720 to "30 dni").forEach { (h, label) ->
                                Pill(label, hours == h) { hours = h }
                            }
                        }
                        val q = qty.replace(',', '.').toDoubleOrNull() ?: 0.0
                        val p = price.replace(',', '.').toDoubleOrNull() ?: 0.0
                        if (q > 0 && p > 0) {
                            TvKv("Wartość dostaw na dobę", fmtUsd(q * p * minOf(24, hours)) + " USD", modifier = Modifier.padding(top = 6.dp))
                            TvKv("Wartość całej umowy", fmtUsd(q * p * hours) + " USD")
                        }
                        Button(
                            onClick = {
                                if (busy) return@Button
                                busy = true
                                scope.launch {
                                    try {
                                        val body = JSONObject().put("partner", partner.optString("key")).put("good", good)
                                            .put("side", side).put("qty", q).put("price", price.trim().replace(',', '.')).put("hours", hours)
                                        val res = Api.post("companies/$key/contracts", body)
                                        data = res
                                        // Z firmą innego gracza to tylko propozycja – wiąże po jego akceptacji.
                                        store.message = if (res.optBoolean("pending")) "Wysłano propozycję do ${partner.optString("name")} – czeka na akceptację właściciela."
                                            else "${partner.optString("name")} podpisał umowę."
                                        showForm = false; qty = ""
                                    } catch (e: Exception) {
                                        store.message = e.message ?: "Umowa odrzucona"
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            enabled = q > 0 && p > 0 && !busy,
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(42.dp),
                            shape = RoundedCornerShape(6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = if (side == "buy") Tv.Up else Tv.Down),
                        ) { Text("Zaproponuj umowę", color = Color.White, fontWeight = FontWeight.SemiBold) }
                    }
                    if (store.message.isNotBlank()) Text(store.message, color = Tv.Gold, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
        if (pending.isNotEmpty()) item { TvSection("Propozycje (${pending.size})") }
        items(pending, key = { "p" + it.optInt("id") }) { c ->
            val mineToDecide = c.optString("awaiting") == self
            fun decide(op: String, msg: String) {
                busy = true
                scope.launch {
                    try { data = Api.post("companies/$key/contracts/${c.optInt("id")}/$op", JSONObject()); store.message = msg }
                    catch (e: Exception) { store.message = e.message ?: "Nie udało się" }
                    finally { busy = false }
                }
            }
            ContractCard(c, self, goodName, true) {}
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mineToDecide) {
                    Button(onClick = { decide("accept", "Umowa przyjęta – dostawy ruszają od następnej godziny.") }, enabled = !busy,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Tv.Up)) { Text("Przyjmij", color = Color.White) }
                    OutlinedButton(onClick = { decide("reject", "Propozycja odrzucona.") }, enabled = !busy,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(6.dp)) { Text("Odrzuć", color = Tv.Down) }
                } else {
                    Text("Czeka na akceptację drugiej strony", color = Tv.Gold, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text("Wycofaj", color = Tv.Down, fontSize = 12.sp,
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Tv.Chip)
                            .clickable(enabled = !busy) { decide("cancel", "Propozycja wycofana.") }.padding(horizontal = 10.dp, vertical = 5.dp))
                }
            }
        }
        if (active.isEmpty()) {
            item {
                EmptyState("Brak aktywnych umów",
                    "Bez umów firma kupuje na rynku hurtowym albo z importu, a sprzedaje po bieżącej cenie.")
            }
        }
        items(active, key = { "c" + it.optInt("id") }) { c -> ContractCard(c, self, goodName, busy) { id ->
            busy = true
            scope.launch {
                try {
                    data = Api.post("companies/$key/contracts/$id/cancel", JSONObject())
                    store.message = "Zerwano umowę."
                } catch (e: Exception) {
                    store.message = e.message ?: "Nie udało się zerwać umowy"
                } finally { busy = false }
            }
        } }
        if (ended.isNotEmpty()) {
            item {
                Text((if (showEnded) "▾ " else "▸ ") + "Zakończone (${ended.size})", color = Tv.Muted, fontSize = 13.sp,
                    modifier = Modifier.clickable { showEnded = !showEnded }.padding(vertical = 6.dp))
            }
            if (showEnded) items(ended.take(30), key = { "e" + it.optInt("id") }) { c -> ContractCard(c, self, goodName, true) {} }
        }
    }
}

@Composable
private fun ContractCard(c: JSONObject, key: String, goodName: (String) -> String, busy: Boolean, onCancel: (Int) -> Unit) {
    val buying = c.optString("buyer") == key
    val partner = if (buying) c.optString("seller_name") else c.optString("buyer_name")
    val total = c.optInt("hours_total").coerceAtLeast(1)
    val left = c.optInt("hours_left")
    val delivered = c.optDouble("delivered_total")
    val failed = c.optDouble("failed_total")
    val penalties = c.optString("penalties").toDoubleOrNull() ?: 0.0
    val activeNow = c.optString("status") == "active"
    val reliability = if (delivered + failed > 0) delivered / (delivered + failed) else 1.0
    TvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (buying) "Zakup" else "Sprzedaż", color = if (buying) Tv.Up else Tv.Down, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(3.dp)).background((if (buying) Tv.Up else Tv.Down).copy(alpha = 0.12f))
                    .padding(horizontal = 6.dp, vertical = 2.dp))
            Text(goodName(c.optString("good")), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 8.dp).weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.optBoolean("auto_renew")) Text("odnawiana", color = Tv.Muted, fontSize = 11.sp)
        }
        Text((if (buying) "od " else "dla ") + partner, color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Na godzinę", color = Tv.Muted, fontSize = 11.sp)
                Text(qtyText(c.optDouble("qty_per_hour")), color = Tv.Light, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
            Column(Modifier.weight(1f)) {
                Text("Cena", color = Tv.Muted, fontSize = 11.sp)
                Text(fmtPx(c.optString("price")), color = Tv.Light, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text("Rzetelność", color = Tv.Muted, fontSize = 11.sp)
                Text("${(reliability * 100).toInt()}%", color = if (reliability >= 0.95) Tv.Up else if (reliability >= 0.7) Tv.Gold else Tv.Down,
                    fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
        }
        if (activeNow) {
            LinearProgressIndicator(
                progress = { 1f - left.toFloat() / total },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(3.dp),
                color = Tv.Gold, trackColor = Tv.Chip,
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (activeNow) "zostało ${left} h z $total h" else when (c.optString("status")) {
                    "cancelled" -> "zerwana"; "pending" -> "propozycja na $total h"; "rejected" -> "odrzucona"
                    "withdrawn" -> "wycofana"; "terminated" -> "wygasła bez kar (firma nie działa)"; else -> "zakończona"
                }) + " · dostarczono ${qtyText(delivered)}" + (if (failed > 0) " · braki ${qtyText(failed)}" else "") +
                    (if (penalties > 0) " · kary ${fmtUsd(penalties)} USD" else ""),
                color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f),
            )
            if (activeNow) {
                Text("Zerwij", color = Tv.Down, fontSize = 12.sp,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Tv.Chip)
                        .clickable(enabled = !busy) { onCancel(c.optInt("id")) }.padding(horizontal = 10.dp, vertical = 5.dp))
            }
        }
    }
}
