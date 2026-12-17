package pl.virtualexchange.games

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

// ====================================================================== Logiczna (dopasuj 3)

class Match3(spec: GameSpec) : Game(spec) {
    override val genreName = "Logiczna"
    override val hint get() = if (spec.polish > 0.5f) "Dotknij kamienia, potem sąsiedniego – zamień je, by ułożyć 3 w linii. Zdobądź cel punktów, zanim skończą się ruchy."
        else "Ułóż 3 takie same."

    val cols = 7
    val rows = 9
    val cell = 13f
    val ox = (W - cols * cell) / 2
    val oy = 24f
    /** Kolor 0..n-1; ≥10 = kamień specjalny (linia), ≥20 = bomba koloru. */
    val grid = Array(cols) { IntArray(rows) }
    val fall = Array(cols) { FloatArray(rows) }
    var colors = 5
    var sel: Pair<Int, Int>? = null
    var moves = 20
    var target = 800
    var levelScore = 0
    private var settle = 0f

    init { startLevel() }

    fun base(v: Int) = v % 10
    override val hud get() = "Poziom $level/${spec.levels} · $levelScore/$target · ruchy $moves · ♥ $lives"

    override fun startLevel() {
        colors = if (level > 3) 6 else 5
        target = ((500 + level * 350) * (0.7f + 0.3f * spec.contentScale)).toInt()
        moves = 18 + (6 * spec.design).toInt()
        levelScore = 0
        sel = null
        do { fill() } while (!hasMove())
    }

    private fun fill() {
        for (c in 0 until cols) for (r in 0 until rows) {
            var v: Int
            do { v = rng.i(colors) } while ((c >= 2 && base(grid[c - 1][r]) == v && base(grid[c - 2][r]) == v) ||
                (r >= 2 && base(grid[c][r - 1]) == v && base(grid[c][r - 2]) == v))
            grid[c][r] = v
            fall[c][r] = -(rows + 2) * cell * (0.3f + 0.7f * spec.polish)
        }
    }

    private fun matches(): Set<Pair<Int, Int>> {
        val out = HashSet<Pair<Int, Int>>()
        for (r in 0 until rows) { var c = 0; while (c < cols) { var e = c; while (e + 1 < cols && base(grid[e + 1][r]) == base(grid[c][r])) e++; if (e - c >= 2) for (k in c..e) out += k to r; c = e + 1 } }
        for (c in 0 until cols) { var r = 0; while (r < rows) { var e = r; while (e + 1 < rows && base(grid[c][e + 1]) == base(grid[c][r])) e++; if (e - r >= 2) for (k in r..e) out += c to k; r = e + 1 } }
        return out
    }

    private fun runLen(c: Int, r: Int): Int {
        val v = base(grid[c][r])
        var h = 1; var k = c - 1; while (k >= 0 && base(grid[k][r]) == v) { h++; k-- }; k = c + 1; while (k < cols && base(grid[k][r]) == v) { h++; k++ }
        var vv = 1; k = r - 1; while (k >= 0 && base(grid[c][k]) == v) { vv++; k-- }; k = r + 1; while (k < rows && base(grid[c][k]) == v) { vv++; k++ }
        return max(h, vv)
    }

    fun hasMove(): Boolean {
        for (c in 0 until cols) for (r in 0 until rows) for ((dc, dr) in listOf(1 to 0, 0 to 1)) {
            val c2 = c + dc; val r2 = r + dr
            if (c2 >= cols || r2 >= rows) continue
            swap(c, r, c2, r2); val ok = matches().isNotEmpty(); swap(c, r, c2, r2)
            if (ok) return true
        }
        return false
    }

    private fun swap(a: Int, b: Int, c: Int, d: Int) { val t = grid[a][b]; grid[a][b] = grid[c][d]; grid[c][d] = t }

