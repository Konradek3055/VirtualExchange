package pl.virtualexchange.local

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
    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZĄĆĘŁŃÓŚŹŻ"
    private val WORD_RE = Regex("[A-Za-zĄĆĘŁŃÓŚŹŻąćęłńóśźż]+|[.!?]")

    private fun pal(bg: String, sky: String, sky2: String, main: String, accent: String, enemy: String, ground: String) =
        linkedMapOf<String, Any>("bg" to bg, "sky" to sky, "sky2" to sky2, "main" to main, "accent" to accent, "enemy" to enemy, "ground" to ground)

    private class Theme(val words: List<String>, val place: String, val palette: LinkedHashMap<String, Any>)

    private val THEMES = listOf(
        Theme(listOf("kosm", "gwiazd", "planet", "space", "rakiet", "galakt", "ufo"), "space",
            pal("#070b1a", "#0b1230", "#36406b", "#4fc3f7", "#ffd54f", "#ef5350", "#4b4f63")),
        Theme(listOf("las", "drzew", "forest", "lis", "grzyb", "przyrod"), "forest",
            pal("#13241a", "#5aa0e6", "#d8ecd0", "#ff7043", "#ffd54f", "#8e24aa", "#6d9f58")),
        Theme(listOf("miast", "ulic", "city", "neon", "cyber"), "city",
            pal("#14121f", "#7fa7d6", "#e9eef5", "#00e5ff", "#ff4081", "#ffab00", "#8c8f96")),
        Theme(listOf("plaż", "morz", "ocean", "wysp", "beach", "pirat", "wod"), "beach",
            pal("#062a3a", "#4fb3ff", "#fff3d6", "#ff8a65", "#ffee58", "#26a69a", "#e8d39b")),
        Theme(listOf("zim", "śnieg", "snieg", "lód", "lod", "snow", "ice", "mróz"), "snow",
            pal("#0d1b2a", "#9cc3e6", "#f5fbff", "#1e88e5", "#e1f5fe", "#d81b60", "#f2f6fa")),
        Theme(listOf("zamek", "zamk", "rycer", "smok", "castle", "król", "krol", "magi", "czarodz"), "castle",
            pal("#1a1330", "#6d6fb0", "#e2d6f0", "#ffca28", "#ce93d8", "#e53935", "#7d7f86")),
        Theme(listOf("noc", "ciemn", "horror", "duch", "straszn", "night", "zombi"), "night",
            pal("#05070d", "#0b1230", "#36406b", "#b2ff59", "#ffab40", "#ff1744", "#2f4a3a")),
        Theme(listOf("dom", "kuchn", "pokój", "pokoj", "szkoł", "szkol", "home"), "home",
            pal("#2a1d14", "#c9a27e", "#f3e3cf", "#42a5f5", "#ffd54f", "#ef5350", "#a47552")),
        Theme(listOf("lawa", "ogień", "ogien", "wulkan", "piekł", "fire", "lava"), "night",
            pal("#1a0800", "#5d1a0b", "#ff8a50", "#ffd54f", "#ff6d00", "#b71c1c", "#4e342e")),
        Theme(listOf("cukier", "słodk", "slodk", "candy", "tęcz", "tecz", "jednoroż"), "home",
            pal("#2b1030", "#f48fb1", "#fff0f6", "#ec407a", "#80deea", "#7e57c2", "#f8bbd0")),
    )
    private val NAMES_KIND = listOf(listOf("robot", "android", "maszyn") to "robot",
        listOf("lis", "kot", "pies", "zając", "zajac", "miś", "mis", "smok", "ptak", "żab", "zab", "mysz", "wilk") to "animal")

    fun cleanText(s: String?, n: Int): String = TEXT_BAD.replace(s ?: "", "").trim().take(n)

    private fun themeOf(prompt: String): Theme {
        val p = prompt.lowercase()
        return THEMES.firstOrNull { t -> t.words.any { it in p } } ?: THEMES[1]
    }

    private fun levelFrom(p: String, base: Int): Int = when {
        listOf("bardzo trudn", "hardcore", "ekstremaln", "piekielnie trudn").any { it in p } -> 5
        listOf("trudn", "wyzwan", "hard").any { it in p } -> 4
        listOf("łatw", "latw", "prost", "dla dzieci", "spokojn", "easy").any { it in p } -> 2
        else -> base
    }

    private fun speedFrom(p: String): Int = when {
        listOf("bardzo szybk", "turbo", "błyskawic").any { it in p } -> 5
        listOf("szybk", "dynamiczn", "fast").any { it in p } -> 4
        listOf("woln", "spokojn", "relaks", "slow").any { it in p } -> 2
        else -> 3
    }

    fun namesFrom(prompt: String): List<String> {
        val out = ArrayList<String>()
        var start = true
        for (m in WORD_RE.findAll(prompt)) {
            val tok = m.value
            if (tok == "." || tok == "!" || tok == "?") { start = true; continue }
            if (!start && tok.length in 3..15 && tok[0] in UPPER && tok.substring(1) == tok.substring(1).lowercase() && tok !in out) out.add(tok)
            start = false
        }
        return out.take(3)
    }

    /** Projekt z opisu (ta sama kolejność pól co w Pythonie – ważne dla identycznego skryptu). */
    fun heuristicDesign(kind: String, genre: String, prompt: String, title: String, seed: Long): LinkedHashMap<String, Any> {
        val p = prompt.lowercase()
        val th = themeOf(prompt)
        val d = linkedMapOf<String, Any>("title" to title, "intro" to cleanText(prompt, 90), "palette" to LinkedHashMap(th.palette),
            "difficulty" to levelFrom(p, 3), "speed" to speedFrom(p), "seed" to seed, "place" to th.place)
        d["levels"] = when {
            listOf("dług", "dlug", "dużo poziom", "duzo poziom", "epick").any { it in p } -> 5
            listOf("krótk", "krotk", "mini", "szybka partia").any { it in p } -> 2
            else -> 3
        }
        if (kind == "anim") {
            val (cast, shots) = story(prompt, th.place, seed)
            d["cast"] = cast
            d["shots"] = shots
        }
        return d
    }

    private fun story(prompt: String, place: String, seed: Long): Pair<List<Map<String, Any>>, List<Map<String, Any>>> {
        val names = namesFrom(prompt)
        val p = prompt.lowercase()
        val kind0 = NAMES_KIND.firstOrNull { (w, _) -> w.any { it in p } }?.second ?: "kid"
        val hero = names.getOrNull(0) ?: mapOf("robot" to "Robo", "animal" to "Futrzak", "kid" to "Ala").getValue(kind0)
        val friend = names.getOrNull(1) ?: (if (kind0 != "robot") "Bzyk" else "Iskra")
        val cast = listOf(
            linkedMapOf<String, Any>("name" to hero, "color" to (if (kind0 == "animal") "#ff7043" else "#42a5f5"), "kind" to kind0),
            linkedMapOf<String, Any>("name" to friend, "color" to (if (kind0 == "robot") "#90a4ae" else "#ffd54f"),
                "kind" to (if (kind0 == "robot") "robot" else "animal")))
        val goal = cleanText(prompt, 60).ifEmpty { "wielka przygoda" }
        var other = PLACES[((seed / 7) % PLACES.size).toInt()]
        if (other == place) other = PLACES[(PLACES.indexOf(place) + 3) % PLACES.size]
        fun shot(pl: String, who: Int, line: String, action: String, cam: String) =
            linkedMapOf<String, Any>("place" to pl, "who" to who, "line" to line, "action" to action, "camera" to cam)
        val g = goal.take(1).uppercase() + goal.drop(1)
        val shots = listOf(
            shot(place, 0, "Cześć, jestem $hero! Dziś zaczyna się coś niezwykłego.", "wave", "wide"),
            shot(place, 1, "$hero, słyszałeś? $g!", "jump", "close"),
            shot(place, 0, "To brzmi jak zadanie dla nas. Ruszamy!", "walk", "low"),
            shot(other, 1, "Uważaj, tu jest dziwnie… i trochę strasznie.", "surprise", "orbit"),
            shot(other, 0, "Nie ma się czego bać, jesteśmy razem.", "talk", "close"),
            shot(other, 1, "Udało się! Wiedziałem, że damy radę.", "dance", "wide"),
            shot(place, 0, "Wracamy do domu – ale to dopiero początek.", "walk", "wide"))
        return cast to shots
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
