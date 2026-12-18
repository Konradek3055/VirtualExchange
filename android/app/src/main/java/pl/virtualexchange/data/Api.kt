package pl.virtualexchange.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.virtualexchange.local.LocalApi
import pl.virtualexchange.local.OfflineMarket
import pl.virtualexchange.local.OfflinePersistence
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiError(raw: String, val code: Int) : Exception(friendly(raw))

private fun friendly(raw: String): String = try {
    val d = JSONObject(raw).opt("detail")
    when (d) {
        is String -> d
        is JSONArray -> (0 until d.length()).joinToString("; ") { d.getJSONObject(it).optString("msg").removePrefix("Value error, ") }
        else -> raw
    }
} catch (e: Exception) {
    raw
}

object Api {
    // Domyślnie adres z listy serwerów (public/servers.json); własny adres: Więcej → Zaawansowane.
    // 10.0.2.2 = komputer z backendem widziany z emulatora (zostaje, gdy lista jest pusta).
    var baseUrl = "http://10.0.2.2:8000/"
        private set
    var apiKey = "demo-token"

    /** true = tryb offline: lokalny silnik + boty na telefonie, bez serwera (domyślnie). */
    var offline = true
        private set

    private var appContext: Context? = null
    private var market: OfflineMarket? = null
    /** Blokuje nadpisanie nieodczytywalnego zapisu nową, pustą sesją. */
    private var offlinePersistenceBlocked = false
    private var botJob: Job? = null
    private val botScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var prefs: SharedPreferences? = null
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private val json = "application/json; charset=utf-8".toMediaType()
    @Volatile private var socket: WebSocket? = null

    /** Każda wiadomość z WebSocketa (zmiana rynku) emituje tu symbol aktywa. */
    val ticks = MutableSharedFlow<String>(extraBufferCapacity = 16)

    fun init(context: Context) {
        appContext = context.applicationContext
        val p = context.getSharedPreferences("virtualexchange", Context.MODE_PRIVATE)
        prefs = p
        // Dotychczasowi gracze z zapisanym adresem zostają przy nim (tryb ręczny); nowe instalacje łączą się same.
        if (!p.contains("serverMode")) p.edit().putString("serverMode", if (p.contains("baseUrl")) "manual" else "auto").apply()
        baseUrl = if (manualServer) p.getString("baseUrl", baseUrl) ?: baseUrl
            else p.getString("autoUrl", null) ?: serverList().firstOrNull()?.url ?: baseUrl
        val enc = p.getString("apiKeyEnc", null)
        val decrypted = enc?.let { KeyVault.decrypt(it) }
        if (enc != null && decrypted == null) {
            // Np. po przywróceniu kopii na nowy telefon klucz z Keystore już nie istnieje – mówimy to graczowi wprost.
            android.util.Log.w("VirtualExchange", "Nie można odszyfrować zapisanego klucza API; wymagane ponowne logowanie")
            sessionLost = true
        }
        apiKey = decrypted ?: p.getString("apiKey", apiKey) ?: apiKey
        // Migracja: jawny klucz z dawnych wersji przenosimy do zaszyfrowanego pola.
        if (p.contains("apiKey") && apiKey.isNotBlank()) storeKey()
        offline = p.getBoolean("offline", true)
        applyMode()
    }

    /** Tylko testy (zrzuty ekranu): gotowy rynek offline bez zapisu na dysk i bez pętli botów. */
    @Synchronized
    internal fun installMarketForTests(m: OfflineMarket) {
        market = m
        offline = true
        offlinePersistenceBlocked = true
    }

    @Synchronized
    private fun localMarket(): OfflineMarket {
        var m = market
        if (m == null) {
            val context = appContext
            val saved = try {
                context?.let { OfflinePersistence.load(it, offlineSlot) }
            } catch (error: Exception) {
                offlinePersistenceBlocked = true
                offlineSaveProblem = "Nie udało się wczytać zapisu gry offline. Grasz na tymczasowej sesji, a stary plik jest zachowany " +
                    "(nic nie zostanie na nim nadpisane). „Zacznij od nowa” usunie go na stałe."
                android.util.Log.e("VirtualExchange", "Nie można odczytać zapisu offline; oryginalny plik pozostaje zachowany.", error)
                null
            }

            m = try {
                if (offlinePersistenceBlocked || saved == null) OfflineMarket()
                else OfflineMarket(restoredState = saved)
            } catch (error: Exception) {
                // Nie czyścimy pliku i nie zapisujemy na niego nowej sesji. Użytkownik może odzyskać zapis.
                offlinePersistenceBlocked = true
                offlineSaveProblem = "Zapis gry offline jest z innej wersji albo uszkodzony. Grasz na tymczasowej sesji, a stary plik " +
                    "jest zachowany. „Zacznij od nowa” usunie go na stałe."
                android.util.Log.e("VirtualExchange", "Nie można odtworzyć zapisu offline; oryginalny plik pozostaje zachowany.", error)
                OfflineMarket()
            }
            market = m
            if (!offlinePersistenceBlocked) persistOffline(m)
        }
        return m
    }

