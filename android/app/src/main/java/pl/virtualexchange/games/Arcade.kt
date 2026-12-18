package pl.virtualexchange.games

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class Rect(var x: Float, var y: Float, var w: Float, var h: Float) {
    fun hits(o: Rect) = x < o.x + o.w && x + w > o.x && y < o.y + o.h && y + h > o.y
}

// ====================================================================== Platformówka

class Platformer(spec: GameSpec) : Game(spec) {
    override val genreName = "Platformówka"
    override val hint get() = if (spec.polish > 0.5f) "◀ ▶ – ruch, ⤒ – skok. Skacz na przeciwników, zbieraj monety, dojdź do flagi."
        else "Dojdź do flagi."

    class Platform(val r: Rect, val moving: Boolean = false, val range: Float = 0f, var phase: Float = 0f, var dx: Float = 0f) {
        val baseX = r.x
    }
    class Enemy(val r: Rect, var vx: Float, val minX: Float, val maxX: Float, var alive: Boolean = true, val flyer: Boolean = false, var t: Float = 0f)
    class Coin(val x: Float, val y: Float, var taken: Boolean = false)

    val platforms = ArrayList<Platform>()
    val enemies = ArrayList<Enemy>()
    val coins = ArrayList<Coin>()
    val spikes = ArrayList<Rect>()
    val springs = ArrayList<Rect>()
    val player = Rect(8f, 100f, 4.5f, 6.5f)
    var vx = 0f
    var vy = 0f
    var onGround = false
    var facing = 1f
    var invuln = 0f
    var length = 300f
    var camX = 0f
    var goalX = 0f
    var checkpoint = 8f to 100f
    private var doubleJump = false
    private var jumpHeld = false
    private var usedDouble = false

    init { lives = 5; startLevel() }

    override fun startLevel() {
        platforms.clear(); enemies.clear(); coins.clear(); spikes.clear(); springs.clear()
        val r = Rng(spec.seed * 7 + level * 101)
        val difficulty = level.toFloat() / spec.levels
        length = (220f + 90f * level) * spec.contentScale * (0.8f + 0.4f * spec.design)
        var x = 0f
        var y = 130f
        var first = true
        while (x < length) {
            val w = if (first) 40f else r.f(14f, 38f)
            platforms += Platform(Rect(x, y, w, H - y))
            if (!first) {
                // Monety nad platformą
                if (r.chance(0.6f)) repeat(r.i(4) + 1) { coins += Coin(x + 4f + it * 5f, y - 10f - r.f(0f, 8f)) }
                // Przeciwnik chodzący po platformie
                if (w > 18f && r.chance(0.35f + 0.4f * difficulty)) {
                    enemies += Enemy(Rect(x + w / 2, y - 5f, 5f, 5f), r.f(8f, 14f + 10f * difficulty) * if (r.chance(0.5f)) 1f else -1f, x, x + w - 5f)
                }
                if (spec.design > 0.3f && w > 22f && r.chance(0.25f + 0.2f * difficulty)) spikes += Rect(x + w * 0.5f - 3f, y - 3f, 6f, 3f)
                if (spec.design > 0.65f && r.chance(0.18f)) springs += Rect(x + 3f, y - 3f, 5f, 3f)
            }
            first = false
            x += w
            // Przerwa i nowa wysokość – zawsze w zasięgu skoku.
            val movingGap = spec.design > 0.5f && r.chance(0.22f)
            val gap = if (movingGap) r.f(22f, 28f) else r.f(4f, 9f + 9f * difficulty)
            if (movingGap) {
                // Ruchoma platforma na środku przerwy, w skrajnych położeniach prawie dotyka brzegów.
                platforms += Platform(Rect(x + gap / 2 - 7f, y - 6f, 14f, 3f), moving = true, range = gap / 2 - 9f, phase = r.f(0f, 6f))
            } else if (gap > 12f && r.chance(0.5f)) {
                platforms += Platform(Rect(x + gap / 2 - 5f, y - 18f, 10f, 3f))
                coins += Coin(x + gap / 2, y - 24f)
            }
            if (spec.design > 0.45f && r.chance(0.2f)) enemies += Enemy(Rect(x + gap / 2, y - 30f, 5f, 4f), 0f, x, x, flyer = true, t = r.f(0f, 6f))
            x += gap
            y = clamp(y + r.f(-16f, 14f), 70f, 140f)
        }
        goalX = x + 10f
        platforms += Platform(Rect(x, y, 40f, H - y))
        doubleJump = spec.design > 0.75f
        player.x = 8f; player.y = 100f; vx = 0f; vy = 0f; camX = 0f
        checkpoint = 8f to 100f
    }

