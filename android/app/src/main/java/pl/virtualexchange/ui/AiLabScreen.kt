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
    h < 1 -> "${fmtNum(h * 60, 0)} min gry"
    h < 48 -> "${fmtNum(h, 1)} h gry"
    else -> "${fmtNum(h / 24, 1)} dni gry"
}

private val PARAM_PRESETS = listOf(0.05, 0.125, 0.35, 0.76, 1.3, 2.7, 7.0, 13.0, 30.0, 70.0)
private val TOKENS_PER_PARAM = listOf(5, 10, 20, 40, 80)

/**
 * Laboratorium AI (tylko online): ramy i serwery w trybie „AI” tworzą klaster. Gracz projektuje model
 * (rozmiar, dane, liczba tokenów), widzi koszt i szacowany wynik według praw skalowania, trenuje go
 * godzinami gry, a potem udostępnia klientom po wybranej cenie.
 */
@Composable
fun AiLabPanel(store: Store, onFarm: () -> Unit) {
    if (Api.offline) {
        Column(Modifier.padding(16.dp)) {
            EmptyState("Laboratorium AI działa online",
                "Trening modeli i rynek dostępu do nich liczy serwer. Połącz się z serwerem w Ustawieniach.")
        }
        return
    }
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun act(op: String, body: JSONObject, ok: String) {
        if (busy) return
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

    LaunchedEffect(Unit) {
        while (true) {
            try {
                view = Api.getObject("ai", auth = true)
                error = ""
            } catch (e: Exception) {
                error = e.message ?: "Nie udało się wczytać laboratorium"
            }
            delay(4000)
        }
    }
    val v = view
    if (v == null) {
        Column(Modifier.padding(16.dp)) {
            if (error.isNotEmpty()) EmptyState("Serwer nie obsługuje jeszcze laboratorium AI",
                "Zaktualizuj serwer – nowa wersja ma trening modeli. ($error)")
            else Text("Wczytywanie laboratorium…", color = Tv.Muted)
        }
        return
    }
    val cluster = v.optJSONObject("cluster") ?: JSONObject()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (message.isNotBlank()) Text(message, color = Tv.Gold, fontSize = 12.sp)
        ClusterCard(cluster, onFarm)
        val job = v.optJSONObject("job")
        if (job != null) JobCard(job, busy) { act("cancel", JSONObject(), "Trening przerwany.") }
        else if (cluster.length() > 0) TrainForm(cluster, v.optJSONArray("datasets").list(), busy) { body ->
            act("train", body, "Trening ruszył.")
        }
        ModelsCard(v.optJSONArray("models").list(), v.optJSONObject("last_hour"), v.optDouble("revenue_total", 0.0), busy,
            onDeploy = { id, price -> act("deploy", JSONObject().put("model", id).put("price", price), "Model udostępniony klientom.") },
            onUndeploy = { id -> act("undeploy", JSONObject().put("model", id), "Model wycofany.") },
            onDelete = { id -> act("delete", JSONObject().put("model", id), "Model usunięty.") })
        MarketCard(v.optJSONArray("market").list())
        val events = v.optJSONArray("events").list()
        if (events.isNotEmpty()) TvCard {
            Text("Dziennik laboratorium", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            events.take(8).forEach { e ->
                Text("${e.optString("t")} · ${e.optString("text")}", fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp),
                    color = when (e.optString("tone")) { "good" -> Tv.Up; "bad" -> Tv.Down; else -> Tv.Light })
            }
        }
        HowItWorks()
    }
}