    @Synchronized
    private fun persistOffline(m: OfflineMarket) {
        if (offlinePersistenceBlocked || market !== m) return
        val context = appContext ?: return

        try {
            OfflinePersistence.save(context, m.snapshot(), offlineSlot)
            if (offlineSaveProblem.startsWith("Nie udało się zapisać")) offlineSaveProblem = ""
        } catch (error: Exception) {
            offlineSaveProblem = "Nie udało się zapisać gry offline (${error.message ?: "brak miejsca?"}). Postęp od ostatniego zapisu może przepaść."
            android.util.Log.e(
                "VirtualExchange",
                "Nie udało się zapisać rynku offline",
                error,
            )
        }
    }

    @Synchronized
    private fun stopBotsAndPersist() {
        botJob?.cancel()
        botJob = null

        // Przed przejściem ONLINE lub zatrzymaniem aplikacji
        // zapisujemy ostatni stan, a nie tylko snapshot sprzed 5 kroków.
        if (offline) {
            market?.let { persistOffline(it) }
        }
    }

    fun setOffline(value: Boolean) {
        // Najpierw zatrzymaj i zapisz poprzednią sesję OFFLINE.
        if (offline && !value) stopBotsAndPersist()

        offline = value
        prefs?.edit()?.putBoolean("offline", value)?.apply()
        applyMode()
    }

    /** Slot zapisu gry offline (1–5): każdy to osobna gra. Online jest jedna gra – na serwerze. */
    val offlineSlot: Int get() = (prefs?.getInt("offlineSlot", 1) ?: 1).coerceIn(1, OfflinePersistence.SLOTS)

    /** Sloty z czasem ostatniego zapisu (null = pusty). */
    fun offlineSlots(): List<Pair<Int, Long?>> =
        (1..OfflinePersistence.SLOTS).map { s -> s to appContext?.let { OfflinePersistence.savedAt(it, s) } }

    /** Przełączenie na inny slot: bieżąca gra jest najpierw zapisywana, potem wczytuje się wybrana (albo nowa). */
    fun switchOfflineSlot(slot: Int) {
        if (slot == offlineSlot || slot !in 1..OfflinePersistence.SLOTS) return
        stopBotsAndPersist()
        synchronized(this) {
            market = null
            offlinePersistenceBlocked = false
            offlineSaveProblem = ""
            prefs?.edit()?.putInt("offlineSlot", slot)?.commit()
        }
        applyMode()
        persistFreshSlot()
    }

    /** Nowa symulacja od zera w bieżącym slocie (nowe saldo gracza, nowe boty i historia). */
    fun resetOffline() {
        botJob?.cancel()

        synchronized(this) {
            market = null
            offlinePersistenceBlocked = false
            offlineSaveProblem = ""
            appContext?.let { OfflinePersistence.clear(it, offlineSlot) }
        }

        applyMode()
        persistFreshSlot()
    }

    private fun applyMode() {
        botJob?.cancel()
        botJob = null
        if (offline) {
            disconnect()
            botJob = botScope.launch {
                val m = localMarket()
                var stepCount = 0

                while (isActive) {
                    delay(1500)
                    try {
                        m.step()
                        stepCount++
                        // Zapis co ok. 30 s (snapshot z historią świec ma setki kB).
                        if (stepCount % 20 == 0) persistOffline(m)
                    } catch (error: Exception) {
                        // Błąd pojedynczej decyzji bota nie może ubić całej aplikacji.
                        android.util.Log.e("VirtualExchange", "Błąd kroku rynku offline; symulacja spróbuje ponownie.", error)
                    }
                    ticks.tryEmit("*")
                }
            }
        }
    }

    fun pauseBots() {
        stopBotsAndPersist()
    }

    /** Zapis gry offline teraz (aplikacja schodzi w tło – Android może ją potem zamknąć bez ostrzeżenia). */
    fun persistNow() {
        if (offline) market?.let { persistOffline(it) }
    }

    /** Nowa gra w slocie zapisuje się od razu – inaczej slot wyglądałby na pusty i przepadłby przy zamknięciu. */
    private fun persistFreshSlot() {
        if (offline && !offlinePersistenceBlocked) persistOffline(localMarket())
    }