    override val hud get() = "Poziom $level/${spec.levels} · ♥ $lives · $score pkt"

    override fun step(dt: Float, input: Input) {
        val accel = 220f
        val maxV = 34f
        when {
            input.left -> { vx = max(-maxV, vx - accel * dt); facing = -1f }
            input.right -> { vx = min(maxV, vx + accel * dt); facing = 1f }
            else -> vx *= (1f - min(1f, 10f * dt))
        }
        val jumpPressed = input.jump && !jumpHeld
        jumpHeld = input.jump
        if (jumpPressed) {
            if (onGround) { vy = -108f; sfx += "jump"; usedDouble = false }
            else if (doubleJump && !usedDouble) { vy = -95f; usedDouble = true; sfx += "jump"; burst(player.x + 2f, player.y + 6f, pal.ui, 6) }
        }
        if (!input.jump && vy < -40f) vy += 300f * dt          // krótszy skok przy krótkim naciśnięciu
        vy = min(160f, vy + 230f * dt)
        // Ruchome platformy
        for (p in platforms) if (p.moving) {
            p.phase += dt * 1.3f
            val nx = p.baseX + sin(p.phase) * p.range
            p.dx = nx - p.r.x
            p.r.x = nx
        }
        player.x += vx * dt
        for (p in platforms) if (player.hits(p.r)) {
            if (vx > 0) player.x = p.r.x - player.w else if (vx < 0) player.x = p.r.x + p.r.w
            vx = 0f
        }
        player.x = max(camX, player.x)
        onGround = false
        player.y += vy * dt
        for (p in platforms) if (player.hits(p.r)) {
            if (vy > 0) { player.y = p.r.y - player.h; onGround = true; if (p.moving) player.x += p.dx } else player.y = p.r.y + p.r.h
            vy = 0f
        }
        if (onGround) { usedDouble = false; if (player.x < goalX) checkpoint = checkpoint.let { if (player.x - it.first > 30f) player.x to player.y else it } }
        for (s in springs) if (player.hits(s) && vy >= 0f) { vy = -170f; sfx += "jump"; burst(s.x + 2f, s.y, pal.accent, 8) }
        // Monety
        for (c in coins) if (!c.taken && abs(player.x + 2f - c.x) < 4f && abs(player.y + 3f - c.y) < 5f) {
            c.taken = true; score += 10; sfx += "coin"; burst(c.x, c.y, pal.coin, 6)
        }
        // Przeciwnicy
        invuln = max(0f, invuln - dt)
        for (e in enemies) {
            if (!e.alive) continue
            if (e.flyer) { e.t += dt; e.r.y += sin(e.t * 2f) * 12f * dt; e.r.x += cos(e.t) * 6f * dt }
            else {
                e.r.x += e.vx * dt
                if (e.r.x < e.minX) { e.r.x = e.minX; e.vx = abs(e.vx) }
                if (e.r.x > e.maxX) { e.r.x = e.maxX; e.vx = -abs(e.vx) }
            }
            if (player.hits(e.r)) {
                if (vy > 0f && player.y + player.h - e.r.y < 4f) {
                    e.alive = false; vy = -80f; score += 25; sfx += "stomp"; burst(e.r.x + 2f, e.r.y + 2f, pal.enemy, 14); shake = 0.15f * spec.polish
                } else if (invuln <= 0f) {
                    hurt(); invuln = 1.2f; vy = -60f; vx = -facing * 30f
                }
            }
        }
        for (s in spikes) if (player.hits(s) && invuln <= 0f) { hurt(); invuln = 1.2f; vy = -70f }
        if (player.y > H + 10f) {
            hurt(); invuln = 1.2f
            player.x = checkpoint.first; player.y = checkpoint.second - 20f; vx = 0f; vy = 0f
        }
        camX = clamp(player.x - 35f, camX, max(0f, goalX + 30f - W))
        if (player.x >= goalX) levelDone()
    }
}