    private fun resolve(swapAt: Pair<Int, Int>?) {
        var chain = 0
        while (true) {
            val m = matches()
            if (m.isEmpty()) break
            chain++
            val clear = HashSet(m)
            // Specjalne kamienie (lepszy projekt gry): 4 w linii → kamień czyszczący rząd, 5 → bomba koloru.
            var keep: Pair<Int, Int>? = null
            if (chain == 1 && swapAt != null && swapAt in m && spec.design > 0.45f) {
                val len = runLen(swapAt.first, swapAt.second)
                if (len >= 5 && spec.design > 0.7f) { keep = swapAt; grid[swapAt.first][swapAt.second] = 20 + base(grid[swapAt.first][swapAt.second]) }
                else if (len == 4) { keep = swapAt; grid[swapAt.first][swapAt.second] = 10 + base(grid[swapAt.first][swapAt.second]) }
            }
            for ((c, r) in m) {
                val v = grid[c][r]
                if (v in 10..19 && (c to r) != keep) for (k in 0 until cols) clear += k to r
                if (v >= 20 && (c to r) != keep) for (k in 0 until cols) for (j in 0 until rows) if (base(grid[k][j]) == base(v)) clear += k to j
            }
            keep?.let { clear -= it }
            val pts = clear.size * 10 * chain
            score += pts; levelScore += pts
            sfx += if (chain > 1) "combo" else "match"
            for ((c, r) in clear) { burst(ox + c * cell + cell / 2, oy + r * cell + cell / 2, gemColor(grid[c][r]), 3); grid[c][r] = -1 }
            if (chain > 1) shake = 0.1f * chain * spec.polish
            // Grawitacja i nowe kamienie
            for (c in 0 until cols) {
                var write = rows - 1
                for (r in rows - 1 downTo 0) if (grid[c][r] >= 0) {
                    if (write != r) { grid[c][write] = grid[c][r]; fall[c][write] = (r - write) * cell }
                    write--
                }
                for (r in write downTo 0) { grid[c][r] = rng.i(colors); fall[c][r] = -(write - r + 1) * cell - 6f }
            }
        }
        settle = 0.25f
    }

    fun gemColor(v: Int): Int = Palette.hsv(pal.hue + base(v.coerceAtLeast(0)) * (360f / 6f), 0.7f, 0.95f)

    override fun step(dt: Float, input: Input) {
        for (c in 0 until cols) for (r in 0 until rows) {
            val f = fall[c][r]
            if (f != 0f) fall[c][r] = if (abs(f) < 0.5f) 0f else f - sign(f) * min(abs(f), (60f + 120f * spec.polish) * dt)
        }
        settle = max(0f, settle - dt)
        for ((tx, ty) in input.taps) {
            val c = ((tx - ox) / cell).toInt(); val r = ((ty - oy) / cell).toInt()
            if (tx < ox || ty < oy || c !in 0 until cols || r !in 0 until rows) { sel = null; continue }
            val s = sel
            if (s == null) { sel = c to r; continue }
            if (abs(s.first - c) + abs(s.second - r) != 1) { sel = c to r; continue }
            swap(s.first, s.second, c, r)
            if (matches().isEmpty()) { swap(s.first, s.second, c, r); sfx += "nope"; shake = 0.05f }
            else { moves -= 1; resolve(c to r); if (!hasMove()) { do { fill() } while (!hasMove()); sfx += "shuffle" } }
            sel = null
        }
        if (levelScore >= target) levelDone()
        else if (moves <= 0 && settle <= 0f) { hurt(); if (state == GameState.PLAYING) startLevel() }
    }
}

// ====================================================================== Tower defense

class TowerDefense(spec: GameSpec) : Game(spec) {
    override val genreName = "Tower defense"
    override val hint get() = if (spec.polish > 0.5f) "Dotknij pola obok drogi, by postawić wieżę (typ wybierasz na dole). Dotknij wieży, by ją ulepszyć."
        else "Stawiaj wieże obok drogi."

    val cols = 10
    val rows = 13
    val cell = 10f
    val oy = 10f
    class Tower(val c: Int, val r: Int, val type: Int, var lvl: Int = 1, var cool: Float = 0f)
    class Mob(var d: Float, var hp: Float, val max: Float, val speed: Float, val kind: Int, var slow: Float = 0f, var x: Float = 0f, var y: Float = 0f)
    class Bolt(var x: Float, var y: Float, val tx: Float, val ty: Float, var life: Float, val type: Int)

    val path = ArrayList<Pair<Int, Int>>()
    val towers = ArrayList<Tower>()
    val mobs = ArrayList<Mob>()
    val bolts = ArrayList<Bolt>()
    var money = 120
    var wave = 0
    var waves = 5
    var spawnLeft = 0
    var spawnTimer = 0f
    var waveTimer = 2f
    var selected = 0
    val types: List<Triple<String, Int, Int>> get() = listOf(Triple("Wieża", 50, 0)) +
        (if (spec.design > 0.45f) listOf(Triple("Lód", 70, 1)) else emptyList()) +
        (if (spec.design > 0.65f) listOf(Triple("Działo", 90, 2)) else emptyList())

