package pl.virtualexchange.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import pl.virtualexchange.data.Api
import pl.virtualexchange.data.Candle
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
    val isAdmin get() = (role == "owner" || role == "admin") && !Api.offline
    val isOwner get() = role == "owner" && !Api.offline
    var candles by mutableStateOf(listOf<Candle>())
    private var selectedState by mutableStateOf("BTC")
    /** Wybrany instrument. Zmiana od razu czyści arkusz, transakcje i świece poprzedniego, zanim przyjdą nowe. */
    var selected: String
        get() = selectedState
        set(value) {
            if (value == selectedState) return
            selectedState = value
            bids = emptyList(); asks = emptyList(); trades = emptyList(); candles = emptyList()
        }
    /** Strona formularza ustawiana z ekranu instrumentu (Kup / Sprzedaj). */
    var tradeSide by mutableStateOf("buy")
    var interval by mutableStateOf("1m")
    var indicators by mutableStateOf(IndicatorSet())
    var tool by mutableStateOf(DrawTool.NONE)
    var chartType by mutableStateOf(ChartType.CANDLES)
    val spark = mutableStateMapOf<String, List<Double>>()
    private var sparkAt = 0L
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

    suspend fun refreshLive() {
        // Rynek i konto odświeżane niezależnie: awaria arkusza zleceń nie może zamrozić salda.
        val marketOk = try {
            assets = Api.getArray("assets").objects()
            refreshMarket()
            if (Api.offline) {
                bots = try { Api.getArray("bots").objects() } catch (_: Exception) { bots }
            }
            true
        } catch (error: Exception) {
            android.util.Log.w("VirtualExchange", "Odświeżanie rynku nie powiodło się", error)
            false
        }
        refreshAccount()
        if (marketOk) {
            if (liveFailures >= 3 && message == OFFLINE_MSG) message = "Połączenie z serwerem wróciło."
            liveFailures = 0
        } else if (++liveFailures >= 3 && message != OFFLINE_MSG) {
            message = OFFLINE_MSG
        }
    }

    suspend fun refreshMarket() {
        val symbol = selected
        val iv = interval
        val book = Api.getObject("orderbook/$symbol")
        val newTrades = Api.getArray("trades/$symbol").objects().take(30)
        val newCandles = fillCandles(
            parseCandles(Api.getArray("candles/$symbol?limit=2000&interval=$iv")),
            TvIntervals.seconds(iv),
            continuous = true,
        )
        // Gracz zdążył przełączyć instrument lub interwał – nie pokazuj starych danych pod nową nazwą.
        if (symbol != selected || iv != interval) return
        bids = parseLevels(book.optJSONArray("bids"))
        asks = parseLevels(book.optJSONArray("asks"))
        trades = newTrades
        candles = newCandles
        stats = try {
            Api.getObject("stats")
        } catch (_: Exception) {
            JSONObject()
        }
    }

    /** Mini-wykresy na liście rynku. */
    private suspend fun refreshSparks() {
        val now = System.currentTimeMillis()
        if (now - sparkAt < 30_000L) return
        sparkAt = now
        for (a in assets.take(32)) {
            val symbol = a.optString("symbol")
            try {
                val list = fillCandles(
                    parseCandles(Api.getArray("candles/$symbol?limit=60&interval=5m")), 300
                )
                if (list.size >= 2) spark[symbol] = list.takeLast(48).map { it.close }
            } catch (_: Exception) {
                // Miniwykres jest opcjonalny.
            }
        }
    }

    /**
     * Historia moich transakcji i koszt pozycji. Nie przy każdym ticku rynku: po zmianie moich zleceń
     * (nowe, wykonane, anulowane), na żądanie albo najwyżej co 30 s.
     */
    suspend fun refreshTrades(force: Boolean = false) {
        val seen = orders.joinToString(",") { it.optString("id") + it.optString("status") + it.optString("remaining") }
        if (!force && seen == ordersSeen && System.currentTimeMillis() - tradesAt < 30_000) return
        ordersSeen = seen
        tradesAt = System.currentTimeMillis()
        // Starszy serwer nie ma tych tras – wtedy po prostu bez średniej ceny zakupu.
        myTrades = try { Api.getArray("me/trades?limit=200", true).objects() } catch (_: Exception) { myTrades }
        positions = try { Api.getObject("me/positions", auth = true) } catch (_: Exception) { positions }
    }

    suspend fun refreshAccount() {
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

    suspend fun refreshAll() {
        try {
            assets = Api.getArray("assets").objects()
            if (assets.none { it.optString("symbol") == selected } && assets.isNotEmpty()) {
                selected = assets.first().optString("symbol")
            }
            refreshMarket()
            // Online liczą się gracze (ranking); boty pokazujemy tylko w trybie offline.
            bots = if (Api.offline) try { Api.getArray("bots").objects() } catch (_: Exception) { emptyList() } else emptyList()
            leaderboard = if (Api.offline) emptyList() else try { Api.getArray("leaderboard").objects() } catch (_: Exception) { emptyList() }
            sentiment = try { Api.getObject("market/sentiment") } catch (_: Exception) { null }
            if (!Api.offline && Api.loggedIn) refreshNotifications()
            try { refreshSparks() } catch (_: Exception) {}
            status = if (Api.offline) "OFFLINE · symulacja z botami" else "ONLINE · wspólny rynek"
        } catch (error: Exception) {
            status = "BŁĄD RYNKU: ${error.message}"
        }
        refreshAccount()
        refreshTrades()
    }

    suspend fun refreshNotifications() {
        try {
            val n = Api.getObject("notifications", auth = true)
            notifications = n.optJSONArray("items").objects()
            unread = n.optInt("unread")
            announcement = n.optString("announcement")
        } catch (_: Exception) { }
        if (latestVersion.isEmpty()) latestVersion = try { Api.getObject("app/version").optString("latest") } catch (_: Exception) { "" }
    }
}
