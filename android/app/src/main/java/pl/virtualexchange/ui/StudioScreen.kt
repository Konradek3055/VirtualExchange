package pl.virtualexchange.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.Api
import pl.virtualexchange.games.GameSpec
import pl.virtualexchange.games.StudioPlayer

private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
private fun cents(c: Long): String = fmtUsd(c / 100.0) + " $"

private val AREA_LABELS = mapOf("design" to "Projekt", "code" to "Kod", "art" to "Grafika", "sound" to "Dźwięk", "polish" to "Dopracowanie",
    "story" to "Scenariusz", "motion" to "Animacja")
private val MERCH_ICON = mapOf("poster" to "🖼", "shirt" to "👕", "plush" to "🧸", "figure" to "🗿")

/** Produkcja do zagrania/obejrzenia (pełny ekran nad studiem). */
private class Playing(val title: String, val studio: String, val spec: GameSpec, val script: String = "")

@Composable
private fun StudioButton(label: String, color: Color = Tv.Gold, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    Text(label, color = if (filled) Color.Black else color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(8.dp))
            .background(if (filled) color.copy(alpha = if (enabled) 1f else 0.4f) else Tv.Chip)
            .clickable(enabled = enabled) { onClick() }.padding(horizontal = 12.dp, vertical = 8.dp))
}

@Composable
private fun Bar(frac: Float, color: Color, modifier: Modifier = Modifier) {
    val f by animateFloatAsState(frac.coerceIn(0f, 1f), label = "bar")
    Box(modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Tv.Line)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(f).background(color))
    }
}

@Composable
private fun field(label: String, value: String, number: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default)
}

/**
 * Studio gier i animacji: zespół, projekty trwające tygodnie gry, wydania na Glitch (gry) i Zanimation
 * (animacje) albo u wydawców, merch i sklepy z produkcjami innych graczy. Gry i filmy da się uruchomić –
 * buduje je silnik aplikacji z projektu (pakiet games/), bez żadnego kodu z zewnątrz.
 */
@Composable
fun StudioScreen(store: Store) {
    val scope = rememberCoroutineScope()
    var view by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf<Playing?>(null) }
    var editing by remember { mutableStateOf<Pair<Long, String>?>(null) }

    fun act(op: String, body: JSONObject) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val v = Api.post("studio/$op", body)
                view = v
                message = v.optString("message")
                store.refreshAccount()
            } catch (e: Exception) {
                message = e.message ?: "Operacja nie powiodła się"
            } finally { busy = false }
        }
    }

    fun open(path: String) {
        scope.launch {
            try {
                val o = Api.post(path, JSONObject())
                val spec = o.getJSONObject("spec")
                playing = Playing(o.optString("title"), o.optString("studio"), GameSpec.parse(spec, o.optString("title")), spec.optString("script"))
            } catch (e: Exception) { message = e.message ?: "Nie udało się uruchomić" }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            if (!Api.inForeground || playing != null) { delay(1000); continue }
            try { view = Api.getObject("studio", auth = true); error = "" } catch (e: Exception) { error = e.message ?: "Błąd" }
            delay(4000)
        }
    }

    playing?.let { p ->
        if (p.script.isNotBlank()) pl.virtualexchange.vxengine.VxPlayer(p.script, p.title) { playing = null }
        else StudioPlayer(p.title, p.studio, p.spec) { playing = null }
        return
    }
    editing?.let { (pid, code) ->
        Column(Modifier.fillMaxSize()) {
            TvBackHeader("Kod gry – silnik VX", onBack = { editing = null })
            pl.virtualexchange.vxengine.VxEditor(initial = code.ifBlank { null }) { c ->
                act("set_script", JSONObject().put("id", pid).put("code", c))
            }
        }
        return
    }
    val v = view
    if (v == null) {
        Column(Modifier.padding(16.dp)) {
            if (error.isNotEmpty()) EmptyState("Serwer nie obsługuje jeszcze studiów", "Zaktualizuj serwer – nowa wersja ma studia gier. ($error)")
            else Text("Wczytywanie studia…", color = Tv.Muted)
        }
        return
    }
    val cat = v.optJSONObject("catalog") ?: JSONObject()
    val st = v.optJSONObject("studio")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (st == null) {
            FoundStudio(cat, busy) { name -> act("found", JSONObject().put("name", name)) }
            if (message.isNotBlank()) Text(message, color = Tv.Gold, fontSize = 12.sp)
            StoreTab(cat, "game", ::open)
            return@Column
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            PillTabs(listOf("Studio", "Projekty", "Zespół", "Wydane", "Glitch", "Zanimation"), tab, { tab = it })
        }
        if (message.isNotBlank()) Text(message, color = Tv.Gold, fontSize = 12.sp)
        when (tab) {
            0 -> OverviewTab(st, busy, ::act)
            1 -> ProjectsTab(st, cat, busy, ::act) { p -> editing = p.optLong("id") to p.optString("script") }
            2 -> TeamTab(st, busy, ::act)
            3 -> ReleasedTab(st, cat, busy, ::act) { r ->
                val spec = r.getJSONObject("spec")
                playing = Playing(r.optString("title"), st.optString("name"), GameSpec.parse(spec, r.optString("title")), spec.optString("script"))
            }
            4 -> StoreTab(cat, "game", ::open)
            else -> StoreTab(cat, "anim", ::open)
        }
    }
}

