package pl.virtualexchange.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.Api.ServerState.Phase

/** Szuka serwera od nowa (lista z GitHuba albo własny adres) i odświeża dane, gdy się udało. */
fun reconnectServer(store: Store, scope: CoroutineScope, force: Boolean = true) {
    scope.launch {
        val ok = Api.ensureServer(force)
        if (!Api.loggedIn) { store.username = ""; store.role = "player" }
        Api.connect(store.selected)
        if (ok) store.refreshAll()
    }
}

private fun shortUrl(url: String) = url.removePrefix("https://").removePrefix("http://").removeSuffix("/")

/** Stan połączenia z serwerem online i wybór serwera z listy. */
@Composable
fun ServerConnection(store: Store, scope: CoroutineScope, manual: Boolean) {
    val state by Api.serverState.collectAsState()
    var servers by remember { mutableStateOf(Api.serverList()) }
    var preferred by remember { mutableStateOf(Api.preferredServer) }
    LaunchedEffect(state.phase) { servers = Api.serverList() }
    LaunchedEffect(Unit) { if (state.phase == Phase.IDLE) reconnectServer(store, scope, force = false) }

    val (title, color) = when (state.phase) {
        Phase.CONNECTED -> "Połączono: ${state.name}" to Tv.Up
        Phase.MAINTENANCE -> "Przerwa techniczna: ${state.name}" to Tv.Gold
        Phase.SEARCHING -> (if (manual) "Sprawdzam serwer…" else "Szukam serwera…") to Tv.Gold
        Phase.NO_SERVERS -> "Brak serwerów na liście" to Tv.Muted
        Phase.UNREACHABLE -> "Serwer nie odpowiada" to Tv.Down
        Phase.IDLE -> "Serwer online" to Tv.Muted
    }
    val dot by animateColorAsState(color, tween(300), label = "serverDot")
    val pulse = rememberInfiniteTransition(label = "serverPulse")
    val blink by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "serverBlink")

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Tv.Card).padding(12.dp).animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).alpha(if (state.phase == Phase.SEARCHING) blink else 1f).clip(CircleShape).background(dot))
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val addr = state.url.ifBlank { if (state.phase == Phase.IDLE) Api.baseUrl else "" }
                if (addr.isNotBlank()) Text(shortUrl(addr), color = Tv.Muted, fontSize = 12.sp, translate = false,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (state.phase != Phase.SEARCHING)
                Text("Odśwież", color = Tv.Gold, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { reconnectServer(store, scope) }
                        .padding(horizontal = 8.dp, vertical = 6.dp))
        }
        if (state.detail.isNotBlank())
            Text(state.detail, color = if (state.phase == Phase.CONNECTED) Tv.Muted else Tv.Light, fontSize = 12.sp, lineHeight = 16.sp)
        if (manual) {
            Text("Własny adres z Zaawansowanych – lista serwerów nie jest używana.", color = Tv.Muted, fontSize = 11.sp)
        } else if (servers.size > 1) {
            Text("Serwer", color = Tv.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("Automatycznie", preferred == null) {
                    preferred = null; Api.useAutoServer(null); reconnectServer(store, scope, force = false)
                }
                servers.forEach { s ->
                    Pill(s.name, preferred == s.url) {
                        preferred = s.url; Api.useAutoServer(s.url); reconnectServer(store, scope, force = false)
                    }
                }
            }
        }
    }
}

/** Zaawansowane: własny adres serwera (np. w sieci domowej) zamiast listy. */
@Composable
fun ManualServerControls(store: Store, scope: CoroutineScope, manual: Boolean, onModeChange: (Boolean) -> Unit) {
    var url by remember { mutableStateOf(if (manual) Api.baseUrl else "") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Własny adres serwera", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text("Zwykle niepotrzebny – aplikacja sama łączy się z serwerem z listy. Przydaje się do serwera w sieci domowej albo spoza listy.",
            color = Tv.Muted, fontSize = 11.sp, lineHeight = 15.sp)
        TvInput("Adres serwera", url, { url = it }, placeholder = "np. 192.168.1.20:8000 albo https://gra.domena.pl")
        if (pl.virtualexchange.data.insecureRemote(url)) {
            Text("Połączenie bez szyfrowania: hasło i klucz idą jawnym tekstem. Do serwera w internecie użyj adresu https://.",
                color = Tv.Down, fontSize = 12.sp, lineHeight = 15.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (url.isNotBlank()) {
                    Api.useManualServer(url); onModeChange(true)
                    store.message = "Łączę z ${shortUrl(url.trim())}"
                    reconnectServer(store, scope)
                }
            }, enabled = url.isNotBlank(), shape = RoundedCornerShape(6.dp)) { Text("Połącz") }
            if (manual) OutlinedButton(onClick = {
                Api.useAutoServer(); onModeChange(false); url = ""
                store.message = "Wracam do automatycznego wyboru serwera"
                reconnectServer(store, scope)
            }, shape = RoundedCornerShape(6.dp)) { Text("Wróć do automatycznego") }
        }
    }
}

/**
 * Status serwera online na ekranie głównym – także w trybie offline (wtedy aplikacja tylko zagląda na serwer,
 * nie łączy gry i nie wysyła klucza). Ogłoszenie właściciela z listy serwerów (np. godziny działania) pod spodem.
 */
@Composable
fun ServerStatusChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val state by Api.serverState.collectAsState()
    var notice by remember { mutableStateOf(Api.serverNotice()) }
    LaunchedEffect(Unit) {
        while (true) {
            if (!pl.virtualexchange.data.Api.inForeground) { kotlinx.coroutines.delay(1000); continue }  // w tle bez odpytywania
            Api.peekServerStatus()
            notice = Api.serverNotice()
            kotlinx.coroutines.delay(60_000)
        }
    }
    val (label, color) = when (state.phase) {
        Phase.CONNECTED -> "Serwer online: włączony" to Tv.Up
        Phase.MAINTENANCE -> "Serwer online: przerwa techniczna" to Tv.Gold
        Phase.UNREACHABLE -> "Serwer online: wyłączony" to Tv.Down
        Phase.NO_SERVERS -> "Serwer online: brak na liście" to Tv.Muted
        Phase.SEARCHING, Phase.IDLE -> "Serwer online: sprawdzam…" to Tv.Muted
    }
    val dot by animateColorAsState(color, tween(400), label = "statusDot")
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Tv.Card).clickable(onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 9.dp).animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Text(label, color = Tv.Light, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(start = 8.dp))
            Text(if (Api.offline) "Graj online ›" else "Szczegóły ›", color = Tv.Gold, fontSize = 12.sp)
        }
        val extra = when {
            state.phase == Phase.CONNECTED || state.phase == Phase.SEARCHING || state.phase == Phase.IDLE -> notice
            else -> state.detail
        }
        if (extra.isNotBlank()) Text(extra, color = Tv.Muted, fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 4.dp))
    }
}
