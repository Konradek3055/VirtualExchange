package pl.virtualexchange.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.objects
import java.util.Locale

@Composable
fun TvCompanyTab(store: Store, scope: CoroutineScope) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var startupCapital by remember { mutableStateOf("5000") }
    var sector by remember { mutableStateOf("technology") }
    var legalForm by remember { mutableStateOf("sp_zoo") }
    var creating by remember { mutableStateOf(false) }
    var formOpen by remember { mutableStateOf<Boolean?>(null) }
    var privateCompanies by remember { mutableStateOf(listOf<JSONObject>()) }
    var developments by remember { mutableStateOf<Map<String, JSONObject>>(emptyMap()) }
    var devErrors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var privateError by remember { mutableStateOf("") }
    var busyCompany by remember { mutableStateOf("") }
    var busyPrivateAction by remember { mutableStateOf("") }
    var productionKey by remember { mutableStateOf<String?>(null) }
    var productionTab by remember { mutableIntStateOf(0) }
    val companies = store.assets.filter { !it.isNull("creator_id") }
    val mine = companies.filter { it.optInt("creator_id", -1) == store.userId }
    val privateLimitReached = mine.size + privateCompanies.size >= 5

    fun runCompanyAction(ticker: String, endpoint: String, payload: JSONObject, success: String) {
        if (busyCompany.isNotEmpty()) return
        busyCompany = ticker
        scope.launch {
            try {
                val result = Api.post("companies/" + ticker + "/" + endpoint, payload)
                developments = developments + (ticker to result)
                store.message = success

                try {
                    store.refreshAccount()
                } catch (refreshError: Exception) {
                    store.message = "$success Saldo nie odświeżyło się — odśwież ekran."
                }

                try {
                    privateCompanies = Api.getArray("companies/private", auth = true).objects()
                } catch (refreshError: Exception) {
                    store.message = "$success Lista firm nie odświeżyła się — odśwież ekran."
                }
            } catch (error: Exception) {
                store.message = error.message ?: "Nie udało się wykonać operacji spółki."
            } finally {
                busyCompany = ""
            }
        }
    }

    LaunchedEffect(store.assets, store.userId) {
        val loaded = mutableMapOf<String, JSONObject>()
        val errors = mutableMapOf<String, String>()
        for (asset in mine) {
            val ticker = asset.optString("symbol")
            try { loaded[ticker] = Api.getObject("companies/" + ticker + "/development", auth = true) }
            catch (e: Exception) {
                // Zostaw ostatnie dane (z nimi wejście do produkcji i badań) i powiedz, że się nie odświeżyły.
                developments[ticker]?.let { loaded[ticker] = it }
                errors[ticker] = "Nie udało się odświeżyć danych spółki: ${e.message ?: "błąd"}"
            }
        }
        developments = loaded
        devErrors = errors
        if (Api.loggedIn) {
            try { privateCompanies = Api.getArray("companies/private", auth = true).objects(); privateError = "" }
            catch (e: Exception) { privateError = "Lista Twoich firm się nie odświeżyła: ${e.message ?: "błąd"}" }
        }
    }
    LaunchedEffect(store.userId, Api.offline) {
        if (Api.loggedIn) {
            while (true) {
                delay(10_000)
                try { privateCompanies = Api.getArray("companies/private", auth = true).objects(); privateError = "" }
                catch (e: Exception) { privateError = "Lista Twoich firm się nie odświeżyła: ${e.message ?: "błąd"}" }
            }
        }
    }

    productionKey?.let { key ->
        ProductionScreen(store, key, productionTab) { productionKey = null; productionTab = 0 }
        return
    }

    LazyColumn(Modifier.fillMaxSize().background(Tv.Bg),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column {
                Text("Firmy i spółki", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text("Zakładaj własne firmy, emituj akcje i obserwuj ich pozycję na giełdzie.",
                    color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        item {
            TvCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    CompanyMetric("Twoje firmy", (mine.size + privateCompanies.size).toString())
                    CompanyMetric("Limit", "5")
                    CompanyMetric("Społeczność", companies.size.toString())
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Tv.Line)
                Text("Rejestracja → działalność → wyniki → IPO. Na giełdę trafia dopiero firma z historią i zyskiem.",
                    color = Tv.Muted, fontSize = 12.sp)
            }
        }
        if (privateError.isNotBlank()) item { Text(privateError, color = Tv.Down, fontSize = 12.sp) }
        if (Api.loggedIn) {
        item {
            TvCard {
                // Formularz zwinięty, gdy gracz ma już firmy – lista firm jest wtedy ważniejsza niż zakładanie kolejnej.
                val open = formOpen ?: (privateCompanies.isEmpty() && mine.isEmpty())
                Row(Modifier.fillMaxWidth().clickable { formOpen = !open }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Załóż nową firmę", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(if (open) "▲" else "▼", color = Tv.Gold, fontSize = 14.sp)
                }
                if (open) {
                Spacer(Modifier.height(9.dp))
                TvInput("Nazwa firmy", name, { name = it }, placeholder = "np. Nova Robotics")
                Spacer(Modifier.height(8.dp))
                TvInput("Opis działalności", description, { description = it }, placeholder = "Czym będzie zajmować się firma?")
                Spacer(Modifier.height(8.dp))
                TvInput("Kapitał startowy USD", startupCapital,
                    { startupCapital = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }.replace(',', '.') },
                    keyboard = KeyboardType.Decimal, placeholder = "5000")
                Text("Forma prawna", color = Tv.Muted, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 10.dp, bottom = 5.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    OutlinedButton(onClick = { legalForm = "jdg" }, modifier = Modifier.weight(1f)) {
                        Text(if (legalForm == "jdg") "✓ JDG" else "JDG", fontSize = 10.sp)
                    }
                    OutlinedButton(onClick = { legalForm = "sp_zoo" }, modifier = Modifier.weight(1f)) {
                        Text(if (legalForm == "sp_zoo") "✓ SP. Z O.O." else "SP. Z O.O.", fontSize = 10.sp)
                    }
                }
                Text("Branża", color = Tv.Muted, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp, bottom = 5.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("technology" to "TECH", "industry" to "PRZEMYSŁ", "consumer" to "HANDEL",
                        "food" to "ŻYWNOŚĆ", "services" to "USŁUGI").forEach { (key, label) ->
                        OutlinedButton(
                            onClick = { sector = key },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 3.dp, vertical = 7.dp),
                        ) {
                            Text(if (sector == key) "✓ $label" else label, fontSize = 8.sp)
                        }
                    }
                }
                Text(
                    if (legalForm == "sp_zoo") "Minimalny kapitał: 5 000 USD • rejestracja: 400 USD"
                    else "Minimalny kapitał: 1 500 USD • rejestracja: 150 USD",
                    color = Tv.Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 8.dp),
                )
                Button(
                    onClick = {
                        creating = true
                        scope.launch {
                            try {
                                Api.post("companies/private", JSONObject()
                                    .put("name", name.trim())
                                    .put("description", description.trim())
                                    .put("capital", startupCapital.trim())
                                    .put("sector", sector)
                                    .put("legal_form", legalForm))
                                store.message = "Firma została zarejestrowana. Trwa przygotowanie do rozpoczęcia działalności."
                                name = ""
                                description = ""
                                startupCapital = if (legalForm == "sp_zoo") "5000" else "1500"
                                try {
                                    privateCompanies = Api.getArray("companies/private", auth = true).objects()
                                } catch (_: Exception) {
                                    store.message = "Firma utworzona. Lista nie odświeżyła się — otwórz ponownie zakładkę Spółki."
                                }
                            } catch (error: Exception) {
                                store.message = error.message ?: "Nie udało się zarejestrować firmy."
                            } finally {
                                creating = false
                            }
                        }
                    },
                    enabled = !creating && !privateLimitReached && name.trim().length in 3..60 &&
                        (startupCapital.toBigDecimalOrNull()?.let {
                            it >= if (legalForm == "sp_zoo") java.math.BigDecimal("5000") else java.math.BigDecimal("1500")
                        } ?: false),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold),
                    shape = RoundedCornerShape(11.dp),
                ) {
                    Text(if (creating) "REJESTRACJA..." else if (privateLimitReached) "LIMIT WYKORZYSTANY" else "ZAREJESTRUJ FIRMĘ",
                        color = Color(0xFF181A20), fontWeight = FontWeight.Bold)
                }
                if (store.message.isNotBlank()) Text(store.message, color = Tv.Muted, fontSize = 11.sp,
                    modifier = Modifier.padding(top = 8.dp))
                if (store.accountError.isNotBlank()) Text("Konto: " + store.accountError, color = Tv.Down,
                    fontSize = 10.sp, modifier = Modifier.padding(top = 5.dp))
                }
            }
        }
        item { Text("Twoje firmy prywatne", color = Tv.Muted, fontSize = 12.sp) }
        if (privateCompanies.isEmpty()) {
            item {
                TvCard {
                    Text("Nie masz jeszcze prywatnego przedsiębiorstwa.", color = Color.White,
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("Załóż firmę, zgromadź kapitał i prowadź ją przed debiutem giełdowym.",
                        color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                }
            }
        } else {
            items(privateCompanies, key = { it.optString("business_id") }) { business ->
                val businessId = business.optString("business_id")
                PrivateBusinessCard(
                    business,
                    onConvert = {
                        scope.launch {
                            try {
                                Api.post("companies/$businessId/convert", JSONObject())
                                store.message = "Rozpoczęto przekształcenie firmy. Trwa procedura formalna."
                                privateCompanies = Api.getArray("companies/private", auth = true).objects()
                            } catch (error: Exception) {
                                store.message = error.message ?: "Nie udało się przekształcić firmy."
                            }
                        }
                    },
                    onIpo = { ticker, totalSupply ->
                        scope.launch {
                            try {
                                Api.post("companies/$businessId/ipo", JSONObject()
                                    .put("symbol", ticker.trim().uppercase(Locale.ROOT))
                                    .put("total_supply", totalSupply.trim()))
                                store.message = "Wniosek IPO przyjęty. Trwa przegląd i przygotowanie debiutu."
                                privateCompanies = Api.getArray("companies/private", auth = true).objects()
                            } catch (error: Exception) {
                                store.message = error.message ?: "Nie udało się złożyć wniosku IPO."
                            }
                        }
                    },
                )
                if (business.optString("stage") == "OPERATING" || business.optString("stage") == "IPO_REVIEW") {
                    ProductionEntry { productionKey = businessId }
                }
                if (business.optString("stage") == "OPERATING") {
                    CompanyDevelopmentCard(
                        state = business,
                        busy = busyCompany == businessId,
                        onUpgrade = { branch -> runCompanyAction(businessId, "upgrade", JSONObject().put("branch", branch), "Rozwinięto dział firmy.") },
                        onFund = { amount -> runCompanyAction(businessId, "capital", JSONObject().put("amount", amount), "Zasilono kasę firmy.") },
                        onWithdraw = {},
                        onStaff = { action, count -> runCompanyAction(businessId, "staff", JSONObject().put("action", action).put("count", count), "Zaktualizowano zatrudnienie.") },
                        allowDividends = false,
                        researchKey = businessId,
                        onOpenTree = { productionTab = 1; productionKey = businessId },
                    )
                }
            }
        }
        } else {
            item {
                TvCard {
                    Text("Zaloguj się, żeby założyć firmę", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("Firmy, zakłady, badania i IPO działają na serwerze – zaloguj się w Ustawieniach.",
                        color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                }
            }
        }
        item { Text("Twoje spółki notowane", color = Tv.Muted, fontSize = 12.sp) }
        if (mine.isEmpty()) {
            item {
                TvCard {
                    Text("Nie masz jeszcze własnej spółki.", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("Utwórz pierwszą firmę powyżej. Jej akcje pojawią się na rynku.",
                        color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                }
            }
        } else {
            items(mine, key = { it.optString("symbol") }) { asset ->
                val ticker = asset.optString("symbol")
                CompanyListingCard(asset, store, true)
                devErrors[ticker]?.let { Text(it, color = Tv.Down, fontSize = 11.sp) }
                // Produkcję mają firmy zbudowane od zera (offline zawsze; online – te, które przeszły IPO z firmy prywatnej).
                val hasProduction = Api.offline || developments[ticker]?.has("business_id") == true
                if (hasProduction) ProductionEntry { productionKey = ticker }
                developments[ticker]?.let { development ->
                    CompanyDevelopmentCard(
                        development,
                        busyCompany == ticker,
                        onUpgrade = { branch -> runCompanyAction(ticker, "upgrade", JSONObject().put("branch", branch), "Rozwinięto dział spółki " + ticker + ".") },
                        onFund = { amount -> runCompanyAction(ticker, "capital", JSONObject().put("amount", amount), "Zasilono kasę spółki " + ticker + ".") },
                        onWithdraw = { amount -> runCompanyAction(ticker, "dividend", JSONObject().put("amount", amount), "Wypłacono środki ze spółki " + ticker + ".") },
                        onStaff = { action, count -> runCompanyAction(ticker, "staff", JSONObject().put("action", action).put("count", count), "Zaktualizowano zatrudnienie w " + ticker + ".") },
                        researchKey = if (hasProduction) ticker else null,
                        onOpenTree = { productionTab = 1; productionKey = ticker },
                    )
                }
            }
        }
        item {
            Text("Spółki społeczności", color = Tv.Muted, fontSize = 12.sp,
                 modifier = Modifier.padding(top = 4.dp))
        }
        if (companies.isEmpty()) {
            item { Text("Na razie nie ma spółek utworzonych przez graczy.", color = Tv.Muted, fontSize = 12.sp) }
        } else {
            items(companies.sortedBy { it.optString("symbol") }, key = { it.optString("symbol") }) {
                CompanyListingCard(it, store, it.optInt("creator_id", -1) == store.userId)
            }
        }
    }
}


@Composable
private fun PrivateBusinessCard(
    state: JSONObject,
    onConvert: () -> Unit,
    onIpo: (String, String) -> Unit,
) {
    val id = state.optString("business_id")
    var ticker by remember(id) { mutableStateOf("") }
    var supply by remember(id) { mutableStateOf("1000000") }
    val stage = state.optString("stage", "REGISTERING")
    val legal = if (state.optString("legal_form") == "sp_zoo") "Spółka z o.o." else "JDG"
    val stageLabel = when (stage) {
        "REGISTERING" -> "REJESTRACJA"
        "OPERATING" -> "DZIAŁA PRYWATNIE"
        "IPO_REVIEW" -> "PRZEGLĄD IPO"
        "CONVERTING" -> "PRZEKSZTAŁCENIE"
        "PUBLIC" -> if (state.optBoolean("ownerless")) "GIEŁDA · BEZ WŁAŚCICIELA" else "NA GIEŁDZIE"
        "LIQUIDATED" -> "ZLIKWIDOWANA"
        else -> stage
    }
    val cash = state.optString("cash", "0").toDoubleOrNull() ?: 0.0
    val revenue = state.optString("revenue_total", "0").toDoubleOrNull() ?: 0.0
    val expenses = state.optString("expense_total", "0").toDoubleOrNull() ?: 0.0
    TvCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(state.optString("name"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("$legal • ${state.optString("sector").uppercase(Locale.ROOT)}",
                    color = Tv.Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
            Text(stageLabel, color = when (stage) { "IPO_REVIEW" -> Tv.Blue; "LIQUIDATED" -> Tv.Down; else -> Tv.Up },
                fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        Text(state.optString("description"), color = Tv.Muted, fontSize = 11.sp,
            modifier = Modifier.padding(top = 5.dp))
        if (state.optString("ipo_status") == "REJECTED")
            Text("IPO odrzucone. " + state.optString("ipo_reject_reason", "Spróbuj ponownie, gdy firma spełni progi."),
                color = Tv.Down, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        HorizontalDivider(Modifier.padding(vertical = 9.dp), color = Tv.Line)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            CompanyStat("Kasa firmy", fmtUsd(cash))
            CompanyStat("Pracownicy", state.optInt("employees").toString())
            CompanyStat("Reputacja", "${state.optDouble("reputation", 50.0).toInt()}/100")
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CompanyStat("Przychody", fmtUsd(revenue))
            CompanyStat("Koszty", fmtUsd(expenses))
            CompanyStat("Działalność", "${state.optInt("operating_hours")} h")
        }
        when (stage) {
            "REGISTERING" -> Text(
                "Trwa rejestracja i przygotowanie operacyjne. Pozostało około ${state.optInt("registration_hours_left")} godzin gry.",
                color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 9.dp))
            "CONVERTING" -> Text(
                "Trwa przekształcenie w spółkę z o.o. Pozostało około ${state.optInt("registration_hours_left")} godzin gry.",
                color = Tv.Blue, fontSize = 11.sp, modifier = Modifier.padding(top = 9.dp))
            "IPO_REVIEW" -> Text(
                "Wniosek jest sprawdzany. Przewidywany koniec procesu za około ${state.optInt("ipo_hours_left")} godzin gry. Firma nadal działa.",
                color = Tv.Blue, fontSize = 11.sp, modifier = Modifier.padding(top = 9.dp))
            "OPERATING" -> {
                if (state.optBoolean("can_convert_to_sp_zoo")) {
                    Text("Prowadzisz działalność jako JDG. Aby ubiegać się o IPO, przekształć firmę w spółkę z o.o. Koszt procedury: 1 200 USD.",
                        color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 9.dp))
                    Button(onClick = onConvert, modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold)) {
                        Text("Przekształć w sp. z o.o.", color = Color(0xFF181A20), fontWeight = FontWeight.SemiBold)
                    }
                } else if (state.optBoolean("ipo_eligible")) {
                    Text("Firma spełnia warunki rozpoczęcia procesu IPO.", color = Tv.Up,
                        fontSize = 11.sp, modifier = Modifier.padding(top = 9.dp))
                    TvInput("Ticker przy debiucie", ticker,
                        { ticker = it.uppercase(Locale.ROOT) }, placeholder = "np. NOVA")
                    Spacer(Modifier.height(7.dp))
                    TvInput("Całkowita liczba akcji", supply, { supply = it },
                        keyboard = KeyboardType.Decimal, placeholder = "1000000")
                    Button(
                        onClick = { onIpo(ticker, supply) },
                        enabled = ticker.matches(Regex("[A-Z][A-Z0-9]{1,9}")) &&
                            (supply.toBigDecimalOrNull()?.signum() ?: 0) > 0,
                        modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold),
                    ) {
                        Text("Złóż wniosek o IPO", color = Color(0xFF181A20), fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    val remaining = (72 - state.optInt("operating_hours")).coerceAtLeast(0)
                    Text("Firma musi jeszcze prowadzić działalność i zbudować wyniki. Minimalna historia do IPO: 72 godziny gry; pozostało co najmniej $remaining h.",
                        color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 9.dp))
                }
            }
        }
    }
}

@Composable
private fun CompanyDevelopmentCard(
    state: JSONObject,
    busy: Boolean,
    onUpgrade: (String) -> Unit,
    onFund: (String) -> Unit,
    onWithdraw: (String) -> Unit,
    onStaff: (String, Int) -> Unit,
    allowDividends: Boolean = true,
    researchKey: String? = null,
    onOpenTree: () -> Unit = {},
) {
    val next = state.optJSONObject("next_costs")
    val maxLevel = state.optInt("max_level", 10)
    val employees = state.optInt("employees", 3)
    var amount by remember(state.optString("symbol")) { mutableStateOf("500") }
    val cash = state.optString("cash", "0").toDoubleOrNull() ?: 0.0
    val revenue = state.optString("hourly_revenue", "0").toDoubleOrNull() ?: 0.0
    val expenses = state.optString("hourly_expenses", "0").toDoubleOrNull() ?: 0.0
    val profit = state.optString("hourly_profit", "0").toDoubleOrNull() ?: 0.0
    val devIndex = state.optInt("development_index", 100)
    val marginPct = if (revenue > 0.0) (profit / revenue * 100.0) else 0.0
    val estValuation = cash + (profit.coerceAtLeast(0.0) * 24.0 * 7.0) + (devIndex * 18.0)
    var selectedBranch by remember(state.optString("symbol")) { mutableStateOf("production") }
    var showAllBranches by remember(state.optString("symbol")) { mutableStateOf(false) }
    TvCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text("Centrum zarządzania", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Poziom ${state.optInt("company_level", 1)}", color = Color.White,
                    fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Indeks rozwoju", color = Tv.Muted, fontSize = 12.sp)
                Text(state.optInt("development_index", 100).toString(), color = Tv.Up,
                    fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(if (allowDividends) "KASA SPÓŁKI" else "KASA FIRMY", color = Tv.Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Text(fmtUsd(cash) + " USD", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            CompanyStat("Przychód / h", fmtUsd(revenue))
            CompanyStat("Koszty / h", fmtUsd(expenses))
            CompanyStat("Wynik / h", fmtUsd(profit))
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(9.dp)).background(Tv.Bg).padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Szacowana wycena", color = Tv.Muted, fontSize = 12.sp)
                Text(fmtUsd(estValuation) + " USD", color = Tv.Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Marża operacyjna", color = Tv.Muted, fontSize = 12.sp)
                Text(
                    fmtPct(marginPct),
                    color = if (marginPct >= 0) Tv.Up else Tv.Down,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                )
            }
        }
        Text("Wyniki od startu", color = Tv.Muted, fontSize = 12.sp,
            modifier = Modifier.padding(top = 9.dp, bottom = 4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            CompanyStat("Przychód", fmtUsd(state.optString("revenue_total", "0").toDoubleOrNull() ?: 0.0))
            CompanyStat("Koszty", fmtUsd(state.optString("expense_total", "0").toDoubleOrNull() ?: 0.0))
            if (allowDividends) CompanyStat("Dywidendy", fmtUsd(state.optString("dividends_total", "0").toDoubleOrNull() ?: 0.0))
            else CompanyStat("Kapitał", fmtUsd(state.optString("invested", "0").toDoubleOrNull() ?: 0.0))
        }
        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Tv.Line)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            CompanyStat("Pracownicy", employees.toString())
            CompanyStat("Klienci", state.optInt("customers").toString())
            CompanyStat("Reputacja", "${state.optDouble("reputation", 50.0).toInt()} / 100")
            CompanyStat("Jakość", "${state.optInt("product_quality", 40)} / 100")
        }
        Text("Finanse i kadry", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 13.dp, bottom = 5.dp))
        OutlinedTextField(
            value = amount, onValueChange = { amount = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }.replace(',', '.') },
            modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Kwota w USD") },
            enabled = !busy,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                focusedBorderColor = Tv.Blue, unfocusedBorderColor = Tv.Line,
                focusedLabelColor = Tv.Blue, unfocusedLabelColor = Tv.Muted,
            ),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onFund(amount) }, enabled = !busy && (amount.toDoubleOrNull() ?: 0.0) > 0.0,
                modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold)) {
                Text("Wpłać kapitał", color = Color(0xFF181A20), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (allowDividends) {
                OutlinedButton(onClick = { onWithdraw(amount) }, enabled = !busy && (amount.toDoubleOrNull() ?: 0.0) > 0.0,
                    modifier = Modifier.weight(1f)) {
                    Text("Wypłać dywidendę", fontSize = 13.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onStaff("fire", 1) }, enabled = !busy && employees > 1,
                modifier = Modifier.weight(1f)) { Text("Zwolnij −1", fontSize = 13.sp) }
            Button(onClick = { onStaff("hire", 1) }, enabled = !busy && employees < state.optInt("max_employees", 200),
                modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Tv.Gold)) {
                Text("Zatrudnij +1", color = Color(0xFF181A20), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (researchKey != null) {
            ResearchSummary(researchKey, onOpenTree)
        } else {
        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Graf upgradów firmy", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (showAllBranches) "TYLKO WYBRANY" else "POKAŻ WSZYSTKIE",
                color = Tv.Gold, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { showAllBranches = !showAllBranches }.padding(4.dp),
            )
        }
        Text("Kliknij węzeł na grafie, aby zobaczyć poziom, efekt i wykonać upgrade z kasy firmy.",
            color = Tv.Muted, fontSize = 9.sp, modifier = Modifier.padding(bottom = 8.dp))
        val upgradesObj = state.optJSONObject("upgrades")
        val branches = listOf(
            "office" to "BIURO I ZARZĄDZANIE",
            "research" to "LABORATORIUM I R&D",
            "marketing" to "MARKETING I SPRZEDAŻ",
            "production" to "PRODUKCJA I PRODUKT",
            "logistics" to "LOGISTYKA I OPERACJE",
        )
        CompanyUpgradeGraph(
            companyLevel = state.optInt("company_level", 1),
            devIndex = devIndex,
            maxLevel = maxLevel,
            cashAvailable = cash,
            selectedBranch = selectedBranch,
            levels = mapOf(
                "office" to state.optInt("office_level"),
                "research" to state.optInt("research_level"),
                "marketing" to state.optInt("marketing_level"),
                "production" to state.optInt("production_level"),
                "logistics" to state.optInt("logistics_level"),
            ),
            costs = mapOf(
                "office" to (next?.optLong("office", 500L) ?: 500L),
                "research" to (next?.optLong("research", 500L) ?: 500L),
                "marketing" to (next?.optLong("marketing", 500L) ?: 500L),
                "production" to (next?.optLong("production", 500L) ?: 500L),
                "logistics" to (next?.optLong("logistics", 500L) ?: 500L),
            ),
            onSelect = { selectedBranch = it },
        )
        Spacer(Modifier.height(10.dp))
        val visibleBranches = if (showAllBranches) branches else branches.filter { it.first == selectedBranch }
        visibleBranches.forEachIndexed { idx, (key, title) ->
            if (idx > 0) Spacer(Modifier.height(7.dp))
            CompanyBranch(
                title, key, state.optInt("${key}_level"),
                next?.optLong(key, 500L) ?: 500L, maxLevel, busy, cash,
                upgradesObj?.optJSONObject(key), onUpgrade,
            )
        }
        }
        Text(if (allowDividends)
            "Firma działa w symulacji godzinowej. Rozwój wpływa na produktywność, popyt, jakość produktu i koszty. Dywidenda trafia proporcjonalnie do aktualnych akcjonariuszy, a kurs wynika z dopasowanych zleceń."
            else "Prywatne przedsiębiorstwo nie wypłaca dywidendy giełdowej. Kapitał zostaje w firmie i finansuje pensje, inwestycje, zapasy oraz rozwój przed IPO.",
            color = Tv.Muted, fontSize = 9.sp, modifier = Modifier.padding(top = 10.dp))
    }
}