// ====================================================================== Strzelanka

class Shooter(spec: GameSpec) : Game(spec) {
    override val genreName = "Strzelanka"
    override val hint get() = if (spec.polish > 0.5f) "Przesuwaj palcem – statek strzela sam. Zbieraj ulepszenia, unikaj pocisków."
        else "Przesuwaj palcem."

    class Enemy(var x: Float, var y: Float, var hp: Int, val kind: Int, var t: Float, val baseX: Float, val size: Float, var cool: Float)
    class Shot(var x: Float, var y: Float, var vx: Float, var vy: Float)
    class Power(var x: Float, var y: Float, val kind: Int)

    var px = 50f
    val py = 142f
    val enemies = ArrayList<Enemy>()
    val shots = ArrayList<Shot>()
    val enemyShots = ArrayList<Shot>()
    val powers = ArrayList<Power>()
    var fireCool = 0f
    var spread = 0
    var shield = 0f
    var invuln = 0f
    var wave = 0
    var waves = 4
    var waveTimer = 0f
    var bossAlive = false
    val stars = List(40) { floatArrayOf(rng.f(0f, W), rng.f(0f, H), rng.f(0.3f, 1f)) }

    init { startLevel() }

    override fun startLevel() {
        enemies.clear(); shots.clear(); enemyShots.clear(); powers.clear()
        wave = 0
        waves = ((3 + level) * spec.contentScale).toInt().coerceAtLeast(2)
        waveTimer = 1f
        bossAlive = false
    }

    override val hud get() = "Poziom $level/${spec.levels} · fala ${min(wave, waves)}/$waves · ♥ $lives · $score"

    private fun spawnWave() {
        val r = Rng(spec.seed * 13 + level * 97 + wave * 7)
        val last = wave == waves - 1 && spec.design > 0.35f
        if (last) {
            enemies += Enemy(50f, -15f, 25 + level * 12, 9, 0f, 50f, 14f, 1.5f)
            bossAlive = true
            return
        }
        val pattern = r.i(if (spec.design > 0.5f) 4 else 2)
        val n = 5 + r.i(3) + level
        repeat(n) { i ->
            val kind = when { spec.design > 0.6f && r.chance(0.2f) -> 2; r.chance(0.3f) -> 1; else -> 0 }
            val x = when (pattern) { 0 -> 10f + i * (80f / n); 1 -> r.f(10f, 90f); 2 -> 50f + (i - n / 2) * 8f; else -> if (i % 2 == 0) 15f else 85f }
            enemies += Enemy(x, -8f - i * (if (pattern == 3) 9f else 4f), 1 + kind, kind, r.f(0f, 6f), x, 5f + kind, r.f(1f, 3f))
        }
    }

