package pl.virtualexchange.vxengine

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Widok sceny w edytorze na telefonie: silnik w trybie edycji (bez skryptów), kamera obracana palcem,
 * dwa palce – przybliżanie i przesuwanie, stuknięcie – wybór obiektu.
 */
@SuppressLint("ViewConstructor")
class VxEditView(context: Context, project: String, private val onPick: (Int) -> Unit) : GLSurfaceView(context) {
    private var handle = 0L
    @Volatile private var pending: String? = project
    @Volatile var selected = 0
    private var yaw = 0.6f
    private var pitch = -0.5f
    private var dist = 16f
    private var tx = 0f
    private var ty = 0f
    private var tz = 0f
    private var w = 1
    private var h = 1

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(VxEngineView.MsaaChooser())
        preserveEGLContextOnPause = true
        setRenderer(object : Renderer {
            private var last = 0L
            override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                if (handle == 0L) { handle = VxNative.create("\u0001" + (pending ?: "{}"), context.assets, "vx/", ""); pending = null }
                VxNative.surfaceCreated(handle)
            }
            override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height }
            override fun onDrawFrame(gl: GL10?) {
                pending?.let { VxNative.editorReload(handle, it); pending = null }
                val now = System.nanoTime()
                val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                val fx = cos(pitch) * sin(yaw); val fy = sin(pitch); val fz = cos(pitch) * cos(yaw)
                VxNative.editorCamera(handle, tx - fx * dist, ty - fy * dist, tz - fz * dist, tx, ty, tz, selected)
                VxNative.frame(handle, dt, w, h, null, 0)
            }
        })
    }

    fun reload(project: String) { pending = project }

    /** Kamera na obiekt (po dodaniu albo wyborze). */
    fun focus(x: Float, y: Float, z: Float) { tx = x; ty = y; tz = z }

    fun modelInfo(name: String, cb: (JSONObject) -> Unit) {
        queueEvent { val s = if (handle != 0L) VxNative.modelInfo(handle, name) else "{}"; post { cb(try { JSONObject(s) } catch (_: Exception) { JSONObject() }) } }
    }

    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f
    private var moved = 0f
    private var downTime = 0L

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lastX = e.x; lastY = e.y; moved = 0f; downTime = System.currentTimeMillis() }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount >= 2) {
                lastSpan = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                lastMidX = (e.getX(0) + e.getX(1)) / 2; lastMidY = (e.getY(0) + e.getY(1)) / 2
                moved = 999f
            }
            MotionEvent.ACTION_MOVE -> if (e.pointerCount >= 2) {
                val span = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                val mx = (e.getX(0) + e.getX(1)) / 2; val my = (e.getY(0) + e.getY(1)) / 2
                if (lastSpan > 10f) dist = (dist * lastSpan / span).coerceIn(2f, 200f)
                // przesuwanie dwoma palcami (w płaszczyźnie widoku)
                val k = dist * 0.0022f
                val rx = cos(yaw); val rz = -sin(yaw)
                tx -= (mx - lastMidX) * k * rx; tz -= (mx - lastMidX) * k * rz
                ty += (my - lastMidY) * k
                lastSpan = span; lastMidX = mx; lastMidY = my
            } else {
                val dx = e.x - lastX; val dy = e.y - lastY
                moved += kotlin.math.abs(dx) + kotlin.math.abs(dy)
                yaw -= dx * 0.006f
                pitch = (pitch - dy * 0.006f).coerceIn(-1.5f, 0.3f)
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_UP -> if (moved < 20f && System.currentTimeMillis() - downTime < 400) {
                val x = e.x; val y = e.y
                queueEvent { val id = if (handle != 0L) VxNative.editorPick(handle, x, y) else 0; post { onPick(id) } }
            }
        }
        return true
    }

    fun release() { val hd = handle; handle = 0L; if (hd != 0L) queueEvent { VxNative.destroy(hd) } }
}

private val EBg = Color(0xFF0E1013)
private val EPanel = Color(0xFF171A1F)
private val ECard = Color(0xFF1F232A)
private val EMuted = Color(0xFF8A93A0)
private val EAccent = Color(0xFF2F81F7)

private val SHAPES = listOf("cube" to "Sześcian", "sphere" to "Kula", "plane" to "Płaszczyzna", "cylinder" to "Walec", "cone" to "Stożek",
    "pyramid" to "Ostrosłup", "disc" to "Dysk", "torus" to "Torus", "capsule" to "Kapsuła")
private val COLORS = listOf("#e0e0e0", "#ffffff", "#2b2b2b", "#e53935", "#fb8c00", "#fdd835", "#43a047", "#1e88e5", "#8e24aa", "#6d4c41", "#7fa86a", "#ff80ab")
private val TEXTURES = listOf("" to "brak", "tekstury/trawa.png" to "trawa", "tekstury/cegly.png" to "cegły", "tekstury/drewno.png" to "drewno")
private val MODELS = listOf("modele/lis.glb" to "Lis (animowany)", "modele/ludzik.glb" to "Ludzik (animowany)")

