package pl.virtualexchange.data

import org.json.JSONObject

/**
 * Decyduje, które dane pobrać teraz – jeden planista zamiast kilku nakładających się pętli.
 *
 * Wcześniej każdy sygnał rynku (transakcja na DOWOLNYM instrumencie, nawet wiadomość na czacie) pobierał od nowa
 * rynek wybranego instrumentu, statystyki, listę aktywów i konto, a niezależna pętla co 5 s robiła to samo
 * równolegle. Teraz:
 *  - rynek wybranego instrumentu (arkusz, transakcje, świece): po sygnale dla TEGO instrumentu, najwyżej raz na
 *    [MARKET_MIN_MS]; bez sygnałów co [MARKET_MAX_MS],
 *  - lista aktywów (ceny w listach) i konto: po dowolnym sygnale najwyżej co [ASSETS_MIN_MS] / [ACCOUNT_MIN_MS],
 *    bez sygnałów co [PERIOD_MS] (zrealizowane zlecenie na innym instrumencie widać więc najpóźniej po ok. 3 s),
 *  - statystyki 24 h, ranking i nastroje co [SLOW_MS], powiadomienia co [PERIOD_MS], miniwykresy co [SPARKS_MS].
 * Z gniazdem v2 ([push] = true) konto i powiadomienia odświeżają się po zdarzeniach WŁASNEGO konta (najwyżej co
 * [EVENT_MIN_MS]), a nie po każdej transakcji na rynku; odpytywanie zostaje jako siatka bezpieczeństwa co
 * [PUSH_ACCOUNT_MS] / [SLOW_MS] (zmiany bez zdarzenia, np. narastające wydobycie). Po zerwaniu gniazda – jak wyżej.
 * Sygnały, które przyjdą w trakcie pobierania, nie giną: planista liczy je numerami kolejnymi i [done] odhacza
 * tylko te, które były znane w chwili [plan].
 *
 * Czysta logika bez Androida – testowana w RefreshPlannerTest z własnym zegarem.
 */
class RefreshPlanner(private val clock: () -> Long = System::currentTimeMillis) {
    enum class Part { ASSETS, MARKET, STATS, ACCOUNT, NOTIFICATIONS, LISTS, SPARKS }

    /** Plan pobrania: części do pobrania i stan sygnałów w chwili planowania. */
    class Plan internal constructor(
        val parts: Set<Part>,
        internal val marketSeq: Long,
        internal val anySeq: Long,
        internal val accountEvt: Long = 0,
        internal val notifEvt: Long = 0,
    )

    companion object {
        const val MARKET_MIN_MS = 1_000L
        const val MARKET_MAX_MS = 5_000L
        const val ASSETS_MIN_MS = 3_000L
        const val ACCOUNT_MIN_MS = 3_000L
        const val PERIOD_MS = 5_000L
        const val SLOW_MS = 15_000L
        const val SPARKS_MS = 30_000L
        const val EVENT_MIN_MS = 1_000L
        const val PUSH_ACCOUNT_MS = 10_000L
    }

    private val last = HashMap<Part, Long>()
    private val forced = HashSet<Part>()
    private var marketSeq = 0L
    private var marketHandled = 0L
    private var anySeq = 0L
    private var assetsHandled = 0L
    private var accountHandled = 0L
    private var accountEvt = 0L
    private var accountEvtHandled = 0L
    private var notifEvt = 0L
    private var notifEvtHandled = 0L

    /** Czy działa gniazdo v2 ze zdarzeniami konta. */
    @get:Synchronized @set:Synchronized
    var push = false

    /**
     * Sygnał z gniazda rynku. [symbol]: instrument transakcji, `"*"` = nie wiadomo jaki (tryb offline, ponowne
     * połączenie) – wtedy traktujemy go jak sygnał dla wybranego.
     */
    @Synchronized
    fun onSignal(symbol: String, selected: String) {
        anySeq++
        if (symbol == "*" || symbol.equals(selected, ignoreCase = true)) marketSeq++
    }

    /** Zdarzenie konta z gniazda v2; [notifications] = także nowe powiadomienie. */
    @Synchronized
    fun onAccountEvent(notifications: Boolean) {
        accountEvt++
        if (notifications) notifEvt++
    }