    override fun step(dt: Float, input: Input) {
        for (s in stars) { s[1] += s[2] * 30f * dt; if (s[1] > H) { s[1] = 0f; s[0] = rng.f(0f, W) } }
        if (input.down) px += (clamp(input.x, 5f, 95f) - px) * min(1f, 14f * dt)
        fireCool -= dt
        if (fireCool <= 0f) {
            fireCool = 0.22f - 0.05f * spec.design
            shots += Shot(px, py - 5f, 0f, -170f)
            if (spread > 0) { shots += Shot(px, py - 5f, -40f, -160f); shots += Shot(px, py - 5f, 40f, -160f) }
            if (spec.sound > 0.6f) sfx += "pew"
        }
        if (enemies.isEmpty()) {
            waveTimer -= dt
            if (waveTimer <= 0f) {
                if (wave >= waves) { levelDone(); return }
                spawnWave(); wave += 1; waveTimer = 1.2f
            }
        }
        val speed = 14f + 4f * level
        for (e in enemies) {
            e.t += dt
            when (e.kind) {
                9 -> { e.y = min(30f, e.y + 15f * dt); e.x = 50f + sin(e.t * 0.8f) * 32f }
                1 -> { e.y += speed * dt; e.x = e.baseX + sin(e.t * 2.5f) * 12f }
                2 -> { e.y += speed * 1.6f * dt; e.x += (px - e.x) * 0.6f * dt }
                else -> e.y += speed * dt
            }
            e.cool -= dt
            val fireRate = if (e.kind == 9) 0.9f else 4f - 0.25f * level
            if (e.cool <= 0f && e.y > 0f && (e.kind == 9 || rng.chance(0.25f + 0.05f * level))) {
                e.cool = fireRate
                if (e.kind == 9) for (a in -2..2) enemyShots += Shot(e.x, e.y + 6f, a * 18f, 55f + level * 4f)
                else enemyShots += Shot(e.x, e.y + 3f, 0f, 50f + level * 5f)
            } else if (e.cool <= 0f) e.cool = fireRate
        }
        for (s in shots) { s.x += s.vx * dt; s.y += s.vy * dt }
        for (s in enemyShots) { s.x += s.vx * dt; s.y += s.vy * dt }
        for (s in shots) for (e in enemies) if (e.hp > 0 && abs(s.x - e.x) < e.size && abs(s.y - e.y) < e.size) {
            e.hp -= 1; s.y = -100f
            if (e.hp <= 0) {
                score += if (e.kind == 9) 500 else 20 * (e.kind + 1); sfx += "boom"
                burst(e.x, e.y, if (e.kind == 9) pal.accent else pal.enemy, if (e.kind == 9) 50 else 12)
                shake = (if (e.kind == 9) 0.6f else 0.1f) * (0.3f + spec.polish)
                if (e.kind == 9) bossAlive = false
                if (spec.design > 0.4f && rng.chance(0.08f)) powers += Power(e.x, e.y, if (spec.design > 0.6f && rng.chance(0.4f)) 1 else 0)
            }
        }
        enemies.removeAll { it.hp <= 0 || it.y > H + 10f }
        shots.removeAll { it.y < -10f }
        invuln = max(0f, invuln - dt)
        shield = max(0f, shield - dt)
        for (s in enemyShots) if (abs(s.x - px) < 3.5f && abs(s.y - py) < 4f) {
            s.y = H + 50f
            if (shield <= 0f && invuln <= 0f) { hurt(); invuln = 1.5f; spread = 0 }
        }
        for (e in enemies) if (e.kind != 9 && abs(e.x - px) < e.size && abs(e.y - py) < e.size && invuln <= 0f && shield <= 0f) {
            e.hp = 0; hurt(); invuln = 1.5f
        }
        enemyShots.removeAll { it.y > H + 5f || it.x < -5f || it.x > W + 5f }
        for (p in powers) {
            p.y += 25f * dt
            if (abs(p.x - px) < 5f && abs(p.y - py) < 5f) {
                p.y = H + 50f; sfx += "power"
                if (p.kind == 0) spread = 1 else shield = 6f
            }
        }
        powers.removeAll { it.y > H }
    }
}

// ====================================================================== Wyścigi

class Racing(spec: GameSpec) : Game(spec) {
    override val genreName = "Wyścigi"
    override val hint get() = if (spec.polish > 0.5f) "Dotknij lewej albo prawej strony, by skręcać. Trzymaj się drogi, bierz dopalacze, bądź w pierwszej trójce."
        else "Skręcaj dotykając ekranu."

    class Car(var s: Float, var lane: Float, val speed: Float, val color: Int)
    class Item(val s: Float, val off: Float, val kind: Int, var used: Boolean = false)

    var s = 0f
    var x = 0f          // przesunięcie od środka drogi
    var speed = 0f
    var trackLen = 2000f
    var roadW = 44f
    var boost = 0f
    val cars = ArrayList<Car>()
    val items = ArrayList<Item>()
    var place = 6
    private var a1 = 20f; private var a2 = 10f; private var f1 = 0.004f; private var f2 = 0.011f; private var p1 = 0f; private var p2 = 0f
    var finished = false
    var finishTimer = 0f

