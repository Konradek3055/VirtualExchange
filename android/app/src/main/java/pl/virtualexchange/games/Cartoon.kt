package pl.virtualexchange.games

import kotlin.math.max
import kotlin.math.min

/**
 * Animacje ze studiów: z projektu (liczby) powstaje scenariusz – sceny, postacie, ruch, dialogi i muzyka.
 * Scenarzysta decyduje o spójności historii, animator o płynności ruchu (wygładzanie, rozciąganie),
 * grafik o tłach i detalach, dźwiękowiec o muzyce, a dopracowanie o przejściach, napisach i czołówce.
 */
class Film(val spec: GameSpec) {
    class Actor(val name: String, val color: Int, val shape: Int, val hat: Int, val eye: Float, val height: Float)
    /** Akcja postaci w scenie (czas w sekundach od początku sceny). */
    class Beat(val t0: Float, val t1: Float, val who: Int, val action: String, val x0: Float, val x1: Float, val text: String = "")
    class Scene(val dur: Float, val bg: String, val night: Boolean, val actors: List<Int>, val beats: List<Beat>,
                val caption: String, val pan: Float, val zoom: Float)

    val pal = Palette(spec)
    val rng = Rng(spec.seed * 3 + 1)
    val actors = ArrayList<Actor>()
    val scenes = ArrayList<Scene>()
    val title: String = spec.title.ifBlank { "Film" }
    val music = Music(spec.seed, spec.sound, spec.story, 1)
    val total: Float

    private val names = listOf("Pip", "Lola", "Bruno", "Mika", "Kuba", "Zuza", "Robo", "Fela", "Tosia", "Gucio", "Nina", "Max")
    private val bgs = mapOf(
        "comedy" to listOf("meadow", "city", "kitchen"), "adventure" to listOf("forest", "mountains", "ocean", "castle"),
        "scifi" to listOf("space", "city", "lab"), "fairy" to listOf("castle", "forest", "meadow"),
        "mystery" to listOf("city", "lab", "forest"),
    )
    private val stories = mapOf(
        "comedy" to listOf(
            "{A} wychodzi na spacer i nuci pod nosem." to "walk", "{B} chowa się i szykuje psikusa." to "hide",
            "Bu! {B} wyskakuje zza rogu." to "jump", "{A} podskakuje ze strachu!" to "fall",
            "{A}: Bardzo śmieszne…" to "talk", "Oboje wybuchają śmiechem." to "dance",
            "{A} obmyśla zemstę." to "talk", "Psikus się nie udaje – wpada sam {A}!" to "fall",
            "{B}: Remis?" to "talk", "Przybijają piątkę." to "wave", "I idą na lody." to "walk", "Koniec." to "wave"),
        "adventure" to listOf(
            "{A} znajduje starą mapę." to "look", "{A}: Skarb? Ruszamy!" to "talk", "{B} dołącza do wyprawy." to "walk",
            "Droga prowadzi przez gęsty las." to "walk", "Przepaść! Trzeba skoczyć." to "jump", "{B}: Uda się!" to "talk",
            "Za skałą czeka strażnik." to "look", "Ucieczka!" to "run", "W jaskini coś błyszczy…" to "look",
            "Skarb to… przyjaźń. I trochę złota." to "dance", "Powrót do domu." to "walk", "Koniec." to "wave"),
        "scifi" to listOf(
            "Rok 3024. {A} pilotuje statek." to "look", "Alarm! Nieznany sygnał." to "jump", "{B}: To wiadomość z Marsa!" to "talk",
            "Lądowanie na obcej planecie." to "walk", "{A} spotyka robota." to "look", "Robot mówi: Pip-pop!" to "talk",
            "Teleport!" to "teleport", "{B}: Gdzie my jesteśmy?" to "talk", "Statek-matka wraca po nich." to "look",
            "Wspólny taniec w zerowej grawitacji." to "dance", "Kurs na Ziemię." to "walk", "Koniec." to "wave"),
        "fairy" to listOf(
            "Dawno, dawno temu żył sobie {A}." to "walk", "W zamku mieszkał {B}." to "look", "Pewnego dnia zniknął klucz." to "look",
            "{A}: Pomogę ci go znaleźć!" to "talk", "Szukają w lesie." to "walk", "Sowa podpowiada drogę." to "talk",
            "Klucz jest w studni!" to "jump", "{B} dziękuje i urządza bal." to "dance", "Wszyscy tańczą do rana." to "dance",
            "I żyli długo i szczęśliwie." to "wave", "Koniec bajki." to "wave", "Koniec." to "wave"),
        "mystery" to listOf(
            "Noc. Z muzeum znika diament." to "look", "Detektyw {A} rusza do akcji." to "walk", "{B} był w pobliżu…" to "look",
            "{A}: Gdzie był pan o północy?" to "talk", "{B}: W domu! Słowo!" to "talk", "Ślad błota prowadzi do parku." to "walk",
            "Pościg!" to "run", "Diament w gnieździe sroki!" to "jump", "{A}: Sprawa zamknięta." to "talk",
            "{B} odetchnął z ulgą." to "dance", "Detektyw idzie spać." to "walk", "Koniec." to "wave"),
    )

