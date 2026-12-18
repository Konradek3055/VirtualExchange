package pl.virtualexchange.data

import org.json.JSONObject

/** Nowa wersja aplikacji z zakładki Releases publicznego repozytorium vxgra. */
data class AppRelease(val version: String, val page: String, val apk: String?)

object UpdateCheck {
    const val LATEST_API = "https://api.github.com/repos/Konradek3055/vxgra/releases/latest"
    const val RELEASES_PAGE = "https://github.com/Konradek3055/vxgra/releases/latest"
    private const val REPO = "https://github.com/Konradek3055/vxgra/"
    private val VERSION = Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){0,2}$")

    /**
     * Odpowiedź GitHuba → wydanie albo null. Linki tylko do repozytorium vxgra: przycisk „Pobierz” nie może
     * prowadzić nigdzie indziej, nawet gdyby odpowiedź była podmieniona.
     */
    fun parse(text: String): AppRelease? {
        val o = try { JSONObject(text) } catch (_: Exception) { return null }
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val version = o.optString("tag_name").removePrefix("v")
        if (!VERSION.matches(version)) return null
        val page = o.optString("html_url").takeIf { it.startsWith(REPO + "releases/") } ?: RELEASES_PAGE
        val assets = o.optJSONArray("assets")
        var apk: String? = null
        for (i in 0 until (assets?.length() ?: 0)) {
            val url = assets!!.optJSONObject(i)?.optString("browser_download_url").orEmpty()
            if (url.startsWith(REPO + "releases/download/") && url.endsWith(".apk")) { apk = url; break }
        }
        return AppRelease(version, page, apk)
    }

    /** true, gdy [a] to wyższa wersja niż [b] (1.10 > 1.9). */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }
}
