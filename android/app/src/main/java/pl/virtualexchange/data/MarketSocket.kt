package pl.virtualexchange.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Etap 4: protokół jednego gniazda `/ws/v2` (opis po stronie serwera: backend/app/ws_hub.py).
 *
 * Sygnały dla planisty odświeżania idą tym samym strumieniem co symbole instrumentów ([Api.ticks]); symbole są
 * wielkimi literami i cyframi, więc znaczniki z `~`/`!` nie zderzą się z żadnym instrumentem.
 * Czysta logika bez Androida – testowana w MarketSocketTest.
 */
object Signals {
    /** Zmiana gdzieś na rynku (paczka `market`) – odśwież ceny w listach, nie oglądany instrument. */
    const val ANY = "~"
    /** Zmiana na koncie (transakcja, zlecenie). */
    const val ACCOUNT = "!account"
    /** Nowe powiadomienie dla konta albo ogłoszenie dla wszystkich. */
    const val NOTIFICATIONS = "!notifications"
    /** Gniazdo v2 działa – konto i powiadomienia przychodzą jako zdarzenia, odpytywanie może być rzadsze. */
    const val PUSH_ON = "!push-on"
    /** Gniazdo v2 zerwane – wracamy do częstego odpytywania. */
    const val PUSH_OFF = "!push-off"
}

sealed class SocketMessage {
    /** Serwer przyjął logowanie. */
    object Hello : SocketMessage()
    /** Stary serwer: `/ws/v2` potraktował jak gniazdo instrumentu „V2” – trzeba wrócić do `/ws/market`. */
    object Legacy : SocketMessage()
    /** Sygnały dla planisty. */
    data class Emit(val signals: List<String>) : SocketMessage()
    object Ignore : SocketMessage()
}

object MarketSocket {
    fun auth(key: String): String = JSONObject().put("type", "auth").put("key", key).toString()

    /** Zmiana oglądanego instrumentu: rezygnacja ze starego, subskrypcja nowego, paczki rynku włączone. */
    fun resubscribe(old: String?, new: String): List<String> {
        val out = ArrayList<String>(2)
        if (!old.isNullOrBlank() && !old.equals(new, ignoreCase = true)) {
            out += JSONObject().put("type", "unsubscribe").put("symbols", JSONArray().put(old)).toString()
        }
        if (new.isNotBlank()) {
            out += JSONObject().put("type", "subscribe").put("symbols", JSONArray().put(new)).put("market", true).toString()
        }
        return out
    }

    fun parse(text: String): SocketMessage = try {
        val o = JSONObject(text)
        when (o.optString("type")) {
            "hello" -> if (o.optInt("v") == 2) SocketMessage.Hello else SocketMessage.Legacy
            "connected" -> SocketMessage.Legacy
            "update" -> o.optString("symbol").let {
                if (it.isBlank()) SocketMessage.Ignore else SocketMessage.Emit(listOf(it))
            }
            "market" -> SocketMessage.Emit(listOf(Signals.ANY))
            "account" -> {
                val reasons = o.optJSONArray("reasons")
                val list = (0 until (reasons?.length() ?: 0)).map { reasons!!.optString(it) }
                val out = mutableListOf(Signals.ACCOUNT)
                if ("notification" in list) out += Signals.NOTIFICATIONS
                SocketMessage.Emit(out)
            }
            else -> SocketMessage.Ignore      // pong, czat, przyszłe typy
        }
    } catch (_: Exception) {
        SocketMessage.Ignore
    }
}
