package pl.virtualexchange.local

import org.json.JSONArray
import org.json.JSONObject
import pl.virtualexchange.data.ApiError

/**
 * AI studia offline – przeniesione 1:1 z backend/app/studio_ai.py (projekt z opisu bez modelu i skład skryptu).
 * Zgodność sprawdza StudioAiTest na wzorcu tools/studio_ai_expected.py. Model językowy działa tylko na serwerze;
 * w telefonie zawsze jest analizator opisu, a gra powstaje z szablonów silnika VX z APK (assets/vx/szablony).
 */
object StudioAi {
    /** Czytanie szablonu z APK (ustawia MainActivity); w testach – z dysku. */
    @Volatile var readTemplate: ((String) -> String?)? = null

    val GAME_TEMPLATES = mapOf("platformer" to "platformer", "shooter" to "shooter", "racing" to "racing", "puzzle" to "puzzle",
        "tower" to "tower", "dungeon" to "dungeon", "rhythm" to "rhythm")
    const val HEADER = "import json\nCONFIG = json.loads("
    const val MAX_PROMPT = 600
    val PLACES = listOf("forest", "city", "space", "beach", "home", "castle", "night", "snow")
    private val TEXT_BAD = Regex("[\\x00-\\x1f\\x7f<>{}\\[\\]\\\\`$]")
    val LANGS = listOf("pl", "en", "de", "es", "fr")
    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZĄĆĘŁŃÓŚŹŻÄÖÜÁÉÍÓÚÑÀÂÇÈÊËÎÏÔÙÛŒ"
    private val WORD_RE = Regex("[A-Za-zĄĆĘŁŃÓŚŹŻąćęłńóśźżÄÖÜäöüßÁÉÍÓÚÑáéíóúñÀÂÇÈÊËÎÏÔÙÛŒàâçèêëîïôùûœ]+|[.!?]")

    @Volatile private var dataCache: JSONObject? = null

    /** Słowa kluczowe, motywy, imiona i historia w kilku językach (szablony/ai_dane.json – ten sam plik co na serwerze). */
    private fun data(): JSONObject {
        dataCache?.let { return it }
        val raw = readTemplate?.invoke("ai_dane.json") ?: throw ApiError("Brak danych AI studia w aplikacji", 500)
        return JSONObject(raw).also { dataCache = it }
    }

    private fun strings(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }

    fun langOf(v: String?): String = if (v in LANGS) v!! else "en"

    fun cleanText(s: String?, n: Int): String = TEXT_BAD.replace(s ?: "", "").trim().take(n)

    private fun themeOf(prompt: String): Pair<String, LinkedHashMap<String, Any>> {
        val p = prompt.lowercase()
        val d = data()
        val keys = strings(d.getJSONArray("palette_keys"))
        val themes = d.getJSONArray("themes")
        var pick = themes.getJSONObject(d.getInt("default_theme"))
        for (i in 0 until themes.length()) {
            val t = themes.getJSONObject(i)
            if (strings(t.getJSONArray("words")).any { it in p }) { pick = t; break }
        }
        val cols = strings(pick.getJSONArray("palette"))
        val pal = LinkedHashMap<String, Any>()
        keys.forEachIndexed { i, k -> pal[k] = cols[i] }
        return pick.getString("place") to pal
    }

    private fun graded(p: String, table: JSONArray, default: Int): Int {
        for (i in 0 until table.length()) {
            val row = table.getJSONArray(i)
            if (strings(row.getJSONArray(1)).any { it in p }) return row.getInt(0)
        }
        return default
    }

    fun namesFrom(prompt: String): List<String> {
        val out = ArrayList<String>()
        var start = true
        var prev = ""
        val articles = strings(data().getJSONArray("articles")).toSet()
        for (m in WORD_RE.findAll(prompt)) {
            val tok = m.value
            if (tok == "." || tok == "!" || tok == "?") { start = true; continue }
            if (!start && prev !in articles && tok.length in 3..15 && tok[0] in UPPER && tok.substring(1) == tok.substring(1).lowercase() && tok !in out) out.add(tok)
            start = false
            prev = tok.lowercase()
        }
        return out.take(3)
    }

    /** Projekt z opisu (ta sama kolejność pól co w Pythonie – ważne dla identycznego skryptu). */
    fun heuristicDesign(kind: String, genre: String, prompt: String, title: String, seed: Long, lang: String = "en"): LinkedHashMap<String, Any> {
        val lg = langOf(lang)
        val p = prompt.lowercase()
        val (place, pal) = themeOf(prompt)
        val d = data()
        val out = linkedMapOf<String, Any>("title" to title, "intro" to cleanText(prompt, 90), "palette" to pal,
            "difficulty" to graded(p, d.getJSONArray("difficulty"), 3), "speed" to graded(p, d.getJSONArray("speed"), 3),
            "seed" to seed, "place" to place, "lang" to lg, "levels" to graded(p, d.getJSONArray("length"), 3))
        if (kind == "anim") {
            val (cast, shots) = story(prompt, place, seed, lg)
            out["cast"] = cast
            out["shots"] = shots
        }
        return out
    }