    init { startLevel() }

    fun center(at: Float): Float = 50f + a1 * sin(at * f1 + p1) + a2 * sin(at * f2 + p2)

    override fun startLevel() {
        val r = Rng(spec.seed * 17 + level * 31)
        a1 = r.f(10f, 16f + 2f * level); a2 = r.f(4f, 8f + level.toFloat()); f1 = r.f(0.003f, 0.006f); f2 = r.f(0.009f, 0.016f)
        p1 = r.f(0f, 6f); p2 = r.f(0f, 6f)
        roadW = max(32f, 46f - level * 1.6f)
        trackLen = (1800f + 500f * level) * spec.contentScale
        s = 0f; x = 0f; speed = 0f; boost = 0f; finished = false; finishTimer = 0f
        cars.clear(); items.clear()
        val colors = listOf(pal.enemy, pal.enemy2, pal.accent, Palette.hsv(pal.hue + 270f, 0.6f, 0.9f), Palette.hsv(pal.hue + 30f, 0.6f, 0.8f))
        repeat(5) { i ->
            // Lepszy projekt = bardziej wyrównani rywale.
            val base = 74f + level * 2.5f + r.f(-8f, 8f) * (1.3f - spec.design)
            cars += Car(10f + i * 14f, r.f(-12f, 12f), base, colors[i])
        }
        var at = 200f
        while (at < trackLen - 100f) {
            val kind = when { spec.design > 0.55f && r.chance(0.3f) -> 1; spec.design > 0.4f -> 0; else -> -1 }
            if (kind >= 0) items += Item(at, r.f(-roadW / 3, roadW / 3), kind)
            at += r.f(120f, 260f)
        }
    }

    override val hud get() = "Wyścig $level/${spec.levels} · miejsce $place/6 · ${(100 * s / trackLen).toInt().coerceAtMost(100)}%"

    override fun step(dt: Float, input: Input) {
        if (finished) {
            finishTimer += dt
            speed *= 0.97f
            s += speed * dt
            if (finishTimer > 1.2f) { if (place <= 3) levelDone() else { hurt(); if (state == GameState.PLAYING) startLevel() } }
            return
        }
        val maxSpeed = 92f + (if (boost > 0f) 35f else 0f)
        speed = min(maxSpeed, speed + 40f * dt)
        boost = max(0f, boost - dt)
        if (input.down) x += (if (input.x < W / 2) -1f else 1f) * 48f * dt
        // Zakręt wypycha na zewnątrz
        val drift = (center(s + 40f) - center(s)) * 0.9f
        x -= drift * dt
        val off = abs(x) > roadW / 2
        if (off) { speed = max(30f, speed - 90f * dt); if (rng.chance(dt * 6f)) shake = 0.08f * (0.4f + spec.polish) }
        x = clamp(x, -roadW, roadW)
        s += speed * dt
        for (c in cars) {
            val smart = 0.4f + 0.6f * spec.design
            c.s += (c.speed + sin(time + c.lane) * 4f) * dt
            c.lane += ((x * 0.3f) * (1f - smart) - c.lane * 0.2f) * dt
            if (abs(c.s - s) < 7f && abs(c.lane - x) < 6f) {
                if (c.s > s) speed *= 0.6f else c.s -= 3f
                x += if (x > c.lane) 4f else -4f
                sfx += "bump"; shake = 0.12f * (0.4f + spec.polish)
            }
        }
        for (it in items) if (!it.used && abs(it.s - s) < 5f && abs(it.off - x) < 6f) {
            it.used = true
            if (it.kind == 1) { boost = 2f; sfx += "power"; burst(W / 2 + x, 120f, pal.accent, 10) }
            else { speed *= 0.5f; sfx += "bump"; shake = 0.2f }
        }
        place = 1 + cars.count { it.s > s }
        if (s >= trackLen) { finished = true; sfx += if (place <= 3) "win" else "lose" }
    }
}