    init {
        repeat(2 + (if (spec.story > 0.5f) 1 else 0)) { i ->
            actors += Actor(names[(spec.seed.toInt().and(0xffff) + i * 5) % names.size],
                Palette.hsv(pal.hue + i * 120f + rng.f(-20f, 20f), 0.55f + 0.3f * spec.art, 0.9f),
                rng.i(4), rng.i(4), rng.f(0.8f, 1.3f), rng.f(18f, 26f))
        }
        val n = when (spec.scope) { "large" -> 12; "medium" -> 7; else -> 4 }
        val lines = stories[spec.genre] ?: stories.getValue("comedy")
        val places = bgs[spec.genre] ?: bgs.getValue("comedy")
        val cut = max(3, (n * spec.contentScale).toInt())
        val a = actors[0].name; val b = actors[1].name
        for (i in 0 until cut) {
            // Dobry scenarzysta prowadzi historię po kolei; słaby gubi wątek i powtarza sceny.
            val idx = if (rng.chance(spec.story)) (i * lines.size / n).coerceAtMost(lines.size - 2) else rng.i(lines.size)
            val (text0, action) = if (i == cut - 1) lines.last() else lines[idx]
            val text = text0.replace("{A}", a).replace("{B}", b)
            val dur = 5.5f + rng.f(0f, 2.5f)
            val bg = places[(i / 2 + rng.i(if (spec.story > 0.5f) 1 else 3)) % places.size]
            val night = spec.genre == "mystery" || (rng.chance(0.2f) && spec.art > 0.4f)
            val who = if (text0.startsWith("{B}") || text0.contains("{B} ")) 1 else 0
            val beats = ArrayList<Beat>()
            val start = if (action == "walk" || action == "run") -20f else 30f + who * 10f
            val end = if (action == "walk" || action == "run") 70f else start
            beats += Beat(0f, dur, who, action, start, end, if (action == "talk" || i == 0 || spec.story > 0.6f) text else "")
            val other = 1 - who
            if (actors.size > other) {
                val otherAction = when (action) { "dance" -> "dance"; "run" -> "run"; "talk" -> "listen"; "jump" -> "fall"; else -> "idle" }
                val ox = if (action == "run") -45f else 65f - who * 30f
                beats += Beat(0f, dur, other, otherAction, ox, if (action == "run") 50f else ox)
            }
            if (actors.size > 2 && rng.chance(0.4f)) beats += Beat(dur * 0.3f, dur, 2, "wave", 85f, 85f)
            scenes += Scene(dur, bg, night, beats.map { it.who }.distinct(), beats,
                if (spec.polish > 0.4f || action == "talk") text else "", rng.f(-8f, 8f) * spec.motion, 1f + 0.08f * spec.motion * rng.f(0f, 1f))
        }
        total = scenes.sumOf { it.dur.toDouble() }.toFloat() + (if (spec.polish > 0.3f) 6f else 0f)
    }

    /** Czołówka (3 s) i napisy końcowe (3 s), gdy dopracowanie na to pozwala. */
    val titled get() = spec.polish > 0.3f

    /** Która scena i czas w niej dla czasu filmu t. Null = czołówka/napisy. */
    fun at(t: Float): Pair<Int, Float>? {
        var tt = t - (if (titled) 3f else 0f)
        if (tt < 0f) return null
        for ((i, s) in scenes.withIndex()) { if (tt < s.dur) return i to tt; tt -= s.dur }
        return null
    }

    /** Wygładzanie ruchu: dobry animator = płynne przyspieszenie, słaby = ruch liniowy i „szarpany”. */
    fun ease(x: Float): Float {
        val c = x.coerceIn(0f, 1f)
        val smooth = c * c * (3f - 2f * c)
        val m = spec.motion
        val choppy = if (m < 0.35f) (c * 8f).toInt() / 8f else c       // mało klatek kluczowych
        return choppy * (1f - m) + smooth * m
    }

    fun clampT(v: Float) = min(1f, max(0f, v))
}