    /**
     * Zapis klucza konta (i adresu, gdy serwer jest wpisany ręcznie). W trybie automatycznym adres wybiera
     * [ensureServer], więc [url] jest wtedy pomijany.
     */
    fun save(url: String, key: String) {
        if (key.isNotBlank()) sessionLost = false
        var u = if (manualServer) normalizeManual(url) else baseUrl
        if (u.isEmpty()) u = baseUrl
        val urlChanged = baseUrl != u
        val keyChanged = apiKey != key.trim()
        if (urlChanged) {
            v2Unsupported = false
            lastProbeOk = false
            currentServerId = ""
        }
        baseUrl = u
        apiKey = key.trim()
        val e = prefs?.edit()
        if (manualServer) e?.putString("baseUrl", baseUrl)
        // Nowy klucz należy do serwera, z którym właśnie rozmawiamy (pusty = nieznany, przypnie go pierwsze sprawdzenie).
        if (keyChanged) e?.putString("keyServerId", currentServerId)
        e?.apply()
        storeKey()
        if ((urlChanged || keyChanged) && socket != null) reconnectNow()
    }

    private fun normalizeManual(url: String): String {
        var u = url.trim()
        if (u.isEmpty()) return ""
        if (!u.startsWith("http")) u = "http://$u"
        if (!u.endsWith("/")) u += "/"
        return u
    }

    // ---------------------------------------------------------------- wybór serwera online

    /** Stan łączenia z serwerem online (Ustawienia pokazują go graczowi). */
    data class ServerState(val phase: Phase = Phase.IDLE, val name: String = "", val url: String = "", val detail: String = "") {
        enum class Phase { IDLE, SEARCHING, CONNECTED, MAINTENANCE, NO_SERVERS, UNREACHABLE }
    }

    val serverState = MutableStateFlow(ServerState())

    /** true = adres wpisany ręcznie (Zaawansowane); false = aplikacja sama wybiera serwer z listy. */
    val manualServer: Boolean get() = prefs?.getString("serverMode", "auto") == "manual"

    /** Serwer wybrany przez gracza z listy (null = pierwszy działający). */
    val preferredServer: String? get() = prefs?.getString("preferredServer", null)

    /** Identyfikator serwera, z którym rozmawiamy (z /health); pusty = jeszcze nie sprawdzony albo stara wersja serwera. */
    @Volatile var currentServerId = ""
        private set

    private val serverMutex = Mutex()
    @Volatile private var lastProbeAt = 0L
    @Volatile private var lastProbeOk = false
    @Volatile private var networkFailedAt = 0L
    private val probeClient by lazy {
        client.newBuilder().pingInterval(0, TimeUnit.SECONDS).connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
    }

    /** Lista serwerów: ostatnio pobrana z GitHuba, a bez niej kopia z APK. */
    fun serverList(): List<ServerEntry> {
        prefs?.getString("serverDirectory", null)?.let { ServerDirectory.parse(it) }?.let { return it }
        return try {
            appContext?.assets?.open("servers.json")?.bufferedReader()?.use { it.readText() }?.let { ServerDirectory.parse(it) }
        } catch (_: Exception) { null } ?: emptyList()
    }

    /** Pobiera aktualną listę z repozytorium. Pierwsza niepusta wygrywa (main, potem beta). */
    suspend fun refreshServerList(): Boolean = withContext(Dispatchers.IO) {
        var fallback: String? = null
        for (u in ServerDirectory.REMOTE) {
            val text = fetchSmall(u, ServerDirectory.MAX_BYTES) ?: continue
            val list = ServerDirectory.parse(text) ?: continue
            if (list.isEmpty()) { if (fallback == null) fallback = text; continue }
            fallback = text
            break
        }
        val text = fallback ?: return@withContext false
        prefs?.edit()?.putString("serverDirectory", text)?.putLong("serverDirectoryAt", System.currentTimeMillis())?.apply()
        true
    }

