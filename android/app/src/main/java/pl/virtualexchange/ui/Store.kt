package pl.virtualexchange.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.RefreshPlanner
import pl.virtualexchange.data.Candle
import pl.virtualexchange.data.CandleSync
import pl.virtualexchange.data.Signals
import pl.virtualexchange.data.Level
import pl.virtualexchange.data.objects
import pl.virtualexchange.data.parseCandles
import pl.virtualexchange.data.parseLevels

/** Dane prezentowane w UI są pobierane z lokalnego silnika lub wspólnego serwera. */
class Store {
    var assets by mutableStateOf(listOf<JSONObject>())
    var stats by mutableStateOf(JSONObject())
    var portfolio by mutableStateOf(listOf<JSONObject>())
    var orders by mutableStateOf(listOf<JSONObject>())
    var bids by mutableStateOf(listOf<Level>())
    var asks by mutableStateOf(listOf<Level>())
    var trades by mutableStateOf(listOf<JSONObject>())
    /** Moje wykonane transakcje (najnowsze pierwsze) – do historii i średniej ceny zakupu. */
    var myTrades by mutableStateOf(listOf<JSONObject>())
    /** Koszt pozycji z serwera (pełna historia): aktywo → qty, avg_cost, realized. */
    var positions by mutableStateOf(JSONObject())
    private var tradesAt = 0L
    private var ordersSeen = ""

    /** Pozycja w aktywie: z serwera, a gdy go nie obsługuje – z pobranej historii transakcji. */
    fun position(symbol: String): Position? =
        positions.optJSONObject(symbol)?.let(::positionFromJson) ?: positionOf(myTrades, symbol)
    var bots by mutableStateOf(listOf<JSONObject>())
    var sentiment by mutableStateOf<JSONObject?>(null)
    var leaderboard by mutableStateOf(listOf<JSONObject>())
    var role by mutableStateOf("player")
    var notifications by mutableStateOf(listOf<JSONObject>())
    var unread by mutableStateOf(0)
    var announcement by mutableStateOf("")
    var latestVersion by mutableStateOf("")
    /** Nowsza wersja aplikacji z GitHuba (vxgra) albo null. */
    var update by mutableStateOf<pl.virtualexchange.data.AppRelease?>(null)
    val isAdmin get() = (role == "owner" || role == "admin" || Api.adminKey != null) && !Api.offline
    val isOwner get() = (role == "owner" || Api.adminRole == "owner") && !Api.offline
    var candles by mutableStateOf(listOf<Candle>())
    private var selectedState by mutableStateOf("BTC")
    /** Wybrany instrument. Zmiana od razu czyści arkusz, transakcje i świece poprzedniego, zanim przyjdą nowe. */
    var selected: String
        get() = selectedState
        set(value) {
            if (value == selectedState) return
            selectedState = value
            bids = emptyList(); asks = emptyList(); trades = emptyList(); candles = emptyList()
            planner.force(RefreshPlanner.Part.MARKET)
        }
    /** Strona formularza ustawiana z ekranu instrumentu (Kup / Sprzedaj). */
    var tradeSide by mutableStateOf("buy")
    var interval by mutableStateOf("1m")
    var indicators by mutableStateOf(IndicatorSet())
    var tool by mutableStateOf(DrawTool.NONE)
    var chartType by mutableStateOf(ChartType.CANDLES)
    val spark = mutableStateMapOf<String, List<Double>>()
    val drawings = mutableStateMapOf<String, List<Drawing>>()
    var status by mutableStateOf("Łączenie…")
    var userId by mutableStateOf(-1)
    var username by mutableStateOf("")
    var accountError by mutableStateOf("")
    var message by mutableStateOf("")

    val favorites = mutableStateMapOf<String, Boolean>()

    val lastPrice: String
        get() = assets.firstOrNull { it.optString("symbol") == selected }?.optString("last_price", "0") ?: "0"

    private var liveFailures = 0
    private val OFFLINE_MSG = "Brak połączenia z serwerem – dane mogą być nieaktualne, ponawiam w tle."

    /** Decyduje, co pobrać (zamiast osobnych pętli „po sygnale” i „co 5 s”, które dublowały zapytania). */
    private val planner = RefreshPlanner()

    /** Jedno pobieranie naraz: pętla, ekrany po akcji gracza i zmiana instrumentu nie nakładają się. */
    private val refreshLock = Mutex()

    /** Sygnał z gniazda rynku – tylko zapamiętanie (bez sieci); pobiera pętla [runRefreshLoop]. */
    /** Sygnał z gniazda: instrument, zmiana gdzieś na rynku („~”) albo zdarzenie konta / stan gniazda v2. */
    fun onSignal(signal: String) {
        when (signal) {
            Signals.ACCOUNT -> planner.onAccountEvent(notifications = false)
            Signals.NOTIFICATIONS -> planner.onAccountEvent(notifications = true)
            Signals.PUSH_ON -> planner.push = true
            Signals.PUSH_OFF -> planner.push = false
            else -> planner.onSignal(signal, selected)
        }
    }