    init { lives = 10; startLevel() }

    override val hud get() = "Poziom $level/${spec.levels} · fala ${min(wave, waves)}/$waves · ♥ $lives · $money $"

    override fun startLevel() {
        val r = Rng(spec.seed * 23 + level * 41)
        path.clear(); towers.clear(); mobs.clear(); bolts.clear()
        var c = 1 + r.i(cols - 2)
        var row = 0
        path += c to row
        while (row < rows - 1) {
            // Odcinek w bok, potem w dół – droga zawsze dochodzi do dołu planszy.
            val run = r.i(5) - 2
            val target = (c + run).coerceIn(0, cols - 1)
            while (c != target) { c += sign((target - c).toFloat()).toInt(); path += c to row }
            row += 1; path += c to row
            if (row < rows - 1 && r.chance(0.5f)) { row += 1; path += c to row }
        }
        money = 120 + 30 * level
        wave = 0
        waves = ((3 + level) * spec.contentScale).toInt().coerceAtLeast(3)
        waveTimer = 3f
        spawnLeft = 0
    }

    fun onPath(c: Int, r: Int) = path.any { it.first == c && it.second == r }
    fun pos(d: Float): Pair<Float, Float> {
        val i = d.toInt().coerceIn(0, path.size - 1)
        val j = min(i + 1, path.size - 1)
        val t = d - i
        val (c1, r1) = path[i]; val (c2, r2) = path[j]
        return (c1 + (c2 - c1) * t) * cell + cell / 2 to oy + (r1 + (r2 - r1) * t) * cell + cell / 2
    }

    override fun step(dt: Float, input: Input) {
        for ((tx, ty) in input.taps) {
            if (ty > oy + rows * cell + 4f) {
                val n = types.size
                val idx = (tx / (W / n)).toInt().coerceIn(0, n - 1)
                selected = idx
                continue
            }
            val c = (tx / cell).toInt(); val r = ((ty - oy) / cell).toInt()
            if (c !in 0 until cols || r !in 0 until rows || onPath(c, r)) continue
            val t = towers.firstOrNull { it.c == c && it.r == r }
            if (t != null) {
                val cost = 60 * t.lvl
                if (t.lvl < 3 && money >= cost) { money -= cost; t.lvl++; sfx += "power"; burst(c * cell + 5f, oy + r * cell + 5f, pal.accent, 8) }
            } else {
                val ty2 = types[selected.coerceIn(0, types.size - 1)]
                if (money >= ty2.second) { money -= ty2.second; towers += Tower(c, r, ty2.third); sfx += "build" }
                else sfx += "nope"
            }
        }
        if (spawnLeft == 0 && mobs.isEmpty()) {
            if (wave >= waves) { levelDone(); return }
            waveTimer -= dt
            if (waveTimer <= 0f) { wave++; spawnLeft = 5 + wave * 2 + level; spawnTimer = 0f; waveTimer = 3f }
        }
        if (spawnLeft > 0) {
            spawnTimer -= dt
            if (spawnTimer <= 0f) {
                spawnLeft--; spawnTimer = 0.8f
                val kind = when { spec.design > 0.5f && rng.chance(0.2f) -> 1; spec.design > 0.6f && wave > 2 && rng.chance(0.15f) -> 2; else -> 0 }
                val hp = (6f + wave * 2.5f + level * 3f) * (if (kind == 2) 3f else if (kind == 1) 0.6f else 1f)
                mobs += Mob(0f, hp, hp, (if (kind == 1) 2.6f else if (kind == 2) 0.9f else 1.5f) * (1f + level * 0.05f), kind)
            }
        }
        for (m in mobs) {
            m.slow = max(0f, m.slow - dt)
            m.d += m.speed * (if (m.slow > 0f) 0.5f else 1f) * dt
            val (x, y) = pos(m.d); m.x = x; m.y = y
        }
        val escaped = mobs.filter { it.d >= path.size - 1 }
        escaped.forEach { hurt() }
        mobs.removeAll(escaped.toSet())
        for (t in towers) {
            t.cool -= dt
            if (t.cool > 0f) continue
            val tx = t.c * cell + cell / 2; val ty = oy + t.r * cell + cell / 2
            val range = 22f + 4f * t.lvl
            val target = mobs.filter { dist(it.x, it.y, tx, ty) < range }.maxByOrNull { it.d } ?: continue
            t.cool = when (t.type) { 1 -> 1.0f; 2 -> 1.6f; else -> 0.55f } / (1f + 0.25f * (t.lvl - 1))
            bolts += Bolt(tx, ty, target.x, target.y, 0.15f, t.type)
            val dmg = (when (t.type) { 1 -> 1.2f; 2 -> 4f; else -> 2.2f }) * t.lvl
            if (t.type == 2) mobs.filter { dist(it.x, it.y, target.x, target.y) < 9f }.forEach { it.hp -= dmg }
            else target.hp -= dmg
            if (t.type == 1) target.slow = 1.5f
            if (spec.sound > 0.55f) sfx += "pew"
        }
        for (b in bolts) b.life -= dt
        bolts.removeAll { it.life <= 0f }
        val dead = mobs.filter { it.hp <= 0f }
        dead.forEach { money += if (it.kind == 2) 15 else 6; score += 10; burst(it.x, it.y, pal.enemy, 6) }
        if (dead.isNotEmpty()) sfx += "boom"
        mobs.removeAll(dead.toSet())
    }
}