@Composable
private fun FoundStudio(cat: JSONObject, busy: Boolean, onFound: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    TvCard {
        Text("Załóż studio gier i animacji", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text("Zatrudniasz zespół, robisz gry i filmy przez tygodnie gry i wydajesz je na Glitch albo Zanimation – " +
            "albo u wydawcy za zaliczkę. Każdą produkcję da się naprawdę zagrać lub obejrzeć; jakość zależy od ludzi.",
            color = Tv.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        field("Nazwa studia", name) { name = it }
        Spacer(Modifier.height(8.dp))
        StudioButton("Załóż za ${cents(cat.optLong("found_cost"))}", enabled = !busy && name.trim().length >= 2) { onFound(name.trim()) }
    }
}

@Composable
private fun OverviewTab(st: JSONObject, busy: Boolean, act: (String, JSONObject) -> Unit) {
    TvCard {
        Text(st.optString("name"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text("${st.optString("level_name")} · pracownicy ${st.optJSONArray("staff")?.length() ?: 0}/${st.optInt("max_staff")} · " +
            "projekty naraz ${st.optInt("max_projects")} · zasięg ×${fmtNum(st.optDouble("reach"), 1)}", color = Tv.Muted, fontSize = 12.sp)
        if (st.optBoolean("strike")) Text("Zespół strajkuje – brakuje pieniędzy na pensje.", color = Tv.Down, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Stat("Przychód", cents(st.optLong("earned_cents")), Tv.Up)
            Stat("Pensje", cents(st.optLong("wages_cents")), Tv.Down)
            Stat("Pensje / h", cents(st.optLong("wages_hour_cents")), Tv.Light)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Stat("Fani", fmtNum(st.optDouble("fans"), 0), Tv.Gold)
            Stat("Merch", cents(st.optLong("merch_cents")), Tv.Light)
        }
        st.optJSONObject("next_level")?.let { n ->
            Spacer(Modifier.height(8.dp))
            Text("Rozwój: ${n.optString("name")} – do ${n.optInt("staff")} osób, ${n.optInt("projects")} projektów naraz, zasięg ×${fmtNum(n.optDouble("reach"), 1)}",
                color = Tv.Muted, fontSize = 12.sp)
            StudioButton("Rozwiń za ${cents(n.optLong("cost"))}", enabled = !busy) { act("upgrade", JSONObject()) }
        }
    }
    TvCard {
        Text("Dziennik", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        st.optJSONArray("events").objs().take(12).forEach { e ->
            Text(e.optString("text"), color = when (e.optString("tone")) { "good" -> Tv.Up; "bad" -> Tv.Down; else -> Tv.Light }, fontSize = 12.sp)
        }
    }
}

@Composable
private fun Stat(label: String, value: String, color: Color) {
    Column {
        Text(label, color = Tv.Muted, fontSize = 11.sp)
        Text(value, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ProjectsTab(st: JSONObject, cat: JSONObject, busy: Boolean, act: (String, JSONObject) -> Unit, onCode: (JSONObject) -> Unit) {
    val staff = st.optJSONArray("staff").objs()
    val projects = st.optJSONArray("projects").objs()
    projects.forEach { p -> ProjectCard(p, staff, cat, busy, act, onCode) }
    if (projects.size < st.optInt("max_projects")) NewProject(cat, busy, act)
    else Text("Limit projektów naraz – rozwiń studio, by robić więcej.", color = Tv.Muted, fontSize = 12.sp)
}

@Composable
private fun NewProject(cat: JSONObject, busy: Boolean, act: (String, JSONObject) -> Unit) {
    var kind by remember { mutableStateOf("game") }
    var genre by remember { mutableStateOf("platformer") }
    var scope by remember { mutableStateOf("small") }
    var title by remember { mutableStateOf("") }
    val scopeC = rememberCoroutineScope()
    TvCard {
        Text("Nowy projekt", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("Gra", kind == "game") { kind = "game"; genre = "platformer" }
            Pill("Animacja", kind == "anim") { kind = "anim"; genre = "comedy" }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            cat.optJSONArray(if (kind == "game") "game_genres" else "anim_genres").objs().forEach { g ->
                Pill(g.optString("name"), genre == g.optString("id")) { genre = g.optString("id") }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            cat.optJSONArray("scopes").objs().forEach { s ->
                Pill(s.optString(if (kind == "game") "name" else "anim_name"), scope == s.optString("id")) { scope = s.optString("id") }
            }
        }
        Text("Większa skala = więcej pracy (tygodnie gry), ale wyższa sprzedaż i lepsza ocena.", color = Tv.Muted, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        field("Tytuł", title) { title = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            StudioButton("Podpowiedz tytuł", Tv.Light, filled = false) {
                scopeC.launch { try { title = Api.post("studio/suggest", JSONObject().put("kind", kind).put("genre", genre)).optString("title") } catch (_: Exception) {} }
            }
            StudioButton("Zacznij", enabled = !busy && title.trim().length >= 2) {
                act("new_project", JSONObject().put("kind", kind).put("genre", genre).put("scope", scope).put("title", title.trim()))
                title = ""
            }
        }
    }
}

@Composable
private fun ProjectCard(p: JSONObject, staff: List<JSONObject>, cat: JSONObject, busy: Boolean, act: (String, JSONObject) -> Unit, onCode: (JSONObject) -> Unit) {
    var releasing by remember { mutableStateOf(false) }
    val pid = p.optLong("id")
    val kind = p.optString("kind")
    val genreName = cat.optJSONArray(if (kind == "game") "game_genres" else "anim_genres").objs()
        .firstOrNull { it.optString("id") == p.optString("genre") }?.optString("name") ?: p.optString("genre")
    TvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.optString("title"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("${if (kind == "game") "Gra" else "Animacja"} · $genreName · przewidywana ocena ${p.optInt("score")}/100 · błędy ${fmtNum(p.optDouble("bugs"), 1)}",
                    color = Tv.Muted, fontSize = 11.sp)
            }
            Text("${fmtNum(p.optDouble("progress") * 100, 0)}%", color = Tv.Gold, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Bar(p.optDouble("progress").toFloat(), Tv.Gold, Modifier.padding(vertical = 6.dp))
        p.optJSONArray("areas").objs().forEach { a ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(AREA_LABELS[a.optString("id")] ?: a.optString("id"), color = Tv.Light, fontSize = 11.sp, modifier = Modifier.width(90.dp))
                Bar((a.optDouble("done") / a.optDouble("need").coerceAtLeast(1.0)).toFloat(), Tv.Blue, Modifier.weight(1f))
                Text("jakość ${fmtNum(a.optDouble("q"), 0)}", color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp).width(70.dp))
            }
        }
        val team = p.optJSONArray("team")?.let { arr -> (0 until arr.length()).map { arr.optLong(it) } } ?: emptyList()
        Text("Zespół: " + (staff.filter { it.optLong("id") in team }.joinToString { it.optString("name") + " (" + it.optString("role_label") + ")" }
            .ifBlank { "nikt – przydziel ludzi w zakładce Zespół" }), color = Tv.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            if (p.optDouble("progress") >= 0.6) StudioButton(if (releasing) "Anuluj" else "Wydaj…", Tv.Up, filled = !releasing) { releasing = !releasing }
            if (kind == "game") StudioButton(if (p.optString("script").isBlank()) "Kod gry (VX)" else "Kod gry ✓", Tv.Blue, filled = false) { onCode(p) }
            StudioButton("Porzuć", Tv.Down, filled = false, enabled = !busy) { act("cancel_project", JSONObject().put("id", pid)) }
        }
        if (releasing) ReleaseForm(p, cat, busy) { body -> act("release", body.put("id", pid)); releasing = false }
    }
}

@Composable
private fun ReleaseForm(p: JSONObject, cat: JSONObject, busy: Boolean, onRelease: (JSONObject) -> Unit) {
    val kind = p.optString("kind")
    val platform = cat.optJSONObject("platforms")?.optJSONObject(kind)
    var how by remember { mutableStateOf(platform?.optString("id") ?: "") }
    var price by remember { mutableStateOf("14.99") }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (p.optDouble("progress") < 1.0) Text("Projekt nie jest skończony – ocena będzie niższa, a gra bardziej „poluzowana”.", color = Tv.Down, fontSize = 11.sp)
        Pill("Sam na ${platform?.optString("name")} (prowizja 30%)", how == platform?.optString("id")) { how = platform?.optString("id") ?: "" }
        p.optJSONArray("offers").objs().forEach { o ->
            Pill("${o.optString("name")}: zaliczka ${cents(o.optLong("advance_cents"))}, bierze ${o.optInt("cut")}%, reklama ×${fmtNum(o.optDouble("reach"), 1)}",
                how == o.optString("id")) { how = o.optString("id") }
        }
        if (kind == "game") field("Cena (USD, 0 = za darmo z reklamami)", price, number = true) { price = it }
        else Text("Animacje są za darmo – zarabiają na reklamach (wyświetlenia).", color = Tv.Muted, fontSize = 11.sp)
        val cents = ((price.replace(',', '.').toDoubleOrNull() ?: 0.0) * 100).toLong().coerceIn(0, 7000)
        StudioButton("Wydaj", Tv.Up, enabled = !busy) { onRelease(JSONObject().put("how", how).put("price_cents", cents)) }
    }
}

@Composable
private fun TeamTab(st: JSONObject, busy: Boolean, act: (String, JSONObject) -> Unit) {
    val projects = st.optJSONArray("projects").objs()
    val staff = st.optJSONArray("staff").objs()
    TvCard {
        Text("Zespół (${staff.size}/${st.optInt("max_staff")})", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (staff.isEmpty()) Text("Nikogo jeszcze nie zatrudniasz – wybierz kandydatów poniżej.", color = Tv.Muted, fontSize = 12.sp)
        staff.forEach { e ->
            Column(Modifier.padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${e.optString("name")} · ${e.optString("role_label")}", color = Tv.Light, fontSize = 13.sp)
                        Text("umiejętności ${fmtNum(e.optDouble("skill"), 1)} · ${cents(e.optLong("wage_cents"))}/h", color = Tv.Muted, fontSize = 11.sp)
                    }
                    Text("Zwolnij", color = Tv.Down, fontSize = 12.sp, modifier = Modifier.clickable(enabled = !busy) { act("fire", JSONObject().put("id", e.optLong("id"))) }.padding(6.dp))
                }
                Bar(e.optDouble("skill").toFloat() / 100f, Tv.Up, Modifier.padding(vertical = 3.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("Bez projektu", e.optLong("project") == 0L) { act("assign", JSONObject().put("id", e.optLong("id")).put("project", 0)) }
                    projects.forEach { p ->
                        Pill(p.optString("title"), e.optLong("project") == p.optLong("id")) {
                            act("assign", JSONObject().put("id", e.optLong("id")).put("project", p.optLong("id")))
                        }
                    }
                }
            }
        }
    }
    TvCard {
        Text("Kandydaci (nowi codziennie)", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        val roles = mapOf("dev" to "Programista", "design" to "Projektant gier", "art" to "Grafik", "sound" to "Dźwiękowiec",
            "qa" to "Tester", "anim" to "Animator", "writer" to "Scenarzysta")
        st.optJSONArray("candidates").objs().forEach { c ->
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${c.optString("name")} · ${roles[c.optString("role")] ?: c.optString("role")}", color = Tv.Light, fontSize = 13.sp)
                    Text("umiejętności ${fmtNum(c.optDouble("skill"), 0)} · ${cents(c.optLong("wage_cents"))}/h", color = Tv.Muted, fontSize = 11.sp)
                }
                StudioButton("Zatrudnij", enabled = !busy) { act("hire", JSONObject().put("cid", c.optLong("cid"))) }
            }
        }
        Text("Gry: programista, projektant, grafik, dźwiękowiec, tester. Animacje: scenarzysta, animator, grafik, dźwiękowiec, tester. " +
            "Ludzie spoza swojego działu pomagają, ale słabiej.", color = Tv.Muted, fontSize = 11.sp)
    }
}

@Composable
private fun ReleasedTab(st: JSONObject, cat: JSONObject, busy: Boolean, act: (String, JSONObject) -> Unit, onPlay: (JSONObject) -> Unit) {
    val released = st.optJSONArray("released").objs()
    val merch = st.optJSONArray("merch").objs()
    if (released.isEmpty()) EmptyState("Nic jeszcze nie wydano", "Skończ projekt i wydaj go na Glitch, Zanimation albo u wydawcy.")
    released.forEach { r ->
        var merchOpen by remember(r.optLong("id")) { mutableStateOf(false) }
        TvCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.optString("title"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text((r.optString("publisher").ifBlank { if (r.optString("kind") == "game") "Glitch" else "Zanimation" }) +
                        " · ocena ${r.optInt("score")}" + (if (r.optInt("rating_n") >= 1) " · gracze ${fmtNum(r.optDouble("rating_sum") / r.optInt("rating_n"), 1)}★" else ""),
                        color = Tv.Muted, fontSize = 11.sp)
                }
                StudioButton(if (r.optString("kind") == "game") "Zagraj" else "Obejrzyj") { onPlay(r) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 6.dp)) {
                if (r.optString("kind") == "game") Stat("Sprzedaż", fmtNum(r.optDouble("units") + r.optInt("player_sales"), 0), Tv.Light)
                else Stat("Wyświetlenia", fmtNum(r.optDouble("views"), 0), Tv.Light)
                Stat("Przychód", cents(r.optLong("revenue_cents")), Tv.Up)
                Stat("Fani", fmtNum(r.optDouble("fans"), 0), Tv.Gold)
            }
            Bar(r.optDouble("heat").toFloat(), Tv.Down, Modifier.padding(top = 6.dp))
            Text("Popularność premiery", color = Tv.Muted, fontSize = 10.sp)
            merch.filter { it.optLong("game") == r.optLong("id") }.forEach { m ->
                Text("${MERCH_ICON[m.optString("kind")] ?: ""} magazyn ${m.optLong("stock")} · sprzedane ${m.optLong("sold")} · ${cents(m.optLong("revenue_cents"))}",
                    color = Tv.Light, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                StudioButton(if (merchOpen) "Zamknij" else "Merch…", Tv.Light, filled = false) { merchOpen = !merchOpen }
            }
            if (merchOpen) {
                cat.optJSONArray("merch").objs().forEach { m ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                        Text("${MERCH_ICON[m.optString("id")] ?: ""} ${m.optString("name")} · koszt ${cents(m.optLong("cost"))}, cena ${cents(m.optLong("price"))}",
                            color = Tv.Light, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        StudioButton("+100", enabled = !busy) { act("merch", JSONObject().put("game", r.optLong("id")).put("kind", m.optString("id")).put("qty", 100)) }
                    }
                }
                Text("Merch kupują fani – im lepsza ocena i świeższa premiera, tym szybciej schodzi.", color = Tv.Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun StoreTab(cat: JSONObject, kind: String, open: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var data by remember(kind) { mutableStateOf<JSONObject?>(null) }
    var msg by remember { mutableStateOf("") }
    suspend fun load() { try { data = Api.getObject("studio/store/$kind", auth = true) } catch (e: Exception) { msg = e.message ?: "" } }
    LaunchedEffect(kind) { load() }
    val d = data
    TvCard {
        Text(if (kind == "game") "Glitch – sklep z grami" else "Zanimation – animacje", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(if (kind == "game") "Gry studiów graczy i studiów z gry. Kupione gry zostają z tobą; oceniać mogą kupujący."
            else "Filmy animowane – oglądasz za darmo, studia zarabiają na reklamach.", color = Tv.Muted, fontSize = 12.sp)
        if (msg.isNotBlank()) Text(msg, color = Tv.Gold, fontSize = 12.sp)
    }
    if (d == null) { Text("Wczytywanie…", color = Tv.Muted); return }
    val genres = (cat.optJSONArray("game_genres").objs() + cat.optJSONArray("anim_genres").objs()).associate { it.optString("id") to it.optString("name") }
    val players = d.optJSONArray("players").objs()
    if (players.isNotEmpty()) Text("Od graczy", color = Tv.Light, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    players.forEach { g -> StoreRow(g, genres, kind,
        onOpen = { open("studio/store/${g.optLong("id")}/play") },
        onBuy = { scope.launch { try { Api.post("studio/store/${g.optLong("id")}/buy", JSONObject()); msg = "Kupiono!"; load() } catch (e: Exception) { msg = e.message ?: "" } } },
        onRate = { stars -> scope.launch { try { Api.post("studio/store/${g.optLong("id")}/rate", JSONObject().put("stars", stars)); msg = "Dziękujemy za ocenę"; load() } catch (e: Exception) { msg = e.message ?: "" } } }) }
    Text("Studia z gry", color = Tv.Light, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    d.optJSONArray("npc").objs().forEach { g -> StoreRow(g, genres, kind, onOpen = { open("studio/store/${g.optLong("id")}/play") }, onBuy = {}, onRate = null) }
}

@Composable
private fun StoreRow(g: JSONObject, genres: Map<String, String>, kind: String, onOpen: () -> Unit, onBuy: () -> Unit, onRate: ((Int) -> Unit)?) {
    TvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Color(pl.virtualexchange.games.Palette.hsv((g.optString("title").hashCode() % 360).toFloat(), 0.6f, 0.8f))),
                contentAlignment = Alignment.Center) {
                Text(g.optString("title").take(1), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(g.optString("title"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("${g.optString("studio")} · ${genres[g.optString("genre")] ?: g.optString("genre")} · ocena ${g.optInt("score")}" +
                    (if (!g.isNull("rating")) " · ${fmtNum(g.optDouble("rating"), 1)}★ (${g.optInt("ratings")})" else ""),
                    color = Tv.Muted, fontSize = 11.sp)
                if (g.optString("about").isNotBlank()) Text("„${g.optString("about")}”", color = Tv.Light, fontSize = 11.sp)
            }
            val price = g.optLong("price_cents")
            val owned = g.optBoolean("owned")
            if (owned || g.optBoolean("npc")) StudioButton(if (kind == "game") "Graj" else "Oglądaj") { onOpen() }
            else StudioButton(cents(price), Tv.Up) { onBuy() }
        }
        if (onRate != null && g.optBoolean("owned") && !g.optBoolean("mine")) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Text("Twoja ocena: ", color = Tv.Muted, fontSize = 11.sp)
                (1..5).forEach { s ->
                    Text(if (s <= g.optInt("my_stars")) "★" else "☆", color = Tv.Gold, fontSize = 18.sp, modifier = Modifier.clickable { onRate(s) }.padding(2.dp))
                }
            }
        }
    }
}