/** Nowy projekt gry: podłoga, gracz sterowany blokami, moneta. */
fun newVxProject(title: String): String {
    val p = JSONObject()
    p.put("format", "vx-project").put("version", 1).put("name", title)
    p.put("settings", JSONObject().put("start_scene", "main").put("screen_width", 360))
    val env = JSONObject().put("sky_top", "#4a90d9").put("sky_bottom", "#cfe6f5").put("sun", JSONArray(listOf(-0.5, -1, -0.35)))
        .put("sun_color", "#fff4e0").put("sun_power", 1).put("ambient", "#8fa6c4").put("fog", JSONArray(listOf("#cfe6f5", 40, 150)))
        .put("shadows", true).put("shadow_size", 25)
        .put("camera", JSONObject().put("pos", JSONArray(listOf(0, 7, 12))).put("target", JSONArray(listOf(0, 0, 0))).put("fov", 60))
    fun ent(id: Int, name: String, shape: String, pos: List<Number>, scale: List<Number>, color: String) = JSONObject()
        .put("id", id).put("name", name).put("shape", shape).put("pos", JSONArray(pos)).put("rot", JSONArray(listOf(0, 0, 0)))
        .put("scale", JSONArray(scale)).put("color", color)
    val ents = JSONArray()
    ents.put(ent(1, "Podłoga", "plane", listOf(0, 0, 0), listOf(30, 1, 30), "#7fa86a").put("body", "static").put("pattern", "noise").put("pattern_color", "#2e4d2266"))
    ents.put(ent(2, "Gracz", "capsule", listOf(0, 1, 0), listOf(1, 2, 1), "#42a5f5").put("body", "dynamic").put("script", "Graf_Gracz"))
    ents.put(ent(3, "Moneta", "torus", listOf(3, 1, -2), listOf(0.8, 0.8, 0.8), "#fdd835").put("emissive", 0.3).put("trigger", true).put("script", "Graf_Moneta"))
    p.put("scenes", JSONObject().put("main", JSONObject().put("environment", env).put("entities", ents)))
    p.put("scripts", JSONObject().put("main.vx", "def start():\n    camera_follow(find(\"Gracz\"), distance=9, height=5)\n\ndef draw():\n    text(\"Strzałki – ruch, spacja – skok\", 12, 12, 16, \"white\")\n"))
    // bloki gracza: ruch strzałkami i skok
    fun node(id: Int, type: String, x: Int, y: Int, params: JSONObject = JSONObject()) = JSONObject().put("id", id).put("type", type).put("x", x).put("y", y).put("params", params)
    fun link(f: Int, o: Int, t: Int, i: Int) = JSONObject().put("from", f).put("out", o).put("to", t).put("in", i)
    val gn = JSONArray(); val gl = JSONArray()
    val dirs = listOf("left" to listOf(-5, 0, 0), "right" to listOf(5, 0, 0), "up" to listOf(0, 0, -5), "down" to listOf(0, 0, 5))
    dirs.forEachIndexed { i, (k, v) ->
        gn.put(node(10 + i * 2, "on_key", 40, 40 + i * 160, JSONObject().put("key", k)))
        gn.put(node(11 + i * 2, "move", 320, 40 + i * 160, JSONObject().put("x", v[0]).put("y", v[1]).put("z", v[2])))
        gl.put(link(10 + i * 2, 0, 11 + i * 2, 0))
    }
    gn.put(node(30, "on_key_press", 40, 700, JSONObject().put("key", "space"))); gn.put(node(31, "jump", 320, 700, JSONObject().put("force", 8)))
    gn.put(node(32, "sfx", 600, 700, JSONObject().put("name", "jump")))
    gl.put(link(30, 0, 31, 0)); gl.put(link(31, 0, 32, 0))
    val mn = JSONArray(); val ml = JSONArray()
    mn.put(node(1, "on_update", 40, 40)); mn.put(node(2, "rotate", 320, 40, JSONObject().put("y", 120)))
    ml.put(link(1, 0, 2, 0))
    mn.put(node(3, "on_trigger_enter", 40, 240)); mn.put(node(4, "sfx", 320, 240, JSONObject().put("name", "coin")))
    mn.put(node(5, "emit", 600, 240)); mn.put(node(6, "destroy", 880, 240))
    ml.put(link(3, 0, 4, 0)); ml.put(link(4, 0, 5, 0)); ml.put(link(5, 0, 6, 0))
    p.put("graphs", JSONObject().put("gracz", JSONObject().put("nodes", gn).put("links", gl))
        .put("moneta", JSONObject().put("nodes", mn).put("links", ml)))
    p.put("assets", JSONObject())
    return p.toString()
}