private val BRANCH_TIERS = mapOf(
    "office" to listOf(
        "Biuro Coworkingowe", "Małe Biuro", "Dział Operacyjny", "Piętro Biurowe",
        "Regionalne HQ", "Centrum Zarządzania", "Nowoczesny Kampus", "Biurowiec Klasy A",
        "Globalne Centrum", "Wieżowiec Korporacyjny",
    ),
    "research" to listOf(
        "Warsztat Prototypów", "Pracownia Testowa", "Dział R&D", "Laboratorium Innowacji",
        "Centrum Patentowe", "Instytut Technologii", "Hub Automatyzacji", "Laboratorium AI",
        "Akademia Badawcza", "Centrum Przyszłości",
    ),
    "marketing" to listOf(
        "Wizytówki i Social Media", "Kampania Lokalna", "Zespół Sprzedaży", "Agencja Marki",
        "Reklama Ogólnokrajowa", "Sieć Partnerska", "Ekspansja Międzynarodowa", "Globalny Branding",
        "Dominacja Rynkowa", "Ikona Rynku",
    ),
    "production" to listOf(
        "Linia Ręczna", "Półautomatyzacja", "Zakład Produkcyjny", "Linia Szybkiego Montażu",
        "Fabryka Modułowa", "Robotyzacja Przemysłowa", "Smart Factory 4.0", "Mega-Zakład",
        "Sieć Fabryk", "Autonomiczna Megafabryka",
    ),
    "logistics" to listOf(
        "Magazyn Podręczny", "Własny Transport", "Centrum Dystrybucji", "Sieć Kurierska",
        "Zautomatyzowany Magazyn", "Hub Logistyczny", "Łańcuch Dostaw JIT", "Port Przeładunkowy",
        "Globalna Flota", "Sieć Logistyczna 24/7",
    ),
)