    private fun story(prompt: String, place: String, seed: Long, lang: String): Pair<List<Map<String, Any>>, List<Map<String, Any>>> {
        val d = data()
        val names = namesFrom(prompt)
        val p = prompt.lowercase()
        var kind0 = "kid"
        val kinds = d.getJSONArray("kinds")
        for (i in 0 until kinds.length()) {
            val row = kinds.getJSONArray(i)
            if (strings(row.getJSONArray(1)).any { it in p }) { kind0 = row.getString(0); break }
        }
        val nm = d.getJSONObject("names").getJSONObject(lang)
        val hero = names.getOrNull(0) ?: nm.getString(kind0)
        val friend = names.getOrNull(1) ?: (if (kind0 != "robot") nm.getString("friend") else nm.getString("friend_robot"))
        val cast = listOf(
            linkedMapOf<String, Any>("name" to hero, "color" to (if (kind0 == "animal") "#ff7043" else "#42a5f5"), "kind" to kind0),
            linkedMapOf<String, Any>("name" to friend, "color" to (if (kind0 == "robot") "#90a4ae" else "#ffd54f"),
                "kind" to (if (kind0 == "robot") "robot" else "animal")))
        var goal = cleanText(prompt, 60).ifEmpty { nm.getString("goal") }
        goal = goal.take(1).uppercase() + goal.drop(1)
        var other = PLACES[((seed / 7) % PLACES.size).toInt()]
        if (other == place) other = PLACES[(PLACES.indexOf(place) + 3) % PLACES.size]
        val lines = strings(d.getJSONObject("story").getJSONArray(lang)).map { it.replace("{hero}", hero).replace("{goal}", goal) }
        val plan = listOf(listOf(place, 0, "wave", "wide"), listOf(place, 1, "jump", "close"), listOf(place, 0, "walk", "low"),
            listOf(other, 1, "surprise", "orbit"), listOf(other, 0, "talk", "close"), listOf(other, 1, "dance", "wide"), listOf(place, 0, "walk", "wide"))
        val shots = plan.mapIndexed { i, s ->
            linkedMapOf<String, Any>("place" to s[0], "who" to s[1], "line" to lines[i], "action" to s[2], "camera" to s[3])
        }
        return cast to shots
    }

    /** Napisy w grze (HUD, menu) w języku oglądającego; dialogi zostają w języku autora. */
    fun withUiLang(script: String, lang: String): String {
        if (!script.startsWith(HEADER)) return script
        val cut = script.indexOf('\n', HEADER.length)
        if (cut < 0) return script
        return script.substring(0, cut + 1) + "CONFIG[\"ui\"] = \"" + langOf(lang) + "\"\n" + script.substring(cut + 1)
    }

    fun templateFor(kind: String, genre: String): String = if (kind == "anim") "film" else GAME_TEMPLATES[genre] ?: "platformer"

    /** json.dumps z Pythona (separatory ", " i ": ", ensure_ascii=True). */
    fun pyDumps(v: Any?): String {
        val sb = StringBuilder()
        fun str(s: String) {
            sb.append('"')
            for (ch in s) {
                when {
                    ch == '"' -> sb.append("\\\"")
                    ch == '\\' -> sb.append("\\\\")
                    ch == '\n' -> sb.append("\\n")
                    ch == '\r' -> sb.append("\\r")
                    ch == '\t' -> sb.append("\\t")
                    ch == '\b' -> sb.append("\\b")
                    ch == '\u000c' -> sb.append("\\f")
                    ch.code < 0x20 || ch.code > 0x7f -> sb.append("\\u").append(String.format("%04x", ch.code))
                    else -> sb.append(ch)
                }
            }
            sb.append('"')
        }
        fun go(x: Any?) {
            when (x) {
                null -> sb.append("null")
                is String -> str(x)
                is Boolean -> sb.append(if (x) "true" else "false")
                is Int, is Long -> sb.append(x.toString())
                is Double -> sb.append(if (x == Math.floor(x) && !x.isInfinite() && Math.abs(x) < 1e16) "%.1f".format(java.util.Locale.ROOT, x) else x.toString())
                is Float -> go(x.toDouble())
                is Number -> sb.append(x.toString())
                is Map<*, *> -> {
                    sb.append('{')
                    var first = true
                    for ((k, value) in x) {
                        if (!first) sb.append(", ")
                        first = false
                        str(k.toString()); sb.append(": "); go(value)
                    }
                    sb.append('}')
                }
                is List<*> -> {
                    sb.append('[')
                    x.forEachIndexed { i, value -> if (i > 0) sb.append(", "); go(value) }
                    sb.append(']')
                }
                else -> str(x.toString())
            }
        }
        go(v)
        return sb.toString()
    }

    fun configLine(design: Map<String, Any>, extra: Map<String, Any>?): String {
        val cfg = LinkedHashMap(design)
        if (extra != null) cfg.putAll(extra)
        return "CONFIG = json.loads(" + pyDumps(pyDumps(cfg)) + ")"
    }

    fun assemble(template: String, design: Map<String, Any>, extra: Map<String, Any>?): String {
        val read = readTemplate ?: throw ApiError("Brak szablonów silnika VX w aplikacji", 500)
        val common = read("wspolne.vx") ?: throw ApiError("Brak szablonu: wspolne.vx", 500)
        val body = read("$template.vx") ?: throw ApiError("Brak szablonu: $template.vx", 500)
        return "import json\n" + configLine(design, extra) + "\n" + common + "\n" + body
    }

    /** org.json → mapy Kotlina (zachowujemy kolejność z JSON-a zapisanego przez nas). */
    fun toPlain(v: Any?): Any? = when (v) {
        is org.json.JSONObject -> LinkedHashMap<String, Any?>().also { m -> v.keys().forEach { k -> m[k] = toPlain(v.get(k)) } }
        is org.json.JSONArray -> (0 until v.length()).map { toPlain(v.get(it)) }
        org.json.JSONObject.NULL -> null
        else -> v
    }
}
