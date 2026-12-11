package pl.virtualexchange.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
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
    // Emulator: 10.0.2.2 = komputer z backendem. Na telefonie zmień w zakładce Więcej -> Konto i serwer.
    var baseUrl = "http://10.0.2.2:8000/"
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
        baseUrl = p.getString("baseUrl", baseUrl) ?: baseUrl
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

    fun save(url: String, key: String) {
        if (key.isNotBlank()) sessionLost = false
        var u = url.trim()
        if (!u.startsWith("http")) u = "http://$u"
        if (!u.endsWith("/")) u += "/"
        val changed = baseUrl != u || apiKey != key.trim()
        if (baseUrl != u) v2Unsupported = false
        baseUrl = u
        apiKey = key.trim()
        prefs?.edit()?.putString("baseUrl", baseUrl)?.apply()
        storeKey()
        if (changed && socket != null) reconnectNow()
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
            if (auth) b.header("X-API-Key", apiKey)
            when (method) {
                "GET" -> b.get()
                "DELETE" -> b.delete()
                else -> b.post((data ?: JSONObject()).toString().toRequestBody(json))
            }
            client.newCall(b.build()).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw ApiError(body, r.code)
                body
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
            if (!offline && socketSymbol.isNotEmpty()) {
                connect(socketSymbol)
            }
        }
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
