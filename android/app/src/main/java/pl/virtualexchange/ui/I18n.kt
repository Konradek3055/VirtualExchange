package pl.virtualexchange.ui

import android.content.Context
import android.util.Log
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import org.json.JSONArray
import java.util.Locale

/**
 * Dwa języki interfejsu: polski (źródłowy) i angielski.
 *
 * Teksty w kodzie, w trybie offline i z serwera są po polsku; słownik `assets/i18n_en.json` zamienia je na angielskie
 * w chwili wyświetlenia. Teksty z liczbami („Poziom 3 / 5”) dopasowuje wzorzec („Poziom {} / {}”), a wstawione
 * fragmenty są tłumaczone osobno. Brak tłumaczenia = tekst polski, nigdy błąd.
 */
object I18n {
    private const val FILE = "ve_ui"
    private const val KEY = "ui_lang"

    /** "system", "pl" albo "en" – wybór gracza w Ustawieniach. */
    var choice by mutableStateOf("system")
        private set

    /** Język faktycznie używany; zmiana przerysowuje wszystkie teksty. */
    var lang by mutableStateOf("pl")
        private set

    private var appContext: Context? = null
    private var exact: Map<String, String> = emptyMap()
    private var byPrefix: Map<String, List<Template>> = emptyMap()
    private var wildcard: List<Template> = emptyList()
    private var fragments: List<Pair<String, String>> = emptyList()
    private var fragmentTemplates: List<Template> = emptyList()
    private val cache = HashMap<String, String>()
    private var loaded = false

    private class Template(val regex: Regex, val parts: List<String>)

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        choice = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, "system") ?: "system"
        lang = resolve(choice)
    }

    fun set(ctx: Context, value: String) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, value).apply()
        choice = value
        lang = resolve(value)
    }

    private fun resolve(c: String): String = when (c) {
        "pl", "en" -> c
        else -> if (Locale.getDefault().language == "pl") "pl" else "en"
    }

    val english: Boolean get() = lang == "en"

    @Synchronized
    private fun load() {
        if (loaded) return
        val ctx = appContext ?: return
        loaded = true
        try {
            val arr = JSONArray(ctx.assets.open("i18n_en.json").bufferedReader().use { it.readText() })
            val ex = HashMap<String, String>(arr.length() * 2)
            val pre = HashMap<String, MutableList<Template>>()
            val wild = ArrayList<Template>()
            val frag = ArrayList<Pair<String, String>>()
            val fragT = ArrayList<Template>()
            for (i in 0 until arr.length()) {
                val e = arr.getJSONArray(i)
                val pl = e.getString(0); val en = e.getString(1); val kind = e.optString(2)
                if (kind.contains('f')) {
                    if (pl.contains("{}")) fragmentTemplate(pl, en)?.let { fragT += it } else frag += pl to en
                }
                if (!pl.contains("{}")) { ex[pl] = en; continue }
                val plParts = pl.split("{}")
                val pattern = plParts.joinToString("(.+?)") { Regex.escape(it) }
                val t = Template(Regex("^$pattern$", RegexOption.DOT_MATCHES_ALL), en.split("{}"))
                val head = plParts.first()
                if (head.length >= 2) pre.getOrPut(head.substring(0, 2)) { ArrayList() } += t else wild += t
            }
            exact = ex; byPrefix = pre; wildcard = wild
            fragments = frag.filter { it.first.trim().length >= 4 }.sortedByDescending { it.first.length }
            fragmentTemplates = fragT
        } catch (e: Exception) {
            Log.w("VirtualExchange", "Brak słownika tłumaczeń – zostaje polski", e)
        }
    }

    /**
     * Wzorzec zdania wyszukiwany wewnątrz dłuższego tekstu (np. zdania opisu sprzętu z serwera).
     * Brzegowe spacje pomijamy; końcowe {} łapie jedną liczbę lub słowo.
     */
    private fun fragmentTemplate(pl: String, en: String): Template? {
        val p = pl.trim(); val e = en.trim()
        val parts = p.split("{}")
        if (parts.joinToString("").trim().length < 6) return null
        val sb = StringBuilder()
        parts.forEachIndexed { i, part ->
            sb.append(Regex.escape(part))
            if (i < parts.size - 1) sb.append(if (i == parts.size - 2 && parts.last().isEmpty()) "([\\d\\s,.%+−-]*\\d|\\S+)" else "(.+?)")
        }
        return Template(Regex(sb.toString()), e.split("{}"))
    }

    /** Tekst w bieżącym języku. W trybie polskim zwraca wejście bez zmian. */
    fun tr(text: String): String {
        if (lang != "en" || text.isEmpty()) return text
        load()
        synchronized(cache) { cache[text] }?.let { return it }
        val out = translate(text, 0)
        synchronized(cache) {
            if (cache.size > 6000) cache.clear()
            cache[text] = out
        }
        return out
    }

    private fun translate(text: String, depth: Int): String {
        exact[text]?.let { return it }
        // Spacje na brzegach (np. „ · ” przy sklejaniu) nie przeszkadzają w dopasowaniu.
        val core = text.trim()
        if (core.length != text.length && core.isNotEmpty()) {
            exact[core]?.let { return text.substring(0, text.indexOf(core[0])) + it + text.substring(text.lastIndexOf(core.last()) + 1) }
        }
        if (core.isEmpty() || !core.any { it.isLetter() }) return text
        if (depth < 3) {
            val candidates = (if (text.length >= 2) byPrefix[text.substring(0, 2)].orEmpty() else emptyList()) + wildcard
            for (t in candidates) {
                val m = t.regex.matchEntire(text) ?: continue
                val sb = StringBuilder(t.parts[0])
                for (g in 1 until t.parts.size) {
                    sb.append(translate(m.groupValues[g], depth + 1)).append(t.parts[g])
                }
                return sb.toString()
            }
        }
        // Teksty sklejane z kilku kawałków: najpierw osobno każdy element „a · b · c” i każda linia.
        var s = text
        if (depth < 3) {
            for (sep in arrayOf("\n", " · ", " • ")) {
                if (s.contains(sep)) {
                    val pieces = s.split(sep)
                    s = pieces.joinToString(sep) { translate(it, depth + 1) }
                }
            }
        }
        // Na końcu znane fragmenty i zdania-wzorce w środku tekstu.
        for ((pl, en) in fragments) if (s.contains(pl)) s = s.replace(pl, en)
        for (t in fragmentTemplates) {
            s = t.regex.replace(s) { m ->
                val sb = StringBuilder(t.parts[0])
                for (g in 1 until t.parts.size) sb.append(m.groupValues[g]).append(t.parts[g])
                sb.toString()
            }
        }
        return s
    }
}