private fun graphClass(name: String): String {
    val id = name.map { if (it.isLetterOrDigit() || it == '_') it else '_' }.joinToString("").ifEmpty { "v_" }
    val n = if (id[0].isDigit()) "v_$id" else id
    return "Graf_" + n.replaceFirstChar { it.uppercase() }
}

@Composable
private fun EChip(label: String, selected: Boolean = false, color: Color = ECard, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(if (selected) EAccent else color).clickable(onClick = onClick)
        .padding(horizontal = 11.dp, vertical = 7.dp)) {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun Label(t: String) = Text(t, color = EMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp, bottom = 3.dp))

@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)

@Composable
private fun Field(value: String, number: Boolean = false, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    BasicTextField(value, onChange, singleLine = true, textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
        cursorBrush = SolidColor(EAccent), keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(ECard).padding(horizontal = 10.dp, vertical = 8.dp))
}

/** Krokomierz: − wartość + (np. pozycja X). */
@Composable
private fun Stepper(label: String, color: Color, value: Double, step: Double, min: Double = -1e9, onChange: (Double) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(ECard)) {
        Box(Modifier.background(color).padding(horizontal = 6.dp, vertical = 7.dp)) { Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        Text("−", color = Color.White, fontSize = 18.sp, modifier = Modifier.clickable { onChange((value - step).coerceAtLeast(min)) }.padding(horizontal = 9.dp))
        Text(((value * 100).roundToInt() / 100.0).toString(), color = Color.White, fontSize = 13.sp, modifier = Modifier.width(44.dp))
        Text("+", color = Color.White, fontSize = 18.sp, modifier = Modifier.clickable { onChange(value + step) }.padding(horizontal = 9.dp))
    }
}

/**
 * Edytor projektu gry na telefonie – ten sam format co edytor na PC (.vxp). Scena, obiekty, właściwości,
 * bloki (skrypty wizualne), kod VX, ustawienia świata, uruchomienie gry.
 */
