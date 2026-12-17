package pl.virtualexchange.vxengine

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

private val Bg = Color(0xFF0D1117)
private val Panel = Color(0xFF161B22)
private val Muted = Color(0xFF8B949E)
private val Accent = Color(0xFF58A6FF)

/** Gra silnika VX na pełnym ekranie (C++ przez JNI). */
@Composable
fun VxPlayer(script: String, title: String = "Gra VX", onClose: () -> Unit) {
    var error by remember { mutableStateOf("") }
    var log by remember { mutableStateOf("") }
    var showLog by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<VxEngineView?>(null) }
    DisposableEffect(Unit) { onDispose { view?.release() } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!VxNative.available) {
            Text("Silnik VX nie jest dostępny na tym urządzeniu (brak biblioteki dla tego procesora).", color = Color.White,
                modifier = Modifier.align(Alignment.Center).padding(24.dp))
        } else {
            AndroidView(factory = { ctx -> VxEngineView(ctx, script) { e, l -> error = e; log = l }.also { view = it; it.requestFocus() } },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.release() })
        }
        Row(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (log.isNotBlank() || error.isNotBlank()) Chip(if (showLog) "Ukryj konsolę" else "Konsola") { showLog = !showLog }
            Chip("✕") { onClose() }
        }
        if (showLog) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = 220.dp).background(Color(0xE0000000))
                .verticalScroll(rememberScrollState()).padding(10.dp)) {
                if (error.isNotBlank()) Text(error, color = Color(0xFFFF7B72), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Text(log.ifBlank { "(brak wydruków – użyj print())" }, color = Color(0xFFC9D1D9), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun Chip(label: String, color: Color = Color(0x99000000), onClick: () -> Unit) {
    Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(color).clickable { onClick() }.padding(horizontal = 12.dp, vertical = 8.dp))
}

// ------------------------------------------------------------------ kolorowanie składni

private val KEYWORDS = setOf("void", "int", "float", "var", "new", "this", "true", "false", "null", "public", "private", "using", "foreach",
    "set", "loop", "block", "def", "class", "if", "elif", "else", "while", "for", "in", "return", "break", "continue", "pass", "and", "or",
    "not", "is", "None", "True", "False", "global", "nonlocal", "import", "from", "as", "lambda", "del", "try", "except", "finally", "raise", "self")
private val ENGINE = setOf("spawn", "camera", "camera_follow", "sun", "ambient", "sky", "fog", "background", "shadows", "exposure", "emit",
    "raycast", "find", "with_tag", "entities", "rect", "circle", "line", "tri", "poly", "text", "screen", "width", "height", "pad", "taps",
    "touches", "use_pad", "key", "sfx", "tone", "music", "stop_music", "time", "after", "every", "tween", "cancel", "print", "len", "range",
    "Behaviour", "Vec3", "start", "update", "draw", "gravity", "clamp", "lerp")

fun highlightVx(src: String): AnnotatedString = buildAnnotatedString {
    append(src)
    var i = 0
    val n = src.length
    fun style(a: Int, b: Int, c: Color, bold: Boolean = false) =
        addStyle(SpanStyle(color = c, fontWeight = if (bold) FontWeight.SemiBold else null), a, b)
    while (i < n) {
        val c = src[i]
        when {
            c == '#' -> { val e = src.indexOf('\n', i).let { if (it < 0) n else it }; style(i, e, Color(0xFF6E7681)); i = e }
            c == '"' || c == '\'' -> {
                var j = i + 1
                while (j < n && src[j] != c && src[j] != '\n') { if (src[j] == '\\') j++; j++ }
                val e = minOf(n, j + 1); style(i, e, Color(0xFFA5D6FF)); i = e
            }
            c.isDigit() -> { var j = i; while (j < n && (src[j].isLetterOrDigit() || src[j] == '.')) j++; style(i, j, Color(0xFF79C0FF)); i = j }
            c.isLetter() || c == '_' -> {
                var j = i; while (j < n && (src[j].isLetterOrDigit() || src[j] == '_')) j++
                val w = src.substring(i, j)
                when {
                    w in KEYWORDS -> style(i, j, Color(0xFFFF7B72), true)
                    w in ENGINE -> style(i, j, Color(0xFFD2A8FF))
                    j < n && src[j] == '(' -> style(i, j, Color(0xFFFFA657))
                }
                i = j
            }
            else -> i++
        }
    }
}

private val VxHighlight = VisualTransformation { text -> TransformedText(highlightVx(text.text), OffsetMapping.Identity) }

// ------------------------------------------------------------------ edytor

private fun examples(ctx: Context): List<Pair<String, String>> = try {
    ctx.assets.list("vx")?.filter { it.endsWith(".vx") }?.sorted()?.map { name ->
        name.removeSuffix(".vx") to ctx.assets.open("vx/$name").bufferedReader().readText()
    } ?: emptyList()
} catch (_: Exception) { emptyList() }

const val VX_HELP = """TRZY SKŁADNIE (ten sam silnik i te same funkcje):
• VX (jak Python) – domyślna
• C#/C++/JS – pierwsza linia "// lang: cs" albo klamry i średniki; class Gracz : MonoBehaviour { void Update(float dt) {...} }
• Verse (Unreal) – pierwsza linia "#lang verse"; Wynik : int = 0, OnBegin() : void =, set X += 1, for (I := 0..9):

JĘZYK VX – jak Python: def, class, if/elif/else, for, while, listy, słowniki, f"{x}", wyrażenia listowe, lambda, try/except.
Moduły: math, random, time, engine.

CYKL GRY
def start():        # raz na początku
def update(dt):     # co klatkę (dt = sekundy)
def draw():         # rysowanie 2D na ekranie (HUD, gry 2D)

SCENA 3D
e = spawn("cube", x, y, z, size=1 albo (sx,sy,sz), color="#ff8800", body="dynamic|static|kinematic", name="", tag="")
  kształty: cube sphere plane cylinder cone pyramid disc torus capsule
  pola: e.x e.y e.z  e.rx e.ry e.rz  e.sx e.sy e.sz  e.vx e.vy e.vz  e.color e.visible e.on_ground
        e.roughness e.metal e.emissive e.pattern ("checker" "grid" "noise" "stripes" "bricks" "wood" "tiles")
        e.pattern_color e.pattern_scale e.gravity e.bounce e.friction e.parent e.shadow
  metody: e.destroy() e.look_at(x,y,z) e.forward() e.right() e.distance(inny) e.touching(inny) e.push(vx,vy,vz) e.add(Zachowanie())
class Gracz(Behaviour): start(self), update(self, dt), on_collision(self, inny); self.entity = obiekt
camera(x,y,z, tx,ty,tz, fov=60)   camera_follow(e, distance=8, height=4, smooth=6, rotate=True)
sun(dx,dy,dz, color, power)  ambient(kolor)  sky(góra, dół)  fog(kolor, near, far)  shadows(True, size=25)  exposure(1.0)
emit(x,y,z, count=20, color=, color2=, speed=4, life=0.8, size=0.25, gravity=0.3, spread=1)
raycast(x,y,z, dx,dy,dz, max=100) → {"entity", "distance", "x","y","z"} albo None
find(nazwa)  with_tag(tag)  entities()  gravity(20)

2D (współrzędne ekranu, szerokość 360 – zmień screen(szer))
rect(x,y,w,h,kolor)  circle(x,y,r,kolor)  line(x1,y1,x2,y2,kolor,width)  tri(...)  poly([(x,y),...], kolor)
text(napis, x, y, size=20, color, align="left|center|right")  width()  height()  background(kolor)

WEJŚCIE
use_pad(True)  pad() → {"left","right","up","down","a","b","x","y"}  taps()  touches()  key("space")

DŹWIĘK I CZAS
sfx("jump|coin|hit|boom|power|win|lose|pew")  tone(440, 0.2)  music(ziarno, jakość)  stop_music()
time()  after(sek, funkcja)  every(sek, funkcja)  tween(obiekt, "pole", cel, czas, "smooth|in|out|bounce|elastic")
Kolory: "#rrggbb", "red", (r, g, b) albo (r, g, b, a)."""

private const val TEMPLATE_VX = """# Nowa gra VX
def start():
    use_pad(True)
    sky("#4a90d9", "#cfe6f5")
    spawn("plane", 0, 0, 0, size=(20, 1, 20), color="grass", pattern="noise")
    global player
    player = spawn("sphere", 0, 2, 0, color="#ff7043", body="dynamic")
    camera_follow(player, distance=8, height=4, rotate=False)

def update(dt):
    p = pad()
    player.vx = p["x"] * 6
    player.vz = p["y"] * 6
    if p["a"] and player.on_ground:
        player.vy = 8

def draw():
    text("Moja gra", 16, 14, 24, "white")
"""

private const val TEMPLATE_CS = """// lang: cs
Entity player;

class Ruch : MonoBehaviour {
    float speed = 6f;
    void Update(float dt) {
        var p = pad();
        entity.vx = p["x"] * speed;
        entity.vz = p["y"] * speed;
        if (p["a"] && entity.on_ground) entity.vy = 8;
    }
}

void Start() {
    use_pad(true);
    sky("#4a90d9", "#cfe6f5");
    spawn("plane", 0, 0, 0, color: "grass", pattern: "noise");
    player = spawn("cube", 0, 2, 0, color: "#42a5f5", body: "dynamic");
    player.add(new Ruch());
    camera_follow(player, distance: 8, height: 4, rotate: false);
}

void Draw() {
    text("Moja gra (C#)", 16, 14, 24, "white");
}
"""

private const val TEMPLATE_VERSE = """#lang verse
Score : int = 0

OnBegin() : void =
    use_pad(true)
    sky("#4a90d9", "#cfe6f5")
    spawn("plane", 0, 0, 0, color = "grass", pattern = "noise")
    camera(0, 6, 12, 0, 0, 0)

Update(Dt : float) : void =
    if (pad()["a"]):
        set Score += 1
        spawn("sphere", random() * 6 - 3, 8, 0, color = "#ffca28", body = "dynamic", bounce = 0.6)

Draw() : void =
    text("Kulki: {Score}", 16, 14, 24, "white")
"""

@Composable
fun VxEditor(initial: String? = null, onSave: ((String) -> Unit)? = null) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("vx_editor", Context.MODE_PRIVATE) }
    val samples = remember { examples(ctx) }
    var code by remember { mutableStateOf(initial ?: prefs.getString("code", null) ?: samples.firstOrNull()?.second ?: "def draw():\n    text(\"Witaj!\", 20, 40, 28, \"white\")\n") }
    var status by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf(false) }

    if (running) { VxPlayer(code) { running = false }; return }

    fun persist(c: String) { if (initial == null) prefs.edit().putString("code", c).apply() }

    Column(Modifier.fillMaxSize().background(Bg)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("▶ Uruchom", Color(0xFF238636)) {
                val err = if (VxNative.available) VxNative.check(code) else ""
                if (err.isNotEmpty()) status = "Błąd: $err" else { status = ""; running = true }
            }
            Chip("Sprawdź", Panel) {
                status = if (!VxNative.available) "Silnik niedostępny na tym urządzeniu" else VxNative.check(code).ifEmpty { "Składnia poprawna ✓" }
            }
            if (onSave != null) Chip("Zapisz w projekcie", Color(0xFF1F6FEB)) { onSave(code); status = "Zapisano kod w projekcie" }
            Chip("Przykłady", Panel) { pick = !pick; help = false }
            Chip("Nowy VX", Panel) { code = TEMPLATE_VX; persist(code) }
            Chip("Nowy C#", Panel) { code = TEMPLATE_CS; persist(code) }
            Chip("Nowy Verse", Panel) { code = TEMPLATE_VERSE; persist(code) }
            Chip(if (help) "Zamknij pomoc" else "Pomoc API", Panel) { help = !help; pick = false }
        }
        if (status.isNotBlank()) Text(status, color = if (status.startsWith("Błąd")) Color(0xFFFF7B72) else Color(0xFF7EE787), fontSize = 12.sp,
            fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 12.dp))
        if (pick) Column(Modifier.padding(horizontal = 8.dp)) {
            samples.forEach { (name, src) ->
                Text(name, color = Accent, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { code = src; persist(src); pick = false }.padding(8.dp))
            }
        }
        if (help) {
            Text(VX_HELP, color = Color(0xFFC9D1D9), fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp))
            return@Column
        }
        val lines = code.count { it == '\n' } + 1
        Row(Modifier.weight(1f).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
            Text((1..lines).joinToString("\n"), color = Color(0xFF484F58), fontSize = 13.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.background(Panel).padding(horizontal = 6.dp, vertical = 8.dp))
            BasicTextField(code, { code = it.replace("\t", "    "); persist(code) },
                textStyle = TextStyle(color = Color(0xFFC9D1D9), fontSize = 13.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(Accent), visualTransformation = VxHighlight,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrect = false, keyboardType = KeyboardType.Text),
                modifier = Modifier.widthIn(min = 600.dp).padding(8.dp))
        }
    }
}