    /** Jedyna pętla odświeżania w tle (uruchamiana raz w MainActivity). */
    suspend fun runRefreshLoop() {
        var wasAway = false
        while (true) {
            if (!Api.inForeground) {
                // W tle nic nie odpytujemy; po powrocie jedno pełne odświeżenie zamiast nadrabiania kolejki.
                wasAway = true
                delay(500)
                continue
            }
            val plan = if (wasAway) planner.planAll() else planner.plan()
            wasAway = false
            if (plan.parts.isNotEmpty()) execute(plan)
            delay(250)
        }
    }

    private suspend fun execute(plan: RefreshPlanner.Plan) = refreshLock.withLock {
        val p = plan.parts
        var marketOk: Boolean? = null
        if (RefreshPlanner.Part.ASSETS in p) marketOk = fetchAssets()
        if (RefreshPlanner.Part.MARKET in p) marketOk = fetchMarket() && (marketOk ?: true)
        if (RefreshPlanner.Part.STATS in p) fetchStats()
        if (RefreshPlanner.Part.LISTS in p) fetchLists()
        if (RefreshPlanner.Part.NOTIFICATIONS in p && !Api.offline && Api.loggedIn) fetchNotifications()
        if (RefreshPlanner.Part.SPARKS in p) fetchSparks()
        if (RefreshPlanner.Part.ACCOUNT in p) {
            fetchAccount()
            fetchTrades(force = false)
        }
        marketOk?.let(::connectionResult)
        planner.done(plan)
    }

    private fun connectionResult(ok: Boolean) {
        if (ok) {
            if (liveFailures >= 3 && message == OFFLINE_MSG) message = "Połączenie z serwerem wróciło."
            liveFailures = 0
        } else if (++liveFailures >= 3 && message != OFFLINE_MSG) {
            message = OFFLINE_MSG
        }
    }

    /** Wszystko teraz (po akcji gracza, zmianie serwera, „odśwież”). */
    suspend fun refreshAll() = execute(planner.planAll())

    /** Rynek wybranego instrumentu teraz (np. po zmianie instrumentu albo interwału). */
    suspend fun refreshMarket() {
        execute(planner.planOnly(RefreshPlanner.Part.MARKET))
    }

    /** Konto teraz (np. po złożeniu zlecenia, zakupie w kopalni). */
    suspend fun refreshAccount() {
        execute(planner.planOnly(RefreshPlanner.Part.ACCOUNT))
    }

    suspend fun refreshNotifications() {
        refreshLock.withLock { fetchNotifications() }
    }

    /**
     * Historia moich transakcji i koszt pozycji. Nie przy każdym ticku rynku: po zmianie moich zleceń
     * (nowe, wykonane, anulowane), na żądanie albo najwyżej co 30 s.
     */
    suspend fun refreshTrades(force: Boolean = false) {
        refreshLock.withLock { fetchTrades(force) }
    }

    // ---- pobieranie (wołane tylko pod refreshLock) ----

    private suspend fun fetchAssets(): Boolean = try {
        assets = Api.getArray("assets").objects()
        if (assets.none { it.optString("symbol") == selected } && assets.isNotEmpty()) {
            selected = assets.first().optString("symbol")
        }
        if (Api.offline) {
            bots = try { Api.getArray("bots").objects() } catch (_: Exception) { bots }
        }
        status = if (Api.offline) "OFFLINE · symulacja z botami" else "ONLINE · wspólny rynek"
        true
    } catch (error: Exception) {
        status = "BŁĄD RYNKU: ${error.message}"
        android.util.Log.w("VirtualExchange", "Odświeżanie listy aktywów nie powiodło się", error)
        false
    }

    /** Surowe świece (z serwera, przed wypełnieniem luk) oglądanego instrumentu i interwału – do pobierania przyrostowego. */
    private var rawCandles = listOf<Candle>()
    private var rawKey = ""
    private var rawFullAt = 0L

    /**
     * Świece instrumentu: przy tych samych danych tylko przyrost od ostatniej świecy (`since`), inaczej całość.
     * Całość także co [CandleSync.FULL_RELOAD_MS] i gdy przyrost jest niespójny.
     */
    private suspend fun loadCandles(symbol: String, iv: String): Pair<List<Candle>, Boolean> {
        val now = System.currentTimeMillis()
        val last = rawCandles.lastOrNull()
        if (rawKey == "$symbol|$iv" && last != null && now - rawFullAt < CandleSync.FULL_RELOAD_MS) {
            val since = CandleSync.epochSeconds(last.time)
            if (since != null) {
                val fresh = parseCandles(Api.getArray("candles/$symbol?limit=2000&interval=$iv&since=$since"))
                CandleSync.merge(rawCandles, fresh, last.time)?.let { return it to false }
            }
        }
        return parseCandles(Api.getArray("candles/$symbol?limit=2000&interval=$iv")) to true
    }