@Composable
fun VxProjectEditor(initial: String?, title: String = "Gra", onSave: ((String) -> Unit)?, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("vx_editor", Context.MODE_PRIVATE) }
    val proj = remember {
        val src = initial?.takeIf { it.trimStart().startsWith("{") } ?: prefs.getString("project", null)?.takeIf { initial == null } ?: newVxProject(title)
        try { JSONObject(src) } catch (_: Exception) { JSONObject(newVxProject(title)) }
    }
    var version by remember { mutableIntStateOf(0) }
    var selected by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var codeFile by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Przeciągnij palcem – obrót widoku, dwa palce – zoom i przesuwanie, stuknij obiekt – wybór.") }
    var dirty by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<VxEditView?>(null) }
    val clipsCache = remember { mutableStateMapOf<String, List<String>>() }
    DisposableEffect(Unit) { onDispose { view?.release() } }

    val sceneName = proj.optJSONObject("settings")?.optString("start_scene", "main") ?: "main"
    val scene = proj.getJSONObject("scenes").getJSONObject(sceneName)
    val ents = scene.getJSONArray("entities")
    fun changed(reloadView: Boolean = true, bump: Boolean = true) {
        if (bump) version++
        dirty = true
        if (reloadView) view?.reload(proj.toString())
        if (initial == null) prefs.edit().putString("project", proj.toString()).apply()
    }
    fun entById(id: Int): JSONObject? { for (i in 0 until ents.length()) if (ents.getJSONObject(i).optInt("id") == id) return ents.getJSONObject(i); return null }
    fun nextId(): Int { var m = 0; for (i in 0 until ents.length()) m = maxOf(m, ents.getJSONObject(i).optInt("id")); return m + 1 }
    fun select(id: Int) { selected = id; view?.selected = id; if (id != 0 && tab == 0) tab = 1 }

    if (playing) { VxPlayer(proj.toString(), proj.optString("name", title)) { playing = false }; return }
    codeFile?.let { f ->
        Column(Modifier.fillMaxSize().background(EBg)) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                EChip("← Wróć") { codeFile = null }
                Text("  $f", color = Color.White, fontSize = 15.sp)
            }
            VxEditor(initial = proj.getJSONObject("scripts").optString(f)) { c -> proj.getJSONObject("scripts").put(f, c); changed() }
        }
        return
    }
    val graphDefs = remember { try { JSONArray(VxNative.graphDefs()) } catch (_: Throwable) { JSONArray() } }

    Column(Modifier.fillMaxSize().background(EBg)) {
        // ---- pasek
        Row(Modifier.fillMaxWidth().background(EPanel).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EChip("✕") { onClose() }
            Text(proj.optString("name", title) + if (dirty) " *" else "", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f), maxLines = 1)
            EChip("▶ Graj", color = Color(0xFF238636)) {
                val errs = try { JSONObject(VxNative.checkProject(proj.toString())) } catch (_: Throwable) { JSONObject() }
                val bad = errs.keys().asSequence().firstOrNull { errs.optString(it).isNotBlank() }
                if (bad != null) status = "Błąd w $bad: ${errs.optString(bad)}" else playing = true
            }
            if (onSave != null) EChip("Zapisz", color = EAccent) { onSave(proj.toString()); dirty = false; status = "Zapisano grę w projekcie studia" }
        }
        // ---- scena
        Box(Modifier.fillMaxWidth().weight(0.42f)) {
            AndroidView(factory = { c -> VxEditView(c, proj.toString()) { id -> select(id) }.also { view = it } }, modifier = Modifier.fillMaxSize())
            Text(status, color = Color.White, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomStart).background(Color(0x88000000)).padding(6.dp))
        }
        // ---- zakładki
        Row(Modifier.fillMaxWidth().background(EPanel).horizontalScroll(rememberScrollState()).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("Obiekty", "Właściwości", "Dodaj", "Bloki", "Kod", "Świat").forEachIndexed { i, t -> EChip(t, tab == i, EPanel) { tab = i } }
        }
        key(version) {
            Column(Modifier.fillMaxWidth().weight(0.58f).verticalScroll(rememberScrollState()).padding(12.dp)) {
                when (tab) {
                    0 -> { // ---- hierarchia
                        for (i in 0 until ents.length()) {
                            val e = ents.getJSONObject(i)
                            val id = e.optInt("id")
                            val icon = when { e.optString("light").isNotBlank() -> "💡"; e.optString("model").isNotBlank() -> "🧍"; e.optString("shape") == "sphere" -> "⚪"; e.optString("shape") == "plane" -> "▭"; else -> "◼" }
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(8.dp)).background(if (id == selected) EAccent else ECard)
                                .clickable { select(id); tab = 1 }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("$icon  " + e.optString("name", "obiekt"), color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                if (e.optString("script").isNotBlank()) Text(e.optString("script"), color = Color(0xFFB3D4FF), fontSize = 11.sp)
                            }
                        }
                    }
                    1 -> { // ---- właściwości
                        val e = entById(selected)
                        if (e == null) Text("Stuknij obiekt na scenie albo wybierz go w zakładce Obiekty.", color = EMuted, fontSize = 13.sp)
                        else {
                            var name by remember { mutableStateOf(e.optString("name")) }
                            Field(name, modifier = Modifier.fillMaxWidth()) { name = it; e.put("name", it); changed(false, false) }
                            fun vec(key: String, def: Double): MutableList<Double> {
                                val a = e.optJSONArray(key); return MutableList(3) { a?.optDouble(it, def) ?: def }
                            }
                            for ((title, key, step) in listOf(Triple("Pozycja", "pos", 0.5), Triple("Obrót (°)", "rot", 15.0), Triple("Skala", "scale", 0.25))) {
                                Label(title)
                                val v = vec(key, if (key == "scale") 1.0 else 0.0)
                                ChipRow {
                                    listOf("X" to Color(0xFFC62828), "Y" to Color(0xFF2E7D32), "Z" to Color(0xFF1565C0)).forEachIndexed { i, (l, c) ->
                                        Stepper(l, c, v[i], step, if (key == "scale") 0.05 else -1e9) { nv -> v[i] = nv; e.put(key, JSONArray(v)); changed() }
                                    }
                                }
                            }
                            if (e.optString("model").isBlank() && e.optString("light").isBlank()) {
                                Label("Kształt")
                                ChipRow { SHAPES.forEach { (s, n) -> EChip(n, e.optString("shape") == s) { e.put("shape", s); changed() } } }
                            }
                            if (e.optString("model").isNotBlank()) {
                                Label("Animacja na start")
                                val m = e.optString("model")
                                LaunchedEffect(m) { if (!clipsCache.containsKey(m)) view?.modelInfo(m) { info -> val c = info.optJSONArray("clips"); clipsCache[m] = List(c?.length() ?: 0) { c!!.optString(it) } } }
                                ChipRow {
                                    EChip("brak", e.optString("animation").isBlank()) { e.remove("animation"); changed() }
                                    clipsCache[m].orEmpty().forEach { c -> EChip(c, e.optString("animation") == c) { e.put("animation", c); changed() } }
                                }
                            }
                            if (e.optString("light").isBlank()) {
                                Label("Kolor")
                                ChipRow {
                                    COLORS.forEach { c ->
                                        val col = Color(android.graphics.Color.parseColor(c))
                                        Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(col)
                                            .border(if (e.optString("color") == c) 3.dp else 0.dp, Color.White, RoundedCornerShape(8.dp))
                                            .clickable { e.put("color", c); changed() })
                                    }
                                }
                                Label("Tekstura")
                                ChipRow { TEXTURES.forEach { (t, n) -> EChip(n, e.optString("texture") == t) { if (t.isEmpty()) e.remove("texture") else { e.put("texture", t); e.put("color", "#ffffff") }; changed() } } }
                                Label("Fizyka")
                                ChipRow {
                                    listOf("none" to "brak", "static" to "ściana/podłoga", "dynamic" to "spada i się zderza", "kinematic" to "ruchoma platforma").forEach { (b, n) ->
                                        EChip(n, e.optString("body", "none") == b) { e.put("body", b); changed() }
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Strefa (wyzwalacz)", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    Switch(e.optBoolean("trigger"), { e.put("trigger", it); changed() })
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Widoczny", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    Switch(e.optBoolean("visible", true), { e.put("visible", it); changed() })
                                }
                                Label("Świecenie")
                                Slider(e.optDouble("emissive", 0.0).toFloat(), { e.put("emissive", (it * 100).roundToInt() / 100.0); changed() }, valueRange = 0f..3f)
                            } else {
                                Label("Natężenie światła")
                                Slider(e.optDouble("intensity", 2.0).toFloat(), { e.put("intensity", (it * 10).roundToInt() / 10.0); changed() }, valueRange = 0f..10f)
                                Label("Zasięg")
                                Slider(e.optDouble("range", 10.0).toFloat(), { e.put("range", it.roundToInt().toDouble()); changed() }, valueRange = 1f..50f)
                                Label("Kolor światła")
                                ChipRow { listOf("#fff1d6", "#ffb648", "#9fd0ff", "#ff6b6b", "#7dff9a").forEach { c ->
                                    Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(Color(android.graphics.Color.parseColor(c))).clickable { e.put("light_color", c); changed() }) } }
                            }
                            Label("Zachowanie (skrypt albo bloki)")
                            val classes = mutableListOf<String>()
                            proj.optJSONObject("graphs")?.keys()?.forEach { classes.add(graphClass(it)) }
                            proj.optJSONObject("scripts")?.let { s -> s.keys().forEach { f -> Regex("(?m)^class (\\w+)").findAll(s.optString(f)).forEach { classes.add(it.groupValues[1]) } } }
                            ChipRow {
                                EChip("brak", e.optString("script").isBlank()) { e.remove("script"); changed() }
                                classes.forEach { c -> EChip(c, e.optString("script") == c) { e.put("script", c); changed() } }
                            }
                            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                EChip("Duplikuj") {
                                    val c = JSONObject(e.toString()); val nid = nextId()
                                    c.put("id", nid); c.put("name", e.optString("name") + " (kopia)")
                                    val p = vec("pos", 0.0); p[0] += 1.0; c.put("pos", JSONArray(p))
                                    ents.put(c); select(nid); changed()
                                }
                                EChip("Usuń", color = Color(0xFF8B1E1E)) {
                                    for (i in ents.length() - 1 downTo 0) if (ents.getJSONObject(i).optInt("id") == selected || ents.getJSONObject(i).optInt("parent") == selected) ents.remove(i)
                                    select(0); changed()
                                }
                            }
                        }
                    }
                    2 -> { // ---- dodawanie
                        fun add(e: JSONObject) {
                            val id = nextId(); e.put("id", id)
                            if (!e.has("pos")) e.put("pos", JSONArray(listOf(0, 1, 0)))
                            if (!e.has("rot")) e.put("rot", JSONArray(listOf(0, 0, 0)))
                            if (!e.has("scale")) e.put("scale", JSONArray(listOf(1, 1, 1)))
                            ents.put(e); select(id); tab = 1; changed(); status = "Dodano: " + e.optString("name")
                        }
                        Label("Kształty")
                        ChipRow { SHAPES.forEach { (s, n) -> EChip(n) { add(JSONObject().put("name", n).put("shape", s).put("color", "#e0e0e0")) } } }
                        Label("Gotowe obiekty")
                        ChipRow {
                            EChip("Ściana") { add(JSONObject().put("name", "Ściana").put("shape", "cube").put("scale", JSONArray(listOf(6, 3, 0.6))).put("pos", JSONArray(listOf(0, 1.5, -5)))
                                .put("texture", "tekstury/cegly.png").put("normal_map", "tekstury/cegly_n.png").put("color", "#ffffff").put("body", "static")) }
                            EChip("Skrzynia") { add(JSONObject().put("name", "Skrzynia").put("shape", "cube").put("texture", "tekstury/drewno.png").put("color", "#ffffff").put("body", "dynamic")) }
                            EChip("Platforma") { add(JSONObject().put("name", "Platforma").put("shape", "cube").put("scale", JSONArray(listOf(4, 0.4, 4))).put("pos", JSONArray(listOf(0, 2, -3))).put("color", "#8d6e63").put("body", "static")) }
                            EChip("Moneta") { add(JSONObject().put("name", "Moneta").put("shape", "torus").put("scale", JSONArray(listOf(0.8, 0.8, 0.8))).put("color", "#fdd835").put("emissive", 0.3).put("trigger", true)) }
                            EChip("Światło") { add(JSONObject().put("name", "Światło").put("shape", "sphere").put("light", "point").put("light_color", "#fff1d6").put("intensity", 2.0).put("range", 10.0).put("visible", false).put("shadow", false).put("pos", JSONArray(listOf(0, 3, 0)))) }
                        }
                        Label("Modele 3D z animacjami")
                        ChipRow {
                            MODELS.forEach { (m, n) -> EChip(n) {
                                view?.modelInfo(m) { info ->
                                    val hgt = info.optDouble("height", 1.0).coerceAtLeast(0.001)
                                    val k = if (hgt > 20 || hgt < 0.05) ((1.8 / hgt) * 10000).roundToInt() / 10000.0 else 1.0
                                    val clips = info.optJSONArray("clips")
                                    val e = JSONObject().put("name", n.substringBefore(" (")).put("model", m).put("color", "#ffffff")
                                        .put("scale", JSONArray(listOf(k, k, k))).put("pos", JSONArray(listOf(0.0, -info.optDouble("min_y", 0.0) * k, 0.0)))
                                    if (clips != null && clips.length() > 0) e.put("animation", clips.optString(0))
                                    add(e)
                                }
                            } }
                        }
                    }
                    3 -> BlocksTab(proj, graphDefs, selected, { bump -> changed(true, bump) }) { s -> status = s }
                    4 -> { // ---- kod
                        val scripts = proj.optJSONObject("scripts") ?: JSONObject().also { proj.put("scripts", it) }
                        Text("Pliki VX (jak Python). Bloki są prostsze – zakładka Bloki.", color = EMuted, fontSize = 12.sp)
                        scripts.keys().asSequence().toList().forEach { f ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(8.dp)).background(ECard).clickable { codeFile = f }.padding(12.dp)) {
                                Text("📄  $f", color = Color.White, fontSize = 14.sp)
                            }
                        }
                        var nf by remember { mutableStateOf("zachowanie.vx") }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                            Field(nf, modifier = Modifier.weight(1f)) { nf = it }
                            Spacer(Modifier.width(8.dp))
                            EChip("+ Nowy plik") {
                                val f = if (nf.endsWith(".vx")) nf else "$nf.vx"
                                val cls = f.removeSuffix(".vx").replaceFirstChar { it.uppercase() }.filter { it.isLetterOrDigit() }.ifEmpty { "Zachowanie" }
                                scripts.put(f, "class $cls(Behaviour):\n    def start(self):\n        pass\n\n    def update(self, dt):\n        e = self.entity\n")
                                changed(false); codeFile = f
                            }
                        }
                    }
                    else -> { // ---- świat
                        val env = scene.getJSONObject("environment")
                        Label("Pora dnia")
                        ChipRow {
                            listOf(
                                "Dzień" to listOf("#4a90d9", "#cfe6f5", "#fff4e0", 1.0, "#8fa6c4"),
                                "Zachód" to listOf("#1b2a4a", "#f2a65a", "#ffb37a", 0.8, "#4a5878"),
                                "Noc" to listOf("#05070f", "#1a2238", "#8fa8ff", 0.25, "#2a3348"),
                                "Pochmurno" to listOf("#7d8794", "#c3c9d1", "#e8ecf0", 0.6, "#9aa3ad"),
                            ).forEach { (n, v) -> EChip(n, env.optString("sky_top") == v[0]) {
                                env.put("sky_top", v[0]).put("sky_bottom", v[1]).put("sun_color", v[2]).put("sun_power", v[3]).put("ambient", v[4])
                                env.put("fog", JSONArray(listOf(v[1], 40, 150))); changed()
                            } }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Cienie", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Switch(env.optBoolean("shadows", true), { env.put("shadows", it); changed() })
                        }
                        Label("Poświata (bloom)")
                        Slider(env.optDouble("bloom", 0.0).toFloat(), { env.put("bloom", (it * 100).roundToInt() / 100.0); changed() }, valueRange = 0f..1.5f)
                        Label("Zacienienie otoczenia")
                        Slider(env.optDouble("ssao", 0.0).toFloat(), { env.put("ssao", (it * 100).roundToInt() / 100.0); changed() }, valueRange = 0f..1f)
                        Label("Grawitacja")
                        Slider(env.optDouble("gravity", 20.0).toFloat(), { env.put("gravity", it.roundToInt().toDouble()); changed() }, valueRange = 0f..60f)
                        Label("Nazwa gry")
                        var n by remember { mutableStateOf(proj.optString("name")) }
                        Field(n, modifier = Modifier.fillMaxWidth()) { n = it; proj.put("name", it); changed(false, false) }
                    }
                }
            }
        }
    }
}