    /** GET bez logowania, z limitem rozmiaru odpowiedzi (lista i /health są małe – większa odpowiedź to nie nasz serwer). */
    private fun fetchSmall(url: String, maxBytes: Int): String? = try {
        probeClient.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build()).execute().use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null || body.contentLength() > maxBytes) null
            else {
                val src = body.source()
                if (src.request(maxBytes + 1L)) null else src.buffer.readUtf8()
            }
        }
    } catch (_: Exception) { null }

    /**
     * Najnowsze wydanie z GitHuba (vxgra), sprawdzane najwyżej co 6 h – także w trybie offline, jeśli jest internet.
     * Bez internetu albo przy limicie GitHuba zwraca ostatnio zapamiętane.
     */
    suspend fun latestRelease(): AppRelease? = withContext(Dispatchers.IO) {
        val p = prefs
        val cached = p?.getString("latestRelease", null)?.let { UpdateCheck.parse(it) }
        val age = System.currentTimeMillis() - (p?.getLong("latestReleaseAt", 0L) ?: 0L)
        if (cached != null && age < 6 * 3600_000L) return@withContext cached
        val text = fetchSmall(UpdateCheck.LATEST_API, 256 * 1024)
        val fresh = text?.let { UpdateCheck.parse(it) }
        if (fresh != null) p?.edit()?.putString("latestRelease", text)?.putLong("latestReleaseAt", System.currentTimeMillis())?.apply()
        else p?.edit()?.putLong("latestReleaseAt", System.currentTimeMillis() - 5 * 3600_000L)?.apply()  // ponowna próba za ok. godzinę
        fresh ?: cached
    }

    /** Odpowiedź /health: identyfikator serwera ("" u starszych) i czy trwa przerwa techniczna. */
    private class Probe(val id: String, val maintenance: Boolean)

    /** Czy pod adresem działa serwer gry; null = nie odpowiada. */
    private suspend fun probe(url: String): Probe? = withContext(Dispatchers.IO) {
        val text = fetchSmall(url + "health", 16 * 1024) ?: return@withContext null
        try {
            val o = JSONObject(text)
            if (o.optBoolean("ok")) Probe(o.optString("server_id").take(64), o.optBoolean("maintenance")) else null
        } catch (_: Exception) { null }
    }

    /** Ogłoszenie właściciela dla wszystkich graczy z listy serwerów (np. godziny działania); "" gdy brak. */
    fun serverNotice(): String {
        prefs?.getString("serverDirectory", null)?.let { return ServerDirectory.notice(it) }
        return try {
            appContext?.assets?.open("servers.json")?.bufferedReader()?.use { it.readText() }?.let { ServerDirectory.notice(it) } ?: ""
        } catch (_: Exception) { "" }
    }

    /** Stan na żywo dla działającego serwera, z opisem właściciela z listy. */
    private fun liveState(entry: ServerEntry?, name: String, url: String, p: Probe): ServerState =
        if (p.maintenance) ServerState(ServerState.Phase.MAINTENANCE, name, url,
            "Przerwa techniczna – serwer wróci za chwilę.")
        else ServerState(ServerState.Phase.CONNECTED, name, url, entry?.note.orEmpty())

    /** Gdy żaden serwer nie odpowiada: wyjaśnienie z tego, co właściciel wpisał na liście. */
    private fun downState(list: List<ServerEntry>): ServerState {
        val first = list.firstOrNull()
        val notice = serverNotice()
        val detail = when (first?.status) {
            "off" -> "Serwer jest teraz wyłączony przez właściciela."
            "maintenance" -> "Na serwerze trwają prace – wróci po ich zakończeniu."
            else -> "Serwer nie odpowiada – pewnie jest wyłączony. Spróbuj za chwilę."
        } + listOfNotNull(first?.note?.takeIf { it.isNotBlank() }, notice.takeIf { it.isNotBlank() })
            .joinToString("") { " $it" }
        return ServerState(ServerState.Phase.UNREACHABLE, first?.name.orEmpty(), first?.url.orEmpty(), detail)
    }

    private var peekAt = 0L

    /**
     * Status serwera do pokazania w trybie offline (bez przełączania gry i bez wysyłania klucza): sprawdza
     * pierwszy serwer z listy najwyżej co minutę. W trybie online zwraca bieżący stan połączenia.
     */
    suspend fun peekServerStatus(): ServerState {
        if (!offline) return serverState.value
        val now = System.currentTimeMillis()
        if (now - peekAt < 60_000 && serverState.value.phase != ServerState.Phase.IDLE) return serverState.value
        peekAt = now
        val listAge = now - (prefs?.getLong("serverDirectoryAt", 0L) ?: 0L)
        if (listAge > 10 * 60_000) refreshServerList()
        val list = serverList()
        val entry = ServerDirectory.order(list, preferredServer, prefs?.getString("autoUrl", null)).firstOrNull()
        val state = when {
            entry == null -> ServerState(ServerState.Phase.NO_SERVERS)
            else -> probe(entry.url)?.let { liveState(entry, entry.name, entry.url, it) } ?: downState(list)
        }
        if (offline) serverState.value = state
        return state
    }

    /**
     * Klucz konta jest przypięty do serwera. Gdy pod adresem odpowiada inny serwer, klucz poprzedniego zostaje
     * zaszyfrowany na telefonie (na wypadek powrotu), a do tego idzie tylko jego własny klucz – obcy serwer
     * nigdy nie dostaje klucza z innego.
     */
    private fun adoptServer(serverId: String) {
        currentServerId = serverId
        if (serverId.isBlank()) return     // starszy serwer bez identyfikatora – nie ma czego sprawdzić
        val p = prefs ?: return
        val owner = p.getString("keyServerId", "") ?: ""
        if (owner == serverId) return
        if (owner.isBlank()) {             // pierwsze sprawdzenie po aktualizacji albo po wpisaniu klucza ręcznie
            p.edit().putString("keyServerId", serverId).apply()
            return
        }
        val e = p.edit()
        p.getString("apiKeyEnc", null)?.let { e.putString("apiKeyEnc@$owner", it) }
        val stored = p.getString("apiKeyEnc@$serverId", null)
        e.remove("apiKeyEnc@$serverId").putString("keyServerId", serverId).apply()
        apiKey = stored?.let { KeyVault.decrypt(it) } ?: ""
        storeKey()
        rememberRole("player")
    }

    /**
     * Ustala serwer online: w trybie automatycznym pierwszy działający z listy (wybrany przez gracza, ostatnio
     * działający, potem reszta), w ręcznym sprawdza wpisany adres. [force] = także pobierz świeżą listę.
     */
    suspend fun ensureServer(force: Boolean = false): Boolean {
        if (offline) return true
        return serverMutex.withLock {
            val now = System.currentTimeMillis()
            if (!force && lastProbeOk && now - lastProbeAt < 5 * 60_000 && networkFailedAt <= lastProbeAt) return@withLock true
            val oldUrl = baseUrl
            val oldKey = apiKey
            val ok = if (manualServer) {
                serverState.value = ServerState(ServerState.Phase.SEARCHING, "Własny adres", baseUrl)
                val found = probe(baseUrl)
                if (found != null) {
                    adoptServer(found.id)
                    serverState.value = liveState(null, "Własny adres", baseUrl, found)
                } else serverState.value = ServerState(ServerState.Phase.UNREACHABLE, "Własny adres", baseUrl,
                    "Serwer nie odpowiada pod tym adresem. Sprawdź adres albo czy serwer jest włączony.")
                found != null
            } else {
                serverState.value = ServerState(ServerState.Phase.SEARCHING)
                val listAge = now - (prefs?.getLong("serverDirectoryAt", 0L) ?: 0L)
                // Świeża lista najwyżej raz na minutę (np. przy przerwie technicznej 503 ponowne szukanie idzie co 20 s).
                if ((force && listAge > 60_000) || listAge > 10 * 60_000) refreshServerList()
                val list = serverList()
                var found: ServerState? = null
                for (entry in ServerDirectory.order(list, preferredServer, prefs?.getString("autoUrl", null))) {
                    val live = probe(entry.url) ?: continue
                    if (baseUrl != entry.url) {
                        baseUrl = entry.url
                        v2Unsupported = false
                        prefs?.edit()?.putString("autoUrl", entry.url)?.apply()
                    }
                    adoptServer(live.id)
                    found = liveState(entry, entry.name, entry.url, live)
                    break
                }
                serverState.value = when {
                    found != null -> found
                    list.isEmpty() -> ServerState(ServerState.Phase.NO_SERVERS,
                        detail = "Lista serwerów jest pusta – właściciel gry nie dodał jeszcze adresu. Możesz wpisać własny w Zaawansowanych.")
                    else -> downState(list)
                }
                found != null
            }
            lastProbeAt = System.currentTimeMillis()
            lastProbeOk = ok
            if ((baseUrl != oldUrl || apiKey != oldKey) && socket != null) reconnectNow()
            ok
        }
    }

    /** Po błędzie sieci (np. serwer zmienił adres) warto poszukać serwera od nowa – najwyżej co 20 s. */
    fun shouldRecheckServer(): Boolean =
        !offline && networkFailedAt > lastProbeAt && System.currentTimeMillis() - lastProbeAt > 20_000

    /** Własny adres (Zaawansowane). Po nim wołamy [ensureServer], który sprawdzi serwer i jego klucz. */
    fun useManualServer(url: String) {
        val u = normalizeManual(url)
        if (u.isEmpty()) return
        prefs?.edit()?.putString("serverMode", "manual")?.commit()
        save(u, apiKey)
        lastProbeOk = false
    }

    /** Powrót do automatycznego wyboru z listy; [preferred] = konkretny serwer z listy albo null (pierwszy działający). */
    fun useAutoServer(preferred: String? = preferredServer) {
        val e = prefs?.edit() ?: return
        e.putString("serverMode", "auto")
        if (preferred == null) e.remove("preferredServer") else e.putString("preferredServer", preferred)
        e.commit()
        lastProbeOk = false
    }

    /** true, gdy klucza nie udało się bezpiecznie zapisać – działa tylko do zamknięcia aplikacji. */
    var keyNotPersisted = false

    /** Zapisany klucz istniał, ale nie dało się go odszyfrować – gracz musi zalogować się ponownie. */
    var sessionLost = false

    /** Problem z plikiem gry offline (opis dla gracza) – pusty, gdy wszystko w porządku. */
    var offlineSaveProblem = ""
        private set

    /** Robolectric (zrzuty ekranu w CI) nie ma Android Keystore – tylko tam wolno zapisać klucz jawnie. */
    private val isTestRuntime: Boolean get() = android.os.Build.FINGERPRINT == "robolectric"

    private fun storeKey() {
        val e = prefs?.edit() ?: return
        e.remove("apiKey")   // jawnego klucza nigdy nie zostawiamy w produkcji
        if (apiKey.isBlank()) { e.remove("apiKeyEnc").apply(); keyNotPersisted = false; return }
        val enc = KeyVault.encrypt(apiKey)
        when {
            enc != null -> { e.putString("apiKeyEnc", enc); keyNotPersisted = false }
            isTestRuntime -> e.putString("apiKey", apiKey)
            else -> {
                // Keystore niedostępny: nie zapisujemy sekretu tekstem; klucz zostaje tylko w pamięci.
                e.remove("apiKeyEnc")
                keyNotPersisted = true
                android.util.Log.w("VirtualExchange", "Android Keystore niedostępny – klucz konta nie został zapisany na dysku")
            }
        }
        e.apply()
    }

    private suspend fun call(method: String, path: String, data: JSONObject?, auth: Boolean): String =
        withContext(Dispatchers.IO) {
            if (offline) {
                val local = localMarket()
                val response = LocalApi.handle(local, method, path, data)

                // Zlecenia, anulowanie i tworzenie aktywów zapisujemy natychmiast.
                if (method != "GET") persistOffline(local)

                return@withContext response
            }
            val b = Request.Builder().url(baseUrl + path)
            // Sesja administratora z panelu diagnostycznego dotyczy tylko zapytań admin/… – reszta idzie kluczem gracza.
            val staffKey = adminKey
            if (auth) b.header("X-API-Key", if (staffKey != null && path.startsWith("admin/")) staffKey else apiKey)
            when (method) {
                "GET" -> b.get()
                "DELETE" -> b.delete()
                else -> b.post((data ?: JSONObject()).toString().toRequestBody(json))
            }
            try {
                client.newCall(b.build()).execute().use { r ->
                    val body = r.body?.string().orEmpty()
                    // 502/503/530: tunel działa, ale serwer za nim nie – też powód, by poszukać go od nowa.
                    if (r.code in setOf(502, 503, 530)) networkFailedAt = System.currentTimeMillis()
                    if (!r.isSuccessful) throw ApiError(body, r.code)
                    body
                }
            } catch (error: IOException) {
                networkFailedAt = System.currentTimeMillis()
                throw error
            }
        }

    suspend fun getArray(path: String, auth: Boolean = false) = JSONArray(call("GET", path, null, auth))
    suspend fun getObject(path: String, auth: Boolean = false) = JSONObject(call("GET", path, null, auth))
    suspend fun post(path: String, data: JSONObject, auth: Boolean = true) =
        JSONObject(call("POST", path, data, auth))

    suspend fun postArray(path: String, data: JSONObject, auth: Boolean = true) =
        JSONArray(call("POST", path, data, auth))

    suspend fun delete(path: String) = JSONObject(call("DELETE", path, null, true))

    /** Logowanie nazwą i hasłem: zapisuje klucz API konta na telefonie. */
    /**
     * Ukryta sesja administratora (Panel diagnostyczny → Panel administratora): logowanie zwykłym hasłem konta
     * właściciela albo admina. Klucz jest tylko w pamięci – znika po zamknięciu aplikacji – i idzie wyłącznie do
     * zapytań admin/…, więc konto gracza na tym telefonie zostaje zalogowane jak było. Uprawnienia i tak sprawdza serwer.
     */
    @Volatile var adminKey: String? = null
        private set
    @Volatile var adminRole: String = ""
        private set

    suspend fun adminLogin(username: String, password: String): String {
        if (offline) throw IllegalStateException("Panel administratora działa tylko z serwerem online")
        val r = post("auth/login", JSONObject().put("username", username.trim()).put("password", password), auth = false)
        val role = r.optString("role")
        if (role !in setOf("owner", "admin")) throw IllegalStateException("To konto nie ma uprawnień administratora")
        if (r.optBoolean("must_change_password")) throw IllegalStateException("Najpierw ustaw nowe hasło tego konta")
        adminKey = r.optString("api_key").ifBlank { throw IllegalStateException("Serwer nie zwrócił klucza") }
        adminRole = role
        return role
    }

    /** Koniec ukrytej sesji administratora (bez unieważniania klucza – konto może być zalogowane gdzie indziej). */
    fun adminLogout() {
        adminKey = null
        adminRole = ""
    }

    suspend fun login(username: String, password: String, ownerCode: String = ""): JSONObject {
        val r = post("auth/login", JSONObject().put("username", username.trim()).put("password", password)
            .put("owner_code", ownerCode.trim()), auth = false)
        saveReturnedKey(r)
        return r
    }

    /** Serwer zawsze zwraca klucz – pusty oznacza niezgodną wersję serwera, a nie „zalogowano”. */
    private fun saveReturnedKey(r: JSONObject) {
        val key = r.optString("api_key")
        if (key.isBlank()) throw IllegalStateException("Serwer nie zwrócił klucza – zaktualizuj serwer")
        save(baseUrl, key)
        rememberRole(r.optString("role", "player"))
    }

    /** Zmiana hasła wymaga obecnego hasła; serwer wydaje nowy klucz, a stare logowania przestają działać. */
    suspend fun changePassword(oldPassword: String, newPassword: String) {
        val r = post("auth/password", JSONObject().put("old_password", oldPassword).put("password", newPassword))
        saveReturnedKey(r.put("role", knownRole))
    }

    /** Ukrywa portfel i majątek w publicznym profilu i rankingu. */
    suspend fun setPrivacy(hide: Boolean) = post("auth/privacy", JSONObject().put("hide_portfolio", hide))

    /** Trwałe usunięcie konta (anonimizacja); historia transakcji zostaje bez nazwy gracza. */
    suspend fun deleteAccount(password: String) {
        post("auth/delete", JSONObject().put("password", password).put("confirm", "USUŃ"))
        logout()
    }

    /** Nowe konto z hasłem. Role nadaje wyłącznie właściciel serwera. */
    suspend fun registerAccount(username: String, password: String, ownerCode: String = ""): JSONObject {
        val r = post("auth/register", JSONObject().put("username", username.trim()).put("password", password)
            .put("owner_code", ownerCode.trim()), auth = false)
        saveReturnedKey(r)
        return r
    }

    fun logout() { save(baseUrl, ""); rememberRole("player") }

    /**
     * Ostatnia rola zgłoszona przez serwer – TYLKO do pokazywania/ukrywania przycisków.
     * Nie jest zabezpieczeniem: każde żądanie administracyjne serwer sprawdza sam, a zapis tutaj
     * odblokowuje najwyżej lokalne narzędzia testowe w symulacji offline na tym telefonie.
     */
    val knownRole: String get() = prefs?.getString("serverRole", "player") ?: "player"
    fun rememberRole(role: String) { prefs?.edit()?.putString("serverRole", role)?.apply() }
    val isStaff: Boolean get() = knownRole in setOf("owner", "admin", "developer")

    /**
     * Unieważnia klucz na serwerze (wszystkie urządzenia) i dopiero wtedy wylogowuje.
     * Gdy serwer nie odpowie, wyjątek idzie do UI – lokalne wylogowanie dałoby fałszywe poczucie,
     * że skradziony klucz przestał działać.
     */
    suspend fun logoutEverywhere() {
        post("auth/rotate", JSONObject())
        logout()
    }

    val loggedIn: Boolean get() = offline || (apiKey.isNotBlank() && apiKey != "demo-token")

    /** Rejestracja nowego konta (10 000 wirtualnych USD). Zwraca JSON z api_key. */
    suspend fun register(username: String) =
        post("accounts", JSONObject().put("username", username.trim()), auth = false)

    private var socketSymbol: String = ""
    private var reconnectJob: Job? = null
    private var helloJob: Job? = null
    @Volatile private var reconnectAttempt = 0
    /** Gniazdo v2 przyjęło logowanie – zmiana instrumentu to tylko zmiana subskrypcji. */
    @Volatile private var v2Active = false
    /** Serwer nie zna /ws/v2 (starsza wersja) – do zmiany adresu serwera używamy /ws/market. */
    @Volatile private var v2Unsupported = false

    /**
     * Gniazdo rynku dla oglądanego [symbol]. Nowy serwer: jedno gniazdo `/ws/v2` z logowaniem – zmiana instrumentu
     * wysyła tylko subskrypcję, a konto odświeża się po zdarzeniach własnego konta. Stary serwer: `/ws/market`.
     */
    fun connect(symbol: String) {
        val current = socket
        if (current != null && v2Active) {
            val old = socketSymbol
            socketSymbol = symbol
            MarketSocket.resubscribe(old, symbol).forEach { current.send(it) }
            return
        }
        socketSymbol = symbol
        disconnect()
        if (offline) return
        if (v2Unsupported || !loggedIn) connectLegacy() else connectV2()
    }

    /** Po zmianie serwera lub klucza: nowe gniazdo z nowym kluczem (stare zamknie i tak serwer). */
    private fun reconnectNow() {
        val s = socketSymbol
        if (s.isEmpty()) return
        disconnect()
        connect(s)
    }

    private fun pushOff() {
        if (v2Active) {
            v2Active = false
            ticks.tryEmit(Signals.PUSH_OFF)
        }
    }

    private fun fallbackToLegacy(webSocket: WebSocket) {
        if (webSocket !== socket) return
        v2Unsupported = true
        disconnect()
        if (!offline) connectLegacy()
    }

    private fun connectV2() {
        try {
            val url = baseUrl.replaceFirst("http", "ws") + "ws/v2"
            socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                    if (webSocket !== socket) return
                    webSocket.send(MarketSocket.auth(apiKey))
                    helloJob?.cancel()
                    helloJob = botScope.launch {
                        delay(6_000)
                        // Brak odpowiedzi na logowanie – serwer (albo pośrednik) nie obsługuje v2.
                        if (webSocket === socket && !v2Active) fallbackToLegacy(webSocket)
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (webSocket !== socket) return
                    when (val m = MarketSocket.parse(text)) {
                        SocketMessage.Hello -> {
                            helloJob?.cancel()
                            v2Active = true
                            reconnectAttempt = 0
                            MarketSocket.resubscribe(null, socketSymbol).forEach { webSocket.send(it) }
                            ticks.tryEmit(Signals.PUSH_ON)
                            ticks.tryEmit("*")          // po (ponownym) połączeniu dociągnij to, co mogło umknąć
                        }
                        SocketMessage.Legacy -> fallbackToLegacy(webSocket)
                        is SocketMessage.Emit -> m.signals.forEach { ticks.tryEmit(it) }
                        SocketMessage.Ignore -> Unit
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                    if (webSocket !== socket) return
                    pushOff()
                    if (response?.code == 404) fallbackToLegacy(webSocket) else scheduleReconnect()
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    if (webSocket === socket) { pushOff(); scheduleReconnect() }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (webSocket === socket) { pushOff(); scheduleReconnect() }
                }
            })
        } catch (e: Exception) {
            socket = null
            scheduleReconnect()
        }
    }

    private fun connectLegacy() {
        try {
            val url = baseUrl.replaceFirst("http", "ws") + "ws/market"
            socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                    if (webSocket === socket) reconnectAttempt = 0
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (webSocket !== socket) return
                    // Instrument z komunikatu – aplikacja odświeża rynek tylko, gdy dotyczy oglądanego.
                    // Czat nie zmienia rynku; nieznany komunikat (albo „connected” po ponownym połączeniu) = „*”.
                    val target = signalSymbol(text) ?: return
                    ticks.tryEmit(target)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                    // Zdarzenia starego gniazda (po przełączeniu instrumentu) nie mogą zamknąć nowego.
                    if (webSocket === socket) scheduleReconnect()
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    // Serwer zamyka połączenie (np. po zawieszeniu sieci) – odpowiadamy i łączymy się na nowo.
                    webSocket.close(1000, null)
                    if (webSocket === socket) scheduleReconnect()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    // disconnect() najpierw zeruje socket, więc tu trafia tylko nieplanowane zamknięcie bieżącego gniazda.
                    if (webSocket === socket) scheduleReconnect()
                }
            })
        } catch (e: Exception) {
            socket = null
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (offline) return
        reconnectJob?.cancel()
        // 2 s, 4 s, 8 s ... maks. 30 s: wyłączony serwer nie jest zasypywany próbami.
        val wait = (2000L shl reconnectAttempt.coerceAtMost(4)).coerceAtMost(30_000L)
        reconnectAttempt++
        reconnectJob = botScope.launch {
            delay(wait)
            if (!offline && inForeground && socketSymbol.isNotEmpty()) {
                connect(socketSymbol)
            }
        }
    }

    /**
     * Aplikacja na ekranie? W tle nie odpytujemy serwera, zamykamy gniazdo i nie przeliczamy symulacji – bateria.
     * Po powrocie gniazdo łączy się od nowa, a Store odświeża wszystko jednym zapytaniem.
     */
    @Volatile var inForeground = true
        private set

    fun onBackground() {
        inForeground = false
        persistNow()
        val symbol = socketSymbol
        disconnect()
        socketSymbol = symbol
    }

    fun onForeground() {
        if (inForeground) return
        inForeground = true
        if (!offline && socketSymbol.isNotEmpty()) connect(socketSymbol)
    }

    fun disconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        helloJob?.cancel()
        helloJob = null
        pushOff()
        val old = socket
        socket = null
        old?.close(1000, null)
    }
}
