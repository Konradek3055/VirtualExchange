package pl.virtualexchange.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.objects

/** Zadanie samouczka: warunek sprawdzany na danych gracza i miejsce, do którego prowadzi. */
class TutorialTask(val id: String, val title: String, val hint: String, val target: String, val onlineOnly: Boolean = false)

val TUTORIAL = listOf(
    TutorialTask("task_buy", "Kup pierwsze aktywo", "Zakładka Handel → Kup, np. BTC albo NVDA", "trade"),
    TutorialTask("task_limit", "Złóż zlecenie z limitem", "Ustal swoją cenę – zlecenie czeka w księdze", "trade"),
    TutorialTask("task_mining", "Kup sprzęt do kopania", "Kopalnia → Sklep: rama i karta graficzna", "mining"),
    TutorialTask("task_company", "Załóż firmę albo spółkę", "Zakładka Firmy → nowa firma", "firms"),
    TutorialTask("task_profile", "Zajrzyj do swojego profilu", "Ustawienia → Profil", "profile"),
    TutorialTask("task_chat", "Przywitaj się na czacie", "Ikona czatu na górze ekranu", "chat", onlineOnly = true),
)

/** Sprawdza zadania na podstawie stanu gracza i zapamiętuje ukończone (raz zrobione zostaje zrobione). */
fun tutorialDone(ctx: Context, store: Store, miningDevices: Int): Set<String> {
    val done = TUTORIAL.filter { UiPrefs.flag(ctx, it.id) }.map { it.id }.toMutableSet()
    fun mark(id: String, cond: Boolean) { if (cond && id !in done) { UiPrefs.set(ctx, id); done.add(id) } }
    mark("task_buy", store.portfolio.any { it.optString("symbol") != "USD" &&
        ((it.optString("available").toDoubleOrNull() ?: 0.0) + (it.optString("locked").toDoubleOrNull() ?: 0.0)) > 0 })
    mark("task_limit", store.orders.any { it.optString("order_type") == "limit" })
    mark("task_mining", miningDevices > 0)
    mark("task_company", store.assets.any { it.optInt("creator_id", -1) == store.userId && store.userId > 0 })
    return done
}

/** Karta samouczka na ekranie startowym: postęp i następne zadanie. */
@Composable
fun TutorialCard(store: Store, onGo: (String) -> Unit) {
    val ctx = LocalContext.current
    var hidden by remember { mutableStateOf(UiPrefs.flag(ctx, "tutorial_hidden")) }
    var devices by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            devices = try { Api.getObject("mining", auth = true).optJSONArray("devices").objects().size } catch (_: Exception) { devices }
            delay(15_000)
        }
    }
    if (hidden) return
    val tasks = TUTORIAL.filter { !it.onlineOnly || !Api.offline }
    val done = tutorialDone(ctx, store, devices)
    val count = tasks.count { it.id in done }
    if (count == tasks.size) return
    val next = tasks.first { it.id !in done }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(Tv.Card).border(1.dp, Tv.Gold.copy(alpha = 0.4f), RoundedCornerShape(14.dp)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Pierwsze kroki", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("$count / ${tasks.size}", color = Tv.Gold, fontSize = 13.sp)
            Icon(Icons.Outlined.Close, "Ukryj", tint = Tv.Muted, modifier = Modifier.padding(start = 8.dp).size(18.dp)
                .clickable { UiPrefs.set(ctx, "tutorial_hidden"); hidden = true })
        }
        LinearProgressIndicator(progress = { count.toFloat() / tasks.size }, color = Tv.Gold, trackColor = Tv.Line,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).height(4.dp).clip(RoundedCornerShape(2.dp)))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Tv.Bg).clickable { onGo(next.target) }.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.RadioButtonUnchecked, null, tint = Tv.Gold, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(next.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(next.hint, color = Tv.Muted, fontSize = 12.sp)
            }
            Text("Idź ›", color = Tv.Gold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Pełna lista zadań (na profilu). */
@Composable
fun TutorialProgress(store: Store) {
    val ctx = LocalContext.current
    val tasks = TUTORIAL.filter { !it.onlineOnly || !Api.offline }
    val done = tutorialDone(ctx, store, 0)
    TvCard {
        Text("Samouczek  ${tasks.count { it.id in done }}/${tasks.size}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        tasks.forEach { t ->
            val ok = t.id in done
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (ok) Icons.Outlined.TaskAlt else Icons.Outlined.RadioButtonUnchecked, null,
                    tint = if (ok) Tv.Up else Tv.Muted, modifier = Modifier.size(18.dp))
                Text("  " + t.title, color = if (ok) Tv.Light else Tv.Muted, fontSize = 13.sp)
            }
        }
    }
}
