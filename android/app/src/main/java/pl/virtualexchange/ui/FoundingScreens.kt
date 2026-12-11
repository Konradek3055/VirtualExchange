package pl.virtualexchange.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.objects

/*
 * Zakładanie firmy krok po kroku i jej formalności. Wybory i ich skutki liczy serwer (app/founding.py),
 * offline ten sam kod w local/Founding.kt – ekran tylko pokazuje opcje, podgląd kosztów i stan urzędowy.
 */

private val SECTOR_LABELS = listOf("technology" to "Technologia", "industry" to "Przemysł", "consumer" to "Handel",
    "food" to "Żywność", "services" to "Usługi")

private fun JSONArray?.strings(): List<String> = this?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

private fun money(s: String): String = fmtUsd(s.toDoubleOrNull() ?: 0.0)

/** „2.000” → „2”, „1.380” → „1.38”. */
private fun mult(s: String): String = s.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: s

/** Iloczyn mnożników („1.6” × „1.25” → „2”) do pokazania łącznego wpływu kraju i siedziby. */
private fun times(a: String, b: String): String =
    (a.toBigDecimalOrNull() ?: java.math.BigDecimal.ONE).multiply(b.toBigDecimalOrNull() ?: java.math.BigDecimal.ONE)
        .stripTrailingZeros().toPlainString()

/** 0.26375 → „26,375%”, 0.19 → „19%”. */
private fun pctLabel(rate: Double): String =
    java.math.BigDecimal(rate * 100).setScale(3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',') + "%"

/** Karta wyboru: tytuł, opis skutków, dodatkowe liczby; wyszarzona, gdy wybór nie pasuje. */
@Composable
private fun ChoiceCard(title: String, note: String, selected: Boolean, enabled: Boolean, extra: String = "", onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp)).animateContentSize()
            .background(if (selected) Color(0xFF2A2410) else Tv.Chip)
            .border(1.dp, if (selected) Tv.Gold else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = if (enabled) Color.White else Tv.Muted, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f))
            if (selected) Text("✓", color = Tv.Gold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        if (extra.isNotEmpty()) Text(extra, color = if (enabled) Tv.Gold else Tv.Muted, fontSize = 11.sp,
            modifier = Modifier.padding(top = 3.dp))
        Text(if (enabled) note else "Niedostępne: $note", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
    }
}