    /** Wymuś pobranie wskazanych części przy najbliższym planie (np. po akcji gracza, zmianie instrumentu). */
    @Synchronized
    fun force(vararg parts: Part) {
        forced.addAll(parts)
    }

    private fun since(p: Part, now: Long): Long = now - (last[p] ?: Long.MIN_VALUE / 2)

    @Synchronized
    fun plan(): Plan {
        val now = clock()
        val due = HashSet<Part>()
        if (Part.MARKET in forced || since(Part.MARKET, now) >= MARKET_MAX_MS ||
            (marketSeq > marketHandled && since(Part.MARKET, now) >= MARKET_MIN_MS)) due += Part.MARKET
        if (Part.ASSETS in forced || since(Part.ASSETS, now) >= PERIOD_MS ||
            (anySeq > assetsHandled && since(Part.ASSETS, now) >= ASSETS_MIN_MS)) due += Part.ASSETS
        val acc = since(Part.ACCOUNT, now)
        if (Part.ACCOUNT in forced || acc >= (if (push) PUSH_ACCOUNT_MS else PERIOD_MS) ||
            (accountEvt > accountEvtHandled && acc >= EVENT_MIN_MS) ||
            (!push && anySeq > accountHandled && acc >= ACCOUNT_MIN_MS)) due += Part.ACCOUNT
        if (Part.STATS in forced || since(Part.STATS, now) >= SLOW_MS) due += Part.STATS
        val notif = since(Part.NOTIFICATIONS, now)
        if (Part.NOTIFICATIONS in forced || notif >= (if (push) SLOW_MS else PERIOD_MS) ||
            (notifEvt > notifEvtHandled && notif >= EVENT_MIN_MS)) due += Part.NOTIFICATIONS
        if (Part.LISTS in forced || since(Part.LISTS, now) >= SLOW_MS) due += Part.LISTS
        if (Part.SPARKS in forced || since(Part.SPARKS, now) >= SPARKS_MS) due += Part.SPARKS
        return Plan(due, marketSeq, anySeq, accountEvt, notifEvt)
    }

    /** Odhacza części z planu jako pobrane (także nieudane – ponowna próba w kolejnym cyklu, nie w pętli). */
    @Synchronized
    fun done(plan: Plan, parts: Set<Part> = plan.parts) {
        val now = clock()
        for (p in parts) {
            last[p] = now
            forced.remove(p)
        }
        if (Part.MARKET in parts) marketHandled = maxOf(marketHandled, plan.marketSeq)
        if (Part.ASSETS in parts) assetsHandled = maxOf(assetsHandled, plan.anySeq)
        if (Part.ACCOUNT in parts) {
            accountHandled = maxOf(accountHandled, plan.anySeq)
            accountEvtHandled = maxOf(accountEvtHandled, plan.accountEvt)
        }
        if (Part.NOTIFICATIONS in parts) notifEvtHandled = maxOf(notifEvtHandled, plan.notifEvt)
    }

    /** Plan „wszystko teraz” (dawne refreshAll po akcji gracza) – bez miniwykresów, jeśli są świeże. */
    @Synchronized
    fun planAll(): Plan {
        val now = clock()
        val parts = Part.values().toMutableSet()
        if (since(Part.SPARKS, now) < SPARKS_MS) parts -= Part.SPARKS
        return Plan(parts, marketSeq, anySeq, accountEvt, notifEvt)
    }

    /** Plan jednej części na żądanie (np. rynek po zmianie instrumentu, konto po złożeniu zlecenia). */
    @Synchronized
    fun planOnly(vararg parts: Part): Plan = Plan(parts.toSet(), marketSeq, anySeq, accountEvt, notifEvt)
}

/**
 * Instrument z komunikatu gniazda rynku: `update` → jego symbol, czat → null (nie zmienia rynku, bez odświeżania),
 * inny komunikat (np. `connected` po ponownym połączeniu) albo nieczytelny → "*" (odśwież oglądany instrument).
 */
fun signalSymbol(text: String): String? = try {
    val o = JSONObject(text)
    when (o.optString("type")) {
        "update" -> o.optString("symbol").ifBlank { "*" }
        "chat" -> null
        else -> "*"
    }
} catch (_: Exception) {
    "*"
}