/**
 * Zastępuje Text z Material 3 w całej aplikacji: tłumaczy tekst przed wyświetleniem.
 * [translate] = false dla treści graczy (czat, nazwy), których nie wolno zmieniać.
 */
@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    style: TextStyle = LocalTextStyle.current,
    translate: Boolean = true,
) {
    @Suppress("UNUSED_VARIABLE") val lang = I18n.lang   // odczyt stanu: zmiana języka przerysowuje tekst
    val shown = if (translate) I18n.tr(text) else text
    if (onTextLayout != null) {
        androidx.compose.material3.Text(text = shown, modifier = modifier, color = color, fontSize = fontSize, fontStyle = fontStyle,
            fontWeight = fontWeight, fontFamily = fontFamily, letterSpacing = letterSpacing, textDecoration = textDecoration,
            textAlign = textAlign, lineHeight = lineHeight, overflow = overflow, softWrap = softWrap, maxLines = maxLines,
            minLines = minLines, onTextLayout = onTextLayout, style = style)
    } else {
        androidx.compose.material3.Text(text = shown, modifier = modifier, color = color, fontSize = fontSize, fontStyle = fontStyle,
            fontWeight = fontWeight, fontFamily = fontFamily, letterSpacing = letterSpacing, textDecoration = textDecoration,
            textAlign = textAlign, lineHeight = lineHeight, overflow = overflow, softWrap = softWrap, maxLines = maxLines,
            minLines = minLines, style = style)
    }
}

/** Wariant z AnnotatedString (bez tłumaczenia – formatowane fragmenty składa wywołujący). */
@Composable
fun Text(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    inlineContent: Map<String, InlineTextContent> = mapOf(),
    style: TextStyle = LocalTextStyle.current,
) {
    androidx.compose.material3.Text(text = text, modifier = modifier, color = color, fontSize = fontSize, fontWeight = fontWeight, fontFamily = fontFamily,
        textAlign = textAlign, lineHeight = lineHeight, overflow = overflow, softWrap = softWrap, maxLines = maxLines,
        inlineContent = inlineContent, style = style)
}