/** Zwarta lista krajów: szukajka, filtr regionu i jeden wiersz na kraj. */
@Composable
private fun CountryPicker(countries: List<JSONObject>, selectedId: String, onSelect: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var region by remember { mutableStateOf("") }
    val regions = remember(countries) { countries.map { it.optString("region") }.distinct() }
    val q = query.trim().lowercase()
    val shown = countries.filter { c ->
        (region.isEmpty() || c.optString("region") == region) &&
            (q.isEmpty() || c.optString("label").lowercase().contains(q) || c.optString("id").lowercase() == q ||
                I18n.tr(c.optString("label")).lowercase().contains(q))
    }
    Text("Zmień kraj", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
    TvInput("", query, { query = it }, placeholder = "Szukaj kraju", modifier = Modifier.padding(top = 4.dp))
    Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Pill("Wszystkie", region.isEmpty()) { region = "" }
        regions.forEach { r -> Pill(r, region == r) { region = if (region == r) "" else r } }
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(10.dp)).background(Tv.Chip).animateContentSize(),
    ) {
        if (shown.isEmpty()) Text("Brak kraju o tej nazwie", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
        shown.forEachIndexed { i, c ->
            val id = c.optString("id")
            val selected = id == selectedId
            if (i > 0) HorizontalDivider(color = Tv.Line, thickness = 0.5.dp)
            Row(
                Modifier.fillMaxWidth().background(if (selected) Color(0xFF2A2410) else Color.Transparent)
                    .clickable { onSelect(id) }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(c.optString("flag"), fontSize = 18.sp, translate = false)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(c.optString("label"), color = Color.White, fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    Text("płace ×${c.optString("wage")} · klienci ×${c.optString("demand")}", color = Tv.Muted, fontSize = 11.sp)
                }
                if (selected) Text("✓", color = Tv.Gold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun StepTitle(text: String, hint: String = "") {
    Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
    if (hint.isNotEmpty()) Text(hint, color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
}

/** Katalog wyborów (siedziby, lokale, podatki, umowy) – z serwera albo z gry offline. */
@Composable
fun rememberFoundingOptions(): JSONObject? {
    var options by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Api.offline) {
        options = try { Api.getObject("founding/options") } catch (_: Exception) { null }
    }
    return options
}

/**
 * Ten sam biznes we wszystkich krajach (founding/compare): koszt pierwszego roku przy przykładowych liczbach,
 * opłaty, czas rejestracji, podatek i składki, podatek od wypłaty i wielkość rynku. Dotknięcie wiersza wybiera kraj.
 */
@Composable
private fun CountryComparison(form: String, sector: String, premises: String, selected: String,
                              onForm: (String) -> Unit, onPick: (String) -> Unit) {
    var revenue by remember { mutableStateOf("30000") }
    var expense by remember { mutableStateOf("20000") }
    var rows by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    var sortByMarket by remember { mutableStateOf(false) }
    LaunchedEffect(form, sector, premises, revenue, expense) {
        error = ""
        try {
            val body = JSONObject().put("legal_form", form).put("sector", sector).put("premises", premises)
                .put("sample_revenue", revenue.ifBlank { "0" }).put("sample_expense", expense.ifBlank { "0" })
            rows = Api.postArray("founding/compare", body).objects()
        } catch (e: Exception) { error = e.message ?: "Nie udało się porównać krajów" }
    }
    // Obramowany blok zamiast karty w karcie (kreator już leży na karcie – to samo tło dawało dziwne wcięcie).
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp))
        .border(1.dp, Tv.Line, RoundedCornerShape(10.dp)).padding(10.dp).animateContentSize()) {
        Text("Porównanie krajów", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text("Ten sam biznes (branża i lokal z kreatora) – koszt pierwszego roku gry: opłaty, czynsz i składki przez rok oraz podatek od przykładowego roku.",
            color = Tv.Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 2.dp))
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("jdg" to "Jednoosobowa", "sp_zoo" to "Spółka").forEach { (id, label) ->
                OutlinedButton(onClick = { onForm(id) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 6.dp)) {
                    Text(if (form == id) "✓ $label" else label, fontSize = 11.sp)
                }
            }
            OutlinedButton(onClick = { sortByMarket = !sortByMarket }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 6.dp)) {
                Text(if (sortByMarket) "Wg rynku" else "Wg kosztu", fontSize = 11.sp)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvInput("Przychód w roku (USD)", revenue, { revenue = it.filter(Char::isDigit).take(9) },
                modifier = Modifier.weight(1f), keyboard = KeyboardType.Number)
            TvInput("Koszty w roku (USD)", expense, { expense = it.filter(Char::isDigit).take(9) },
                modifier = Modifier.weight(1f), keyboard = KeyboardType.Number)
        }
        if (error.isNotEmpty()) Text(error, color = Tv.Down, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        val list = rows
        if (list == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp), color = Tv.Gold, trackColor = Tv.Chip)
            return@Column
        }
        val sorted = if (sortByMarket) list.sortedByDescending { it.optString("demand_mult").toDoubleOrNull() ?: 0.0 }
            else list.sortedBy { it.optString("first_year").toDoubleOrNull() ?: Double.MAX_VALUE }
        val cheapest = sorted.firstOrNull { !it.has("error") }?.optString("country")
        sorted.forEach { r ->
            val id = r.optString("country")
            Column(
                Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (id == selected) Color(0xFF2A2410) else Tv.Chip)
                    .clickable(enabled = !r.has("error")) { onPick(id) }.padding(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${r.optString("flag")} ${r.optString("country_label")}", color = Color.White, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (r.has("error")) Text("niedostępne", color = Tv.Muted, fontSize = 11.sp)
                    else Text("${money(r.optString("first_year"))} USD", color = if (id == cheapest && !sortByMarket) Tv.Up else Tv.Gold,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                if (r.has("error")) {
                    Text(r.optString("error"), color = Tv.Muted, fontSize = 10.sp)
                } else {
                    Text("${r.optString("legal_label")} · rejestracja ${r.optInt("hours")} h · opłaty ${money(r.optString("fees"))} USD",
                        color = Tv.Muted, fontSize = 10.sp)
                    val ins = r.optString("sample_insurance").toDoubleOrNull() ?: 0.0
                    Text("podatek ${money(r.optString("sample_tax"))} USD" + (if (ins > 0) " + ${r.optString("insurance_label")} ${fmtUsd(ins)} USD" else "") +
                        " · czynsz i stałe składki ${money(r.optString("fixed_year"))} USD/rok", color = Tv.Muted, fontSize = 10.sp)
                    val wd = r.optString("withdraw_tax").toDoubleOrNull() ?: 0.0
                    Text("klienci ×${mult(r.optString("demand_mult"))} · płace ×${mult(r.optString("wage_mult"))}" +
                        (if (form == "sp_zoo") " · wypłata ${if (wd > 0) pctLabel(wd) else "0%"}" else "") +
                        r.optString("ubo").let { if (it.isNotEmpty()) " · $it" else "" }, color = Tv.Muted, fontSize = 10.sp)
                }
            }
        }
    }
}

/** Kreator: forma i branża → siedziba i lokal → podatki (i umowa spółki) → dane → podsumowanie z kosztami. */
@Composable
fun FoundingWizard(store: Store, scope: CoroutineScope, options: JSONObject?, limitReached: Boolean, onCreated: () -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    var countryId by remember { mutableStateOf("pl") }
    var form by remember { mutableStateOf("jdg") }
    var sector by remember { mutableStateOf("services") }
    var seat by remember { mutableStateOf("miasto") }
    var premises by remember { mutableStateOf("biuro") }
    var tax by remember { mutableStateOf("liniowy") }
    var contract by remember { mutableStateOf("s24") }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var capital by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<JSONObject?>(null) }
    var previewError by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showCompare by remember { mutableStateOf(false) }

    if (options == null) {
        Text("Wczytywanie opcji zakładania firmy…", color = Tv.Muted, fontSize = 12.sp)
        return
    }
    val countries = options.optJSONArray("countries").objects()
    val country = countries.firstOrNull { it.optString("id") == countryId } ?: countries.firstOrNull() ?: return
    val forms = country.optJSONArray("forms").objects()
    val seats = country.optJSONArray("seats").objects()
    val premisesList = options.optJSONArray("premises").objects()
    val taxes = country.optJSONArray("tax_forms").objects()
    val contracts = country.optJSONArray("contracts").objects()
    fun seatOk(o: JSONObject) = sector in o.optJSONArray("sectors").strings()
    fun premisesOk(o: JSONObject) = form in o.optJSONArray("forms").strings() && sector in o.optJSONArray("sectors").strings()
    fun taxOk(o: JSONObject) = form in o.optJSONArray("forms").strings()
    // Po zmianie kraju, formy lub branży poprzednie wybory mogą przestać pasować – wracamy do pierwszego dozwolonego.
    LaunchedEffect(countryId, form, sector) {
        if (seats.firstOrNull { it.optString("id") == seat }?.let(::seatOk) != true) seat = "miasto"
        if (premisesList.firstOrNull { it.optString("id") == premises }?.let(::premisesOk) != true)
            premises = premisesList.firstOrNull(::premisesOk)?.optString("id") ?: "biuro"
        if (taxes.firstOrNull { it.optString("id") == tax }?.let(::taxOk) != true)
            tax = forms.firstOrNull { it.optString("id") == form }?.optString("tax") ?: tax
        if (contracts.none { it.optString("id") == contract }) contract = contracts.firstOrNull()?.optString("id") ?: ""
    }
    val minCapital = forms.firstOrNull { it.optString("id") == form }?.optString("min_capital") ?: "0"
    fun body() = JSONObject().put("country", countryId).put("name", name.trim()).put("description", description.trim()).put("sector", sector)
        .put("legal_form", form).put("seat", seat).put("premises", premises).put("tax_form", tax)
        .put("contract", if (form == "sp_zoo" && contracts.isNotEmpty()) contract else "").put("capital", capital.trim().ifEmpty { minCapital })
    val courtChecks = form == "sp_zoo" && contract == "s24" && contracts.any { it.optString("id") == "s24" }
    val seatRent = seats.firstOrNull { it.optString("id") == seat }?.optString("rent")?.toDoubleOrNull() ?: 1.0

    val titles = listOf("Kraj", "Forma", "Miejsce", "Podatki", "Dane", "Podsumowanie")
    TvTabs(titles.mapIndexed { i, t -> "${i + 1}. $t" }, step, { step = it })
    // Kroki przesuwają się w stronę, w którą idzie gracz (dalej – z prawej, wstecz – z lewej).
    AnimatedContent(
        targetState = step,
        transitionSpec = {
            val dir = if (targetState > initialState) 1 else -1
            (slideInHorizontally(tween(260)) { it / 6 * dir } + fadeIn(tween(220))) togetherWith
                (slideOutHorizontally(tween(200)) { -it / 6 * dir } + fadeOut(tween(160)))
        },
        label = "krok kreatora",
    ) { current ->
    Column {
    when (current) {
        0 -> {
            StepTitle("Kraj rejestracji", "Prawo kraju decyduje o urzędach, podatkach, składkach właściciela i kosztach. Uproszczone, stan na 2026.")
            OutlinedButton(onClick = { showCompare = !showCompare }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(if (showCompare) "Ukryj porównanie krajów" else "Porównaj kraje dla tego biznesu", fontSize = 12.sp)
            }
            if (showCompare) CountryComparison(form, sector, premises, countryId, { form = it }) { id ->
                countryId = id
                showCompare = false
            }
            // Wybrany kraj z pełnym opisem, pod nim zwarta lista do zmiany (szukajka i regiony zamiast 15 dużych kart).
            ChoiceCard("${country.optString("flag")} ${country.optString("label")}", country.optString("note"), true, true,
                "płace ×${country.optString("wage")} · czynsz ×${country.optString("rent")} · klienci ×${country.optString("demand")}") {}
            CountryPicker(countries, countryId) { countryId = it }
        }
        1 -> {
            StepTitle("Forma prawna", "Od niej zależą podatki, składki właściciela, formalności i możliwość wejścia na giełdę.")
            forms.forEach { f ->
                ChoiceCard(f.optString("label"), f.optString("note"), form == f.optString("id"), true,
                    "Minimalny kapitał: ${money(f.optString("min_capital"))} USD") { form = f.optString("id") }
            }
            StepTitle("Branża")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SECTOR_LABELS.forEach { (key, label) ->
                    OutlinedButton(onClick = { sector = key }, modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 7.dp)) {
                        Text(if (sector == key) "✓ $label" else label, fontSize = 9.sp, maxLines = 1)
                    }
                }
            }
        }
        2 -> {
            StepTitle("Siedziba", "Wpływa na płace, czynsz i liczbę klientów (razem z poziomem kosztów kraju).")
            seats.forEach { s ->
                ChoiceCard(s.optString("label"), s.optString("note"), seat == s.optString("id"), seatOk(s),
                    "płace ×${times(country.optString("wage"), s.optString("wage"))} · czynsz ×${times(country.optString("rent"), s.optString("rent"))}" +
                        " · klienci ×${times(country.optString("demand"), s.optString("demand"))}") {
                    seat = s.optString("id")
                }
            }
            StepTitle("Lokal", "Czynsz płacisz co godzinę gry; lokal ogranicza liczbę pracowników.")
            premisesList.forEach { p ->
                val rent = (p.optString("rent").toDoubleOrNull() ?: 0.0) * seatRent * (country.optString("rent").toDoubleOrNull() ?: 1.0)
                ChoiceCard(p.optString("label"), p.optString("note"), premises == p.optString("id"), premisesOk(p),
                    "czynsz ${fmtUsd(rent)} USD/h · do ${p.optInt("max_employees")} osób") { premises = p.optString("id") }
            }
        }
        3 -> {
            StepTitle("Forma opodatkowania", "Podatek rozliczany co 24 h gry. Zmiana możliwa tylko na początku roku podatkowego.")
            taxes.filter(::taxOk).forEach { t ->
                ChoiceCard(t.optString("label"), t.optString("note"), tax == t.optString("id"), true) { tax = t.optString("id") }
            }
            if (form == "jdg") country.optJSONObject("insurance")?.let { ins ->
                StepTitle("Składki właściciela: ${ins.optString("label")}", ins.optString("note"))
            }
            if (form == "sp_zoo") country.optJSONObject("ubo")?.let { u ->
                StepTitle("Rejestr beneficjentów: ${u.optString("register")}",
                    "Po rejestracji masz ${u.optInt("deadline")} h gry na zgłoszenie, inaczej kara ${money(u.optString("fine"))} USD.")
            }
            if (form == "sp_zoo") StepTitle("Wypłata zysku", country.optString("dividend_label"))
            if (form == "sp_zoo" && contracts.isNotEmpty()) {
                StepTitle("Umowa spółki", "Opłaty za umowę i wpis do rejestru oraz czas rejestracji.")
                contracts.forEach { c ->
                    ChoiceCard(c.optString("label"), c.optString("note"), contract == c.optString("id"), true,
                        "${money(c.optString("fee"))} USD · ${c.optInt("hours")} h gry") { contract = c.optString("id") }
                }
            }
        }
        4 -> {
            StepTitle("Dane do rejestru")
            TvInput("Nazwa firmy", name, { name = it.take(60) }, placeholder = "np. Nova Robotics")
            Spacer(Modifier.height(8.dp))
            TvInput("Przedmiot działalności (opis)", description, { description = it.take(500) },
                placeholder = "Czym dokładnie zajmie się firma?")
            Text("${description.trim().length}/500 znaków" +
                if (courtChecks) " · sąd wymaga co najmniej 40" else "",
                color = if (courtChecks && description.trim().length < 40) Tv.Gold else Tv.Muted,
                fontSize = 10.sp, modifier = Modifier.padding(top = 3.dp))
            Spacer(Modifier.height(8.dp))
            TvInput("Kapitał startowy (USD)", capital,
                { capital = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }.replace(',', '.') },
                keyboard = KeyboardType.Decimal, placeholder = minCapital)
            Text("Kapitał trafia do kasy firmy. Opłaty urzędowe płacisz osobno przy złożeniu wniosku.",
                color = Tv.Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 3.dp))
        }
        else -> {
            LaunchedEffect(Unit) {
                preview = null; previewError = ""
                try { preview = Api.post("founding/preview", body()) }
                catch (e: Exception) { previewError = e.message ?: "Nie udało się policzyć kosztów" }
            }
            StepTitle("Podsumowanie wniosku: ${country.optString("flag")} ${country.optString("label")}")
            if (previewError.isNotEmpty()) Text(previewError, color = Tv.Down, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            preview?.let { p ->
                TvKv("Opłaty urzędowe", "${money(p.optString("fees"))} USD")
                TvKv("Kapitał do kasy firmy", "${money(p.optString("capital"))} USD")
                TvKv("Razem z Twojego konta", "${money(p.optString("total"))} USD", Tv.Gold)
                TvKv("Rejestracja", "ok. ${p.optInt("hours")} h gry")
                TvKv("Czynsz", "${money(p.optString("rent_hour"))} USD/h")
                if (form == "jdg") {
                    val now = p.optString("insurance_hour").toDoubleOrNull() ?: 0.0
                    val full = p.optString("insurance_hour_full").toDoubleOrNull() ?: 0.0
                    TvKv(p.optString("insurance_label"),
                        if (full > 0) (if (full > now) "${fmtUsd(now)} USD/h na start, potem do ${fmtUsd(full)}" else "${fmtUsd(now)} USD/h")
                        else "od zysku przy rozliczeniu")
                }
                TvKv("Wypłata dla właściciela", p.optString("dividend_label"))
                TvKv("Płace / klienci", "×${mult(p.optString("wage_mult"))} / ×${mult(p.optString("demand_mult"))}")
                TvKv("Maks. pracowników", p.optInt("max_employees").toString())
                TvKv("Podatek", p.optString("tax_label"))
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Tv.Line)
                Text("Formalności", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                p.optJSONArray("steps").objects().forEach { s ->
                    val fee = s.optString("fee").toDoubleOrNull() ?: 0.0
                    Text("• ${s.optString("label")} – ${s.optInt("hours")} h" + (if (fee > 0) ", ${fmtUsd(fee)} USD" else "") +
                        if (!s.optBoolean("required")) " (po rejestracji)" else "",
                        color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
                }
                p.optJSONArray("warnings").strings().forEach {
                    Text("⚠ $it", color = Tv.Gold, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
            Button(
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            Api.post("companies/private", body())
                            store.message = "Wniosek złożony. Śledź formalności na karcie firmy."
                            name = ""; description = ""; capital = ""; step = 0
                            try { store.refreshAccount() } catch (_: Exception) { }
                            onCreated()
                        } catch (e: Exception) {
                            store.message = e.message ?: "Nie udało się złożyć wniosku."
                        } finally { busy = false }
                    }
                },
                enabled = !busy && !limitReached && preview != null,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold), shape = RoundedCornerShape(11.dp),
            ) {
                Text(if (busy) "SKŁADANIE…" else if (limitReached) "LIMIT FIRM WYKORZYSTANY" else "ZŁÓŻ WNIOSEK",
                    color = Color(0xFF181A20), fontWeight = FontWeight.Bold)
            }
        }
    }
    }
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (step > 0) OutlinedButton(onClick = { step-- }, modifier = Modifier.weight(1f)) { Text("Wstecz", fontSize = 12.sp) }
        if (step < titles.size - 1) Button(onClick = { step++ }, modifier = Modifier.weight(1f),
            enabled = step != 4 || name.trim().length in 3..60,
            colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold)) {
            Text("Dalej", color = Color(0xFF181A20), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun statusLine(o: JSONObject): Pair<String, Color> = when (o.optString("status")) {
    "done" -> "✓ załatwione" to Tv.Up
    "in_progress" -> "⏳ w toku – ${o.optInt("hours_left")} h" to Tv.Blue
    "waiting" -> "• czeka na poprzednie kroki" to Tv.Muted
    "notice" -> "! wezwanie do uzupełnienia" to Tv.Gold
    "todo" -> "✎ do zgłoszenia – zostało ${o.optInt("deadline")} h" to Tv.Gold
    "late" -> "⚠ po terminie" to Tv.Down
    else -> o.optString("status") to Tv.Muted
}

/** Formalności, podatki, lokal i wypłaty prywatnej firmy (decyzje gracza z konsekwencjami). */
@Composable
fun FormalitiesCard(state: JSONObject, options: JSONObject?, busy: Boolean, onAction: (String, JSONObject, String) -> Unit) {
    val id = state.optString("business_id")
    val stage = state.optString("stage")
    var amend by remember(id) { mutableStateOf(state.optString("description")) }
    var withdraw by remember(id) { mutableStateOf("") }
    var showPremises by remember(id) { mutableStateOf(false) }
    var showTax by remember(id) { mutableStateOf(false) }
    val obligations = state.optJSONArray("obligations").objects()
    // Pulsowanie statusów, które czekają na gracza (wezwanie sądu, zgłoszenie z terminem, spóźnienie).
    val pulse by rememberInfiniteTransition(label = "obowiązki").animateFloat(
        initialValue = 1f, targetValue = 0.45f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "puls")
    TvCard(Modifier.animateContentSize()) {
        Text("Formalności i finanse firmy", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("${state.optString("country_flag")} ${state.optString("country_label")} · ${state.optString("seat_label")} · ${state.optString("premises_label")}" +
            state.optString("contract_label").let { if (it.isNotEmpty()) " · $it" else "" },
            color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        if (obligations.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Tv.Line)
            obligations.forEach { o ->
                val (line, color) = statusLine(o)
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(o.optString("label"), color = Color.White, fontSize = 12.sp)
                        if (o.optString("note").isNotEmpty()) Text(o.optString("note"), color = Tv.Muted, fontSize = 10.sp)
                    }
                    val status = o.optString("status")
                    Text(line, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                        modifier = if (status in listOf("notice", "todo", "late")) Modifier.alpha(pulse) else Modifier)
                }
                // Krok w urzędzie trwa – pasek „w toku”, żeby było widać, że gra go liczy.
                if (o.optString("status") == "in_progress")
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 3.dp).height(2.dp),
                        color = Tv.Blue, trackColor = Tv.Chip)
                when (o.optString("status")) {
                    "notice" -> {
                        TvInput("Poprawiony opis działalności", amend, { amend = it.take(500) })
                        Text("${amend.trim().length}/40+ znaków", color = Tv.Muted, fontSize = 10.sp)
                        Button(onClick = { onAction("amend", JSONObject().put("description", amend.trim()), "Poprawka złożona w sądzie.") },
                            enabled = !busy && amend.trim().length >= 40, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold)) {
                            Text("Złóż poprawkę", color = Color(0xFF181A20), fontWeight = FontWeight.SemiBold)
                        }
                    }
                    "todo", "late" -> Button(
                        onClick = { onAction("submit", JSONObject().put("step", o.optString("id")), "Zgłoszenie wysłane.") },
                        enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold)) {
                        Text("Złóż zgłoszenie", color = Color(0xFF181A20), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        if (stage == "REGISTERING") return@TvCard
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Tv.Line)
        val debt = state.optString("tax_debt").toDoubleOrNull() ?: 0.0
        TvKv("Podatek", state.optString("tax_label"))
        TvKv("Najbliższe rozliczenie", "za ${state.optInt("tax_next_in")} h · dochód okresu ${money(state.optString("tax_period_profit"))} USD")
        TvKv("Ostatni podatek / zapłacono łącznie", "${money(state.optString("tax_last"))} / ${money(state.optString("tax_paid_total"))} USD")
        if ((state.optString("tax_loss_carry").toDoubleOrNull() ?: 0.0) > 0)
            TvKv("Strata do odliczenia", "${money(state.optString("tax_loss_carry"))} USD")
        if (debt > 0) TvKv("Zaległy podatek (blokuje wypłaty i IPO)", "${fmtUsd(debt)} USD", Tv.Down)
        val insLabel = state.optString("insurance_label")
        if (insLabel.isNotEmpty() && (state.optString("insurance_hour").toDoubleOrNull() ?: 0.0) > 0)
            TvKv("Czynsz + $insLabel", "${money(state.optString("rent_hour"))} + ${money(state.optString("insurance_hour"))} USD/h")
        else TvKv("Czynsz", "${money(state.optString("rent_hour"))} USD/h")
        if ((state.optString("tax_last_insurance").toDoubleOrNull() ?: 0.0) > 0)
            TvKv("Ostatnio $insLabel od zysku", "${money(state.optString("tax_last_insurance"))} USD")
        TvKv("Pracownicy / limit lokalu", "${state.optInt("employees")} / ${state.optInt("max_employees")}")
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showPremises = !showPremises }, modifier = Modifier.weight(1f)) { Text("Zmień lokal", fontSize = 11.sp) }
            OutlinedButton(onClick = { showTax = !showTax }, modifier = Modifier.weight(1f),
                enabled = state.optBoolean("tax_change_open")) {
                Text(if (state.optBoolean("tax_change_open")) "Zmień podatek" else "Podatek: za ${state.optInt("tax_year_left")} h", fontSize = 11.sp)
            }
        }
        if (showPremises) options?.optJSONArray("premises").objects().forEach { p ->
            val ok = state.optString("legal_form") in p.optJSONArray("forms").strings() &&
                state.optString("sector") in p.optJSONArray("sectors").strings() &&
                state.optInt("employees") <= p.optInt("max_employees")
            ChoiceCard(p.optString("label"), p.optString("note"), state.optString("premises") == p.optString("id"), ok && !busy,
                "do ${p.optInt("max_employees")} osób · kaucja i przeprowadzka = 12 h czynszu") {
                if (state.optString("premises") != p.optString("id"))
                    onAction("premises", JSONObject().put("premises", p.optString("id")), "Firma przeniesiona.")
            }
        }
        if (showTax && state.optBoolean("tax_change_open")) options?.optJSONArray("tax_forms").objects()
            .filter { state.optString("legal_form") in it.optJSONArray("forms").strings() }.forEach { t ->
                ChoiceCard(t.optString("label"), t.optString("note"), state.optString("tax_form") == t.optString("id"), !busy) {
                    if (state.optString("tax_form") != t.optString("id"))
                        onAction("tax_form", JSONObject().put("tax_form", t.optString("id")), "Zmieniono formę opodatkowania.")
                }
            }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Tv.Line)
        val rate = state.optString("withdraw_tax_rate").toDoubleOrNull() ?: 0.0
        Text(if (rate > 0) "Wypłata dla właściciela (podatek ${pctLabel(rate)} potrąca urząd)"
            else "Wypłata dla właściciela (działalność jednoosobowa – bez dodatkowego podatku)", color = Color.White, fontSize = 12.sp)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvInput("", withdraw, { withdraw = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }.replace(',', '.') },
                modifier = Modifier.weight(1f), keyboard = KeyboardType.Decimal, placeholder = "kwota USD")
            Button(onClick = { onAction("withdraw", JSONObject().put("amount", withdraw.trim()), "Wypłacono środki z firmy."); withdraw = "" },
                enabled = !busy && (withdraw.toDoubleOrNull() ?: 0.0) > 0 && debt <= 0,
                colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold)) {
                Text("Wypłać", color = Color(0xFF181A20), fontWeight = FontWeight.SemiBold)
            }
        }
        val amount = withdraw.toDoubleOrNull() ?: 0.0
        if (amount > 0 && rate > 0) Text("Na konto trafi ${fmtUsd(amount * (1 - rate))} USD", color = Tv.Muted, fontSize = 10.sp)
    }
}