/**
 * Bloki (jak Scratch): zdarzenie, a pod nim kolejne kroki. Zapisuje się jako graf (ten sam co na PC), więc
 * grę zaczętą na telefonie można dalej robić w edytorze na komputerze i odwrotnie.
 */
@Composable
private fun BlocksTab(proj: JSONObject, defs: JSONArray, selected: Int, changedB: (Boolean) -> Unit, status: (String) -> Unit) {
    val changed = { changedB(true) }
    val graphs = proj.optJSONObject("graphs") ?: JSONObject().also { proj.put("graphs", it) }
    var current by remember { mutableStateOf(graphs.keys().asSequence().firstOrNull() ?: "") }
    var picking by remember { mutableStateOf<Pair<String, Int>?>(null) }   // ("event"|"action", id zdarzenia)
    fun def(type: String): JSONObject? { for (i in 0 until defs.length()) if (defs.getJSONObject(i).optString("type") == type) return defs.getJSONObject(i); return null }
    ChipRow {
        graphs.keys().asSequence().toList().forEach { g -> EChip(g, g == current) { current = g } }
        EChip("+ Nowe bloki", color = Color(0xFF1F6FEB)) {
            var n = "bloki${graphs.length() + 1}"; while (graphs.has(n)) n += "_"
            graphs.put(n, JSONObject().put("nodes", JSONArray()).put("links", JSONArray())); current = n; changed()
        }
    }
    if (current.isEmpty() || !graphs.has(current)) { Text("Bloki to skrypt bez pisania: wybierz zdarzenie i dołóż kroki.", color = EMuted, fontSize = 13.sp); return }
    val g = graphs.getJSONObject(current)
    val nodes = g.optJSONArray("nodes") ?: JSONArray().also { g.put("nodes", it) }
    val links = g.optJSONArray("links") ?: JSONArray().also { g.put("links", it) }
    fun node(id: Int): JSONObject? { for (i in 0 until nodes.length()) if (nodes.getJSONObject(i).optInt("id") == id) return nodes.getJSONObject(i); return null }
    fun nextExec(id: Int): Int? { for (i in 0 until links.length()) { val l = links.getJSONObject(i); if (l.optInt("from") == id && l.optInt("out") == 0 && node(l.optInt("to"))?.let { def(it.optString("type"))?.optBoolean("exec_in") } == true) return l.optInt("to") }; return null }
    fun chainOf(ev: Int): MutableList<Int> { val out = mutableListOf<Int>(); var c = nextExec(ev); val seen = HashSet<Int>(); while (c != null && seen.add(c)) { out.add(c); c = nextExec(c) }; return out }
    fun relink(ev: Int, chain: List<Int>) {
        val ids = (listOf(ev) + chain).toSet()
        for (i in links.length() - 1 downTo 0) { val l = links.getJSONObject(i); if (l.optInt("from") in ids && l.optInt("out") == 0 && (def(node(l.optInt("from"))?.optString("type") ?: "")?.optJSONArray("exec_outs")?.length() ?: 0) > 0
            && def(node(l.optInt("to"))?.optString("type") ?: "")?.optBoolean("exec_in") == true) links.remove(i) }
        var prev = ev
        val y = node(ev)?.optInt("y") ?: 0
        chain.forEachIndexed { i, id -> links.put(JSONObject().put("from", prev).put("out", 0).put("to", id).put("in", 0)); node(id)?.put("x", 300 + i * 260)?.put("y", y); prev = id }
    }
    fun nextNodeId(): Int { var m = 0; for (i in 0 until nodes.length()) m = maxOf(m, nodes.getJSONObject(i).optInt("id")); return m + 1 }
    val cls = graphClass(current)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
        Text("Klasa $cls", color = EMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
        EChip("Przypnij do zaznaczonego") {
            val scene = proj.getJSONObject("scenes").getJSONObject(proj.optJSONObject("settings")?.optString("start_scene", "main") ?: "main")
            val ents = scene.getJSONArray("entities")
            var ok = false
            for (i in 0 until ents.length()) if (ents.getJSONObject(i).optInt("id") == selected) { ents.getJSONObject(i).put("script", cls); ok = true }
            status(if (ok) "Bloki „$current” działają na zaznaczonym obiekcie" else "Najpierw zaznacz obiekt na scenie")
            if (ok) changed()
        }
    }
    // ---- zdarzenia z krokami
    for (i in 0 until nodes.length()) {
        val ev = nodes.getJSONObject(i)
        val d = def(ev.optString("type")) ?: continue
        if (d.optString("category") != "event") continue
        val evId = ev.optInt("id")
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomEnd = 8.dp)).background(Color(0xFFB8862B)).padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(d.optString("title"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text("✕", color = Color.White, modifier = Modifier.clickable {
                        val chain = chainOf(evId); val rm = (chain + evId).toSet()
                        for (k in nodes.length() - 1 downTo 0) if (nodes.getJSONObject(k).optInt("id") in rm) nodes.remove(k)
                        for (k in links.length() - 1 downTo 0) { val l = links.getJSONObject(k); if (l.optInt("from") in rm || l.optInt("to") in rm) links.remove(k) }
                        changed()
                    }.padding(4.dp))
                }
                val ps = d.optJSONArray("params") ?: JSONArray()
                for (k in 0 until ps.length()) ParamEditor(ev, ps.getJSONObject(k), changedB)
            }
            val chain = chainOf(evId)
            chain.forEachIndexed { idx, id ->
                val n = node(id) ?: return@forEachIndexed
                val nd = def(n.optString("type")) ?: return@forEachIndexed
                Column(Modifier.padding(start = 14.dp, top = 3.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF3D6FD1)).padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(nd.optString("title"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (idx > 0) Text("↑", color = Color.White, modifier = Modifier.clickable { val c = chain.toMutableList(); c[idx] = c[idx - 1].also { c[idx - 1] = c[idx] }; relink(evId, c); changed() }.padding(horizontal = 6.dp))
                        if (idx < chain.size - 1) Text("↓", color = Color.White, modifier = Modifier.clickable { val c = chain.toMutableList(); c[idx] = c[idx + 1].also { c[idx + 1] = c[idx] }; relink(evId, c); changed() }.padding(horizontal = 6.dp))
                        Text("✕", color = Color.White, modifier = Modifier.clickable {
                            val c = chain.toMutableList(); c.removeAt(idx)
                            for (k in nodes.length() - 1 downTo 0) if (nodes.getJSONObject(k).optInt("id") == id) nodes.remove(k)
                            for (k in links.length() - 1 downTo 0) { val l = links.getJSONObject(k); if (l.optInt("from") == id || l.optInt("to") == id) links.remove(k) }
                            relink(evId, c); changed()
                        }.padding(horizontal = 6.dp))
                    }
                    val ps = nd.optJSONArray("params") ?: JSONArray()
                    for (k in 0 until ps.length()) ParamEditor(n, ps.getJSONObject(k), changedB)
                }
            }
            Text("+ dodaj krok", color = Color(0xFF8AB4FF), fontSize = 13.sp, modifier = Modifier.padding(start = 14.dp, top = 4.dp).clickable { picking = "action" to evId }.padding(6.dp))
            if (picking == ("action" to evId)) ChipRow {
                for (k in 0 until defs.length()) {
                    val dd = defs.getJSONObject(k)
                    if (dd.optString("category") != "action" || dd.optString("type") in setOf("if", "repeat", "wait")) continue
                    EChip(dd.optString("title"), color = Color(0xFF3D6FD1)) {
                        val nid = nextNodeId()
                        nodes.put(JSONObject().put("id", nid).put("type", dd.optString("type")).put("x", 0).put("y", 0).put("params", JSONObject()))
                        relink(evId, chain + nid); picking = null; changed()
                    }
                }
            }
        }
    }
    Text("+ dodaj zdarzenie", color = Color(0xFFFFC266), fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp).clickable { picking = "event" to 0 }.padding(6.dp))
    if (picking == ("event" to 0)) ChipRow {
        for (k in 0 until defs.length()) {
            val dd = defs.getJSONObject(k)
            if (dd.optString("category") != "event") continue
            EChip(dd.optString("title"), color = Color(0xFFB8862B)) {
                val nid = nextNodeId()
                var evCount = 0
                for (i in 0 until nodes.length()) if (def(nodes.getJSONObject(i).optString("type"))?.optString("category") == "event") evCount++
                nodes.put(JSONObject().put("id", nid).put("type", dd.optString("type")).put("x", 40).put("y", 40 + evCount * 200).put("params", JSONObject()))
                picking = "action" to nid; changed()
            }
        }
    }
}