// ====================================================================== Roguelike

class Dungeon(spec: GameSpec) : Game(spec) {
    override val genreName = "Roguelike"
    override val hint get() = if (spec.polish > 0.5f) "Dotknij obok bohatera, by iść w tę stronę (przytrzymaj, by iść dalej). Wejdź na przeciwnika, by zaatakować. Szukaj schodów ▼."
        else "Znajdź schody."

    val cols = 15
    val rows = 21
    val cell = W / cols
    val oy = 12f
    /** 0 ściana, 1 podłoga. */
    val map = Array(cols) { IntArray(rows) }
    val seen = Array(cols) { BooleanArray(rows) }
    class Mob(var c: Int, var r: Int, var hp: Int, val atk: Int, val kind: Int, var hitFlash: Float = 0f)
    class Item(val c: Int, val r: Int, val kind: Int, var taken: Boolean = false)
    val mobs = ArrayList<Mob>()
    val items = ArrayList<Item>()
    var pc = 0
    var pr = 0
    var hp = 12
    var maxHp = 12
    var atk = 2
    var stairs = 0 to 0
    var gold = 0
    var log = ""
    private var holdTimer = 0f
    val sight get() = 4 + (spec.design * 3).toInt()

    init { lives = 1; startLevel() }

    override val hud get() = "Piętro $level/${spec.levels} · ❤ $hp/$maxHp · ⚔ $atk · $gold zł"

    override fun startLevel() {
        val r = Rng(spec.seed * 29 + level * 53)
        for (c in 0 until cols) { map[c].fill(0); seen[c].fill(false) }
        mobs.clear(); items.clear()
        val rooms = ArrayList<IntArray>()
        var tries = 0
        while (rooms.size < 6 + (spec.design * 3).toInt() && tries < 200) {
            tries++
            val w = 3 + r.i(4); val h = 3 + r.i(4)
            val x = 1 + r.i(cols - w - 1); val y = 1 + r.i(rows - h - 1)
            if (rooms.any { x < it[0] + it[2] + 1 && x + w + 1 > it[0] && y < it[1] + it[3] + 1 && y + h + 1 > it[1] }) continue
            rooms += intArrayOf(x, y, w, h)
            for (c in x until x + w) for (rr in y until y + h) map[c][rr] = 1
        }
        for (i in 1 until rooms.size) {
            val a = rooms[i - 1]; val b = rooms[i]
            var x = a[0] + a[2] / 2; var y = a[1] + a[3] / 2
            val tx = b[0] + b[2] / 2; val ty = b[1] + b[3] / 2
            while (x != tx) { map[x][y] = 1; x += sign((tx - x).toFloat()).toInt() }
            while (y != ty) { map[x][y] = 1; y += sign((ty - y).toFloat()).toInt() }
            map[x][y] = 1
        }
        val first = rooms.first(); val last = rooms.last()
        pc = first[0] + first[2] / 2; pr = first[1] + first[3] / 2
        stairs = last[0] + last[2] / 2 to last[1] + last[3] / 2
        for (room in rooms.drop(1)) {
            val n = r.i(2 + level / 2) + (if (room === last) 1 else 0)
            repeat(n) {
                val c = room[0] + r.i(room[2]); val rr = room[1] + r.i(room[3])
                if ((c to rr) != stairs) {
                    val kind = if (spec.design > 0.5f && r.chance(0.25f)) 1 else 0
                    mobs += Mob(c, rr, 3 + level + kind * 3, 1 + level / 3 + kind, kind)
                }
            }
            if (r.chance(0.5f)) items += Item(room[0] + r.i(room[2]), room[1] + r.i(room[3]), if (r.chance(0.6f)) 0 else 1)
            if (spec.design > 0.5f && r.chance(0.15f)) items += Item(room[0] + r.i(room[2]), room[1] + r.i(room[3]), 2)
        }
        reveal()
        log = "Piętro $level"
    }