private val BRANCH_EFFECTS = mapOf(
    "office" to "+3,5% produktywności / poz.",
    "research" to "+9% produktywności, +4 jakości / poz.",
    "marketing" to "+11% popytu, +12 klientów / poz.",
    "production" to "+16% produktywności, +6 jakości / poz.",
    "logistics" to "+6% produktywności i skalowanie / poz.",
)

@Composable
private fun CompanyUpgradeGraph(
    companyLevel: Int,
    devIndex: Int,
    maxLevel: Int,
    cashAvailable: Double,
    selectedBranch: String,
    levels: Map<String, Int>,
    costs: Map<String, Long>,
    onSelect: (String) -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Tv.Bg)
            .border(1.dp, Tv.Line, RoundedCornerShape(12.dp)).padding(10.dp),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val root = Offset(w * 0.5f, h * 0.16f)
            val row1Y = h * 0.50f
            val row2Y = h * 0.84f
            val targets = listOf(
                "office" to Offset(w * 0.17f, row1Y),
                "research" to Offset(w * 0.50f, row1Y),
                "marketing" to Offset(w * 0.83f, row1Y),
                "production" to Offset(w * 0.30f, row2Y),
                "logistics" to Offset(w * 0.70f, row2Y),
            )
            targets.forEach { (key, pt) ->
                val active = key == selectedBranch
                val lvl = levels[key] ?: 0
                val cost = costs[key] ?: 500L
                val ready = lvl < maxLevel && cashAvailable >= cost.toDouble()
                val lineColor = when {
                    active -> Tv.Blue
                    lvl >= maxLevel -> Tv.Gold.copy(alpha = 0.75f)
                    ready -> Tv.Up.copy(alpha = 0.65f)
                    else -> Tv.Line
                }
                val path = Path().apply {
                    moveTo(root.x, root.y)
                    cubicTo(root.x, (root.y + pt.y) * 0.5f, pt.x, (root.y + pt.y) * 0.5f, pt.x, pt.y)
                }
                drawPath(path, lineColor, style = Stroke(width = if (active) 3.dp.toPx() else 1.6.dp.toPx()))
            }
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier.clip(RoundedCornerShape(10.dp)).background(Tv.Card)
                    .border(1.5.dp, Tv.Gold, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("HQ FIRMY · POZ. $companyLevel", color = Tv.Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text("Indeks $devIndex", color = Tv.Muted, fontSize = 9.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GraphNode("Biuro", "office", levels["office"] ?: 0, maxLevel, costs["office"] ?: 500L, cashAvailable, selectedBranch == "office", Modifier.weight(1f), onSelect)
                GraphNode("R&D", "research", levels["research"] ?: 0, maxLevel, costs["research"] ?: 500L, cashAvailable, selectedBranch == "research", Modifier.weight(1f), onSelect)
                GraphNode("Marketing", "marketing", levels["marketing"] ?: 0, maxLevel, costs["marketing"] ?: 500L, cashAvailable, selectedBranch == "marketing", Modifier.weight(1f), onSelect)
            }
            Row(Modifier.fillMaxWidth(0.84f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GraphNode("Produkcja", "production", levels["production"] ?: 0, maxLevel, costs["production"] ?: 500L, cashAvailable, selectedBranch == "production", Modifier.weight(1f), onSelect)
                GraphNode("Logistyka", "logistics", levels["logistics"] ?: 0, maxLevel, costs["logistics"] ?: 500L, cashAvailable, selectedBranch == "logistics", Modifier.weight(1f), onSelect)
            }
        }
    }
}

