package pl.virtualexchange.data

import org.json.JSONObject

/** Serwer z listy (plik public/servers.json w repozytorium). */
data class ServerEntry(val name: String, val url: String, val note: String = "")

/**
 * Lista serwerów online. Aplikacja ma jej kopię z chwili budowania, a przy starcie pobiera aktualną z GitHuba,
 * więc po zmianie adresu serwera wystarczy poprawić plik w repozytorium – bez wydawania nowego APK.
 */
object ServerDirectory {
    const val FORMAT = 1
    const val MAX_BYTES = 64 * 1024
    private const val MAX_SERVERS = 20

    /** Najpierw gałąź main, a gdy jej nie ma albo nie ma tam pliku – beta. */
    val REMOTE = listOf(
        "https://raw.githubusercontent.com/Konradek3055/VirtualExchange/main/public/servers.json",
        "https://raw.githubusercontent.com/Konradek3055/VirtualExchange/beta/public/servers.json",
    )

    private val HOST = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*(:[0-9]{1,5})?$")
    private val PATH = Regex("^[A-Za-z0-9._~/-]*$")

    /**
     * Adres z listy w postaci `https://host[:port]/ścieżka/` albo null. Tylko https: lista prowadzi do serwerów
     * w internecie, a przez zwykłe http hasło i klucz konta szłyby jawnym tekstem.
     */
    fun normalize(raw: String): String? {
        val t = raw.trim()
        if (t.length > 200 || !t.lowercase().startsWith("https://")) return null
        val rest = t.substring("https://".length)
        val host = rest.substringBefore('/').lowercase()
        val path = if ('/' in rest) rest.substring(rest.indexOf('/')) else "/"
        if (!HOST.matches(host) || !PATH.matches(path) || "//" in path || "/../" in "$path/" || "/./" in "$path/") return null
        val port = host.substringAfter(':', "").toIntOrNull()
        if (port != null && port !in 1..65535) return null
        return "https://$host" + (if (path.endsWith("/")) path else "$path/")
    }

    /** Lista z pliku; null = plik nie jest listą serwerów (zły JSON albo brak pola servers). */
    fun parse(text: String): List<ServerEntry>? {
        val root = try { JSONObject(text) } catch (_: Exception) { return null }
        val arr = root.optJSONArray("servers") ?: return null
        val out = LinkedHashMap<String, ServerEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = normalize(o.optString("url")) ?: continue
            if (url in out) continue
            val name = o.optString("name").trim().take(40)
                .ifBlank { url.removePrefix("https://").substringBefore('/').substringBefore(':') }
            out[url] = ServerEntry(name, url, o.optString("note").trim().take(120))
            if (out.size >= MAX_SERVERS) break
        }
        return out.values.toList()
    }

    /** Kolejność prób: wybrany przez gracza, ostatnio działający, potem reszta w kolejności z pliku. */
    fun order(list: List<ServerEntry>, preferred: String?, lastGood: String?): List<ServerEntry> {
        val first = listOfNotNull(preferred, lastGood).mapNotNull { u -> list.firstOrNull { it.url == u } }
        return (first + list).distinct()
    }
}