    private fun reveal() {
        for (c in max(0, pc - sight)..min(cols - 1, pc + sight)) for (r in max(0, pr - sight)..min(rows - 1, pr + sight))
            if (abs(c - pc) + abs(r - pr) <= sight + 1) seen[c][r] = true
    }

    fun visible(c: Int, r: Int) = abs(c - pc) + abs(r - pr) <= sight + 1

    private fun turn(dc: Int, dr: Int) {
        val nc = pc + dc; val nr = pr + dr
        if (nc !in 0 until cols || nr !in 0 until rows || map[nc][nr] == 0) return
        val m = mobs.firstOrNull { it.c == nc && it.r == nr }
        if (m != null) {
            val dmg = atk + rng.i(2)
            m.hp -= dmg; m.hitFlash = 0.2f; sfx += "hit2"; shake = 0.08f * (0.3f + spec.polish)
            log = "Trafiasz za $dmg"
            if (m.hp <= 0) { mobs.remove(m); score += 20 + 10 * m.kind; gold += 1 + rng.i(4); burst(nc * cell + cell / 2, oy + nr * cell + cell / 2, pal.enemy, 10); log = "Pokonany!" }
        } else {
            pc = nc; pr = nr; sfx += "step"
            for (it in items) if (!it.taken && it.c == pc && it.r == pr) {
                it.taken = true; sfx += "coin"
                when (it.kind) {
                    0 -> { hp = min(maxHp, hp + 5); log = "Mikstura +5 ❤" }
                    1 -> { gold += 5 + rng.i(10); score += 15; log = "Złoto!" }
                    else -> { atk += 1; log = "Lepszy miecz: ⚔ $atk" }
                }
            }
            reveal()
            if (pc == stairs.first && pr == stairs.second) {
                maxHp += 2; hp = min(maxHp, hp + 4)
                levelDone(); return
            }
        }
        // Ruch przeciwników
        for (m in mobs) {
            m.hitFlash = 0f
            val d = abs(m.c - pc) + abs(m.r - pr)
            if (d == 1) {
                val dmg = max(0, m.atk + rng.i(2) - (if (spec.design > 0.7f) 1 else 0))
                hp -= dmg; flash = 0.3f; log = "Obrywasz za $dmg"; sfx += "hit"
                if (hp <= 0) { state = GameState.LOST; sfx += "lose" }
            } else if (d <= sight + 1) {
                val sc = sign((pc - m.c).toFloat()).toInt(); val sr = sign((pr - m.r).toFloat()).toInt()
                val tryFirst = if (abs(pc - m.c) > abs(pr - m.r)) listOf(sc to 0, 0 to sr) else listOf(0 to sr, sc to 0)
                for ((a, b) in tryFirst) {
                    val tc = m.c + a; val tr = m.r + b
                    if ((a != 0 || b != 0) && map[tc][tr] == 1 && mobs.none { it !== m && it.c == tc && it.r == tr } && !(tc == pc && tr == pr)) {
                        m.c = tc; m.r = tr; break
                    }
                }
            }
        }
    }

    override fun step(dt: Float, input: Input) {
        fun dirTo(x: Float, y: Float) {
            val dx = x - (pc * cell + cell / 2); val dy = y - (oy + pr * cell + cell / 2)
            if (abs(dx) < cell / 2 && abs(dy) < cell / 2) return
            if (abs(dx) > abs(dy)) turn(sign(dx).toInt(), 0) else turn(0, sign(dy).toInt())
        }
        for ((x, y) in input.taps) { dirTo(x, y); holdTimer = 0.35f }
        if (input.down && input.taps.isEmpty()) {
            holdTimer -= dt
            if (holdTimer <= 0f) { dirTo(input.x, input.y); holdTimer = 0.17f }
        }
    }
}