@Composable
private fun ClusterCard(c: JSONObject, onFarm: () -> Unit) {
    TvCard {
        Text("Klaster", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (c.length() == 0) {
            Text("Żadna rama ani serwer nie pracuje w trybie AI. W Kopalni otwórz ramę z kartami i wybierz „AI” zamiast monety. Karty konsumenckie wystarczą na małe modele; duże wymagają pamięci kart profesjonalnych.",
                color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            OutlinedButton(onClick = onFarm, shape = RoundedCornerShape(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                Text("Przejdź do farmy")
            }
            return@TvCard
        }
        TvKv("Karty", "${c.optInt("cards")} (profesjonalne: ${c.optInt("pro_cards")}) · węzły: ${c.optInt("nodes")}", modifier = Modifier.padding(top = 6.dp))
        TvKv("Pamięć kart", "${c.optInt("vram_gb")} GB")
        TvKv("Moc szczytowa", "${fmtNum(c.optDouble("tflops_peak"), 0)} TFLOPS")
        TvKv("Moc w treningu", "${fmtNum(c.optDouble("tflops_eff"), 1)} TFLOPS", valueColor = Tv.Gold)
        TvKv("Największy model do treningu", paramsLabel(c.optDouble("max_params")))
        TvKv("Połączenie kart", if (c.optString("fabric") == "nvlink") "NVLink (prawie liniowo)" else "Risery PCIe x1 (słabe skalowanie)")
        if (c.optDouble("throttle", 1.0) < 0.99)
            Text("Klaster zwalnia z powodu temperatury (${fmtNum(c.optDouble("throttle") * 100, 0)}% mocy).", color = Tv.Down, fontSize = 12.sp)
    }
}

@Composable
private fun JobCard(job: JSONObject, busy: Boolean, onCancel: () -> Unit) {
    TvCard {
        Text("Trening: ${job.optString("name")}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("${paramsLabel(job.optDouble("params"))} parametrów · ${tokensLabel(job.optDouble("tokens"))} tokenów · start ${job.optString("started")}",
            color = Tv.Muted, fontSize = 12.sp)
        val p = job.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f)
        LinearProgressIndicator(progress = { p }, color = Tv.Gold, trackColor = Tv.Chip,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(8.dp).clip(RoundedCornerShape(4.dp)))
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text("${fmtNum(p * 100.0, 1)}%", color = Tv.Light, fontSize = 13.sp, fontFamily = AiMono, modifier = Modifier.weight(1f))
            val left = job.optDouble("hours_left", Double.NaN)
            Text(if (left.isNaN()) "klaster stoi" else "zostało ok. ${hoursLabel(left)}", color = Tv.Muted, fontSize = 12.sp)
        }
        job.optString("stalled").takeIf { it.isNotBlank() }?.let { Text(it, color = Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
        OutlinedButton(onClick = onCancel, enabled = !busy, shape = RoundedCornerShape(6.dp), modifier = Modifier.padding(top = 8.dp)) {
            Text("Przerwij trening (dane przepadną)", color = Tv.Down, fontSize = 13.sp)
        }
    }
}

@Composable
private fun TrainForm(cluster: JSONObject, datasets: List<JSONObject>, busy: Boolean, onTrain: (JSONObject) -> Unit) {
    var name by remember { mutableStateOf("") }
    var paramsB by remember { mutableDoubleStateOf(0.125) }
    var ratio by remember { mutableIntStateOf(20) }
    var dataset by remember { mutableStateOf("web") }
    var est by remember { mutableStateOf<JSONObject?>(null) }
    val maxParams = cluster.optDouble("max_params", 0.0)
    val tokensB = paramsB * ratio
    // Szacunek liczy serwer (te same wzory co trening), z opóźnieniem po zmianie suwaków.
    LaunchedEffect(paramsB, ratio, dataset) {
        delay(250)
        est = try {
            Api.post("ai/estimate", JSONObject().put("params_b", paramsB).put("tokens_b", tokensB).put("dataset", dataset))
        } catch (_: Exception) { null }
    }
    TvCard {
        Text("Nowy model", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Rozmiar (parametry)", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PARAM_PRESETS.forEach { b ->
                val fits = b * 1e9 <= maxParams
                Pill(paramsLabel(b * 1e9) + if (fits) "" else " ✕", paramsB == b) { paramsB = b }
            }
        }
        Text("Tokeny na parametr (optimum ok. 20)", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TOKENS_PER_PARAM.forEach { r -> Pill("×$r", ratio == r) { ratio = r } }
        }
        Text("Dane", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        datasets.forEach { d ->
            val sel = dataset == d.optString("id")
            Column(Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(6.dp))
                .background(if (sel) Tv.Chip else Color.Transparent)
                .then(Modifier.padding(8.dp))) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = sel, onClick = { dataset = d.optString("id") })
                    Column(Modifier.weight(1f)) {
                        Text(d.optString("name"), color = Color.White, fontSize = 13.sp)
                        Text("${fmtUsd(d.optDouble("usd_per_b"))} USD / mld tokenów · jakość ×${fmtNum(d.optDouble("quality"), 2)} · maks. ${tokensLabel(d.optDouble("max_b") * 1e9)}", color = Tv.Muted, fontSize = 11.sp)
                        Text(d.optString("note"), color = Tv.Muted, fontSize = 11.sp)
                    }
                }
            }
        }
        TvInput("Nazwa modelu", name, { if (it.length <= 40) name = it }, Modifier.padding(top = 10.dp), placeholder = "np. Orzeł-1")
        val e = est
        if (e != null) {
            Column(Modifier.padding(top = 10.dp)) {
                TvKv("Dane do treningu", tokensLabel(e.optDouble("tokens")) + " tokenów")
                TvKv("Obliczenia", "${fmtNum(e.optDouble("flops") / 1e18, 2)} EFLOP")
                TvKv("Pamięć do treningu", "${fmtNum(e.optDouble("memory_gb"), 0)} GB / ${cluster.optInt("vram_gb")} GB",
                    valueColor = if (e.optBoolean("fits")) Tv.Light else Tv.Down)
                TvKv("Czas na Twoim klastrze", e.optDouble("hours", Double.NaN).let { if (it.isNaN()) "—" else hoursLabel(it) })
                TvKv("Koszt danych", fmtUsd(e.optDouble("data_cost")) + " USD")
                TvKv("Przewidywany wynik", "${fmtNum(e.optDouble("score"), 1)}/100 (strata ${fmtNum(e.optDouble("loss"), 3)})", valueColor = Tv.Gold)
            }
        }
        val fits = e?.optBoolean("fits") ?: false
        val tooMuchData = datasets.firstOrNull { it.optString("id") == dataset }?.let { tokensB > it.optDouble("max_b") } ?: false
        if (!fits && e != null) Text("Model nie zmieści się w pamięci kart. Wybierz mniejszy albo dołóż karty o większej pamięci.",
            color = Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        if (tooMuchData) Text("Ten zbiór danych jest za mały na tyle tokenów.", color = Tv.Down, fontSize = 12.sp)
        Button(onClick = {
            onTrain(JSONObject().put("name", name.trim()).put("params_b", paramsB).put("tokens_b", tokensB).put("dataset", dataset))
        }, enabled = !busy && fits && !tooMuchData && name.trim().length >= 2, shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(40.dp)) {
            Text("Kup dane i trenuj", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ModelsCard(
    models: List<JSONObject>, lastHour: JSONObject?, revenueTotal: Double, busy: Boolean,
    onDeploy: (Int, Double) -> Unit, onUndeploy: (Int) -> Unit, onDelete: (Int) -> Unit,
) {
    TvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Twoje modele", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("przychód łącznie ${fmtUsd(revenueTotal)} USD", color = Tv.Muted, fontSize = 11.sp)
        }
        if (lastHour != null) Text("Ostatnia godzina: udział w rynku ${fmtNum(lastHour.optDouble("share") * 100, 1)}%, ${tokensLabel(lastHour.optDouble("tokens"))} tokenów, ${fmtUsd(lastHour.optDouble("revenue"))} USD",
            color = Tv.Up, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        if (models.isEmpty()) Text("Brak wytrenowanych modeli.", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        models.forEach { m ->
            val id = m.optInt("id")
            var price by remember(id) { mutableStateOf(plainNum(m.optDouble("price", 1.0).toString())) }
            HorizontalDivider(color = Tv.Line, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(m.optString("name"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("${paramsLabel(m.optDouble("params"))} parametrów · ${tokensLabel(m.optDouble("tokens"))} tokenów · ${m.optString("created")}",
                        color = Tv.Muted, fontSize = 11.sp)
                }
                Text("${fmtNum(m.optDouble("score"), 1)}/100", color = Tv.Gold, fontSize = 15.sp, fontFamily = AiMono)
            }
            if (m.optBoolean("deployed")) {
                Text("Udostępniony po ${fmtUsd(m.optDouble("price"))} USD / 1 mln tokenów · zarobił ${fmtUsd(m.optDouble("revenue"))} USD",
                    color = Tv.Up, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                m.optString("serving_note").takeIf { it.isNotBlank() }?.let { Text(it, color = Tv.Down, fontSize = 12.sp) }
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TvInput("Cena (USD / 1 mln tokenów)", price, { price = it.replace(',', '.') }, Modifier.weight(1f), keyboard = KeyboardType.Decimal)
                val p = price.toDoubleOrNull()
                Button(onClick = { p?.let { onDeploy(id, it) } }, enabled = !busy && p != null && p in 0.05..100.0,
                    shape = RoundedCornerShape(6.dp)) { Text(if (m.optBoolean("deployed")) "Zmień cenę" else "Udostępnij", fontSize = 13.sp) }
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (m.optBoolean("deployed")) TextButton(onClick = { onUndeploy(id) }, enabled = !busy) { Text("Wycofaj", fontSize = 12.sp) }
                TextButton(onClick = { onDelete(id) }, enabled = !busy) { Text("Usuń", color = Tv.Down, fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun MarketCard(market: List<JSONObject>) {
    TvCard {
        Text("Rynek modeli", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Klienci wybierają według jakości i ceny. Laboratoria spoza gry co dzień się poprawiają.",
            color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        market.forEach { o ->
            val mine = o.optBoolean("mine")
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(o.optString("name"), color = if (mine) Tv.Gold else Color.White, fontSize = 13.sp, translate = o.optBoolean("npc"))
                    Text(if (o.optBoolean("npc")) "laboratorium spoza gry" else "gracz ${o.optString("owner")}",
                        color = Tv.Muted, fontSize = 11.sp)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${fmtNum(o.optDouble("score"), 1)}/100 · ${fmtUsd(o.optDouble("price"))} USD", color = Tv.Light, fontSize = 12.sp, fontFamily = AiMono)
                    Text("udział ${fmtNum(o.optDouble("share") * 100, 1)}%", color = Tv.Muted, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun HowItWorks() {
    var open by remember { mutableStateOf(false) }
    TvCard {
        Text(if (open) "Jak to działa? ▲" else "Jak to działa? ▼", color = Tv.Gold, fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 4.dp))
        if (open) Text(
            "Koszt treningu to ok. 6 × parametry × tokeny operacji. Jakość opisuje prawo skalowania Chinchilla: błąd maleje z rozmiarem modelu i ilością danych, a najlepiej wydać budżet na ok. 20 tokenów na parametr. Trening potrzebuje ok. 16 bajtów pamięci kart na parametr (wagi, gradienty, stan optymalizatora), więc to pamięć, a nie sama moc, ogranicza rozmiar modelu. Karty profesjonalne mają więcej pamięci i lepiej wykorzystują moc; w ramie górniczej karty łączą risery PCIe x1, więc każda kolejna wnosi coraz mniej, a w serwerze z NVLink skalowanie jest prawie liniowe. Gdy klaster trenuje, nie obsługuje klientów. Bezczynne karty biorą ok. 15% mocy, ale prąd i ciepło liczą się jak w kopalni.",
            color = Tv.Muted, fontSize = 12.sp)
    }
}