@Composable
private fun ParamEditor(n: JSONObject, p: JSONObject, changedB: (Boolean) -> Unit) {
val changed = { changedB(true) }
    val key = p.optString("key"); val kind = p.optString("kind"); val params = n.optJSONObject("params") ?: JSONObject().also { n.put("params", it) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        if (p.optString("label").isNotBlank()) Text(p.optString("label") + " ", color = Color(0xCCFFFFFF), fontSize = 12.sp)
        when {
            kind == "number" -> { var v by remember(n.optInt("id"), key) { mutableStateOf(params.opt(key)?.toString() ?: p.optString("def")) }
                Field(v, number = true, modifier = Modifier.width(90.dp)) { v = it; it.replace(',', '.').toDoubleOrNull()?.let { d -> params.put(key, d); changedB(false) } } }
            kind == "bool" -> Switch(params.optBoolean(key, p.optString("def") == "true"), { params.put(key, it); changed() })
            kind.startsWith("choice:") || kind == "key" -> ChipRow {
                val opts = if (kind == "key") listOf("left", "right", "up", "down", "space", "a", "d", "w", "s") else kind.removePrefix("choice:").split('|')
                opts.forEach { o -> EChip(o, params.optString(key, p.optString("def")) == o, Color(0x33000000)) { params.put(key, o); changed() } }
            }
            else -> { var v by remember(n.optInt("id"), key) { mutableStateOf(params.optString(key, p.optString("def"))) }
                Field(v, modifier = Modifier.width(160.dp)) { v = it; params.put(key, it); changedB(false) } }
        }
    }
}