@Composable
private fun GraphNode(
    shortName: String,
    branch: String,
    level: Int,
    maxLevel: Int,
    cost: Long,
    cashAvailable: Double,
    selected: Boolean,
    modifier: Modifier,
    onSelect: (String) -> Unit,
) {
    val atMax = level >= maxLevel
    val ready = !atMax && cashAvailable >= cost.toDouble()
    val borderColor = when {
        selected -> Tv.Blue
        atMax -> Tv.Gold
        ready -> Tv.Up
        else -> Tv.Line
    }
    Column(
        modifier.clip(RoundedCornerShape(9.dp))
            .background(if (selected) Tv.Blue.copy(alpha = 0.16f) else Tv.Card)
            .border(if (selected) 1.8.dp else 1.dp, borderColor, RoundedCornerShape(9.dp))
            .clickable { onSelect(branch) }
            .padding(horizontal = 6.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(shortName, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(
            if (atMax) "MAX" else "$level/$maxLevel",
            color = when {
                atMax -> Tv.Gold
                ready -> Tv.Up
                else -> Tv.Muted
            },
            fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun CompanyBranch(
    label: String, branch: String, level: Int, cost: Long, maxLevel: Int,
    busy: Boolean, cashAvailable: Double, meta: JSONObject?, onUpgrade: (String) -> Unit,
) {
    val atMax = level >= maxLevel
    val affordable = cashAvailable >= cost.toDouble()
    val tiers = BRANCH_TIERS[branch].orEmpty()
    val currentName = meta?.optString("current_name")?.takeIf { it.isNotBlank() }
        ?: if (level > 0 && level <= tiers.size) tiers[level - 1] else "Poziom podstawowy"
    val nextName = meta?.optString("next_name")?.takeIf { it.isNotBlank() }
        ?: if (level < tiers.size) tiers[level] else "Maksymalny poziom"
    val effectText = meta?.optString("effect")?.takeIf { it.isNotBlank() }
        ?: BRANCH_EFFECTS[branch].orEmpty()
    val progress = (level.toFloat() / maxLevel.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Tv.Chip).padding(11.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text(effectText, color = Tv.Up, fontSize = 9.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 2.dp))
            }
            Text("Poz. $level / $maxLevel", color = Tv.Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Tv.Bg)) {
            Box(Modifier.fillMaxWidth(progress).height(4.dp).background(if (atMax) Tv.Up else Tv.Blue))
        }
        Spacer(Modifier.height(7.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text("Obecnie: $currentName", color = Tv.Muted, fontSize = 9.sp, maxLines = 1)
                if (!atMax) {
                    Text("Upgrade: $nextName", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
            Button(onClick = { onUpgrade(branch) }, enabled = !busy && !atMax && affordable,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (atMax) Tv.Bg else Tv.Blue),
                shape = RoundedCornerShape(8.dp)) {
                Text(
                    when {
                        atMax -> "MAX POZIOM"
                        !affordable -> "BRAK ŚRODKÓW"
                        else -> "UPGRADE · ${fmtUsd(cost.toDouble())} USD"
                    },
                    color = if (atMax) Tv.Up else Color.White,
                    fontSize = 9.sp, fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun CompanyMetric(label: String, value: String) {
    Column {
        Text(value, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Tv.Muted, fontSize = 11.sp)
    }
}

@Composable
private fun CompanyListingCard(asset: JSONObject, store: Store, own: Boolean) {
    val symbol = asset.optString("symbol")
    val stat = store.stats.optJSONObject(symbol)
    val price = asset.optString("last_price", "0").toDoubleOrNull() ?: 0.0
    val supply = asset.optString("total_supply", "0").toDoubleOrNull() ?: 0.0
    val marketCap = price * supply
    val balance = store.portfolio.firstOrNull { it.optString("symbol") == symbol }
    val held = (balance?.optString("available")?.toDoubleOrNull() ?: 0.0) +
        (balance?.optString("locked")?.toDoubleOrNull() ?: 0.0)
    TvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvBadge(symbol, 42.dp)
            Column(Modifier.weight(1f).padding(start = 11.dp)) {
                Text(asset.optString("name", symbol), color = Color.White, fontSize = 15.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(symbol + if (own) " • TWOJA SPÓŁKA" else " • SPOŁECZNOŚĆ",
                    color = if (own) Tv.Blue else Tv.Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(if (price > 0.0) fmtPx(price) else "Nie notowana",
                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("USD / akcję", color = Tv.Muted, fontSize = 9.sp)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Tv.Line)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            CompanyStat("Kapitalizacja", if (marketCap > 0.0) fmtUsd(marketCap) else "—")
            CompanyStat("Posiadacze", stat?.optInt("holders")?.toString() ?: "0")
            CompanyStat("Wolumen 24h", stat?.optString("volume_usd")?.toDoubleOrNull()?.let { fmtUsd(it) } ?: "0")
        }
        if (own) Text("Twoje akcje: " + fmtQty(held.toString()) + " / " + fmtQty(supply.toString()),
            color = Tv.Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 9.dp))
    }
}

@Composable
private fun CompanyStat(label: String, value: String) {
    Column {
        Text(value, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(label, color = Tv.Muted, fontSize = 11.sp)
    }
}

/** Wejście do grafu produkcji firmy. */
@Composable
private fun ProductionEntry(onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1A2333)).border(1.dp, Tv.Blue.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VeGlyph("🏭", Tv.Blue, 40.dp)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text("Produkcja i łańcuch dostaw", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text("Buduj zakłady, łącz je, kupuj surowce i sprzedawaj w sklepach. Kopanie VXC.",
                color = Tv.Muted, fontSize = 11.sp)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Tv.Blue)
    }
}