    private suspend fun fetchMarket(): Boolean = try {
        val symbol = selected
        val iv = interval
        val book = Api.getObject("orderbook/$symbol")
        val newTrades = Api.getArray("trades/$symbol").objects().take(30)
        val (raw, full) = loadCandles(symbol, iv)
        val newCandles = fillCandles(raw, TvIntervals.seconds(iv), continuous = true)
        // Gracz zdążył przełączyć instrument lub interwał – nie pokazuj starych danych pod nową nazwą.
        if (symbol == selected && iv == interval) {
            bids = parseLevels(book.optJSONArray("bids"))
            asks = parseLevels(book.optJSONArray("asks"))
            trades = newTrades
            candles = newCandles
            rawCandles = raw
            rawKey = "$symbol|$iv"
            if (full) rawFullAt = System.currentTimeMillis()
        } else {
            planner.force(RefreshPlanner.Part.MARKET)
        }
        true
    } catch (error: Exception) {
        android.util.Log.w("VirtualExchange", "Odświeżanie rynku nie powiodło się", error)
        false
    }

    private suspend fun fetchStats() {
        stats = try { Api.getObject("stats") } catch (_: Exception) { stats }
    }

    private suspend fun fetchLists() {
        // Online liczą się gracze (ranking); boty pokazujemy tylko w trybie offline.
        leaderboard = if (Api.offline) emptyList() else try { Api.getArray("leaderboard").objects() } catch (_: Exception) { leaderboard }
        sentiment = try { Api.getObject("market/sentiment") } catch (_: Exception) { sentiment }
    }

    /** Mini-wykresy na liście rynku. */
    private suspend fun fetchSparks() {
        val symbols = assets.take(32).map { it.optString("symbol") }.filter { it.isNotBlank() }
        if (symbols.isEmpty()) return
        // Nowy serwer: wszystkie miniwykresy jednym zapytaniem (liczone raz dla wszystkich graczy).
        // Stary serwer albo tryb offline nie znają /sparks – wtedy po jednym, jak dotąd.
        val batch = try {
            Api.getObject("sparks?symbols=" + symbols.joinToString(",") { java.net.URLEncoder.encode(it, "UTF-8") })
        } catch (_: Exception) {
            null
        }
        for (symbol in symbols) {
            try {
                val candles = if (batch != null) {
                    val rows = batch.optJSONArray(symbol) ?: continue
                    (0 until rows.length()).mapNotNull { i ->
                        rows.optJSONArray(i)?.let { sparkCandle(it.optString(0), it.optDouble(1)) }
                    }
                } else {
                    parseCandles(Api.getArray("candles/$symbol?limit=60&interval=5m"))
                }
                val closes = sparkCloses(candles)
                if (closes.isNotEmpty()) spark[symbol] = closes
            } catch (_: Exception) {
                // Miniwykres jest opcjonalny.
            }
        }
    }

    private suspend fun fetchTrades(force: Boolean) {
        val seen = orders.joinToString(",") { it.optString("id") + it.optString("status") + it.optString("remaining") }
        if (!force && seen == ordersSeen && System.currentTimeMillis() - tradesAt < 30_000) return
        ordersSeen = seen
        tradesAt = System.currentTimeMillis()
        // Starszy serwer nie ma tych tras – wtedy po prostu bez średniej ceny zakupu.
        myTrades = try { Api.getArray("me/trades?limit=200", true).objects() } catch (_: Exception) { myTrades }
        positions = try { Api.getObject("me/positions", auth = true) } catch (_: Exception) { positions }
    }

    private suspend fun fetchAccount() {
        try {
            val identity = Api.getObject("me", auth = true)
            userId = identity.optInt("id", -1)
            username = identity.optString("username", "")
            role = identity.optString("role", "player")
            if (!Api.offline) Api.rememberRole(role)
            portfolio = Api.getArray("portfolio", true).objects()
            orders = Api.getArray("orders", true).objects()
            accountError = ""
        } catch (error: Exception) {
            accountError = error.message ?: "Błąd konta"
        }
    }

    private suspend fun fetchNotifications() {
        try {
            val n = Api.getObject("notifications", auth = true)
            notifications = n.optJSONArray("items").objects()
            unread = n.optInt("unread")
            announcement = n.optString("announcement")
        } catch (_: Exception) { }
        if (latestVersion.isEmpty()) latestVersion = try { Api.getObject("app/version").optString("latest") } catch (_: Exception) { "" }
    }
}
